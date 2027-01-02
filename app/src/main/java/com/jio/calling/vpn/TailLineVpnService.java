package com.jio.calling.vpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.jio.calling.service.JioSipService;
import com.jio.calling.ui.MainActivity;
import com.jio.calling.util.AppPreferences;

import java.io.File;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import tailline.Engine;
import tailline.StateCallback;
import tailline.Tailline;

/**
 * Scoped TailLine-only Android VpnService backed by embedded Go Tailscale (tsnet).
 * Uses browser sign-in and routes only TailLine's own traffic for 100.64.0.0/10 and home subnets.
 */
public class TailLineVpnService extends VpnService implements StateCallback {
    private static final String TAG = "TailLineVpnService";
    private static final int NOTIFICATION_ID = 1002;
    private static final String CHANNEL_ID = "tailline_vpn_tunnel";

    public static final String ACTION_START = "com.anayat.tailline.vpn.START";
    public static final String ACTION_STOP = "com.anayat.tailline.vpn.STOP";
    public static final String ACTION_LOGOUT = "com.anayat.tailline.vpn.LOGOUT";
    public static final String EXTRA_FORCE_RESTART = "extra_force_restart";

    public static final String ACTION_VPN_STATUS = "com.anayat.tailline.vpn.STATUS";
    public static final String EXTRA_RUNNING = "extra_running";
    public static final String EXTRA_STATE = "extra_state";
    public static final String EXTRA_DETAIL = "extra_detail";
    public static final String EXTRA_IP = "extra_ip";
    public static final String EXTRA_AUTH_URL = "extra_auth_url";

    private static volatile boolean running = false;
    private static volatile String currentState = "Stopped";
    private static volatile String currentDetail = "Scoped TailLine-only VPN • Routes 192.168.31.0/24";
    private static volatile String currentIp = "";
    private static volatile String currentAuthUrl = "";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private Engine engine;

    public static boolean isRunning() {
        return running;
    }

    public static String getCurrentState() {
        return currentState;
    }

    public static String getCurrentDetail() {
        return currentDetail;
    }

    public static String getCurrentIp() {
        return currentIp;
    }

    public static String getCurrentAuthUrl() {
        return currentAuthUrl;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;

        if (ACTION_STOP.equals(action)) {
            stopTunnel(false, null);
            return START_NOT_STICKY;
        } else if (ACTION_LOGOUT.equals(action)) {
            stopTunnel(true, null);
            return START_NOT_STICKY;
        }

        boolean forceRestart = intent != null && intent.getBooleanExtra(EXTRA_FORCE_RESTART, false);
        if (running && engine != null && !forceRestart) {
            Log.i(TAG, "Tailscale tunnel already active; keeping existing session");
            if (!currentIp.isEmpty()) {
                notifySipService();
            }
            return START_STICKY;
        }

        startForegroundTunnel("Connecting Tailscale tunnel...");
        startTunnel();
        return START_STICKY;
    }

    private String collectAndroidInterfaces() {
        StringBuilder sb = new StringBuilder();
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            int fallbackIdx = 1;
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp()) continue;
                List<InterfaceAddress> addrs = ni.getInterfaceAddresses();
                if (addrs == null || addrs.isEmpty()) continue;

                StringBuilder addrSb = new StringBuilder();
                for (InterfaceAddress ia : addrs) {
                    InetAddress addr = ia.getAddress();
                    if (addr == null) continue;
                    String ip = addr.getHostAddress();
                    if (ip == null) continue;
                    int pct = ip.indexOf('%');
                    if (pct > 0) ip = ip.substring(0, pct);
                    if (addrSb.length() > 0) addrSb.append(",");
                    addrSb.append(ip).append("/").append(ia.getNetworkPrefixLength());
                }
                if (addrSb.length() == 0) continue;

                int flags = 1;
                if (ni.isLoopback()) flags |= 2;
                if (ni.isPointToPoint()) flags |= 4;
                if (ni.supportsMulticast()) flags |= 8;

                int mtu = ni.getMTU() > 0 ? ni.getMTU() : 1500;
                int ifIdx = ni.getIndex() > 0 ? ni.getIndex() : fallbackIdx;
                fallbackIdx++;

