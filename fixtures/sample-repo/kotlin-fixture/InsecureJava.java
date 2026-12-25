// Deliberately insecure Java for the Java Semgrep rules. Not part of the build.
package dev.assaysample;

import android.webkit.WebView;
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
    }
}
