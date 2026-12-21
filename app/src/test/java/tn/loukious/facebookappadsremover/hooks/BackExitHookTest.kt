package tn.loukious.facebookappadsremover.hooks

import android.app.Activity
import android.content.SharedPreferences
import android.util.Log
import androidx.fragment.app.Fragment
import io.github.libxposed.api.XposedInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import tn.loukious.facebookappadsremover.core.Settings
import java.lang.reflect.Executable
import java.lang.reflect.Proxy

class BackExitHookTest {
    enum class Reason { PULL_TO_REFRESH, BACK_BUTTON_MANUAL }

    /** Shaped like the feed fragment: the original name and a static (reason, fragment) refresh. */
    class Feed(host: Activity? = null) : Fragment(host) {
        fun onBackPressed() = false

        fun isAtTop() = true

        fun scrollToTop() = Unit

        companion object {
            @JvmField val __redex_internal_original_name = "NewsFeedFragment"

            @JvmStatic fun refresh(reason: Reason, feed: Feed) = Unit

            @JvmStatic fun notRefresh(reason: String, feed: Feed) = Unit

            @JvmStatic fun otherEnum(state: Thread.State, feed: Feed) = Unit

            @JvmStatic fun alsoNot(reason: Reason, other: Other) = Unit

            @JvmStatic fun returnsSomething(reason: Reason, feed: Feed) = 1

            @JvmStatic fun controller(feed: Feed) = Controller()

            @JvmStatic fun count(feed: Feed) = 1
        }
    }

    /** Shaped like the data controller the fragment hands out. */
    class Controller {
        fun load(reason: Reason, extra: String) = Unit

        fun began(reason: Reason) = Unit

        fun unrelated(extra: String) = Unit

        fun answers(reason: Reason) = 1
    }

    class Other {
        companion object {
            @JvmField val __redex_internal_original_name = "NewsFeedFragmentDataController"
        }
    }

    class Unnamed

    @Test fun feedIsKnownByItsOriginalName() {
        assertTrue(BackExitHook.isFeed(Feed::class.java))
        assertFalse(BackExitHook.isFeed(Other::class.java))
        assertFalse(BackExitHook.isFeed(Unnamed::class.java))
    }

    @Test fun refreshIsTheStaticReasonAndFragmentMethod() {
        val found = Feed::class.java.declaredMethods.filter { BackExitHook.isRefresh(it, Feed::class.java) }
        assertEquals(listOf("refresh"), found.map { it.name })
    }

    @Test fun controllerRefreshesStartWithTheSameReason() {
        val feed = Feed::class.java
        val refreshes = feed.declaredMethods.filter { BackExitHook.isRefresh(it, feed) }
        val found = BackExitHook.controllerRefreshes(feed, refreshes)
        assertEquals(listOf("began", "load"), found.map { it.name }.sorted())
        assertTrue(found.all { it.declaringClass == Controller::class.java })
        assertTrue(BackExitHook.controllerRefreshes(feed, emptyList()).isEmpty())
    }

    @Test fun onlyTheBackButtonReasonIsSkipped() {
        assertTrue(BackExitHook.isBackReason(Reason.BACK_BUTTON_MANUAL))
        assertFalse(BackExitHook.isBackReason(Reason.PULL_TO_REFRESH))
        assertFalse(BackExitHook.isBackReason("BACK_BUTTON_MANUAL"))
        assertFalse(BackExitHook.isBackReason(null))
    }

    @Test fun failedBackRegistrationUnhooksAllPreviouslyRegisteredMethods() = withBackExitEnabled {
        val hooks = InstalledHooks(failOn = "onBackPressed")
        hooks.createFeed(Feed())

        assertEquals(setOf("isAtTop", "scrollToTop", "refresh", "began", "load"), hooks.removed.toSet())
        assertEquals(listOf(Fragment::class.java.declaredConstructors.single()), hooks.targets.toList())
    }

    @Test fun refusedMovePreservesBackAndItsImmediateAndPostedRefresh() = withBackExitEnabled {
        val host = Mockito.mock(Activity::class.java)
        Mockito.`when`(host.moveTaskToBack(true)).thenReturn(true, false)
        val hooks = InstalledHooks()
        val feed = Feed(host)
        hooks.createFeed(feed)

        // First exit succeeds, so the second press must also clear the old decision.
        assertEquals(true, hooks.pressBack(feed) {
            assertEquals(false, hooks.isAtTop(feed))
            false
        })
        assertEquals(false, hooks.pressBack(feed) {
            assertEquals(true, hooks.isAtTop(feed))
            assertTrue(hooks.scrollRuns(feed))
            assertTrue(hooks.refreshRuns(feed))
            false
        })
        assertTrue(hooks.refreshRuns(feed))
        assertTrue(hooks.controllerRefreshRuns())
        Mockito.verify(host, Mockito.times(2)).moveTaskToBack(true)
    }

    @Test fun successfulMoveConsumesBackAndSuppressesItsRefresh() = withBackExitEnabled {
        val host = Mockito.mock(Activity::class.java)
        Mockito.`when`(host.moveTaskToBack(true)).thenReturn(true)
        val hooks = InstalledHooks()
        val feed = Feed(host)
        hooks.createFeed(feed)

        assertTrue(hooks.refreshRuns(feed))
        assertEquals(true, hooks.pressBack(feed) {
            assertEquals(false, hooks.isAtTop(feed))
            assertEquals(false, hooks.isAtTop(feed))
            assertFalse(hooks.scrollRuns(feed))
            assertFalse(hooks.refreshRuns(feed))
            false
        })
        assertFalse(hooks.refreshRuns(feed))
        assertFalse(hooks.controllerRefreshRuns())
        assertTrue(hooks.refreshRuns(feed, Reason.PULL_TO_REFRESH))
        Mockito.verify(host).moveTaskToBack(true)
    }

