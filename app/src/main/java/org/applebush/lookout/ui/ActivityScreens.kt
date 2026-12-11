package org.applebush.lookout.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import org.applebush.lookout.data.FrigateEvent
import org.applebush.lookout.data.Repo
import org.applebush.lookout.data.ReviewItem
import org.applebush.lookout.data.prettyName

// ---- Reviews ------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewsScreen(repo: Repo, onOpenIncident: (reviewId: String) -> Unit) {
    val scope = rememberCoroutineScope()
    var severity by rememberSaveable { mutableStateOf("alert") }
    var showReviewed by rememberSaveable { mutableStateOf(false) }
    var camera by rememberSaveable { mutableStateOf<String?>(null) }
    val loader = rememberLoader(showReviewed, camera) {
        repo.reviews(severity = null, includeReviewed = showReviewed, camera = camera)
    }
    val all = loader.data.orEmpty()
    val shown = all.filter { it.severity == severity }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Reviews", fontWeight = FontWeight.SemiBold) },
                actions = {
                    IconButton(onClick = {
                        scope.launch {
                            runCatching { repo.markReviewed(shown.filterNot { it.hasBeenReviewed }.map { it.id }) }
                            loader.refresh()
                        }
                    }) { Icon(Icons.Outlined.DoneAll, "Mark all reviewed") }
                },
            )
        },
    ) { pad ->
        PullToRefreshBox(loader.loading, onRefresh = loader::refresh, modifier = Modifier.padding(pad)) {
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        listOf("alert" to "Alerts", "detection" to "Detections").forEachIndexed { i, (key, label) ->
                            SegmentedButton(
                                selected = severity == key,
                                onClick = { severity = key },
                                shape = SegmentedButtonDefaults.itemShape(i, 2),
                            ) { Text("$label (${all.count { it.severity == key }})") }
                        }
                    }
                    FilterRow(
                        options = repoCameras(all, camera),
                        selected = camera,
                        onSelect = { camera = it },
                        extra = {
                            FilterChip(showReviewed, { showReviewed = !showReviewed }, label = { Text("Show reviewed") })
                        },
                    )
                }
                if (loader.data == null) item { LoadingOrError(loader) }
                else if (shown.isEmpty()) item {
                    Text("All caught up.", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                shown.groupBy { epochToDay(it.startTime) }.forEach { (day, rows) ->
                    item(key = "h-$day") { SectionHeader(dayLabel(day)) }
                    items(rows, key = { it.id }) { r ->
                        ReviewRow(repo, r, onClick = {
                            scope.launch { if (!r.hasBeenReviewed) runCatching { repo.markReviewed(listOf(r.id)) } }
                            onOpenIncident(r.id)
                        })
                    }
                }
            }
        }
    }
}

private fun repoCameras(items: List<ReviewItem>, selected: String?) =
    (items.map { it.camera } + listOfNotNull(selected)).distinct().sorted()

@Composable
fun ReviewRow(repo: Repo, r: ReviewItem, onClick: () -> Unit) {
    ActivityCard(
        thumbUrl = repo.reviewThumbUrl(r),
        title = r.title,
        badge = { Text(r.severity.prettyName(), color = if (r.severity == "alert") AlertRed else MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold) },
        camera = r.camera,
        time = "${epochToTime(r.startTime)}${r.durationSeconds?.let { " · $it s" } ?: " · ongoing"}",
        unread = !r.hasBeenReviewed,
        onClick = onClick,
        description = r.aiSummary,
    )
}

// ---- Events -------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventsScreen(repo: Repo, onOpenClip: (url: String, title: String) -> Unit) {
    var camera by rememberSaveable { mutableStateOf<String?>(null) }
    var label by rememberSaveable { mutableStateOf<String?>(null) }
    val loader = rememberLoader(camera, label) { repo.events(camera = camera, label = label) }
    val events = loader.data.orEmpty()

    Scaffold(topBar = { TopAppBar(title = { Text("Events", fontWeight = FontWeight.SemiBold) }) }) { pad ->
        PullToRefreshBox(loader.loading, onRefresh = loader::refresh, modifier = Modifier.padding(pad)) {
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    FilterRow(
                        options = (events.map { it.camera } + listOfNotNull(camera)).distinct().sorted(),
                        selected = camera, onSelect = { camera = it },
                    )
                    FilterRow(
                        options = (events.map { it.label } + listOfNotNull(label)).distinct().sorted(),
                        selected = label, onSelect = { label = it }, allLabel = "All objects",
                    )
                }
                if (loader.data == null) item { LoadingOrError(loader) }
                events.groupBy { epochToDay(it.startTime) }.forEach { (day, rows) ->
                    item(key = "h-$day") { SectionHeader(dayLabel(day)) }
                    items(rows, key = { it.id }) { e -> EventRow(repo, e, onOpenClip) }
                }
            }
        }
    }
}

@Composable
private fun EventRow(repo: Repo, e: FrigateEvent, onOpenClip: (String, String) -> Unit) {
    ActivityCard(
        thumbUrl = repo.eventThumbUrl(e.id),
        title = e.label.prettyName(),
        badge = { e.score?.let { Text("${(it * 100).toInt()}%", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold) } },
        camera = e.camera,
        time = "${epochToTime(e.startTime)}${e.durationSeconds?.let { " · $it s" } ?: " · ongoing"}",
        unread = false,
        description = e.aiDescription,
        onClick = {
            if (e.hasClip) onOpenClip(repo.eventClipUrl(e.id), "${e.label.prettyName()} · ${e.camera.prettyName()}")
        },
    )
}

// ---- Shared -----------------------------------------------------------------

@Composable
private fun FilterRow(
    options: List<String>,
    selected: String?,
    onSelect: (String?) -> Unit,
    allLabel: String = "All cameras",
    extra: @Composable () -> Unit = {},
) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        extra()
        FilterChip(selected == null, { onSelect(null) }, label = { Text(allLabel) })
        options.forEach { o -> FilterChip(selected == o, { onSelect(if (selected == o) null else o) }, label = { Text(o.prettyName()) }) }
    }
}

@Composable
private fun ActivityCard(
    thumbUrl: String,
    title: String,
    badge: @Composable () -> Unit,
    camera: String,
    time: String,
    unread: Boolean,
    onClick: () -> Unit,
    description: String? = null,
) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = thumbUrl, contentDescription = title, contentScale = ContentScale.Crop,
                modifier = Modifier.size(width = 128.dp, height = 72.dp).clip(RoundedCornerShape(12.dp)),
            )
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(8.dp)); badge()
                }
                Text(camera.prettyName(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(time, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                description?.let {
                    Text(
                        it, style = MaterialTheme.typography.bodySmall, maxLines = 3,
                        fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                    )
                }
            }
            if (unread) Dot(GoodGreen)
        }
    }
}

