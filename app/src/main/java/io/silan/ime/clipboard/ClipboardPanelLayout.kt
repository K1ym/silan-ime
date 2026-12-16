package io.silan.ime.clipboard

/**
 * Pure partitioning of clipboard entries across the two thumb blocks on tablet split landscape.
 *
 * Items flow column-major: left block first (pinned then recent), then right block, keeping both
 * blocks balanced so both thumbs reach items without crossing the center gap.
 */
data class SplitClipboardPartition(
    val leftPinned: List<ClipboardEntry>,
    val leftRecent: List<ClipboardEntry>,
    val rightPinned: List<ClipboardEntry>,
    val rightRecent: List<ClipboardEntry>,
)

fun partitionSplitClipboardItems(
    pinned: List<ClipboardEntry>,
    recent: List<ClipboardEntry>,
): SplitClipboardPartition {
    val total = pinned.size + recent.size
    if (total == 0) {
        return SplitClipboardPartition(emptyList(), emptyList(), emptyList(), emptyList())
    }
    val leftTarget = if (total == 1) 1 else (total + 1) / 2
    val pinnedOnLeft = minOf(pinned.size, leftTarget)
    val recentOnLeft = (leftTarget - pinnedOnLeft).coerceIn(0, recent.size)

    return SplitClipboardPartition(
        leftPinned = pinned.subList(0, pinnedOnLeft),
        leftRecent = recent.subList(0, recentOnLeft),
        rightPinned = pinned.subList(pinnedOnLeft, pinned.size),
        rightRecent = recent.subList(recentOnLeft, recent.size),
    )
}
