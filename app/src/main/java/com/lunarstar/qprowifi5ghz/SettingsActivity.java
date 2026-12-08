package com.lunarstar.qprowifi5ghz;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

public class SettingsActivity extends Activity {
    private SharedPreferences prefs;
    private boolean worldReadableActive;

    private TextView staStatusView;
    private TextView signalStatusView;

    @SuppressWarnings("deprecation")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        try {
            prefs = getSharedPreferences(Prefs.PREF_NAME, Context.MODE_WORLD_READABLE);
            worldReadableActive = true;
        } catch (SecurityException e) {
            prefs = getSharedPreferences(Prefs.PREF_NAME, Context.MODE_PRIVATE);
            worldReadableActive = false;
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#121212"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(24);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Quest Pro Wi-Fi 5GHz Enforcer");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText(worldReadableActive
                ? "Toggles apply live on the next Wi-Fi network scan (requires 'system' scope + Singularity soft-reboot)."
                : "Module not hooked by Vector/LSPosed yet (enable module in Vector with 'system' scope first).");
        subtitle.setTextColor(worldReadableActive ? Color.parseColor("#B0B0B0") : Color.parseColor("#FFB74D"));
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        subtitle.setPadding(0, dp(6), 0, dp(16));
        root.addView(subtitle);

        root.addView(buildStatusCard());

        addToggle(root,
                "Prefer 5GHz/6GHz Headset Wi-Fi (STA)",
                "In system_server: hides 2.4GHz BSSIDs when a 5GHz/6GHz BSSID exists for the same SSID.",
                Prefs.KEY_ENABLED,
                true);

        addToggle(root,
                "Require Strong 5GHz/6GHz Signal (>= -75 dBm)",
                "Only skip 2.4GHz when 5GHz/6GHz signal is -75 dBm or stronger so weak 5GHz doesn't stall Wi-Fi.",
                Prefs.KEY_REQUIRE_STRONG_SIGNAL,
                true);

        addToggle(root,
                "Ignore 6GHz (Prefer 5GHz Only)",
                "Hides 6GHz BSSIDs when a 5GHz BSSID exists for the same SSID (6GHz-only networks still connect).",
                Prefs.KEY_IGNORE_6GHZ,
                false);

        scroll.addView(root);
        setContentView(scroll);

        refreshStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    private LinearLayout buildStatusCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        card.setPadding(pad, pad, pad, pad);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#1E1E1E"));
        bg.setCornerRadius(dp(12));
        bg.setStroke(1, Color.parseColor("#333333"));
        card.setBackground(bg);

        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cardParams.bottomMargin = dp(16);
        card.setLayoutParams(cardParams);

        TextView header = new TextView(this);
        header.setText("Live Wi-Fi (STA) Status");
        header.setTextColor(Color.parseColor("#90CAF9"));
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        header.setPadding(0, 0, 0, dp(8));
        card.addView(header);

        staStatusView = new TextView(this);
        staStatusView.setTextColor(Color.WHITE);
        staStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        staStatusView.setText("Headset Wi-Fi (STA): Checking...");
        card.addView(staStatusView);

        signalStatusView = new TextView(this);
        signalStatusView.setTextColor(Color.parseColor("#B0B0B0"));
        signalStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        signalStatusView.setPadding(0, dp(6), 0, dp(12));
        signalStatusView.setText("Signal: ...");
        card.addView(signalStatusView);

        Button refreshBtn = new Button(this);
        refreshBtn.setText("Refresh");
        refreshBtn.setSingleLine(true);
        refreshBtn.setAllCaps(false);
        refreshBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        refreshBtn.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        refreshBtn.setOnClickListener(v -> refreshStatus());
        card.addView(refreshBtn);

        return card;
    }

    @SuppressWarnings("deprecation")
    private void refreshStatus() {
        int staFreq = -1;
        int linkSpeed = -1;
        int rssi = -127;
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                WifiInfo info = wm.getConnectionInfo();
                if (info != null) {
                    staFreq = info.getFrequency();
                    linkSpeed = info.getLinkSpeed();
                    rssi = info.getRssi();
                }
            }
        } catch (Throwable ignored) {
        }

        if (staFreq > 0) {
            StringBuilder staText = new StringBuilder("Headset Wi-Fi (STA): ");
            staText.append(staFreq).append(" MHz (").append(bandLabel(staFreq)).append(")");
            if (linkSpeed > 0) {
                staText.append(" • ").append(linkSpeed).append(" Mbps");
            }
            staStatusView.setText(staText.toString());
            staStatusView.setTextColor(staFreq >= 4900 ? Color.parseColor("#81C784") : Color.parseColor("#FFB74D"));

            String sig = "Signal: " + rssi + " dBm";
            if (staFreq >= 4900) {
                sig += (rssi >= -75) ? " (strong high-band)" : " (weak high-band)";
            } else {
                sig += " (2.4 GHz)";
            }
            signalStatusView.setText(sig);
        } else {
            staStatusView.setText("Headset Wi-Fi (STA): Disconnected");
            staStatusView.setTextColor(Color.parseColor("#B0B0B0"));
            signalStatusView.setText("Signal: Unavailable");
        }
    }

    private static String bandLabel(int freq) {
        if (freq >= 5925) {
            return "6 GHz";
        }
        if (freq >= 4900) {
            return "5 GHz";
        }
        return "2.4 GHz";
    }

    private void addToggle(LinearLayout parent, String label, String description, String key, boolean defValue) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, dp(12));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
        textParams.setMarginEnd(dp(16));
        textCol.setLayoutParams(textParams);

        TextView titleView = new TextView(this);
        titleView.setText(label);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        textCol.addView(titleView);

        TextView descView = new TextView(this);
        descView.setText(description);
        descView.setTextColor(Color.parseColor("#A0A0A0"));
        descView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        descView.setPadding(0, dp(2), 0, 0);
        textCol.addView(descView);

        Switch toggle = new Switch(this);
        toggle.setChecked(prefs.getBoolean(key, defValue));
        toggle.setOnCheckedChangeListener((buttonView, isChecked) ->
                prefs.edit().putBoolean(key, isChecked).apply());

        row.setOnClickListener(v -> toggle.toggle());
        row.addView(textCol);
        row.addView(toggle);

        parent.addView(row);

        View divider = new View(this);
        divider.setBackgroundColor(Color.parseColor("#2A2A2A"));
        divider.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1));
        parent.addView(divider);
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }
}
