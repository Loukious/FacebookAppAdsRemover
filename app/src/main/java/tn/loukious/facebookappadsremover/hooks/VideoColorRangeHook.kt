package tn.loukious.facebookappadsremover.hooks

import android.os.Build
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Hooker
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.Settings
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicInteger

/**
 * Fixes lifted/grey blacks on 8-bit SDR AV1 videos (Reels) rendered by
 * Facebook's bundled libdav1d software decoder.
 *
 * Facebook's `Dav1dDecoder` writes Limited-Range (16-235) YV12 frames directly
 * to a `SurfaceView`, computes `HAL_DATASPACE_V0_BT709` (`0x10c10000`), and
 * then skips calling `ANativeWindow_setBuffersDataSpace()` for 8-bit SDR when
 * `Dav1dMediaCodecAdapterSetting.skipSetDataSpaceForSDR` is true.
 *
 * Leaving the dataspace `UNKNOWN (0)` causes SurfaceFlinger to default the
 * layer to `V0_SRGB` (`0x08810000`, `RANGE_FULL`), so hardware display
 * compositors (such as Qualcomm SDM) apply a full-range YUV->RGB matrix that
 * lifts black (`Y = 16`) to `#101010` dark grey on OLED screens — until a
 * system overlay (e.g. volume panel) or screenshot forces GPU composition.
 *
 * Clearing `skipSetDataSpaceForSDR` (and ensuring `enableDynamicNDK` for the
 * v1 JNI path on Android 9+) makes Facebook tag its YV12 surface as
 * `HAL_DATASPACE_V0_BT709` (`RANGE_LIMITED`) with zero per-frame overhead.
 */
object VideoColorRangeHook {
    private const val TAG = "FBAR.VideoColor"
    private const val SETTING_CLASS = "exoplayer2.av1.src.Dav1dMediaCodecAdapterSetting"
    private const val DECODER_CLASS = "exoplayer2.av1.src.Dav1dDecoder"
    private const val FIELD_SKIP_SDR_DATASPACE = "skipSetDataSpaceForSDR"
    private const val FIELD_ENABLE_DYNAMIC_NDK = "enableDynamicNDK"
    private const val FIELD_ENABLE_JNI_V2 = "enableDav1dJniV2"

    internal data class PatchResult(
        val clearedSkipSdr: Boolean,
        val enabledDynamicNdk: Boolean,
        val jniV2: Boolean?,
    ) {
        val changed: Boolean get() = clearedSkipSdr || enabledDynamicNdk
    }

    internal class SettingFields(
        val skipSdrDataSpace: Field,
        val enableDynamicNdk: Field?,
        val enableJniV2: Field?,
    )

    @Volatile private var installed = false
    @Volatile private var settingClass: Class<*>? = null
    @Volatile private var settingFields: SettingFields? = null
    private val patchedCount = AtomicInteger()

    private fun enabled(): Boolean = Settings.getBoolean(Settings.VIDEO_FIX_SDR_BLACKS, true)

    @Synchronized
    fun install(module: XposedInterface, classLoader: ClassLoader): Boolean {
        if (installed) return true
        // ANativeWindow_setBuffersDataSpace was introduced in Android 9 (API 28).
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            installed = true
            return true
        }
        val settingCls = runCatching {
            Class.forName(SETTING_CLASS, false, classLoader)
        }.getOrNull() ?: return false
        val fields = resolveFields(settingCls) ?: run {
            L.w(TAG, "$SETTING_CLASS lacks $FIELD_SKIP_SDR_DATASPACE; skipping SDR color-range fix")
            installed = true
            return true
        }
        settingClass = settingCls
        settingFields = fields

        var hooked = 0
        for (ctor in settingCls.declaredConstructors) {
            runCatching {
                ctor.isAccessible = true
                module.hook(ctor).intercept(SettingCtorHooker)
                hooked++
            }.onFailure { L.w(TAG, "failed to hook $SETTING_CLASS ctor", it) }
        }

