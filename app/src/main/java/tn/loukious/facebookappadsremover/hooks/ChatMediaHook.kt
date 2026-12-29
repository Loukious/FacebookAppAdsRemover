package tn.loukious.facebookappadsremover.hooks

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.media.MediaRecorder
import android.net.Uri
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedInterface.Invoker
import org.luckypray.dexkit.query.enums.StringMatchType
import tn.loukious.facebookappadsremover.core.HookTarget
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.Settings
import java.io.File
import java.lang.reflect.Method
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Voice messages, photos and videos without quality loss, in the Messenger
 * built into Facebook.
 *
 * Voice: the recorder's own settings are raised and its voice processing is
 * turned off. Photos and videos: the one class that re-encodes them hands back
 * a copy of the original instead.
 */
object ChatMediaHook {
    private const val TAG = "FBAR.Chat"
    private const val KEY_RECORD = "chat.startRecording"
    private const val KEY_SEND = "chat.sendMedia"
    private const val SEND_OPTIONS = "com.facebook.sdk.mca.MailboxSDK\$MediaSendOptions"

    private const val RECORDER_CONFIG = "com.meta.vm.VoiceMessageRecorderConfig"
    private const val ENCODER_CONFIG = "com.meta.vm.VoiceMessageEncoderConfig"
    private const val OLD_RECORDER = "com.meta.vm.OpusRecorder"
    private const val TRANSCODER = "com.facebook.msys.mci.transcoder.DefaultMediaTranscoder"
    private const val NETWORK = "com.facebook.tigon.tigonmns.TigonMNSServiceHolder"
    private const val NETWORK_CONFIG = "com.facebook.tigon.tigonmns.TigonMNSConfig"

    /** The most that Facebook's network code accepts. */
    private const val MOST_EXTENSIONS = 10

    /** 640 bytes per 20 ms; the recorder's packet buffer holds 1524. */
    private const val OPUS_BITRATE = 256_000
    private const val OPUS_FULL_BAND = 1105
    private const val AAC_BITRATE = 192_000

    private const val JAVA_SHRINKS = "ENABLE_UIT_V2"

    /** Smaller requests are thumbnails, whether or not they say so. */
    private const val SMALLEST_PHOTO = 640.0

    // The class names above are used by native code; only the methods that start
    // a recording and send a file have to be searched for.
    val targets: List<HookTarget> = listOf(
        HookTarget(KEY_RECORD, "Voice recording", multi = true) { bridge ->
            bridge.findMethod { matcher { addUsingString("start_recording_core", StringMatchType.Equals) } }
                .filter { it.returnTypeName == "boolean" }
        },
        // Every photo and every video, on its way to the native sender.
        HookTarget(KEY_SEND, "Photo and video sender", multi = true) { bridge ->
            listOf("sendImageAttachmentMessageWithThreadIdentifier", "sendVideoAttachmentMessageWithThreadIdentifier").flatMap { name ->
                bridge.findMethod { matcher { addUsingString(name, StringMatchType.Equals) } }.filter { SEND_OPTIONS in it.paramTypeNames }
            }
        },
    )

    private val worker by lazy { Executors.newFixedThreadPool(2) { Thread(it, "fbar-chat-media") } }

    fun install(module: XposedInterface, found: Map<String, List<Method>>, context: Context) {
        val cache = context.cacheDir
        val loader = context.classLoader
        fun part(name: String, setting: String, install: () -> Unit) {
            if (!Settings.getBoolean(setting, false)) return
            runCatching(install)
                .onSuccess { L.i(TAG, "$name: ready") }
                .onFailure { L.w(TAG, "$name: not available in this Facebook version", it) }
        }
        part("voice", Settings.CHAT_VOICE_HQ) { hookVoice(module, context, loader, found[KEY_RECORD].orEmpty()) }
        part("photos", Settings.CHAT_ORIGINAL_PHOTOS) { hookPhotos(module, cache, loader) }
        part("photos in regular chats", Settings.CHAT_ORIGINAL_PHOTOS) { hookPhotoData(module, cache, loader) }
        part("videos", Settings.CHAT_ORIGINAL_VIDEOS) { hookVideos(module, cache, loader) }
        part("long uploads", Settings.CHAT_ORIGINAL_VIDEOS) { hookUploadTime(module, loader) }
        if (Settings.getBoolean(Settings.CHAT_ORIGINAL_PHOTOS, false) || Settings.getBoolean(Settings.CHAT_ORIGINAL_VIDEOS, false)) {
            worker.execute { runCatching { OriginalUpload.deleteOld(cache) } }
            NativeChat.uploadAlways()
            runCatching { hookReuse(module, loader, found[KEY_SEND].orEmpty()) }
                .onSuccess { L.i(TAG, "new upload for every send: ready") }
                .onFailure { L.w(TAG, "new upload for every send: not available in this Facebook version", it) }
        }
    }

