package tn.loukious.facebookappadsremover.hooks

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile

class OriginalUploadTest {
    private fun head(at: Int, text: String) = ByteArray(16).also { text.toByteArray(Charsets.ISO_8859_1).copyInto(it, at) }

    @Test fun knowsFormatsByContent() {
        assertEquals(OriginalUpload.Kind.VIDEO, OriginalUpload.kindOf(head(4, "ftypisom")))
        assertEquals(OriginalUpload.Kind.VIDEO, OriginalUpload.kindOf(head(4, "ftypqt  ")))
        assertNull(OriginalUpload.kindOf(head(4, "ftypheic")))
        assertEquals(OriginalUpload.Kind.PHOTO, OriginalUpload.kindOf(head(0, "\u00ff\u00d8\u00ff\u00e1")))
        assertEquals(OriginalUpload.Kind.PHOTO, OriginalUpload.kindOf(head(0, "\u0089PNG")))
        assertNull(OriginalUpload.kindOf(head(0, "GIF89a")))
        assertNull(OriginalUpload.kindOf(ByteArray(0)))
        assertNull(OriginalUpload.kindOf("ftyp".toByteArray()))
    }

    private fun box(type: String, body: ByteArray) = ByteArrayOutputStream().also {
        DataOutputStream(it).run { writeInt(body.size + 8); writeBytes(type); write(body) }
    }.toByteArray()

    private fun video(header: String) = File.createTempFile("test", ".mp4").apply {
        deleteOnExit()
        writeBytes(box("ftyp", "isom".toByteArray()) + box("mdat", "+12.3456+065.4321/".toByteArray()) + box("moov", header.toByteArray()))
    }

    @Test fun blanksOnlyTheLocationOfAVideo() {
        val file = video("udta©xyz+48.8584-002.2945+035.000/end 1.5")
        val before = file.readBytes()
        OriginalUpload.blankLocation(file, OriginalUpload.Kind.VIDEO)
        val expected = String(before, Charsets.ISO_8859_1).replace("+48.8584-002.2945+035.000/", "+00.0000-000.0000+000.000/")
        assertArrayEquals(expected.toByteArray(Charsets.ISO_8859_1), file.readBytes())
        RandomAccessFile(file, "r").use { assertFalse(OriginalUpload.videoLocations(it) { _, _ -> }) }
    }

    @Test fun videoWithoutLocation() {
        RandomAccessFile(video("nothing here"), "r").use { assertFalse(OriginalUpload.videoLocations(it) { _, _ -> }) }
        RandomAccessFile(video("+48.8584+002.2945/"), "r").use { assertTrue(OriginalUpload.videoLocations(it) { _, _ -> }) }
    }
}
