package tn.loukious.facebookappadsremover.ui

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat

/** Compatibility classification of the installed Facebook app. */
enum class FacebookVersionStatus {
    TESTED,
    SUPPORTED,
    NEWER,
    UNSUPPORTED,
    NOT_INSTALLED,
    UNKNOWN,
}

data class TestedFacebookVersion(
    val version: String,
    val major: Int,
    val note: String? = null,
) {
    fun matches(versionName: String?): Boolean {
        val candidate = versionName?.trim().orEmpty()
        if (candidate.isEmpty()) return false
        return if (version.endsWith(".x")) FacebookVersions.parseMajor(candidate) == major
        else candidate == version
    }
}

data class InstalledFacebookVersion(
    val versionName: String?,
    val versionCode: Long?,
    val major: Int?,
    val status: FacebookVersionStatus,
    val packageName: String = FacebookVersions.FACEBOOK_PACKAGE,
)

/**
 * Supported Facebook versions and local version detection for the settings UI.
 *
 * Uses the `<queries>` manifest entries (official package + `fb://` handler)
 * and the framework's active module scope so both stock Facebook and renamed
 * clones are detected without requiring `QUERY_ALL_PACKAGES` or network access.
 */
object FacebookVersions {
    const val FACEBOOK_PACKAGE = "com.facebook.katana"
    const val MIN_SUPPORTED_MAJOR = 576
    const val MAX_TESTED_MAJOR = 591
    const val SUPPORTED_RANGE_LABEL = "$MIN_SUPPORTED_MAJOR–$MAX_TESTED_MAJOR"

    val TESTED: List<TestedFacebookVersion> = listOf(
        TestedFacebookVersion("591.1.0.61.56", 591, "Latest tested"),
        TestedFacebookVersion("589.x", 589),
        TestedFacebookVersion("588.x", 588),
        TestedFacebookVersion("587.0.0.39.55", 587),
        TestedFacebookVersion("580.0.0.51.74", 580),
        TestedFacebookVersion("576.0.0.42.73", 576, "Original port target"),
    )

    /**
     * Resolves all candidate Facebook packages (stock `com.facebook.katana`,
     * packages in [scopedPackages], and installed `fb://` handlers such as
     * renamed clones), preferring scoped packages and stock Facebook first.
     */
    fun targetPackages(context: Context, scopedPackages: Collection<String> = emptyList()): List<String> {
        val candidates = LinkedHashSet<String>()
        val scoped = scopedPackages.filter { it.isNotBlank() && it != context.packageName }
        // Prefer explicitly scoped packages (clones or stock), then stock FB.
        if (FACEBOOK_PACKAGE in scoped) candidates.add(FACEBOOK_PACKAGE)
        candidates.addAll(scoped)
        candidates.add(FACEBOOK_PACKAGE)
        runCatching {
            val probe = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("fb://feed"))
            context.packageManager.queryIntentActivities(probe, 0)
                .mapNotNull { it.activityInfo?.packageName }
                .filter { it.isNotBlank() && it != context.packageName && it != "com.facebook.lite" && it != "com.facebook.orca" }
                .forEach(candidates::add)
        }
        return candidates.filter { pkg ->
            runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
        }
    }

    fun detect(context: Context, scopedPackages: Collection<String> = emptyList()): InstalledFacebookVersion {
        val packages = targetPackages(context, scopedPackages)
        val chosen = packages.firstOrNull() ?: return InstalledFacebookVersion(
            versionName = null,
            versionCode = null,
            major = null,
            status = FacebookVersionStatus.NOT_INSTALLED,
            packageName = FACEBOOK_PACKAGE,
        )
        return runCatching {
            val info = context.packageManager.getPackageInfo(chosen, 0)
            classify(info.versionName, PackageInfoCompat.getLongVersionCode(info), chosen)
        }.getOrElse {
            InstalledFacebookVersion(
                versionName = null,
                versionCode = null,
                major = null,
                status = FacebookVersionStatus.NOT_INSTALLED,
                packageName = chosen,
            )
        }
    }

    internal fun classify(
        versionName: String?,
        versionCode: Long? = null,
        packageName: String = FACEBOOK_PACKAGE,
    ): InstalledFacebookVersion {
        val normalized = versionName?.trim()?.takeIf { it.isNotEmpty() }
        val major = parseMajor(normalized)
        val status = when {
            normalized == null || major == null -> FacebookVersionStatus.UNKNOWN
            TESTED.any { it.matches(normalized) } -> FacebookVersionStatus.TESTED
            major in MIN_SUPPORTED_MAJOR..MAX_TESTED_MAJOR -> FacebookVersionStatus.SUPPORTED
            major > MAX_TESTED_MAJOR -> FacebookVersionStatus.NEWER
            else -> FacebookVersionStatus.UNSUPPORTED
        }
        return InstalledFacebookVersion(
            versionName = normalized,
            versionCode = versionCode,
            major = major,
            status = status,
            packageName = packageName,
        )
    }

    internal fun parseMajor(versionName: String?): Int? {
        val head = versionName?.trim()?.substringBefore('.') ?: return null
        return head.toIntOrNull()?.takeIf { it > 0 }
    }
}
