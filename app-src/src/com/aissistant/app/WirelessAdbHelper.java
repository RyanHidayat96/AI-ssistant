package com.aissistant.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import com.aissistant.app.runtime.WirelessAdbParsing;
import com.aissistant.core.NativeCore;
import java.io.File;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * Coordinates on-device ADB Wireless Debugging discovery (NsdManager mDNS),
 * inline-reply notification pairing (RemoteInput), and self-granting
 * WRITE_SECURE_SETTINGS via Rust's TLS ADB implementation.
 */
public final class WirelessAdbHelper {

    public static final String ACTION_INLINE_PAIR = "com.aissistant.app.action.WADB_INLINE_PAIR";
    public static final String ACTION_RETRY_GRANT = "com.aissistant.app.action.WADB_RETRY_GRANT";
    public static final String ACTION_STOP = "com.aissistant.app.action.WADB_STOP";
    public static final String KEY_PAIR_INPUT = "wadb_pair_input";

    private static final String CHANNEL_ID = "wireless_adb";
    private static final int NOTIFICATION_ID = 42;
    private static final String KEY_DIR_NAME = "wadb_keys";

    public static final class State {
        public final boolean supported;
        public final boolean discovering;
        public final boolean busy;
        public final int pairingPort;
        public final String pairingHost;
        public final int connectPort;
        public final String connectHost;
        public final boolean notificationsAllowed;
        public final boolean permissionGranted;
        public final WirelessAdbParsing.GrantOutcome lastOutcome;
        public final String statusDetail;

        State(
                boolean supported,
                boolean discovering,
                boolean busy,
                int pairingPort,
                String pairingHost,
                int connectPort,
                String connectHost,
                boolean notificationsAllowed,
                boolean permissionGranted,
                WirelessAdbParsing.GrantOutcome lastOutcome,
                String statusDetail) {
            this.supported = supported;
            this.discovering = discovering;
            this.busy = busy;
            this.pairingPort = pairingPort;
            this.pairingHost = pairingHost;
            this.connectPort = connectPort;
            this.connectHost = connectHost;
            this.notificationsAllowed = notificationsAllowed;
            this.permissionGranted = permissionGranted;
            this.lastOutcome = lastOutcome;
            this.statusDetail = statusDetail;
        }
    }

    public interface Listener {
        void onWirelessAdbStateChanged(State state);
    }

    private static final WirelessAdbHelper INSTANCE = new WirelessAdbHelper();

    public static WirelessAdbHelper get() {
        return INSTANCE;
    }

    private final Object lock = new Object();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService callbackExecutor = Executors.newCachedThreadPool();
    private final CopyOnWriteArraySet<Listener> listeners = new CopyOnWriteArraySet<>();

    private Context appContext;
    private NsdManager nsdManager;
    private WifiManager.MulticastLock multicastLock;
    private NsdManager.DiscoveryListener pairingDiscovery;
    private NsdManager.DiscoveryListener connectDiscovery;
    private Object api34Helper; // Api34NsdBridge when SDK >= 34

    private final List<NsdServiceInfo> resolveQueue = new ArrayList<>();
    private boolean resolvingLegacy;

    private boolean discovering;
    private boolean busy;
    private boolean sessionNotificationActive;
    private int pairingPort = -1;
    private String pairingHost = "";
    private String activePairingServiceName = "";
    private final List<InetAddress> pairingAddrs = new ArrayList<>();
    private int connectPort = -1;
    private String connectHost = "";
    private String activeConnectServiceName = "";
    private final List<InetAddress> connectAddrs = new ArrayList<>();
    private WirelessAdbParsing.GrantOutcome lastOutcome;
    private String statusDetail = "";

    private WirelessAdbHelper() {}

    public static boolean isSupported() {
        return Build.VERSION.SDK_INT >= 30;
    }

    public void addListener(Listener l) {
        if (l != null) listeners.add(l);
    }

    public void removeListener(Listener l) {
        if (l != null) listeners.remove(l);
    }

    public State snapshot(Context ctx) {
        Context c = ctx != null ? ctx.getApplicationContext() : appContext;
        boolean notifOk = c != null && canPostNotifications(c);
        boolean permOk = c != null && AgentA11y.hasWriteSecureSettings(c);
        synchronized (lock) {
            return new State(
                    isSupported(),
                    discovering,
                    busy,
                    pairingPort,
                    pairingHost,
                    connectPort,
                    connectHost,
                    notifOk,
                    permOk,
                    lastOutcome,
                    statusDetail);
        }
    }

