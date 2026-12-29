package tn.loukious.facebookappadsremover.hooks

import android.content.Context
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import org.luckypray.dexkit.query.enums.StringMatchType
import tn.loukious.facebookappadsremover.core.HookTarget
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.Settings
import tn.loukious.facebookappadsremover.hooks.OriginalUpload.Kind
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Uploads photos and videos as they are, without shrinking or encoding them.
 *
 * Facebook's uploader makes a list of ways to send a file and tries them in
 * order. "Raw" is one of them, offered whenever the file wasn't edited, but it
 * comes last. Here it comes first; if the server refuses the original,
 * Facebook goes on with its own list. An older photo uploader shrinks photos in
 * a class of its own, whose result is replaced with the original.
 */
object RawUploadHook {
    private const val TAG = "FBAR.RawUpload"
    private const val KEY_MODES = "upload.modes"
    private const val KEY_SEGMENT = "upload.rawSegment"
    private const val RESIZER = "com.facebook.bitmaps.SpectrumImageResizer"

    /** Smaller results are previews and profile thumbnails. */
    private const val SMALLEST_PHOTO = 640

    val targets: List<HookTarget> = listOf(
        // (uploader, list of modes) -> list of runnable strategies, in the same order.
        HookTarget(KEY_MODES, "Upload mode order") { bridge ->
            bridge.findMethod { matcher { addUsingString("Error selecting transcode settings", StringMatchType.Equals) } }
                .map { it.declaredClassName }.distinct()
                .flatMap { owner ->
                    bridge.findMethod { matcher { declaredClass(owner); returnType = "java.util.ArrayList"; paramTypes(owner, "java.util.List") } }
                }
                .filter { Modifier.isStatic(it.modifiers) }
        },
        // The raw strategy's description of what it sends; holds the file.
        HookTarget(KEY_SEGMENT, "Raw upload file") { bridge ->
            bridge.findMethod { matcher { addUsingString("RawMediaUploadStrategy canceled by user", StringMatchType.Equals) } }
                .map { it.declaredClassName }.distinct()
                .flatMap { owner -> bridge.findMethod { matcher { declaredClass(owner); paramCount = 0 } } }
                .filter { method -> method.returnTypeName != "void" && method.returnType?.fields.orEmpty().any { it.typeName == "java.io.File" } }
        },
    )

    private lateinit var cache: File
    private fun wanted(kind: Kind): Boolean =
        Settings.getBoolean(if (kind == Kind.PHOTO) Settings.UPLOAD_RAW_PHOTOS else Settings.UPLOAD_RAW_VIDEOS, false)

    fun install(module: XposedInterface, found: Map<String, List<Method>>, context: Context) {
        if (Kind.entries.none(::wanted)) return
        cache = context.cacheDir
        val modes = found[KEY_MODES].orEmpty()
        val segments = found[KEY_SEGMENT].orEmpty()
        // Without the second one, a location would be sent along.
        if (modes.isEmpty() || segments.isEmpty()) L.w(TAG, "uploader not found in this Facebook version")
        else {
            val ready = MethodHooks.hookAll(module, TAG, "raw upload file", segments, WithoutLocation)
            if (ready != null) MethodHooks.hookAll(module, TAG, "upload modes", modes, RawFirst)
        }
        if (wanted(Kind.PHOTO)) {
            runCatching {
                // Both take (session, wanted size, source, target path) and return the sizes.
                val resize = Class.forName(RESIZER, false, context.classLoader).declaredMethods
                    .filter { it.parameterCount == 4 && it.parameterTypes[3] == String::class.java && it.returnType != Void.TYPE }
                check(resize.isNotEmpty()) { "method not found" }
                MethodHooks.hookAll(module, TAG, "photo resizer", resize, KeepPhoto)
            }.onFailure { L.w(TAG, "older photo uploader not found", it) }
        }
        thread(name = "fbar-upload-cleanup", isDaemon = true) { runCatching { OriginalUpload.deleteOld(cache) } }
    }

    // ---- Uploader ------------------------------------------------------------

