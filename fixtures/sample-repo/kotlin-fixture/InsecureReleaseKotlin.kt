// Deliberately insecure Kotlin for the release-check Semgrep rules. Not part of the Gradle build (it
// sits outside every source set), so it is scanned but never compiled. Every value is fake.
package dev.assaysample.kotlinfixture

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.http.SslError
import android.util.Log
import android.webkit.SslErrorHandler
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import dalvik.system.DexClassLoader
import java.net.URL
import javax.net.ssl.SSLContext
import kotlin.random.Random

class InsecureReleaseKotlin(private val context: Context) {
    // A Supabase service_role key (header and payload of a made-up token; the signature is fake).
    private val supabaseKey = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJvbGUiOiJzZXJ2aWNlX3JvbGUifQ.ZmFrZS1zaWduYXR1cmUtbm90LWEta2V5"
    private val serviceRoleKey = "not-a-real-service-role-key-0001"

    fun pendingIntent(): PendingIntent =
        PendingIntent.getActivity(context, 0, Intent("dev.assaysample.OPEN"), PendingIntent.FLAG_MUTABLE)

    fun safePendingIntent(): PendingIntent =
        PendingIntent.getActivity(context, 0, Intent(context, Activity::class.java), PendingIntent.FLAG_IMMUTABLE)

    fun open(activity: Activity, view: WebView) {
        val target = activity.intent.getStringExtra("url")
        view.loadUrl(target!!)
        view.settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        view.webViewClient = object : WebViewClient() {
            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.proceed()
            }
        }
    }

    fun login(user: String, password: String) {
        Log.d("Auth", "login $user with $password")
        val token = Random.nextLong().toString(16)
        Log.i("Auth", "issued token")
        send(URL("http://api.assaysample.example.net/login"), token)
        send(URL("http://10.0.2.2:8080/dev"), token)
    }

    fun tls(): SSLContext = SSLContext.getInstance("TLSv1")

    fun plugin(path: String) = DexClassLoader(path, context.cacheDir.path, null, javaClass.classLoader)

    fun find(db: SQLiteDatabase, name: String) {
        db.rawQuery("SELECT * FROM notes WHERE title = '" + name + "'", null)
        // One constant query split over two lines: not injection, must not match.
        db.rawQuery("SELECT id, title " +
            "FROM notes ORDER BY id", null)
    }

    private fun send(url: URL, body: String) = Unit
}
