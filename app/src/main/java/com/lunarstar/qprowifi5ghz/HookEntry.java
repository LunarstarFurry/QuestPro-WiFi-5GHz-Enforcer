package com.lunarstar.qprowifi5ghz;

import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

public class HookEntry implements IXposedHookLoadPackage {
    private static final String TAG = "QProWiFi5GHz";
    private static final int MIN_HIGH_BAND_RSSI_DBM = -75;
    private static final int MAX_FIRMWARE_BLOCKLIST_SIZE = 16;

    private static final ConcurrentHashMap<String, Set<String>> suppressed24GhzBySsid =
            new ConcurrentHashMap<>();
    private static final Set<String> knownSavedSsids = ConcurrentHashMap.newKeySet();

    private static volatile XSharedPreferences prefs;
    private static volatile String lastConnectedSsid = null;
    private static volatile boolean wifiHooksInstalled = false;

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

    private static boolean isIgnore6Ghz() {
        return getPrefs().getBoolean(Prefs.KEY_IGNORE_6GHZ, false);
    }

    private static boolean isPreferredBand(int freq, boolean ignore6Ghz) {
        if (ignore6Ghz) {
            return freq >= 4900 && freq < 5925;
        }
        return freq >= 4900;
    }

    private static boolean isSuppressedBand(int freq, boolean ignore6Ghz) {
        return freq > 0 && !isPreferredBand(freq, ignore6Ghz);
    }

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if (!"android".equals(lpparam.packageName) && !"system".equals(lpparam.packageName)) {
            return;
        }

