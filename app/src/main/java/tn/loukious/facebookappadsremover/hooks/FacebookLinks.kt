package tn.loukious.facebookappadsremover.hooks

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor

/** Which addresses may be fetched as Facebook pages, and which may see the session. */
internal object FacebookLinks {
    /** "Copy link" yields facebook.com or one of its short-link hosts. */
    private val PAGE_DOMAINS = listOf("facebook.com", "fb.watch", "fb.com")

    fun isPage(url: String): Boolean =
        url.toHttpUrlOrNull()?.let { link -> PAGE_DOMAINS.any { link.isOn(it) } } ?: false

    fun maySendSession(url: HttpUrl): Boolean = url.isHttps && url.isOn("facebook.com")

    /** Add as a network interceptor: it then decides again for every redirect. */
    fun sessionCookie(cookie: String?) = Interceptor { chain ->
        val request = chain.request()
        chain.proceed(
            if (cookie != null && maySendSession(request.url)) {
                request.newBuilder().header("Cookie", cookie).build()
            } else request,
        )
    }

    private fun HttpUrl.isOn(domain: String) = host == domain || host.endsWith(".$domain")
}
