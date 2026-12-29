package tn.loukious.facebookappadsremover.hooks

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.util.Base64
import io.github.libxposed.api.XposedInterface
import tn.loukious.facebookappadsremover.core.L
import tn.loukious.facebookappadsremover.core.Settings
import java.security.MessageDigest

/**
 * Shows Facebook its original signature when it was signed again to be patched.
 *
 * LSPatch and NPatch do this too, and more thoroughly; with their option on,
 * Facebook already looks original and nothing is hooked here. This is for
 * patchers without it, or when it was switched off. An original Facebook is
 * never touched.
 */
internal object SignatureBypass {
    private const val TAG = "FBAR.Resigned"

    /** Meta's certificate since 2009. Since 2025 there is a newer one, but every Meta app still accepts this. */
    private const val META =
        "MIICaDCCAdECBEqcRhAwDQYJKoZIhvcNAQEEBQAwejELMAkGA1UEBhMCVVMxCzAJBgNVBAgTAkNBMRIwEAYDVQQHEwlQYWxvIEFs" +
            "dG8xGDAWBgNVBAoTD0ZhY2Vib29rIE1vYmlsZTERMA8GA1UECxMIRmFjZWJvb2sxHTAbBgNVBAMTFEZhY2Vib29rIENvcnBvcmF0" +
            "aW9uMCAXDTA5MDgzMTIxNTIxNloYDzIwNTAwOTI1MjE1MjE2WjB6MQswCQYDVQQGEwJVUzELMAkGA1UECBMCQ0ExEjAQBgNVBAcT" +
            "CVBhbG8gQWx0bzEYMBYGA1UEChMPRmFjZWJvb2sgTW9iaWxlMREwDwYDVQQLEwhGYWNlYm9vazEdMBsGA1UEAxMURmFjZWJvb2sg" +
            "Q29ycG9yYXRpb24wgZ8wDQYJKoZIhvcNAQEBBQADgY0AMIGJAoGBAMIH1R3464yX2TugyMEALJKPqwDcG0L8peZumcwwI+0tIU2C" +
            "K8WejjXdz19Ex66K3lDX4MQ09QDmwTH0ooNPmH/EZAYRXeIBjruw1aPCYb2XWBzP73avxxNabVnohV7NfqzI+HN+eUxgp2HFNrcr" +
            "EfrI5gP12hotVKoQO4oTwNvBAgMBAAEwDQYJKoZIhvcNAQEEBQADgYEAXum+i8uyUGSNO3QSkKgqHJ3C52oK8vIijx2fnEAHUpxE" +
            "anAXXFqQDVFBgShm20a+ZVniFBYWSDmYIR9KZzFJ+yIyoQ0kdmOyapAx4V+EvBx00UH/mKAtdvhbLIqyVxtkabIy2Odop/fKBPer" +
            "5Kd1YVkWwHlAZWtYcXRXtCvZKKI="

    /** SHA-256 of the newer one, in case an update stops carrying the history. */
    private const val META_2025 = "911d604446084ca7f4760b775bfc160fa8702441240a7258645d7a72c4312d27"

    private val original by lazy { Signature(Base64.decode(META, Base64.DEFAULT)) }
    private var installed = false

    /** The older certificate comes first in the history of an original Facebook, new or old. */
    @SuppressLint("PackageManagerGetSignatures")
    @Suppress("DEPRECATION")
    fun isResigned(context: Context): Boolean {
        val signatures = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
        return !signatures.isNullOrEmpty() && signatures.none { it == original || sha256(it).joinToString("") { b -> "%02x".format(b) } == META_2025 }
    }

    fun install(module: XposedInterface, context: Context) {
        if (installed || !Settings.getBoolean(Settings.PATCHED_SIGNATURE_BYPASS, true) || !isResigned(context)) return
        installed = true
        val own = context.packageName
        val manager = Class.forName("android.app.ApplicationPackageManager")
        var hooked = 0
        for (method in manager.declaredMethods) {
            runCatching {
                when {
                    method.name == "getPackageInfo" || method.name == "getPackageInfoAsUser" -> module.hook(method).intercept { chain ->
                        chain.proceed().also { info -> if (info is PackageInfo && info.packageName == own) show(info) }
                    }
                    method.name == "hasSigningCertificate" && method.parameterTypes.firstOrNull() == String::class.java ->
                        module.hook(method).intercept { chain ->
                            if (chain.args[0] == own && isOriginal(chain.args[1] as? ByteArray, chain.args[2] as Int)) true else chain.proceed()
                        }
                    else -> return@runCatching
                }
                ++hooked
            }.onFailure { L.w(TAG, "${method.name} shows the real signature", it) }
        }
        L.i(TAG, "signed again: Facebook sees its original signature ($hooked functions)")
    }

    @Suppress("DEPRECATION")
    private fun show(info: PackageInfo) {
        info.signatures?.let { if (it.isNotEmpty()) it[0] = original }
        // These are the arrays inside the answer, not copies of them.
        if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.let { signing ->
            for (signatures in listOf(signing.apkContentsSigners, signing.signingCertificateHistory)) {
                if (!signatures.isNullOrEmpty()) signatures[0] = original
            }
        }
    }

    private fun sha256(certificate: Signature): ByteArray = MessageDigest.getInstance("SHA-256").digest(certificate.toByteArray())

    private fun isOriginal(certificate: ByteArray?, type: Int): Boolean = when {
        certificate == null -> false
        type == PackageManager.CERT_INPUT_RAW_X509 -> certificate.contentEquals(original.toByteArray())
        else -> certificate.contentEquals(sha256(original))
    }
}
