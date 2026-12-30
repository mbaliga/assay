// Mutable PendingIntents for the Semgrep rule. Never compiled. Lines that must be reported end in "// finding",
// lines that must not end in "// fine".
package dev.assay.fixture

import android.app.PendingIntent
import android.app.PendingIntent.FLAG_MUTABLE
import android.content.Context
import android.content.Intent
import android.net.Uri

class PendingIntents(private val ctx: Context) {
    fun action() = PendingIntent.getBroadcast(ctx, 0, Intent("com.ex.REPLY"), PendingIntent.FLAG_MUTABLE) // finding
    fun applied(): PendingIntent {
        val i = Intent().apply { action = "com.ex.REPLY" }
        return PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_MUTABLE) // finding
    }
    fun withUri() = PendingIntent.getActivity(ctx, 0, Intent(Intent.ACTION_VIEW, Uri.parse("https://x")), PendingIntent.FLAG_MUTABLE) // finding
    fun bareFlag() = PendingIntent.getBroadcast(ctx, 0, Intent("com.ex.REPLY"), FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) // finding
    fun explicit() = PendingIntent.getActivity(ctx, 0, Intent(ctx, PendingIntents::class.java), PendingIntent.FLAG_MUTABLE) // fine
    fun explicitApplied(): PendingIntent {
        val i = Intent(ctx, PendingIntents::class.java).apply { putExtra("a", 1) }
        return PendingIntent.getActivity(ctx, 0, i, PendingIntent.FLAG_MUTABLE) // fine
    }
    fun packaged(): PendingIntent {
        val i = Intent("com.ex.REPLY")
        i.setPackage(ctx.packageName)
        return PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_MUTABLE) // fine
    }
    fun immutable() = PendingIntent.getBroadcast(ctx, 0, Intent("com.ex.REPLY"), PendingIntent.FLAG_IMMUTABLE) // fine
}