        // Also guard Dav1dDecoder constructors right before native dav1dInit/dav1dInit2
        // reads the setting object (covers cloned/reused setting instances).
        runCatching {
            val decoderCls = Class.forName(DECODER_CLASS, false, classLoader)
            for (ctor in decoderCls.declaredConstructors) {
                if (ctor.parameterTypes.any { it == settingCls || it.isAssignableFrom(settingCls) }) {
                    runCatching {
                        ctor.isAccessible = true
                        module.hook(ctor).intercept(DecoderCtorHooker)
                        hooked++
                    }.onFailure { L.w(TAG, "failed to hook $DECODER_CLASS ctor", it) }
                }
            }
        }

        installed = hooked > 0
        if (installed) {
            L.i(TAG, "SDR video color-range fix armed: $hooked constructors (enabled=${enabled()})")
        }
        return installed
    }

    internal fun resolveFields(settingCls: Class<*>): SettingFields? {
        val skipField = findBooleanField(settingCls, FIELD_SKIP_SDR_DATASPACE) ?: return null
        val dynamicNdkField = findBooleanField(settingCls, FIELD_ENABLE_DYNAMIC_NDK)
        val jniV2Field = findBooleanField(settingCls, FIELD_ENABLE_JNI_V2)
        return SettingFields(skipField, dynamicNdkField, jniV2Field)
    }

    private fun findBooleanField(cls: Class<*>, name: String): Field? {
        var current: Class<*>? = cls
        while (current != null && current != Any::class.java) {
            val field = runCatching { current.getDeclaredField(name) }.getOrNull()
            if (field != null &&
                !Modifier.isStatic(field.modifiers) &&
                field.type == Boolean::class.javaPrimitiveType
            ) {
                runCatching { field.isAccessible = true }
                return field
            }
            current = current.superclass
        }
        return null
    }

    internal fun patchSetting(
        setting: Any,
        fields: SettingFields,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): PatchResult {
        if (sdkInt < Build.VERSION_CODES.P) return PatchResult(false, false, null)
        var clearedSkip = false
        var enabledNdk = false
        val jniV2 = fields.enableJniV2?.let { runCatching { it.getBoolean(setting) }.getOrNull() }

        runCatching {
            if (fields.skipSdrDataSpace.getBoolean(setting)) {
                fields.skipSdrDataSpace.setBoolean(setting, false)
                clearedSkip = true
            }
        }.onFailure { L.w(TAG, "failed to clear $FIELD_SKIP_SDR_DATASPACE", it) }

        // On the v1 JNI path (enableDav1dJniV2 == false), libdav1d only resolves
        // ANativeWindow_setBuffersDataSpace when enableDynamicNDK is true.
        if (jniV2 == false && fields.enableDynamicNdk != null) {
            runCatching {
                if (!fields.enableDynamicNdk.getBoolean(setting)) {
                    fields.enableDynamicNdk.setBoolean(setting, true)
                    enabledNdk = true
                }
            }.onFailure { L.w(TAG, "failed to enable $FIELD_ENABLE_DYNAMIC_NDK", it) }
        }
        return PatchResult(clearedSkip, enabledNdk, jniV2)
    }

    private fun applyIfEnabled(setting: Any, source: String) {
        if (!enabled()) return
        val fields = settingFields ?: return
        val result = patchSetting(setting, fields)
        if (result.changed) {
            val count = patchedCount.incrementAndGet()
            if (count <= 5 || count % 50 == 0) {
                L.i(
                    TAG,
                    "patched Dav1d setting ($source): clearedSkipSdr=${result.clearedSkipSdr} " +
                        "enabledDynamicNdk=${result.enabledDynamicNdk} jniV2=${result.jniV2} total=$count",
                )
            }
        }
    }

    private object SettingCtorHooker : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val result = chain.proceed()
            val setting = chain.thisObject ?: return result
            applyIfEnabled(setting, "setting-ctor")
            return result
        }
    }

    private object DecoderCtorHooker : Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val cls = settingClass
            if (cls != null && enabled()) {
                for (arg in chain.args) {
                    if (arg != null && cls.isInstance(arg)) {
                        applyIfEnabled(arg, "decoder-ctor")
                    }
                }
            }
            return chain.proceed()
        }
    }
}
