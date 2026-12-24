package com.vertdl.downloader.ui

import com.vertdl.downloader.data.model.SourceType
import com.vertdl.downloader.data.model.StreamQualityOption
import com.vertdl.downloader.engine.protocol.YtDlpEngine
import com.vertdl.downloader.engine.resolver.ResolvedMedia
import com.vertdl.downloader.ui.components.advancedSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AddDialogStateTest {

    private val checked = AddDialogState(
        isVisible = true,
        url = "https://example.com/first.zip",
        resolvedItems = listOf(
            ResolvedMedia(
                originalUrl = "https://example.com/first.zip",
                directUrl = "https://example.com/first.zip",
                fileName = "first.zip",
                totalBytes = 1024L,
                supportsRange = true,
                mimeType = "application/zip",
                headers = emptyMap(),
                sourceType = SourceType.DIRECT
            )
        ),
        editableFileName = "first.zip",
        selectedQuality = StreamQualityOption(id = "a", label = "A", url = "https://example.com/first-stream")
    )

    @Test
    fun switchingLinkDropsDetailsOfThePreviousOne() {
        val next = checked.withUrl("https://example.com/second.zip")
        assertEquals("https://example.com/second.zip", next.url)
        assertTrue(next.resolvedItems.isEmpty())
        assertEquals("", next.editableFileName)
        assertNull(next.selectedQuality)
        assertFalse(next.isProbing)
    }

    @Test
    fun switchingLinkKeepsANameTheUserTyped() {
        val next = checked.copy(editableFileName = "mine.zip").withUrl("https://example.com/second.zip")
        assertEquals("mine.zip", next.editableFileName)
    }

    @Test
    fun switchingBetweenVideosKeepsTheChosenQuality() {
        val p720 = YtDlpEngine.defaultQualityPresets().first { it.id == "720p" }
        val first = AddDialogState(url = "https://www.youtube.com/watch?v=aaaaaaaaaaa", selectedQuality = p720)
        assertEquals(p720, first.withUrl("https://www.youtube.com/watch?v=bbbbbbbbbbb").selectedQuality)
        assertEquals("best", checked.withUrl("https://www.youtube.com/watch?v=bbbbbbbbbbb").selectedQuality?.id)
    }

    @Test
    fun sameLinkKeepsItsDetails() {
        assertEquals(checked, checked.copy(probeError = "x").withUrl(checked.url))
    }

    @Test
    fun foldedAdvancedOptionsAreStillNamed() {
        assertEquals("Name, folder, audio, proxy", advancedSummary(checked))
        assertEquals(
            "Named mine.zip • Converts to M4A, deletes video • 6 connections",
            advancedSummary(
                checked.copy(
                    editableFileName = "mine.zip",
                    autoConvert = true,
                    deleteVideoAfterConvert = true,
                    threadCount = 6
                )
            )
        )
    }
}
