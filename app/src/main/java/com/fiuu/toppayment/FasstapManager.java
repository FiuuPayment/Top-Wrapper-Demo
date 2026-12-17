package com.fiuu.toppayment;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;

import com.fiuu.tapsdk.FiuuTapAuthConfig;
import com.fiuu.tapsdk.FiuuTapEnvironment;
import com.fiuu.tapsdk.TapPaymentRequest;
import com.fiuu.tapsdk.TapPaymentResult;
import com.fiuu.tapsdk.TapPaymentStatus;
import com.fiuu.tapsdk.TapPendingReversal;
import com.fiuu.tapsdk.TapPinPadMode;
import com.fiuu.tapsdk.TapProvider;
import com.fiuu.tapsdk.TapSDK;
import com.fiuu.tapsdk.TapSDKConfig;
import com.fiuu.tapsdk.TapTerminalIssue;
import com.fiuu.tapsdk.TapVoidRequest;
import com.fiuu.tapsdk.TapVoidResult;
import com.fiuu.tapsdk.listener.TapInitListener;
import com.fiuu.tapsdk.listener.TapReversalListener;
import com.fiuu.tapsdk.model.TapEncryptMode;
import com.fiuu.tapsdk.model.TapPaymentMethod;
import com.fiuu.tapsdk.model.TapTranType;
import com.fiuu.toppayment.app.BuildConfig;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Wraps every call to the Fiuu Tap SDK. All state is touched, and all {@link TapEventListener}
 * callbacks are delivered, on the main thread.
 */
public class FasstapManager {

    private static final String TAG = "FiuuTapSDK";
    private static final String COUNTRY_CODE = "MY";
    private static final String CURRENCY_CODE = "MYR";
    private static final int CARD_WAIT_TIMEOUT_SECONDS = 30;
    private static final int MAX_CARD_RETRIES = 3;

    /** The only gateway codes that mean an approved sale. */
    private static final List<String> APPROVED_CODES = Arrays.asList("00", "50");
    /** The bank may have approved these, so Fiuu must check the order before charging again. */
    private static final List<String> CHECK_WITH_FIUU_CODES = Arrays.asList("10", "11", "16");
    private static final String MSG_PAYMENT_INTERRUPTED = "Payment interrupted";

    public interface TapEventListener {
        void onSdkReady();
        void onSdkUnavailable(String reason);
        /** The device breaks a security rule, e.g. Developer Options is on. */
        void onTerminalIssue(TapTerminalIssue issue);
        void onPaymentApproved(String purchaseResponse);
        /** Cancelled by the user. This is not a decline. */
        void onPaymentCancelled();
        void onPaymentFailed(TapPaymentResult.Failure failure);
        /**
         * The card may or may not have been charged. Show a warning that can't be dismissed by
         * accident, then call {@link #acknowledgeUnconfirmed(String)}.
         */
        void onPaymentUnconfirmed(UnconfirmedPayment payment);
        void onVoidResult(boolean approved, String message);
    }

    public static class UnconfirmedPayment {
        public final String orderId;
        public final String amountMinor;
        /** True when the bank answered but Fiuu must check the order. False when the connection dropped. */
        public final boolean checkWithFiuu;

        UnconfirmedPayment(String orderId, String amountMinor, boolean checkWithFiuu) {
            this.orderId = orderId;
            this.amountMinor = amountMinor;
            this.checkWithFiuu = checkWithFiuu;
        }
    }

    private static FasstapManager instance;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private TapEventListener listener;

    private boolean initialising = false;
    private boolean registered = false;
    private boolean paymentInFlight = false;

    /** Last approved sale. A real POS should save every purchaseResponse in its own database. */
    private TapVoidRequest lastSale;

    /** Warnings the cashier hasn't acknowledged yet, by order ID. */
    private final Map<String, UnconfirmedPayment> unacknowledged = new LinkedHashMap<>();
    /** Every order already warned about. Status 320 and a failed reversal can both report one order. */
    private final Set<String> warnedOrders = new HashSet<>();

