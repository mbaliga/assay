package dev.assay

import android.content.pm.ActivityInfo
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.content.pm.ServiceInfo
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Scan an APK (the local quick check): an exported launcher activity is normal and never raises a finding. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalApkAuditTest {
    @Test
    fun `exported activities are counted but only unguarded services, receivers and providers are flagged`() {
        val info = PackageInfo().apply {
            activities = arrayOf(
                ActivityInfo().apply { name = "app.MainActivity"; exported = true },
                ActivityInfo().apply { name = "app.ShareActivity"; exported = true },
            )
            services = arrayOf(
                ServiceInfo().apply { name = "app.SyncService"; exported = true },
                ServiceInfo().apply { name = "app.GuardedService"; exported = true; permission = "app.permission.BIND" },
            )
            providers = arrayOf(ProviderInfo().apply { name = "app.Files"; exported = true })
        }
        assertEquals(
            listOf("activity:app.MainActivity", "activity:app.ShareActivity", "provider:app.Files", "service:app.SyncService"),
            LocalApkAuditor.exportedWithoutPermission(info),
        )
        assertEquals(listOf("provider:app.Files", "service:app.SyncService"), LocalApkAuditor.flaggedComponents(info))
        val launcherOnly = PackageInfo().apply { activities = arrayOf(ActivityInfo().apply { name = "app.MainActivity"; exported = true }) }
        assertEquals(emptyList<String>(), LocalApkAuditor.flaggedComponents(launcherOnly))
    }
}
