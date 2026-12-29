package tn.loukious.facebookappadsremover.core

/**
 * Meta's apps all declare these two permissions. Android only allows that while
 * they are signed by the same key, so a patched Facebook can't be installed
 * beside the original Messenger or Instagram. [ApkPermissions] renames them in an APK, and
 * hooks/SharedPermissionNames.kt makes the running app use the new names.
 */
object SharedPermissions {
    private const val PREFIX = "com.facebook."

    /** As long as [PREFIX]: the names are replaced in place. */
    private const val NEW_PREFIX = "mod.facebook."

    const val COMMUNICATION = "com.facebook.permission.prod.FB_APP_COMMUNICATION"
    val NAMES = listOf(COMMUNICATION, "com.facebook.receiver.permission.ACCESS")
    val RENAMED: Map<String, String> = NAMES.associateWith { NEW_PREFIX + it.removePrefix(PREFIX) }
}
