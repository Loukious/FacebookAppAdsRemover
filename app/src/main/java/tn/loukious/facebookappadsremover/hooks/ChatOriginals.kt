package tn.loukious.facebookappadsremover.hooks

import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import java.io.File

/**
 * Untouched copies of photos and videos for sending in chats. Always copies:
 * the sender treats the file as its own temporary one, and the input can be the
 * user's real file. A location is blanked, see [OriginalUpload].
 */
internal object ChatOriginals {
    /** Larger files are left to Facebook, which shrinks them to what it can send. */
    const val MAX_PHOTO_BYTES = 25_000_000L

    /** The server refuses more in encrypted chats: 97 MB went through, 110 MB didn't. */
    const val MAX_VIDEO_BYTES = 100_000_000L

    class Photo(val file: File, val width: Int, val height: Int)
    class Video(val file: File, val width: Int, val height: Int, val bitrate: Long, val seconds: Double)

    /** Null when Facebook should convert it, such as HEIC. The caller owns the file. */
    fun photo(source: File, cache: File): Photo? = copy(source, OriginalUpload.Kind.PHOTO, cache) { copy ->
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(copy.path, options)
        check(options.outWidth > 0 && options.outHeight > 0) { "unreadable photo" }
        // Cameras store sideways pictures with a "turn me" note.
        val turned = runCatching { ExifInterface(copy.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) in 5..8 }.getOrDefault(false)
        if (turned) Photo(copy, options.outHeight, options.outWidth) else Photo(copy, options.outWidth, options.outHeight)
    }

    fun video(source: File, cache: File): Video? = copy(source, OriginalUpload.Kind.VIDEO, cache) { copy ->
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(copy.path)
            fun number(key: Int) = reader.extractMetadata(key)?.toLongOrNull() ?: 0
            val width = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
            val height = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
            val millis = number(MediaMetadataRetriever.METADATA_KEY_DURATION)
            check(width > 0 && height > 0 && millis > 0) { "unreadable video" }
            val bitrate = number(MediaMetadataRetriever.METADATA_KEY_BITRATE).takeIf { it > 0 } ?: (copy.length() * 8000 / millis)
            val turned = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0L
            Video(copy, if (turned) height else width, if (turned) width else height, bitrate, millis / 1000.0)
        } finally {
            reader.release()
        }
    }

    private fun <T> copy(source: File, kind: OriginalUpload.Kind, cache: File, read: (File) -> T): T? {
        if (OriginalUpload.objection(source, kind, cache) != null) return null
        // Encrypted chats make another copy of this one.
        check(cache.usableSpace > source.length() * 3) { "not enough free space" }
        val clean = OriginalUpload.withoutLocation(source, kind, cache)
        val copy = if (clean != source) clean else OriginalUpload.newFile(source, cache).also { source.copyTo(it, overwrite = true) }
        return try {
            read(copy)
        } catch (e: Throwable) {
            copy.delete()
            throw e
        }
    }
}