    public static boolean canPostNotifications(Context ctx) {
        if (ctx == null) return false;
        if (Build.VERSION.SDK_INT >= 33) {
            if (ctx.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 24 && !nm.areNotificationsEnabled()) {
            return false;
        }
        return true;
    }

    public static String adbGrantPcCommand(Context ctx) {
        String pkg = ctx != null ? ctx.getPackageName() : "com.aissistant.app";
        return "adb shell pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS";
    }

    public void startDiscovery(Context ctx, boolean postGuideNotification) {
        if (ctx == null || !isSupported()) return;
        final Context app = ctx.getApplicationContext();
        synchronized (lock) {
            appContext = app;
            sessionNotificationActive = sessionNotificationActive || postGuideNotification;
            if (lastOutcome == WirelessAdbParsing.GrantOutcome.GRANTED
                    && !AgentA11y.hasWriteSecureSettings(app)) {
                lastOutcome = null;
                statusDetail = "";
            }
            if (!discovering) {
                discovering = true;
                acquireMulticastLock(app);
                startNsdListeners(app);
            }
        }
        executor.execute(new Runnable() {
            @Override
            public void run() {
                ensureKeyDirReady(app);
            }
        });
        if (postGuideNotification) {
            postPairingNotification(app, false, null);
        }
        notifyListeners(app);
    }

    public void stopDiscovery(Context ctx, boolean cancelNotification) {
        Context app = ctx != null ? ctx.getApplicationContext() : appContext;
        synchronized (lock) {
            discovering = false;
            sessionNotificationActive = false;
            stopNsdListenersLocked();
            releaseMulticastLockLocked();
            resolveQueue.clear();
            resolvingLegacy = false;
        }
        if (cancelNotification && app != null) {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIFICATION_ID);
        }
        if (app != null) notifyListeners(app);
    }