    @Test fun backHandledAboveFeedLeavesTaskAlone() = withBackExitEnabled {
        val host = Mockito.mock(Activity::class.java)
        val hooks = InstalledHooks()
        val feed = Feed(host)
        hooks.createFeed(feed)

        assertEquals(true, hooks.pressBack(feed) { true })
        assertTrue(hooks.refreshRuns(feed))
        Mockito.verifyNoInteractions(host)
    }

    @Test fun autoRefreshBlockSkipsBackRefreshWithoutLeavingFeed() = withPrefs(
        Settings.FEED_AUTO_REFRESH_BLOCK to true,
    ) {
        val host = Mockito.mock(Activity::class.java)
        val hooks = InstalledHooks()
        val feed = Feed(host)
        hooks.createFeed(feed)

        assertEquals(false, hooks.pressBack(feed) {
            assertEquals(true, hooks.isAtTop(feed))
            assertTrue(hooks.scrollRuns(feed))
            assertFalse(hooks.refreshRuns(feed))
            false
        })
        assertFalse(hooks.refreshRuns(feed))
        assertFalse(hooks.controllerRefreshRuns())
        assertTrue(hooks.refreshRuns(feed, Reason.PULL_TO_REFRESH))
        Mockito.verifyNoInteractions(host)
    }

    private fun withBackExitEnabled(test: () -> Unit) =
        withPrefs(Settings.FEED_BACK_EXITS to true, test = test)

    private fun withPrefs(vararg entries: Pair<String, Boolean>, test: () -> Unit) {
        val field = Settings::class.java.getDeclaredField("prefs").apply { isAccessible = true }
        val previous = field.get(null)
        val prefs = Mockito.mock(SharedPreferences::class.java)
        for ((key, value) in entries) {
            Mockito.`when`(prefs.contains(key)).thenReturn(true)
            Mockito.`when`(prefs.getBoolean(key, false)).thenReturn(value)
        }
        Mockito.mockStatic(Log::class.java).use {
            field.set(null, prefs)
            try {
                test()
            } finally {
                field.set(null, previous)
            }
        }
    }

    private class InstalledHooks(failOn: String? = null) {
        private val callbacks = linkedMapOf<Executable, XposedInterface.Hooker>()
        val targets: Set<Executable> get() = callbacks.keys
        val removed = mutableListOf<String>()

        init {
            val module = Mockito.mock(XposedInterface::class.java)
            Mockito.`when`(module.hook(Mockito.any(Executable::class.java))).thenAnswer { call ->
                val target = call.getArgument<Executable>(0)
                val builder = Mockito.mock(XposedInterface.HookBuilder::class.java)
                Mockito.`when`(builder.intercept(Mockito.any(XposedInterface.Hooker::class.java)))
                    .thenAnswer { registration ->
                        check(target.name != failOn) { "Injected hook registration failure" }
                        callbacks[target] = registration.getArgument(0)
                        val handle = Mockito.mock(XposedInterface.HookHandle::class.java)
                        Mockito.doAnswer {
                            callbacks.remove(target)
                            removed += target.name
                            null
                        }.`when`(handle).unhook()
                        handle
                    }
                builder
            }
            Mockito.`when`(module.deoptimize(Mockito.any(Executable::class.java))).thenReturn(true)
            assertTrue(BackExitHook.install(module, requireNotNull(Feed::class.java.classLoader)))
        }

        fun createFeed(feed: Feed) {
            assertNull(invoke(Fragment::class.java.declaredConstructors.single(), feed) { null })
        }

        fun pressBack(feed: Feed, original: () -> Boolean): Any? =
            invoke(Feed::class.java.getDeclaredMethod("onBackPressed"), feed, original = original)

        fun isAtTop(feed: Feed): Any? =
            invoke(Feed::class.java.getDeclaredMethod("isAtTop"), feed) { true }

        fun scrollRuns(feed: Feed): Boolean =
            runs(Feed::class.java.getDeclaredMethod("scrollToTop"), feed)

        fun refreshRuns(feed: Feed, reason: Reason = Reason.BACK_BUTTON_MANUAL): Boolean {
            val method = Feed::class.java.getDeclaredMethod("refresh", Reason::class.java, Feed::class.java)
            return runs(method, null, listOf(reason, feed))
        }

        fun controllerRefreshRuns(): Boolean {
            val method = Controller::class.java.getDeclaredMethod("began", Reason::class.java)
            return runs(method, Controller(), listOf(Reason.BACK_BUTTON_MANUAL))
        }

        private fun runs(target: Executable, receiver: Any?, args: List<Any?> = emptyList()): Boolean {
            var ran = false
            invoke(target, receiver, args) {
                ran = true
                null
            }
            return ran
        }

        private fun invoke(
            target: Executable,
            receiver: Any?,
            args: List<Any?> = emptyList(),
            original: () -> Any?,
        ): Any? {
            val chainType = XposedInterface.Chain::class.java
            val chain = Proxy.newProxyInstance(chainType.classLoader, arrayOf(chainType)) { _, method, _ ->
                when (method.name) {
                    "getThisObject" -> receiver
                    "getExecutable" -> target
                    "getArgs" -> args
                    "proceed" -> original()
                    else -> error(method.name)
                }
            } as XposedInterface.Chain
            return callbacks.getValue(target).intercept(chain)
        }
    }
}
