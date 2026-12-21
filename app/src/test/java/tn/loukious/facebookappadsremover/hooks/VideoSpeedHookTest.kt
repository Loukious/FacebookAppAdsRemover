package tn.loukious.facebookappadsremover.hooks

import android.content.SharedPreferences
import android.util.Log
import io.github.libxposed.api.XposedInterface
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.mockito.MockedStatic
import org.mockito.Mockito
import tn.loukious.facebookappadsremover.core.Settings

class VideoSpeedHookTest {
    private class Player(var videoId: String? = "first") {
        var appliedRates = mutableListOf<Float>()
            private set
        var afterSet: (() -> Unit)? = null

        fun maybeTrackVideoStart(reason: String) = reason

        fun playbackRate(rate: Float) {
            appliedRates += rate
            afterSet?.invoke()
        }
    }

    private class AmbiguousPlayer {
        fun maybeTrackVideoStart(reason: String) = reason
        fun playbackRate(rate: Float) = Unit
        fun anotherFloatMethod(value: Float) = Unit
    }

    private val prefsField = Settings::class.java.getDeclaredField("prefs").apply { isAccessible = true }
    private val prefs = Mockito.mock(SharedPreferences::class.java)
    private lateinit var logs: MockedStatic<Log>
    private var previousPrefs: Any? = null

    @Before fun setUp() {
        logs = Mockito.mockStatic(Log::class.java)
        previousPrefs = prefsField.get(null)
        prefsField.set(null, prefs)
        chooseSpeed("2")
    }

    @After fun tearDown() {
        prefsField.set(null, previousPrefs)
        logs.close()
    }

    @Test fun repeatedStartPreservesManualSpeedAndDifferentVideosGetTheDefault() {
        val hook = install()
        val player = Player()

        assertStart(hook, player)
        player.playbackRate(1.25f)
        assertStart(hook, player)
        assertEquals(listOf(2f, 1.25f), player.appliedRates)

        player.videoId = "second"
        assertStart(hook, player)
        player.videoId = "first"
        assertStart(hook, player)
        assertEquals(listOf(2f, 1.25f, 2f, 2f), player.appliedRates)

        val otherPlayer = Player()
        assertStart(hook, otherPlayer)
        assertEquals(listOf(2f), otherPlayer.appliedRates)
    }

    @Test fun setterTriggeredStartDoesNotApplyAgainAndSetterFailureCanRetry() {
        val hook = install()
        val player = Player()
        player.afterSet = {
            player.afterSet = null
            assertStart(hook, player)
            throw IllegalStateException("Player temporarily rejected the speed")
        }

        assertStart(hook, player)
        assertEquals(listOf(2f), player.appliedRates)
        assertStart(hook, player)
        assertStart(hook, player)
        assertEquals(listOf(2f, 2f), player.appliedRates)
    }

    @Test fun offOrUnknownVideoLeavesPlaybackAlone() {
        val hook = install()
        val player = Player(null)
        assertStart(hook, player)

        player.videoId = "first"
        chooseSpeed("off")
        assertStart(hook, player)
        assertEquals(emptyList<Float>(), player.appliedRates)
    }

    @Test fun ambiguousSetterLeavesStartUnhooked() {
        val module = Mockito.mock(XposedInterface::class.java)
        val cls = AmbiguousPlayer::class.java
        val start = cls.getDeclaredMethod("maybeTrackVideoStart", String::class.java)

        assertNull(VideoSpeedHook.install(module, cls, start) { "first" })
        Mockito.verifyNoInteractions(module)
    }

    private fun chooseSpeed(speed: String) {
        Mockito.`when`(prefs.getString(Settings.VIDEO_SPEED, "off")).thenReturn(speed)
    }

    private fun install(): XposedInterface.Hooker {
        val module = Mockito.mock(XposedInterface::class.java)
        val builder = Mockito.mock(XposedInterface.HookBuilder::class.java)
        val handle = Mockito.mock(XposedInterface.HookHandle::class.java)
        val cls = Player::class.java
        val start = cls.getDeclaredMethod("maybeTrackVideoStart", String::class.java)
        Mockito.`when`(module.hook(start)).thenReturn(builder)
        Mockito.`when`(builder.intercept(Mockito.any(XposedInterface.Hooker::class.java))).thenReturn(handle)

        assertSame(handle, VideoSpeedHook.install(module, cls, start) { (it as Player).videoId })
        val callback = org.mockito.ArgumentCaptor.forClass(XposedInterface.Hooker::class.java)
        Mockito.verify(builder).intercept(callback.capture())
        return callback.value
    }

    private fun assertStart(hook: XposedInterface.Hooker, player: Player) {
        val chain = Mockito.mock(XposedInterface.Chain::class.java)
        val result = Any()
        Mockito.`when`(chain.thisObject).thenReturn(player)
        Mockito.`when`(chain.proceed()).thenReturn(result)

        assertSame(result, hook.intercept(chain))
        Mockito.verify(chain).proceed()
    }
}
