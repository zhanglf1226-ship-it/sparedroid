package io.github.tonieeie.sparedroid

import org.junit.Assert.*
import org.junit.Test

class MediaBubbleTest {
    @Test fun classifiesChatImagesWhileExcludingAvatarsHeaderAndComposer() {
        val w = 1200
        val headerBottom = 260
        val composerTop = 2320

        // Real incoming image bubble with desc="图片"
        assertTrue(
            MediaBubble.isImageBubble(190, 600, 650, 1100, "android.widget.ImageView", "图片", true, w, headerBottom, composerTop)
        )
        // Real clickable ImageView bubble without desc
        assertTrue(
            MediaBubble.isImageBubble(200, 800, 700, 1200, "android.widget.ImageView", null, true, w, headerBottom, composerTop)
        )
        // Left incoming avatar must be excluded
        assertFalse(
            MediaBubble.isImageBubble(36, 600, 166, 730, "android.widget.ImageView", "0xFehling头像", true, w, headerBottom, composerTop)
        )
        // Right outgoing avatar must be excluded
        assertFalse(
            MediaBubble.isImageBubble(1034, 600, 1164, 730, "android.widget.ImageView", "zzzlf头像", true, w, headerBottom, composerTop)
        )
        // Header icon and composer icon must be excluded
        assertFalse(
            MediaBubble.isImageBubble(950, 120, 1150, 240, "android.widget.ImageView", "图片", true, w, headerBottom, composerTop)
        )
        assertFalse(
            MediaBubble.isImageBubble(900, 2350, 1120, 2500, "android.widget.ImageView", "图片", true, w, headerBottom, composerTop)
        )
        // Full-screen background ImageView must be excluded
        assertFalse(
            MediaBubble.isImageBubble(0, 260, 1200, 2300, "android.widget.ImageView", null, true, w, headerBottom, composerTop)
        )
    }

    @Test fun selectsUpToThreeMostRecentBubblesInChronologicalOrder() {
        val items = listOf(
            MediaBubble.Candidate(200, 300, 600, 500, MediaBubble.Kind.IMAGE, "1"),
            MediaBubble.Candidate(200, 600, 600, 800, MediaBubble.Kind.IMAGE, "2"),
            MediaBubble.Candidate(200, 900, 600, 1100, MediaBubble.Kind.IMAGE, "3"),
            MediaBubble.Candidate(200, 1200, 600, 1400, MediaBubble.Kind.IMAGE, "4"),
        )
        val picked = MediaBubble.selectRecent(items, maxCount = 2)
        assertEquals(listOf("3", "4"), picked.map { it.label })

        val bounded = MediaBubble.selectRecent(items, maxCount = 5, triggerBottomY = 1100)
        assertEquals(listOf("1", "2", "3"), bounded.map { it.label })
    }

    @Test fun deduplicatesNestedOverlappingImageViews() {
        val outer = MediaBubble.Candidate(200, 600, 680, 1100, MediaBubble.Kind.IMAGE, "图片")
        val inner = MediaBubble.Candidate(205, 605, 675, 1095, MediaBubble.Kind.IMAGE, "图片")
        val second = MediaBubble.Candidate(200, 1200, 680, 1700, MediaBubble.Kind.IMAGE, "图片2")
        val picked = MediaBubble.selectRecent(listOf(outer, inner, second), maxCount = 3)
        assertEquals(2, picked.size)
        assertEquals(listOf("图片", "图片2"), picked.map { it.label })
    }

    @Test fun detectsDocumentFilenameLabels() {
        assertTrue(MediaBubble.isDocumentLabel("2026Q1研报.pdf"))
        assertTrue(MediaBubble.isDocumentLabel("财务模型.xlsx"))
        assertTrue(MediaBubble.isDocumentLabel("纪要.docx"))
        assertFalse(MediaBubble.isDocumentLabel("普通聊天消息"))
        assertFalse(MediaBubble.isDocumentLabel("script.sh"))
    }
}
