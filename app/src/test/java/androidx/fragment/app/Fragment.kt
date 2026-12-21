package androidx.fragment.app

import android.app.Activity

/** Stand-in for the host app's fragment base class, which the hook resolves by name. */
open class Fragment(private val host: Activity?) {
    fun getActivity(): Activity? = host
}
