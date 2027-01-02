package com.jio.calling.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

/**
 * Manages user configurations and toggles for TailLine.
 */
public class AppPreferences {
    private static final String PREF_NAME = "jio_calling_config";

    private static final String KEY_INTERCEPT_CALLS = "intercept_outgoing_calls";
    private static final String KEY_TELECOM_ENABLED = "telecom_account_enabled";
    private static final String KEY_USE_TELECOM_UI = "use_telecom_system_ui";
    private static final String KEY_EXCLUDE_EMERGENCY = "exclude_emergency_numbers";
    private static final String KEY_TARGET_WIFI_SSID = "target_wifi_ssid";

    // Embedded Tailscale preferences
    private static final String KEY_TS_AUTH_KEY = "tailscale_auth_key";
    private static final String KEY_TS_SUBNETS = "tailscale_subnets";
    private static final String KEY_TS_HOSTNAME = "tailscale_hostname";
    private static final String KEY_TS_ENABLED = "tailscale_enabled";

    private static SharedPreferences getPrefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static boolean isCallInterceptionEnabled(Context context) {
        boolean defaultIntercept = Build.VERSION.SDK_INT < Build.VERSION_CODES.M;
        return getPrefs(context).getBoolean(KEY_INTERCEPT_CALLS, defaultIntercept);
    }

    public static void setCallInterceptionEnabled(Context context, boolean enabled) {
        getPrefs(context).edit().putBoolean(KEY_INTERCEPT_CALLS, enabled).apply();
    }

    public static boolean isTelecomEnabled(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return false;
        }
        return getPrefs(context).getBoolean(KEY_TELECOM_ENABLED, true);
    }

    public static void setTelecomEnabled(Context context, boolean enabled) {
        getPrefs(context).edit().putBoolean(KEY_TELECOM_ENABLED, enabled).apply();
    }

    public static boolean isUseTelecomUiEnabled(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return false;
        }
        return getPrefs(context).getBoolean(KEY_USE_TELECOM_UI, true);
    }

    public static void setUseTelecomUiEnabled(Context context, boolean enabled) {
        getPrefs(context).edit().putBoolean(KEY_USE_TELECOM_UI, enabled).apply();
    }

    public static boolean isEmergencyExclusionEnabled(Context context) {
        return getPrefs(context).getBoolean(KEY_EXCLUDE_EMERGENCY, true);
    }

    public static void setEmergencyExclusionEnabled(Context context, boolean enabled) {
        getPrefs(context).edit().putBoolean(KEY_EXCLUDE_EMERGENCY, enabled).apply();
    }

    public static String getTargetWifiSsid(Context context) {
        return getPrefs(context).getString(KEY_TARGET_WIFI_SSID, "");
    }

    public static void setTargetWifiSsid(Context context, String ssid) {
        getPrefs(context).edit().putString(KEY_TARGET_WIFI_SSID, ssid != null ? ssid : "").apply();
    }

    public static String getTailscaleAuthKey(Context context) {
        return getPrefs(context).getString(KEY_TS_AUTH_KEY, "");
    }

    public static void setTailscaleAuthKey(Context context, String key) {
        getPrefs(context).edit().putString(KEY_TS_AUTH_KEY, key != null ? key.trim() : "").apply();
    }

    public static String getTailscaleSubnets(Context context) {
        return getPrefs(context).getString(KEY_TS_SUBNETS, "192.168.31.0/24,192.168.29.0/24");
    }

    public static void setTailscaleSubnets(Context context, String subnets) {
        String val = (subnets != null && !subnets.trim().isEmpty())
                ? subnets.trim()
                : "192.168.31.0/24,192.168.29.0/24";
        getPrefs(context).edit().putString(KEY_TS_SUBNETS, val).apply();
    }

    public static String getTailscaleHostname(Context context) {
        return getPrefs(context).getString(KEY_TS_HOSTNAME, "tailline-android");
    }

    public static void setTailscaleHostname(Context context, String hostname) {
        String val = (hostname != null && !hostname.trim().isEmpty())
                ? hostname.trim()
                : "tailline-android";
        getPrefs(context).edit().putString(KEY_TS_HOSTNAME, val).apply();
    }

    public static boolean isTailscaleEnabled(Context context) {
        return getPrefs(context).getBoolean(KEY_TS_ENABLED, false);
    }

    public static void setTailscaleEnabled(Context context, boolean enabled) {
        getPrefs(context).edit().putBoolean(KEY_TS_ENABLED, enabled).apply();
    }
}
