package de.danoeh.antennapod.ui.screen.plussync;

import android.content.Context;
import android.util.Log;

import org.apache.commons.io.FileUtils;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import de.danoeh.antennapod.model.feed.Feed;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedItemFilter;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.SortOrder;
import de.danoeh.antennapod.storage.database.DBReader;
import de.danoeh.antennapod.storage.database.DBWriter;
import de.danoeh.antennapod.storage.preferences.PlusSyncSettings;
import de.danoeh.antennapod.storage.preferences.UserPreferences;

final class PlusSync {
    private static final String TAG = "PlusSync";
    private static final String BASELINE_FILE = "antennapod-plus-sync-baseline.json";
    private static final String PENDING_FILE = "antennapod-plus-sync-pending.json";
    private static final long PENDING_MAX_AGE = 30L * 24 * 60 * 60 * 1000;

    private PlusSync() {
    }

    static synchronized void firstSync(Context context) throws Exception {
        Map<String, JSONObject> state = PlusSnapshot.state(context);
        JSONObject result = PlusServer.post(PlusSyncSettings.getServer(context),
                PlusSyncSettings.getToken(context), "/api/sync/snapshot", PlusSnapshot.toSnapshot(state));
        writeMap(context, BASELINE_FILE, toStrings(state));
        writeMap(context, PENDING_FILE, new HashMap<>());
        PlusSyncSettings.setSynced(context, result.getLong("cursor"));
    }

    static synchronized void sync(Context context) throws Exception {
        if (!PlusSyncSettings.isLinked(context) || PlusSyncSettings.getCursor(context) < 0) {
            return;
        }
        long now = System.currentTimeMillis();
        long lastSync = PlusSyncSettings.getLastSync(context);
        Map<String, String> baseline = readMap(context, BASELINE_FILE);
        boolean noBaseline = baseline == null;
        if (noBaseline) {
            baseline = new HashMap<>();
        }
        Map<String, JSONObject> state = PlusSnapshot.state(context);
        Set<String> feedUrls = PlusSnapshot.subscribedFeedUrls();

        JSONArray changes = new JSONArray();
        for (Map.Entry<String, JSONObject> entry : state.entrySet()) {
            String value = entry.getValue().toString();
            String old = baseline.get(entry.getKey());
            if (value.equals(old)) {
                continue;
            }
            JSONObject change = new JSONObject(value);
            if ("episode".equals(change.getString("kind"))) {
                if (old == null && !noBaseline && !change.optBoolean("played")
                        && change.optInt("position") == 0 && !change.optBoolean("favorite")) {
                    continue;
                }
                long lastPlayed = change.optLong("lastPlayedAt", 0);
                long fallback = noBaseline ? lastSync : now;
                change.put("at", lastPlayed > lastSync && lastPlayed <= now ? lastPlayed : fallback);
            } else {
                change.put("at", now);
            }
            changes.put(change);
        }
        for (Map.Entry<String, String> entry : baseline.entrySet()) {
            if (state.containsKey(entry.getKey())) {
                continue;
            }
            JSONObject old = new JSONObject(entry.getValue());
            String kind = old.getString("kind");
            JSONObject change = new JSONObject();
            change.put("kind", kind);
            change.put("at", now);
            if ("episode".equals(kind)) {
                if (!feedUrls.contains(old.optString("feedUrl"))) {
                    continue;
                }
                for (String field : new String[]{"feedUrl", "guid", "mediaUrl", "title", "pubDate", "duration"}) {
                    change.put(field, old.opt(field));
                }
                change.put("played", false);
                change.put("position", 0);
                change.put("favorite", false);
                change.put("inInbox", false);
            } else if ("playlist".equals(kind)) {
                change.put("uuid", old.getString("uuid"));
                change.put("deleted", true);
            } else if ("feed".equals(kind)) {
                change.put("url", old.getString("url"));
                change.put("deleted", true);
            } else {
                continue;
            }
            changes.put(change);
        }

        JSONObject body = new JSONObject();
        body.put("since", PlusSyncSettings.getCursor(context));
        body.put("changes", changes);
        JSONObject result = PlusServer.post(PlusSyncSettings.getServer(context),
                PlusSyncSettings.getToken(context), "/api/sync", body);

        Map<String, String> pending = readMap(context, PENDING_FILE);
        if (pending == null) {
            pending = new HashMap<>();
        }
        JSONArray incoming = result.optJSONArray("changes");
        for (int i = 0; incoming != null && i < incoming.length(); i++) {
            JSONObject change = incoming.getJSONObject(i);
            String kind = change.optString("kind");
            if ("episode".equals(kind)) {
                change.put("receivedAt", now);
                pending.put(PlusSnapshot.episodeKey(change.optString("feedUrl"), change.optString("guid")),
                        change.toString());
            } else if ("settings".equals(kind)) {
                applySetting(change);
            }
        }
        Set<String> touched = applyEpisodes(pending, now);

        Map<String, String> newBaseline = toStrings(state);
        if (!touched.isEmpty() || incoming != null && incoming.length() > 0) {
            Map<String, JSONObject> after = PlusSnapshot.state(context);
            for (String key : touched) {
                JSONObject value = after.get(key);
                if (value != null) {
                    newBaseline.put(key, value.toString());
                } else {
                    newBaseline.remove(key);
                }
            }
            for (Map.Entry<String, JSONObject> entry : after.entrySet()) {
                if (entry.getKey().startsWith("settings" + PlusSnapshot.SEP)) {
                    newBaseline.put(entry.getKey(), entry.getValue().toString());
                }
            }
        }
        writeMap(context, BASELINE_FILE, newBaseline);
        writeMap(context, PENDING_FILE, pending);
        PlusSyncSettings.setSynced(context, result.getLong("cursor"));
    }

