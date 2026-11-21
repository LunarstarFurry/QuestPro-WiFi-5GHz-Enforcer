package com.lunarstar.qprowifi5ghz;

import android.net.wifi.ScanResult;
import android.util.Log;

import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

public class HookEntry implements IXposedHookLoadPackage {
    private static final String TAG = "QProWiFi5GHz";
    private static final int MIN_HIGH_BAND_RSSI_DBM = -75;
    private static volatile XSharedPreferences prefs;
    private static volatile boolean wifiSelectorHooked = false;

    private static void log(String msg) {
        Log.i(TAG, msg);
        XposedBridge.log("[" + TAG + "] " + msg);
    }

    private static XSharedPreferences getPrefs() {
        if (prefs == null) {
            prefs = new XSharedPreferences(Prefs.PACKAGE_NAME, Prefs.PREF_NAME);
        }
        prefs.reload();
        return prefs;
    }

    private static boolean isEnabled() {
        return getPrefs().getBoolean(Prefs.KEY_ENABLED, true);
    }

    private static boolean isRequireStrongSignal() {
        return getPrefs().getBoolean(Prefs.KEY_REQUIRE_STRONG_SIGNAL, true);
    }

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if (!"android".equals(lpparam.packageName) && !"system".equals(lpparam.packageName)) {
            return;
        }

        log("Target process detected: " + lpparam.packageName + " (system_server)");
        if (tryHookWifiNetworkSelector(lpparam.classLoader)) {
            return;
        }

        try {
            Class<?> ssmCls = XposedHelpers.findClassIfExists(
                    "com.android.server.SystemServiceManager", lpparam.classLoader);
            if (ssmCls == null) {
                log("Warning: SystemServiceManager not found in " + lpparam.packageName);
                return;
            }
            XposedHelpers.findAndHookMethod(ssmCls, "startServiceFromJar",
                    String.class, String.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            if (wifiSelectorHooked) {
                                return;
                            }
                            String className = (String) param.args[0];
                            if (className != null && className.contains("WifiService")) {
                                Object service = param.getResult();
                                if (service != null) {
                                    tryHookWifiNetworkSelector(service.getClass().getClassLoader());
                                }
                            }
                        }
                    });
            log("Hooked SystemServiceManager.startServiceFromJar() to catch WifiService APEX loader");
        } catch (Throwable t) {
            log("Error hooking SystemServiceManager: " + t.getMessage());
        }
    }

    private static boolean tryHookWifiNetworkSelector(ClassLoader classLoader) {
        if (wifiSelectorHooked || classLoader == null) {
            return wifiSelectorHooked;
        }
        try {
            Class<?> selectorCls = XposedHelpers.findClassIfExists(
                    "com.android.server.wifi.WifiNetworkSelector", classLoader);
            if (selectorCls == null) {
                return false;
            }
            XposedHelpers.findAndHookMethod(selectorCls, "filterScanResults",
                    List.class, Set.class, List.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            if (!isEnabled()) {
                                return;
                            }
                            List<?> filtered = (List<?>) param.getResult();
                            List<?> connectable = (List<?>) param.args[2];
                            filterOut24GhzWhenHighBandExists(filtered, connectable);
                        }
                    });
            wifiSelectorHooked = true;
            log("Successfully hooked WifiNetworkSelector.filterScanResults() for 5GHz/6GHz STA preference");
            return true;
        } catch (Throwable t) {
            log("Error hooking WifiNetworkSelector: " + t.getMessage());
            return false;
        }
    }

    private static void filterOut24GhzWhenHighBandExists(List<?> filtered, List<?> connectable) {
        if (filtered == null || filtered.isEmpty()) {
            return;
        }
        boolean requireStrong = isRequireStrongSignal();
        Set<String> highBandSsids = new HashSet<>();
        for (Object detail : filtered) {
            ScanResult sr = getScanResult(detail);
            if (sr != null && sr.SSID != null && !sr.SSID.isEmpty() && sr.frequency >= 4900
                    && (!requireStrong || sr.level >= MIN_HIGH_BAND_RSSI_DBM)) {
                highBandSsids.add(sr.SSID);
            }
        }
        if (highBandSsids.isEmpty()) {
            return;
        }
        int removed = remove24GhzEntries(filtered, highBandSsids);
        if (connectable != null) {
            remove24GhzEntries(connectable, highBandSsids);
        }
        if (removed > 0) {
            log("Filtered out " + removed + " 2.4GHz BSSID(s) for SSIDs with 5GHz/6GHz available");
        }
    }

    private static int remove24GhzEntries(List<?> list, Set<String> highBandSsids) {
        int removed = 0;
        Iterator<?> it = list.iterator();
        while (it.hasNext()) {
            ScanResult sr = getScanResult(it.next());
            if (sr != null && sr.frequency > 0 && sr.frequency < 4900 && highBandSsids.contains(sr.SSID)) {
                it.remove();
                removed++;
            }
        }
        return removed;
    }

    private static ScanResult getScanResult(Object scanDetail) {
        if (scanDetail == null) {
            return null;
        }
        try {
            return (ScanResult) XposedHelpers.callMethod(scanDetail, "getScanResult");
        } catch (Throwable t) {
            return null;
        }
    }
}
