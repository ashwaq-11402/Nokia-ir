package com.ashwaq.nokiair;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.hardware.ConsumerIrManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;

public class MainActivity extends Activity {

    private static final String[] FUNCS = {"POWER", "VOL+", "VOL-", "SOURCE", "HDMI1", "HDMI2", "HDMI3"};
    private static final int SCAN_DELAY_MS = 700;

    private ConsumerIrManager ir;
    private SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private int[][] list = new int[0][];
    private int idx = 0;
    private boolean scanning = false;
    private String curFunc = "POWER";

    private TextView info;
    private TextView status;
    private Button scanBtn;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!scanning) return;
            if (idx >= list.length) {
                stopScan();
                idx = Math.max(0, list.length - 1);
                status.setText("Reached the end of the list. Nothing reacted.");
                updateInfo();
                return;
            }
            sendCurrent();
            updateInfo();
            idx++;
            handler.postDelayed(this, SCAN_DELAY_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("codes", Context.MODE_PRIVATE);
        ir = (ConsumerIrManager) getSystemService(Context.CONSUMER_IR_SERVICE);
        buildUi();
        loadList("POWER");
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopScan();
    }

    // ---------- IR ----------

    private static int[] nec(int addr, int cmd) {
        int[] bytes = {addr & 255, (~addr) & 255, cmd & 255, (~cmd) & 255};
        int[] p = new int[68];
        int i = 0;
        p[i++] = 9000;
        p[i++] = 4500;
        for (int b : bytes) {
            for (int k = 0; k < 8; k++) {
                p[i++] = 560;
                p[i++] = ((b >> k) & 1) == 1 ? 1690 : 560;
            }
        }
        p[i++] = 560;
        p[i++] = 40000;
        return p;
    }

    private boolean hasIr() {
        return ir != null && ir.hasIrEmitter();
    }

    private void send(int addr, int cmd) {
        if (!hasIr()) {
            Toast.makeText(this, "No IR blaster found on this phone", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            ir.transmit(38000, nec(addr, cmd));
        } catch (Exception e) {
            Toast.makeText(this, "IR send failed: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void sendCurrent() {
        if (list.length == 0) return;
        int i = Math.min(Math.max(idx, 0), list.length - 1);
        send(list[i][0], list[i][1]);
    }

    // ---------- Code lists ----------

    private int[][] buildList(String func) {
        ArrayList<int[]> out = new ArrayList<>();
        if (!func.equals("POWER")) {
            if (!prefs.contains("POWER_a")) return null;
            int a = prefs.getInt("POWER_a", 0);
            for (int c = 0; c < 256; c++) out.add(new int[]{a, c});
            return out.toArray(new int[0][]);
        }
        boolean[] seen = new boolean[65536];
        int[] pa = {0x00, 0x04, 0x40, 0x01, 0x80, 0x20, 0x10, 0x08, 0x02, 0x07, 0x18, 0x1A,
                0x1C, 0x14, 0x30, 0x50, 0x5A, 0x6B, 0x86, 0x87, 0xA0, 0xC0, 0xF0, 0xFF};
        int[] pc = {0x08, 0x12, 0x10, 0x0C, 0x02, 0x1C, 0x00, 0x40, 0x46, 0x15, 0x01, 0x04,
                0x18, 0x1A, 0x1D, 0x4D};
        for (int a : pa) {
            for (int c : pc) {
                seen[a * 256 + c] = true;
                out.add(new int[]{a, c});
            }
        }
        for (int a = 0; a < 256; a++) {
            for (int c : pc) {
                if (!seen[a * 256 + c]) {
                    seen[a * 256 + c] = true;
                    out.add(new int[]{a, c});
                }
            }
        }
        return out.toArray(new int[0][]);
    }

    private void loadList(String func) {
        stopScan();
        int[][] l = buildList(func);
        if (l == null) {
            Toast.makeText(this, "Find POWER first, then the other keys", Toast.LENGTH_LONG).show();
            list = new int[0][];
            idx = 0;
            status.setText("Find the POWER code first.");
            updateInfo();
            return;
        }
        curFunc = func;
        list = l;
        idx = 0;
        status.setText("Point the phone at the TV, then press Auto-scan.");
        updateInfo();
    }

    private void updateInfo() {
        if (list.length == 0) {
            info.setText(curFunc + ": no codes");
            return;
        }
        int i = Math.min(Math.max(idx, 0), list.length - 1);
        info.setText(String.format("%s   code %d of %d\naddress 0x%02X   command 0x%02X",
                curFunc, i + 1, list.length, list[i][0], list[i][1]));
    }

    // ---------- Scan controls ----------

    private void startScan() {
        if (list.length == 0) return;
        if (!hasIr()) {
            Toast.makeText(this, "No IR blaster found on this phone", Toast.LENGTH_LONG).show();
            return;
        }
        scanning = true;
        scanBtn.setText("STOP - TV reacted!");
        scanBtn.setBackgroundColor(Color.rgb(200, 40, 40));
        scanBtn.setTextColor(Color.WHITE);
        status.setText("Scanning... watch the TV. Tap STOP the moment it reacts.");
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    private void stopScan() {
        boolean was = scanning;
        scanning = false;
        handler.removeCallbacks(tick);
        if (scanBtn != null) {
            scanBtn.setText("Auto-scan");
            scanBtn.setBackgroundColor(Color.rgb(30, 120, 60));
            scanBtn.setTextColor(Color.WHITE);
        }
        if (was) {
            // The TV reacts a moment after a code is sent, so step back a few codes.
            idx = Math.max(0, idx - 3);
            status.setText("Stopped. Tap 'Next + send' one by one until the TV reacts, then tap SAVE.");
            updateInfo();
        }
    }

    // ---------- UI ----------

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private Button makeButton(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams weighted() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        return lp;
    }

    private TextView heading(String t) {
        TextView tv = new TextView(this);
        tv.setText(t);
        tv.setTextSize(20);
        tv.setTextColor(Color.BLACK);
        tv.setPadding(0, dp(18), 0, dp(6));
        return tv;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        return r;
    }

    private void remoteKey(final String func) {
        if (!prefs.contains(func + "_a")) {
            Toast.makeText(this, func + " not found yet. Use the finder below.", Toast.LENGTH_SHORT).show();
            return;
        }
        send(prefs.getInt(func + "_a", 0), prefs.getInt(func + "_c", 0));
    }

    private void buildUi() {
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(32));
        sv.addView(root);

        TextView title = new TextView(this);
        title.setText("Nokia TV IR Remote");
        title.setTextSize(26);
        title.setTextColor(Color.BLACK);
        root.addView(title);

        TextView blaster = new TextView(this);
        if (hasIr()) {
            blaster.setText("IR blaster found.");
            blaster.setTextColor(Color.rgb(30, 120, 60));
        } else {
            blaster.setText("No IR blaster found on this phone. This app cannot send anything here.");
            blaster.setTextColor(Color.rgb(200, 40, 40));
        }
        root.addView(blaster);

        // ----- Remote -----
        root.addView(heading("1. Remote"));
        TextView hint = new TextView(this);
        hint.setText("Buttons work after you find their codes in step 2.");
        root.addView(hint);

        LinearLayout r1 = row();
        LinearLayout r2 = row();
        LinearLayout r3 = row();
        String[][] layout = {{"POWER", "SOURCE"}, {"VOL+", "VOL-"}, {"HDMI1", "HDMI2", "HDMI3"}};
        LinearLayout[] rows = {r1, r2, r3};
        for (int i = 0; i < layout.length; i++) {
            for (final String f : layout[i]) {
                Button b = makeButton(f, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        remoteKey(f);
                    }
                });
                b.setMinHeight(dp(64));
                rows[i].addView(b, weighted());
            }
            root.addView(rows[i]);
        }

        // ----- Finder -----
        root.addView(heading("2. Code finder"));
        TextView how = new TextView(this);
        how.setText("Turn the TV on. Aim the phone's top edge at the bottom-middle of the TV, within 1 metre. "
                + "Pick a key, press Auto-scan, and tap STOP when the TV reacts. "
                + "Find POWER first; the other keys are then searched on the same address.");
        root.addView(how);

        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, FUNCS);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(ad);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                loadList(FUNCS[position]);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        root.addView(spinner);

        info = new TextView(this);
        info.setTextSize(18);
        info.setTextColor(Color.BLACK);
        info.setGravity(Gravity.CENTER);
        info.setPadding(0, dp(12), 0, dp(12));
        root.addView(info);

        scanBtn = makeButton("Auto-scan", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (scanning) stopScan();
                else startScan();
            }
        });
        scanBtn.setMinHeight(dp(72));
        root.addView(scanBtn);

        LinearLayout step = row();
        step.addView(makeButton("< Prev + send", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopScan();
                if (idx > 0) idx--;
                sendCurrent();
                updateInfo();
            }
        }), weighted());
        step.addView(makeButton("Send again", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopScan();
                sendCurrent();
            }
        }), weighted());
        step.addView(makeButton("Next + send >", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopScan();
                if (idx < list.length - 1) idx++;
                sendCurrent();
                updateInfo();
            }
        }), weighted());
        root.addView(step);

        Button save = makeButton("SAVE this code as the key above", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopScan();
                if (list.length == 0) return;
                int i = Math.min(Math.max(idx, 0), list.length - 1);
                prefs.edit()
                        .putInt(curFunc + "_a", list[i][0])
                        .putInt(curFunc + "_c", list[i][1])
                        .apply();
                Toast.makeText(MainActivity.this,
                        String.format("Saved %s = 0x%02X / 0x%02X", curFunc, list[i][0], list[i][1]),
                        Toast.LENGTH_LONG).show();
                status.setText("Saved " + curFunc + ". Now pick the next key above.");
            }
        });
        save.setMinHeight(dp(64));
        root.addView(save);

        status = new TextView(this);
        status.setPadding(0, dp(12), 0, 0);
        root.addView(status);

        setContentView(sv);
    }
}
