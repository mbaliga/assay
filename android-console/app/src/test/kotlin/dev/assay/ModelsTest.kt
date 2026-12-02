package dev.assay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelsTest {
    private fun viewModel(prefs: ModelPrefs) = ConsoleViewModel(
        InMemoryTokenStore(), InMemoryRepoStore(), GitHubClient({ null }, baseUrl = "http://127.0.0.1:9"), modelPrefs = prefs,
    )

    @Test
    fun `every cloud choice names the one host its key goes to, ASOM is local, the test provider has none`() {
        assertEquals("api.anthropic.com", ModelChoices.host("cloud:anthropic"))
        assertEquals("api.openai.com", ModelChoices.host("cloud:openai"))
        assertEquals("api.deepseek.com", ModelChoices.host("cloud:deepseek"))
        assertEquals("api.x.ai", ModelChoices.host("cloud:grok"))
        assertEquals("generativelanguage.googleapis.com", ModelChoices.host("cloud:gemini"))
        ModelChoices.CLOUD.forEach { assertTrue("$it has a host", ModelChoices.host(it) != null) }
        assertEquals("127.0.0.1:11435", ModelChoices.host("asom"))
        assertNull(ModelChoices.host("fake"))
    }

    @Test
    fun `providers are shown by their proper names`() {
        assertEquals(listOf("Anthropic", "OpenAI", "DeepSeek", "Grok (xAI)", "Gemini (Google)", "ASOM", "Test provider"), ModelChoices.ALL.map { ModelChoices.title(it) })
    }

    @Test
    fun `what the person is told matches where the data goes`() {
        assertTrue(ModelChoices.describe("cloud:openai").contains("outside service"))
        assertTrue(ModelChoices.describe("asom").contains("nothing leaves that machine"))
        assertTrue(ModelChoices.describe("fake").contains("FAKE") && ModelChoices.describe("fake").contains("no real model"))
        assertTrue(ModelChoices.isCloud("cloud:grok") && !ModelChoices.isCloud("asom") && ModelChoices.isLocal("asom"))
        assertEquals(setOf("cloud:anthropic", "cloud:openai", "cloud:deepseek", "cloud:grok", "cloud:gemini", "asom", "fake"), ModelChoices.ALL.toSet())
        assertTrue(ModelChoices.isValid(ModelChoices.DEFAULT) && !ModelChoices.isValid("cloud:nobody") && !ModelChoices.isValid("off"))
    }

    @Test
    fun `the choice is stored, survives a restart, and an invalid one is ignored`() {
        val prefs = InMemoryModelPrefs()
        val vm = viewModel(prefs)
        assertEquals(ModelChoices.DEFAULT, vm.ui.modelProvider)
        vm.setModelProvider("asom")
        vm.setModelProvider("cloud:nobody")
        assertEquals("asom", vm.ui.modelProvider)
        assertEquals("asom", viewModel(prefs).ui.modelProvider)
        prefs.setProvider("bogus")
        assertEquals("asom", prefs.provider())
    }

    @Test
    fun `the Models screen opens and closes locally`() {
        val vm = viewModel(InMemoryModelPrefs())
        assertFalse(vm.ui.modelsOpen)
        vm.openModels()
        assertTrue(vm.ui.modelsOpen)
        vm.closeModels()
        assertFalse(vm.ui.modelsOpen)
    }
}
