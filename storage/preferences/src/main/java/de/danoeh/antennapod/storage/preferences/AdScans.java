package de.danoeh.antennapod.storage.preferences;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import de.danoeh.antennapod.model.feed.Feed;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;

public final class AdScans {
    private static final String TAG = "AdScans";
    private static final String PREF_NAME = "antennapod_plus_scans";
    private static final String WRONG_PREF_NAME = "antennapod_plus_scans_wrong";
    private static final String SWAPPED_PREF_NAME = "antennapod_plus_scans_swapped";
    private static final String HINTS_PREF_NAME = "antennapod_plus_scans_hints";
    public static final String SEP = "\u0001";
    public static final long MATCH_MS = 1000;

    private static Context appContext;

    public static class Range {
        public final long start;
        public final long end;
        public final int kind;

        Range(long start, long end, int kind) {
            this.start = start;
            this.end = end;
            this.kind = kind;
        }
    }

    public static class Scan {
        public final String url;
        public final long durationMs;
        public final List<Range> ranges;

        Scan(String url, long durationMs, List<Range> ranges) {
            this.url = url;
            this.durationMs = durationMs;
            this.ranges = ranges;
        }
    }

    private AdScans() {
    }

    public static void init(Context context) {
        appContext = context.getApplicationContext();
    }

    private static SharedPreferences prefs(String name) {
        return appContext.getSharedPreferences(name, Context.MODE_PRIVATE);
    }

    public static String key(String feedUrl, String guid) {
        return feedUrl + SEP + guid;
    }

    public static String keyOf(FeedItem item) {
        if (item == null) {
            return null;
        }
        Feed feed = item.getFeed();
        if (feed == null || feed.getDownloadUrl() == null) {
            return null;
        }
        FeedMedia media = item.getMedia();
        String guid = item.getItemIdentifier();
        if (guid == null || guid.isEmpty()) {
            guid = media != null && media.getDownloadUrl() != null ? media.getDownloadUrl() : item.getTitle();
        }
        return guid == null ? null : key(feed.getDownloadUrl(), guid);
    }

    public static void store(String key, JSONObject change, String server) throws JSONException {
        if (appContext == null) {
            return;
        }
        JSONObject value = new JSONObject();
        String url = change.optString("url", "");
        value.put("url", url.isEmpty() || "null".equals(url) ? JSONObject.NULL : trimSlash(server) + url);
        value.put("durationMs", change.optLong("durationMs", 0));
        JSONArray ranges = new JSONArray();
        JSONArray incoming = change.optJSONArray("ranges");
        for (int i = 0; incoming != null && i < incoming.length(); i++) {
            JSONObject range = incoming.getJSONObject(i);
            JSONObject out = new JSONObject();
            out.put("start", range.getLong("start"));
            out.put("end", range.getLong("end"));
            out.put("kind", kindOf(range.optString("kind")));
            ranges.put(out);
        }
        value.put("ranges", ranges);
        prefs(PREF_NAME).edit().putString(key, value.toString()).apply();
    }

    public static Scan get(String key) {
        if (appContext == null || key == null) {
            return null;
        }
        String raw = prefs(PREF_NAME).getString(key, null);
        if (raw == null) {
            return null;
        }
        try {
            JSONObject value = new JSONObject(raw);
            List<Range> ranges = new ArrayList<>();
            JSONArray array = value.getJSONArray("ranges");
            for (int i = 0; i < array.length(); i++) {
                JSONObject range = array.getJSONObject(i);
                ranges.add(new Range(range.getLong("start"), range.getLong("end"), range.getInt("kind")));
            }
            String url = value.isNull("url") ? null : value.getString("url");
            return new Scan(url, value.getLong("durationMs"), ranges);
        } catch (JSONException e) {
            Log.e(TAG, Log.getStackTraceString(e));
            return null;
        }
    }

    public static Scan get(FeedItem item) {
        return get(keyOf(item));
    }

    public static boolean matches(Scan scan, long durationMs) {
        return scan != null && scan.durationMs > 0 && durationMs > 0
                && Math.abs(scan.durationMs - durationMs) <= MATCH_MS;
    }

    public static String downloadUrl(FeedMedia media) {
        if (media == null || appContext == null) {
            return null;
        }
        Scan scan = get(media.getItem());
        return scan != null ? scan.url : null;
    }

