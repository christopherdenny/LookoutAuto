// Package tsbridge runs an in-process Tailscale node (tsnet) inside the
// LookoutAuto app and forwards a few loopback TCP ports to the Frigate server
// over the tailnet.
//
// Design (see README "How LookoutAuto connects"):
//   - No VPN permission, no TUN device. The node uses userspace networking.
//   - Start binds one 127.0.0.1 listener per forwarded port (random local
//     ports) right away, then brings the node up in the background. A
//     connection that arrives before the node is up waits for it (up to 30 s).
//   - Each listener forwards raw TCP to <target>:<port> on the tailnet: TLS to
//     Frigate (8971) stays end-to-end between the app and Frigate, with the
//     app's certificate pin; RTSP (8554) and reostream (8562) keep their own
//     logins. The tailnet policy limits this node to those ports on Frigate.
//   - Other apps on the head unit can connect to 127.0.0.1 too. Unlike
//     PlexAuto's HTTP proxy, a raw TCP forward can't demand a secret header,
//     so every forwarded service must require its own credentials (they do).
//
// Exported functions use only gomobile-compatible types.
package tsbridge

import (
	"context"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"tailscale.com/envknob"
	"tailscale.com/tsnet"
)

// advertiseTags is requested at every sign-in. Tagged nodes get no key expiry
// and only the access the tailnet policy grants tag:lookoutauto.
var advertiseTags = []string{"tag:lookoutauto"}

var (
	mu        sync.Mutex
	srv       *tsnet.Server
	listeners []net.Listener
	mapping   string        // "8971:41234,8554:41235,..." for the running forwards
	ready     chan struct{} // closed once the node is Running
	stop      chan struct{} // closed by Stop
	conns     = map[net.Conn]struct{}{}
	lastErr   string
	loginAsk  bool // StartLoginInteractive already requested for the current node
)

// newServer prepares (but doesn't start) the tsnet node. Call with mu held.
func newServer(dir, authKey, hostname string) (*tsnet.Server, error) {
	// App processes have no HOME/TMPDIR; Go's log policy and os.UserConfigDir
	// need them. Point both at the app's private directory.
	stateDir := filepath.Join(dir, "tsnet")
	if err := os.MkdirAll(stateDir, 0o700); err != nil {
		return nil, err
	}
	tmp := filepath.Join(dir, "tmp")
	_ = os.MkdirAll(tmp, 0o700)
	if os.Getenv("HOME") == "" {
		os.Setenv("HOME", dir)
	}
	if os.Getenv("TMPDIR") == "" {
		os.Setenv("TMPDIR", tmp)
	}
	// Don't upload this node's logs to log.tailscale.com.
	envknob.SetNoLogsNoSupport()
	loginAsk = false
	return &tsnet.Server{
		Dir:           stateDir,
		Hostname:      hostname,
		AuthKey:       authKey, // "" means phone sign-in; ignored once the node is registered
		AdvertiseTags: advertiseTags,
		Ephemeral:     false, // keep the same node across car restarts
		UserLogf:      log.Printf,
	}, nil
}

func parsePorts(ports string) ([]int, error) {
	var out []int
	for _, p := range strings.Split(ports, ",") {
		p = strings.TrimSpace(p)
		if p == "" {
			continue
		}
		n, err := strconv.Atoi(p)
		if err != nil || n < 1 || n > 65535 {
			return nil, fmt.Errorf("tsbridge: bad port %q", p)
		}
		out = append(out, n)
	}
	if len(out) == 0 {
		return nil, errors.New("tsbridge: no ports to forward")
	}
	return out, nil
}

// Start starts the tailnet node (first run: authKey, or "" for phone sign-in;
// later runs reuse the saved node identity in dir) and opens one loopback
// listener per port in ports (comma-separated, e.g. "8971,8554,8562"), each
// forwarding to target (Frigate's tailnet IP or name) on the same port.
//
// It returns at once with "remotePort:localPort,..." and never waits for the
// network: the node comes up in the background. Poll LoginState for progress.
func Start(dir, authKey, hostname, target, ports string) (string, error) {
	mu.Lock()
	defer mu.Unlock()
	if mapping != "" {
		return mapping, nil
	}
	if dir == "" || hostname == "" || target == "" {
		return "", errors.New("tsbridge: dir, hostname and target are required")
	}
	list, err := parsePorts(ports)
	if err != nil {
		return "", err
	}

	s, err := newServer(dir, authKey, hostname)
	if err != nil {
		return "", err
	}
	if err := s.Start(); err != nil {
		s.Close()
		return "", fmt.Errorf("tsbridge: starting node: %w", err)
	}

	rd, st := make(chan struct{}), make(chan struct{})
	var ls []net.Listener
	var pairs []string
	for _, p := range list {
		l, err := net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			for _, x := range ls {
				x.Close()
			}
			s.Close()
			return "", fmt.Errorf("tsbridge: listening for port %d: %w", p, err)
		}
		ls = append(ls, l)
		pairs = append(pairs, fmt.Sprintf("%d:%d", p, l.Addr().(*net.TCPAddr).Port))
		go serve(l, s, net.JoinHostPort(target, strconv.Itoa(p)), rd, st)
	}

	srv, listeners, ready, stop, lastErr = s, ls, rd, st, ""
	mapping = strings.Join(pairs, ",")
	go upLoop(s, rd, st)
	return mapping, nil
}

