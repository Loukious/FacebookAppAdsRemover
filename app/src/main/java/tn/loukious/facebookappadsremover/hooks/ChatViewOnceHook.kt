package tn.loukious.facebookappadsremover.hooks

import android.content.Context
import android.net.Uri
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
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

/**
 * View-once photos and videos can be opened again in the Messenger built into
 * Facebook, and nobody is told that you opened them.
 *
 * They count as used once they are reported as opened. Two "binders" do that:
 * the encrypted-only one passes some messages on to the general one. Both
 * ignore anything that isn't view-once. The Messenger app's older viewer, with
 * reports of its own, isn't part of Facebook.
 *
 * Facebook ignores a tap on a photo that its database calls used. For the
 * length of the tap, the photo is called playable; what the chat shows stays
 * true. Whether it then appears depends on Facebook still having the file.
 *
 * View-once videos can't be opened in Facebook at all: their bubble has no tap
 * handler. Received ones get one that plays the file in [ChatVideoPlayer].
 * Facebook's own player isn't used, because it marks videos as viewed.
 */
object ChatViewOnceHook {
    private const val TAG = "FBAR.Chat"
    private const val KEY_OPENED = "chat.viewOnceOpened"
    private const val KEY_OPENED_ENCRYPTED = "chat.viewOnceOpenedEncrypted"
    private const val KEY_TAP = "chat.photoTap"
    private const val KEY_CLICKS = "chat.clickableRow"
    private const val KEY_FETCH = "chat.viewOnceFile"
    private const val KEY_OWN = "chat.isOwnMessage"
    private const val VIDEO = "com.facebook.xapp.messaging.threadview.model.video.VideoAttachment"
    private const val PHOTO_CAST = "null cannot be cast to non-null type com.facebook.xapp.messaging.threadview.model.photo.Photo"
    private const val SESSION = "com.facebook.auth.usersession.FbUserSession"
    private const val CALLER = "com.facebook.common.callercontext.CallerContext"
    private const val IMMUTABLE_LIST = "com.google.common.collect.ImmutableList"
    private const val THREAD_KEY = "com.facebook.messaging.model.threadkey.ThreadKey"

    val targets: List<HookTarget> = listOf(
        HookTarget(KEY_OPENED, "View-once opened report") { it.binders("openedViewOnceMessage: ", StringMatchType.StartsWith) },
        HookTarget(KEY_OPENED_ENCRYPTED, "View-once opened report, encrypted chats") {
            it.binders("MDCoreViewOnceActionSendBinder", StringMatchType.Equals)
        },
        // void (context, view, chat row): opens a photo in full screen.
        HookTarget(KEY_TAP, "Photo tap") { it.photoTaps() },
        // component (component, .., chat row, ..): makes a row clickable, if its class was given a tap handler.
        HookTarget(KEY_CLICKS, "Clickable chat rows") { bridge ->
            bridge.photoTaps().flatMap { tap ->
                val row = tap.paramTypeNames[2]
                tap.declaredClass?.interfaces.orEmpty().flatMap { handler ->
                    bridge.findMethod { matcher { name = "<init>"; paramTypes(SESSION, handler.name, null, "boolean", "boolean", "boolean") } }
                }.mapNotNull { it.declaredClass }.distinctBy { it.name }
                    .flatMap { it.methods }.filter { row in it.paramTypeNames && it.returnTypeName == it.paramTypeNames.firstOrNull() }
            }
        },
        // The voice message fetcher; the loader inside it handles every kind of address, encrypted ones too.
        HookTarget(KEY_FETCH, "Encrypted file loader") { ChatVoiceSaveHook.fetchers(it) },
        // boolean (): whether you sent a message. The photo tap reads the field behind it.
        HookTarget(KEY_OWN, "Own message") { bridge ->
            bridge.photoTaps().flatMap { tap ->
                tap.usingFields.map { it.field }.distinctBy { it.descriptor }
                    .filter { it.typeName == "boolean" && it.declaredClassName != tap.declaredClassName && !it.declaredClassName.startsWith("com.facebook.") }
                    .flatMap { field ->
                        // Not field.readers: that makes DexKit index all of Facebook first.
                        field.declaredClass.methods.filter { getter ->
                            getter.returnTypeName == "boolean" && getter.paramTypeNames.isEmpty() &&
                                getter.usingFields.any { it.field.descriptor == field.descriptor }
                        }
                    }
            }.distinctBy { it.descriptor }
        },
    )

