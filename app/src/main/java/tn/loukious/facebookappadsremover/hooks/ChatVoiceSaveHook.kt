package tn.loukious.facebookappadsremover.hooks

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.widget.Toast
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.result.MethodData
import tn.loukious.facebookappadsremover.core.HookTarget
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.Settings
import java.io.File
import java.io.InputStream
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.text.SimpleDateFormat
import java.util.Collection
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * "Save audio" in the long-press menu of voice messages, in the Messenger built
 * into Facebook. The entry is a copy of one of Facebook's own. Facebook's audio
 * fetcher supplies the file, so encrypted chats work as well.
 */
object ChatVoiceSaveHook {
    private const val TAG = "FBAR.Chat"
    private const val KEY_MENU = "chat.messageMenu"
    private const val KEY_AUDIO = "chat.audioMessage"
    private const val KEY_FETCH = "chat.fetchAudio"

    private const val SESSION = "com.facebook.auth.usersession.FbUserSession"
    private const val THREAD_KEY = "com.facebook.messaging.model.threadkey.ThreadKey"
    private const val IMMUTABLE_LIST = "com.google.common.collect.ImmutableList"
    private const val MENU_ITEM = "com.facebook.messaging.dialog.MenuDialogItem"
    private const val TITLE = "Save audio"

    /** A made-up resource id; stands for [TITLE] in the list behind "More". */
    private const val TITLE_ID = 0x4d500002
    private const val FOLDER = "Download/FacebookAppAdsRemover"

    val targets: List<HookTarget> = listOf(
        HookTarget(KEY_MENU, "Message menu") { bridge ->
            bridge.usersOf("menuItems").filter { it.paramTypeNames.size == 2 && it.paramTypeNames[1] == "java.util.EnumMap" }
        },
        HookTarget(KEY_AUDIO, "Voice message data") { bridge ->
            bridge.usersOf("[AudioMessage uri=").filter { it.name == "toString" }
        },
        // (session, fetcher, request) -> local file, downloading and decrypting as needed.
        HookTarget(KEY_FETCH, "Voice message file") { fetchers(it) },
    )

    internal fun fetchers(bridge: DexKitBridge): List<MethodData> =
        bridge.usersOf("Audio file rejected by media validation").mapNotNull { it.declaredClass }.distinctBy { it.name }
            .flatMap { it.methods }
            .filter { Modifier.isStatic(it.modifiers) && it.returnTypeName == "android.net.Uri" && it.paramTypeNames.size == 3 }

    private fun DexKitBridge.usersOf(text: String): List<MethodData> =
        findMethod { matcher { addUsingString(text, StringMatchType.Equals) } }

    fun install(module: XposedInterface, found: Map<String, List<Method>>, context: Context) {
        if (!Settings.getBoolean(Settings.CHAT_SAVE_VOICE, false)) return
        val menu = found[KEY_MENU].orEmpty().singleOrNull()
        val audio = found[KEY_AUDIO].orEmpty().firstOrNull()?.declaringClass
        val fetch = found[KEY_FETCH].orEmpty().singleOrNull()
        if (menu == null || audio == null || fetch == null) return L.w(TAG, "voice messages can't be saved in this Facebook version")
        val titled = runCatching { installTitle(module, context.classLoader) }
            .onFailure { L.w(TAG, "the entry under More keeps Facebook's own title", it) }.isSuccess
        MethodHooks.hookAll(module, TAG, "message menu", listOf(menu), VoiceMenu(context, audio, fetch, titled))
    }

    /** The list behind "More" titles its entries by string resource only: (text, title id, ..) */
    private fun installTitle(module: XposedInterface, loader: ClassLoader) {
        val constructor = Class.forName(MENU_ITEM, false, loader).declaredConstructors.single { it.parameterTypes.firstOrNull() == CharSequence::class.java }
        module.hook(constructor).intercept { chain ->
            val at = chain.args.indexOf(TITLE_ID)
            if (at < 0) return@intercept chain.proceed()
            chain.proceed(chain.args.toTypedArray().also { it[0] = TITLE; it[at] = 0 })
        }
    }

