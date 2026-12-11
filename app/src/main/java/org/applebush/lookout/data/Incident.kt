package org.applebush.lookout.data

import org.applebush.lookout.alerts.AlertRules

/**
 * Frigate tracks each camera separately, so an "incident" is Lookout's best guess that several
 * cameras saw the same thing: same kind of object, on linked cameras, with no more than
 * [MAX_GAP_S] seconds between sightings. Recognized names (face recognition) must agree.
 */
data class Incident(val items: List<ReviewItem>) {
    val start: Double = items.minOf { it.startTime }
    val end: Double = items.maxOf { it.endTime ?: (System.currentTimeMillis() / 1000.0) }

    /** Cameras in the order the object first appeared on them, with that time. */
    val path: List<Pair<String, Double>> = items.sortedBy { it.startTime }
        .distinctBy { it.camera }
        .map { it.camera to it.startTime }

    val cameras: List<String> = path.map { it.first }

    /** Recognized people, e.g. "Deborah". Empty when nobody was recognized. */
    val names: List<String> = items.flatMap { it.data.subLabels }.map { it.removeSuffix("-verified") }.distinct()

    val labels: List<String> = items.flatMap { AlertRules.labelsOf(it) }.distinct()

    val title: String
        get() = (names.ifEmpty { labels }).joinToString(", ") { it.prettyName() }.ifEmpty { "Activity" }

    companion object {
        const val MAX_GAP_S = 45.0
        const val SEARCH_WINDOW_S = 180.0
        const val MAX_TILES = 4 // phones run out of hardware video decoders beyond this
    }
}

/** True if Lookout should treat cameras [a] and [b] as able to see the same moving object. */
fun linked(neighbors: Map<String, Set<String>>, a: String, b: String): Boolean =
    a == b || neighbors.isEmpty() || b in neighbors[a].orEmpty() || a in neighbors[b].orEmpty()

private fun ReviewItem.endOrNow() = endTime ?: (System.currentTimeMillis() / 1000.0)

private fun related(a: ReviewItem, b: ReviewItem, neighbors: Map<String, Set<String>>): Boolean {
    if (!linked(neighbors, a.camera, b.camera)) return false
    val la = AlertRules.labelsOf(a)
    val lb = AlertRules.labelsOf(b)
    if (la.isNotEmpty() && lb.isNotEmpty() && la.none { it in lb }) return false
    val na = a.data.subLabels.toSet()
    val nb = b.data.subLabels.toSet()
    if (na.isNotEmpty() && nb.isNotEmpty() && na.none { it in nb }) return false // two different named people
    val gap = maxOf(a.startTime, b.startTime) - minOf(a.endOrNow(), b.endOrNow())
    return gap <= Incident.MAX_GAP_S
}

/** Starting from one review, chains in every related review on linked cameras. */
suspend fun Repo.buildIncident(seed: ReviewItem): Incident {
    val candidates = runCatching {
        reviews(severity = null, includeReviewed = true, after = seed.startTime - Incident.SEARCH_WINDOW_S)
            .filter { it.startTime <= seed.endOrNow() + Incident.SEARCH_WINDOW_S }
    }.getOrDefault(emptyList())
    val nb = neighbors.value
    val picked = linkedMapOf(seed.id to seed)
    var grew = true
    while (grew) {
        grew = false
        for (c in candidates) {
            if (c.id in picked) continue
            if (picked.values.any { related(it, c, nb) }) {
                picked[c.id] = c
                grew = true
            }
        }
    }
    return Incident(picked.values.toList())
}
