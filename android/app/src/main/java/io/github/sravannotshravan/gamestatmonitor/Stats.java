package io.github.sravannotshravan.gamestatmonitor;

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

        Reading(float value, float max, String note) {
            this.value = value;
            this.max = max;
            this.note = note;
        }

        boolean known() {
            return !Float.isNaN(value);
        }
    }

    private static final Reading MISSING = new Reading(Float.NaN, Float.NaN, "Not sent by this PC version");

    String time = "";
    String game;
    long seconds;
    private Map<String, Reading> readings = new HashMap<>();
    private final Map<String, ArrayDeque<Float>> history = new HashMap<>();
    final ArrayDeque<Float> frames = new ArrayDeque<>();
    private float framesMs;
    private int quiet;

    Reading get(String id) {
        Reading r = readings.get(id);
        return r == null ? MISSING : r;
    }

    ArrayDeque<Float> history(String id) {
        return history.computeIfAbsent(id, k -> new ArrayDeque<>());
    }

    void read(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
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
            Reading v = new Reading((float) r.optDouble("value"), (float) r.optDouble("max"), r.optString("note"));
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
