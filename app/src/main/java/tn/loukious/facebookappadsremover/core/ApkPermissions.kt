package tn.loukious.facebookappadsremover.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Writes a copy of an APK with [SharedPermissions] renamed in its manifest, to
 * be patched with LSPatch or NPatch afterwards.
 *
 * Everything else keeps its bytes and its place: the new manifest goes behind
 * the last entry and the list of contents points to it. The original signature
 * stays in the file too. It no longer fits, but the patchers read Meta's
 * certificate from it, to show it to Facebook, and sign the result themselves.
 */
object ApkPermissions {
    class NotSuitable(message: String) : IOException(message)

    private const val MANIFEST = "AndroidManifest.xml"
    private const val END = 0x06054b50
    private const val CONTENTS = 0x02014b50
    private const val ENTRY = 0x04034b50
    private const val LARGEST_MANIFEST = 32 * 1024 * 1024
    private val SIGNATURE_MAGIC = "APK Sig Block 42".toByteArray(Charsets.US_ASCII)

    fun rename(apk: FileChannel, out: OutputStream) {
        val end = findEnd(apk)
        val count = end.getShort(10).toInt() and 0xffff
        val contentsAt = end.getInt(16).toLong() and 0xffffffffL
        val contents = read(apk, contentsAt, end.getInt(12))
        val manifestAt = findManifest(contents, count)
        val manifest = renameIn(readManifest(apk, contents, manifestAt))

        val signatureAt = contentsAt - signatureSize(apk, contentsAt)
        copy(apk, 0, signatureAt, out)

        val name = MANIFEST.toByteArray(Charsets.US_ASCII)
        val packed = deflate(manifest)
        val crc = CRC32().apply { update(manifest) }.value.toInt()
        val entry = buffer(30 + name.size)
        entry.putInt(ENTRY).putShort(20).putShort(0).putShort(8)
            .putInt(contents.getInt(manifestAt + 12))  // date and time
            .putInt(crc).putInt(packed.size).putInt(manifest.size).putShort(name.size.toShort()).putShort(0).put(name)
        out.write(entry.array())
        out.write(packed)
        copy(apk, signatureAt, contentsAt - signatureAt, out)

        contents.putShort(manifestAt + 6, 20).putShort(manifestAt + 8, 0).putShort(manifestAt + 10, 8)
        contents.putInt(manifestAt + 16, crc).putInt(manifestAt + 20, packed.size).putInt(manifestAt + 24, manifest.size)
        contents.putInt(manifestAt + 42, unsigned(signatureAt))
        out.write(contents.array())
        end.putInt(16, unsigned(contentsAt + entry.capacity() + packed.size))
        out.write(end.array())
    }

    /** The manifest with the names replaced; they are as long as before. */
    internal fun renameIn(manifest: ByteArray): ByteArray {
        val result = manifest.copyOf()
        for ((old, new) in SharedPermissions.RENAMED) {
            check(old.length == new.length)
            val found = replace(result, utf16(old), utf16(new)) + replace(result, utf8(old), utf8(new))
            if (found != 1 && old == SharedPermissions.COMMUNICATION) {
                throw NotSuitable(
                    if (replaceable(manifest, new)) "This APK was already prepared" else "This isn't an original Facebook APK",
                )
            }
        }
        return result
    }

    private fun replaceable(manifest: ByteArray, name: String) =
        indexOf(manifest, utf16(name), 0) >= 0 || indexOf(manifest, utf8(name), 0) >= 0

    /** A whole string of a binary manifest: its length, the text and a zero. */
    private fun utf16(text: String): ByteArray =
        buffer(text.length * 2 + 4).putShort(text.length.toShort()).put(text.toByteArray(Charsets.UTF_16LE)).putShort(0).array()

    private fun utf8(text: String): ByteArray =
        byteArrayOf(text.length.toByte(), text.length.toByte()) + text.toByteArray(Charsets.US_ASCII) + 0

    private fun replace(data: ByteArray, old: ByteArray, new: ByteArray): Int {
        var found = 0
        var at = indexOf(data, old, 0)
        while (at >= 0) {
            new.copyInto(data, at)
            ++found
            at = indexOf(data, old, at + old.size)
        }
        return found
    }

