// Deliberately insecure Java for the Java Semgrep rules. Not part of the build.
package dev.assaysample;

import android.app.Activity;
import android.content.Context;
import android.net.http.SslError;
import android.webkit.SslErrorHandler;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.security.cert.X509Certificate;
import javax.crypto.Cipher;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.X509TrustManager;

public class InsecureJava {
    static final X509TrustManager TRUST_ALL = new X509TrustManager() {
        public void checkClientTrusted(X509Certificate[] chain, String auth) {}
        public void checkServerTrusted(X509Certificate[] chain, String auth) {}
        public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    };

    void configure(WebView web) throws Exception {
        HttpsURLConnection.setDefaultHostnameVerifier((host, session) -> true);
        web.getSettings().setAllowUniversalAccessFromFileURLs(true);
        Cipher.getInstance("AES/ECB/PKCS5Padding");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.proceed();
            }
        });
    }

    void open(Activity activity, WebView web) throws Exception {
        String target = activity.getIntent().getStringExtra("url");
        web.loadUrl(target);
        activity.openFileOutput("shared.txt", Context.MODE_WORLD_READABLE).close();
    }

    static final String SERVICE_ROLE_KEY = "sb-service-role-fixture-value-0123456789";

    void notifyLater(Context ctx) {
        Intent open = new Intent("dev.assaysample.OPEN");
        PendingIntent.getActivity(ctx, 1, open, PendingIntent.FLAG_MUTABLE);
    }
}
