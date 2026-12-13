# Quest Pro Wi-Fi 5GHz Enforcer

An Xposed / Vector module for the Meta Quest Pro (`seacliff`) that stops the headset's Wi-Fi (STA) from falling back to 2.4GHz on shared-SSID routers when a usable 5GHz or 6GHz BSSID is available.

> Tested on Meta Quest Pro (`seacliff`) running Meta firmware v2.6 (206) with Singularity temp root / Vector.

## Why this exists

When a router uses Band Steering / Smart Connect (a single shared SSID across 2.4GHz, 5GHz, and/or 6GHz), Android's `WifiNetworkSelector` frequently picks 2.4GHz if it appears first in scan results or has higher RSSI through walls.

## What this module does

The module hooks `system_server` (`system` scope) via Vector (Xposed):
1. Catches the `com.android.wifi` APEX `ClassLoader` via `SystemServiceManager.startServiceFromJar()` when `WifiService` starts.
2. Hooks `WifiNetworkSelector.filterScanResults(List, Set, List)` and removes 2.4GHz (`< 4900 MHz`) BSSIDs whenever a 5GHz or 6GHz (`>= 4900 MHz`) BSSID exists for the same SSID.
3. Hooks `WifiConnectivityHelper.isFirmwareRoamingSupported()` to force BSSID pinning in `wpa_supplicant` (preventing sleep-time / 802.11v Band Steering roams down to 2.4GHz) and re-enable framework roaming scans, alongside `WifiBlocklistMonitor` / `WifiNative.configureRoaming()`.
4. Hooks `WifiNetworkSelector.isNetworkSufficient(WifiInfo)` so if the headset ever lands on 2.4GHz while a strong 5GHz/6GHz BSSID is available for the same SSID, Android automatically roams back to 5GHz/6GHz.
5. By default, requires the 5GHz/6GHz BSSID to be `-75 dBm` or stronger (`Require Strong 5GHz/6GHz Signal`) so weak edge signals still allow 2.4GHz fallback and immediately unblock 2.4GHz if you move out of 5GHz/6GHz range.
6. Leaves 2.4GHz-only networks untouched.

## Settings UI

Open **Quest Pro Wi-Fi 5GHz Enforcer** from your app launcher or Vector's module settings icon to view live headset STA status (frequency, band, link speed, RSSI) and toggle:
- **Prefer 5GHz/6GHz Headset Wi-Fi (STA)** (default: On)
- **Require Strong 5GHz/6GHz Signal (>= -75 dBm)** (default: On)
- **Ignore 6GHz (Prefer 5GHz Only)** (default: Off) — hides 6GHz BSSIDs when a 5GHz BSSID exists for the same SSID (6GHz-only networks still connect).

Toggles apply live on the next Wi-Fi scan/reconnect without rebooting (toggle Wi-Fi Off → On to switch bands right away).

## Safety

- Does not touch `/persist`, `/boot`, `/vendor`, or `/system`.
- Runs strictly in RAM (`system_server` hook) and is reversible by disabling the module in Vector or uninstalling the APK.

## Installation

1. Install the APK:
   ```bash
   adb install -r QuestPro-WiFi-5GHz-Enforcer.apk
   ```
2. Enable the module in **Vector**:
   - **Via Vector UI:** Open **Vector → Modules → Quest Pro Wi-Fi 5GHz Enforcer**, enable it, and make sure **System Framework (`system`)** is checked (auto-recommended).
   - **Or via ADB CLI:**
     ```bash
     adb shell su -c "/data/adb/lspd/cli scope add com.lunarstar.qprowifi5ghz system/0"
     adb shell su -c "/data/adb/lspd/cli modules enable com.lunarstar.qprowifi5ghz"
     ```
3. Reboot and re-apply Singularity temp root (which performs a soft-reboot so `system_server` loads Vector).

**Updating:** Install the new APK over the existing one (`adb install -r`) and reboot + re-apply Singularity—your Vector scope and settings are preserved.

## Verification

Check Vector module logs:
```bash
adb shell su -c "grep -i QProWiFi5GHz /data/adb/lspd/log/modules_*.log"
```
Check current headset Wi-Fi frequency:
```bash
adb shell "cmd wifi status | grep -E 'SSID|Frequency|Wifi is connected'"
```

## Uninstalling

```bash
adb shell su -c "/data/adb/lspd/cli modules disable com.lunarstar.qprowifi5ghz"
adb uninstall com.lunarstar.qprowifi5ghz
```
