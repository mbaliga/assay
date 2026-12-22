package dev.assay

import android.content.Context

/**
 * Assay Pro: one non-consumable in-app product sold through Google Play. There is no server: Google Play is the only
 * party that can say a purchase is real, the app asks it on every start, and only a purchase Play reports as PURCHASED
 * unlocks Pro. A pending purchase never unlocks.
 */
const val PRO_PRODUCT_ID = "assay_pro"

enum class PlayPurchaseState { PURCHASED, PENDING, OTHER }

/** A purchase as Google Play reported it. The token is Play's; it is never shown or sent anywhere but back to Play. */
data class PlayPurchase(val productIds: List<String>, val state: PlayPurchaseState, val acknowledged: Boolean, val token: String)

/** What the billing gateway reports, always on the main thread. */
sealed interface BillingEvent {
    /** The connection to Google Play is ready, or could not be made ([reason] in plain words). */
    data class Setup(val ok: Boolean, val reason: String?) : BillingEvent

    /** Play's localized price for Pro, or why it is not available. */
    data class Price(val formatted: String?, val reason: String?) : BillingEvent

    /** Every purchase Play holds for this account ([complete] = an answer to queryPurchases), or new ones from a purchase flow. */
    data class Purchases(val purchases: List<PlayPurchase>, val complete: Boolean) : BillingEvent

    /** The purchase flow ended without a purchase. */
    data class PurchaseEnded(val cancelled: Boolean, val alreadyOwned: Boolean, val reason: String?) : BillingEvent

    /** Asking Play for purchases failed; nothing is known about them. */
    data class QueryFailed(val reason: String) : BillingEvent

    data class Acknowledged(val ok: Boolean, val reason: String?) : BillingEvent
}

/** Google Play billing, behind an interface so the view model is tested with a fake and never needs a Play Store. */
interface BillingGateway {
    /** Connects to Google Play, then reports the price and every purchase. Called once per process. */
    fun start(onEvent: (BillingEvent) -> Unit)

    /** Asks Play again for the price and every purchase (Restore purchase). */
    fun refresh()

    /** Shows Google Play's purchase sheet over [activity]. Returns null when it was shown, otherwise why it was not. */
    fun launchPurchase(activity: android.app.Activity): String?

    /** Acknowledges a purchase, as Play requires within three days or it refunds it. */
    fun acknowledge(token: String)

    fun end()
}

/** Used where Google Play cannot be reached at all (tests, and the build's previews). Says so; never unlocks anything. */
class UnavailableBillingGateway(private val reason: String = "Google Play billing is not available on this device.") : BillingGateway {
    private var listener: ((BillingEvent) -> Unit)? = null
    override fun start(onEvent: (BillingEvent) -> Unit) {
        listener = onEvent
        onEvent(BillingEvent.Setup(false, reason))
    }
    override fun refresh() { listener?.invoke(BillingEvent.Setup(false, reason)) }
    override fun launchPurchase(activity: android.app.Activity): String = reason
    override fun acknowledge(token: String) = Unit
    override fun end() { listener = null }
}

enum class ProStatus { FREE, PENDING, PRO }

sealed interface PriceState {
    data object Loading : PriceState
    data class Ready(val formatted: String) : PriceState
    data class Unavailable(val reason: String) : PriceState
}

data class ProState(
    val status: ProStatus = ProStatus.FREE,
    /** True once Google Play confirmed the status in this session. False: it comes from this phone's record. */
    val verified: Boolean = false,
    /** When this phone last had Pro confirmed by Play (epoch ms), if ever. */
    val confirmedAt: Long? = null,
    /** Null until Play answers; false when billing could not be set up. */
    val billingAvailable: Boolean? = null,
    val price: PriceState = PriceState.Loading,
    val busy: Boolean = false,
    val message: UiMessage? = null,
    val open: Boolean = false,
) {
    val isPro: Boolean get() = status == ProStatus.PRO
}

object ProEntitlement {
    /** PRO only for a PURCHASED Pro purchase; PENDING for a pending one; anything else is FREE. */
    fun status(purchases: List<PlayPurchase>): ProStatus {
        val pro = purchases.filter { PRO_PRODUCT_ID in it.productIds }
        return when {
            pro.any { it.state == PlayPurchaseState.PURCHASED } -> ProStatus.PRO
            pro.any { it.state == PlayPurchaseState.PENDING } -> ProStatus.PENDING
            else -> ProStatus.FREE
        }
    }

    /** Purchased Pro purchases Play has not been told about yet. */
    fun toAcknowledge(purchases: List<PlayPurchase>): List<String> = purchases
        .filter { PRO_PRODUCT_ID in it.productIds && it.state == PlayPurchaseState.PURCHASED && !it.acknowledged }
        .map { it.token }
        .distinct()
}

/** This phone's record of the last status Google Play confirmed. It is re-checked with Play on every start. */
interface ProStore {
    /** Epoch ms of the last confirmation that Pro is owned, or null when Play last said it is not (or never said). */
    fun confirmedAt(): Long?
    fun save(confirmedAt: Long?)
}

class InMemoryProStore(private var confirmedAt: Long? = null) : ProStore {
    override fun confirmedAt(): Long? = confirmedAt
    override fun save(confirmedAt: Long?) { this.confirmedAt = confirmedAt }
}

class PreferencesProStore(context: Context) : ProStore {
    private val prefs = context.applicationContext.getSharedPreferences("assay_pro", Context.MODE_PRIVATE)
    override fun confirmedAt(): Long? = prefs.getLong("confirmedAt", 0L).takeIf { it > 0L }
    override fun save(confirmedAt: Long?) {
        if (confirmedAt == null) prefs.edit().remove("confirmedAt").apply() else prefs.edit().putLong("confirmedAt", confirmedAt).apply()
    }
}
