package tn.loukious.facebookappadsremover.hooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URL

class PrivacyFeaturesTest {
    private enum class AppState { UNKNOWN, FOREGROUND, BACKGROUND }
    private enum class Status { DISABLED, ACTIVE, IDLE, OFFLINE }

    @Test fun presenceSaysOffline() {
        assertEquals(
            listOf(AppState.BACKGROUND, null, Status.OFFLINE, 5L, "ACTIVE"),
            ActiveStatusHook.quiet(listOf(AppState.FOREGROUND, null, Status.ACTIVE, 5L, "ACTIVE")).toList(),
        )
        assertEquals(listOf(Status.OFFLINE, Status.DISABLED), ActiveStatusHook.quiet(listOf(Status.IDLE, Status.DISABLED)).toList())
    }

    @Test fun onlyReportsAreBlocked() {
        for (address in listOf(
            "https://graph.facebook.com/logging_client_events", "https://b-www.facebook.com/mobile/reliability_event_log_upload/?a=1",
        )) assertTrue(address, TelemetryHook.isReport(URL(address).path))
        for (address in listOf("https://graph.facebook.com/graphql", "https://example.com/?u=/logging_client_events"))
            assertFalse(address, TelemetryHook.isReport(URL(address).path))
        assertFalse(TelemetryHook.isReport(null))
    }

    @Test fun internalMenuRequestsExpireAndRunOnce() {
        assertTrue(InternalMenu.isDue(request = 1000, handled = 0, now = 5000))
        assertFalse(InternalMenu.isDue(request = 1000, handled = 1000, now = 5000))
        assertFalse(InternalMenu.isDue(request = 1000, handled = 0, now = 100_000))
        assertFalse(InternalMenu.isDue(request = 9000, handled = 0, now = 5000))
    }

    @Test fun onlyInternalScreensAreKeptOpen() {
        assertTrue(InternalMenu.isInternal("com.facebook.katana.internsettingsactivity.InternSettingsActivity"))
        assertFalse(InternalMenu.isInternal("com.facebook.katana.activity.FbMainTabActivity"))
        assertFalse(InternalMenu.isInternal("com.facebook.voltron.ui.impl.AppModuleDownloadActivity2"))
    }

    @Test fun gatekeeperSearchTakesAnyLength() {
        val names = listOf("zero_rating", "android_b", "android_b", "fb_app")
        assertEquals(listOf("android_b", "fb_app", "zero_rating"), GatekeeperEditor.matching(names, ""))
        assertEquals(listOf("zero_rating"), GatekeeperEditor.matching(names, "Z"))
        assertEquals(emptyList<String>(), GatekeeperEditor.matching(names, "q"))
    }

    @Suppress("unused")
    private class Names { fun a() = arrayListOf("x"); fun b() = "checksum"; fun c() = 1 }

    @Test fun recognizesAListOfNames() {
        assertEquals("a", GatekeeperEditor.listMethod(Names::class.java)?.name)
        assertEquals(null, GatekeeperEditor.listMethod(String::class.java))
    }

    @Test fun settingsWithoutANameAreCalledByTheirNumber() {
        val list = "v2,abc:def,4\n*_9,,9\n_1,,c\n*fb_marketplace,2,8\nratings_v2,\n*_58766,-1,e58e\n_0,,6\n_2,2,a\n*_7,,1\nEND"
        assertEquals(listOf("9:_9:1:_1", "58766:_58766:0:_0:2:_2", "7:_7"), MobileConfigNames.mapping(list.lineSequence()))
    }

    @Test fun settingsGetTheirRealNameOrAHint() {
        val labels = MobileConfigNames.labels("9=real_name\t1=is_enabled\n58766~reels player, story tile\t2~story tile\n7~\t0~x\n\nbad".lineSequence())
        val list = "v2,abc:def,4\n*_9,,9\n_1,,c\n_3,\n*_58766,-1,e58e\n_0,,6\n_2,2,a\n*_7,,1\nEND"
        assertEquals(
            listOf("9:real_name:1:is_enabled:3:_3", "58766:_58766 (reels player, story tile):0:_0:2:_2 (story tile)", "7:_7"),
            MobileConfigNames.mapping(list.lineSequence(), labels),
        )
    }

