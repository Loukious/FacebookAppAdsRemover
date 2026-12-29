package tn.loukious.facebookappadsremover.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ApkPermissionsTest {
    private val names = SharedPermissions.NAMES

    /** The strings of a manifest as UTF-16, each with its length and a zero. */
    private fun manifest(strings: List<String>): ByteArray {
        val data = ByteBuffer.allocate(strings.sumOf { it.length * 2 + 4 }).order(ByteOrder.LITTLE_ENDIAN)
        for (text in strings) data.putShort(text.length.toShort()).put(text.toByteArray(Charsets.UTF_16LE)).putShort(0)
        return data.array()
    }

    private fun apk(manifest: ByteArray, signed: Boolean = true): File {
        val file = File.createTempFile("test", ".apk").apply { deleteOnExit() }
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, data) in listOf("classes.dex" to ByteArray(5000) { it.toByte() }, "AndroidManifest.xml" to manifest, "a.txt" to "x".toByteArray())) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
            }
        }
        if (!signed) return file
        val bytes = file.readBytes()
        val end = bytes.size - 22
        val contentsAt = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(end + 16)
        val block = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        block.putLong(56).position(40)
        block.putLong(56).put("APK Sig Block 42".toByteArray())
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(end + 16, contentsAt + 64)
        file.writeBytes(bytes.copyOfRange(0, contentsAt) + block.array() + bytes.copyOfRange(contentsAt, bytes.size))
        return file
    }

    private fun prepared(source: File): File {
        val result = File.createTempFile("result", ".apk").apply { deleteOnExit() }
        FileInputStream(source).channel.use { input -> result.outputStream().use { ApkPermissions.rename(input, it) } }
        return result
    }

    @Test
    fun `new names are as long as the old ones`() {
        for ((old, new) in SharedPermissions.RENAMED) assertEquals(old.length, new.length)
    }

    @Test
    fun `renames whole names and leaves everything else`() {
        val others = listOf("com.facebook.katana", names[0] + ".MORE", "com.facebook.katana.provider.ACCESS")
        val source = apk(manifest(others + names))
        ZipFile(prepared(source)).use { zip ->
            assertEquals(3, zip.size())
            assertArrayEquals(
                manifest(others + names.map(SharedPermissions.RENAMED::getValue)),
                zip.getInputStream(zip.getEntry("AndroidManifest.xml")).readBytes(),
            )
            assertArrayEquals(ByteArray(5000) { it.toByte() }, zip.getInputStream(zip.getEntry("classes.dex")).readBytes())
            assertEquals("x", zip.getInputStream(zip.getEntry("a.txt")).readBytes().decodeToString())
        }
    }

    @Test
    fun `renames utf-8 names`() {
        val old = names[0]
        fun utf8(text: String) = byteArrayOf(text.length.toByte(), text.length.toByte()) + text.toByteArray() + 0
        assertArrayEquals(utf8(SharedPermissions.RENAMED.getValue(old)), ApkPermissions.renameIn(utf8(old)))
    }

    @Test
    fun `refuses other files`() {
        val fine = manifest(names)
        val messages = listOf(
            apk(manifest(listOf("com.example"))), prepared(apk(fine)), apk(fine, signed = false),
            File.createTempFile("test", ".txt").apply { deleteOnExit(); writeText("hello") },
        ).map { assertThrows(ApkPermissions.NotSuitable::class.java) { prepared(it) }.message!! }
        assertTrue(messages[0], "original Facebook" in messages[0])
        assertTrue(messages[1], "already" in messages[1])
        assertTrue(messages[2], "signature" in messages[2])
        assertTrue(messages[3], "isn't an APK" in messages[3])
    }

    /** With FACEBOOK_APK and PREPARED_APK set, for checking the result with other tools. */
    @Test
    fun `prepares a real apk`() {
        val source = System.getenv("FACEBOOK_APK")
        val target = System.getenv("PREPARED_APK")
        assumeTrue(source != null && target != null)
        FileInputStream(source!!).channel.use { input -> File(target!!).outputStream().buffered().use { ApkPermissions.rename(input, it) } }
    }
}
