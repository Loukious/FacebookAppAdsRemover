package tn.loukious.facebookappadsremover.hooks

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Handler
import android.os.Looper
import io.github.libxposed.api.XposedInterface
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.Settings
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Copies links without tracking.
 *
 * Tracking parameters go before the text reaches the clipboard. A
 * `facebook.com/share/…` link is itself made for one share, so the post behind
 * it is looked up and replaces the link a moment later, unless something else
 * was copied in between. The lookup carries no login.
 */
object CopiedLinksHook {
    private const val TAG = "FBAR.CopiedLinks"
    private const val TIMEOUT_MS = 8_000
    private const val MAX_REDIRECTS = 5

    private var installed = false
    private val worker by lazy { Executors.newSingleThreadExecutor { Thread(it, "fbar-links").apply { isDaemon = true } } }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val copies = AtomicInteger()

    /** True while the looked-up address is put on the clipboard: not a new copy by the user. */
    @Volatile var replacing = false
        private set

    private fun enabled() = Settings.getBoolean(Settings.LINKS_CLEAN_COPIED, false)

    fun install(module: XposedInterface) {
        if (installed) return
        val copy = ClipboardManager::class.java.getDeclaredMethod("setPrimaryClip", ClipData::class.java)
        module.hook(copy).intercept { chain ->
            val clip = chain.args[0] as? ClipData
            if (replacing || clip == null || !enabled()) return@intercept chain.proceed()
            val copyNumber = copies.incrementAndGet()
            val cleaned = runCatching { cleaned(clip) }.onFailure { L.w(TAG, "link left as it was", it) }.getOrNull()
            val result = if (cleaned == null) chain.proceed() else chain.proceed(arrayOf<Any?>(cleaned))
            // Not the links themselves: the log must not record what is shared.
            if (cleaned != null) L.i(TAG, "tracking removed from a copied link")
            val link = (cleaned ?: clip).takeIf { it.itemCount == 1 }?.getItemAt(0)?.text?.toString()?.trim()
            val clipboard = chain.thisObject as? ClipboardManager
            if (link != null && clipboard != null && LinkCleaner.isShareLink(link)) lookUp(clipboard, link, copyNumber)
            result
        }
        installed = true
        L.i(TAG, "copied links: ready (enabled=${enabled()})")
    }

    /** Null when there is nothing to remove. */
    private fun cleaned(clip: ClipData): ClipData? {
        var changed = false
        val items = (0 until clip.itemCount).map { index ->
            val item = clip.getItemAt(index)
            val text = item.text?.toString() ?: return@map item
            val clean = LinkCleaner.cleanText(text)
            if (clean == text) return@map item
            changed = true
            // HTML would carry the old address along.
            ClipData.Item(clean, null, item.intent, item.uri)
        }
        if (!changed) return null
        return ClipData.newPlainText(clip.description.label, "").let { base ->
            ClipData(base.description, items.first()).apply { items.drop(1).forEach(::addItem) }
        }
    }

    private fun lookUp(clipboard: ClipboardManager, link: String, copyNumber: Int) = worker.execute {
        val post = runCatching { follow(link) }.onFailure { L.w(TAG, "share link kept: ${it.javaClass.simpleName}") }.getOrNull()
        if (post == null) {
            L.i(TAG, "share link kept: it doesn't lead to a post")
            return@execute
        }
        main.post {
            if (copies.get() != copyNumber) return@post
            replacing = true
            try {
                clipboard.setPrimaryClip(ClipData.newPlainText("link", post))
                L.i(TAG, "share link replaced by the post's address")
            } catch (e: Exception) {
                L.w(TAG, "share link kept", e)
            } finally {
                replacing = false
            }
        }
    }

    internal fun follow(link: String): String? {
        var address = link
        repeat(MAX_REDIRECTS) {
            // Only Facebook is asked, never a site that a post links to.
            if (!LinkCleaner.isFacebook(address)) return null
            val url = URL(address)
            val connection = URL("https", url.host, url.file).openConnection() as HttpURLConnection
            val next = try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = TIMEOUT_MS
                connection.setRequestProperty("User-Agent", USER_AGENT)
                connection.getHeaderField("Location")
            } finally {
                connection.disconnect()
            } ?: return null
            address = URL(url, next).toString()
            LinkCleaner.sharedPost(address)?.let { return it }
        }
        return null
    }

    /** Facebook answers a full browser name with an error unless every other browser header is there as well. */
    private const val USER_AGENT = "Mozilla/5.0"
}
