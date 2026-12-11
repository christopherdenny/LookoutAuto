# LookoutAuto

Lookout for **Android Automotive OS** (Blazer EV, Equinox EV): your Frigate cameras on the car screen while parked. It reaches Frigate over **Tailscale built into the app**, the same way PlexAuto does, so it needs no VPN app, no VPN permission and no port forward.

It's the phone app's code (`org.applebush.lookout`) with a small car layer in `app/src/main/java/org/applebush/lookout/auto/`. Shared screens check `CAR_APP` to skip phone-only features.

| | Phone Lookout | LookoutAuto |
|---|---|---|
| Package (Play) | `org.applebush.lookout` | `org.applebush.lookoutauto` |
| Reaches Frigate via | Tailscale app on the phone | Embedded Tailscale (`tsbridge`, tsnet) |
| Cameras, live view, events, reviews, incidents | Yes | Yes |
| Battery cameras (reostream wake) | Yes | Yes |
| Alerts / notifications | Yes | No |
| Save / share clips, Reolink app tiles | Yes | No |
| Live video on cellular | Wi-Fi only | Yes (car data) |
| While driving | — | Blocked by the car (parked-only video app) |

---

## How LookoutAuto connects

```
Lookout screens (OkHttp, ExoPlayer)
      │  https://127.0.0.1:<a>   rtsp://127.0.0.1:<b>   http://127.0.0.1:<c>
      ▼
tsbridge (Go, in-process): loopback TCP forwards
      │  tsnet = userspace WireGuard, node tagged tag:lookoutauto
      ▼
Frigate server on the tailnet:  8971 (Frigate HTTPS)   8554 (go2rtc RTSP)   8562 (reostream)
```

- **Lookout still uses Frigate's tailnet address** (`https://100.x.y.z:8971`) everywhere you see it. `Tunnel.rewrite` / `Tunnel.via` swap in the matching `127.0.0.1` forward right before connecting, so the shared code barely changes (`Repo.connect`, `rtspUrl`, `reoBase`, `probeCertificate`).
- **TLS stays end-to-end.** The forwards are raw TCP, so the HTTPS session runs between the app and Frigate with your pinned certificate, exactly as on the phone. RTSP is forced to TCP (it already was), so video uses the same forward.
- **Forwards open instantly; the tailnet joins in the background.** A connection that arrives first waits up to 30 s. Local ports are random each launch.
- **Loopback is reachable by other apps on the head unit.** Unlike PlexAuto's HTTP proxy, a raw TCP forward can't demand a secret header. Each forwarded service has its own login (Frigate account, restream password, reostream password), and the tailnet policy below limits the car to those three ports on Frigate.
- **No VPN permission.** `tsbridge/ifaces_android.go` is PlexAuto's synthetic-interface fix, so tsnet can start inside the Android sandbox.
- **The auth key is used once** (and never stored); after joining, the node identity stays in the app's private storage. **Tailscale log uploads are off.** Backup is disabled; cleartext is allowed only to `127.0.0.1`.
- **Driving lock:** the app's category is `video` and its activity isn't distraction-optimized, so the car blocks it while driving. When the activity stops, `AppRoot` drops every screen, so no player keeps streaming behind the lock.

---

## 1. Tailscale policy (once, on the PC)

Merge into your tailnet policy file:

```jsonc
"tagOwners": {
  "tag:lookoutauto": ["autogroup:admin"],
},
"grants": [
  // The cars may reach Frigate's HTTPS, RTSP restream and reostream control page, nothing else.
  { "src": ["tag:lookoutauto"], "dst": ["100.110.130.114"], "ip": ["tcp:8971", "tcp:8554", "tcp:8562"] },
],
```

> ⚠️ If your policy still has an allow-all rule (`"*"` → `"*"`), `tag:lookoutauto` matches it and gets your whole tailnet. Same warning as PlexAuto.

The Frigate server's firewall must accept those ports on `tailscale0`. Your phones already use 8971 and 8554 over Tailscale, and 8562 was opened for reostream, so this should already be true.

## 2. Build (GitHub Actions)

Every push to `main` builds the Tailscale library with gomobile, then the app. Artifacts: debug APK, and with signing secrets, a release APK and the `.aab` for Play.

Signing (once). Use a **new** key, not PlexAuto's:

```powershell
keytool -genkeypair -v -keystore lookoutauto-release.jks -alias lookoutauto -keyalg RSA -keysize 4096 -validity 10000
[Convert]::ToBase64String([IO.File]::ReadAllBytes("lookoutauto-release.jks")) | Set-Clipboard
```

Repo secrets: `LOOKOUTAUTO_KEYSTORE_B64`, `LOOKOUTAUTO_KEYSTORE_PASSWORD`, `LOOKOUTAUTO_KEY_ALIAS` (`lookoutauto`), `LOOKOUTAUTO_KEY_PASSWORD`. Keep the `.jks` in Vaultwarden and out of zips (`.gitignore` already excludes it).

`tsbridge/go.mod` and `go.sum` are PlexAuto's, unchanged apart from the module name, so the dependency pins are identical.

## 3. Google Play (internal testing)

1. Play Console → **Create app** → "Lookout" (package `org.applebush.lookoutauto`).
2. **Test and release → Advanced settings → Form factors → Android Automotive OS**, then use the **Automotive OS internal testing** track, as with PlexAuto.
3. Upload the `.aab`, add yourself (and Debbie) as testers, and install from Play in each car.

## 4. Set up each car (parked, with your phone)

1. Open **Lookout** from the car's app grid.
2. **Car name** (`lookout-blazer`, `lookout-equinox`) and **Frigate server's Tailscale address** (`100.110.130.114`) → **Connect with phone**.
3. Scan the QR code, sign in to Tailscale with your **admin** account, approve. The car joins as `tag:lookoutauto`. (Fallback: paste an auth key that's Reusable, Pre-approved, tagged `tag:lookoutauto`.)
4. Sign in to Frigate: the URL is prefilled as `https://100.110.130.114:8971`. Use **Advanced → Fetch fingerprint**, check it matches your phone's, pin it, and sign in with a viewer account.
5. **Settings → Live video:** restream username/password, and the reostream password for battery cameras, same as the phone.

**Check it won't expire:** Tailscale admin → Machines → the car should show `tag:lookoutauto` and **Expiry disabled**.

**Removing a car:** Settings → Tailscale → **Remove this car from the tailnet**, then delete it under Machines.

## Emulator

Android Studio → Device Manager → **Automotive (1024p landscape)**, Android 14 x86_64. `adb install -r app-debug.apk`, open Lookout from the app grid, use the car name `lookout-emu`, and delete that node afterwards. Logs: `adb logcat -s LookoutAuto/Tunnel GoLog`.

## Data use

Live video now runs on the car's cellular connection, at the bitrate of each camera's go2rtc restream. If your car's data plan is limited, keep an eye on usage.
