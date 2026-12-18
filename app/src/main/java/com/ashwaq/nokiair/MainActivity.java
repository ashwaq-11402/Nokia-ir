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
import android.view.MotionEvent;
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

    // Order matters: the brand tables below follow this order.
    private static final String[] KEYS = {"POWER", "SOURCE", "MUTE", "VOL+", "VOL-",
            "UP", "DOWN", "LEFT", "RIGHT", "OK", "BACK", "HOME", "MENU",
            "HDMI1", "HDMI2", "HDMI3"};

    private static final String[] BRANDS = {"Samsung", "LG", "Sony", "Toshiba", "TCL-style (test)", "Other (find codes)"};
    private static final int TCL = 4;
    private static final int OTHER = 5;

    // Power codes for the quick test: name, protocol, address, command.
    private static final Object[][] POWER_TEST = {
            {"Samsung", 1, 0x07, 0x02},
            {"LG", 0, 0x04, 0x08},
            {"Sony", 2, 0x01, 0x15},
            {"Toshiba", 0, 0x40, 0x12},
            {"TCL-style A", 3, 0xC7EA, 0x17},
            {"TCL-style B", 3, 0xC7EA, 0x97},
    };

    // -1 means "this brand has no direct code for that key".
    private static final int[] SAMSUNG = {0x02, 0x01, 0x0F, 0x07, 0x0B,
            0x60, 0x61, 0x65, 0x62, 0x68, 0x58, 0x79, 0x1A, -1, -1, -1};
    private static final int[] LG = {0x08, 0x0B, 0x09, 0x02, 0x03,
            0x40, 0x41, 0x07, 0x06, 0x44, 0x28, 0x7C, 0x43, 0xCE, 0xCC, 0xE9};
    private static final int[] SONY = {0x15, 0x25, 0x14, 0x12, 0x13,
            0x74, 0x75, 0x34, 0x33, 0x65, 0x23, 0x60, -1, -1, -1, -1};

    private static final int[] TOSHIBA = {0x12, 0x0F, 0x10, 0x1A, 0x1E,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1};

    // TCL-style test: only POWER is a guess; use the finder for the other keys.
    private static final int[] TCLK = {0x17, -1, -1, -1, -1,
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1};
    private static final int TCL_ADDR = 0xC7EA;

    private static final int PROTO_NEC = 0;
    private static final int PROTO_SAMSUNG = 1;
    private static final int PROTO_SIRC = 2;
    private static final int PROTO_NECEXT = 3;

    private static final int[] SPEEDS = {700, 400, 250};
    private static final String[] SPEED_NAMES = {"Slow", "Medium", "Fast"};

    private ConsumerIrManager ir;
    private SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private int brand = 0;
    private int speedIdx = 1;

    // Finder state (only used for "Other")
    private int[][] list = new int[0][];
    private int idx = 0;
    private boolean scanning = false;
    private String curFunc = "POWER";

    private LinearLayout finderBox;
    private TextView info;
    private TextView status;
    private Button scanBtn;
    private Button speedBtn;
    private Spinner funcSpinner;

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
            handler.postDelayed(this, SPEEDS[speedIdx]);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("codes", Context.MODE_PRIVATE);
        ir = (ConsumerIrManager) getSystemService(Context.CONSUMER_IR_SERVICE);
        brand = Math.min(prefs.getInt("brand", 0), BRANDS.length - 1);
        if (brand < 0) brand = 0;
        buildUi();
        showBrand();
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopScan();
    }

    // ---------- IR patterns ----------

    private static int[] necPattern(int addr, int cmd) {
        int[] bytes = {addr & 255, (~addr) & 255, cmd & 255, (~cmd) & 255};
        return pulseDistance(9000, 4500, bytes);
    }

    // NEC with a 16-bit address (no inverse): low address byte first.
    private static int[] necExtPattern(int addr, int cmd) {
        int[] bytes = {addr & 255, (addr >> 8) & 255, cmd & 255, (~cmd) & 255};
        return pulseDistance(9000, 4500, bytes);
    }

    private static int[] samsungPattern(int addr, int cmd) {
        int[] bytes = {addr & 255, addr & 255, cmd & 255, (~cmd) & 255};
        return pulseDistance(4500, 4500, bytes);
    }

    private static int[] pulseDistance(int headMark, int headSpace, int[] bytes) {
        int[] p = new int[68];
        int i = 0;
        p[i++] = headMark;
        p[i++] = headSpace;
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

    // Sony SIRC, 12 bit: 7 command bits then 5 address bits, sent 3 times.
    private static int[] sircPattern(int addr, int cmd) {
        int[] frame = new int[26];
        int i = 0;
        frame[i++] = 2400;
        frame[i++] = 600;
        for (int k = 0; k < 7; k++) {
            frame[i++] = ((cmd >> k) & 1) == 1 ? 1200 : 600;
            frame[i++] = 600;
        }
        for (int k = 0; k < 5; k++) {
            frame[i++] = ((addr >> k) & 1) == 1 ? 1200 : 600;
            frame[i++] = 600;
        }
        int dur = 0;
        for (int v : frame) dur += v;
        frame[25] += 45000 - dur;
        int[] p = new int[78];
        for (int f = 0; f < 3; f++) {
            System.arraycopy(frame, 0, p, f * 26, 26);
        }
        return p;
    }

    private boolean hasIr() {
        return ir != null && ir.hasIrEmitter();
    }

    private void send(int proto, int addr, int cmd) {
        if (!hasIr()) {
            toast("No IR blaster found on this phone");
            return;
        }
        try {
            if (proto == PROTO_SAMSUNG) ir.transmit(38000, samsungPattern(addr, cmd));
            else if (proto == PROTO_SIRC) ir.transmit(40000, sircPattern(addr, cmd));
            else if (proto == PROTO_NECEXT) ir.transmit(38000, necExtPattern(addr, cmd));
            else ir.transmit(38000, necPattern(addr, cmd));
        } catch (Exception e) {
            toast("IR send failed: " + e.getMessage());
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private static int keyIndex(String key) {
        for (int i = 0; i < KEYS.length; i++) {
            if (KEYS[i].equals(key)) return i;
        }
        return -1;
    }

    // ---------- Remote key press ----------

    private void press(String key) {
        int k = keyIndex(key);
        if (brand == OTHER) {
            if (!prefs.contains(key + "_a")) {
                toast(key + " not found yet. Use the finder below.");
                return;
            }
            send(PROTO_NEC, prefs.getInt(key + "_a", 0), prefs.getInt(key + "_c", 0));
            return;
        }
        if (brand == TCL) {
            int c = prefs.contains("T_" + key + "_c") ? prefs.getInt("T_" + key + "_c", 0) : TCLK[k];
            if (c < 0) {
                toast(key + " not found yet. Use the finder below.");
                return;
            }
            send(PROTO_NECEXT, TCL_ADDR, c);
            return;
        }
        int[] table;
        int proto;
        int addr;
        if (brand == 0) {
            table = SAMSUNG;
            proto = PROTO_SAMSUNG;
            addr = 0x07;
        } else if (brand == 1) {
            table = LG;
            proto = PROTO_NEC;
            addr = 0x04;
        } else if (brand == 2) {
            table = SONY;
            proto = PROTO_SIRC;
            addr = 0x01;
        } else {
            table = TOSHIBA;
            proto = PROTO_NEC;
            addr = 0x40;
        }
        int cmd = table[k];
        if (cmd < 0) {
            toast("No direct " + key + " code for this brand. Use SOURCE and the arrows.");
            return;
        }
        send(proto, addr, cmd);
    }

    // ---------- Finder (Other brand) ----------

    private void sendCurrent() {
        if (list.length == 0) return;
        int i = Math.min(Math.max(idx, 0), list.length - 1);
        send(brand == TCL ? PROTO_NECEXT : PROTO_NEC, list[i][0], list[i][1]);
    }

    private int[][] buildList(String func) {
        ArrayList<int[]> out = new ArrayList<>();
        if (brand == TCL) {
            for (int c = 0; c < 256; c++) out.add(new int[]{TCL_ADDR, c});
            return out.toArray(new int[0][]);
        }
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
            toast("Find POWER first, then the other keys");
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

    private void startScan() {
        if (list.length == 0) return;
        if (!hasIr()) {
            toast("No IR blaster found on this phone");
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

    private void runPowerTest(final int i, final TextView out) {
        if (i >= POWER_TEST.length) {
            out.setText("Test finished. If the TV reacted, pick that brand above. If not, try 'Other'.");
            return;
        }
        Object[] t = POWER_TEST[i];
        out.setText("Sent POWER for: " + t[0] + " (" + (i + 1) + " of " + POWER_TEST.length + ")");
        send((Integer) t[1], (Integer) t[2], (Integer) t[3]);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                runPowerTest(i + 1, out);
            }
        }, 3000);
    }

    private void showBrand() {
        stopScan();
        prefs.edit().putInt("brand", brand).apply();
        boolean other = brand == OTHER || brand == TCL;
        finderBox.setVisibility(other ? View.VISIBLE : View.GONE);
        if (other) loadList("POWER");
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
        if (l != null) b.setOnClickListener(l);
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

    private View spacer() {
        return new View(this);
    }

    private Button keyButton(String label, final String key, boolean repeat) {
        Button b = makeButton(label, null);
        b.setMinHeight(dp(64));
        if (!repeat) {
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    press(key);
                }
            });
        } else {
            b.setOnTouchListener(new View.OnTouchListener() {
                private Runnable repeater;

                @Override
                public boolean onTouch(View v, MotionEvent e) {
                    int a = e.getActionMasked();
                    if (a == MotionEvent.ACTION_DOWN) {
                        v.setPressed(true);
                        press(key);
                        repeater = new Runnable() {
                            @Override
                            public void run() {
                                press(key);
                                handler.postDelayed(this, 180);
                            }
                        };
                        handler.postDelayed(repeater, 450);
                        return true;
                    }
                    if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                        v.setPressed(false);
                        if (repeater != null) handler.removeCallbacks(repeater);
                        return true;
                    }
                    return false;
                }
            });
        }
        return b;
    }

    private LinearLayout keyRow(String[][] items, boolean repeat) {
        LinearLayout r = row();
        for (String[] it : items) {
            if (it == null) {
                r.addView(spacer(), weighted());
            } else {
                r.addView(keyButton(it[0], it[1], repeat), weighted());
            }
        }
        return r;
    }

    private void buildUi() {
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(32));
        sv.addView(root);

        TextView title = new TextView(this);
        title.setText("Nokia IR Remote");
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

        // ----- Brand -----
        root.addView(heading("TV brand"));
        TextView bh = new TextView(this);
        bh.setText("Pick a brand, then press POWER aimed at the TV. If nothing happens, try the next brand. "
                + "Pick 'Other' to search for codes.");
        root.addView(bh);

        Spinner brandSpinner = new Spinner(this);
        ArrayAdapter<String> bad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, BRANDS);
        bad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        brandSpinner.setAdapter(bad);
        brandSpinner.setSelection(brand);
        brandSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                brand = position;
                showBrand();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        root.addView(brandSpinner);

        final TextView testStatus = new TextView(this);
        testStatus.setPadding(0, dp(6), 0, 0);
        Button testBtn = makeButton("Quick test: try POWER of every brand", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!hasIr()) {
                    toast("No IR blaster found on this phone");
                    return;
                }
                testStatus.setText("Watch the TV. Note which brand name is shown when it reacts.");
                runPowerTest(0, testStatus);
            }
        });
        root.addView(testBtn);
        root.addView(testStatus);

        // ----- Remote -----
        root.addView(heading("Remote"));
        root.addView(keyRow(new String[][]{{"POWER", "POWER"}, {"SOURCE", "SOURCE"}, {"MUTE", "MUTE"}}, false));
        root.addView(keyRow(new String[][]{{"VOL +", "VOL+"}, {"VOL -", "VOL-"}}, true));

        TextView dh = new TextView(this);
        dh.setText("D-pad");
        dh.setTextSize(16);
        dh.setPadding(0, dp(12), 0, 0);
        root.addView(dh);
        root.addView(keyRow(new String[][]{null, {"UP", "UP"}, null}, true));
        root.addView(keyRow(new String[][]{{"LEFT", "LEFT"}, {"OK", "OK"}, {"RIGHT", "RIGHT"}}, true));
        root.addView(keyRow(new String[][]{null, {"DOWN", "DOWN"}, null}, true));
        root.addView(keyRow(new String[][]{{"BACK", "BACK"}, {"HOME", "HOME"}, {"MENU", "MENU"}}, false));
        root.addView(keyRow(new String[][]{{"HDMI 1", "HDMI1"}, {"HDMI 2", "HDMI2"}, {"HDMI 3", "HDMI3"}}, false));

        // ----- Finder -----
        finderBox = new LinearLayout(this);
        finderBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(finderBox);

        finderBox.addView(heading("Code finder"));
        TextView how = new TextView(this);
        how.setText("Turn the TV on. Aim the phone's top edge at the bottom-middle of the TV, within 1 metre. "
                + "Pick a key, press Auto-scan, and tap STOP when the TV reacts. "
                + "For Other brands, find POWER first. For TCL-style the address is fixed, so any key can be scanned.");
        finderBox.addView(how);

        funcSpinner = new Spinner(this);
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, KEYS);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        funcSpinner.setAdapter(ad);
        funcSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (brand == OTHER || brand == TCL) loadList(KEYS[position]);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        finderBox.addView(funcSpinner);

        info = new TextView(this);
        info.setTextSize(18);
        info.setTextColor(Color.BLACK);
        info.setGravity(Gravity.CENTER);
        info.setPadding(0, dp(12), 0, dp(12));
        finderBox.addView(info);

        scanBtn = makeButton("Auto-scan", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (scanning) stopScan();
                else startScan();
            }
        });
        scanBtn.setMinHeight(dp(72));
        finderBox.addView(scanBtn);

        speedBtn = makeButton("Scan speed: " + SPEED_NAMES[speedIdx], new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                speedIdx = (speedIdx + 1) % SPEEDS.length;
                speedBtn.setText("Scan speed: " + SPEED_NAMES[speedIdx]);
            }
        });
        finderBox.addView(speedBtn);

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
        finderBox.addView(step);

        Button save = makeButton("SAVE this code as the key above", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopScan();
                if (list.length == 0) return;
                int i = Math.min(Math.max(idx, 0), list.length - 1);
                if (brand == TCL) {
                    prefs.edit().putInt("T_" + curFunc + "_c", list[i][1]).apply();
                } else {
                    prefs.edit()
                            .putInt(curFunc + "_a", list[i][0])
                            .putInt(curFunc + "_c", list[i][1])
                            .apply();
                }
                Toast.makeText(MainActivity.this,
                        String.format("Saved %s = 0x%02X / 0x%02X", curFunc, list[i][0], list[i][1]),
                        Toast.LENGTH_LONG).show();
                status.setText("Saved " + curFunc + ". Now pick the next key above.");
            }
        });
        save.setMinHeight(dp(64));
        finderBox.addView(save);

        status = new TextView(this);
        status.setPadding(0, dp(12), 0, 0);
        finderBox.addView(status);

        setContentView(sv);
    }
}
