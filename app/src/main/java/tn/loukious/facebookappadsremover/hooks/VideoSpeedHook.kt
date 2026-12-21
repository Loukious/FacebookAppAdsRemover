package tn.loukious.facebookappadsremover.hooks

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.Settings
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap

/**
 * Plays every video at the speed picked in the module settings.
 *
 * Facebook's own speed menu changes the speed of the video on screen only;
 * the next video starts at 1x again. This applies the chosen speed when the
 * player starts a different video. Repeated start events for the same video
 * preserve speed changes made in Facebook's menu.
 *
 * Nothing is looked up by an obfuscated name. The player class is the one
 * [VideoResumeHook] already finds, its start event is the analytics method
 * `maybeTrackVideoStart` (a real name that survives obfuscation), and the
 * speed setter is the only `void (float)` method the player declares, which
 * is what the speed menu itself calls. If that shape is not unique on some
 * Facebook version the hook stays off and says so in the log.
 */
object VideoSpeedHook {
    private const val TAG = "FBAR.VideoSpeed"

    /** Chosen speed, "off" or empty = Facebook's own. */
    private val SPEEDS = mapOf("1.25" to 1.25f, "1.5" to 1.5f, "1.75" to 1.75f, "2" to 2f, "2.5" to 2.5f, "3" to 3f)

    /** The configured speed, or null while the setting is off or unreadable. */
    private fun configuredSpeed(): Float? = SPEEDS[Settings.getString(Settings.VIDEO_SPEED, "off")]

    /** Hooks [start] when [playerClass] has a unique speed setter. */
    fun install(
        module: XposedInterface,
        playerClass: Class<*>,
        start: Method?,
        videoIdOf: (Any) -> String?,
    ): XposedInterface.HookHandle? {
        if (start == null || Modifier.isStatic(start.modifiers)) return null
        return runCatching {
            val candidates = playerClass.declaredMethods.filter {
                it.parameterCount == 1 && it.parameterTypes[0] == java.lang.Float.TYPE &&
                    it.returnType == java.lang.Void.TYPE &&
                    !Modifier.isAbstract(it.modifiers) && !Modifier.isStatic(it.modifiers)
            }
            val method = candidates.singleOrNull() ?: run {
                L.w(TAG, "speed setter not unique on ${playerClass.name}: " +
                    candidates.joinToString { it.name }.ifEmpty { "none" })
                return null
            }
            method.isAccessible = true
            val handle = module.hook(start).intercept(StartHooker(method, videoIdOf))
            L.i(TAG, "video speed hook installed on ${playerClass.name}.${method.name}")
            handle
        }.getOrElse {
            L.w(TAG, "video speed hook failed", it)
            null
        }
    }

    private class StartHooker(
        private val setter: Method,
        private val videoIdOf: (Any) -> String?,
    ) : Hooker {
        private class Playback(val videoId: String)

        private val playbacks = WeakHashMap<Any, Playback>()

        override fun intercept(chain: XposedInterface.Chain): Any? {
            val result = chain.proceed()
            val player = chain.thisObject ?: return result
            runCatching { applyDefault(player) }
                .onFailure { L.w(TAG, "setting video speed failed", it) }
            return result
        }

        private fun applyDefault(player: Any) {
            val speed = configuredSpeed() ?: return
            val videoId = videoIdOf(player) ?: return
            val playback = synchronized(playbacks) {
                if (playbacks[player]?.videoId == videoId) return
                // Setting speed can itself cause another playback callback.
                Playback(videoId).also { playbacks[player] = it }
            }
            try {
                setter.invoke(player, speed)
            } catch (failure: Throwable) {
                synchronized(playbacks) {
                    if (playbacks[player] === playback) playbacks.remove(player)
                }
                throw failure
            }
        }
    }
}
