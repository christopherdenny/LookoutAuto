package org.applebush.lookout.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// ---- /api/stats ------------------------------------------------------------

@Serializable
data class Stats(
    val cameras: Map<String, CameraStats> = emptyMap(),
    val detectors: Map<String, DetectorStats> = emptyMap(),
    val service: ServiceStats = ServiceStats(),
)

@Serializable
data class CameraStats(
    @SerialName("camera_fps") val cameraFps: Double = 0.0,
    @SerialName("process_fps") val processFps: Double = 0.0,
    @SerialName("skipped_fps") val skippedFps: Double = 0.0,
    @SerialName("detection_fps") val detectionFps: Double = 0.0,
) {
    val online: Boolean get() = cameraFps > 0.0
    val connection: String
        get() = when {
            cameraFps <= 0.0 -> "unusable"
            skippedFps > cameraFps * 0.25 -> "poor"
            skippedFps > 0.0 -> "fair"
            else -> "excellent"
        }
}

@Serializable
data class DetectorStats(
    @SerialName("inference_speed") val inferenceSpeed: Double = 0.0,
)

@Serializable
data class ServiceStats(
    val uptime: Long = 0,
    val version: String = "",
    @SerialName("latest_version") val latestVersion: String? = null,
)

// ---- /api/review -------------------------------------------------------------

@Serializable
data class ReviewItem(
    val id: String,
    val camera: String,
    @SerialName("start_time") val startTime: Double,
    @SerialName("end_time") val endTime: Double? = null,
    val severity: String = "alert",
    @SerialName("has_been_reviewed") val hasBeenReviewed: Boolean = false,
    @SerialName("thumb_path") val thumbPath: String = "",
    val data: ReviewData = ReviewData(),
) {
    val title: String
        get() = (data.subLabels.ifEmpty { data.objects } + data.audio)
            .map { it.removeSuffix("-verified") }
            .distinct()
            .joinToString(", ") { it.prettyName() }
            .ifEmpty { "Activity" }

    val durationSeconds: Long? get() = endTime?.let { (it - startTime).toLong().coerceAtLeast(0) }

    /**
     * Frigate GenAI review summary, if enabled. Field names have varied between Frigate versions,
     * so take the first sensible text field found in the metadata.
     */
    val aiSummary: String?
        get() = data.metadata?.let { m ->
            listOf("title", "short_summary", "shortSummary", "scene", "description").firstNotNullOfOrNull { k ->
                (m[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
            }?.shortAi()
        }
}

@Serializable
data class ReviewData(
    val objects: List<String> = emptyList(),
    val detections: List<String> = emptyList(),
    val zones: List<String> = emptyList(),
    val audio: List<String> = emptyList(),
    @SerialName("sub_labels") val subLabels: List<String> = emptyList(),
    val metadata: JsonObject? = null,
)

@Serializable
data class ReviewedBody(val ids: List<String>)

// ---- /api/events ------------------------------------------------------------

@Serializable
data class FrigateEvent(
    val id: String,
    val label: String,
    val camera: String,
    @SerialName("start_time") val startTime: Double,
    @SerialName("end_time") val endTime: Double? = null,
    @SerialName("has_clip") val hasClip: Boolean = false,
    @SerialName("has_snapshot") val hasSnapshot: Boolean = false,
    @SerialName("top_score") val topScore: Double? = null,
    @SerialName("sub_label") val subLabel: JsonElement? = null,
    val data: EventData? = null,
) {
    /** Score lives in different places depending on Frigate version. */
    val score: Double? get() = data?.topScore ?: topScore ?: data?.score

    /** Frigate GenAI object description, if enabled and generated. */
    val aiDescription: String? get() = data?.description?.trim()?.takeIf { it.isNotEmpty() }?.shortAi()
    val durationSeconds: Long? get() = endTime?.let { (it - startTime).toLong().coerceAtLeast(0) }
}

@Serializable
data class EventData(
    val score: Double? = null,
    @SerialName("top_score") val topScore: Double? = null,
    val description: String? = null,
)

// ---- /ws (Frigate websocket) ---------------------------------------------------

@Serializable
data class WsMessage(val topic: String = "", val payload: JsonElement? = null)

/** Same shape as Frigate's MQTT frigate/reviews topic: type is "new", "update" or "end". */
@Serializable
data class ReviewUpdate(val type: String = "", val after: ReviewItem? = null)

// ---- /api/login -------------------------------------------------------------

@Serializable
data class LoginBody(val user: String, val password: String)

fun String.prettyName(): String =
    replace('_', ' ').split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

/** Max characters shown for an AI description. Frigate's prompt asks for less; this is the backstop. */
const val AI_MAX_CHARS = 80

/** First sentence only, capped at [AI_MAX_CHARS] on a word boundary. */
fun String.shortAi(): String {
    val first = Regex("^(.+?[.!?])(\\s|$)").find(this)?.groupValues?.get(1) ?: this
    if (first.length <= AI_MAX_CHARS) return first
    val cut = first.take(AI_MAX_CHARS - 1)
    return cut.substring(0, cut.lastIndexOf(' ').takeIf { it > 40 } ?: cut.length).trimEnd(',', ';', ' ') + "…"
}
