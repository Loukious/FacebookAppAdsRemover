package tn.loukious.facebookappadsremover.hooks

import tn.loukious.facebookappadsremover.core.L
import kotlin.concurrent.thread

/**
 * The parts of the built-in Messenger that only exist as native code.
 *
 * Encrypted chats: [hideSeen] marks chats as read with `read-self`, the type
 * Facebook itself uses in chats whose read receipts are off; it reaches only
 * the account's own devices. [uploadAlways] stops it from reusing an earlier,
 * shrunken upload of the same file. [recordFaithfully] switches the voice
 * encoder from its mode for phone calls to the one for audio.
 */
internal object NativeChat {
    private const val TAG = "FBAR.Chat"
    private const val NOT_LOADED = 1
    private val RESULTS = listOf(
        "installed", "library not loaded", "code not found in this version", "code is ambiguous",
        "code can't be changed", "needs a 64-bit ARM device",
    )

    private external fun readSelf(): Int
    private external fun noReuse(): Int
    private external fun audioMode(): Int

    fun hideSeen() = whenLoaded("encrypted chats read without seen", ::readSelf)
    fun uploadAlways() = whenLoaded("new upload for every send", ::noReuse)

    private var recorderTried = false

    /** Call when a recording starts, before its encoder exists. */
    @Synchronized
    fun recordFaithfully() {
        if (recorderTried) return
        recorderTried = true
        run("voice encoder in audio mode", ::audioMode)
    }

    private fun whenLoaded(name: String, patch: () -> Int) {
        thread(name = "fbar-chat", isDaemon = true) {
            var tries = 0
            while (run(name, patch, quietly = tries < 300) == NOT_LOADED && tries++ < 300) Thread.sleep(200)
        }
    }

    private fun run(name: String, patch: () -> Int, quietly: Boolean = false): Int = runCatching {
        System.loadLibrary("fbarchat")
        patch().also { if (it != NOT_LOADED || !quietly) L.i(TAG, "$name: ${RESULTS.getOrElse(it) { code -> "error $code" }}") }
    }.onFailure { L.w(TAG, "$name: native patch failed", it) }.getOrDefault(-1)
}
