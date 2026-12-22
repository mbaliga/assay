package dev.assay

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import dev.assay.ui.AssayRoot
import dev.assay.ui.AssayTheme
import dev.assay.ui.Tab
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * TalkBack reads a control's merged text, content description or click label. Every clickable or
 * toggleable control on every screen must have at least one, and every toggle must also say what it is.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AccessibilityTest {
    @get:Rule
    val compose = createComposeRule()

    private fun audit(name: String, ui: ConsoleUiState, tab: Tab = Tab.HOME, zoomedOut: Boolean = false) {
        compose.setContent { AssayTheme { AssayRoot(ui, TestFixtures.NoopActions, initialTab = tab, initialZoomedOut = zoomedOut) } }
        val controls = compose.onAllNodes(hasClickAction() or isToggleable()).fetchSemanticsNodes()
        controls.forEach { node ->
            val config = node.config
            val spoken = buildList {
                config.getOrNull(SemanticsProperties.Text)?.forEach { add(it.text) }
                config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { add(it) }
                config.getOrNull(SemanticsActions.OnClick)?.label?.let { add(it) }
            }.filter { it.isNotBlank() }
            assertTrue("$name: a control has no spoken label: $config", spoken.isNotEmpty())
            if (config.getOrNull(SemanticsProperties.ToggleableState) != null) {
                assertTrue("$name: a toggle is announced without its own text: $config", config.getOrNull(SemanticsProperties.Text).orEmpty().isNotEmpty())
                assertTrue("$name: a toggle needs a role", config.getOrNull(SemanticsProperties.Role) != null)
            }
        }
        assertTrue("$name: no controls found, the audit would prove nothing", controls.isNotEmpty())
    }

    @Test fun home() = audit("home", TestFixtures.state)
    @Test fun repos() = audit("repos", TestFixtures.state, Tab.REPOS)
    @Test fun runs() = audit("runs", TestFixtures.state, Tab.RUNS)
    @Test fun candidates() = audit("candidates", TestFixtures.state, Tab.CANDIDATES)
    @Test fun settings() = audit("settings", TestFixtures.state, Tab.SETTINGS)
    @Test fun firstRun() = audit("first run", TestFixtures.firstRunFresh)
    @Test fun picker() = audit("picker", TestFixtures.pickerState)
    @Test fun findingsList() = audit("findings list", TestFixtures.findingsListState)
    @Test fun findingDetail() = audit("finding detail", TestFixtures.findingDetailState)
    @Test fun candidatesList() = audit("candidates list", TestFixtures.candidatesListState, Tab.CANDIDATES)
    @Test fun candidateProofPassed() = audit("candidate proof passed", TestFixtures.candidateProofPassedState)
    @Test fun candidateApproved() = audit("candidate approved", TestFixtures.candidateApprovedState)
    @Test fun candidateWork() = audit("candidate work", TestFixtures.candidateWorkState)
    @Test fun candidateExpert() = audit("candidate expert", TestFixtures.candidateExpertState)
    @Test fun candidateRejectReason() = audit("candidate reject reason", TestFixtures.candidateRejectReasonState)
    @Test fun candidatesBookmarked() = audit("candidates bookmarked", TestFixtures.candidatesBookmarkedState, Tab.CANDIDATES)
    @Test fun runDetail() = audit("run detail", TestFixtures.runDetailState)
    @Test fun portfolio() = audit("portfolio", TestFixtures.candidatesListState, zoomedOut = true)
    @Test fun immersiveBench() = audit("immersive bench", TestFixtures.immersiveState)
    @Test fun models() = audit("models", TestFixtures.modelsState)
    @Test fun findingExplained() = audit("finding explained", TestFixtures.findingExplanationState)
    @Test fun releaseDetail() = audit("release detail", TestFixtures.releaseDetailState)
    @Test fun releaseCheckFree() = audit("release check, free", TestFixtures.freeState)
    @Test fun proScreen() = audit("pro", TestFixtures.proScreenFree)
    @Test fun proUnavailable() = audit("pro, billing unavailable", TestFixtures.proScreenUnavailable)
    @Test fun proPending() = audit("pro, pending", TestFixtures.proScreenPending)
    @Test fun offline() = audit("offline", TestFixtures.offlineState)
    @Test fun tokenRejected() = audit("token rejected", TestFixtures.tokenRejectedState)
    @Test fun rateLimited() = audit("rate limited", TestFixtures.rateLimitedState)
    @Test fun sample() = audit("sample", TestFixtures.sampleState)
    @Test fun sampleDetail() = audit("sample detail", TestFixtures.sampleDetailState)
}