    private FasstapManager() {}

    public static synchronized FasstapManager getInstance() {
        if (instance == null) {
            instance = new FasstapManager();
        }
        return instance;
    }

    /** Also re-sends warnings that haven't been acknowledged, e.g. after a screen rotation. */
    public void setListener(TapEventListener listener) {
        this.listener = listener;
        for (UnconfirmedPayment payment : unacknowledged.values()) {
            listener.onPaymentUnconfirmed(payment);
        }
    }

    public void removeListener(TapEventListener listener) {
        if (this.listener == listener) {
            this.listener = null;
        }
    }

    public boolean isReady() {
        return registered && TapSDK.isInitialized();
    }

    public boolean isPaymentInFlight() {
        return paymentInFlight;
    }

    /** False while a payment is running or an unconfirmed payment still needs acknowledging. */
    public boolean canStartPayment() {
        return isReady() && !paymentInFlight && unacknowledged.isEmpty();
    }

    public TapVoidRequest getLastSale() {
        return lastSale;
    }

    // ----- Setup -----

    /** Runs the pre-flight checks, then initialises the SDK once. Safe to call again to retry. */
    public void ensureReady(Activity activity) {
        if (initialising) {
            return;
        }
        if (TapSDK.isKillSwitchActive()) {
            String reason = TapSDK.getRemoteKillSwitchReason();
            notifyUnavailable(reason != null ? reason : TapPaymentStatus.MSG_SERVICE_DISABLED);
            return;
        }
        // Always null on debug builds, so ADB can stay on while developing.
        TapTerminalIssue issue = TapSDK.getTerminalIssue(activity);
        if (issue != null) {
            notifyTerminalIssue(issue);
            return;
        }
        if (isReady()) {
            if (listener != null) {
                listener.onSdkReady();
            }
            return;
        }
        initialise(activity);
    }

    private void initialise(Activity activity) {
        initialising = true;

        // The environment picks the hosts and certificate pins, so they are no longer app config.
        FiuuTapEnvironment environment =
                BuildConfig.DEBUG ? FiuuTapEnvironment.UAT : FiuuTapEnvironment.PRODUCTION;
        FiuuTapAuthConfig authConfig = FiuuTapAuthConfig.forEnvironment(
                environment,
                BuildConfig.FIUU_ACCESS_KEY,
                BuildConfig.FIUU_SECRET_KEY,
                BuildConfig.FIUU_CA_CERT,
                BuildConfig.GOOGLE_PROJECT_NUMBER,
                BuildConfig.FIUU_UNIQUE_ID,
                COUNTRY_CODE,
                BuildConfig.FIUU_CLIENT_ID);

        TapSDKConfig config = new TapSDKConfig.Builder(BuildConfig.FIUU_VKEY)
                .countryCode(COUNTRY_CODE)
                .provider(TapProvider.AUTO)
                .authConfig(authConfig)
                .activity(activity)
                .sourceType("SDK")
                .debitOptIn(true)
                .build();

        DevLog.d(TAG, "Initialising SDK " + TapSDK.getVersion(activity) + " (" + environment + ")");
        TapSDK.initialize(activity.getApplicationContext(), config, new TapInitListener() {
            @Override
            public void onLog(String message) {
                DevLog.d(TAG, message);
            }

            @Override
            public void onLocationPermissionRequired() {
                // MainActivity asks for location before calling ensureReady(). If it is still
                // missing, TapSDK.prepare() lets the SDK show the prompt itself.
                DevLog.d(TAG, "Location permission required");
            }

            @Override
            public void onInitialized(TapProvider provider, boolean isRegistered) {
                mainHandler.post(() -> {
                    initialising = false;
                    registered = isRegistered;
                    DevLog.d(TAG, "Initialised, registered: " + isRegistered);
                    if (!isRegistered) {
                        notifyUnavailable("This terminal is not registered with Fiuu.");
                        return;
                    }
                    // Needs an initialised SDK: before that, both calls silently do nothing.
                    if (TapSDK.hasPendingReversal()) {
                        TapSDK.retryPendingReversal();
                    }
                    if (listener != null) {
                        listener.onSdkReady();
                    }
                });
            }

            @Override
            public void onInitializeFailed(String message) {
                mainHandler.post(() -> {
                    initialising = false;
                    notifyUnavailable(message != null ? message : "Initialization failed");
                });
            }

            @Override
            public void onTerminalSecurityFailed(TapTerminalIssue issue) {
                mainHandler.post(() -> {
                    initialising = false;
                    notifyTerminalIssue(issue);
                });
            }
        });
    }

