package de.danoeh.antennapod.ui.screen.plussync;

import android.content.Context;
import android.net.Uri;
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
import de.danoeh.antennapod.model.feed.FeedPreferences;
import de.danoeh.antennapod.model.feed.Playlist;
import de.danoeh.antennapod.model.feed.PlaylistSpeedTier;
import de.danoeh.antennapod.model.feed.SortOrder;
import de.danoeh.antennapod.storage.database.DBReader;
import de.danoeh.antennapod.storage.database.DBWriter;
import de.danoeh.antennapod.storage.database.FeedDatabaseWriter;
import de.danoeh.antennapod.storage.database.PlaylistDB;
import de.danoeh.antennapod.net.download.serviceinterface.FeedUpdateManager;
import de.danoeh.antennapod.storage.importexport.DatabaseExporter;
import de.danoeh.antennapod.storage.preferences.AdScans;
import de.danoeh.antennapod.storage.preferences.AdSkipPreferences;
import de.danoeh.antennapod.storage.preferences.PlusSyncSettings;
import de.danoeh.antennapod.storage.preferences.UserPreferences;

final class PlusSync {
    private static final String TAG = "PlusSync";
    private static final String BASELINE_FILE = "antennapod-plus-sync-baseline.json";
    private static final String PENDING_FILE = "antennapod-plus-sync-pending.json";
    private static final long PENDING_MAX_AGE = 30L * 24 * 60 * 60 * 1000;
    private static final long LIST_WAIT = 24L * 60 * 60 * 1000;

    private static boolean databaseReplaced = false;

    private PlusSync() {
    }

    static synchronized void importDatabase(Context context, Uri uri) throws IOException {
        boolean linked = PlusSyncSettings.isLinked(context) && PlusSyncSettings.getCursor(context) >= 0;
        DatabaseExporter.importBackup(uri, context);
        databaseReplaced = true;
        PlusSyncSettings.setRestored(context, linked);
    }

    static synchronized void firstSync(Context context) throws Exception {
        if (databaseReplaced) {
            throw new IOException("Restart the app first");
        }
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
        if (databaseReplaced) {
            return;
        }
        if (PlusSyncSettings.isRestored(context)) {
            syncAfterRestore(context);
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

        List<String> wrongKeys = PlusScanSync.addWrong(changes, now);
        List<String> hintKeys = PlusScanSync.addHints(changes, now);
        boolean fullFetch = PlusSyncSettings.getFetchVersion(context) < 1;
        JSONObject body = new JSONObject();
        body.put("since", fullFetch ? 0 : PlusSyncSettings.getCursor(context));
        body.put("changes", changes);
        JSONObject result = PlusServer.post(PlusSyncSettings.getServer(context),
                PlusSyncSettings.getToken(context), "/api/sync", body);

        Map<String, String> pending = readMap(context, PENDING_FILE);
        if (pending == null) {
            pending = new HashMap<>();
        }
        for (int i = 0; i < changes.length(); i++) {
            pending.remove(keyOf(changes.getJSONObject(i)));
        }
        AdScans.clearWrong(wrongKeys);
        AdScans.clearHints(hintKeys);
        List<JSONObject> scans = new ArrayList<>();
        JSONArray incoming = result.optJSONArray("changes");
        for (int i = 0; incoming != null && i < incoming.length(); i++) {
            receive(context, incoming.getJSONObject(i), now, pending, scans);
        }
        Set<String> touched = applyPending(context, pending, now);
        if (!scans.isEmpty()) {
            PlusScanSync.apply(context, new Lookup(context), scans);
        }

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
        if (fullFetch) {
            PlusSyncSettings.setFetchVersion(context, 1);
        }
    }

    private static void syncAfterRestore(Context context) throws Exception {
        long now = System.currentTimeMillis();
        JSONObject body = new JSONObject();
        body.put("since", 0);
        body.put("changes", new JSONArray());
        body.put("everything", true);
        JSONObject result = PlusServer.post(PlusSyncSettings.getServer(context),
                PlusSyncSettings.getToken(context), "/api/sync", body);
        if (!result.optBoolean("everything")) {
            throw new IOException("The server is too old to sync after a restore");
        }
        JSONArray incoming = result.getJSONArray("changes");
        Map<String, String> pending = new HashMap<>();
        List<JSONObject> scans = new ArrayList<>();
        for (int i = 0; i < incoming.length(); i++) {
            receive(context, incoming.getJSONObject(i), now, pending, scans);
        }
        applyPending(context, new HashMap<>(pending), now);
        applyPending(context, pending, now);
        if (!scans.isEmpty()) {
            PlusScanSync.apply(context, new Lookup(context), scans);
        }
        writeMap(context, BASELINE_FILE, toStrings(PlusSnapshot.state(context)));
        writeMap(context, PENDING_FILE, pending);
        PlusSyncSettings.setSynced(context, result.getLong("cursor"));
        PlusSyncSettings.setRestored(context, false);
    }

    private static void receive(Context context, JSONObject change, long now, Map<String, String> pending,
                                List<JSONObject> scans) throws Exception {
        if ("settings".equals(change.optString("kind"))) {
            applySetting(change);
        } else if ("scan".equals(change.optString("kind"))) {
            scans.add(change);
        } else if ("summary".equals(change.optString("kind")) || "show".equals(change.optString("kind"))) {
            PlusSummaries.store(context, change);
        } else {
            String key = keyOf(change);
            if (key != null) {
                change.put("receivedAt", now);
                pending.put(key, change.toString());
            }
        }
    }

    private static String keyOf(JSONObject change) {
        switch (change.optString("kind")) {
            case "episode":
                return PlusSnapshot.episodeKey(change.optString("feedUrl"), change.optString("guid"));
            case "playlist":
                return "playlist" + PlusSnapshot.SEP + change.optString("uuid");
            case "feed":
                return "feed" + PlusSnapshot.SEP + change.optString("url");
            case "queue":
                return "queue";
            default:
                return null;
        }
    }

    private static Set<String> applyPending(Context context, Map<String, String> pending, long now)
            throws Exception {
        Set<String> touched = new HashSet<>();
        if (pending.isEmpty()) {
            return touched;
        }
        Lookup lookup = new Lookup(context);
        boolean subscribed = false;
        for (String kind : new String[]{"playlist", "feed", "episode", "queue"}) {
            Iterator<Map.Entry<String, String>> iterator = pending.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<String, String> entry = iterator.next();
                JSONObject change = new JSONObject(entry.getValue());
                if (!kind.equals(change.optString("kind"))) {
                    continue;
                }
                long age = now - change.optLong("receivedAt", now);
                boolean applied;
                switch (kind) {
                    case "playlist":
                        applied = applyPlaylist(context, lookup, change, age > LIST_WAIT);
                        break;
                    case "feed":
                        if (!change.optBoolean("deleted") && lookup.feedsByUrl.get(change.optString("url")) == null) {
                            subscribed = true;
                        }
                        applied = applyFeed(context, lookup, change);
                        break;
                    case "episode":
                        FeedItem item = lookup.findItem(change);
                        applied = item != null;
                        if (applied) {
                            applyEpisode(item, change);
                        }
                        break;
                    default:
                        applied = applyQueue(lookup, change, age > LIST_WAIT);
                        break;
                }
                if (applied) {
                    touched.add(entry.getKey());
                    iterator.remove();
                } else if (age > PENDING_MAX_AGE) {
                    iterator.remove();
                }
            }
        }
        if (subscribed) {
            FeedUpdateManager.getInstance().runOnce(context);
        }
        return touched;
    }

