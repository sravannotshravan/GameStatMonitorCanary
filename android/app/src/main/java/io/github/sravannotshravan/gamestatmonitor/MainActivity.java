package io.github.sravannotshravan.gamestatmonitor;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONException;

/** Pairs with the PC once, then shows its stats. */
public final class MainActivity extends Activity {
    private static final int TEXT = 0xFFE8ECF1;
    private static final int DIM = 0xFF9AA3B0;
    private static final int HINT = 0xFF565E6B; // clearly not something already typed in
    private static final int RED = 0xFFF87171;

    private static final int SCAN = 1;

    private SharedPreferences prefs;
    private DashboardView dashboard; // null while the pairing page is shown
    private Link link;
    private boolean started;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("pc", MODE_PRIVATE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getWindow().getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        if (paired()) showDashboard(); else showPairing(null);
    }

    private boolean paired() {
        return prefs.contains("address") && prefs.contains("code");
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        connect();
    }

    @Override
    protected void onStop() {
        started = false;
        disconnect(); // nothing runs while the app is out of sight
        super.onStop();
    }

    private void connect() {
        disconnect();
        if (!started || dashboard == null) return;
        Link[] me = new Link[1];
        Link l = new Link(prefs.getString("address", ""), prefs.getString("code", ""), new Link.Listener() {
            @Override
            public void onState(Link.State state, String why) {
                runOnUiThread(() -> {
                    if (link != me[0]) return; // from a connection already given up
                    if (state == Link.State.WRONG_CODE) showPairing(getString(R.string.wrong_code));
                    else dashboard.setState(state, why);
                });
            }

            @Override
            public void onMessage(String json) {
                runOnUiThread(() -> {
                    if (link != me[0]) return;
                    try {
                        dashboard.stats.read(json);
                    } catch (JSONException e) {
                        return; // keep the last good one
                    }
                    dashboard.refresh();
                });
            }
        });
        me[0] = l;
        link = l;
        l.start();
    }

    private void disconnect() {
        if (link != null) link.close();
        link = null;
    }

    private void showDashboard() {
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        dashboard = new DashboardView(this, () -> showPairing(null));
        setContentView(dashboard);
        bars(false);
        connect();
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus && dashboard != null) bars(false); // older Androids bring them back
    }

    @SuppressWarnings("deprecation") // the flags are for Android 10 and older
    private void bars(boolean show) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c == null) return;
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            if (show) c.show(WindowInsets.Type.systemBars()); else c.hide(WindowInsets.Type.systemBars());
        } else {
            getWindow().getDecorView().setSystemUiVisibility(show ? 0
                    : View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    // ---------------------------------------------------------------- pairing page

    private void showPairing(String error) {
        disconnect();
        dashboard = null;
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(24);
        page.setPadding(pad, pad, pad, pad);
        page.addView(label(getString(R.string.pair_title), 24, TEXT, 0));
        page.addView(label(getString(R.string.pair_help), 15, DIM, 8));

        Button scan = new Button(this);
        scan.setText(R.string.scan);
        scan.setOnClickListener(v -> startActivityForResult(new Intent(this, ScanActivity.class), SCAN));
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        at.topMargin = dp(16);
        page.addView(scan, at);
        page.addView(label(getString(R.string.or_type), 15, DIM, 8));

        TextView problem = label(error == null ? "" : error, 15, RED, 12);
        problem.setVisibility(error == null ? View.GONE : View.VISIBLE);
        problem.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        page.addView(problem);

        EditText address = field(page, R.string.address, R.string.address_hint, prefs.getString("address", ""));
        address.setInputType(InputType.TYPE_CLASS_PHONE); // digits, dots and a colon
        address.setImeOptions(EditorInfo.IME_ACTION_NEXT | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        EditText code = field(page, R.string.code, R.string.code_hint, "");
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        code.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);

        LinearLayout buttons = new LinearLayout(this);
        Button go = new Button(this);
        go.setText(R.string.connect);
        buttons.addView(go);
        if (paired()) {
            Button cancel = new Button(this);
            cancel.setText(R.string.cancel);
            cancel.setOnClickListener(v -> showDashboard());
            buttons.addView(cancel);
        }
        LinearLayout.LayoutParams row = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        row.topMargin = dp(16);
        page.addView(buttons, row);
        page.addView(label(getString(R.string.experimental), 13, DIM, 16));

        Runnable submit = () -> {
            String a = Link.cleanAddress(address.getText().toString());
            String c = Link.cleanCode(code.getText().toString());
            if (a == null || c == null) {
                problem.setText(a == null ? R.string.bad_address : R.string.bad_code);
                problem.setVisibility(View.VISIBLE);
                return;
            }
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(code.getWindowToken(), 0);
            pair(a, c);
        };
        go.setOnClickListener(v -> submit.run());
        code.setOnEditorActionListener((v, action, event) -> {
            submit.run();
            return true;
        });

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(page);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            scroll.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return insets;
            });
        } else {
            scroll.setFitsSystemWindows(true);
        }
        setContentView(scroll);
        bars(true);
    }

    private void pair(String address, String code) {
        prefs.edit().putString("address", address).putString("code", code).apply();
        showDashboard();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request != SCAN || result != RESULT_OK || data == null) return;
        String[] p = Link.fromQr(String.valueOf(data.getStringExtra(ScanActivity.TEXT)));
        if (p != null) pair(p[0], p[1]);
    }

    private EditText field(LinearLayout page, int name, int hint, String value) {
        TextView l = label(getString(name), 14, DIM, 16);
        EditText e = new EditText(this);
        e.setId(View.generateViewId());
        l.setLabelFor(e.getId());
        e.setHint(hint);
        e.setHintTextColor(HINT);
        e.setText(value);
        e.setTextSize(20);
        e.setTextColor(TEXT);
        e.setSingleLine(true);
        page.addView(l);
        page.addView(e, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return e;
    }

    private TextView label(String text, int size, int color, int top) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setPadding(0, dp(top), 0, 0);
        return t;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