    // ---- Voice -------------------------------------------------------------

    private fun hookVoice(module: XposedInterface, context: Context, loader: ClassLoader, record: List<Method>) {
        val source by lazy { rawSource(context) }
        check(record.isNotEmpty()) { "recording method not found" }
        // The settings classes have tiny constructors, which Android may have
        // copied into this method; compiled that way, hooks on them never run.
        for (method in record) if (!module.deoptimize(method)) L.w(TAG, "voice settings may be out of reach")
        for (ctor in Class.forName(ENCODER_CONFIG, false, loader).declaredConstructors) {
            module.hook(ctor).intercept(AfterCreation { L.i(TAG, "voice encoder: ${change(it, ::encoderValue)}") })
        }
        for (ctor in Class.forName(RECORDER_CONFIG, false, loader).declaredConstructors) {
            module.hook(ctor).intercept(AfterCreation { config ->
                L.i(TAG, "voice recorder: ${change(config) { name, old -> recorderValue(name, old, source) }}")
                // The recorder's library is loaded just before this object is made.
                NativeChat.recordFaithfully()
            })
        }
        // The previous recorder, still chosen by some server settings, takes
        // one object with the same options under longer names.
        for (ctor in Class.forName(OLD_RECORDER, false, loader).declaredConstructors) {
            module.hook(ctor).intercept { chain ->
                chain.args.getOrNull(1)?.let { config ->
                    val done = change(config) { name, old -> encoderValue(shortName(name), old) ?: recorderValue(name, old, source) }
                    L.i(TAG, "voice (older recorder): $done")
                }
                chain.proceed()
            }
        }
        // The oldest one is Android's MediaRecorder with fixed numbers.
        for (method in record) {
            module.hook(method).intercept { chain ->
                recording.set(true)
                try {
                    chain.proceed()
                } finally {
                    recording.remove()
                }
            }
        }
        val int = Int::class.javaPrimitiveType
        fun setter(name: String, value: () -> Int) {
            module.hook(MediaRecorder::class.java.getDeclaredMethod(name, int)).intercept { chain ->
                if (recording.get() == null) return@intercept chain.proceed()
                L.i(TAG, "voice (AAC): $name ${chain.args[0]} -> ${value()}")
                chain.proceed(arrayOf<Any?>(value()))
            }
        }
        setter("setAudioSource") { source }
        setter("setAudioSamplingRate") { 48_000 }
        setter("setAudioEncodingBitRate") { AAC_BITRATE }
    }

    private val recording = ThreadLocal<Boolean>()

    /** Every phone has VOICE_RECOGNITION, which Android wants free of gain control and noise removal. */
    private fun rawSource(context: Context): Int {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val raw = audio?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        return if (raw) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
    }

    /** `opusEncoderBitrateBps` and `bitrateBps` are the same option. */
    internal fun shortName(name: String): String =
        name.removePrefix("opusEncoder").removeSuffix("Hz").replaceFirstChar { it.lowercase(Locale.ROOT) }

    /** The new value of an encoder option, or null to keep it. */
    internal fun encoderValue(name: String, old: Any?): Any? = when (name) {
        "bitrateBps" -> OPUS_BITRATE
        "complexity" -> 10
        "enableDtx" -> false
        "enableVbr" -> true
        // Only when it holds one of Opus's own bandwidth constants.
        "maxBandwidth" -> if ((old as? Number)?.toInt() in 1101..1105) OPUS_FULL_BAND else null
        else -> null
    }

