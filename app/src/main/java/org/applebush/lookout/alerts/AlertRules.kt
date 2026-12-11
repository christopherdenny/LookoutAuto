package org.applebush.lookout.alerts

import kotlinx.serialization.Serializable
import org.applebush.lookout.data.ReviewItem

/**
 * User-editable alert rules. Cameras and objects are stored as *muted* sets so anything new
 * (a camera you add later, an object Frigate starts detecting) alerts by default.
 * Snoozes are epoch-millisecond deadlines; expired ones are simply ignored.
 */
@Serializable
data class AlertRules(
    val enabled: Boolean = false,
    val includeDetections: Boolean = false,
    val mutedCameras: Set<String> = emptySet(),
    val mutedLabels: Set<String> = emptySet(),
    val cooldownSeconds: Int = 60,
    val onlyUnknownPeople: Boolean = false,
    val snoozeAllUntil: Long = 0,
    val snoozedCameras: Map<String, Long> = emptyMap(),
) {
    fun isSnoozed(camera: String, now: Long = System.currentTimeMillis()): Boolean =
        now < snoozeAllUntil || now < (snoozedCameras[camera] ?: 0L)

    fun matches(r: ReviewItem, now: Long = System.currentTimeMillis()): Boolean {
        if (!enabled) return false
        if (r.severity != "alert" && !includeDetections) return false
        if (r.camera in mutedCameras) return false
        if (isSnoozed(r.camera, now)) return false
        val labels = labelsOf(r)
        val wanted = labels.filter { it !in mutedLabels }
        if (labels.isNotEmpty() && wanted.isEmpty()) return false
        // "Only unknown people": a person-only review whose face Frigate recognized is skipped.
        if (onlyUnknownPeople && wanted == listOf("person") && r.data.subLabels.isNotEmpty()) return false
        return true
    }

    /** A person with no recognized face yet: worth waiting a few seconds for face recognition. */
    fun needsFaceWait(r: ReviewItem): Boolean =
        onlyUnknownPeople && "person" in labelsOf(r) && r.data.subLabels.isEmpty()

    fun withoutExpiredSnoozes(now: Long = System.currentTimeMillis()) = copy(
        snoozeAllUntil = if (snoozeAllUntil > now) snoozeAllUntil else 0,
        snoozedCameras = snoozedCameras.filterValues { it > now },
    )

    companion object {
        fun labelsOf(r: ReviewItem): List<String> =
            (r.data.objects + r.data.audio).map { it.removeSuffix("-verified") }.distinct()
    }
}