    private object RawFirst : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val modes = chain.args[1] as? List<*>
            val reordered = runCatching { modes?.let { rawFirst(chain.args[0], it) } }
                .onFailure { L.w(TAG, "upload left to Facebook", it) }.getOrNull()
                ?: return chain.proceed()
            return chain.proceed(arrayOf(chain.args[0], reordered))
        }
    }

    /** Null to keep Facebook's order. */
    private fun rawFirst(uploader: Any?, modes: List<*>): List<Any?>? {
        val names = modes.map(::modeOf)
        val at = names.indexOf("RAW")
        if (uploader == null || at <= 0) {
            if (at < 0 && names.size > 1) L.i(TAG, "upload left to Facebook: edited, it only offers $names")
            return null
        }
        val config = instanceValues(uploader).firstOrNull { mediaKind(it) != null } ?: return null
        val kind = mediaKind(config) ?: return null
        if (!wanted(kind)) return null
        if (kind == Kind.PHOTO && modes.any { isCropped(it) }) {
            L.i(TAG, "photo left to Facebook: cropped")
            return null
        }
        val file = instanceValues(config).filterIsInstance<String>().firstOrNull { it.startsWith("/") && File(it).isFile }?.let(::File)
            ?: return null
        val objection = OriginalUpload.objection(file, kind, cache)
        if (objection != null) {
            L.i(TAG, "${kind.name.lowercase()} left to Facebook: $objection")
            return null
        }
        L.i(TAG, "${kind.name.lowercase()} goes out as it is: ${file.length() / 1024} KB (Facebook wanted ${names.first()})")
        return listOf(modes[at]) + modes.filterIndexed { index, _ -> index != at }
    }

    /** RAW, SEGMENTED_TRANSCODE… : the mode's only enum. */
    internal fun modeOf(mode: Any?): String? =
        mode?.let { instanceValues(it).firstNotNullOfOrNull { value -> (value as? Enum<*>)?.name } }

    /** Only for the upload's configuration, the one object with a media type and transcoding settings. */
    private fun mediaKind(config: Any?): Kind? {
        if (config == null || config.javaClass.name.startsWith("java.")) return null
        val fields = instanceFields(config.javaClass)
        if (fields.count { it.type == String::class.java } == 0 || fields.none { it.type == java.lang.Long.TYPE }) return null
        val type = fields.firstOrNull { field ->
            field.type.isEnum && field.type.enumConstants.orEmpty().map { (it as Enum<*>).name }.containsAll(listOf("VIDEO", "IMAGE"))
        } ?: return null
        return when ((type.get(config) as? Enum<*>)?.name) {
            "VIDEO" -> Kind.VIDEO
            "IMAGE" -> Kind.PHOTO
            else -> null
        }
    }

    private val ASPECT = Regex("outputAspectRatio=([0-9.]+)")

    /** The settings print themselves with their real names. A photo cut to a shape has a ratio other than 1. */
    private fun isCropped(mode: Any?): Boolean =
        mode != null && ASPECT.find(mode.toString())?.groupValues?.get(1)?.toFloatOrNull().let { it != null && it != 0f && it != 1f }

    private val prepared = ConcurrentHashMap<String, File>()

    private object WithoutLocation : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val segment = chain.proceed() ?: return null
            runCatching {
                val field = instanceFields(segment.javaClass).single { it.type == File::class.java }
                val file = field.get(segment) as? File ?: return@runCatching
                val kind = OriginalUpload.kindOf(file)?.takeIf(::wanted) ?: return@runCatching
                // Asked for more than once per upload.
                val send = prepared["${file.path}:${file.lastModified()}"]?.takeIf { it.isFile }
                    ?: OriginalUpload.withoutLocation(file, kind, cache).also { prepared["${file.path}:${file.lastModified()}"] = it }
                if (send != file) {
                    field.set(segment, send)
                    L.i(TAG, "location removed from the ${kind.name.lowercase()}")
                }
            }.onFailure { L.w(TAG, "location not removed", it) }
            return segment
        }
    }

    // ---- Older photo uploader ------------------------------------------------

    private object KeepPhoto : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val result = chain.proceed() ?: return null
            runCatching { replace(chain.args, result) }.onFailure { L.w(TAG, "photo left as Facebook made it", it) }
            return result
        }

        private fun replace(args: List<Any?>, result: Any) {
            val wanted = args[1] ?: return
            val numbers = instanceFields(wanted.javaClass)
            // Its only fraction is the shape to cut to.
            if (numbers.filter { it.type == java.lang.Float.TYPE }.any { it.getFloat(wanted) != 1f }) return L.i(TAG, "photo left to Facebook: cropped")
            val side = numbers.filter { it.type == Integer.TYPE }.maxOfOrNull { it.getInt(wanted) } ?: return
            if (side < SMALLEST_PHOTO) return
            val source = (args[2] as? String ?: args[2]?.let { file -> instanceValues(file).filterIsInstance<String>().firstOrNull { File(it).isFile } })
                ?.let(::File) ?: return
            val target = File(args[3] as String)
            OriginalUpload.objection(source, Kind.PHOTO, cache)?.let { return L.i(TAG, "photo left to Facebook: $it") }
            val before = target.length()
            val clean = OriginalUpload.withoutLocation(source, Kind.PHOTO, cache)
            clean.copyTo(target, overwrite = true)
            if (clean != source) clean.delete()
            useOriginalSize(result)
            L.i(TAG, "photo goes out as it is: ${target.length() / 1024} KB (Facebook's was ${before / 1024} KB, $side px)")
        }
    }

    /** The result has the size before and after, in two objects of one class; now both are the larger one. */
    internal fun useOriginalSize(result: Any) {
        val sizes = instanceFields(result.javaClass).groupBy { it.type }.values.singleOrNull { fields ->
            fields.size == 2 && instanceFields(fields[0].type).let { parts -> parts.size == 2 && parts.all { it.type == Integer.TYPE } }
        } ?: return
        val largest = sizes.mapNotNull { it.get(result) }.maxByOrNull { size ->
            instanceFields(size.javaClass).fold(1L) { area, part -> area * part.getInt(size) }
        } ?: return
        sizes.forEach { it.set(result, largest) }
    }

    // ---- Reflection ----------------------------------------------------------

    private val fieldsOf = ConcurrentHashMap<Class<*>, List<Field>>()

    private fun instanceFields(type: Class<*>): List<Field> = fieldsOf.getOrPut(type) {
        generateSequence(type) { it.superclass }.takeWhile { it != Any::class.java && !it.name.startsWith("java.") }
            .flatMap { it.declaredFields.toList() }.filter { !Modifier.isStatic(it.modifiers) }
            .onEach { it.isAccessible = true }.toList()
    }

    private fun instanceValues(target: Any): List<Any?> = instanceFields(target.javaClass).map { it.get(target) }
}
