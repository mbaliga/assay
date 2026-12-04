package dev.assay

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.assay.ui.AssayRoot
import dev.assay.ui.AssayTheme
import dev.assay.ui.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsTest {
    @get:Rule val compose = createComposeRule()

    private fun viewModel(store: AppearanceStore = InMemoryAppearanceStore()) = ConsoleViewModel(
        InMemoryTokenStore(), InMemoryRepoStore(), GitHubClient({ null }, baseUrl = "http://127.0.0.1:9"),
        appearanceStore = store, appVersion = "9.9.9",
    )

    @Test
    fun `the theme choice is stored and survives a restart, and defaults to dark`() {
        val store = InMemoryAppearanceStore()
        assertEquals(ThemeChoice.DARK, viewModel(store).ui.appearance.theme)
        viewModel(store).setTheme(ThemeChoice.LIGHT)
        assertEquals(ThemeChoice.LIGHT, viewModel(store).ui.appearance.theme)
        val vm = viewModel(store)
        vm.setTheme(ThemeChoice.SYSTEM)
        assertEquals(ThemeChoice.SYSTEM, vm.ui.appearance.theme)
        assertEquals(ThemeChoice.SYSTEM, store.load().theme)
    }

    @Test
    fun `an unknown stored theme falls back to dark`() {
        assertEquals(ThemeChoice.DARK, ThemeChoice.from("sepia"))
        assertEquals(ThemeChoice.DARK, ThemeChoice.from(null))
    }

    @Test
    fun `the displayed scanner pins are exactly the pins the hosted audit installs`() {
        val workflow = File("../../.github/workflows/assay-audit.yml").readText()
        fun pin(name: String) = Regex("""$name: '([^']+)'""").find(workflow)!!.groupValues[1]
        val byTool = ScannerPins.pins.associateBy { it.tool }
        assertEquals(pin("GITLEAKS_VERSION"), byTool.getValue("Gitleaks").version)
        assertEquals(pin("GITLEAKS_SHA256"), byTool.getValue("Gitleaks").sha256)
        assertEquals(pin("OSV_VERSION"), byTool.getValue("OSV-Scanner").version)
        assertEquals(pin("OSV_SHA256"), byTool.getValue("OSV-Scanner").sha256)
        assertEquals(pin("SEMGREP_VERSION"), byTool.getValue("Semgrep").version)
        assertTrue(workflow.contains("default: ${ScannerPins.DEFAULT_SEMGREP_CONFIG}"))
    }

    @Test
    fun `every host written in the sources is one the About cell lists`() {
        val listed = ContactableHosts.all.map { it.host }.toSet()
        val found = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }
            .flatMap { f -> Regex("https://([a-z0-9.-]+)").findAll(f.readText()).map { it.groupValues[1] } }.toSet()
        assertTrue("found $found", found.isNotEmpty())
        assertEquals(emptySet<String>(), found - listed)
    }

    @Test
    fun `settings shows six cells with the identity, the pins, the hosts and the version`() {
        val ui = TestFixtures.state.copy(account = "octo", appVersion = "9.9.9")
        compose.setContent { AssayTheme { AssayRoot(ui, TestFixtures.NoopActions, initialTab = Tab.SETTINGS) } }
        listOf("GitHub", "Models", "Runner", "Scanner policy", "Appearance", "About").forEach {
            compose.onNode(hasText(it) and androidx.compose.ui.test.hasNoClickAction()).performScrollTo().assertIsDisplayed()
        }
        compose.onNode(hasText("human:octo", substring = true)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Gitleaks 8.30.1").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("9.9.9").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `choosing a theme sends that choice`() {
        val chosen = ArrayList<ThemeChoice>()
        val actions = object : dev.assay.ui.ConsoleActions by TestFixtures.NoopActions {
            override fun setTheme(theme: ThemeChoice) { chosen += theme }
        }
        compose.setContent { AssayTheme { AssayRoot(TestFixtures.state, actions, initialTab = Tab.SETTINGS) } }
        compose.onNodeWithText("Light").performScrollTo().performClick()
        assertEquals(listOf(ThemeChoice.LIGHT), chosen)
    }
}