                if (sb.length() > 0) sb.append(";");
                sb.append(ni.getName()).append("|")
                        .append(ifIdx).append("|")
                        .append(mtu).append("|")
                        .append(flags).append("|")
                        .append(addrSb);
            }
        } catch (Exception e) {
            Log.w(TAG, "collectAndroidInterfaces warning: " + e.getMessage());
        }
        return sb.toString();
    }

    private void startTunnel() {
        executor.execute(() -> {
            try {
                running = true;
                currentAuthUrl = "";
                AppPreferences.setTailscaleEnabled(this, true);
                broadcastStatus("Starting", "Booting embedded Tailscale...", "", "");

                File stateDir = new File(getFilesDir(), "tailscale-state");
                if (!stateDir.exists()) {
                    stateDir.mkdirs();
                }

                String hostname = AppPreferences.getTailscaleHostname(this);

                if (engine != null) {
                    engine.stop();
                }
                engine = Tailline.newEngine(this);
                engine.setInterfaces(collectAndroidInterfaces());
                engine.start(stateDir.getAbsolutePath(), hostname);
            } catch (Exception e) {
                Log.e(TAG, "Failed to start Tailscale engine", e);
                stopTunnel(false, "Error: " + e.getMessage());
            }
        });
    }

    private void stopTunnel(boolean logout, String customStatus) {
        executor.execute(() -> {
            try {
                if (engine != null) {
                    if (logout) {
                        engine.logout();
                        deleteRecursive(new File(getFilesDir(), "tailscale-state"));
                    } else {
                        engine.stop();
                    }
                    engine = null;
                }
            } catch (Exception e) {
                Log.w(TAG, "Error stopping Tailscale engine: " + e.getMessage());
            }

            running = false;
            currentIp = "";
            currentAuthUrl = "";
            AppPreferences.setTailscaleEnabled(this, false);

            String detail;
            String state;
            if (customStatus != null && !customStatus.isEmpty()) {
                state = "Error";
                detail = customStatus;
            } else {
                state = "Stopped";
                detail = logout ? "Logged out of Tailnet" : "Scoped TailLine-only VPN • Disconnected";
            }

            broadcastStatus(state, detail, "", "");
            notifySipService();
            stopForeground(true);
            stopSelf();
        });
    }

    @Override
    public void onStateChanged(String state, String detail) {
        String msg = (detail != null && !detail.isEmpty()) ? detail : ("Tailscale: " + state);
        Log.i(TAG, "Tailscale state: " + state + " (" + msg + ")");
        updateNotification(msg);
        broadcastStatus(state, msg, currentIp, "");
    }

    @Override
    public void onAuthUrl(String url) {
        Log.i(TAG, "Tailscale login URL received");
        currentAuthUrl = url != null ? url : "";
        updateNotification("Sign in required — open TailLine to authenticate");
        broadcastStatus("NeedsLogin", "Sign in via browser to connect", "", currentAuthUrl);
    }

    @Override
    public void onConnected(String ip) {
        Log.i(TAG, "Tailscale node connected with IP: " + ip);
        executor.execute(() -> {
            try {
                Builder builder = new Builder();
                builder.setSession("TailLine Tunnel");
                builder.setMtu(1280);
                builder.addAddress(ip, 32);
                builder.addRoute("100.64.0.0", 10);

                String subnetsRaw = AppPreferences.getTailscaleSubnets(this);
                for (String entry : subnetsRaw.split(",")) {
                    String cidr = entry.trim();
                    if (cidr.contains("/")) {
                        String[] parts = cidr.split("/");
                        if (parts.length == 2) {
                            try {
                                builder.addRoute(parts[0].trim(), Integer.parseInt(parts[1].trim()));
                            } catch (Exception routeErr) {
                                Log.w(TAG, "Skipping invalid subnet route: " + cidr);
                            }
                        }
                    }
                }

                try {
                    builder.addAllowedApplication(getPackageName());
                } catch (Exception appErr) {
                    Log.w(TAG, "addAllowedApplication failed: " + appErr.getMessage());
                }

                ParcelFileDescriptor pfd = builder.establish();
                if (pfd == null) {
                    stopTunnel(false, "VPN blocked: disconnect other VPN apps first");
                    return;
                }

                if (engine == null) {
                    pfd.close();
                    return;
                }

                int tunFd = pfd.detachFd();
                engine.attachTun(tunFd);

                currentIp = ip;
                currentAuthUrl = "";
                String detail = "Connected (" + ip + ") • " + subnetsRaw;
                updateNotification(detail);
                broadcastStatus("Connected", detail, ip, "");
                notifySipService();
            } catch (Exception e) {
                Log.e(TAG, "Failed to establish scoped TUN", e);
                stopTunnel(false, "TUN error: " + e.getMessage());
            }
        });
    }

    @Override
    public void onError(String message) {
        Log.e(TAG, "Tailscale error: " + message);
        updateNotification("Tunnel error: " + message);
        broadcastStatus("Error", message, currentIp, "");
    }

    private void notifySipService() {
        try {
            Intent sipIntent = new Intent(this, JioSipService.class);
            sipIntent.setAction(JioSipService.ACTION_TUNNEL_STATE_CHANGED);
            ContextCompat.startForegroundService(this, sipIntent);
        } catch (Exception e) {
            Log.w(TAG, "Could not notify JioSipService: " + e.getMessage());
        }
    }

    private void broadcastStatus(String state, String detail, String ip, String authUrl) {
        currentState = state;
        currentDetail = detail;
        Intent intent = new Intent(ACTION_VPN_STATUS);
        intent.setPackage(getPackageName());
        intent.putExtra(EXTRA_RUNNING, running);
        intent.putExtra(EXTRA_STATE, state);
        intent.putExtra(EXTRA_DETAIL, detail);
        intent.putExtra(EXTRA_IP, ip != null ? ip : "");
        intent.putExtra(EXTRA_AUTH_URL, authUrl != null ? authUrl : "");
        sendBroadcast(intent);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "TailLine Remote Tunnel",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Keeps TailLine's scoped Tailscale tunnel active outside home Wi-Fi");
            channel.setShowBadge(false);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildNotification(String text) {
        Intent intent = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("TailLine Remote Tunnel")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_vp_phone_call)
                .setContentIntent(pi)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
    }

    private void startForegroundTunnel(String text) {
        Notification notification = buildNotification(text);
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
                return;
            } catch (Exception e) {
                Log.w(TAG, "specialUse FGS fallback: " + e.getMessage());
            }
        }
        startForeground(NOTIFICATION_ID, notification);
    }

    private void updateNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIFICATION_ID, buildNotification(text));
        }
    }

    private void deleteRecursive(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        file.delete();
    }

    @Override
    public void onRevoke() {
        Log.w(TAG, "VPN permission revoked by system/user");
        stopTunnel(false, "VPN permission revoked");
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        if (engine != null) {
            try {
                engine.stop();
            } catch (Exception ignored) {}
            engine = null;
        }
        running = false;
        executor.shutdownNow();
        super.onDestroy();
    }
}