    /** void (chat, message) */
    private fun DexKitBridge.binders(text: String, match: StringMatchType): List<MethodData> =
        findMethod { matcher { addUsingString(text, match) } }
            .filter { it.returnTypeName == "void" && it.paramTypeNames.size == 2 && it.paramTypeNames[0] == THREAD_KEY }

    private fun DexKitBridge.photoTaps(): List<MethodData> =
        findMethod { matcher { addUsingString(PHOTO_CAST, StringMatchType.Equals) } }.filter {
            it.returnTypeName == "void" && it.paramTypeNames.size == 3 &&
                it.paramTypeNames.take(2) == listOf("android.content.Context", "android.view.View")
        }

    fun install(module: XposedInterface, found: Map<String, List<Method>>) {
        if (!Settings.getBoolean(Settings.CHAT_VIEW_ONCE_UNLIMITED, false)) return
        for ((key, label) in listOf(KEY_OPENED to "view-once report", KEY_OPENED_ENCRYPTED to "view-once report, encrypted chats")) {
            val methods = found[key].orEmpty()
            if (methods.isEmpty()) {
                L.w(TAG, "$label: not found in this Facebook version")
                continue
            }
            MethodHooks.hookAll(module, TAG, label, methods) {
                L.i(TAG, "blocked: $label")
                null
            }
        }
        val taps = found[KEY_TAP].orEmpty()
        if (taps.isEmpty()) L.w(TAG, "view-once tap: not found in this Facebook version")
        else MethodHooks.hookAll(module, TAG, "view-once tap", taps, PlayableTap)
        val clicks = found[KEY_CLICKS].orEmpty().singleOrNull()
        val own = found[KEY_OWN].orEmpty().singleOrNull()
        val fetch = found[KEY_FETCH].orEmpty().singleOrNull()
        val handler = taps.firstOrNull()?.declaringClass?.interfaces?.singleOrNull()
        if (clicks == null || own == null || fetch == null || handler == null) {
            return L.w(TAG, "view-once videos: not available in this Facebook version")
        }
        MethodHooks.hookAll(module, TAG, "view-once videos", listOf(clicks), ClickableVideos(taps.first(), handler, own, fetch))
    }

