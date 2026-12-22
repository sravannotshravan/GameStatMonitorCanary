package io.github.sravannotshravan.gamestatmonitor;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.DisplayCutout;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** The dark dashboard, in the PC version's colours. Redrawn only when something new arrives. */
final class DashboardView extends View {
    private static final int BG = 0xFF080A0D, PANEL = 0xFF111419, EDGE = 0xFF20252D, TEXT = 0xFFE8ECF1, DIM = 0xFF8D96A3, FAINT = 0xFF6B7482;
    private static final int GOOD = 0xFF4ADE80, WARN = 0xFFFAB005, HOT = 0xFFF85149;
    private static final int FPS = 0xFF38BDF8, GPU = 0xFF76B900, CPU = 0xFFFF8A3D, MEM = 0xFFA78BFA, PWR = 0xFFF472B6, LAT = 0xFFFACC15;

    final Stats stats = new Stats();
    private final Runnable changePc;
    private Link.State state = Link.State.CONNECTING;
    private String why = "";

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Paint image = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF box = new RectF();
    private final Map<String, Bitmap> logos = new HashMap<>();
    private final RectF change = new RectF();
    private int insetL, insetT, insetR, insetB;
    private float u; // 1% of the height, the unit for everything

    DashboardView(Context c, Runnable changePc) {
        super(c);
        this.changePc = changePc;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeJoin(Paint.Join.ROUND);
        setBackgroundColor(BG);
        setClickable(true);
        for (String b : new String[] {"nvidia", "amd", "intel"}) {
            try (InputStream in = c.getAssets().open(b + ".png")) {
                logos.put(b, BitmapFactory.decodeStream(in));
            } catch (IOException e) {
                // The tile then shows its name only.
            }
        }
    }

    void setState(Link.State s, String reason) {
        state = s;
        why = reason;
        refresh();
    }

    void refresh() {
        String d = state != Link.State.CONNECTED ? title() + ". " + why
                : "FPS " + num("fps", 0) + ", GPU " + num("gpu_load", 0) + "%, CPU " + num("cpu_load", 0) + "%";
        setContentDescription(d);
        invalidate();
    }