// upLoop waits for the node to reach Running, retrying with backoff while the
// car is offline or the node is waiting for sign-in. Closes rd when it's up.
func upLoop(s *tsnet.Server, rd, st chan struct{}) {
	wait := 2 * time.Second
	for {
		ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
		_, err := s.Up(ctx)
		cancel()
		if err == nil {
			setErr("")
			close(rd)
			return
		}
		select {
		case <-st:
			return
		default:
		}
		setErr(err.Error())
		select {
		case <-st:
			return
		case <-time.After(wait):
		}
		if wait < 30*time.Second {
			wait *= 2
		}
	}
}

func serve(l net.Listener, s *tsnet.Server, addr string, rd, st chan struct{}) {
	for {
		c, err := l.Accept()
		if err != nil {
			return // listener closed by Stop
		}
		go forward(c, s, addr, rd, st)
	}
}

func forward(c net.Conn, s *tsnet.Server, addr string, rd, st chan struct{}) {
	track(c, true)
	defer func() { track(c, false); c.Close() }()

	select {
	case <-rd:
	case <-st:
		return
	case <-time.After(30 * time.Second):
		log.Printf("tsbridge: %s: tailnet not up yet, dropping connection", addr)
		return
	}

	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	up, err := s.Dial(ctx, "tcp", addr) // every upstream byte goes through WireGuard
	cancel()
	if err != nil {
		log.Printf("tsbridge: dial %s: %v", addr, err)
		return
	}
	track(up, true)
	defer func() { track(up, false); up.Close() }()

	done := make(chan struct{}, 2)
	pipe := func(dst, src net.Conn) {
		_, _ = io.Copy(dst, src)
		closeWrite(dst)
		done <- struct{}{}
	}
	go pipe(up, c)
	go pipe(c, up)
	<-done
	// One direction finished. Give the other a moment to drain, then close both.
	select {
	case <-done:
	case <-time.After(15 * time.Second):
	case <-st:
	}
}

func closeWrite(c net.Conn) {
	if cw, ok := c.(interface{ CloseWrite() error }); ok {
		_ = cw.CloseWrite()
		return
	}
	_ = c.Close()
}

func track(c net.Conn, add bool) {
	mu.Lock()
	defer mu.Unlock()
	if add {
		conns[c] = struct{}{}
	} else {
		delete(conns, c)
	}
}

func setErr(e string) {
	mu.Lock()
	lastErr = e
	mu.Unlock()
}

// LoginState reports the node's state as "<BackendState>|<AuthURL>", e.g.
// "NeedsLogin|https://login.tailscale.com/a/…" or "Running|".
// "Stopped|" when no node exists. With interactive set and no sign-in link yet,
// it asks the control server for one (for the phone sign-in QR code).
func LoginState(interactive bool) string {
	mu.Lock()
	s := srv
	mu.Unlock()
	if s == nil {
		return "Stopped|"
	}
	lc, err := s.LocalClient()
	if err != nil {
		return "Error|" + err.Error()
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	st, err := lc.StatusWithoutPeers(ctx)
	if err != nil {
		return "Starting|"
	}
	if interactive && st.BackendState == "NeedsLogin" && st.AuthURL == "" {
		mu.Lock()
		ask := !loginAsk
		loginAsk = true
		mu.Unlock()
		if ask {
			_ = lc.StartLoginInteractive(ctx)
		}
	}
	return st.BackendState + "|" + st.AuthURL
}

// LastError returns the most recent error from bringing the node up, or "".
func LastError() string {
	mu.Lock()
	defer mu.Unlock()
	return lastErr
}

// Stop closes the forwards and leaves the tailnet (the node identity stays on
// disk, so the next Start reconnects without an auth key).
func Stop() {
	mu.Lock()
	s, ls, st := srv, listeners, stop
	open := make([]net.Conn, 0, len(conns))
	for c := range conns {
		open = append(open, c)
	}
	srv, listeners, mapping, ready, stop, loginAsk = nil, nil, "", nil, nil, false
	mu.Unlock()

	if st != nil {
		close(st)
	}
	for _, l := range ls {
		_ = l.Close()
	}
	for _, c := range open {
		_ = c.Close()
	}
	if s != nil {
		_ = s.Close()
	}
}

// Forget deletes the saved node identity so the car must be approved again.
func Forget(dir string) error {
	Stop()
	return os.RemoveAll(filepath.Join(dir, "tsnet"))
}
