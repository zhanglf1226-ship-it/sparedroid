package io.github.tonieeie.sparedroid

/** Pure, JVM-testable classifier for WeChat image and document bubbles in chat viewports. */
internal object MediaBubble {
    enum class Kind { IMAGE, DOCUMENT }

    data class Candidate(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val kind: Kind,
        val label: String,
    )

    private val IMAGE_DESCS = setOf("图片", "Image", "查看图片", "图片消息")
    private val DOC_EXT_RE = Regex("""^.+\.(pdf|docx?|xlsx?|pptx?|txt|md)$""", RegexOption.IGNORE_CASE)

    /** Returns true if a visible node is a chat image bubble (strictly excluding avatars and chrome). */
    fun isImageBubble(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        className: String?,
        contentDescription: String?,
        clickable: Boolean,
        screenWidth: Int,
        headerBottom: Int,
        composerTop: Int,
    ): Boolean {
        val w = right - left
        val h = bottom - top
        if (w <= 0 || h <= 0 || top < headerBottom || bottom > composerTop) return false
        // Exclude full-screen backgrounds/containers.
        if (w >= screenWidth - 40 && h >= 1200) return false
        // Exclude incoming (left) and outgoing (right) square avatars.
        val isSquareAvatar = w in 55..185 && kotlin.math.abs(w - h) <= 16 &&
            (right <= 220 || left >= screenWidth - 220)
        if (isSquareAvatar) return false
        val desc = contentDescription?.trim().orEmpty()
        if (desc.endsWith("头像") || desc.endsWith("profile photo", ignoreCase = true)) return false
        if (desc in IMAGE_DESCS && w >= 100 && h >= 80) return true
        val cls = className?.substringAfterLast('.').orEmpty()
        return clickable && cls.endsWith("ImageView") && w >= 160 && h >= 110
    }

    /** Returns true if a visible chat text label names an attached document file. */
    fun isDocumentLabel(text: String?): Boolean {
        val t = text?.trim().orEmpty()
        return t.length in 5..160 && DOC_EXT_RE.matches(t)
    }

    /** Deduplicate nested/overlapping views representing the same bubble. */
    fun dedupOverlapping(candidates: List<Candidate>): List<Candidate> {
        val sorted = candidates.sortedWith(compareBy<Candidate> { it.top }.thenBy { it.left })
        val kept = mutableListOf<Candidate>()
        for (cand in sorted) {
            val dup = kept.any { prev ->
                prev.kind == cand.kind && overlapRatio(prev, cand) >= 0.6
            }
            if (!dup) kept.add(cand)
        }
        return kept
    }

    private fun overlapRatio(a: Candidate, b: Candidate): Double {
        val ix = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0)
        val iy = (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0)
        val inter = ix.toDouble() * iy.toDouble()
        val areaA = ((a.right - a.left).coerceAtLeast(0).toDouble() * (a.bottom - a.top).coerceAtLeast(0))
        val areaB = ((b.right - b.left).coerceAtLeast(0).toDouble() * (b.bottom - b.top).coerceAtLeast(0))
        val minArea = minOf(areaA, areaB)
        return if (minArea <= 0.0) 0.0 else inter / minArea
    }

    /** Select up to [maxCount] (clamped 1..3) most recent bubbles at or above [triggerBottomY]. */
    fun selectRecent(
        candidates: List<Candidate>,
        maxCount: Int,
        triggerBottomY: Int = Int.MAX_VALUE,
    ): List<Candidate> {
        val limit = maxCount.coerceIn(1, 3)
        val maxBottom = if (triggerBottomY > Int.MAX_VALUE - 40) Int.MAX_VALUE else triggerBottomY + 40
        val filtered = dedupOverlapping(candidates)
            .filter { it.bottom <= maxBottom }
            .sortedWith(compareBy<Candidate> { it.top }.thenBy { it.left })
        return if (filtered.size <= limit) filtered else filtered.takeLast(limit)
    }
}
