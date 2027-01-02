package com.jio.calling.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.util.Log;

import androidx.core.content.ContextCompat;

import com.jio.calling.service.JioSipService;
import com.jio.calling.util.AppPreferences;
import com.jio.calling.vpn.TailLineVpnService;

/**
 * Starts Tailscale first on device boot when enabled; otherwise starts JioSipService directly.
 */
public class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "BootReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }

        boolean tsEnabled = AppPreferences.isTailscaleEnabled(context);
        boolean vpnPrepared = (VpnService.prepare(context) == null);

        if (tsEnabled && vpnPrepared) {
            Log.i(TAG, "Boot completed: starting TailLineVpnService first (JioSipService will follow on connect)");
            try {
                Intent vpnIntent = new Intent(context, TailLineVpnService.class);
                vpnIntent.setAction(TailLineVpnService.ACTION_START);
                ContextCompat.startForegroundService(context, vpnIntent);
                return;
            } catch (Exception e) {
                Log.w(TAG, "Could not start TailLineVpnService on boot (check Unrestricted battery / Always-on VPN): " + e.getMessage());
            }
        }

        Log.i(TAG, "Boot completed: starting JioSipService directly");
        try {
            Intent sipIntent = new Intent(context, JioSipService.class);
            sipIntent.setAction(JioSipService.ACTION_START);
            ContextCompat.startForegroundService(context, sipIntent);
        } catch (Exception e) {
            Log.w(TAG, "Could not start JioSipService on boot: " + e.getMessage());
        }
    }
}