    private void notifyUnavailable(String reason) {
        DevLog.e(TAG, "SDK unavailable: " + reason);
        if (listener != null) {
            listener.onSdkUnavailable(reason);
        }
    }

    private void notifyTerminalIssue(TapTerminalIssue issue) {
        DevLog.e(TAG, "Terminal issue: " + issue.getCanonicalCode());
        if (listener != null) {
            listener.onTerminalIssue(issue);
        }
    }

    // ----- Payment -----

    /**
     * Opens the SDK's payment screen, which handles the card tap, PIN, signature and the gateway
     * call. The result arrives once, after that screen closes.
     */
    public void startPayment(Activity activity, String orderId, long amountMinor, String displayAmount) {
        if (!canStartPayment()) {
            return;
        }
        paymentInFlight = true;

        TapPaymentRequest request = new TapPaymentRequest(
                amountMinor,
                displayAmount,
                CURRENCY_CODE,
                null,                           // txnNo
                TapTranType.SALE,
                CARD_WAIT_TIMEOUT_SECONDS,
                TapEncryptMode.CBC,
                "Payment",                      // description
                "",                             // wrappedHmacKey
                TapPaymentMethod.DEFAULT_SET,
                MAX_CARD_RETRIES,
                true,                           // enableEmvLogs
                null,                           // extData
                TapPinPadMode.PROVIDER_DEFAULT, // picks the PIN layout each market allows
                null,                           // pinPad
                "",                             // metadata
                orderId,
                BuildConfig.FIUU_UNIQUE_ID);

        DevLog.d(TAG, "Starting payment " + orderId + ", " + displayAmount);
        TapSDK.startPayment(
                activity,
                request,
                result -> mainHandler.post(() -> handlePaymentResult(result, orderId, amountMinor)),
                stage -> DevLog.d(TAG, "Payment stage: " + stage));
    }

    /** Closes the SDK's payment screen. The payment then ends with status 311 (cancelled). */
    public void abortPayment() {
        TapSDK.abortPayment();
    }

    private void handlePaymentResult(TapPaymentResult result, String orderId, long amountMinor) {
        paymentInFlight = false;

        if (result instanceof TapPaymentResult.Success) {
            String response = ((TapPaymentResult.Success) result).getPurchaseResponse();
            DevLog.d(TAG, "Payment result: " + response);
            if (!APPROVED_CODES.contains(getGatewayCode(response))) {
                warnUnconfirmed(orderId, String.valueOf(amountMinor), true);
                return;
            }
            lastSale = TapVoidRequest.fromPurchaseResponse(
                    response, BuildConfig.FIUU_UNIQUE_ID, String.valueOf(amountMinor), orderId);
            if (listener != null) {
                listener.onPaymentApproved(response);
            }
            return;
        }

        TapPaymentResult.Failure failure = (TapPaymentResult.Failure) result;
        DevLog.e(TAG, "Payment not approved (" + failure.getStatus() + "): " + failure.getMessage());

        // Interrupted means the screen closed mid-payment, maybe after the gateway call went out.
        boolean interruptedAfterSend = MSG_PAYMENT_INTERRUPTED.equals(failure.getMessage())
                && TapSDK.hasDispatchedOrPendingOrder(orderId);
        if (failure.isOutcomeUncertain() || interruptedAfterSend) {
            // The SDK reverses the sale by itself and reports back through the reversal listener.
            warnUnconfirmed(orderId, String.valueOf(amountMinor), false);
        } else if (CHECK_WITH_FIUU_CODES.contains(getGatewayCode(failure.getContextual()))) {
            warnUnconfirmed(orderId, String.valueOf(amountMinor), true);
        } else if (listener == null) {
            DevLog.d(TAG, "No screen is open to show the result");
        } else if (isCancelled(failure)) {
            listener.onPaymentCancelled();
        } else {
            listener.onPaymentFailed(failure);
        }
    }

