package dev.assay

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams

/**
 * Google Play Billing Library behind [BillingGateway]. It talks only to the Play Store app on the phone; Assay has no
 * server and sends nothing of its own. Every answer is posted to the main thread as a [BillingEvent]; the view model
 * decides what it means (only a PURCHASED Pro purchase unlocks). NEEDS-DEVICE-VALIDATION: real purchases need a Play
 * Console product, a signed build from Play and a tester account; none of that runs in CI.
 */
class PlayBillingGateway(context: Context) : BillingGateway {
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var listener: ((BillingEvent) -> Unit)? = null

    @Volatile
    private var details: ProductDetails? = null

    private val purchasesUpdated = PurchasesUpdatedListener { result, purchases ->
        val list: List<Purchase>? = purchases
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> emit(BillingEvent.Purchases(list.orEmpty().map(::toPlay), complete = false))
            BillingClient.BillingResponseCode.USER_CANCELED -> emit(BillingEvent.PurchaseEnded(cancelled = true, alreadyOwned = false, reason = null))
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> emit(BillingEvent.PurchaseEnded(cancelled = false, alreadyOwned = true, reason = null))
            else -> emit(BillingEvent.PurchaseEnded(cancelled = false, alreadyOwned = false, reason = describe(result)))
        }
    }

    private val client: BillingClient = BillingClient.newBuilder(context.applicationContext)
        .setListener(purchasesUpdated)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()

    override fun start(onEvent: (BillingEvent) -> Unit) {
        listener = onEvent
        client.startConnection(
            object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                        emit(BillingEvent.Setup(ok = true, reason = null))
                        queryAll()
                    } else {
                        emit(BillingEvent.Setup(ok = false, reason = describe(result)))
                    }
                }

                // Automatic service reconnection is on: the library reconnects on the next call.
                override fun onBillingServiceDisconnected() = Unit
            },
        )
    }

    override fun refresh() {
        if (client.isReady) queryAll() else start(listener ?: return)
    }

    private fun queryAll() {
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(PRO_PRODUCT_ID)
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        client.queryProductDetailsAsync(QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()) { result, found ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                val list: List<ProductDetails>? = found.productDetailsList
                val pro = list.orEmpty().firstOrNull { it.productId == PRO_PRODUCT_ID }
                details = pro
                val price = pro?.let(::formattedPrice)
                emit(BillingEvent.Price(price, if (price == null) "Assay Pro is not offered by Google Play for this account or country yet." else null))
            } else {
                emit(BillingEvent.Price(null, describe(result)))
            }
        }
        client.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()) { result, purchases ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                val list: List<Purchase>? = purchases
                emit(BillingEvent.Purchases(list.orEmpty().map(::toPlay), complete = true))
            } else {
                emit(BillingEvent.QueryFailed(describe(result)))
            }
        }
    }

    /** Play's own localized price text for the one-time purchase, never a number this app made up. */
    private fun formattedPrice(d: ProductDetails): String? {
        val offers: List<ProductDetails.OneTimePurchaseOfferDetails>? = d.oneTimePurchaseOfferDetailsList
        val text: String? = offers?.firstOrNull()?.formattedPrice
        return text?.takeIf { it.isNotBlank() }
    }

    override fun launchPurchase(activity: Activity): String? {
        val pro = details ?: return "The price has not come from Google Play yet, so nothing can be bought."
        val params = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(pro).build()))
            .build()
        val result = client.launchBillingFlow(activity, params)
        return if (result.responseCode == BillingClient.BillingResponseCode.OK) null else describe(result)
    }

    override fun acknowledge(token: String) {
        client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(token).build()) { result ->
            val ok = result.responseCode == BillingClient.BillingResponseCode.OK
            emit(BillingEvent.Acknowledged(ok, if (ok) null else describe(result)))
        }
    }

    override fun end() {
        listener = null
        client.endConnection()
    }

    private fun emit(event: BillingEvent) {
        main.post { listener?.invoke(event) }
    }

    private fun toPlay(p: Purchase): PlayPurchase = PlayPurchase(
        // getProducts() works on every supported library version; its replacement is newer than some of them.
        productIds = @Suppress("DEPRECATION") p.products.toList(),
        state = when (p.purchaseState) {
            Purchase.PurchaseState.PURCHASED -> PlayPurchaseState.PURCHASED
            Purchase.PurchaseState.PENDING -> PlayPurchaseState.PENDING
            else -> PlayPurchaseState.OTHER
        },
        acknowledged = p.isAcknowledged,
        token = p.purchaseToken,
    )

    /** Google Play's response code in plain words. The debug message is Play's own and never holds the user's data. */
    private fun describe(result: BillingResult): String {
        val debug: String? = result.debugMessage
        val detail = debug.orEmpty().take(120)
        return describe(result.responseCode, detail)
    }

    private fun describe(code: Int, detail: String): String = when (code) {
        BillingClient.BillingResponseCode.BILLING_UNAVAILABLE ->
            "Google Play billing is not available on this device (no Play Store, an emulator without one, or Play is blocked)"
        BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE, BillingClient.BillingResponseCode.SERVICE_DISCONNECTED ->
            "Google Play could not be reached; check the connection and try again"
        BillingClient.BillingResponseCode.NETWORK_ERROR -> "a network error stopped Google Play; try again"
        BillingClient.BillingResponseCode.ITEM_UNAVAILABLE -> "Assay Pro is not available in Google Play for this account or country"
        BillingClient.BillingResponseCode.FEATURE_NOT_SUPPORTED -> "this Play Store version does not support the purchase"
        BillingClient.BillingResponseCode.DEVELOPER_ERROR -> "Google Play refused the request (developer error: $detail)"
        else -> "Google Play error $code" + if (detail.isBlank()) "" else ": $detail"
    }
}
