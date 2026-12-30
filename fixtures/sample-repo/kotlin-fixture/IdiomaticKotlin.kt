// Deliberately insecure Kotlin in the forms Android Studio generates and current code uses: nullable
// parameters, safe calls, scope functions and expression bodies. Not part of the build. Each line marked
// "finding" must be reported (sample-e2e.yml); the lines marked "fine" must not.
package dev.assaysample

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.util.Log
import android.net.http.SslError
import android.webkit.SslErrorHandler
import android.webkit.WebView
import android.webkit.WebViewClient
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLSession
import javax.net.ssl.X509TrustManager

class NullableSsl : WebViewClient() {
    override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) { handler?.proceed() } // finding
}

class ExpressionSsl : WebViewClient() {
    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) = handler.proceed() // finding
}

class CancelSsl : WebViewClient() {
    override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) { handler?.cancel() } // fine
}

fun idiomaticWebView(w: WebView?) {
    w?.addJavascriptInterface(Any(), "bridge") // finding
    w?.settings?.apply { allowUniversalAccessFromFileURLs = true } // finding
    with(w!!.settings) { allowFileAccessFromFileURLs = true } // finding
    w.settings.allowUniversalAccessFromFileURLs = false // fine
}

object ExpressionTrustManager : X509TrustManager {
    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) = Unit
    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) = Unit // finding
    override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
}

class DelegatingTrustManager(private val delegate: X509TrustManager) : X509TrustManager {
    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) = delegate.checkClientTrusted(chain, authType)
    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) = delegate.checkServerTrusted(chain, authType) // fine
    override fun getAcceptedIssuers(): Array<X509Certificate> = delegate.acceptedIssuers
}

class DeepLinkActivity : Activity() {
    fun open(w: WebView) {
        intent.data?.let { w.loadUrl(it.toString()) } // finding
    }

    fun openExtra(w: WebView) {
        val target = intent.getStringExtra("url") ?: return
        w.loadUrl(target) // finding (reported on the val line above)
    }
}

val objectVerifier = object : HostnameVerifier { override fun verify(hostname: String?, session: SSLSession?) = true } // finding

val blockVerifier = object : HostnameVerifier {
    override fun verify(hostname: String?, session: SSLSession?): Boolean { // finding
        return true
    }
}

class AllowAllHosts : HostnameVerifier {
    override fun verify(hostname: String, session: SSLSession): Boolean = true // finding
}

class PinnedHost(private val host: String) : HostnameVerifier {
    override fun verify(hostname: String, session: SSLSession): Boolean = hostname == host // fine
}

class Prefs : Activity() {
    fun open() = getSharedPreferences("p", MODE_WORLD_READABLE) // finding
    fun safe() = getSharedPreferences("p", MODE_PRIVATE) // fine
}

class DeepLinks : Activity() {
    lateinit var web: WebView
    fun query() { intent.data?.getQueryParameter("url")?.let { web.loadUrl(it) } } // finding
    fun elvis() {
        val url = intent.data?.getQueryParameter("url") ?: return // finding
        web.loadUrl(url)
    }
    fun nullableIntent() { intent?.data?.let { web.loadUrl(it.toString()) } } // finding
    fun asString() { intent.data?.toString()?.let { web.loadUrl(it) } } // finding
    fun logOnly() { intent.data?.let { Log.d("link", it.toString()) } } // fine
}

fun openLink(web: WebView, launch: Intent) {
    web.loadUrl(launch.data.toString()) // finding
}

fun notifyLater(ctx: android.content.Context) {
    val open = Intent("dev.assaysample.OPEN")
    PendingIntent.getActivity(ctx, 1, open, PendingIntent.FLAG_MUTABLE) // finding
}