    private String title() {
        return state == Link.State.CONNECTING ? "Connecting to your PC…" : "PC disconnected";
    }

    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            DisplayCutout c = insets.getDisplayCutout();
            insetL = c == null ? 0 : c.getSafeInsetLeft();
            insetT = c == null ? 0 : c.getSafeInsetTop();
            insetR = c == null ? 0 : c.getSafeInsetRight();
            insetB = c == null ? 0 : c.getSafeInsetBottom();
            invalidate();
        }
        return insets;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_UP && change.contains(e.getX(), e.getY())) {
            performClick();
            changePc.run();
        }
        return true;
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    @Override
    protected void onDraw(Canvas c) {
        RectF r = new RectF(insetL, insetT, getWidth() - insetR, getHeight() - insetB);
        u = Math.min(r.height() / 100, r.width() / 160);
        r.inset(u * 1.5f, u * 1.5f);
        float gap = u * 1.4f;
        header(c, new RectF(r.left, r.top, r.right, r.top + u * 10));
        float top = r.top + u * 10 + gap;
        if (state != Link.State.CONNECTED || stats.time.isEmpty()) {
            notice(c, new RectF(r.left, top, r.right, r.bottom));
            return;
        }
        float h = r.bottom - top - gap * 2;
        float mid = top + h * 0.44f;
        float split = r.left + r.width() * 0.42f;
        fps(c, new RectF(r.left, top, split, mid));
        frameTimes(c, new RectF(split + gap, top, r.right, mid));

        float th = h * 0.28f;
        for (int row = 0; row < 2; row++) {
            for (int col = 0; col < 4; col++) {
                float w = (r.width() - gap * 3) / 4;
                float x = r.left + col * (w + gap);
                float y = mid + gap + row * (th + gap);
                tile(c, new RectF(x, y, x + w, y + th), row * 4 + col);
            }
        }
    }

    private void tile(Canvas c, RectF r, int i) {
        switch (i) {
            case 0: tile(c, r, "GPU load", "gpu_load", 0, "%", GPU, 100, 0, 0); break;
            case 1: tile(c, r, "GPU temperature", "gpu_temp", 0, "°C", GPU, 100, 75, 85); break;
            case 2: tile(c, r, "GPU power", "gpu_power", 0, "W", PWR, 0, 0, 0); break;
            case 3: tile(c, r, "VRAM", "vram", 1, "GB", MEM, 0, 0, 0); break;
            case 4: tile(c, r, "CPU load", "cpu_load", 0, "%", CPU, 100, 0, 0); break;
            case 5: tile(c, r, "CPU temperature", "cpu_temp", 0, "°C", CPU, 105, 80, 92); break;
            case 6: tile(c, r, "System RAM", "ram", 1, "GB", MEM, 0, 0, 0); break;
            default: tile(c, r, "Display latency", "latency", 1, "ms", LAT, 0, 0, 0);
        }
    }

    // ---------------------------------------------------------------- panes

    private void header(Canvas c, RectF r) {
        panel(c, r);
        float mid = r.centerY();
        String label = "Change PC";
        style(u * 3, DIM, false);
        float w = text.measureText(label) + u * 4;
        change.set(r.right - w - u * 1.5f, r.top + u * 1.2f, r.right - u * 1.5f, r.bottom - u * 1.2f);
        fill.setColor(EDGE);
        c.drawRoundRect(change, u, u, fill);
        text(c, label, change.centerX(), mid, Paint.Align.CENTER, u * 3, TEXT, false, w);
        change.inset(-u * 1.5f, -u * 1.5f); // easier to hit

        boolean on = state == Link.State.CONNECTED;
        float x = r.right - w - u * 5;
        if (on) x -= text(c, stats.time, x, mid, Paint.Align.RIGHT, u * 5, TEXT, true, r.width()) + u * 3;
        String s = on ? "Connected" : state == Link.State.CONNECTING ? "Connecting" : "Disconnected";
        x -= text(c, s, x, mid, Paint.Align.RIGHT, u * 3, DIM, false, r.width());
        fill.setColor(on ? GOOD : state == Link.State.CONNECTING ? WARN : HOT);
        c.drawCircle(x - u * 1.6f, mid, u * 0.8f, fill);

        float left = r.left + u * 2.5f;
        float room = x - u * 5 - left;
        Bitmap icon = on ? stats.icon() : null;
        if (icon != null) {
            float side = u * 7;
            box.set(left - u, mid - side / 2, left - u + side, mid + side / 2);
            c.drawBitmap(icon, null, box, image);
            left += side + u;
            room -= side + u;
        }
        String title = !on ? "Game Stat Monitor" : stats.game == null ? "Waiting for a game…" : stats.game;
        String up = on && stats.game != null
                ? String.format(Locale.ROOT, "%02d:%02d:%02d", stats.seconds / 3600, stats.seconds / 60 % 60, stats.seconds % 60) : "";
        float tw = text(c, title, left, mid, Paint.Align.LEFT, u * 4.6f, TEXT, false, room - (up.isEmpty() ? 0 : u * 18));
        text(c, up, left + tw + u * 3, mid, Paint.Align.LEFT, u * 3, FAINT, true, u * 20);
    }

    /** Fills the dashboard's place while there is nothing live to show. */
    private void notice(Canvas c, RectF r) {
        panel(c, r);
        float y = r.centerY();
        boolean lost = state == Link.State.LOST;
        String t = state == Link.State.CONNECTED ? "Connected. Waiting for stats…" : title();
        text(c, t, r.centerX(), y - u * 9, Paint.Align.CENTER, u * 9, lost ? HOT : TEXT, false, r.width() - u * 6);
        if (!lost) return;
        text(c, why, r.centerX(), y + u * 1.5f, Paint.Align.CENTER, u * 4.4f, TEXT, false, r.width() - u * 6);
        text(c, "Trying again by itself. The PC sends stats while its dashboard, overlay or settings are open.",
                r.centerX(), y + u * 9, Paint.Align.CENTER, u * 3.4f, DIM, false, r.width() - u * 6);
        text(c, "Check that both are on the same Wi-Fi and the address hasn't changed.",
                r.centerX(), y + u * 14.5f, Paint.Align.CENTER, u * 3.4f, DIM, false, r.width() - u * 6);
    }

    private void fps(Canvas c, RectF r) {
        panel(c, r);
        float pad = u * 2.2f;
        Stats.Reading f = stats.get("fps");
        float title = r.top + pad + u * 1.4f;
        float tw = text(c, "FPS", r.left + pad, title, Paint.Align.LEFT, u * 3, DIM, false, r.width());
        if (f.known()) text(c, f.note, r.right - pad, title, Paint.Align.RIGHT, u * 2.8f, FAINT, false, r.width() - pad * 3 - tw);
        float top = r.top + pad + u * 4;
        float split = r.left + r.width() * 0.5f;
        float cy = (top + r.bottom - pad) / 2;
        if (f.known()) {
            float size = Math.min(u * 21, (split - r.left - pad * 2) / 1.85f); // three digits fit
            text(c, num("fps", 0), r.left + pad, cy, Paint.Align.LEFT, size, f.value >= 55 ? FPS : f.value >= 30 ? WARN : HOT, true, split - r.left - pad);
        } else {
            text(c, "--", r.left + pad, cy - u * 3, Paint.Align.LEFT, u * 14, FAINT, true, split - r.left);
            wrapped(c, f.note, r.left + pad, cy + u * 5.5f, split - r.left - pad * 2, u * 2.9f);
        }
        String[][] rows = {{"1% low", "low1", "fps"}, {"0.1% low", "low01", "fps"}, {"Frame time", "frame_time", "ms"}};
        float step = (r.bottom - pad - top) / rows.length;
        for (int i = 0; i < rows.length; i++) {
            float y = top + step * (i + 0.5f);
            if (i > 0) {
                line.setColor(EDGE);
                line.setStrokeWidth(Math.max(1, u * 0.2f));
                c.drawLine(split, top + step * i, r.right - pad, top + step * i, line);
            }
            Stats.Reading v = stats.get(rows[i][1]);
            float room = r.right - pad - split;
            if (v.known()) {
                float unit = text(c, rows[i][2], r.right - pad, y + u * 0.4f, Paint.Align.RIGHT, u * 2.8f, DIM, false, room);
                float vw = text(c, num(rows[i][1], 1), r.right - pad - unit - u, y, Paint.Align.RIGHT, u * 4.4f, TEXT, true, room);
                text(c, rows[i][0], split, y, Paint.Align.LEFT, u * 3, DIM, false, room - unit - vw - u * 2);
            } else {
                // The big number already gives the reason when there are no frames at all.
                boolean own = f.known();
                text(c, rows[i][0], split, own ? y - u * 1.7f : y, Paint.Align.LEFT, u * 3, DIM, false, room);
                text(c, "--", r.right - pad, y, Paint.Align.RIGHT, u * 4.4f, FAINT, true, room);
                if (own) text(c, v.note, split, y + u * 1.9f, Paint.Align.LEFT, u * 2.6f, FAINT, false, room - u * 6);
            }
        }
    }

    private void frameTimes(Canvas c, RectF r) {
        panel(c, r);
        float pad = u * 2.2f;
        float title = r.top + pad + u * 1.4f;
        text(c, "FRAME TIME · LAST 6 S", r.left + pad, title, Paint.Align.LEFT, u * 3, DIM, false, r.width() * 0.5f);
        RectF g = new RectF(r.left + pad, r.top + pad + u * 4, r.right - pad, r.bottom - pad);
        int n = stats.frames.size();
        if (n < 2) {
            Stats.Reading f = stats.get("low1"); // needs the same frames
            text(c, f.known() ? "No frames yet" : f.note, g.centerX(), g.centerY(), Paint.Align.CENTER, u * 3.4f, FAINT, false, g.width());
            return;
        }
        float[] v = new float[n];
        int i = 0;
        for (float f : stats.frames) v[i++] = f;
        float[] sorted = v.clone();
        Arrays.sort(sorted);
        float median = sorted[n / 2], peak = sorted[n - 1];
        // Scaled like the PC's graph: one long hitch must not flatten everything else.
        float p99 = sorted[Math.min(n * 99 / 100, n - 1)];
        float top = Math.min(Math.max(Math.max(p99 * 1.5f, median * 2), 4), peak * 1.1f);
        text(c, String.format(Locale.ROOT, "median %.1f ms · max %.1f ms", median, peak), r.right - pad, title, Paint.Align.RIGHT, u * 2.8f, FAINT, false, r.width() * 0.5f);
        // At most one point per 2 pixels, each the worst of its frames, so spikes stay visible.
        int cols = Math.min(n, (int) (g.width() / 2));
        float[] p = new float[cols];
        for (int k = 0; k < cols; k++) {
            int a = (int) ((long) k * n / cols), b = Math.max(a + 1, (int) ((long) (k + 1) * n / cols));
            for (int j = a; j < b; j++) p[k] = Math.max(p[k], v[j]);
        }
        graph(c, g, p, cols, top, FPS);
        float last = Float.MAX_VALUE;
        float[] marks = {33.333f, 16.667f, 8.333f, 6.944f};
        String[] names = {"30 fps", "60 fps", "120 fps", "144 fps"};
        for (int k = 0; k < marks.length; k++) {
            if (marks[k] >= top) continue;
            float y = g.bottom - marks[k] / top * g.height();
            line.setColor(0xFF3C424C);
            line.setStrokeWidth(Math.max(1, u * 0.2f));
            c.drawLine(g.left, y, g.right, y, line);
            if (Math.abs(y - last) >= u * 3) {
                style(u * 2.5f, DIM, false);
                float ly = y - u * 1.85f < g.top ? y + u * 1.85f : y - u * 1.85f; // under the line when the title is above it
                fill.setColor(0xD9111419); // keeps the label readable over the line
                c.drawRoundRect(g.left, ly - u * 1.55f, g.left + text.measureText(names[k]) + u * 1.6f, ly + u * 1.55f, u * 0.6f, u * 0.6f, fill);
                text(c, names[k], g.left + u * 0.8f, ly, Paint.Align.LEFT, u * 2.5f, DIM, false, g.width());
                last = y;
            }
        }
    }

    private void tile(Canvas c, RectF r, String title, String id, int digits, String unit, int color, float top, float warn, float hot) {
        panel(c, r);
        float pad = u * 1.8f;
        Stats.Reading v = stats.get(id);
        float y = r.top + pad + u * 2.2f;
        float w;
        if (v.known()) {
            boolean full = id.endsWith("ram") && v.max > 0; // memory warns near its limit
            float level = full ? v.value / v.max * 100 : v.value;
            int col = full ? level >= 95 ? HOT : level >= 85 ? WARN : TEXT
                    : hot > 0 ? level >= hot ? HOT : level >= warn ? WARN : GOOD : TEXT;
            w = text(c, unit, r.right - pad, y + u * 0.6f, Paint.Align.RIGHT, u * 2.8f, DIM, false, r.width());
            w += u * 0.6f + text(c, num(id, digits), r.right - pad - w - u * 0.6f, y, Paint.Align.RIGHT, u * 6, col, true, r.width());
        } else {
            w = text(c, "--", r.right - pad, y, Paint.Align.RIGHT, u * 6, FAINT, true, r.width());
        }
        float x = r.left + pad;
        Bitmap logo = logos.get(v.brand);
        if (logo != null) {
            // The same area for each, so a wide logo doesn't look bigger than a square one.
            float shape = (float) logo.getWidth() / logo.getHeight();
            float h = (float) Math.sqrt(u * u * 22 / shape), lw = h * shape;
            box.set(x, y - h / 2, x + lw, y + h / 2);
            c.drawBitmap(logo, null, box, image);
            x += lw + u * 1.4f;
        }
        text(c, title, x, y, Paint.Align.LEFT, u * 2.9f, DIM, false, r.right - pad * 2 - w - x);
        if (!v.known()) {
            wrapped(c, v.note, r.left + pad, y + u * 5.6f, r.width() - pad * 2, u * 2.7f);
            return;
        }
        text(c, v.note, r.left + pad, y + u * 5, Paint.Align.LEFT, u * 2.6f, FAINT, false, r.width() - pad * 2);
        RectF g = new RectF(r.left + pad, y + u * 7.4f, r.right - pad, r.bottom - pad);
        if (g.height() < u * 2) return;
        ArrayDeque<Float> h = stats.history(id);
        float[] p = new float[h.size()];
        float peak = 0;
        int i = 0;
        for (float f : h) {
            p[i++] = f;
            if (f > peak) peak = f;
        }
        graph(c, g, p, Stats.HISTORY, top > 0 ? top : v.max > 0 ? v.max : Math.max(peak, 0.001f) * 1.15f, color);
    }

    // ---------------------------------------------------------------- drawing

    private void panel(Canvas c, RectF r) {
        fill.setColor(PANEL);
        c.drawRoundRect(r, u * 1.4f, u * 1.4f, fill);
        line.setColor(EDGE);
        line.setStrokeWidth(Math.max(1, u * 0.2f));
        c.drawRoundRect(r, u * 1.4f, u * 1.4f, line);
    }

    /** Newest value at the right edge. Missing values leave a gap. */
    private void graph(Canvas c, RectF g, float[] v, int slots, float top, int color) {
        if (v.length < 2) return;
        float step = g.width() / (Math.max(slots, v.length) - 1);
        float x0 = g.right - step * (v.length - 1);
        fill.setShader(new LinearGradient(0, g.top, 0, g.bottom, color & 0x59FFFFFF, color & 0x05FFFFFF, Shader.TileMode.CLAMP));
        line.setColor(color);
        line.setStrokeWidth(Math.max(2, u * 0.4f));
        for (int i = 0; i < v.length; ) {
            if (Float.isNaN(v[i])) {
                i++;
                continue;
            }
            int from = i;
            path.rewind();
            for (; i < v.length && !Float.isNaN(v[i]); i++) {
                float x = x0 + i * step, y = g.bottom - Math.max(0, Math.min(1, v[i] / top)) * g.height();
                if (i == from) path.moveTo(x, y); else path.lineTo(x, y);
            }
            c.drawPath(path, line);
            path.lineTo(x0 + (i - 1) * step, g.bottom);
            path.lineTo(x0 + from * step, g.bottom);
            path.close();
            c.drawPath(path, fill);
        }
        fill.setShader(null);
    }

    private void style(float size, int color, boolean mono) {
        text.setTextSize(size);
        text.setColor(color);
        text.setTypeface(mono ? Typeface.MONOSPACE : Typeface.DEFAULT);
    }

    /** One line, vertically centred on y and cut with an ellipsis at room. Returns its width. */
    private float text(Canvas c, String s, float x, float y, Paint.Align align, float size, int color, boolean mono, float room) {
        style(size, color, mono);
        String cut = TextUtils.ellipsize(s, text, Math.max(room, 0), TextUtils.TruncateAt.END).toString();
        text.setTextAlign(align);
        c.drawText(cut, x, y - (text.ascent() + text.descent()) / 2, text);
        text.setTextAlign(Paint.Align.LEFT);
        return text.measureText(cut);
    }

    /** Up to three lines, broken at spaces, for the reason a reading is missing. */
    private void wrapped(Canvas c, String s, float x, float y, float room, float size) {
        style(size, DIM, false);
        for (int row = 0; row < 3 && !s.isEmpty(); row++) {
            int n = text.breakText(s, true, room, null);
            int space = n < s.length() ? s.lastIndexOf(' ', n) : -1;
            if (space > 0 && row < 2) n = space;
            text(c, row < 2 ? s.substring(0, n) : s, x, y + row * size * 1.25f, Paint.Align.LEFT, size, DIM, false, room);
            s = s.substring(n).trim();
        }
    }

    private String num(String id, int digits) {
        Stats.Reading r = stats.get(id);
        return r.known() ? String.format(Locale.ROOT, "%." + digits + "f", r.value) : "--";
    }
}