    private static Set<String> applyEpisodes(Map<String, String> pending, long now) throws Exception {
        Set<String> touched = new HashSet<>();
        if (pending.isEmpty()) {
            return touched;
        }
        Map<String, Feed> feedsByUrl = new HashMap<>();
        for (Feed feed : DBReader.getFeedList()) {
            feedsByUrl.put(feed.getDownloadUrl(), feed);
        }
        Map<Long, List<FeedItem>> itemsByFeed = new HashMap<>();
        Iterator<Map.Entry<String, String>> iterator = pending.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, String> entry = iterator.next();
            JSONObject change = new JSONObject(entry.getValue());
            FeedItem item = findItem(change, feedsByUrl, itemsByFeed);
            if (item == null) {
                if (now - change.optLong("receivedAt", now) > PENDING_MAX_AGE) {
                    iterator.remove();
                }
                continue;
            }
            applyEpisode(item, change);
            touched.add(entry.getKey());
            iterator.remove();
        }
        return touched;
    }

    private static void applyEpisode(FeedItem item, JSONObject change) throws Exception {
        if (change.has("played") || change.has("inInbox")) {
            boolean played = change.has("played") ? change.optBoolean("played") : item.isPlayed();
            boolean inInbox = change.has("inInbox") ? change.optBoolean("inInbox") : item.isNew();
            int state = played ? FeedItem.PLAYED : (inInbox ? FeedItem.NEW : FeedItem.UNPLAYED);
            if (state != item.getPlayState()) {
                DBWriter.markItemsPlayed(state, false, Collections.singletonList(item)).get();
            }
        }
        FeedMedia media = item.getMedia();
        if (media != null && change.has("position") && !change.isNull("position")) {
            int position = change.optInt("position") * 1000;
            if (Math.abs(position - media.getPosition()) >= 1000) {
                media.setPosition(position);
                long lastPlayedAt = change.optLong("lastPlayedAt", 0);
                if (lastPlayedAt > media.getLastPlayedTimeStatistics()) {
                    media.setLastPlayedTimeStatistics(lastPlayedAt);
                }
                if (media.getLastPlayedTimeHistory() == null) {
                    media.setLastPlayedTimeHistory(new Date(Math.max(lastPlayedAt, 0)));
                }
                DBWriter.setFeedMediaPlaybackInformation(media).get();
            }
        }
        if (change.has("favorite")) {
            boolean favorite = change.optBoolean("favorite");
            if (favorite != item.isTagged(FeedItem.TAG_FAVORITE)) {
                if (favorite) {
                    DBWriter.addFavoriteItems(Collections.singletonList(item)).get();
                } else {
                    DBWriter.removeFavoriteItems(Collections.singletonList(item)).get();
                }
            }
        }
    }

    private static FeedItem findItem(JSONObject change, Map<String, Feed> feedsByUrl,
                                     Map<Long, List<FeedItem>> itemsByFeed) {
        Feed feed = feedsByUrl.get(change.optString("feedUrl"));
        if (feed == null) {
            return null;
        }
        List<FeedItem> items = itemsByFeed.get(feed.getId());
        if (items == null) {
            items = DBReader.getFeedItemList(feed, FeedItemFilter.unfiltered(),
                    SortOrder.DATE_NEW_OLD, 0, Integer.MAX_VALUE);
            itemsByFeed.put(feed.getId(), items);
        }
        String guid = change.optString("guid");
        String mediaUrl = change.isNull("mediaUrl") ? "" : change.optString("mediaUrl");
        for (FeedItem item : items) {
            String identifier = item.getItemIdentifier();
            if (identifier == null || identifier.isEmpty()) {
                identifier = item.getMedia() != null ? item.getMedia().getDownloadUrl() : item.getTitle();
            }
            if (guid.equals(identifier)) {
                return item;
            }
        }
        if (!mediaUrl.isEmpty()) {
            for (FeedItem item : items) {
                if (item.getMedia() != null && mediaUrl.equals(item.getMedia().getDownloadUrl())) {
                    return item;
                }
            }
        }
        return null;
    }

    private static void applySetting(JSONObject change) {
        String key = change.optString("key");
        Object value = change.opt("value");
        try {
            switch (key) {
                case "speed":
                    UserPreferences.setPlaybackSpeed((float) change.getDouble("value"));
                    break;
                case "speedPresets":
                    JSONArray array = change.getJSONArray("value");
                    List<Float> speeds = new ArrayList<>();
                    for (int i = 0; i < array.length(); i++) {
                        speeds.add((float) array.getDouble(i));
                    }
                    if (!speeds.isEmpty()) {
                        UserPreferences.setPlaybackSpeedArray(speeds);
                    }
                    break;
                case "skipBack":
                    UserPreferences.setRewindSecs(change.getInt("value"));
                    break;
                case "skipForward":
                    UserPreferences.setFastForwardSecs(change.getInt("value"));
                    break;
                case "enqueueLocation":
                    UserPreferences.setEnqueueLocation(enqueueLocation(String.valueOf(value)));
                    break;
                default:
                    break;
            }
        } catch (JSONException e) {
            Log.d(TAG, "Skipped setting " + key + ": " + e.getMessage());
        }
    }

    private static UserPreferences.EnqueueLocation enqueueLocation(String value) {
        switch (value) {
            case "front":
                return UserPreferences.EnqueueLocation.FRONT;
            case "after_current":
                return UserPreferences.EnqueueLocation.AFTER_CURRENTLY_PLAYING;
            case "random":
                return UserPreferences.EnqueueLocation.RANDOM;
            default:
                return UserPreferences.EnqueueLocation.BACK;
        }
    }

    static void clear(Context context) {
        new File(context.getFilesDir(), BASELINE_FILE).delete();
        new File(context.getFilesDir(), PENDING_FILE).delete();
    }

    private static Map<String, String> toStrings(Map<String, JSONObject> state) {
        Map<String, String> map = new HashMap<>();
        for (Map.Entry<String, JSONObject> entry : state.entrySet()) {
            map.put(entry.getKey(), entry.getValue().toString());
        }
        return map;
    }

    private static Map<String, String> readMap(Context context, String name) {
        File file = new File(context.getFilesDir(), name);
        if (!file.exists()) {
            return null;
        }
        try {
            JSONObject json = new JSONObject(FileUtils.readFileToString(file, StandardCharsets.UTF_8));
            Map<String, String> map = new HashMap<>();
            Iterator<String> keys = json.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                map.put(key, json.getString(key));
            }
            return map;
        } catch (IOException | JSONException e) {
            Log.e(TAG, "Couldn't read " + name + ": " + e.getMessage());
            return null;
        }
    }

    private static void writeMap(Context context, String name, Map<String, String> map) throws IOException {
        JSONObject json = new JSONObject();
        try {
            for (Map.Entry<String, String> entry : map.entrySet()) {
                json.put(entry.getKey(), entry.getValue());
            }
        } catch (JSONException e) {
            throw new IOException(e);
        }
        File file = new File(context.getFilesDir(), name);
        File temp = new File(context.getFilesDir(), name + ".tmp");
        FileUtils.writeStringToFile(temp, json.toString(), StandardCharsets.UTF_8);
        if (!temp.renameTo(file)) {
            throw new IOException("Couldn't save " + name);
        }
    }
}
