package tn.loukious.facebookappadsremover.hooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

@Suppress("unused")
class RawUploadHookTest {
    private enum class Mode { RAW, SEGMENTED_TRANSCODE }
    private class Entry(val settings: Any?, val mode: Mode, val streaming: Boolean)
    private class Size(val width: Int, val height: Int)
    private class Wanted(val ratio: Float, val a: Int, val b: Int)
    private class Result(val wanted: Wanted, val before: Size, val after: Size)

    @Test fun readsTheModeOfAnEntry() {
        assertEquals("RAW", RawUploadHook.modeOf(Entry(null, Mode.RAW, false)))
        assertEquals("SEGMENTED_TRANSCODE", RawUploadHook.modeOf(Entry("x", Mode.SEGMENTED_TRANSCODE, true)))
        assertNull(RawUploadHook.modeOf(null))
    }

    @Test fun reportsTheOriginalSize() {
        val before = Size(4000, 3000)
        val result = Result(Wanted(1f, 2048, 2048), before, Size(2048, 1536))
        RawUploadHook.useOriginalSize(result)
        assertSame(before, result.after)
        assertSame(before, result.before)
    }
}
