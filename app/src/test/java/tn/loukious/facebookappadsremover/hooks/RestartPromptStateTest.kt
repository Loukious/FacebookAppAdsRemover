package tn.loukious.facebookappadsremover.hooks

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestartPromptStateTest {
    private val loaded = mapOf<String, Any>("ads" to true, "keywords" to "")
    private val state = RestartPromptState(loaded)

    @Test fun asksOnlyWhileSettingsDifferFromTheLoadedOnes() {
        assertFalse(state.shouldAsk(loaded))
        assertTrue(state.shouldAsk(loaded + ("ads" to false)))
        assertTrue(state.shouldAsk(loaded + ("keywords" to "crypto")))
        assertFalse("undoing the change needs no restart", state.shouldAsk(loaded.toMap()))
    }

    @Test fun laterStaysQuietUntilTheNextChange() {
        val changed = loaded + ("ads" to false)
        state.postpone(changed)
        assertFalse(state.shouldAsk(changed))
        assertTrue(state.shouldAsk(changed + ("keywords" to "crypto")))
    }

    @Test fun redoingAPostponedChangeAsksAgain() {
        val changed = loaded + ("ads" to false)
        state.postpone(changed)
        assertFalse(state.shouldAsk(loaded))
        assertTrue(state.shouldAsk(changed))
    }
}