    /** The new value of a recorder option, or null to keep it. Mode 0 is "none". */
    internal fun recorderValue(name: String, @Suppress("UNUSED_PARAMETER") old: Any?, source: Int): Any? = when (name) {
        "source" -> source
        "agcEffectMode", "nsEffectMode", "opusRecorderAgcMode", "opusRecorderNsMode" -> 0
        "opusRecorderMlNsEnabled", "opusRecorderVoiceLevelerEnabled", "opusRecorderDenoiserEnabled",
        // Quality scoring; it would start the same audio processor.
        "opusRecorderAutomosEnabled",
        -> false
        else -> null
    }

    /** Applies [newValue] to every field and returns what changed, for the log. */
    internal fun change(target: Any, newValue: (String, Any?) -> Any?): String {
        val done = mutableListOf<String>()
        for (field in target.javaClass.declaredFields) {
            field.isAccessible = true
            val old = field.get(target)
            val new = newValue(field.name, old) ?: continue
            when (field.type) {
                Int::class.javaPrimitiveType -> field.setInt(target, (new as Number).toInt())
                Long::class.javaPrimitiveType -> field.setLong(target, (new as Number).toLong())
                Boolean::class.javaPrimitiveType -> field.setBoolean(target, new as Boolean)
                else -> continue
            }
            done += "${field.name} $old -> $new"
        }
        return done.joinToString()
    }

