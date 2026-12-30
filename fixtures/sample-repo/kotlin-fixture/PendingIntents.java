// Mutable PendingIntents for the Semgrep rule. Never compiled. "// finding" lines must be reported, "// fine" not.
package dev.assay.fixture;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

class PendingIntentsJava {
    PendingIntent withUri(Context ctx) {
        return PendingIntent.getActivity(ctx, 0, new Intent(Intent.ACTION_VIEW, Uri.parse("https://x")), PendingIntent.FLAG_MUTABLE); // finding
    }
    PendingIntent setAction(Context ctx) {
        Intent i = new Intent();
        i.setAction("com.ex.REPLY");
        return PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT); // finding
    }
    PendingIntent explicit(Context ctx) {
        return PendingIntent.getActivity(ctx, 0, new Intent(ctx, PendingIntentsJava.class), PendingIntent.FLAG_MUTABLE); // fine
    }
    PendingIntent packaged(Context ctx) {
        Intent i = new Intent("com.ex.REPLY");
        i.setPackage(ctx.getPackageName());
        return PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_MUTABLE); // fine
    }
}