    /** Called by MainActivity/dialog when user enters manual or auto-detected values in-app. */
    public void pairAndGrantAsync(
            final Context ctx,
            final String manualHost,
            final int pairPort,
            final String pairCode,
            final int manualConnectPort) {
        if (ctx == null || !isSupported()) return;
        final Context app = ctx.getApplicationContext();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                runPairAndGrant(app, manualHost, pairPort, pairCode, manualConnectPort, false);
            }
        });
    }

    /** Called when user says device is already paired and wants to run pm grant immediately. */
    public void grantOnlyAsync(
            final Context ctx,
            final String manualHost,
            final int manualConnectPort) {
        if (ctx == null || !isSupported()) return;
        final Context app = ctx.getApplicationContext();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                runGrantOnly(app, manualHost, manualConnectPort, false);
            }
        });
    }

    /** Called from WirelessAdbReceiver via goAsync(). */
    void handleNotificationIntent(
            final Context ctx,
            final Intent intent,
            final android.content.BroadcastReceiver.PendingResult pendingResult) {
        final Context app = ctx.getApplicationContext();
        final String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            stopDiscovery(app, true);
            if (pendingResult != null) pendingResult.finish();
            return;
        }
        if (ACTION_RETRY_GRANT.equals(action)) {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        int port;
                        synchronized (lock) {
                            appContext = app;
                            sessionNotificationActive = true;
                            port = connectPort;
                        }
                        if (port <= 0) {
                            startDiscovery(app, false);
                            port = waitForConnectPort(3500);
                        }
                        runGrantOnly(app, "", port, true);
                    } finally {
                        if (pendingResult != null) pendingResult.finish();
                    }
                }
            });
            return;
        }
        if (ACTION_INLINE_PAIR.equals(action)) {
            final android.os.Bundle remote = RemoteInput.getResultsFromIntent(intent);
            final CharSequence rawChars = remote != null ? remote.getCharSequence(KEY_PAIR_INPUT) : null;
            final String rawText = rawChars != null ? rawChars.toString() : "";
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        int discoveredPair;
                        synchronized (lock) {
                            appContext = app;
                            sessionNotificationActive = true;
                            discoveredPair = pairingPort;
                        }
                        WirelessAdbParsing.ReplyInput parsed =
                                WirelessAdbParsing.parseInlineReply(rawText, discoveredPair);
                        if (!parsed.valid) {
                            String msg = app.getString(R.string.wadb_err_need_port_and_code);
                            synchronized (lock) {
                                lastOutcome = WirelessAdbParsing.GrantOutcome.INVALID_INPUT;
                                statusDetail = msg;
                            }
                            postPairingNotification(app, true, msg);
                            notifyListeners(app);
                            return;
                        }
                        runPairAndGrant(app, "", parsed.port, parsed.code, -1, true);
                    } finally {
                        if (pendingResult != null) pendingResult.finish();
                    }
                }
            });
            return;
        }
        if (pendingResult != null) pendingResult.finish();
    }

    private void runPairAndGrant(
            Context app,
            String manualHost,
            int pairPort,
            String pairCode,
            int manualConnectPort,
            boolean fromNotification) {
        synchronized (lock) {
            busy = true;
            lastOutcome = null;
            statusDetail = app.getString(R.string.wadb_status_pairing);
        }
        if (fromNotification) {
            postWorkingNotification(app, app.getString(R.string.wadb_status_pairing));
        }
        notifyListeners(app);

        try {
            String keyDir = ensureKeyDirReady(app);
            List<InetAddress> pAddrs;
            synchronized (lock) {
                pAddrs = new ArrayList<>(pairingAddrs);
            }
            List<String> pairHosts = WirelessAdbParsing.buildHostCandidates(
                    manualHost, pAddrs, localInterfaceAddresses());
            String pairJson = NativeCore.callString(
                    "platform.wireless_adb",
                    "pair",
                    keyDir,
                    WirelessAdbParsing.toJsonArrayString(pairHosts),
                    pairPort,
                    pairCode);
            JSONObject pairObj = new JSONObject(pairJson);
            if (!pairObj.optBoolean("ok", false)) {
                String kind = pairObj.optString("error_kind", "");
                String err = pairObj.optString("error", "pairing failed");
                String msg = "wrong_code".equals(kind)
                        ? app.getString(R.string.wadb_err_wrong_code)
                        : app.getString(R.string.wadb_err_pair_failed, err);
                synchronized (lock) {
                    busy = false;
                    lastOutcome = WirelessAdbParsing.GrantOutcome.NOT_PAIRED;
                    statusDetail = msg;
                }
                if (fromNotification || sessionNotificationActive) {
                    postPairingNotification(app, true, msg);
                }
                notifyListeners(app);
                return;
            }

            // Paired! Determine connect port (manual override -> cached mDNS -> wait for NSD publish).
            int resolvedConnect = manualConnectPort > 0 ? manualConnectPort : currentConnectPort();
            if (resolvedConnect <= 0) {
                synchronized (lock) {
                    statusDetail = app.getString(R.string.wadb_status_waiting_connect);
                }
                if (fromNotification || sessionNotificationActive) {
                    postWorkingNotification(app, app.getString(R.string.wadb_status_waiting_connect));
                }
                notifyListeners(app);
                resolvedConnect = waitForConnectPort(4500);
            }
            if (resolvedConnect <= 0) {
                String msg = app.getString(R.string.wadb_paired_need_connect_port);
                synchronized (lock) {
                    busy = false;
                    lastOutcome = WirelessAdbParsing.GrantOutcome.CONNECT_FAILED;
                    statusDetail = msg;
                }
                if (fromNotification || sessionNotificationActive) {
                    postRetryNotification(app, app.getString(R.string.wadb_paired_need_connect_title), msg);
                }
                notifyListeners(app);
                return;
            }

            executeGrantStep(app, manualHost, resolvedConnect, fromNotification);
        } catch (Throwable t) {
            String msg = String.valueOf(t.getMessage() != null ? t.getMessage() : t);
            synchronized (lock) {
                busy = false;
                lastOutcome = WirelessAdbParsing.GrantOutcome.EXEC_FAILED;
                statusDetail = msg;
            }
            if (fromNotification || sessionNotificationActive) {
                postPairingNotification(app, true, msg);
            }
            notifyListeners(app);
        }
    }

    private void runGrantOnly(
            Context app, String manualHost, int manualConnectPort, boolean fromNotification) {
        synchronized (lock) {
            busy = true;
            lastOutcome = null;
            statusDetail = app.getString(R.string.wadb_status_granting);
        }
        if (fromNotification) {
            postWorkingNotification(app, app.getString(R.string.wadb_status_granting));
        }
        notifyListeners(app);

        try {
            int resolvedConnect = manualConnectPort > 0 ? manualConnectPort : currentConnectPort();
            if (resolvedConnect <= 0) {
                resolvedConnect = waitForConnectPort(3000);
            }
            if (resolvedConnect <= 0) {
                String msg = app.getString(R.string.wadb_err_need_connect_port);
                synchronized (lock) {
                    busy = false;
                    lastOutcome = WirelessAdbParsing.GrantOutcome.CONNECT_FAILED;
                    statusDetail = msg;
                }
                if (fromNotification || sessionNotificationActive) {
                    postPairingNotification(app, true, msg);
                }
                notifyListeners(app);
                return;
            }
            executeGrantStep(app, manualHost, resolvedConnect, fromNotification);
        } catch (Throwable t) {
            String msg = String.valueOf(t.getMessage() != null ? t.getMessage() : t);
            synchronized (lock) {
                busy = false;
                lastOutcome = WirelessAdbParsing.GrantOutcome.EXEC_FAILED;
                statusDetail = msg;
            }
            if (fromNotification || sessionNotificationActive) {
                postRetryNotification(app, app.getString(R.string.wadb_err_title), msg);
            }
            notifyListeners(app);
        }
    }

    private void executeGrantStep(
            Context app, String manualHost, int targetConnectPort, boolean fromNotification) {
        String keyDir = ensureKeyDirReady(app);
        List<InetAddress> cAddrs;
        synchronized (lock) {
            statusDetail = app.getString(R.string.wadb_status_granting);
            cAddrs = new ArrayList<>(connectAddrs);
        }
        notifyListeners(app);

        List<String> connectHosts = WirelessAdbParsing.buildHostCandidates(
                manualHost, cAddrs, localInterfaceAddresses());
        String cmd = WirelessAdbParsing.grantWriteSecureSettingsCommand(app.getPackageName());
        String execJson = NativeCore.callString(
                "platform.wireless_adb",
                "execTls",
                keyDir,
                WirelessAdbParsing.toJsonArrayString(connectHosts),
                targetConnectPort,
                cmd);
        boolean grantedNow = AgentA11y.hasWriteSecureSettings(app);
        WirelessAdbParsing.GrantDiagnosis diag =
                WirelessAdbParsing.diagnoseExecResult(execJson, grantedNow);

        if (diag.outcome == WirelessAdbParsing.GrantOutcome.GRANTED) {
            if (!AgentA11y.ready() && AgentA11y.isEnabledInSettings(app)) {
                AgentA11y.tryAutoRebind(app, true);
            }
            String okMsg = app.getString(R.string.wadb_grant_success_desc);
            synchronized (lock) {
                busy = false;
                lastOutcome = WirelessAdbParsing.GrantOutcome.GRANTED;
                statusDetail = okMsg;
                discovering = false;
                sessionNotificationActive = false;
                stopNsdListenersLocked();
                releaseMulticastLockLocked();
            }
            if (fromNotification || canPostNotifications(app)) {
                postSuccessNotification(app, okMsg);
            }
            notifyListeners(app);
            return;
        }

        String userMsg;
        if (diag.outcome == WirelessAdbParsing.GrantOutcome.OEM_SECURITY_BLOCKED) {
            userMsg = app.getString(R.string.wadb_err_oem_security);
        } else if (diag.outcome == WirelessAdbParsing.GrantOutcome.NOT_PAIRED) {
            userMsg = app.getString(R.string.wadb_err_not_paired);
        } else if (diag.outcome == WirelessAdbParsing.GrantOutcome.CONNECT_FAILED) {
            userMsg = app.getString(R.string.wadb_err_connect_failed, diag.detail);
        } else {
            userMsg = app.getString(R.string.wadb_err_grant_failed, diag.detail);
        }

        synchronized (lock) {
            busy = false;
            lastOutcome = diag.outcome;
            statusDetail = userMsg;
        }
        if (fromNotification || sessionNotificationActive) {
            if (diag.outcome == WirelessAdbParsing.GrantOutcome.OEM_SECURITY_BLOCKED
                    || diag.outcome == WirelessAdbParsing.GrantOutcome.CONNECT_FAILED) {
                postRetryNotification(app, app.getString(R.string.wadb_retry_notif_title), userMsg);
            } else {
                postPairingNotification(app, true, userMsg);
            }
        }
        notifyListeners(app);
    }

    private int currentConnectPort() {
        synchronized (lock) {
            return connectPort;
        }
    }

    private int waitForConnectPort(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (lock) {
            while (connectPort <= 0) {
                long rem = deadline - System.currentTimeMillis();
                if (rem <= 0) break;
                try {
                    lock.wait(Math.min(rem, 400L));
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return connectPort;
        }
    }

    private String ensureKeyDirReady(Context app) {
        File dir = new File(app.getFilesDir(), KEY_DIR_NAME);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        String path = dir.getAbsolutePath();
        try {
            NativeCore.callString("platform.wireless_adb", "ensureKey", path);
        } catch (Throwable ignored) { }
        return path;
    }

    private void acquireMulticastLock(Context app) {
        try {
            if (multicastLock == null) {
                WifiManager wm = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    multicastLock = wm.createMulticastLock("aissistant_wadb_mdns");
                    multicastLock.setReferenceCounted(false);
                }
            }
            if (multicastLock != null && !multicastLock.isHeld()) {
                multicastLock.acquire();
            }
        } catch (Throwable ignored) { }
    }

    private void releaseMulticastLockLocked() {
        try {
            if (multicastLock != null && multicastLock.isHeld()) {
                multicastLock.release();
            }
        } catch (Throwable ignored) { }
    }

    private void startNsdListeners(Context app) {
        try {
            nsdManager = (NsdManager) app.getSystemService(Context.NSD_SERVICE);
            if (nsdManager == null) return;
            if (Build.VERSION.SDK_INT >= 34 && api34Helper == null) {
                api34Helper = new Api34NsdBridge(nsdManager);
            }
            pairingDiscovery = createDiscoveryListener(true);
            connectDiscovery = createDiscoveryListener(false);
            nsdManager.discoverServices(
                    WirelessAdbParsing.PAIRING_SERVICE_TYPE,
                    NsdManager.PROTOCOL_DNS_SD,
                    pairingDiscovery);
            nsdManager.discoverServices(
                    WirelessAdbParsing.CONNECT_SERVICE_TYPE,
                    NsdManager.PROTOCOL_DNS_SD,
                    connectDiscovery);
        } catch (Throwable t) {
            android.util.Log.w("AIssistant", "WADB NSD start failed: " + t);
        }
    }

    private void stopNsdListenersLocked() {
        if (nsdManager != null) {
            if (pairingDiscovery != null) {
                try { nsdManager.stopServiceDiscovery(pairingDiscovery); } catch (Throwable ignored) { }
                pairingDiscovery = null;
            }
            if (connectDiscovery != null) {
                try { nsdManager.stopServiceDiscovery(connectDiscovery); } catch (Throwable ignored) { }
                connectDiscovery = null;
            }
            if (Build.VERSION.SDK_INT >= 34 && api34Helper instanceof Api34NsdBridge) {
                ((Api34NsdBridge) api34Helper).unregisterAll();
            }
        }
    }

    private NsdManager.DiscoveryListener createDiscoveryListener(final boolean isPairing) {
        return new NsdManager.DiscoveryListener() {
            @Override
            public void onDiscoveryStarted(String regType) {}

            @Override
            public void onServiceFound(NsdServiceInfo service) {
                if (service == null) return;
                if (Build.VERSION.SDK_INT >= 34 && api34Helper instanceof Api34NsdBridge) {
                    ((Api34NsdBridge) api34Helper).register(service, isPairing);
                } else {
                    enqueueLegacyResolve(service, isPairing);
                }
            }

            @Override
            public void onServiceLost(NsdServiceInfo service) {
                if (service == null) return;
                if (Build.VERSION.SDK_INT >= 34 && api34Helper instanceof Api34NsdBridge) {
                    ((Api34NsdBridge) api34Helper).unregisterByName(isPairing, service.getServiceName());
                }
                clearLostService(service.getServiceName(), isPairing);
            }

            @Override
            public void onDiscoveryStopped(String serviceType) {}

            @Override
            public void onStartDiscoveryFailed(String serviceType, int errorCode) {}

            @Override
            public void onStopDiscoveryFailed(String serviceType, int errorCode) {}
        };
    }

    private void enqueueLegacyResolve(NsdServiceInfo service, final boolean isPairing) {
        NsdServiceInfo tagged = new NsdServiceInfo();
        tagged.setServiceName(service.getServiceName());
        tagged.setServiceType(isPairing ? WirelessAdbParsing.PAIRING_SERVICE_TYPE : WirelessAdbParsing.CONNECT_SERVICE_TYPE);
        synchronized (lock) {
            if (!discovering) return;
            resolveQueue.add(tagged);
            if (!resolvingLegacy) {
                pumpLegacyResolveLocked();
            }
        }
    }

    private void pumpLegacyResolveLocked() {
        if (!discovering || nsdManager == null || resolveQueue.isEmpty()) {
            resolvingLegacy = false;
            return;
        }
        resolvingLegacy = true;
        NsdServiceInfo next = resolveQueue.remove(0);
        final boolean isPairing = WirelessAdbParsing.PAIRING_SERVICE_TYPE.equals(next.getServiceType());
        NsdServiceInfo req = new NsdServiceInfo();
        req.setServiceName(next.getServiceName());
        req.setServiceType(next.getServiceType());
        try {
            nsdManager.resolveService(req, new NsdManager.ResolveListener() {
                @Override
                public void onResolveFailed(NsdServiceInfo serviceInfo, int errorCode) {
                    synchronized (lock) {
                        pumpLegacyResolveLocked();
                    }
                }

                @Override
                public void onServiceResolved(NsdServiceInfo serviceInfo) {
                    List<InetAddress> addrs = new ArrayList<>();
                    @SuppressWarnings("deprecation")
                    InetAddress host = serviceInfo.getHost();
                    if (host != null) addrs.add(host);
                    onResolvedService(serviceInfo.getServiceName(), isPairing, serviceInfo.getPort(), addrs);
                    synchronized (lock) {
                        pumpLegacyResolveLocked();
                    }
                }
            });
        } catch (Throwable ignored) {
            pumpLegacyResolveLocked();
        }
    }

    private void onResolvedService(
            String serviceName, boolean isPairing, int port, List<InetAddress> addrs) {
        if (port <= 0 || port > 65535) return;
        Context notifyCtx = null;
        boolean updateNotif = false;
        synchronized (lock) {
            if (!discovering) return;
            if (isPairing) {
                boolean changed = (pairingPort != port);
                pairingPort = port;
                activePairingServiceName = serviceName != null ? serviceName : "";
                pairingAddrs.clear();
                if (addrs != null) pairingAddrs.addAll(addrs);
                pairingHost = firstIpv4OrAny(pairingAddrs);
                if (changed && sessionNotificationActive && !busy) {
                    updateNotif = true;
                    notifyCtx = appContext;
                }
            } else {
                connectPort = port;
                activeConnectServiceName = serviceName != null ? serviceName : "";
                connectAddrs.clear();
                if (addrs != null) connectAddrs.addAll(addrs);
                connectHost = firstIpv4OrAny(connectAddrs);
                lock.notifyAll();
            }
        }
        if (updateNotif && notifyCtx != null) {
            postPairingNotification(notifyCtx, false, null);
        }
        if (appContext != null) notifyListeners(appContext);
    }

    private void clearLostService(String serviceName, boolean isPairing) {
        boolean changed = false;
        synchronized (lock) {
            if (isPairing) {
                if (pairingPort > 0 && (serviceName == null || serviceName.equals(activePairingServiceName))) {
                    pairingPort = -1;
                    pairingHost = "";
                    activePairingServiceName = "";
                    pairingAddrs.clear();
                    changed = true;
                }
            } else {
                if (connectPort > 0 && (serviceName == null || serviceName.equals(activeConnectServiceName))) {
                    connectPort = -1;
                    connectHost = "";
                    activeConnectServiceName = "";
                    connectAddrs.clear();
                    changed = true;
                }
            }
        }
        if (changed && appContext != null) {
            if (isPairing && sessionNotificationActive && !busy) {
                postPairingNotification(appContext, false, null);
            }
            notifyListeners(appContext);
        }
    }

    private static String firstIpv4OrAny(List<InetAddress> addrs) {
        if (addrs == null || addrs.isEmpty()) return "";
        for (InetAddress a : addrs) {
            if (a instanceof java.net.Inet4Address) {
                String h = a.getHostAddress();
                if (h != null && !h.isEmpty()) return h;
            }
        }
        String first = addrs.get(0).getHostAddress();
        return first != null ? first : "";
    }

    private static List<InetAddress> localInterfaceAddresses() {
        List<InetAddress> out = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) return out;
            while (ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
                    if (!addr.isLoopbackAddress()) out.add(addr);
                }
            }
        } catch (Throwable ignored) { }
        return out;
    }

    private void ensureChannel(NotificationManager nm, Context ctx) {
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    ctx.getString(R.string.wadb_notif_channel_name),
                    NotificationManager.IMPORTANCE_HIGH);
            ch.setShowBadge(true);
            nm.createNotificationChannel(ch);
        }
    }

    private PendingIntent openAppPendingIntent(Context ctx) {
        Intent open = new Intent(ctx, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(ctx, NOTIFICATION_ID, open, flags);
    }

    private void postPairingNotification(Context ctx, boolean isError, String errorDetail) {
        if (!canPostNotifications(ctx)) return;
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            ensureChannel(nm, ctx);

            int pPort;
            synchronized (lock) { pPort = pairingPort; }

            String title = isError
                    ? ctx.getString(R.string.wadb_err_title)
                    : (pPort > 0
                            ? ctx.getString(R.string.wadb_notif_title_port, pPort)
                            : ctx.getString(R.string.wadb_notif_title_waiting));
            String body = isError && errorDetail != null && !errorDetail.isEmpty()
                    ? errorDetail
                    : (pPort > 0
                            ? ctx.getString(R.string.wadb_notif_body_port)
                            : ctx.getString(R.string.wadb_notif_body_waiting));

            Intent replyIntent = new Intent(ctx, WirelessAdbReceiver.class).setAction(ACTION_INLINE_PAIR);
            int mutFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) mutFlags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent replyPi = PendingIntent.getBroadcast(ctx, NOTIFICATION_ID + 1, replyIntent, mutFlags);

            RemoteInput remoteInput = new RemoteInput.Builder(KEY_PAIR_INPUT)
                    .setLabel(pPort > 0
                            ? ctx.getString(R.string.wadb_notif_reply_hint_code)
                            : ctx.getString(R.string.wadb_notif_reply_hint_port_code))
                    .build();
            Notification.Action replyAction = new Notification.Action.Builder(
                    android.R.drawable.ic_menu_send,
                    ctx.getString(R.string.wadb_notif_reply_action),
                    replyPi)
                    .addRemoteInput(remoteInput)
                    .build();

            Intent stopIntent = new Intent(ctx, WirelessAdbReceiver.class).setAction(ACTION_STOP);
            int immFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) immFlags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent stopPi = PendingIntent.getBroadcast(ctx, NOTIFICATION_ID + 2, stopIntent, immFlags);
            Notification.Action stopAction = new Notification.Action.Builder(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    ctx.getString(R.string.wadb_notif_stop_action),
                    stopPi).build();

            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, CHANNEL_ID)
                    : new Notification.Builder(ctx);
            b.setContentTitle(title)
                    .setContentText(body)
                    .setStyle(new Notification.BigTextStyle().bigText(body))
                    .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                    .setContentIntent(openAppPendingIntent(ctx))
                    .setOngoing(true)
                    .setOnlyAlertOnce(!isError)
                    .setWhen(System.currentTimeMillis())
                    .setShowWhen(true)
                    .addAction(replyAction)
                    .addAction(stopAction);
            nm.notify(NOTIFICATION_ID, b.build());
        } catch (Throwable t) {
            android.util.Log.w("AIssistant", "postPairingNotification failed: " + t);
        }
    }

    private void postWorkingNotification(Context ctx, String message) {
        if (!canPostNotifications(ctx)) return;
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            ensureChannel(nm, ctx);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, CHANNEL_ID)
                    : new Notification.Builder(ctx);
            b.setContentTitle(ctx.getString(R.string.wadb_notif_working_title))
                    .setContentText(message)
                    .setSmallIcon(android.R.drawable.stat_notify_sync)
                    .setContentIntent(openAppPendingIntent(ctx))
                    .setProgress(0, 0, true)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true);
            nm.notify(NOTIFICATION_ID, b.build());
        } catch (Throwable ignored) { }
    }

    private void postRetryNotification(Context ctx, String title, String detail) {
        if (!canPostNotifications(ctx)) return;
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            ensureChannel(nm, ctx);
            Intent retryIntent = new Intent(ctx, WirelessAdbReceiver.class).setAction(ACTION_RETRY_GRANT);
            int immFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) immFlags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent retryPi = PendingIntent.getBroadcast(ctx, NOTIFICATION_ID + 3, retryIntent, immFlags);
            Notification.Action retryAction = new Notification.Action.Builder(
                    android.R.drawable.ic_menu_rotate,
                    ctx.getString(R.string.wadb_retry_grant_cta),
                    retryPi).build();

            Intent stopIntent = new Intent(ctx, WirelessAdbReceiver.class).setAction(ACTION_STOP);
            PendingIntent stopPi = PendingIntent.getBroadcast(ctx, NOTIFICATION_ID + 2, stopIntent, immFlags);
            Notification.Action stopAction = new Notification.Action.Builder(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    ctx.getString(R.string.wadb_notif_stop_action),
                    stopPi).build();

            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, CHANNEL_ID)
                    : new Notification.Builder(ctx);
            b.setContentTitle(title)
                    .setContentText(detail)
                    .setStyle(new Notification.BigTextStyle().bigText(detail))
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentIntent(openAppPendingIntent(ctx))
                    .setOngoing(false)
                    .setAutoCancel(true)
                    .addAction(retryAction)
                    .addAction(stopAction);
            nm.notify(NOTIFICATION_ID, b.build());
        } catch (Throwable ignored) { }
    }

    private void postSuccessNotification(Context ctx, String detail) {
        if (!canPostNotifications(ctx)) return;
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            ensureChannel(nm, ctx);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, CHANNEL_ID)
                    : new Notification.Builder(ctx);
            b.setContentTitle(ctx.getString(R.string.wadb_grant_success_title))
                    .setContentText(detail)
                    .setStyle(new Notification.BigTextStyle().bigText(detail))
                    .setSmallIcon(android.R.drawable.checkbox_on_background)
                    .setContentIntent(openAppPendingIntent(ctx))
                    .setOngoing(false)
                    .setAutoCancel(true);
            nm.notify(NOTIFICATION_ID, b.build());
        } catch (Throwable ignored) { }
    }

    private void notifyListeners(Context ctx) {
        final State snap = snapshot(ctx);
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                for (Listener l : listeners) {
                    try { l.onWirelessAdbStateChanged(snap); } catch (Throwable ignored) { }
                }
            }
        });
    }

    /** Isolated API 34+ NSD callback bridge to keep Android 11-13 class verification safe. */
    private final class Api34NsdBridge {
        private final NsdManager nsd;
        private final Map<String, NsdManager.ServiceInfoCallback> activeCallbacks = new HashMap<>();

        Api34NsdBridge(NsdManager nsd) {
            this.nsd = nsd;
        }

        synchronized void register(NsdServiceInfo service, final boolean isPairing) {
            final String name = service.getServiceName();
            final String key = serviceKey(isPairing, name);
            if (name == null || activeCallbacks.containsKey(key)) return;
            NsdManager.ServiceInfoCallback cb = new NsdManager.ServiceInfoCallback() {
                @Override
                public void onServiceInfoCallbackRegistrationFailed(int errorCode) {
                    unregisterByName(isPairing, name);
                }

                @Override
                public void onServiceUpdated(NsdServiceInfo serviceInfo) {
                    onResolvedService(
                            serviceInfo.getServiceName(),
                            isPairing,
                            serviceInfo.getPort(),
                            serviceInfo.getHostAddresses());
                }

                @Override
                public void onServiceLost() {
                    clearLostService(name, isPairing);
                }

                @Override
                public void onServiceInfoCallbackUnregistered() {}
            };
            activeCallbacks.put(key, cb);
            try {
                nsd.registerServiceInfoCallback(service, callbackExecutor, cb);
            } catch (Throwable ignored) {
                activeCallbacks.remove(key);
            }
        }

        private String serviceKey(boolean isPairing, String name) {
            return (isPairing ? "P:" : "C:") + name;
        }

        synchronized void unregisterByName(boolean isPairing, String name) {
            if (name == null) return;
            NsdManager.ServiceInfoCallback cb = activeCallbacks.remove(serviceKey(isPairing, name));
            if (cb != null) {
                try { nsd.unregisterServiceInfoCallback(cb); } catch (Throwable ignored) { }
            }
        }

        synchronized void unregisterAll() {
            for (NsdManager.ServiceInfoCallback cb : activeCallbacks.values()) {
                try { nsd.unregisterServiceInfoCallback(cb); } catch (Throwable ignored) { }
            }
            activeCallbacks.clear();
        }
    }
}
