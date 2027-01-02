package com.jio.calling.ui;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.jio.calling.R;
import com.jio.calling.gateway.GatewayAuthManager;
import com.jio.calling.model.JioAccount;
import com.jio.calling.provisioning.JioAccountStorage;
import com.jio.calling.service.JioSipService;
import com.jio.calling.sip.JioRegistrationListener;
import com.jio.calling.sip.JioSipManager;
import com.jio.calling.telecom.JioTelecomManager;
import com.jio.calling.util.AppPreferences;
import com.jio.calling.vpn.TailLineVpnService;

import java.util.ArrayList;
import java.util.List;

/**
 * Main dashboard & configuration hub for TailLine.
 */
public class MainActivity extends AppCompatActivity implements JioRegistrationListener {
    private static final String TAG = "MainActivity";
    private static final int REQUEST_PERMISSIONS_CODE = 101;
    private static final int REQUEST_VPN_PERMISSION = 102;

    // Header Status Pill
    private LinearLayout llStatusPill;
    private ImageView ivStatusDot;
    private TextView tvStatusPill;

    // Line Status
    private TextView tvPhoneNumber;
    private Button btnRefresh;
    private TextView tvRouterHost;
    private TextView tvSipPort;
    private TextView tvRealmInfo;
    private TextView tvWifiSsid;
    private TextView tvStatusDesc;

    // Remote Tunnel (Tailscale)
    private SwitchCompat switchTailscale;
    private TextView tvTailscaleStatus;
    private Button btnTailscaleSetup;
    private boolean updatingTailscaleSwitch = false;
    private String lastOpenedAuthUrl = "";
    private BroadcastReceiver vpnStatusReceiver;

    // Call Interception & Routing
    private SwitchCompat switchIntercept;
    private TextView tvInterceptStatus;

    // Android Telecom
    private View cardTelecomSection;
    private SwitchCompat switchTelecom;
    private SwitchCompat switchTelecomUi;
    private Button btnOpenTelecomSettings;
    private TextView tvTelecomStatus;

    // Companion Gateway
    private TextView tvGatewayInfo;
    private TextView tvGatewayPin;
    private Button btnNewPin;
    private Button btnCopyPin;

    // Diagnostics
    private TextView tvDiagIp;
    private TextView tvDiagCodec;
    private TextView tvDiagMac;
    private TextView tvDiagEngine;
    private TextView tvDiagAndroid;
    private TextView tvDiagKeepalive;

    private JioSipManager sipManager;
    private GatewayAuthManager authManager;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        getWindow().addFlags(
                android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED |
                        android.view.WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD |
                        android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);

        setContentView(R.layout.activity_main);

        initViews();
        setupManagers();
        setupListeners();
        registerVpnStatusReceiver();

        // Start foreground services immediately only if runtime permissions are already granted;
        // otherwise wait for onRequestPermissionsResult() and auto-start right after.
        if (checkAndRequestPermissions()) {
            startServicesInOrder();
        }

