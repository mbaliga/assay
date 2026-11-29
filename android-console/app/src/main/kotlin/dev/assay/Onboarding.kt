package dev.assay

import android.content.Context

/** Remembers that the user has finished or skipped the first-run path. Local only. */
interface OnboardingStore {
    fun isDone(): Boolean
    fun markDone()
}

class InMemoryOnboardingStore(private var done: Boolean = false) : OnboardingStore {
    override fun isDone(): Boolean = done
    override fun markDone() { done = true }
}

class PreferencesOnboardingStore(context: Context) : OnboardingStore {
    private val prefs = context.applicationContext.getSharedPreferences("assay_onboarding", Context.MODE_PRIVATE)
    override fun isDone(): Boolean = prefs.getBoolean("done", false)
    override fun markDone() { prefs.edit().putBoolean("done", true).apply() }
}

/**
 * The fine-grained token permissions the console uses, and a GitHub link that pre-fills them. Each
 * permission is named with what Assay does with it so the list can be checked against the form.
 */
object TokenGuide {
    data class Permission(val githubName: String, val label: String, val access: String, val why: String)

    val PERMISSIONS = listOf(
        Permission("contents", "Contents", "write", "read the results branch; create the branch that carries the workflow pull request"),
        Permission("pull_requests", "Pull requests", "write", "open the pull request that adds the Assay workflow"),
        Permission("workflows", "Workflows", "write", "GitHub requires this to add a file under .github/workflows"),
        Permission("actions", "Actions", "write", "start an audit run and read its state"),
        Permission("issues", "Issues", "write", "create an issue for a finding, only when you confirm"),
        Permission("metadata", "Metadata", "read", "added by GitHub automatically"),
    )

    /** Opens GitHub's new-token form with the name and these permissions already chosen. */
    val PREFILLED_URL: String = buildString {
        append("https://github.com/settings/personal-access-tokens/new?name=Assay&description=Assay+console&expires_in=90")
        PERMISSIONS.filter { it.githubName != "metadata" }.forEach { append("&${it.githubName}=${it.access}") }
    }
}
