package dev.assay

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import dev.assay.ui.AssayRoot
import dev.assay.ui.AssayTheme
import dev.assay.ui.Tab
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The five screens in light and dark at normal and 200 % font size. Record with
 * `gradle :app:recordRoborazziDebug`, check with `gradle :app:verifyRoborazziDebug`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val dark = mutableStateOf(false)
    private val scale = mutableStateOf(1f)
    private val tab = mutableStateOf(Tab.HOME)

    @Test
    fun fiveScreensLightAndDarkAtNormalAndDoubleFontSize() {
        compose.setContent {
            key(dark.value, scale.value, tab.value) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, scale.value)) {
                    AssayTheme(darkTheme = dark.value) {
                        AssayRoot(TestFixtures.state, TestFixtures.NoopActions, initialTab = tab.value)
                    }
                }
            }
        }
        val options = RoborazziOptions(
            compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.005f),
        )
        for (isDark in listOf(false, true)) {
            for (fontScale in listOf(1f, 2f)) {
                for (entry in Tab.entries) {
                    dark.value = isDark
                    scale.value = fontScale
                    tab.value = entry
                    compose.waitForIdle()
                    val name = "${entry.name.lowercase()}_${if (isDark) "dark" else "light"}_${fontScale.toInt()}x"
                    compose.onRoot().captureRoboImage("src/test/screenshots/$name.png", roborazziOptions = options)
                }
            }
        }
    }

    @Test
    fun addFromGitHubPickerLightAndDarkAtNormalAndDoubleFontSize() {
        val options = RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.005f))
        compose.setContent {
            key(dark.value, scale.value) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, scale.value)) {
                    AssayTheme(darkTheme = dark.value) { AssayRoot(TestFixtures.pickerState, TestFixtures.NoopActions) }
                }
            }
        }
        for (isDark in listOf(false, true)) {
            for (fontScale in listOf(1f, 2f)) {
                dark.value = isDark
                scale.value = fontScale
                compose.waitForIdle()
                val name = "picker_${if (isDark) "dark" else "light"}_${fontScale.toInt()}x"
                compose.onRoot().captureRoboImage("src/test/screenshots/$name.png", roborazziOptions = options)
            }
        }
    }

    private fun captureStates(prefix: String, ui: ConsoleUiState, tab: Tab = Tab.HOME, zoomedOut: Boolean = false, firstRunStep: Int = 0) {
        val options = RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.005f))
        compose.setContent {
            key(dark.value, scale.value) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, scale.value)) {
                    AssayTheme(darkTheme = dark.value) {
                        AssayRoot(ui, TestFixtures.NoopActions, initialTab = tab, initialZoomedOut = zoomedOut, initialFirstRunStep = firstRunStep)
                    }
                }
            }
        }
        for (isDark in listOf(false, true)) {
            for (fontScale in listOf(1f, 2f)) {
                dark.value = isDark
                scale.value = fontScale
                compose.waitForIdle()
                val name = "${prefix}_${if (isDark) "dark" else "light"}_${fontScale.toInt()}x"
                compose.onRoot().captureRoboImage("src/test/screenshots/$name.png", roborazziOptions = options)
            }
        }
    }

    @Test
    fun findingsListLightAndDarkAtNormalAndDoubleFontSize() = captureStates("findings_list", TestFixtures.findingsListState)

    @Test
    fun findingDetailLightAndDarkAtNormalAndDoubleFontSize() = captureStates("finding_detail", TestFixtures.findingDetailState)

    @Test
    fun firstRunFreshLightAndDarkAtNormalAndDoubleFontSize() = captureStates("first_run_fresh", TestFixtures.firstRunFresh)

    @Test
    fun firstRunAfterConnectingLightAndDarkAtNormalAndDoubleFontSize() = captureStates("first_run_connected", TestFixtures.firstRunHalfway)

    @Test
    fun findingWithAiExplanationLightAndDarkAtNormalAndDoubleFontSize() = captureStates("finding_explained", TestFixtures.findingExplanationState)

    @Test
    fun candidateProofPassedLightAndDarkAtNormalAndDoubleFontSize() = captureStates("candidate_proof_passed", TestFixtures.candidateProofPassedState)

    @Test
    fun candidateApprovedLightAndDarkAtNormalAndDoubleFontSize() = captureStates("candidate_approved", TestFixtures.candidateApprovedState)

    @Test
    fun candidateWorkLightAndDarkAtNormalAndDoubleFontSize() = captureStates("candidate_work", TestFixtures.candidateWorkState)

    @Test
    fun candidateExpertLightAndDarkAtNormalAndDoubleFontSize() = captureStates("candidate_expert", TestFixtures.candidateExpertState)

    @Test
    fun candidatesBookmarkedLightAndDarkAtNormalAndDoubleFontSize() = captureStates("candidates_bookmarked", TestFixtures.candidatesBookmarkedState, Tab.CANDIDATES)

    @Test
    fun runDetailLightAndDarkAtNormalAndDoubleFontSize() = captureStates("run_detail", TestFixtures.runDetailState)

    @Test
    fun portfolioLightAndDarkAtNormalAndDoubleFontSize() = captureStates("portfolio", TestFixtures.candidatesListState, zoomedOut = true)

    @Test
    fun immersiveBenchLightAndDarkAtNormalAndDoubleFontSize() = captureStates("bench_immersive", TestFixtures.immersiveState)

    @Test
    fun modelsLightAndDarkAtNormalAndDoubleFontSize() = captureStates("models", TestFixtures.modelsState)

    @Test
    fun releaseDetailLightAndDarkAtNormalAndDoubleFontSize() = captureStates("release_detail", TestFixtures.releaseDetailState)

    @Test
    fun releaseCheckFreeLightAndDarkAtNormalAndDoubleFontSize() = captureStates("release_free", TestFixtures.freeState)

    @Test
    fun proLightAndDarkAtNormalAndDoubleFontSize() = captureStates("pro", TestFixtures.proScreenFree)

    @Test
    fun proUnavailableLightAndDarkAtNormalAndDoubleFontSize() = captureStates("pro_unavailable", TestFixtures.proScreenUnavailable)

    @Test
    fun proPendingLightAndDarkAtNormalAndDoubleFontSize() = captureStates("pro_pending", TestFixtures.proScreenPending)

    @Test
    fun offlineLightAndDarkAtNormalAndDoubleFontSize() = captureStates("release_offline", TestFixtures.offlineState)

    @Test
    fun tokenRejectedLightAndDarkAtNormalAndDoubleFontSize() = captureStates("release_token_rejected", TestFixtures.tokenRejectedState)

    @Test
    fun sampleLightAndDarkAtNormalAndDoubleFontSize() = captureStates("sample", TestFixtures.sampleState)

    @Test
    fun sampleDetailLightAndDarkAtNormalAndDoubleFontSize() = captureStates("sample_detail", TestFixtures.sampleDetailState)

    @Test
    fun firstRunConnectLightAndDarkAtNormalAndDoubleFontSize() = captureStates("first_run_connect", TestFixtures.firstRunHalfway, firstRunStep = 1)

    @Test
    fun firstRunAppsLightAndDarkAtNormalAndDoubleFontSize() = captureStates(
        "first_run_apps",
        TestFixtures.firstRunHalfway.copy(targets = listOf(TestFixtures.state.targets.first().copy(message = null))),
        firstRunStep = 2,
    )
}