        updateAccountDisplay();
        syncTailscaleUi();
    }

    private boolean checkAndRequestPermissions() {
        List<String> permissions = new ArrayList<>();
        permissions.add(Manifest.permission.RECORD_AUDIO);
        permissions.add(Manifest.permission.READ_PHONE_STATE);
        permissions.add(Manifest.permission.CALL_PHONE);
        permissions.add(Manifest.permission.WRITE_CALL_LOG);

        if (Build.VERSION.SDK_INT >= 33) {
            permissions.add("android.permission.POST_NOTIFICATIONS");
        }
        if (Build.VERSION.SDK_INT >= 30) {
            permissions.add("android.permission.READ_PHONE_NUMBERS");
        }
        if (Build.VERSION.SDK_INT <= 28) {
            permissions.add(Manifest.permission.PROCESS_OUTGOING_CALLS);
        }

        List<String> permissionsToRequest = new ArrayList<>();
        for (String perm : permissions) {
            if (ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(perm);
            }
        }

        if (!permissionsToRequest.isEmpty()) {
            ActivityCompat.requestPermissions(
                    this,
                    permissionsToRequest.toArray(new String[0]),
                    REQUEST_PERMISSIONS_CODE);
            return false;
        }
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_PERMISSIONS_CODE) {
            if (JioTelecomManager.isSupported() && AppPreferences.isTelecomEnabled(this)) {
                JioTelecomManager.registerPhoneAccount(this);
                updateTelecomStatusText();
            }
            startServicesInOrder();
            updateAccountDisplay();
            syncTailscaleUi();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_VPN_PERMISSION) {
            if (resultCode == RESULT_OK) {
                startTailLineVpn(false);
            } else {
                AppPreferences.setTailscaleEnabled(this, false);
                setTailscaleSwitchSilently(false);
                Toast.makeText(this, "VPN permission denied — starting local landline only", Toast.LENGTH_SHORT).show();
                startSipService();
            }
        }
    }

    private void initViews() {
        llStatusPill = findViewById(R.id.ll_status_pill);
        ivStatusDot = findViewById(R.id.iv_status_dot);
        tvStatusPill = findViewById(R.id.tv_status_pill);

        tvPhoneNumber = findViewById(R.id.tv_phone_number);
        btnRefresh = findViewById(R.id.btn_refresh);
        tvRouterHost = findViewById(R.id.tv_router_host);
        tvSipPort = findViewById(R.id.tv_sip_port);
        tvRealmInfo = findViewById(R.id.tv_realm_info);
        tvWifiSsid = findViewById(R.id.tv_wifi_ssid);
        tvStatusDesc = findViewById(R.id.tv_status_desc);

        switchTailscale = findViewById(R.id.switch_tailscale);
        tvTailscaleStatus = findViewById(R.id.tv_tailscale_status);
        btnTailscaleSetup = findViewById(R.id.btn_tailscale_setup);

        switchIntercept = findViewById(R.id.switch_intercept);
        tvInterceptStatus = findViewById(R.id.tv_intercept_status);

        cardTelecomSection = findViewById(R.id.card_telecom_section);
        switchTelecom = findViewById(R.id.switch_telecom);
        switchTelecomUi = findViewById(R.id.switch_telecom_ui);
        btnOpenTelecomSettings = findViewById(R.id.btn_open_telecom_settings);
        tvTelecomStatus = findViewById(R.id.tv_telecom_status);

        tvGatewayInfo = findViewById(R.id.tv_gateway_info);
        tvGatewayPin = findViewById(R.id.tv_gateway_pin);
        btnNewPin = findViewById(R.id.btn_new_pin);
        btnCopyPin = findViewById(R.id.btn_copy_pin);

        tvDiagIp = findViewById(R.id.tv_diag_ip);
        tvDiagCodec = findViewById(R.id.tv_diag_codec);
        tvDiagMac = findViewById(R.id.tv_diag_mac);
        tvDiagEngine = findViewById(R.id.tv_diag_engine);
        tvDiagAndroid = findViewById(R.id.tv_diag_android);
        tvDiagKeepalive = findViewById(R.id.tv_diag_keepalive);
    }

    private void setupManagers() {
        sipManager = JioSipManager.getInstance(this);
        sipManager.addRegistrationListener(this);
        authManager = GatewayAuthManager.getInstance(this);
    }

    private void setupListeners() {
        // --- Embedded Tailscale Tunnel (Browser Login) ---
        switchTailscale.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (updatingTailscaleSwitch) return;
            if (isChecked) {
                Intent vpnIntent = VpnService.prepare(this);
                if (vpnIntent != null) {
                    startActivityForResult(vpnIntent, REQUEST_VPN_PERMISSION);
                } else {
                    startTailLineVpn(false);
                }
            } else {
                stopTailLineVpn(false);
            }
        });

        btnTailscaleSetup.setOnClickListener(v -> {
            String pendingUrl = TailLineVpnService.getCurrentAuthUrl();
            if (pendingUrl != null && !pendingUrl.isEmpty()) {
                openAuthUrl(pendingUrl);
            } else {
                showTailscaleSetupDialog();
            }
        });

        // --- Stock Dialer Interception ---
        boolean isInterceptEnabled = AppPreferences.isCallInterceptionEnabled(this);
        switchIntercept.setChecked(isInterceptEnabled);
        updateInterceptStatusText(isInterceptEnabled);

        switchIntercept.setOnCheckedChangeListener((buttonView, isChecked) -> {
            AppPreferences.setCallInterceptionEnabled(this, isChecked);
            updateInterceptStatusText(isChecked);
            String msg = isChecked
                    ? "Stock dialer call interception enabled"
                    : "Stock dialer call interception disabled";
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        });

        // --- Android Telecom Integration ---
        cardTelecomSection.setVisibility(View.VISIBLE);

        boolean isTelecomEnabled = AppPreferences.isTelecomEnabled(this);
        switchTelecom.setChecked(isTelecomEnabled);

        boolean isTelecomUi = AppPreferences.isUseTelecomUiEnabled(this);
        switchTelecomUi.setChecked(isTelecomUi);
        switchTelecomUi.setEnabled(isTelecomEnabled);

        switchTelecom.setOnCheckedChangeListener((buttonView, isChecked) -> {
            AppPreferences.setTelecomEnabled(this, isChecked);
            switchTelecomUi.setEnabled(isChecked);
            if (isChecked) {
                JioTelecomManager.registerPhoneAccount(this);
                Toast.makeText(this, "Registered TailLine with Android Telecom", Toast.LENGTH_SHORT).show();
            } else {
                JioTelecomManager.unregisterPhoneAccount(this);
                Toast.makeText(this, "Unregistered TailLine from Android Telecom", Toast.LENGTH_SHORT).show();
            }
            updateTelecomStatusText();
        });

        switchTelecomUi.setOnCheckedChangeListener((buttonView, isChecked) -> {
            AppPreferences.setUseTelecomUiEnabled(this, isChecked);
            String msg = isChecked
                    ? "Using Android System In-Call UI"
                    : "Using TailLine Custom Call Screen";
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        });

        btnOpenTelecomSettings.setOnClickListener(v -> {
            boolean opened = JioTelecomManager.openCallingAccountsSettings(this);
            if (!opened) {
                Toast.makeText(this, "Could not open Calling Accounts settings directly", Toast.LENGTH_SHORT).show();
            }
        });

        updateTelecomStatusText();

        // --- Refresh Credentials / Router Sync ---
        btnRefresh.setOnClickListener(v -> {
            Toast.makeText(this, "Re-discovering router & credentials...", Toast.LENGTH_SHORT).show();
            JioAccountStorage.clear(this);
            startSipService();
        });

        // --- Companion PIN Management ---
        btnNewPin.setOnClickListener(v -> {
            String newPin = authManager.regeneratePin();
            tvGatewayPin.setText("PIN: " + newPin);
            Toast.makeText(this, "New PIN: " + newPin, Toast.LENGTH_SHORT).show();
        });

        btnCopyPin.setOnClickListener(v -> {
            String pin = authManager.getPin();
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                ClipData clip = ClipData.newPlainText("Companion PIN", pin);
                cm.setPrimaryClip(clip);
                Toast.makeText(this, "PIN copied to clipboard", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void showTailscaleSetupDialog() {
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, 0);

        EditText etSubnets = new EditText(this);
        etSubnets.setHint("Home Subnets (e.g. 192.168.31.0/24,192.168.29.0/24)");
        etSubnets.setText(AppPreferences.getTailscaleSubnets(this));
        container.addView(etSubnets);

        EditText etHostname = new EditText(this);
        etHostname.setHint("Tailnet Device Name (e.g. tailline-android)");
        etHostname.setText(AppPreferences.getTailscaleHostname(this));
        container.addView(etHostname);

        new MaterialAlertDialogBuilder(this)
                .setTitle("Tailnet Settings")
                .setMessage("Sign in happens automatically in your browser when you turn the tunnel on.")
                .setView(container)
                .setPositiveButton("Save", (dialog, which) -> {
                    AppPreferences.setTailscaleSubnets(this, etSubnets.getText().toString());
                    AppPreferences.setTailscaleHostname(this, etHostname.getText().toString());
                    Toast.makeText(this, "Tailnet settings saved", Toast.LENGTH_SHORT).show();
                    if (TailLineVpnService.isRunning()) {
                        startTailLineVpn(true);
                    }
                })
                .setNeutralButton("Sign Out", (dialog, which) -> {
                    lastOpenedAuthUrl = "";
                    stopTailLineVpn(true);
                    Toast.makeText(this, "Signed out of Tailnet", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void openAuthUrl(String url) {
        try {
            Intent browser = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(browser);
        } catch (Exception e) {
            Log.w(TAG, "Could not open Tailscale login URL: " + e.getMessage());
            Toast.makeText(this, "Could not open browser for sign-in", Toast.LENGTH_SHORT).show();
        }
    }

    private void startServicesInOrder() {
        if (AppPreferences.isTailscaleEnabled(this)) {
            if (TailLineVpnService.isRunning()) {
                if (!TailLineVpnService.getCurrentIp().isEmpty()) {
                    startSipService();
                }
            } else {
                Intent vpnIntent = VpnService.prepare(this);
                if (vpnIntent != null) {
                    startActivityForResult(vpnIntent, REQUEST_VPN_PERMISSION);
                } else {
                    startTailLineVpn(false);
                }
            }
        } else {
            startSipService();
        }
    }

    private void startSipService() {
        try {
            Intent serviceIntent = new Intent(this, JioSipService.class);
            serviceIntent.setAction(JioSipService.ACTION_START);
            ContextCompat.startForegroundService(this, serviceIntent);
        } catch (Exception e) {
            Log.e(TAG, "Failed to start JioSipService: " + e.getMessage(), e);
        }
    }

    private void startTailLineVpn(boolean forceRestart) {
        lastOpenedAuthUrl = "";
        Intent intent = new Intent(this, TailLineVpnService.class);
        intent.setAction(TailLineVpnService.ACTION_START);
        intent.putExtra(TailLineVpnService.EXTRA_FORCE_RESTART, forceRestart);
        ContextCompat.startForegroundService(this, intent);
        setTailscaleSwitchSilently(true);
        tvTailscaleStatus.setText("Connecting to Tailnet...");
    }

    private void stopTailLineVpn(boolean logout) {
        lastOpenedAuthUrl = "";
        Intent intent = new Intent(this, TailLineVpnService.class);
        intent.setAction(logout ? TailLineVpnService.ACTION_LOGOUT : TailLineVpnService.ACTION_STOP);
        startService(intent);
        setTailscaleSwitchSilently(false);
        btnTailscaleSetup.setText("Tailnet Settings");
    }

    private void setTailscaleSwitchSilently(boolean checked) {
        updatingTailscaleSwitch = true;
        switchTailscale.setChecked(checked);
        updatingTailscaleSwitch = false;
    }

    private void syncTailscaleUi() {
        setTailscaleSwitchSilently(TailLineVpnService.isRunning());
        tvTailscaleStatus.setText(TailLineVpnService.getCurrentDetail());
        String pendingUrl = TailLineVpnService.getCurrentAuthUrl();
        btnTailscaleSetup.setText(
                (pendingUrl != null && !pendingUrl.isEmpty())
                        ? "Open Browser Sign-In"
                        : "Tailnet Settings"
        );
    }

    private void registerVpnStatusReceiver() {
        vpnStatusReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                boolean isRunning = intent.getBooleanExtra(TailLineVpnService.EXTRA_RUNNING, false);
                String detail = intent.getStringExtra(TailLineVpnService.EXTRA_DETAIL);
                String authUrl = intent.getStringExtra(TailLineVpnService.EXTRA_AUTH_URL);

                setTailscaleSwitchSilently(isRunning);
                if (detail != null && !detail.isEmpty()) {
                    tvTailscaleStatus.setText(detail);
                }

                String pendingUrl = TailLineVpnService.getCurrentAuthUrl();
                btnTailscaleSetup.setText(
                        (pendingUrl != null && !pendingUrl.isEmpty())
                                ? "Open Browser Sign-In"
                                : "Tailnet Settings"
                );

                if (authUrl != null && !authUrl.isEmpty() && !authUrl.equals(lastOpenedAuthUrl)) {
                    lastOpenedAuthUrl = authUrl;
                    openAuthUrl(authUrl);
                }
            }
        };
        IntentFilter filter = new IntentFilter(TailLineVpnService.ACTION_VPN_STATUS);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(vpnStatusReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(vpnStatusReceiver, filter);
        }
    }

    private void updateInterceptStatusText(boolean isEnabled) {
        if (isEnabled) {
            tvInterceptStatus.setText("Active: Calls placed in phone dialer will route via TailLine");
            tvInterceptStatus.setTextColor(ContextCompat.getColor(this, R.color.tl_status_online_fg));
        } else {
            tvInterceptStatus.setText("Disabled: Outgoing calls proceed through cellular SIM");
            tvInterceptStatus.setTextColor(ContextCompat.getColor(this, R.color.tl_status_connecting_fg));
        }
    }

    private void updateTelecomStatusText() {
        if (!JioTelecomManager.isSupported()) return;

        boolean isRegistered = JioTelecomManager.isPhoneAccountRegistered(this);
        boolean isEnabled = JioTelecomManager.isPhoneAccountEnabled(this);

        if (isEnabled) {
            tvTelecomStatus.setText("Status: TailLine Calling Account Active");
            tvTelecomStatus.setTextColor(ContextCompat.getColor(this, R.color.tl_status_online_fg));
        } else if (isRegistered) {
            tvTelecomStatus.setText("Status: Registered — tap above to enable in Settings");
            tvTelecomStatus.setTextColor(ContextCompat.getColor(this, R.color.tl_status_connecting_fg));
        } else {
            tvTelecomStatus.setText("Status: Not Registered with Android Telecom");
            tvTelecomStatus.setTextColor(ContextCompat.getColor(this, R.color.tl_status_offline_fg));
        }
    }

    private void updateAccountDisplay() {
        JioAccount account = JioAccountStorage.load(this);
        boolean isReg = sipManager != null && sipManager.isRegistered();

        if (account != null && account.isValid()) {
            String num = account.getMsisdn();
            if (num != null && num.length() == 10) {
                tvPhoneNumber.setText(num.substring(0, 3) + "-" + num.substring(3));
            } else {
                tvPhoneNumber.setText(num != null ? num : "Active Line");
            }
            tvRouterHost.setText("Router: " + account.getProxyHost());
            tvRealmInfo.setText("Realm: " + (account.getRealm() != null ? account.getRealm() : "ko.wln.ims.jio.com"));
        } else {
            tvPhoneNumber.setText("Searching Router...");
            tvRouterHost.setText("Router: Detecting...");
            tvRealmInfo.setText("Realm: Jio IMS");
        }

        if (isReg) {
            llStatusPill.setBackgroundResource(R.drawable.bg_tl_pill_green);
            ivStatusDot.setImageResource(R.drawable.ic_dot_green);
            tvStatusPill.setText("ONLINE");
            tvStatusPill.setTextColor(ContextCompat.getColor(this, R.color.tl_status_online_fg));
            tvStatusDesc.setText("Status: Registered (Ready for Calls)");
            tvStatusDesc.setTextColor(ContextCompat.getColor(this, R.color.tl_status_online_fg));
        } else {
            llStatusPill.setBackgroundResource(R.drawable.bg_tl_pill_amber);
            ivStatusDot.setImageResource(R.drawable.ic_dot_amber);
            tvStatusPill.setText("CONNECTING");
            tvStatusPill.setTextColor(ContextCompat.getColor(this, R.color.tl_status_connecting_fg));
            tvStatusDesc.setText("Status: Connecting to router...");
            tvStatusDesc.setTextColor(ContextCompat.getColor(this, R.color.tl_status_connecting_fg));
        }

        if (authManager != null) {
            String ip = (sipManager != null) ? sipManager.getLocalWifiIpAddress() : "";
            if (ip == null || ip.isEmpty()) {
                ip = TailLineVpnService.getCurrentIp().isEmpty()
                        ? "192.168.31.X"
                        : TailLineVpnService.getCurrentIp();
            }
            tvGatewayInfo.setText("Companion Gateway: " + ip + ":8088");
            tvGatewayPin.setText("PIN: " + authManager.getPin());
            tvDiagIp.setText("Local IP: " + ip);
        }

        if (account != null && account.getVirtualMac() != null && !account.getVirtualMac().isEmpty()) {
            tvDiagMac.setText("MAC: " + account.getVirtualMac().toUpperCase());
        }
        tvDiagAndroid.setText("OS: Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");

        if (JioTelecomManager.isSupported()) {
            updateTelecomStatusText();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateAccountDisplay();
        syncTailscaleUi();
    }

    @Override
    public void onRegistrationProgress() {
        runOnUiThread(() -> {
            llStatusPill.setBackgroundResource(R.drawable.bg_tl_pill_amber);
            ivStatusDot.setImageResource(R.drawable.ic_dot_amber);
            tvStatusPill.setText("CONNECTING");
            tvStatusPill.setTextColor(ContextCompat.getColor(this, R.color.tl_status_connecting_fg));
            tvStatusDesc.setText("Status: Connecting to router...");
            tvStatusDesc.setTextColor(ContextCompat.getColor(this, R.color.tl_status_connecting_fg));
        });
    }

    @Override
    public void onRegistered() {
        runOnUiThread(this::updateAccountDisplay);
    }

    @Override
    public void onRegistrationFailed(int statusCode, String reason) {
        runOnUiThread(() -> {
            llStatusPill.setBackgroundResource(R.drawable.bg_tl_pill_red);
            ivStatusDot.setImageResource(R.drawable.ic_dot_red);
            tvStatusPill.setText("OFFLINE");
            tvStatusPill.setTextColor(ContextCompat.getColor(this, R.color.tl_status_offline_fg));
            tvStatusDesc.setText("Status: Registration Failed (" + statusCode + ")");
            tvStatusDesc.setTextColor(ContextCompat.getColor(this, R.color.tl_status_offline_fg));
        });
    }

    @Override
    public void onUnregistered() {
        runOnUiThread(() -> {
            llStatusPill.setBackgroundResource(R.drawable.bg_tl_pill_red);
            ivStatusDot.setImageResource(R.drawable.ic_dot_red);
            tvStatusPill.setText("DISCONNECTED");
            tvStatusPill.setTextColor(ContextCompat.getColor(this, R.color.tl_status_offline_fg));
            tvStatusDesc.setText("Status: Disconnected");
            tvStatusDesc.setTextColor(ContextCompat.getColor(this, R.color.tl_status_offline_fg));
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (vpnStatusReceiver != null) {
            try {
                unregisterReceiver(vpnStatusReceiver);
            } catch (Exception ignored) {}
        }
        if (sipManager != null) {
            sipManager.removeRegistrationListener(this);
        }
    }
}
