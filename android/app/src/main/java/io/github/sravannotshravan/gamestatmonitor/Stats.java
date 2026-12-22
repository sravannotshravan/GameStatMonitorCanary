package io.github.sravannotshravan.gamestatmonitor;

import android.graphics.Bitmap;
import android.util.Base64;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** What the PC last sent, and the last minute of it for the graphs. */
final class Stats {
    static final int HISTORY = 240; // 60 s at 4 a second
    static final float FRAME_WINDOW_MS = 6000;

    /** One number. NaN means the PC has no reading, and the note says why. */
    static final class Reading {
        final float value;
        final float max;
        final String note;
        /** Whose logo goes with it, or empty. */
        final String brand;

        Reading(float value, float max, String note, String brand) {
            this.value = value;
            this.max = max;
            this.note = note;
            this.brand = brand;
        }

        boolean known() {
            return !Float.isNaN(value);
        }
    }

    private static final Reading MISSING = new Reading(Float.NaN, Float.NaN, "Not sent by this PC version", "");

    String time = "";
    String game;
    long seconds;
    private Bitmap icon;
    private String iconOf;
    private Map<String, Reading> readings = new HashMap<>();
    private final Map<String, ArrayDeque<Float>> history = new HashMap<>();
    final ArrayDeque<Float> frames = new ArrayDeque<>();
    private float framesMs;
    private int quiet;

    Reading get(String id) {
        Reading r = readings.get(id);
        return r == null ? MISSING : r;
    }

    /** The running game's icon, if the PC sent one. */
    Bitmap icon() {
        return game != null && game.equals(iconOf) ? icon : null;
    }

    private void readIcon(JSONObject o) throws JSONException {
        int size = o.getInt("size");
        byte[] px;
        try {
            px = Base64.decode(o.getString("rgba"), Base64.DEFAULT);
        } catch (IllegalArgumentException e) {
            throw new JSONException("not base64");
        }
        if (size < 1 || size > 256 || px.length != size * size * 4) throw new JSONException("not an icon");
        for (int i = 0; i < px.length; i += 4) { // Android wants colours already dimmed by their opacity
            int a = px[i + 3] & 255;
            for (int k = i; k < i + 3; k++) px[k] = (byte) ((px[k] & 255) * a / 255);
        }
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        b.copyPixelsFromBuffer(ByteBuffer.wrap(px));
        icon = b;
        iconOf = o.getString("game");
    }

    ArrayDeque<Float> history(String id) {
        return history.computeIfAbsent(id, k -> new ArrayDeque<>());
    }

    void read(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
        if (o.has("icon")) {
            readIcon(o.getJSONObject("icon"));
            return;
        }
        time = o.optString("time");
        JSONObject g = o.optJSONObject("game");
        String title = g == null ? null : g.optString("title");
        if (title == null ? game != null : !title.equals(game)) {
            // Another game: don't join two games in one line.
            history.clear();
            clearFrames();
        }
        game = title;
        seconds = g == null ? 0 : g.optLong("seconds");

        Map<String, Reading> next = new HashMap<>();
        JSONObject all = o.getJSONObject("readings");
        for (java.util.Iterator<String> it = all.keys(); it.hasNext(); ) {
            String id = it.next();
            JSONObject r = all.getJSONObject(id);
            Reading v = new Reading((float) r.optDouble("value"), (float) r.optDouble("max"), r.optString("note"), r.optString("brand"));
            next.put(id, v);
            ArrayDeque<Float> h = history(id);
            h.addLast(v.value);
            if (h.size() > HISTORY) h.removeFirst();
        }
        readings = next;

        JSONArray f = o.optJSONArray("frames");
        int n = f == null ? 0 : f.length();
        quiet = n == 0 ? quiet + 1 : 0;
        if (quiet > 8) clearFrames(); // paused or minimised: an old graph would look live
        for (int i = 0; i < n; i++) {
            float ms = (float) f.optDouble(i);
            if (!(ms > 0)) continue;
            frames.addLast(ms);
            framesMs += ms;
        }
        while (framesMs > FRAME_WINDOW_MS && frames.size() > 1) framesMs -= frames.removeFirst();
    }

    private void clearFrames() {
        frames.clear();
        framesMs = 0;
    }
}