    @Test fun shippedLabelsAreReadable() {
        val text = MobileConfigNames::class.java.getResourceAsStream("/mobileconfig/names.txt")!!.bufferedReader().readText()
        assertFalse(':' in text) // Facebook separates names with it.
        assertEquals(text.trim().lines().size, MobileConfigNames.labels(text.trim().lineSequence()).size)
    }

    @Test fun voiceFilesAreRecognizedByContent() {
        fun type(vararg bytes: Int) = ChatVoiceSaveHook.audioType(ByteArray(16).also { head -> bytes.forEachIndexed { at, byte -> head[at] = byte.toByte() } })?.first
        assertEquals("ogg", type(0x4f, 0x67, 0x67, 0x53))
        assertEquals("m4a", type(0, 0, 0, 0x20, 0x66, 0x74, 0x79, 0x70))
        assertEquals("aac", type(0xff, 0xf1))
        assertEquals("mp3", type(0xff, 0xfb))
        assertEquals(null, type(0x3c, 0x68, 0x74, 0x6d))
    }

    private class Voice(@JvmField val bitrateBps: Int, @JvmField val enableDtx: Boolean, @JvmField val sampleRate: Int)

    @Test fun onlyKnownVoiceOptionsChange() {
        val voice = Voice(24_000, true, 16_000)
        ChatMediaHook.change(voice, ChatMediaHook::encoderValue)
        assertEquals(256_000, Voice::class.java.getField("bitrateBps").getInt(voice))
        assertFalse(Voice::class.java.getField("enableDtx").getBoolean(voice))
        assertEquals(16_000, Voice::class.java.getField("sampleRate").getInt(voice))
    }

    private enum class Kind { NONE, VIEW_ONCE, ALLOW_REPLAY }
    private class Extra(@JvmField val kind: Kind, @JvmField val playable: Boolean)
    private open class Message(@JvmField val extras: Map<Any, Any>)
    private class PhotoMessage(extras: Map<Any, Any>) : Message(extras)

    @Test fun viewOncePhotosCanBeMadePlayableAndBack() {
        val extra = Extra(Kind.VIEW_ONCE, false)
        val state = ChatViewOnceHook.stateOfMessage(PhotoMessage(mapOf("other" to "text", "state" to extra)))!!
        assertFalse(state.playable)
        state.playable = true
        assertTrue(Extra::class.java.getField("playable").getBoolean(extra))
        state.playable = false
        assertFalse(Extra::class.java.getField("playable").getBoolean(extra))
    }

    @Test fun otherPhotosHaveNoViewOnceState() {
        assertEquals(null, ChatViewOnceHook.stateOfMessage(PhotoMessage(mapOf("state" to Extra(Kind.ALLOW_REPLAY, false)))))
        assertEquals(null, ChatViewOnceHook.stateOfMessage(PhotoMessage(emptyMap())))
    }

    @Test fun videosAreRecognizedByContent() {
        fun head(vararg bytes: Int) = ByteArray(12).also { head -> bytes.forEachIndexed { at, byte -> head[at] = byte.toByte() } }
        assertTrue(ChatViewOnceHook.isVideo(head(0, 0, 0, 0x18, 0x66, 0x74, 0x79, 0x70)))
        assertTrue(ChatViewOnceHook.isVideo(head(0x1a, 0x45, 0xdf, 0xa3)))
        assertFalse(ChatViewOnceHook.isVideo(head(0xff, 0xd8, 0xff, 0xe0)))
        assertFalse(ChatViewOnceHook.isVideo(ByteArray(0)))
    }
}
