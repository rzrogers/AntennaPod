package de.danoeh.antennapod.ui.screen.plussync;

import android.content.Context;
import android.text.TextUtils;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import de.danoeh.antennapod.R;
import de.danoeh.antennapod.model.feed.Feed;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.storage.preferences.AdScans;
import de.danoeh.antennapod.storage.preferences.AdSkipPreferences;
import de.danoeh.antennapod.storage.preferences.PlusSyncSettings;
import de.danoeh.antennapod.ui.common.DateFormatter;

public final class PlusSummaries {
    private static final String TAG = "PlusSummaries";
    private static final String DIR = "plus_summaries";
    private static final int BACKLOG_MAX = 10;

    private PlusSummaries() {
    }

    static void store(Context context, JSONObject change) {
        try {
            String name;
            Object value;
            if ("show".equals(change.optString("kind"))) {
                name = "s" + hash(change.getString("url"));
                JSONObject show = new JSONObject();
                show.put("bits", change.optJSONArray("bits") != null ? change.optJSONArray("bits") : new JSONArray());
                show.put("catchup", change.opt("catchup") != null ? change.opt("catchup") : JSONObject.NULL);
                value = show;
            } else {
                name = "e" + hash(AdScans.key(change.getString("feedUrl"), change.getString("guid")));
                value = change.opt("summary");
            }
            File file = new File(dir(context), name + ".json");
            if (value == null || value == JSONObject.NULL) {
                file.delete();
                return;
            }
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(value.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            Log.e(TAG, Log.getStackTraceString(e));
        }
    }

    public static boolean isOn(Context context, Feed feed) {
        return feed != null && PlusSyncSettings.isLinked(context) && AdSkipPreferences.getSummaries(context, feed.getId());
    }

    public static JSONObject getEpisode(Context context, FeedItem item) {
        String key = AdScans.keyOf(item);
        return key == null ? null : read(context, "e" + hash(key));
    }

    public static boolean hasEpisode(Context context, FeedItem item) {
        String key = AdScans.keyOf(item);
        return key != null && new File(dir(context), "e" + hash(key) + ".json").exists();
    }

    public static JSONObject getShow(Context context, Feed feed) {
        return feed == null || feed.getDownloadUrl() == null ? null : read(context, "s" + hash(feed.getDownloadUrl()));
    }

    public static List<FeedItem> backlog(Context context, List<FeedItem> items) {
        List<FeedItem> out = new ArrayList<>();
        for (FeedItem item : items) {
            if (!item.isPlayed() && hasEpisode(context, item)) {
                out.add(item);
            }
        }
        out.sort((a, b) -> Long.compare(time(b.getPubDate()), time(a.getPubDate())));
        return out.size() > BACKLOG_MAX ? new ArrayList<>(out.subList(0, BACKLOG_MAX)) : out;
    }

    public static String withSummary(Context context, FeedItem item, String shownotes) {
        if (context == null || item == null || !isOn(context, item.getFeed())) {
            return shownotes;
        }
        JSONObject summary = getEpisode(context, item);
        if (summary == null) {
            return shownotes;
        }
        StringBuilder html = new StringBuilder("<div id='apSummary'><h3>")
                .append(esc(context.getString(R.string.summary_heading))).append("</h3>");
        section(context, html, R.string.summary_covered, summary.optJSONArray("covered"), false);
        section(context, html, R.string.summary_hosts, summary.optJSONArray("hosts"), false);
        section(context, html, R.string.summary_bits, summary.optJSONArray("bits"), true);
        html.append("<hr/><h3>").append(esc(context.getString(R.string.show_notes_heading))).append("</h3></div>");
        Document document = Jsoup.parse(shownotes);
        document.body().prepend(html.toString());
        return document.toString();
    }

    private static void section(Context context, StringBuilder html, int title, JSONArray items, boolean bits) {
        if (items == null || items.length() == 0) {
            return;
        }
        html.append("<h4 style='margin-bottom:4px'>").append(esc(context.getString(title))).append("</h4>");
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            if (it == null) {
                continue;
            }
            long ms = it.optLong("at") * 1000;
            html.append("<p style='margin:4px 0'><a class=\"timecode\" href=\"antennapod://timecode/").append(ms)
                    .append("\">").append(clock(it.optLong("at"))).append("</a>&nbsp; ");
            if (bits) {
                html.append("<b>").append(esc(it.optString("name"))).append("</b>");
                if (!it.optString("meaning").isEmpty()) {
                    html.append(" · ").append(esc(it.optString("meaning")));
                }
                String tag = it.optBoolean("isNew") ? context.getString(R.string.summary_new)
                        : it.has("firstPub") && !it.isNull("firstPub")
                        ? context.getString(R.string.summary_started, date(context, it.optLong("firstPub"))) : null;
                if (tag != null) {
                    html.append(" <small style='opacity:0.7'>(").append(esc(tag)).append(")</small>");
                }
            } else {
                html.append(esc(it.optString("text")));
            }
            html.append("</p>");
        }
    }

    public static String date(Context context, long ms) {
        return DateFormatter.formatAbbrev(context, new Date(ms));
    }

    private static String clock(long secs) {
        if (secs >= 3600) {
            return String.format(Locale.US, "%d:%02d:%02d", secs / 3600, secs / 60 % 60, secs % 60);
        }
        return String.format(Locale.US, "%d:%02d", secs / 60, secs % 60);
    }

    private static long time(Date date) {
        return date == null ? 0 : date.getTime();
    }

    private static String esc(String s) {
        return TextUtils.htmlEncode(s == null ? "" : s);
    }

    private static JSONObject read(Context context, String name) {
        File file = new File(dir(context), name + ".json");
        if (!file.exists()) {
            return null;
        }
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] data = new byte[(int) file.length()];
            int read = 0;
            while (read < data.length) {
                int n = in.read(data, read, data.length - read);
                if (n < 0) {
                    break;
                }
                read += n;
            }
            return new JSONObject(new String(data, 0, read, StandardCharsets.UTF_8));
        } catch (Exception e) {
            Log.e(TAG, Log.getStackTraceString(e));
            return null;
        }
    }

    private static File dir(Context context) {
        File dir = new File(context.getApplicationContext().getFilesDir(), DIR);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    private static String hash(String s) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte b : digest) {
                out.append(String.format(Locale.US, "%02x", b));
            }
            return out.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }
}