    private static List<Long> resolve(Lookup lookup, JSONArray refs, boolean allowMissing) {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; refs != null && i < refs.length(); i++) {
            FeedItem item = lookup.findItem(refs.optJSONObject(i));
            if (item != null) {
                ids.add(item.getId());
            } else if (!allowMissing) {
                return null;
            }
        }
        return ids;
    }

    private static boolean applyPlaylist(Context context, Lookup lookup, JSONObject change, boolean allowMissing)
            throws Exception {
        String uuid = change.getString("uuid");
        Long playlistId = lookup.playlistIds.get(uuid);
        if (change.optBoolean("deleted")) {
            if (playlistId != null) {
                PlaylistDB.deletePlaylist(playlistId).get();
                lookup.playlistIds.remove(uuid);
            }
            return true;
        }
        List<Long> itemIds = null;
        if (change.has("items")) {
            itemIds = resolve(lookup, change.optJSONArray("items"), allowMissing);
            if (itemIds == null) {
                return false;
            }
        }
        List<PlaylistSpeedTier> tiers = null;
        JSONArray speeds = change.optJSONArray("speedTiers");
        if (speeds != null) {
            tiers = new ArrayList<>();
            for (int i = 0; i < speeds.length(); i++) {
                JSONObject speed = speeds.getJSONObject(i);
                tiers.add(new PlaylistSpeedTier(speed.optInt("hours", -1), (float) speed.optDouble("speed", 0)));
            }
        }
        int addLocation = -1;
        String addPosition = change.optString("addPosition", "");
        if ("back".equals(addPosition)) {
            addLocation = PlaylistDB.ADD_LOCATION_BACK;
        } else if ("front".equals(addPosition)) {
            addLocation = PlaylistDB.ADD_LOCATION_FRONT;
        } else if ("random".equals(addPosition)) {
            addLocation = PlaylistDB.ADD_LOCATION_RANDOM;
        }
        String name = change.has("name") ? change.optString("name") : null;
        long id = PlaylistDB.syncPlaylist(playlistId != null ? playlistId : 0,
                playlistId == null && name == null ? "Playlist" : name, addLocation, tiers, itemIds);
        if (playlistId == null) {
            PlusSyncSettings.setPlaylistUuid(context, id, uuid);
            lookup.playlistIds.put(uuid, id);
        }
        if (change.has("skipAds")) {
            AdSkipPreferences.setPlaylistMode(context, id, true, change.optInt("skipAds"));
        }
        if (change.has("skipIntros")) {
            AdSkipPreferences.setPlaylistMode(context, id, false, change.optInt("skipIntros"));
        }
        return true;
    }

    private static boolean applyQueue(Lookup lookup, JSONObject change, boolean allowMissing) throws Exception {
        List<Long> itemIds = resolve(lookup, change.optJSONArray("items"), allowMissing);
        if (itemIds == null) {
            return false;
        }
        String loaded = change.isNull("loadedPlaylist") ? null : change.optString("loadedPlaylist", null);
        Long playlistId = loaded != null ? lookup.playlistIds.get(loaded) : null;
        PlaylistDB.syncQueue(playlistId != null ? playlistId : 0, itemIds).get();
        return true;
    }

    private static boolean applyFeed(Context context, Lookup lookup, JSONObject change) throws Exception {
        String url = change.getString("url");
        Feed feed = lookup.feedsByUrl.get(url);
        if (change.optBoolean("deleted")) {
            if (feed != null) {
                DBWriter.deleteFeed(context, feed.getId()).get();
                lookup.feedsByUrl.remove(url);
            }
            return true;
        }
        if (feed == null) {
            String title = change.isNull("title") ? "" : change.optString("title", "");
            Feed newFeed = new Feed(url, null, title.isEmpty() ? url : title);
            newFeed.setItems(Collections.emptyList());
            feed = FeedDatabaseWriter.updateFeed(context, newFeed, false);
            if (feed == null) {
                return false;
            }
            lookup.feedsByUrl.put(url, feed);
        }
        FeedPreferences prefs = feed.getPreferences();
        if (prefs != null) {
            boolean changed = false;
            String action = change.optString("newEpisodeAction", "");
            FeedPreferences.NewEpisodesAction target = null;
            if ("inbox".equals(action)) {
                target = FeedPreferences.NewEpisodesAction.ADD_TO_INBOX;
            } else if ("queue".equals(action)) {
                target = FeedPreferences.NewEpisodesAction.ADD_TO_QUEUE;
            } else if ("nothing".equals(action)) {
                target = FeedPreferences.NewEpisodesAction.NOTHING;
            }
            FeedPreferences.NewEpisodesAction current = prefs.getNewEpisodesAction();
            if (current == FeedPreferences.NewEpisodesAction.GLOBAL) {
                current = UserPreferences.getNewEpisodesAction();
            }
            if (target != null && target != current) {
                prefs.setNewEpisodesAction(target);
                changed = true;
            }
            if (change.has("speed")) {
                float speed = change.isNull("speed") ? FeedPreferences.SPEED_USE_GLOBAL
                        : (float) change.optDouble("speed", FeedPreferences.SPEED_USE_GLOBAL);
                if (Math.abs(speed - prefs.getFeedPlaybackSpeed()) > 0.001) {
                    prefs.setFeedPlaybackSpeed(speed);
                    changed = true;
                }
            }
            if (change.has("skipIntro") && change.optInt("skipIntro") != prefs.getFeedSkipIntro()) {
                prefs.setFeedSkipIntro(change.optInt("skipIntro"));
                changed = true;
            }
            if (change.has("skipEnding") && change.optInt("skipEnding") != prefs.getFeedSkipEnding()) {
                prefs.setFeedSkipEnding(change.optInt("skipEnding"));
                changed = true;
            }
            if (change.has("skipAds")) {
                AdSkipPreferences.setAdsMode(context, feed.getId(), change.optInt("skipAds"));
            }
            if (change.has("skipIntros")) {
                AdSkipPreferences.setIntrosMode(context, feed.getId(), change.optInt("skipIntros"));
            }
            if (change.has("summaries")) {
                AdSkipPreferences.setSummaries(context, feed.getId(), change.optInt("summaries") == 1);
            }
            if (changed) {
                DBWriter.setFeedPreferences(prefs).get();
            }
        }
        JSONArray autoPlaylists = change.optJSONArray("autoPlaylists");
        if (autoPlaylists != null) {
            Set<Long> ids = new HashSet<>();
            for (int i = 0; i < autoPlaylists.length(); i++) {
                Long id = lookup.playlistIds.get(autoPlaylists.optString(i));
                if (id != null) {
                    ids.add(id);
                }
            }
            if (!ids.equals(PlaylistDB.getFeedPlaylistIds(feed.getId()))) {
                PlaylistDB.setFeedPlaylists(feed.getId(), ids).get();
            }
        }
        return true;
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

    static class Lookup {
        final Map<String, Feed> feedsByUrl = new HashMap<>();
        final Map<Long, List<FeedItem>> itemsByFeed = new HashMap<>();
        final Map<String, Long> playlistIds = new HashMap<>();

        Lookup(Context context) {
            for (Feed feed : DBReader.getFeedList()) {
                feedsByUrl.put(feed.getDownloadUrl(), feed);
            }
            for (Playlist playlist : PlaylistDB.getPlaylists()) {
                playlistIds.put(PlusSyncSettings.getPlaylistUuid(context, playlist.getId()), playlist.getId());
            }
        }

        FeedItem findItem(JSONObject change) {
            if (change == null) {
                return null;
            }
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
