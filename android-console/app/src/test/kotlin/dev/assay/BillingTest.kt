package dev.assay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Assay Pro through Google Play, against a fake gateway: only a PURCHASED Pro purchase that Play reports unlocks; a
 * pending one never does; a full answer without Pro takes a remembered Pro away; billing that is unavailable is said so.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BillingTest {
    private class FakeBilling : BillingGateway {
        var onEvent: ((BillingEvent) -> Unit)? = null
        var starts = 0
        var refreshes = 0
        var launches = 0
        var launchProblem: String? = null
        val acknowledged = mutableListOf<String>()
        override fun start(onEvent: (BillingEvent) -> Unit) { starts++; this.onEvent = onEvent }
        override fun refresh() { refreshes++ }
        override fun launchPurchase(activity: android.app.Activity): String? { launches++; return launchProblem }
        override fun acknowledge(token: String) { acknowledged += token }
        override fun end() = Unit
        fun send(event: BillingEvent) = onEvent!!.invoke(event)
    }

    private val a = RepoTarget(RepoRef("octo", "a"), "assay/output")
    private val b = RepoTarget(RepoRef("octo", "b"), "assay/output")

    private fun viewModel(billing: BillingGateway, store: ProStore = InMemoryProStore(), now: Long = 50L) = ConsoleViewModel(
        InMemoryTokenStore("github_pat_11TESTTOKEN0123456789"), InMemoryRepoStore(listOf(a, b)),
        GitHubClient({ null }, baseUrl = "http://127.0.0.1:9"),
        billing = billing, proStore = store, clock = { now },
    ).also { it.startBilling() }

    private fun purchase(state: PlayPurchaseState, acknowledged: Boolean = false, product: String = PRO_PRODUCT_ID, token: String = "t1") =
        PlayPurchase(listOf(product), state, acknowledged, token)

    private val activity = android.app.Activity()

    @Test
    fun `billing starts once, and nothing is bought before Google Play gives its price`() {
        val billing = FakeBilling()
        val vm = viewModel(billing)
        vm.startBilling()
        assertEquals(1, billing.starts)
        assertEquals(PriceState.Loading, vm.ui.pro.price)
        vm.buyPro(activity)
        assertEquals(0, billing.launches)
        assertTrue(vm.ui.pro.message!!.isError)
        billing.send(BillingEvent.Setup(true, null))
        billing.send(BillingEvent.Price("₹3,299.00", null))
        assertEquals(PriceState.Ready("₹3,299.00"), vm.ui.pro.price)
        vm.buyPro(activity)
        assertEquals(1, billing.launches)
        assertTrue(vm.ui.pro.busy)
        assertFalse("launching alone never unlocks", vm.ui.pro.isPro)
        vm.buyPro(activity)
        assertEquals("a second tap while busy launches nothing", 1, billing.launches)
    }

    @Test
    fun `a purchase Play reports as purchased unlocks, is acknowledged, and is remembered`() {
        val billing = FakeBilling()
        val store = InMemoryProStore()
        val vm = viewModel(billing, store)
        billing.send(BillingEvent.Purchases(listOf(purchase(PlayPurchaseState.PURCHASED)), complete = false))
        assertTrue(vm.ui.pro.isPro)
        assertTrue(vm.ui.pro.verified)
        assertEquals(listOf("t1"), billing.acknowledged)
        assertEquals(50L, store.confirmedAt())
        assertNull(vm.ui.lockFor(vm.ui.targets[1]))
        // A restart shows Pro as last confirmed, then Play is asked again.
        val restarted = viewModel(FakeBilling(), store)
        assertTrue(restarted.ui.pro.isPro)
        assertFalse(restarted.ui.pro.verified)
        // Already acknowledged: not acknowledged again.
        billing.send(BillingEvent.Purchases(listOf(purchase(PlayPurchaseState.PURCHASED, acknowledged = true)), complete = true))
        assertEquals(listOf("t1"), billing.acknowledged)
    }

    @Test
    fun `a pending purchase never unlocks and is never acknowledged`() {
        val billing = FakeBilling()
        val vm = viewModel(billing)
        billing.send(BillingEvent.Purchases(listOf(purchase(PlayPurchaseState.PENDING)), complete = true))
        assertEquals(ProStatus.PENDING, vm.ui.pro.status)
        assertFalse(vm.ui.pro.isPro)
        assertTrue(billing.acknowledged.isEmpty())
        assertEquals(ProLock.MORE_APPS, vm.ui.lockFor(vm.ui.targets[1]))
        assertTrue(vm.ui.pro.message!!.text.contains("pending"))
        vm.buyPro(activity)
        assertEquals("no second purchase while one is pending", 0, billing.launches)
    }

    @Test
    fun `a full answer without Pro takes a remembered Pro away, as after a refund`() {
        val billing = FakeBilling()
        val store = InMemoryProStore(confirmedAt = 10L)
        val vm = viewModel(billing, store)
        assertTrue(vm.ui.pro.isPro)
        billing.send(BillingEvent.Purchases(emptyList(), complete = true))
        assertFalse(vm.ui.pro.isPro)
        assertNull(store.confirmedAt())
        assertTrue(vm.ui.pro.message!!.isError)
    }

    @Test
    fun `a purchase-flow update cannot take Pro away, only a full answer can`() {
        val billing = FakeBilling()
        val vm = viewModel(billing, InMemoryProStore(confirmedAt = 10L))
        billing.send(BillingEvent.Purchases(emptyList(), complete = false))
        assertTrue(vm.ui.pro.isPro)
    }

    @Test
    fun `another product never unlocks Pro`() {
        val billing = FakeBilling()
        val vm = viewModel(billing)
        billing.send(BillingEvent.Purchases(listOf(purchase(PlayPurchaseState.PURCHASED, product = "something_else")), complete = true))
        assertFalse(vm.ui.pro.isPro)
        assertTrue(billing.acknowledged.isEmpty())
    }

    @Test
    fun `billing that is unavailable is said honestly, unlocks nothing, and keeps a confirmed Pro`() {
        val billing = FakeBilling()
        val free = viewModel(billing)
        billing.send(BillingEvent.Setup(false, "Google Play billing is not available on this device"))
        assertEquals(false, free.ui.pro.billingAvailable)
        assertEquals(PriceState.Unavailable("Google Play billing is not available on this device"), free.ui.pro.price)
        assertFalse(free.ui.pro.isPro)

        val billing2 = FakeBilling()
        val pro = viewModel(billing2, InMemoryProStore(confirmedAt = 10L))
        billing2.send(BillingEvent.Setup(false, "no Play Store"))
        assertTrue(pro.ui.pro.isPro)
        assertFalse(pro.ui.pro.verified)
        assertNotNull(pro.ui.pro.message)
    }

    @Test
    fun `the unavailable gateway used without Play never unlocks`() {
        val vm = viewModel(UnavailableBillingGateway())
        assertEquals(false, vm.ui.pro.billingAvailable)
        assertTrue(vm.ui.pro.price is PriceState.Unavailable)
        vm.buyPro(activity)
        assertFalse(vm.ui.pro.isPro)
    }

    @Test
    fun `a cancelled purchase charges nothing, a failed launch says why, and already owned restores`() {
        val billing = FakeBilling()
        val vm = viewModel(billing)
        billing.send(BillingEvent.Price("$39.00", null))
        billing.launchProblem = "Google Play could not be reached"
        vm.buyPro(activity)
        assertFalse(vm.ui.pro.busy)
        assertTrue(vm.ui.pro.message!!.text.contains("could not be reached"))

        billing.launchProblem = null
        vm.buyPro(activity)
        billing.send(BillingEvent.PurchaseEnded(cancelled = true, alreadyOwned = false, reason = null))
        assertFalse(vm.ui.pro.busy)
        assertFalse(vm.ui.pro.message!!.isError)
        assertTrue(vm.ui.pro.message!!.text.contains("Nothing was charged"))

        billing.send(BillingEvent.PurchaseEnded(cancelled = false, alreadyOwned = true, reason = null))
        assertEquals(1, billing.refreshes)
        assertFalse(vm.ui.pro.isPro)
    }

    @Test
    fun `restore asks Play again and a failed query keeps Pro as it was`() {
        val billing = FakeBilling()
        val vm = viewModel(billing, InMemoryProStore(confirmedAt = 10L))
        vm.restorePro()
        assertEquals(1, billing.refreshes)
        billing.send(BillingEvent.QueryFailed("SERVICE_UNAVAILABLE"))
        assertTrue(vm.ui.pro.isPro)
        assertFalse(vm.ui.pro.busy)
        assertTrue(vm.ui.pro.message!!.isError)
    }

    @Test
    fun `entitlement is computed from Play's purchases alone`() {
        assertEquals(ProStatus.FREE, ProEntitlement.status(emptyList()))
        assertEquals(ProStatus.PRO, ProEntitlement.status(listOf(purchase(PlayPurchaseState.PENDING, token = "p"), purchase(PlayPurchaseState.PURCHASED))))
        assertEquals(ProStatus.FREE, ProEntitlement.status(listOf(purchase(PlayPurchaseState.OTHER))))
        assertEquals(listOf("t1"), ProEntitlement.toAcknowledge(listOf(purchase(PlayPurchaseState.PURCHASED), purchase(PlayPurchaseState.PURCHASED))))
    }
}