    private class VoiceMenu(
        private val context: Context,
        private val audio: Class<*>,
        private val fetch: Method,
        private val titled: Boolean,
    ) : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val menu = chain.proceed() ?: return null
            runCatching {
                val row = chain.args[0] ?: return menu
                val message = audioMessage(row) ?: return menu
                add(menu, checkNotNull(chain.thisObject), row, message)
            }.onFailure { L.w(TAG, "$TITLE not added", it) }
            return menu
        }

        private fun audioMessage(row: Any): Any? = row.javaClass.methods
            .filter { it.parameterCount == 0 && it.returnType != Any::class.java && it.returnType.isAssignableFrom(audio) }
            .firstNotNullOfOrNull { getter ->
                getter.isAccessible = true
                runCatching { getter.invoke(row) }.getOrNull()?.takeIf(audio::isInstance)
            }

        private fun add(menu: Any, factory: Any, row: Any, message: Any) {
            val list = fields(menu.javaClass).first { it.type.name == IMMUTABLE_LIST }
            val items = list.get(menu) as List<*>
            // Facebook's own "Save video" entry, for its icon and style.
            val template = runCatching { ownEntry(factory, row) }.onFailure { L.w(TAG, "no save icon", it) }.getOrNull() ?: items.firstOrNull() ?: return
            val item = copyOf(template)
            val session = checkNotNull(fields(factory.javaClass).first { it.type.name == SESSION }.get(factory)) { "no session" }
            val source = fields(audio).first { it.type == Uri::class.java }.get(message) as Uri

            fields(item.javaClass).single { it.type == String::class.java }.set(item, TITLE)
            val listener = clickListener(item)
            for (other in fields(item.javaClass)) if (other.type.isInterface && other != listener) other.set(item, null)
            listener.set(item, onClick(listener.type) { save(session, source) })

            val copy = Class.forName(IMMUTABLE_LIST, false, menu.javaClass.classLoader).getMethod("copyOf", Collection::class.java)
            // Only the first few entries are drawn; the rest is in the list behind "More".
            val more = items.filterNotNull().firstOrNull { kindOf(it) == "MORE" }?.let { clickListener(it).get(it) }
            val hidden = more?.let { fields(it.javaClass).singleOrNull { field -> field.type.name == IMMUTABLE_LIST } }
            if (more != null && hidden != null) {
                if (titled) titleField(item).setInt(item, TITLE_ID)
                hidden.set(more, copy.invoke(null, listOf(item) + (hidden.get(more) as List<*>)))
            } else {
                list.set(menu, copy.invoke(null, items + item))
                // The number of entries drawn.
                val shown = fields(menu.javaClass).single { it.type == Integer.TYPE }
                if (shown.getInt(menu) <= items.size) shown.setInt(menu, items.size + 1)
            }
            L.i(TAG, "$TITLE added ${if (hidden != null) "under More" else "in the main row"}")
        }

        private fun ownEntry(factory: Any, row: Any): Any? {
            val build = factory.javaClass.declaredMethods.single {
                it.parameterCount == 3 && it.parameterTypes[0].name == THREAD_KEY && it.parameterTypes[1].isEnum &&
                    it.parameterTypes[2].isInstance(row) && !it.returnType.isPrimitive
            }.apply { isAccessible = true }
            val chat = fields(factory.javaClass).first { it.type.name == THREAD_KEY }.get(factory)
            return build.invoke(factory, chat, build.parameterTypes[1].enumConstants?.first { (it as Enum<*>).name == "SAVE_VIDEO" }, row)
        }

        /** Its numbers are resource ids: icon, colours, size and title. The title is the one Android calls a string or doesn't know. */
        private fun titleField(item: Any): Field = fields(item.javaClass).single { field ->
            field.type == Integer.TYPE && field.getInt(item) != 0 &&
                runCatching { context.resources.getResourceTypeName(field.getInt(item)) == "string" }.getOrDefault(true)
        }

        private fun onClick(type: Class<*>, action: () -> Unit): Any {
            var last = 0L
            return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
                when {
                    method.name == "equals" && method.parameterCount == 1 -> proxy === args[0]
                    method.name == "hashCode" && method.parameterCount == 0 -> System.identityHashCode(proxy)
                    method.name == "toString" && method.parameterCount == 0 -> "SaveAudioListener"
                    else -> {
                        // One tap can arrive through both click methods.
                        val now = SystemClock.elapsedRealtime()
                        if (method.parameterCount >= 5 && now - last > 1000) {
                            last = now
                            action()
                        }
                        null
                    }
                }
            }
        }

        private fun save(session: Any, source: Uri) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
            ) return toast("Allow Facebook to use your storage first")
            toast("Saving…")
            thread(name = "fbar-save-audio") {
                runCatching {
                    fetch.isAccessible = true
                    val (_, fetcher, request) = fetch.parameterTypes
                    val file = fetch.invoke(
                        null, session, fetcher.getDeclaredConstructor().apply { isAccessible = true }.newInstance(),
                        request.getDeclaredConstructor(java.lang.Boolean.TYPE, Uri::class.java).apply { isAccessible = true }.newInstance(false, source),
                    ) as Uri
                    (if (file.scheme == "file") File(file.path!!).inputStream() else checkNotNull(context.contentResolver.openInputStream(file)))
                        .use(::write)
                }.onSuccess { L.i(TAG, "saved a voice message"); toast("Saved to $FOLDER") }
                    // Addresses are private, so only the kind of failure is logged.
                    .onFailure { L.w(TAG, "voice message not saved: ${(it.cause ?: it).javaClass.simpleName}"); toast("Could not save this voice message") }
            }
        }

        private fun write(input: InputStream) {
            val head = ByteArray(16)
            var size = 0
            while (size < head.size) size += input.read(head, size, head.size - size).also { check(it > 0) { "empty file" } }
            val (extension, type) = checkNotNull(audioType(head)) { "not an audio file" }
            val name = "voice_message_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.$extension"
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return writeFile(name, type, head, input)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, type)
                put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val target = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)) { "no storage" }
            try {
                checkNotNull(resolver.openOutputStream(target)).use { it.write(head); input.copyTo(it) }
                resolver.update(target, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Throwable) {
                resolver.delete(target, null, null)
                throw e
            }
        }

        /** Before Android 10, apps write to the shared folders themselves. */
        @Suppress("DEPRECATION")
        private fun writeFile(name: String, type: String, head: ByteArray, input: InputStream) {
            val target = File(Environment.getExternalStorageDirectory(), "$FOLDER/$name")
            target.parentFile?.mkdirs()
            try {
                target.outputStream().use { it.write(head); input.copyTo(it) }
            } catch (e: Throwable) {
                target.delete()
                throw e
            }
            MediaScannerConnection.scanFile(context, arrayOf(target.path), arrayOf(type), null)
        }

        private fun toast(text: String) {
            Handler(Looper.getMainLooper()).post { runCatching { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() } }
        }
    }

    /** From the file's first bytes: extension and type. */
    internal fun audioType(head: ByteArray): Pair<String, String>? {
        fun has(at: Int, text: String) = head.size >= at + text.length && text.indices.all { head[at + it] == text[it].code.toByte() }
        fun byte(at: Int) = head.getOrElse(at) { 0 }.toInt() and 0xff
        return when {
            has(4, "ftyp") -> "m4a" to "audio/mp4"
            has(0, "OggS") -> "ogg" to "audio/ogg"
            has(0, "RIFF") && has(8, "WAVE") -> "wav" to "audio/x-wav"
            byte(0) == 0xff && byte(1) and 0xf6 == 0xf0 -> "aac" to "audio/aac"
            has(0, "ID3") || byte(0) == 0xff && byte(1) and 0xe0 == 0xe0 -> "mp3" to "audio/mpeg"
            else -> null
        }
    }

    private fun kindOf(entry: Any): String? = fields(entry.javaClass).filter { it.type.isEnum }.firstNotNullOfOrNull { (it.get(entry) as? Enum<*>)?.name }

    /** The one with a method taking the pressed view. */
    private fun clickListener(item: Any): Field = fields(item.javaClass).filter { it.type.isInterface }
        .single { field -> field.type.methods.any { it.parameterCount >= 6 } }

    private fun fields(type: Class<*>): List<Field> = generateSequence(type) { it.superclass }.takeWhile { it != Any::class.java }
        .flatMap { it.declaredFields.asSequence() }.filter { !Modifier.isStatic(it.modifiers) }.onEach { it.isAccessible = true }.toList()

    /** A shallow copy; menu entries are immutable and have no copy method. */
    private fun copyOf(source: Any): Any {
        val unsafe = Class.forName("sun.misc.Unsafe")
        val instance = unsafe.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val copy = unsafe.getMethod("allocateInstance", Class::class.java).invoke(instance, source.javaClass)!!
        for (field in fields(source.javaClass)) field.set(copy, field.get(source))
        return copy
    }
}
