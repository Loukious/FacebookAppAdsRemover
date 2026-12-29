package tn.loukious.facebookappadsremover.hooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tn.loukious.facebookappadsremover.core.Settings
import tn.loukious.facebookappadsremover.ui.TOGGLE_SECTIONS

class VideoColorRangeHookTest {
    private class FakeSetting(
        @JvmField val skipSetDataSpaceForSDR: Boolean,
        @JvmField val enableDynamicNDK: Boolean,
        @JvmField val enableDav1dJniV2: Boolean,
    )

    private class MinimalSetting(
        @JvmField val skipSetDataSpaceForSDR: Boolean,
    )

    private class UnrelatedSetting(
        @JvmField val unrelatedFlag: Boolean,
    )

    @Test fun clearsSkipSetDataSpaceForSdrOnJniV2WithoutTouchingDynamicNdk() {
        val fields = VideoColorRangeHook.resolveFields(FakeSetting::class.java)
        assertNotNull(fields)
        val setting = FakeSetting(
            skipSetDataSpaceForSDR = true,
            enableDynamicNDK = false,
            enableDav1dJniV2 = true,
        )

        val result = VideoColorRangeHook.patchSetting(setting, fields!!, sdkInt = 35)
        assertTrue(result.clearedSkipSdr)
        assertFalse(result.enabledDynamicNdk)
        assertEquals(true, result.jniV2)
        assertFalse(setting.skipSetDataSpaceForSDR)
        assertFalse(setting.enableDynamicNDK)
    }

    @Test fun clearsSkipAndEnablesDynamicNdkOnJniV1() {
        val fields = VideoColorRangeHook.resolveFields(FakeSetting::class.java)!!
        val setting = FakeSetting(
            skipSetDataSpaceForSDR = true,
            enableDynamicNDK = false,
            enableDav1dJniV2 = false,
        )

        val result = VideoColorRangeHook.patchSetting(setting, fields, sdkInt = 34)
        assertTrue(result.clearedSkipSdr)
        assertTrue(result.enabledDynamicNdk)
        assertEquals(false, result.jniV2)
        assertFalse(setting.skipSetDataSpaceForSDR)
        assertTrue(setting.enableDynamicNDK)
    }

    @Test fun doesNothingBelowApi28() {
        val fields = VideoColorRangeHook.resolveFields(FakeSetting::class.java)!!
        val setting = FakeSetting(
            skipSetDataSpaceForSDR = true,
            enableDynamicNDK = false,
            enableDav1dJniV2 = false,
        )

        val result = VideoColorRangeHook.patchSetting(setting, fields, sdkInt = 27)
        assertFalse(result.changed)
        assertTrue(setting.skipSetDataSpaceForSDR)
        assertFalse(setting.enableDynamicNDK)
    }

    @Test fun handlesSettingWithoutOptionalFieldsOrAlreadyFixed() {
        val fields = VideoColorRangeHook.resolveFields(MinimalSetting::class.java)!!
        val setting = MinimalSetting(skipSetDataSpaceForSDR = true)

        val first = VideoColorRangeHook.patchSetting(setting, fields, sdkInt = 35)
        assertTrue(first.clearedSkipSdr)
        assertFalse(setting.skipSetDataSpaceForSDR)

        val second = VideoColorRangeHook.patchSetting(setting, fields, sdkInt = 35)
        assertFalse(second.changed)
    }

    @Test fun returnsNullWhenTargetFieldMissing() {
        assertNull(VideoColorRangeHook.resolveFields(UnrelatedSetting::class.java))
    }

    @Test fun videoToggleDefaultsOn() {
        val video = TOGGLE_SECTIONS.single { it.title == "Video" }
        val toggle = video.toggles.single { it.key == Settings.VIDEO_FIX_SDR_BLACKS }
        assertTrue(toggle.default)
    }
}
