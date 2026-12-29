package tn.loukious.facebookappadsremover.hooks

import android.media.ExifInterface
import android.os.Build
import java.io.File
import java.io.RandomAccessFile

/**
 * Decides which files can be uploaded untouched, and blanks the place they were
 * taken at in a copy: re-encoding would have dropped it. Nothing is encoded again.
 */
internal object OriginalUpload {
    enum class Kind { PHOTO, VIDEO }

    private const val FOLDER = "fbar_upload"
    private const val KEEP_MS = 6L * 60 * 60 * 1000
    private const val MAX_MOOV_BYTES = 64L * 1024 * 1024
    private const val MOOV = 0x6d6f6f76

    /** `+48.8584+002.2945/`, as cameras write it into a video's header. */
    private val VIDEO_LOCATION = Regex("[+-][0-9]{2,6}(\\.[0-9]+)?[+-][0-9]{3,7}(\\.[0-9]+)?([+-][0-9]+(\\.[0-9]+)?)?(CRS[A-Za-z0-9_]+)?/")
    private val ISO_PICTURES = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1", "avif", "avis")
    private val GPS_TAGS: List<String> by lazy {
        ExifInterface::class.java.fields.filter { it.name.startsWith("TAG_GPS_") && it.type == String::class.java }
            .mapNotNull { runCatching { it.get(null) as? String }.getOrNull() }
    }

    /**
     * By content, not by name. Null for everything that Facebook had better
     * convert: HEIC and AVIF photos, GIFs, and videos other than MP4 and MOV.
     */
    fun kindOf(head: ByteArray): Kind? {
        fun has(at: Int, text: String) = head.size >= at + text.length && text.indices.all { head[at + it] == text[it].code.toByte() }
        return when {
            has(4, "ftyp") -> if (String(head, 8, minOf(4, head.size - 8), Charsets.ISO_8859_1) in ISO_PICTURES) null else Kind.VIDEO
            head.size >= 3 && head[0] == 0xff.toByte() && head[1] == 0xd8.toByte() && head[2] == 0xff.toByte() -> Kind.PHOTO
            has(1, "PNG") -> Kind.PHOTO
            has(0, "RIFF") && has(8, "WEBP") -> Kind.PHOTO
            else -> null
        }
    }

    fun kindOf(file: File): Kind? = kindOf(ByteArray(16).let { head -> file.inputStream().use { head.copyOf(maxOf(it.read(head), 0)) } })

    /** Why Facebook should handle this file itself, or null if it can go out as it is. */
    fun objection(file: File, kind: Kind, cache: File): String? = when {
        !file.isFile || file.length() == 0L -> "unreadable"
        kindOf(file) != kind -> "a format that Facebook has to convert"
        !hasLocation(file, kind) -> null
        kind == Kind.PHOTO && (Build.VERSION.SDK_INT < 29 || !isJpeg(file)) -> "its location can't be removed"
        cache.usableSpace < file.length() * 2 -> "no space for a copy without its location"
        else -> null
    }

    private fun isJpeg(file: File) = file.inputStream().use { it.read() == 0xff }

    private fun hasLocation(file: File, kind: Kind): Boolean = when (kind) {
        Kind.PHOTO -> ExifInterface(file.path).let { exif -> GPS_TAGS.any { exif.getAttribute(it) != null } }
        Kind.VIDEO -> RandomAccessFile(file, "r").use { video -> videoLocations(video) { _, _ -> } }
    }

    /** An empty file for a copy of [file]; [deleteOld] removes it later. */
    fun newFile(file: File, cache: File): File =
        File.createTempFile("send", ".${file.extension.ifEmpty { "tmp" }}", File(cache, FOLDER).apply { mkdirs() })

    /** [file] itself, or a copy of the same length without its location. */
    fun withoutLocation(file: File, kind: Kind, cache: File): File {
        if (!hasLocation(file, kind)) return file
        val copy = newFile(file, cache)
        try {
            file.copyTo(copy, overwrite = true)
            blankLocation(copy, kind)
            check(copy.length() == file.length() && !hasReadableLocation(copy, kind)) { "location still there" }
            return copy
        } catch (e: Throwable) {
            copy.delete()
            throw e
        }
    }

    /** Overwrites only the bytes of the location, so every other offset in the file stays valid. */
    fun blankLocation(file: File, kind: Kind) {
        RandomAccessFile(file, "rw").use { target ->
            when (kind) {
                Kind.PHOTO -> {
                    if (Build.VERSION.SDK_INT < 29) error("Android doesn't say where the location is")
                    val exif = ExifInterface(file.path)
                    for (tag in GPS_TAGS.filter { exif.getAttribute(it) != null }) {
                        val (at, length) = checkNotNull(exif.getAttributeRange(tag)) { "location not found in the file" }
                        check(at > 0 && length in 1..4096 && at + length <= target.length()) { "implausible location" }
                        target.seek(at)
                        target.write(ByteArray(length.toInt()))
                    }
                }
                Kind.VIDEO -> videoLocations(target) { at, text ->
                    target.seek(at)
                    target.write(text.replace(Regex("[0-9]"), "0").toByteArray(Charsets.ISO_8859_1))
                }
            }
        }
    }

    private fun hasReadableLocation(file: File, kind: Kind): Boolean {
        if (kind == Kind.VIDEO) return false
        val place = FloatArray(2)
        @Suppress("DEPRECATION")
        return ExifInterface(file.path).getLatLong(place) && place.any { !it.isNaN() && it != 0f }
    }

    /** Calls [each] with every location in a video's header box; false if there is none. */
    internal fun videoLocations(file: RandomAccessFile, each: (Long, String) -> Unit): Boolean {
        var at = 0L
        while (at + 8 <= file.length()) {
            file.seek(at)
            var size = file.readInt().toLong() and 0xffffffffL
            val type = file.readInt()
            var header = 8L
            if (size == 1L) {
                size = file.readLong()
                header = 16
            } else if (size == 0L) {
                size = file.length() - at
            }
            check(size >= header && at + size <= file.length()) { "damaged video" }
            if (type == MOOV) {
                check(size <= MAX_MOOV_BYTES) { "video header too large" }
                val body = ByteArray((size - header).toInt())
                file.readFully(body)
                val found = VIDEO_LOCATION.findAll(String(body, Charsets.ISO_8859_1)).filter { match -> match.value.any { it in '1'..'9' } }.toList()
                for (match in found) each(at + header + match.range.first, match.value)
                return found.isNotEmpty()
            }
            at += size
        }
        return false
    }

    /** Copies left behind by uploads that are long finished. */
    fun deleteOld(cache: File) {
        val now = System.currentTimeMillis()
        File(cache, FOLDER).listFiles().orEmpty().filter { now - it.lastModified() > KEEP_MS }.forEach { it.delete() }
    }
}