    /** Gives the row class of view-once videos the tap handler that Facebook left empty. */
    private class ClickableVideos(
        private val tap: Method,
        private val handler: Class<*>,
        private val own: Method,
        private val fetch: Method,
    ) : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            runCatching {
                val rows = chain.thisObject ?: return@runCatching
                val slot = fields(rows.javaClass).single { it.type == handler }
                if (slot.get(rows) == null && chain.args.any { tap.parameterTypes[2].isInstance(it) && receivedVideo(it) != null }) {
                    val session = checkNotNull(fields(rows.javaClass).single { it.type.name == SESSION }.get(rows))
                    slot.set(rows, videoTap(session))
                }
            }.onFailure { L.w(TAG, "view-once videos: no tap handler", it) }
            return chain.proceed()
        }

        /** The message in [row], if it is a view-once video from someone else. */
        private fun receivedVideo(row: Any?): Any? = row?.let(::partsOf)?.firstOrNull(own.declaringClass::isInstance)?.takeIf { message ->
            fields(message.javaClass).any { it.type.name == VIDEO } && stateOfMessage(message) != null &&
                own.apply { isAccessible = true }.invoke(message) == false
        }

        private fun videoTap(session: Any): Any = Proxy.newProxyInstance(handler.classLoader, arrayOf(handler)) { proxy, method, args ->
            when {
                method.name == "equals" && method.parameterCount == 1 -> proxy === args[0]
                method.name == "hashCode" && method.parameterCount == 0 -> System.identityHashCode(proxy)
                method.name == "toString" && method.parameterCount == 0 -> "ViewOnceVideoTap"
                method.returnType == java.lang.Boolean.TYPE -> runCatching { receivedVideo(args[0]) != null }.getOrDefault(false)
                // The label of an action nobody asks this handler for.
                method.returnType == Integer.TYPE -> android.R.string.untitled
                else -> {
                    runCatching {
                        receivedVideo(args[2])?.let { video ->
                            val addresses = addressesOf(video)
                            L.i(TAG, "view-once video tapped, ${addresses.size} address(es): ${addresses.map { it.scheme }.distinct()}")
                            ChatVideoPlayer.open(args[0] as Context) { file, isWanted -> load(session, addresses, file, isWanted) }
                        }
                    }.onFailure { L.w(TAG, "view-once video not opened", it) }
                    null
                }
            }
        }

        /** Facebook waits five seconds for an encrypted file, while the download goes on. */
        private fun load(session: Any, addresses: List<Uri>, file: File, isWanted: () -> Boolean) {
            check(addresses.isNotEmpty()) { "no address" }
            val loader = FileLoader(fetch, session)
            var failure: Throwable? = null
            repeat(6) {
                for (address in addresses) {
                    if (!isWanted()) return
                    runCatching { if (loader.load(address, file)) return }.onFailure { failure = it }
                }
                Thread.sleep(500)
            }
            throw failure ?: IllegalStateException("no video at any address")
        }
    }

    /** Facebook's file loader, taken out of its voice message [fetch]er. */
    private class FileLoader(fetch: Method, private val session: Any) {
        private val loader: Any
        private val run: Method
        private val request: Constructor<*>
        private val caller: Any

        init {
            val fetcher = fetch.parameterTypes[1].getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            val (owner, method, constructor) = fields(fetcher.javaClass).firstNotNullOf { field ->
                field.get(fetcher)?.let { value ->
                    generateSequence<Class<*>>(value.javaClass) { it.superclass }.flatMap { it.declaredMethods.asSequence() }
                        .filter { it.returnType == Any::class.java && it.parameterCount == 2 && it.parameterTypes[0].name == SESSION }
                        .firstNotNullOfOrNull { method -> requestOf(method.parameterTypes[1])?.let { Triple(value, method, it) } }
                }
            }
            loader = owner
            run = method.apply { isAccessible = true }
            request = constructor.apply { isAccessible = true }
            val type = request.parameterTypes[1]
            caller = type.declaredMethods.first { Modifier.isStatic(it.modifiers) && it.returnType == type && it.parameterTypes.toList() == listOf(Class::class.java, String::class.java) }
                .apply { isAccessible = true }.invoke(null, owner.javaClass, "video_download")!!
        }

        /** (address, who asks, what to do with the content) */
        private fun requestOf(type: Class<*>): Constructor<*>? = type.declaredConstructors.firstOrNull { constructor ->
            constructor.parameterTypes.let { it.size == 3 && it[0] == Uri::class.java && it[1].name == CALLER && it[2].isInterface }
        }

        /** False when the address leads to something else, such as the preview picture. */
        fun load(address: Uri, file: File): Boolean {
            val reader = request.parameterTypes[2]
            val save = Proxy.newProxyInstance(reader.classLoader, arrayOf(reader)) { proxy, method, args ->
                when {
                    method.name == "equals" && method.parameterCount == 1 -> proxy === args[0]
                    method.name == "hashCode" && method.parameterCount == 0 -> System.identityHashCode(proxy)
                    method.name == "toString" && method.parameterCount == 0 -> "ViewOnceVideo"
                    else -> save(args.first { it is InputStream } as InputStream, file)
                }
            }
            return run.invoke(loader, session, request.newInstance(address, caller, save)) == true
        }

        private fun save(input: InputStream, file: File): Boolean {
            val head = ByteArray(12)
            var size = 0
            while (size < head.size) size += input.read(head, size, head.size - size).also { if (it <= 0) return false }
            if (!isVideo(head)) return false
            file.outputStream().use { it.write(head); input.copyTo(it) }
            return true
        }
    }

    /** From the file's first bytes: MP4 and MOV, or WebM. */
    internal fun isVideo(head: ByteArray): Boolean =
        head.size >= 8 && (String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp" || head.take(4) == listOf(0x1a, 0x45, 0xdf, 0xa3).map { it.toByte() })

    /** Every address in a video message, the video's own before the attachment's, one of which is the preview. */
    private fun addressesOf(message: Any): List<Uri> {
        val attachment = fields(message.javaClass).first { it.type.name == VIDEO }.get(message) ?: return emptyList()
        val sources = fields(attachment.javaClass).filter { it.type.name == IMMUTABLE_LIST }.flatMap { (it.get(attachment) as? List<*>).orEmpty() }
        return (sources.filterNotNull() + attachment).flatMap { owner ->
            fields(owner.javaClass).filter { it.type == Uri::class.java }.mapNotNull { it.get(owner) as? Uri }
        }.filter { !it.scheme.isNullOrEmpty() }.distinct()
    }

    private object PlayableTap : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val state = runCatching { chain.args[2]?.let(::stateOfRow) }
                .onFailure { L.w(TAG, "view-once tap: state not readable", it) }.getOrNull()
                ?: return chain.proceed()
            val playable = state.playable
            L.i(TAG, "view-once tap: Facebook calls it ${if (playable) "playable" else "used"}")
            if (playable) return chain.proceed()
            state.playable = true
            try {
                return chain.proceed()
            } finally {
                state.playable = false
            }
        }
    }

    /** A message's view-once state: its kind, what happened to it, and whether it may be opened. */
    internal class State(private val owner: Any, private val flag: Field) {
        var playable: Boolean
            get() = flag.getBoolean(owner)
            set(value) = flag.setBoolean(owner, value)
    }

    /** The row hands out its message, which keeps such extras in a map. */
    private fun stateOfRow(row: Any): State? = partsOf(row).firstNotNullOfOrNull(::stateOfMessage)

    private fun partsOf(row: Any): Sequence<Any> = row.javaClass.methods.asSequence()
        .filter { it.parameterCount == 0 && it.returnType.isInterface && !Modifier.isStatic(it.modifiers) }
        .mapNotNull { getter ->
            getter.isAccessible = true
            runCatching { getter.invoke(row) }.getOrNull()
        }

    internal fun stateOfMessage(message: Any): State? = fields(message.javaClass)
        .filter { it.type == Map::class.java }
        .firstNotNullOfOrNull { field -> (field.get(message) as? Map<*, *>)?.values?.firstNotNullOfOrNull { it?.let(::viewOnce) } }

    /** Null unless [extra] is the state of a view-once message. */
    private fun viewOnce(extra: Any): State? {
        // Java's and Android's own classes don't allow a look inside.
        if (extra.javaClass.classLoader == null || extra.javaClass.classLoader == Any::class.java.classLoader) return null
        val all = fields(extra.javaClass)
        if (all.none { it.type.isEnum && (it.get(extra) as? Enum<*>)?.name == "VIEW_ONCE" }) return null
        return all.singleOrNull { it.type == java.lang.Boolean.TYPE }?.let { State(extra, it) }
    }

    private fun fields(type: Class<*>): List<Field> = generateSequence(type) { it.superclass }.takeWhile { it != Any::class.java }
        .flatMap { it.declaredFields.asSequence() }.filter { !Modifier.isStatic(it.modifiers) }.onEach { it.isAccessible = true }.toList()
}