    public static void addWrong(String key, long start, long end) {
        if (appContext == null || key == null) {
            return;
        }
        SharedPreferences wrong = prefs(WRONG_PREF_NAME);
        try {
            JSONArray list = new JSONArray(wrong.getString(key, "[]"));
            JSONObject range = new JSONObject();
            range.put("start", start);
            range.put("end", end);
            list.put(range);
            wrong.edit().putString(key, list.toString()).apply();
        } catch (JSONException e) {
            Log.e(TAG, Log.getStackTraceString(e));
        }
        Scan scan = get(key);
        if (scan == null) {
            return;
        }
        try {
            JSONObject value = new JSONObject(prefs(PREF_NAME).getString(key, "{}"));
            JSONArray kept = new JSONArray();
            for (Range range : scan.ranges) {
                if (range.start == start && range.end == end) {
                    continue;
                }
                JSONObject out = new JSONObject();
                out.put("start", range.start);
                out.put("end", range.end);
                out.put("kind", range.kind);
                kept.put(out);
            }
            value.put("ranges", kept);
            prefs(PREF_NAME).edit().putString(key, value.toString()).apply();
        } catch (JSONException e) {
            Log.e(TAG, Log.getStackTraceString(e));
        }
    }

    public static void addHint(String key, long at) {
        if (appContext == null || key == null) {
            return;
        }
        SharedPreferences hints = prefs(HINTS_PREF_NAME);
        try {
            JSONArray list = new JSONArray(hints.getString(key, "[]"));
            JSONObject hint = new JSONObject();
            hint.put("at", at);
            list.put(hint);
            hints.edit().putString(key, list.toString()).apply();
        } catch (JSONException e) {
            Log.e(TAG, Log.getStackTraceString(e));
        }
    }

    public static Map<String, JSONArray> getHints() {
        return readLists(HINTS_PREF_NAME);
    }

    public static void clearHints(Iterable<String> keys) {
        SharedPreferences.Editor editor = prefs(HINTS_PREF_NAME).edit();
        for (String key : keys) {
            editor.remove(key);
        }
        editor.apply();
    }

    private static Map<String, JSONArray> readLists(String name) {
        Map<String, JSONArray> result = new HashMap<>();
        if (appContext == null) {
            return result;
        }
        for (Map.Entry<String, ?> entry : prefs(name).getAll().entrySet()) {
            try {
                result.put(entry.getKey(), new JSONArray(String.valueOf(entry.getValue())));
            } catch (JSONException e) {
                Log.e(TAG, Log.getStackTraceString(e));
            }
        }
        return result;
    }

    public static Map<String, JSONArray> getWrong() {
        Map<String, JSONArray> result = new HashMap<>();
        if (appContext == null) {
            return result;
        }
        for (Map.Entry<String, ?> entry : prefs(WRONG_PREF_NAME).getAll().entrySet()) {
            try {
                result.put(entry.getKey(), new JSONArray(String.valueOf(entry.getValue())));
            } catch (JSONException e) {
                Log.e(TAG, Log.getStackTraceString(e));
            }
        }
        return result;
    }

    public static void clearWrong(Iterable<String> keys) {
        SharedPreferences.Editor editor = prefs(WRONG_PREF_NAME).edit();
        for (String key : keys) {
            editor.remove(key);
        }
        editor.apply();
    }

    public static boolean isSwapped(String key) {
        return appContext != null && key != null && prefs(SWAPPED_PREF_NAME).getBoolean(key, false);
    }

    public static void setSwapped(String key) {
        if (appContext != null && key != null) {
            prefs(SWAPPED_PREF_NAME).edit().putBoolean(key, true).apply();
        }
    }

    private static int kindOf(String kind) {
        if ("intro".equals(kind)) {
            return AdSkipPreferences.KIND_INTRO;
        } else if ("outro".equals(kind)) {
            return AdSkipPreferences.KIND_OUTRO;
        }
        return AdSkipPreferences.KIND_AD;
    }

    private static String trimSlash(String server) {
        if (server == null) {
            return "";
        }
        return server.endsWith("/") ? server.substring(0, server.length() - 1) : server;
    }
}
