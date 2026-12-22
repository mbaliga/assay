// Deliberately insecure Kotlin for the Kotlin Semgrep rules. Not part of the Gradle build (it sits
// outside every source set), so it is scanned but never compiled.
package dev.assaysample.kotlinfixture

import android.content.Context
import android.webkit.WebView
import java.security.cert.X509Certificate
import javax.crypto.Cipher
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.X509TrustManager

class InsecureKotlin(private val context: Context) {
    fun webView(view: WebView) {
        view.settings.javaScriptEnabled = true
        view.settings.allowUniversalAccessFromFileURLs = true
        view.addJavascriptInterface(Any(), "bridge")
    }

    fun cipher(): Cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")

    fun file() = context.openFileOutput("x", Context.MODE_WORLD_READABLE)

    fun anyHost() = HttpsURLConnection.setDefaultHostnameVerifier(HostnameVerifier { hostname, session -> true })

    val trustAll = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }
}