        log("Target process detected: " + lpparam.packageName + " (system_server)");
        if (tryInstallWifiHooks(lpparam.classLoader)) {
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
                            if (wifiHooksInstalled) {
                                return;
                            }
                            String className = (String) param.args[0];
                            if (className != null && className.contains("WifiService")) {
                                Object service = param.getResult();
                                if (service != null) {
                                    tryInstallWifiHooks(service.getClass().getClassLoader());
                                }
                            }
                        }
                    });
            log("Hooked SystemServiceManager.startServiceFromJar() to catch WifiService APEX loader");
        } catch (Throwable t) {
            log("Error hooking SystemServiceManager: " + t.getMessage());
        }
    }

    private static boolean tryInstallWifiHooks(ClassLoader classLoader) {
        if (wifiHooksInstalled || classLoader == null) {
            return wifiHooksInstalled;
        }

        Class<?> selectorCls = XposedHelpers.findClassIfExists(
                "com.android.server.wifi.WifiNetworkSelector", classLoader);
        if (selectorCls == null) {
            return false;
        }

        try {
            XposedHelpers.findAndHookMethod(selectorCls, "filterScanResults",
                    List.class, Set.class, List.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            if (!isEnabled()) {
                                return;
                            }
                            List<?> rawScanDetails = (List<?>) param.args[0];
                            List<?> filtered = (List<?>) param.getResult();
                            List<?> connectable = (List<?>) param.args[2];
                            filterOut24GhzWhenHighBandExists(rawScanDetails, filtered, connectable);
                        }
                    });
            wifiHooksInstalled = true;
            log("Successfully hooked WifiNetworkSelector.filterScanResults() for 5GHz/6GHz STA preference");
        } catch (Throwable t) {
            log("Error hooking WifiNetworkSelector: " + t.getMessage());
            return false;
        }

        installConnectToNetworkHook(classLoader);
        installBlocklistMonitorHook(classLoader);
        installConfigureRoamingHook(classLoader);
        installFirmwareRoamingDisableHook(classLoader);
        installNetworkSufficiencyHook(classLoader);
        return true;
    }

    private static void installFirmwareRoamingDisableHook(ClassLoader classLoader) {
        try {
            Class<?> helperCls = XposedHelpers.findClassIfExists(
                    "com.android.server.wifi.WifiConnectivityHelper", classLoader);
            if (helperCls == null) {
                log("Warning: WifiConnectivityHelper not found");
                return;
            }
            XposedHelpers.findAndHookMethod(helperCls, "isFirmwareRoamingSupported",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                            if (isEnabled()) {
                                param.setResult(false);
                            }
                        }
                    });
            log("Successfully hooked WifiConnectivityHelper.isFirmwareRoamingSupported() for BSSID pinning & framework roaming");
        } catch (Throwable t) {
            log("Warning: Error hooking WifiConnectivityHelper.isFirmwareRoamingSupported(): " + t.getMessage());
        }
    }

    private static void installNetworkSufficiencyHook(ClassLoader classLoader) {
        try {
            Class<?> selectorCls = XposedHelpers.findClassIfExists(
                    "com.android.server.wifi.WifiNetworkSelector", classLoader);
            if (selectorCls == null) {
                return;
            }
            XposedHelpers.findAndHookMethod(selectorCls, "isNetworkSufficient",
                    WifiInfo.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            if (!isEnabled() || !Boolean.TRUE.equals(param.getResult())) {
                                return;
                            }
                            WifiInfo info = (WifiInfo) param.args[0];
                            boolean ignore6Ghz = isIgnore6Ghz();
                            if (info != null && isSuppressedBand(info.getFrequency(), ignore6Ghz)) {
                                String ssid = stripQuotes(info.getSSID());
                                if (!ssid.isEmpty() && suppressed24GhzBySsid.containsKey(ssid)) {
                                    String band = info.getFrequency() >= 5925 ? "6GHz" : "2.4GHz";
                                    log("Current " + band + " connection (" + info.getFrequency() + "MHz) for "
                                            + ssid + " marked insufficient -> triggering 5GHz roam");
                                    param.setResult(false);
                                }
                            }
                        }
                    });
            log("Successfully hooked WifiNetworkSelector.isNetworkSufficient() to recover from 2.4GHz");
        } catch (Throwable t) {
            log("Warning: Error hooking WifiNetworkSelector.isNetworkSufficient(): " + t.getMessage());
        }
    }

    @SuppressWarnings("deprecation")
    private static void installConnectToNetworkHook(ClassLoader classLoader) {
        try {
            Class<?> wifiNativeCls = XposedHelpers.findClassIfExists(
                    "com.android.server.wifi.WifiNative", classLoader);
            if (wifiNativeCls == null) {
                log("Warning: WifiNative not found for connectToNetwork hook");
                return;
            }
            XposedHelpers.findAndHookMethod(wifiNativeCls, "connectToNetwork",
                    String.class, WifiConfiguration.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                            WifiConfiguration config = (WifiConfiguration) param.args[1];
                            if (config != null && config.SSID != null) {
                                String ssid = stripQuotes(config.SSID);
                                if (!ssid.isEmpty()) {
                                    lastConnectedSsid = ssid;
                                    knownSavedSsids.add(ssid);
                                }
                            }
                        }
                    });
            log("Successfully hooked WifiNative.connectToNetwork() to track active SSID");
        } catch (Throwable t) {
            log("Warning: Error hooking WifiNative.connectToNetwork(): " + t.getMessage());
        }
    }

    private static void installBlocklistMonitorHook(ClassLoader classLoader) {
        try {
            Class<?> blocklistCls = XposedHelpers.findClassIfExists(
                    "com.android.server.wifi.WifiBlocklistMonitor", classLoader);
            if (blocklistCls == null) {
                log("Warning: WifiBlocklistMonitor not found");
                return;
            }
            XposedHelpers.findAndHookMethod(blocklistCls, "updateAndGetBssidBlocklist",
                    new XC_MethodHook() {
                        @SuppressWarnings("unchecked")
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            if (!isEnabled()) {
                                return;
                            }
                            Set<String> extra = collectBlocklistBssids(null, MAX_FIRMWARE_BLOCKLIST_SIZE);
                            if (extra.isEmpty()) {
                                return;
                            }
                            Set<String> existing = (Set<String>) param.getResult();
                            Set<String> merged = existing != null ? new HashSet<>(existing) : new HashSet<>();
                            int added = 0;
                            for (String bssid : extra) {
                                if (merged.add(bssid)) {
                                    added++;
                                }
                            }
                            if (added > 0) {
                                param.setResult(merged);
                            }
                        }
                    });
            log("Successfully hooked WifiBlocklistMonitor.updateAndGetBssidBlocklist()");
        } catch (Throwable t) {
            log("Warning: Error hooking WifiBlocklistMonitor.updateAndGetBssidBlocklist(): " + t.getMessage());
        }
    }

    private static void installConfigureRoamingHook(ClassLoader classLoader) {
        try {
            Class<?> wifiNativeCls = XposedHelpers.findClassIfExists(
                    "com.android.server.wifi.WifiNative", classLoader);
            Class<?> roamingConfigCls = XposedHelpers.findClassIfExists(
                    "com.android.server.wifi.WifiNative$RoamingConfig", classLoader);
            if (wifiNativeCls == null || roamingConfigCls == null) {
                log("Warning: WifiNative or WifiNative$RoamingConfig not found");
                return;
            }
            XposedHelpers.findAndHookMethod(wifiNativeCls, "configureRoaming",
                    String.class, roamingConfigCls, new XC_MethodHook() {
                        @SuppressWarnings("unchecked")
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                            if (!isEnabled()) {
                                return;
                            }
                            Object roamingConfig = param.args[1];
                            if (roamingConfig == null) {
                                return;
                            }
                            ArrayList<String> allowlistSsids = (ArrayList<String>) XposedHelpers
                                    .getObjectField(roamingConfig, "allowlistSsids");
                            ArrayList<String> blocklistBssids = (ArrayList<String>) XposedHelpers
                                    .getObjectField(roamingConfig, "blocklistBssids");
                            if (blocklistBssids == null) {
                                blocklistBssids = new ArrayList<>();
                                XposedHelpers.setObjectField(roamingConfig, "blocklistBssids", blocklistBssids);
                            }

                            Set<String> existingLower = new HashSet<>();
                            for (String b : blocklistBssids) {
                                if (b != null) {
                                    existingLower.add(b.toLowerCase(Locale.US));
                                }
                            }

                            Set<String> candidates = collectBlocklistBssids(
                                    allowlistSsids, MAX_FIRMWARE_BLOCKLIST_SIZE);
                            List<String> injected = new ArrayList<>();
                            for (String bssid : candidates) {
                                if (blocklistBssids.size() >= MAX_FIRMWARE_BLOCKLIST_SIZE) {
                                    break;
                                }
                                if (!existingLower.contains(bssid)) {
                                    blocklistBssids.add(bssid);
                                    existingLower.add(bssid);
                                    injected.add(bssid);
                                }
                            }
                            if (!injected.isEmpty()) {
                                String iface = (String) param.args[0];
                                log("Injected " + injected.size()
                                        + " 2.4GHz BSSID(s) into firmware roaming blocklist for "
                                        + iface + ": " + injected);
                            }
                        }
                    });
            log("Successfully hooked WifiNative.configureRoaming() for firmware roaming blocklist");
        } catch (Throwable t) {
            log("Warning: Error hooking WifiNative.configureRoaming(): " + t.getMessage());
        }
    }

    private static void filterOut24GhzWhenHighBandExists(
            List<?> rawScanDetails, List<?> filtered, List<?> connectable) {
        List<?> source = (rawScanDetails != null && !rawScanDetails.isEmpty()) ? rawScanDetails : filtered;
        if (source == null || source.isEmpty()) {
            return;
        }

        recordKnownSsids(filtered);
        recordKnownSsids(connectable);

        boolean requireStrong = isRequireStrongSignal();
        boolean ignore6Ghz = isIgnore6Ghz();
        Set<String> seenSsids = new HashSet<>();
        Set<String> preferredBandSsids = new HashSet<>();
        Map<String, Set<String>> suppressedBssidsBySsid = new HashMap<>();

        for (Object detail : source) {
            ScanResult sr = getScanResult(detail);
            if (sr == null || sr.SSID == null || sr.SSID.isEmpty()) {
                continue;
            }
            seenSsids.add(sr.SSID);
            if (isPreferredBand(sr.frequency, ignore6Ghz)) {
                if (!requireStrong || sr.level >= MIN_HIGH_BAND_RSSI_DBM) {
                    preferredBandSsids.add(sr.SSID);
                }
            } else if (isSuppressedBand(sr.frequency, ignore6Ghz)
                    && sr.BSSID != null && !sr.BSSID.isEmpty()) {
                suppressedBssidsBySsid
                        .computeIfAbsent(sr.SSID, k -> new LinkedHashSet<>())
                        .add(sr.BSSID.toLowerCase(Locale.US));
            }
        }

        for (String ssid : seenSsids) {
            Set<String> suppressed = suppressedBssidsBySsid.get(ssid);
            if (preferredBandSsids.contains(ssid) && suppressed != null && !suppressed.isEmpty()) {
                suppressed24GhzBySsid.put(ssid, new LinkedHashSet<>(suppressed));
            } else {
                suppressed24GhzBySsid.remove(ssid);
            }
        }

        if (preferredBandSsids.isEmpty()) {
            return;
        }

        int removed = 0;
        if (filtered != null) {
            removed += removeSuppressedEntries(filtered, preferredBandSsids, ignore6Ghz);
        }
        if (connectable != null) {
            removeSuppressedEntries(connectable, preferredBandSsids, ignore6Ghz);
        }
        if (removed > 0) {
            log("Filtered out " + removed + (ignore6Ghz ? " 2.4GHz/6GHz" : " 2.4GHz")
                    + " BSSID(s) for SSIDs with " + (ignore6Ghz ? "5GHz" : "5GHz/6GHz") + " available");
        }
    }

    private static void recordKnownSsids(List<?> list) {
        if (list == null) {
            return;
        }
        for (Object detail : list) {
            ScanResult sr = getScanResult(detail);
            if (sr != null && sr.SSID != null && !sr.SSID.isEmpty()) {
                knownSavedSsids.add(sr.SSID);
            }
        }
    }

    private static Set<String> collectBlocklistBssids(List<String> allowlistSsids, int maxCount) {
        Set<String> result = new LinkedHashSet<>();
        addBssidsForSsid(lastConnectedSsid, result, maxCount);
        if (allowlistSsids != null) {
            for (String rawSsid : allowlistSsids) {
                if (result.size() >= maxCount) {
                    break;
                }
                addBssidsForSsid(stripQuotes(rawSsid), result, maxCount);
            }
        }
        for (String ssid : knownSavedSsids) {
            if (result.size() >= maxCount) {
                break;
            }
            addBssidsForSsid(ssid, result, maxCount);
        }
        return result;
    }

    private static void addBssidsForSsid(String ssid, Set<String> dest, int maxCount) {
        if (ssid == null || ssid.isEmpty() || dest.size() >= maxCount) {
            return;
        }
        Set<String> bssids = suppressed24GhzBySsid.get(ssid);
        if (bssids == null) {
            return;
        }
        for (String bssid : bssids) {
            if (dest.size() >= maxCount) {
                break;
            }
            dest.add(bssid);
        }
    }

    private static String stripQuotes(String s) {
        if (s == null) {
            return "";
        }
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static int removeSuppressedEntries(List<?> list, Set<String> preferredBandSsids, boolean ignore6Ghz) {
        int removed = 0;
        Iterator<?> it = list.iterator();
        while (it.hasNext()) {
            ScanResult sr = getScanResult(it.next());
            if (sr != null && isSuppressedBand(sr.frequency, ignore6Ghz) && preferredBandSsids.contains(sr.SSID)) {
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