    private fun indexOf(data: ByteArray, wanted: ByteArray, from: Int): Int =
        (from..data.size - wanted.size).firstOrNull { at -> wanted.indices.all { data[at + it] == wanted[it] } } ?: -1

    // ---- Zip -----------------------------------------------------------------

    private fun findEnd(apk: FileChannel): ByteBuffer {
        val size = minOf(apk.size(), 22L + 0xffff).toInt()
        if (size < 22) throw NotSuitable("This isn't an APK")
        val tail = read(apk, apk.size() - size, size)
        for (at in size - 22 downTo 0) {
            if (tail.getInt(at) != END || (tail.getShort(at + 20).toInt() and 0xffff) != size - 22 - at) continue
            return buffer(size - at).also { it.put(tail.array(), at, size - at) }
        }
        throw NotSuitable("This isn't an APK")
    }

    /** Offset of the manifest's record in the list of contents. */
    private fun findManifest(contents: ByteBuffer, count: Int): Int {
        var at = 0
        repeat(count) {
            if (at + 46 > contents.capacity() || contents.getInt(at) != CONTENTS) throw NotSuitable("This APK is damaged")
            val name = contents.getShort(at + 28).toInt() and 0xffff
            if (name == MANIFEST.length && String(contents.array(), at + 46, name, Charsets.US_ASCII) == MANIFEST) return at
            at += 46 + name + (contents.getShort(at + 30).toInt() and 0xffff) + (contents.getShort(at + 32).toInt() and 0xffff)
        }
        throw NotSuitable("This APK has no manifest. If the download is a bundle, unpack it and choose base.apk")
    }

    private fun readManifest(apk: FileChannel, contents: ByteBuffer, record: Int): ByteArray {
        val packed = contents.getInt(record + 20)
        val size = contents.getInt(record + 24)
        if (packed !in 1..LARGEST_MANIFEST || size !in 1..LARGEST_MANIFEST) throw NotSuitable("This APK is damaged")
        val at = contents.getInt(record + 42).toLong() and 0xffffffffL
        val header = read(apk, at, 30)
        val skip = 30 + (header.getShort(26).toInt() and 0xffff) + (header.getShort(28).toInt() and 0xffff)
        val data = read(apk, at + skip, packed).array()
        if (contents.getShort(record + 10).toInt() == 0) return data
        val inflater = Inflater(true)
        try {
            inflater.setInput(data)
            val result = ByteArray(size)
            var done = 0
            while (done < size) {
                val read = inflater.inflate(result, done, size - done)
                if (read == 0) throw NotSuitable("This APK is damaged")
                done += read
            }
            return result
        } finally {
            inflater.end()
        }
    }

    private fun signatureSize(apk: FileChannel, contentsAt: Long): Long {
        if (contentsAt < 32) return 0
        val footer = read(apk, contentsAt - 24, 24)
        if (!footer.array().copyOfRange(8, 24).contentEquals(SIGNATURE_MAGIC)) {
            throw NotSuitable("This APK has no original signature. Use an unmodified one")
        }
        val size = footer.getLong(0) + 8
        if (size !in 32..contentsAt) throw NotSuitable("This APK is damaged")
        return size
    }

    private fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        try {
            deflater.setInput(data)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val part = ByteArray(64 * 1024)
            while (!deflater.finished()) out.write(part, 0, deflater.deflate(part))
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun buffer(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun read(apk: FileChannel, at: Long, size: Int): ByteBuffer {
        if (size < 0 || at < 0 || at + size > apk.size()) throw NotSuitable("This APK is damaged")
        val data = buffer(size)
        while (data.hasRemaining()) if (apk.read(data, at + data.position()) < 0) throw NotSuitable("This APK is damaged")
        data.clear()
        return data
    }

    private fun copy(apk: FileChannel, from: Long, size: Long, out: OutputStream) {
        val part = ByteBuffer.allocate(1024 * 1024)
        var at = from
        while (at < from + size) {
            part.clear().limit(minOf(part.capacity().toLong(), from + size - at).toInt())
            val read = apk.read(part, at)
            if (read <= 0) throw NotSuitable("This APK is damaged")
            out.write(part.array(), 0, read)
            at += read
        }
    }

    private fun unsigned(value: Long): Int {
        if (value > 0xffffffffL) throw NotSuitable("This APK is too large")
        return value.toInt()
    }
}