    private static boolean isCancelled(TapPaymentResult.Failure failure) {
        Integer status = failure.getStatus();
        return (status != null && status == TapPaymentStatus.USER_CANCELLED)
                || TapPaymentStatus.MSG_PIN_CANCELLED.equals(failure.getMessage());
    }

    /**
     * Reads statusCode from the gateway JSON as text, because codes like "05" and "V1" don't
     * survive as numbers. Returns an empty string when this isn't a gateway response.
     */
    public static String getGatewayCode(String json) {
        if (json == null) {
            return "";
        }
        try {
            return new JSONObject(json).optString("statusCode", "");
        } catch (JSONException e) {
            return "";
        }
    }

    // ----- Void -----

    public void voidSale(TapVoidRequest request) {
        DevLog.d(TAG, "Voiding order " + request.getOrderId());
        TapSDK.voidPurchase(request, result -> mainHandler.post(() -> {
            boolean approved = result instanceof TapVoidResult.Success;
            String message = approved
                    ? ((TapVoidResult.Success) result).getResponseBody()
                    : ((TapVoidResult.Failure) result).getMessage();
            DevLog.d(TAG, (approved ? "Void approved: " : "Void failed: ") + message);
            if (approved && lastSale != null && lastSale.getTransId().equals(request.getTransId())) {
                lastSale = null;
            }
            if (listener != null) {
                listener.onVoidResult(approved, message);
            }
        }));
    }

    // ----- Unconfirmed payments and automatic reversals -----

    public void acknowledgeUnconfirmed(String orderId) {
        unacknowledged.remove(orderId);
    }

    private void warnUnconfirmed(String orderId, String amountMinor, boolean checkWithFiuu) {
        if (!warnedOrders.add(orderId)) {
            return;
        }
        UnconfirmedPayment payment = new UnconfirmedPayment(orderId, amountMinor, checkWithFiuu);
        unacknowledged.put(orderId, payment);
        if (listener != null) {
            listener.onPaymentUnconfirmed(payment);
        }
    }

    public TapReversalListener getReversalListener() {
        return new TapReversalListener() {
            @Override
            public void onReversalPending(TapPendingReversal pending) {
                DevLog.d(TAG, "Reversal queued for order " + pending.getOrderId());
            }

            @Override
            public void onReversalSuccess(TapPendingReversal pending) {
                // A real POS should mark this order as "Reversed" in its own database here.
                DevLog.d(TAG, "Order " + pending.getOrderId() + " was reversed");
            }

            @Override
            public void onReversalFailed(TapPendingReversal pending, String errorMessage) {
                onReversalFailed(pending, errorMessage, pending.getRequiresManualRecon());
            }

            @Override
            public void onReversalFailed(TapPendingReversal pending, String errorMessage,
                                         boolean requiresManualRecon) {
                String order = "order " + pending.getOrderId();
                if (requiresManualRecon || pending.getRequiresManualRecon()) {
                    DevLog.e(TAG, "Check " + order + " in the portal, the sale may have gone through");
                    mainHandler.post(() ->
                            warnUnconfirmed(pending.getOrderId(), pending.getAmountMinor(), false));
                } else if (pending.isPermanentFailure()) {
                    DevLog.e(TAG, "Reversal rejected for " + order + ": " + errorMessage);
                } else {
                    DevLog.d(TAG, "Reversal for " + order + " will be retried: " + errorMessage);
                }
            }
        };
    }
}
