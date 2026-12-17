package com.fiuu.toppayment;

import com.fiuu.tapsdk.TapPaymentResult;
import com.fiuu.tapsdk.TapPaymentStatus;
import com.fiuu.tapsdk.TapSDK;
import com.fiuu.tapsdk.TapTerminalIssue;
import com.fiuu.tapsdk.TapVoidRequest;
import com.fiuu.toppayment.app.R;

import android.Manifest;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.nfc.NfcAdapter;
import android.os.Bundle;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.SystemBarStyle;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;


public class MainActivity extends AppCompatActivity
    implements FasstapManager.TapEventListener
{

    /** Raw digits are accumulated as cents; 7 digits supports up to 99,999.99. */
    private static final int MAX_DIGITS = 7;

    private TextView amountText;
    private Button chargeButton;
    private Button voidButton;
    private String current = "";

    private TextView sdkStatusText;

    private Dialog voidTransactionDialog;

    private final ActivityResultLauncher<String[]> permissionLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestMultiplePermissions(), this::onPermissionResult);

    @Override
    protected void onCreate(Bundle savedInstanceState)
    {
        super.onCreate(savedInstanceState);
        // Must run before the Activity is started: the SDK registers its screen launchers here.
        TapSDK.prepare(this);

        // Status bar matches the action bar's background (colorPrimary, which equals
        // colorSurfaceBase's white) so the two form one continuous band instead of a
        // transparent strip that shows the screen's own background.
        int actionBarColor = ContextCompat.getColor(this, R.color.colorSurfaceBase);
        EdgeToEdge.enable(this,
                SystemBarStyle.light(actionBarColor, actionBarColor),
                SystemBarStyle.light(actionBarColor, actionBarColor));
        setContentView(R.layout.activity_main);

        View root = findViewById(R.id.main);
        View navBarBg = findViewById(R.id.navBarBg);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            // Sized to the nav bar's height and pulled down by an equal negative margin so it
            // pokes out of root's own inset padding to sit exactly behind the nav bar - needed
            // because setNavigationBarColor/SystemBarStyle no longer tint it on API 35+.
            ViewGroup.MarginLayoutParams navBarBgParams = (ViewGroup.MarginLayoutParams) navBarBg.getLayoutParams();
            navBarBgParams.height = bars.bottom;
            navBarBgParams.bottomMargin = -bars.bottom;
            navBarBg.setLayoutParams(navBarBgParams);
            return WindowInsetsCompat.CONSUMED;
        });

        amountText = findViewById(R.id.amountText);
        chargeButton = findViewById(R.id.btnTrx);
        voidButton = findViewById(R.id.btnVoidTrx);
        sdkStatusText = findViewById(R.id.sdkStatusText);

        chargeButton.setOnClickListener(view -> btnStartOnClick());
        voidButton.setOnClickListener(view -> btnVoidOnClick());
        findViewById(R.id.btnInfo).setOnClickListener(v -> showInfoDialog());

        View.OnClickListener digitListener = v -> onDigitPressed(((TextView) v).getText().toString());
        int[] digitKeyIds = {R.id.key0, R.id.key1, R.id.key2, R.id.key3, R.id.key4,
                R.id.key5, R.id.key6, R.id.key7, R.id.key8, R.id.key9};
        for (int id : digitKeyIds) {
            findViewById(id).setOnClickListener(digitListener);
        }

        findViewById(R.id.keyClear).setOnClickListener(v -> onClearPressed());
        findViewById(R.id.keyBackspace).setOnClickListener(v -> onBackspacePressed());

        refreshAmount();
        refreshVoidButton();
        FasstapManager.getInstance().setListener(this);
        sdkStatusText.setOnClickListener(v -> {
            if (!FasstapManager.getInstance().isReady()) {
                setUpSdk();
            }
        });

        if (savedInstanceState == null) {
            setUpSdk();
        } else if (hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) {
            // Recreated, e.g. rotated. An open permission prompt reports back by itself.
            FasstapManager.getInstance().ensureReady(this);
        }
    }

    @Override
    protected void onDestroy() {
        FasstapManager manager = FasstapManager.getInstance();
        if (isFinishing() && manager.isPaymentInFlight()) {
            // Without this the SDK's payment screen would outlive the screen that opened it.
            manager.abortPayment();
        }
        manager.removeListener(this);
        if (voidTransactionDialog != null) {
            voidTransactionDialog.dismiss();
        }
        super.onDestroy();
    }

    /**
     * Asks for every missing permission up front, then initialises the SDK. Location is
     * mandatory. Camera is recommended, and asking now avoids a prompt during PIN entry.
     */
    private void setUpSdk() {
        sdkStatusText.setText(R.string.sdk_status_starting);
        List<String> missing = new ArrayList<>();
        if (!hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) {
            missing.add(Manifest.permission.ACCESS_FINE_LOCATION);
            missing.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        if (!hasPermission(Manifest.permission.CAMERA)) {
            missing.add(Manifest.permission.CAMERA);
        }
        if (missing.isEmpty()) {
            FasstapManager.getInstance().ensureReady(this);
        } else {
            permissionLauncher.launch(missing.toArray(new String[0]));
        }
    }

    private void onPermissionResult(Map<String, Boolean> results) {
        if (hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) {
            FasstapManager.getInstance().ensureReady(this);
        } else {
            onSdkUnavailable(getString(R.string.location_required));
        }
    }

    private boolean hasPermission(String permission) {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void onDigitPressed(String digit) {
        if (current.length() >= MAX_DIGITS) {
            return;
        }
        String next = current.equals("0") ? digit : current + digit;
        next = next.replaceFirst("^0+(?=\\d)", "");
        current = next;
        refreshAmount();
    }

    private void onClearPressed() {
        current = "";
        refreshAmount();
    }

    private void onBackspacePressed() {
        if (!current.isEmpty()) {
            current = current.substring(0, current.length() - 1);
        }
        refreshAmount();
    }

    private void refreshAmount() {
        String display = formatAsDecimal(current);
        amountText.setText(display);
        chargeButton.setText(getString(R.string.charge_button_label, display));
        chargeButton.setEnabled(isAmountValid() && FasstapManager.getInstance().canStartPayment());
    }

    private void refreshVoidButton() {
        voidButton.setEnabled(FasstapManager.getInstance().getLastSale() != null);
    }

    private boolean isAmountValid() {
        return !current.isEmpty() && !current.equals("0");
    }

    /** Formats raw accumulated digits (cents) as a "whole.cents" decimal string, e.g. "2500" -> "25.00". */
    private String formatAsDecimal(String rawDigits) {
        String digits = rawDigits.isEmpty() ? "0" : rawDigits;
        while (digits.length() < 3) {
            digits = "0" + digits;
        }
        String cents = digits.substring(digits.length() - 2);
        String whole = digits.substring(0, digits.length() - 2).replaceFirst("^0+(?=\\d)", "");
        return whole + "." + cents;
    }

    private void showInfoDialog() {
        LayoutInflater inflater = getLayoutInflater();
        View dialogView = inflater.inflate(R.layout.dialog, null);

        TextView title = dialogView.findViewById(R.id.dialogTitle);
        TextView message = dialogView.findViewById(R.id.dialogMessage);
        Button exit = dialogView.findViewById(R.id.btnOK);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(dialogView)
                .setCancelable(true)
                .create();
        exit.setOnClickListener(v -> {
            dialog.dismiss();
        });

        dialog.show();
    }

    public void btnStartOnClick() {

        if (!isAmountValid()) {
            Toast.makeText(this, "Invalid input. Please enter a valid amount.", Toast.LENGTH_SHORT).show();
            return;
        }

        if (!isNfcEnabled()) {
            return;
        }

        SimpleDateFormat dateFormat = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US);
        String orderId = dateFormat.format(new Date());
        String displayAmount = getString(R.string.display_amount, formatAsDecimal(current));

        // "current" already holds cents, which is what the SDK expects.
        FasstapManager.getInstance().startPayment(this, orderId, Long.parseLong(current), displayAmount);
        refreshAmount(); // Disables Charge, so a double tap can't start a second payment.
    }

    public void btnVoidOnClick(){
        showVoidTransactionDialog();
    }

    private boolean isNfcEnabled() {
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(this);
        if (adapter == null) {
            Toast.makeText(this, R.string.ALERT_NOT_SUPPORTED_MSG, Toast.LENGTH_SHORT).show();
            return false;
        }
        if (adapter.isEnabled()) {
            return true;
        }
        showNfcDisabledDialog();
        return false;
    }

    private void showNfcDisabledDialog() {
        new AlertDialog.Builder(this)
                .setMessage(R.string.ALERT_NFC_NOT_ENABLE)
                .setPositiveButton(R.string.ALERT_BTN_OK, (dialog, which) -> dialog.dismiss())
                .setNegativeButton(R.string.BTN_SETTINGS, (dialog, which) -> {
                    Intent intent = new Intent(Settings.ACTION_NFC_SETTINGS);
                    if (intent.resolveActivity(getPackageManager()) != null) {
                        startActivity(intent);
                        return;
                    }
                    intent = new Intent(Settings.ACTION_SETTINGS);
                    if (intent.resolveActivity(getPackageManager()) != null) {
                        startActivity(intent);
                    } else {
                        new AlertDialog.Builder(this)
                                .setMessage(R.string.ALERT_NOT_SUPPORTED_MSG)
                                .setCancelable(true)
                                .setPositiveButton(R.string.ALERT_BTN_OK, (d2, w2) -> d2.dismiss())
                                .show();
                    }
                })
                .setCancelable(false)
                .show();
    }

    private void showVoidTransactionDialog() {
        TapVoidRequest lastSale = FasstapManager.getInstance().getLastSale();
        if (lastSale == null) {
            return;
        }
        voidTransactionDialog = new Dialog(this, R.style.TapCardDialogTheme);
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_void_transaction, null);

        ImageView blurBackground = view.findViewById(R.id.dialogVoidBlurBackground);
        blurBackground.setImageBitmap(createBlurredSnapshot(findViewById(R.id.main)));

        EditText edtUniqueId = view.findViewById(R.id.edtVoidUniqueId);
        EditText edtOrderId = view.findViewById(R.id.edtVoidOrderId);
        EditText edtAmount = view.findViewById(R.id.edtVoidAmount);
        EditText edtTransId = view.findViewById(R.id.edtVoidTransId);
        EditText edtAid = view.findViewById(R.id.edtVoidAid);

        edtUniqueId.setText(lastSale.getUniqueId());
        edtOrderId.setText(lastSale.getOrderId());
        edtAmount.setText(lastSale.getAmountMinor());
        edtTransId.setText(lastSale.getTransId());
        edtAid.setText(lastSale.getAid());

        Button btnProceed = view.findViewById(R.id.btnDialogVoidProceed);
        view.findViewById(R.id.btnDialogVoidCancel).setOnClickListener(v -> voidTransactionDialog.dismiss());
        btnProceed.setOnClickListener(v -> {
            String voidUniqueId = edtUniqueId.getText().toString().trim();
            String voidOrderId = edtOrderId.getText().toString().trim();
            String voidAmount = edtAmount.getText().toString().trim();
            String voidTransId = edtTransId.getText().toString().trim();
            String voidAppId = edtAid.getText().toString().trim();

            if (voidUniqueId.isEmpty() || voidOrderId.isEmpty() || voidAmount.isEmpty()
                    || voidTransId.isEmpty()) {
                Toast.makeText(this, R.string.void_fields_required, Toast.LENGTH_SHORT).show();
                return;
            }

            btnProceed.setEnabled(false);
            // Card scheme and provider aren't editable, so they are only reused for the same sale.
            TapVoidRequest request = voidTransId.equals(lastSale.getTransId())
                    ? new TapVoidRequest(voidAmount, voidAppId, voidTransId, voidUniqueId, voidOrderId,
                            lastSale.getCardScheme(), lastSale.getSdkProvider())
                    : new TapVoidRequest(voidAmount, voidAppId, voidTransId, voidUniqueId, voidOrderId);
            FasstapManager.getInstance().voidSale(request);
        });

        voidTransactionDialog.setContentView(view);
        voidTransactionDialog.setCancelable(true);
        voidTransactionDialog.setOnDismissListener(d -> voidTransactionDialog = null);
        voidTransactionDialog.show();

        Window dialogWindow = voidTransactionDialog.getWindow();
        if (dialogWindow != null) {
            dialogWindow.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            WindowCompat.setDecorFitsSystemWindows(dialogWindow, false);

            int barColor = ContextCompat.getColor(this, R.color.colorSurfaceBase);
            dialogWindow.setStatusBarColor(barColor);
            dialogWindow.setNavigationBarColor(barColor);
            WindowInsetsControllerCompat controller =
                    WindowCompat.getInsetsController(dialogWindow, dialogWindow.getDecorView());
            controller.setAppearanceLightStatusBars(true);
            controller.setAppearanceLightNavigationBars(true);
        }
    }

    /**
     * Renders a blurred still of the given view into a bitmap sized to it. Downscaling before
     * a bilinear upscale is a cheap, dependency-free blur that works on every API level and
     * device, unlike the platform's cross-window blur which many emulators and devices don't
     * support at all.
     */
    private Bitmap createBlurredSnapshot(View source) {
        int width = source.getWidth();
        int height = source.getHeight();
        if (width <= 0 || height <= 0) {
            return null;
        }

        Bitmap fullSize = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        source.draw(new Canvas(fullSize));

        float downscale = 0.005f;
        int smallWidth = Math.max(1, (int) (width * downscale));
        int smallHeight = Math.max(1, (int) (height * downscale));
        Bitmap shrunk = Bitmap.createScaledBitmap(fullSize, smallWidth, smallHeight, true);
        Bitmap blurred = Bitmap.createScaledBitmap(shrunk, width, height, true);

        fullSize.recycle();
        shrunk.recycle();
        return blurred;
    }

    private void dismissVoidTransactionDialog() {
        if (voidTransactionDialog != null) {
            voidTransactionDialog.dismiss();
        }
    }

    private void openSuccess(String details, boolean isVoid) {
        Intent intent = new Intent(this, SuccessPayment.class);
        intent.putExtra("logger", details);
        intent.putExtra("isVoid", isVoid);
        startActivity(intent);
    }

    private void openFail(String message, boolean isVoid) {
        Intent intent = new Intent(this, FailPayment.class);
        intent.putExtra("message", message);
        intent.putExtra("isVoid", isVoid);
        startActivity(intent);
    }

    @Override
    public void onSdkReady() {
        sdkStatusText.setText(R.string.sdk_status_ready);
        refreshAmount();
    }

    @Override
    public void onSdkUnavailable(String reason) {
        sdkStatusText.setText(getString(R.string.sdk_status_unavailable, reason));
        refreshAmount();
    }

    @Override
    public void onTerminalIssue(TapTerminalIssue issue) {
        onSdkUnavailable(issue.getDefaultMessage());
        showTerminalIssueDialog(issue);
    }

    private void showTerminalIssueDialog(TapTerminalIssue issue) {
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(R.string.terminal_issue_title)
                .setMessage(issue.getDefaultMessage())
                .setPositiveButton(R.string.ALERT_BTN_OK, null);
        if (issue.isFixableInSettings()) {
            builder.setNegativeButton(R.string.BTN_SETTINGS, (dialog, which) -> issue.openSettings(this));
        }
        builder.show();
    }

    @Override
    public void onPaymentApproved(String purchaseResponse) {
        onPaymentEnded();
        openSuccess(purchaseResponse, false);
    }

    @Override
    public void onPaymentCancelled() {
        onPaymentEnded();
        Toast.makeText(this, R.string.payment_cancelled, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onPaymentFailed(TapPaymentResult.Failure failure) {
        onPaymentEnded();

        Integer status = failure.getStatus();
        TapTerminalIssue issue = failure.getTerminalIssue();
        if (issue != null) {
            showTerminalIssueDialog(issue);
            return;
        }
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(this);
        if (status != null && status == TapPaymentStatus.NFC_UNAVAILABLE
                && adapter != null && !adapter.isEnabled()) {
            showNfcDisabledDialog();
            return;
        }

        String message = failure.getMessage() != null
                ? failure.getMessage() : getString(R.string.payment_not_completed);
        // Bank declines carry their code in the gateway JSON, everything else in the status.
        String code = FasstapManager.getGatewayCode(failure.getContextual());
        if (code.isEmpty() && status != null) {
            code = String.valueOf(status);
        }
        openFail(code.isEmpty() ? message : getString(R.string.failure_with_code, message, code), false);
    }

    @Override
    public void onPaymentUnconfirmed(FasstapManager.UnconfirmedPayment payment) {
        onPaymentEnded();
        int message = payment.checkWithFiuu
                ? R.string.payment_check_message : R.string.payment_unconfirmed_message;
        String amount = getString(R.string.display_amount, formatAsDecimal(payment.amountMinor));
        new AlertDialog.Builder(this)
                .setTitle(R.string.payment_unconfirmed_title)
                .setMessage(getString(message, payment.orderId, amount))
                .setCancelable(false)
                .setPositiveButton(R.string.payment_unconfirmed_acknowledge, (dialog, which) -> {
                    FasstapManager.getInstance().acknowledgeUnconfirmed(payment.orderId);
                    refreshAmount();
                })
                .show();
    }

    private void onPaymentEnded() {
        refreshAmount();
        refreshVoidButton();
    }

    @Override
    public void onVoidResult(boolean approved, String message) {
        dismissVoidTransactionDialog();
        refreshVoidButton();
        if (approved) {
            openSuccess(message, true);
        } else {
            openFail(message != null ? message : getString(R.string.void_failed_title), true);
        }
    }
}