    private class AfterCreation(private val action: (Any) -> Unit) : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val result = chain.proceed()
            chain.thisObject?.let { made -> runCatching { action(made) }.onFailure { L.w(TAG, "voice settings unchanged", it) } }
            return result
        }
    }

    // ---- Photos ------------------------------------------------------------

    private fun transcoderMethods(loader: ClassLoader, name: String): List<Method> =
        Class.forName(TRANSCODER, false, loader).declaredMethods
            .filter { it.name == name && it.parameterTypes.firstOrNull() == String::class.java }
            .also { check(it.isNotEmpty()) { "no $name" } }

    private fun hookPhotos(module: XposedInterface, cache: File, loader: ClassLoader) {
        for (method in transcoderMethods(loader, "transcodeImageAsync")) {
            val callback = method.parameterTypes.last()
            val success = callback.declaredMethods.single { it.name == "success" }
            val d = Double::class.javaPrimitiveType
            check(success.parameterTypes.take(8) == listOf(String::class.java, d, d, d, d, d, d, Boolean::class.javaPrimitiveType)) {
                "photo result changed"
            }
            check(success.parameterCount == 13)
            module.hook(method).intercept { chain ->
                val source = localFile(chain.args[0] as? String)
                val options = chain.args.firstNotNullOfOrNull { it as? Map<*, *> }
                val width = chain.args[1] as Double
                val height = chain.args[2] as Double
                val reason = when {
                    isPreview(options, width, height) -> "preview"
                    source == null -> "not a local file"
                    source.length() > ChatOriginals.MAX_PHOTO_BYTES -> "over 25 MB"
                    else -> null
                }
                if (reason != null || source == null) {
                    L.i(TAG, "photo left to Facebook: $reason, wanted ${width.toInt()}x${height.toInt()}")
                    return@intercept chain.proceed()
                }
                val result = chain.args.last()
                inBackground(module, method, chain, "photo") {
                    val photo = ChatOriginals.photo(source, cache) ?: return@inBackground null
                    val w = photo.width.toDouble()
                    val h = photo.height.toDouble()
                    reply {
                        success.invoke(
                            result, Uri.fromFile(photo.file).toString(), w, h, w, h, 100.0, 100.0, false, 0, false, 0.0, 0.0, 0.0,
                        )
                        L.i(
                            TAG,
                            "photo sent as is: ${photo.width}x${photo.height}, ${photo.file.length() / 1024} KB " +
                                "(Facebook wanted ${width.toInt()}x${height.toInt()}, hd=${options?.get("IS_HD")})",
                        )
                    }
                }
                null
            }
        }
    }

    /**
     * The native sender for regular chats shrinks photos itself, unless the
     * settings it asks for say that `transcodeImage` does it. That returns the
     * content of the new file.
     */
    private fun hookPhotoData(module: XposedInterface, cache: File, loader: ClassLoader) {
        val shrink = transcoderMethods(loader, "transcodeImage").single()
        val d = Double::class.javaPrimitiveType
        check(shrink.returnType == ByteArray::class.java && shrink.parameterTypes[1] == d && shrink.parameterTypes[2] == d) { "photo function changed" }
        val settings = Class.forName(TRANSCODER, false, loader).declaredMethods.single { it.name == "getTranscodeConfig" }
        module.hook(shrink).intercept { chain ->
            val args = chain.args.toTypedArray()
            val source = localFile(args[0] as? String)
            val width = args[1] as Double
            val height = args[2] as Double
            val options = args.firstNotNullOfOrNull { it as? Map<*, *> }
            if (source == null || isPreview(options, width, height)) return@intercept chain.proceed()
            val photo = runCatching { if (source.length() > ChatOriginals.MAX_PHOTO_BYTES) null else ChatOriginals.photo(source, cache) }
                .onFailure { L.w(TAG, "regular photo left to Facebook: can't prepare the original", it) }.getOrNull()
            if (photo == null) {
                L.i(TAG, "regular photo left to Facebook, wanted ${width.toInt()}x${height.toInt()}")
                return@intercept chain.proceed()
            }
            try {
                L.i(
                    TAG,
                    "regular photo sent as is: ${photo.width}x${photo.height}, ${photo.file.length() / 1024} KB " +
                        "(Facebook wanted ${width.toInt()}x${height.toInt()})",
                )
                photo.file.readBytes()
            } finally {
                photo.file.delete()
            }
        }
        module.hook(settings).intercept { chain ->
            val result = chain.proceed()
            @Suppress("UNCHECKED_CAST")
            val map = result as? MutableMap<String, Any?>
            if (map != null && JAVA_SHRINKS in map) map[JAVA_SHRINKS] = true
            else L.w(TAG, "regular photos: Facebook's settings changed, they may be shrunk")
            result
        }
    }

    internal fun isPreview(options: Map<*, *>?, width: Double, height: Double): Boolean =
        options?.get("IS_PREVIEW") == true || maxOf(width, height) < SMALLEST_PHOTO

    /**
     * In regular chats, the server is asked first whether it has the same file.
     * It answers with the copy from an earlier send, which can be a shrunken
     * one. Encrypted chats have their own check, see [NativeChat].
     */
    private fun hookReuse(module: XposedInterface, loader: ClassLoader, senders: List<Method>) {
        val reuse = Class.forName(SEND_OPTIONS, false, loader).getDeclaredField("shouldDedupe").apply { isAccessible = true }
        check(reuse.type == java.lang.Boolean::class.java) { "send options changed" }
        check(senders.size == 2) { "${senders.size} senders" }
        for (sender in senders) {
            val at = sender.parameterTypes.indexOfFirst { it.name == SEND_OPTIONS }
            module.hook(sender).intercept { chain ->
                chain.args[at]?.let { options ->
                    runCatching {
                        if (reuse.get(options) == true) {
                            reuse.set(options, false)
                            L.i(TAG, "earlier upload won't be reused")
                        }
                    }.onFailure { L.w(TAG, "an earlier upload may be reused", it) }
                }
                chain.proceed()
            }
        }
    }

    // ---- Videos ------------------------------------------------------------

    private fun hookVideos(module: XposedInterface, cache: File, loader: ClassLoader) {
        for (method in transcoderMethods(loader, "transcodeVideo")) {
            val success = method.parameterTypes.last().declaredMethods.single { it.name == "success" }
            check(success.parameterCount == 9) { "video result changed" }
            module.hook(method).intercept { chain ->
                val source = localFile(chain.args[0] as? String)
                val reason = when {
                    chain.args[1] != null -> "edited"
                    source == null -> "not a local file"
                    source.length() > ChatOriginals.MAX_VIDEO_BYTES -> "over 100 MB"
                    else -> null
                }
                if (reason != null || source == null) {
                    L.i(TAG, "video left to Facebook: $reason")
                    return@intercept chain.proceed()
                }
                val result = chain.args.last()
                inBackground(module, method, chain, "video") {
                    val video = ChatOriginals.video(source, cache) ?: return@inBackground null
                    val w = video.width.toDouble()
                    val h = video.height.toDouble()
                    reply {
                        success.invoke(
                            result, Uri.fromFile(video.file).toString(), w, h, w, h, 0.0, video.bitrate.toDouble(), video.seconds, 100.0,
                        )
                        L.i(
                            TAG,
                            "video sent as is: ${video.width}x${video.height}, ${video.file.length() / 1024} KB, " +
                                "${video.bitrate / 1000} kbps",
                        )
                    }
                }
                null
            }
        }
        // Facebook plans the upload with this number.
        for (method in transcoderMethods(loader, "estimateVideoSize")) {
            val success = method.parameterTypes.last().declaredMethods.single { it.name == "success" }
            module.hook(method).intercept { chain ->
                val source = localFile(chain.args[0] as? String)
                val trimmed = chain.args.any { it is Double && it > 0 }
                if (source == null || trimmed || source.length() > ChatOriginals.MAX_VIDEO_BYTES) return@intercept chain.proceed()
                val result = chain.args.last()
                inBackground(module, method, chain, "video size") { reply { success.invoke(result, source.length()) } }
                null
            }
        }
    }

    /**
     * A request ends when it has no answer after 120 seconds, and an upload is
     * only answered when it's complete. The network code can give a request the
     * same time again while its connection makes progress, but Facebook leaves
     * the number of times at 0. Requests without progress still end after 120 seconds.
     */
    private fun hookUploadTime(module: XposedInterface, loader: ClassLoader) {
        val config = Class.forName(NETWORK_CONFIG, false, loader)
        val extensions = config.getDeclaredField("transactionReceiveTimeoutMaxExtensions").apply { isAccessible = true }
        check(extensions.type == Integer.TYPE) { "network settings changed" }
        val constructors = Class.forName(NETWORK, false, loader).declaredConstructors.filter { it.parameterTypes.firstOrNull() == config }
        check(constructors.isNotEmpty()) { "no network constructor" }
        for (constructor in constructors) {
            module.hook(constructor).intercept { chain ->
                runCatching {
                    val settings = chain.args[0]
                    if (extensions.getInt(settings) < MOST_EXTENSIONS) {
                        extensions.setInt(settings, MOST_EXTENSIONS)
                        L.i(TAG, "uploads may take longer than 120 seconds")
                    }
                }.onFailure { L.w(TAG, "uploads still end after 120 seconds", it) }
                chain.proceed()
            }
        }
    }

    /**
     * Runs [prepare] off the calling thread, then the answer it returns. If
     * there is none, or preparing fails, Facebook's own method runs instead.
     * An answer that fails is not repeated: Facebook may have received it.
     */
    private fun inBackground(
        module: XposedInterface,
        method: Method,
        chain: XposedInterface.Chain,
        what: String,
        prepare: () -> (() -> Unit)?,
    ) {
        val target = chain.thisObject
        val args = chain.args.toTypedArray()
        worker.execute {
            val answer = runCatching(prepare)
                .onFailure { L.w(TAG, "$what left to Facebook: can't prepare the original", it) }
                .getOrNull()
            runCatching {
                if (answer != null) return@runCatching answer()
                L.i(TAG, "$what left to Facebook")
                module.getInvoker(method).setType(Invoker.Type.ORIGIN).invoke(target, *args)
            }.onFailure { L.e(TAG, "$what failed", it) }
        }
    }

    private fun reply(answer: () -> Unit): () -> Unit = answer

    /** The transcoder only gets `file://` addresses. */
    @SuppressLint("UseKtx")
    private fun localFile(address: String?): File? {
        val uri = Uri.parse(address ?: return null)
        if (uri.scheme != "file") return null
        return uri.path?.let(::File)?.takeIf { it.isFile && it.length() > 0 }
    }
}
