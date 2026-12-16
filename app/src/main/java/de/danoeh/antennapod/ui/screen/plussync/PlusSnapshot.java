package de.danoeh.antennapod.ui.screen.plussync;

import android.content.Context;

import java.util.HashSet;
import java.util.LinkedHashMap;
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
import de.danoeh.antennapod.storage.database.PlaylistDB;
import de.danoeh.antennapod.storage.preferences.AdSkipPreferences;
import de.danoeh.antennapod.storage.preferences.PlusSyncSettings;
import de.danoeh.antennapod.storage.preferences.UserPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class PlusSnapshot {
    private PlusSnapshot() {
    }

    static final String SEP = "\u0001";

    static JSONObject build(Context context) throws JSONException {
        return toSnapshot(state(context));
    }

    static JSONObject toSnapshot(Map<String, JSONObject> state) throws JSONException {
        JSONArray feeds = new JSONArray();
        JSONArray episodes = new JSONArray();
        JSONArray playlists = new JSONArray();
        JSONArray settings = new JSONArray();
        JSONObject root = new JSONObject();
        for (JSONObject value : state.values()) {
            switch (value.getString("kind")) {
                case "feed":
                    feeds.put(value);
                    break;
                case "episode":
                    episodes.put(value);
                    break;
                case "playlist":
                    playlists.put(value);
                    break;
                case "queue":
                    root.put("queue", value);
                    break;
                default:
                    settings.put(value);
                    break;
            }
        }
        root.put("feeds", feeds);
        root.put("episodes", episodes);
        root.put("playlists", playlists);
        root.put("settings", settings);
        return root;
    }

    static String episodeKey(String feedUrl, String guid) {
        return "episode" + SEP + feedUrl + SEP + guid;
    }

    static Set<String> subscribedFeedUrls() {
        Set<String> feedUrls = new HashSet<>();
        for (Feed feed : DBReader.getFeedList()) {
            String url = feed.getDownloadUrl();
            if (feed.getState() == Feed.STATE_SUBSCRIBED && !feed.isLocalFeed() && url != null
                    && (url.startsWith("http://") || url.startsWith("https://"))) {
                feedUrls.add(url);
            }
        }
        return feedUrls;
    }

    static Map<String, JSONObject> state(Context context) throws JSONException {
        Map<String, JSONObject> state = new LinkedHashMap<>();
        Set<String> feedUrls = subscribedFeedUrls();
        for (Feed feed : DBReader.getFeedList()) {
            if (feedUrls.contains(feed.getDownloadUrl())) {
                JSONObject json = feedJson(context, feed);
                json.put("kind", "feed");
                state.put("feed" + SEP + feed.getDownloadUrl(), json);
            }
        }

        Map<Long, FeedItem> episodes = new LinkedHashMap<>();
        String[] filters = {FeedItemFilter.PLAYED, FeedItemFilter.PAUSED,
                FeedItemFilter.IS_FAVORITE, FeedItemFilter.NEW};
        for (String filter : filters) {
            for (FeedItem item : DBReader.getEpisodes(0, Integer.MAX_VALUE,
                    new FeedItemFilter(filter), SortOrder.DATE_NEW_OLD)) {
                episodes.put(item.getId(), item);
            }
        }
        for (FeedItem item : episodes.values()) {
            JSONObject ref = ref(item, feedUrls);
            if (ref == null) {
                continue;
            }
            FeedMedia media = item.getMedia();
            ref.put("kind", "episode");
            ref.put("played", item.isPlayed());
            ref.put("favorite", item.isTagged(FeedItem.TAG_FAVORITE));
            ref.put("inInbox", item.isNew());
            if (media != null) {
                ref.put("position", media.getPosition() / 1000);
                ref.put("lastPlayedAt", media.getLastPlayedTimeStatistics() > 0
                        ? media.getLastPlayedTimeStatistics() : JSONObject.NULL);
                ref.put("playedAt", item.isPlayed() && media.getLastPlayedTimeHistory() != null
                        ? media.getLastPlayedTimeHistory().getTime() : JSONObject.NULL);
            }
            state.put(episodeKey(ref.getString("feedUrl"), ref.getString("guid")), ref);
        }

        for (Playlist playlist : PlaylistDB.getPlaylists()) {
            JSONObject entry = new JSONObject();
            String uuid = PlusSyncSettings.getPlaylistUuid(context, playlist.getId());
            entry.put("kind", "playlist");
            entry.put("uuid", uuid);
            entry.put("name", playlist.getTitle());
            entry.put("addPosition", addPosition(playlist.getAddLocation()));
            JSONArray speeds = new JSONArray();
            for (PlaylistSpeedTier tier : PlaylistDB.getSpeedTiers(playlist.getId())) {
                JSONObject speed = new JSONObject();
                speed.put("hours", tier.getHours());
                speed.put("speed", round(tier.getSpeed()));
                speeds.put(speed);
            }
            entry.put("speedTiers", speeds);
            entry.put("skipAds", AdSkipPreferences.getPlaylistMode(context, playlist.getId(), true));
            entry.put("skipIntros", AdSkipPreferences.getPlaylistMode(context, playlist.getId(), false));
            entry.put("items", refs(PlaylistDB.getItems(playlist.getId()), feedUrls));
            state.put("playlist" + SEP + uuid, entry);
        }

        JSONObject queue = new JSONObject();
        queue.put("kind", "queue");
        queue.put("items", refs(DBReader.getQueue(), feedUrls));
        Playlist loaded = PlaylistDB.getLoadedPlaylist();
        queue.put("loadedPlaylist", loaded != null
                ? PlusSyncSettings.getPlaylistUuid(context, loaded.getId()) : JSONObject.NULL);
        state.put("queue", queue);

        putSetting(state, "speed", round(UserPreferences.getPlaybackSpeed()));
        JSONArray presets = new JSONArray();
        for (Float speed : UserPreferences.getPlaybackSpeedArray()) {
            presets.put(round(speed));
        }
        putSetting(state, "speedPresets", presets);
        putSetting(state, "skipBack", UserPreferences.getRewindSecs());
        putSetting(state, "skipForward", UserPreferences.getFastForwardSecs());
        putSetting(state, "enqueueLocation", enqueueLocation(UserPreferences.getEnqueueLocation()));
        putSetting(state, "smartMarkAsPlayedSecs", UserPreferences.getSmartMarkAsPlayedSecs());
        putSetting(state, "episodeCleanup", UserPreferences.getEpisodeCleanupValue());
        putSetting(state, "keepFavorites", UserPreferences.shouldFavoriteKeepEpisode());
        return state;
    }

    private static void putSetting(Map<String, JSONObject> state, String key, Object value) throws JSONException {
        JSONObject json = setting(key, value);
        json.put("kind", "settings");
        state.put("settings" + SEP + key, json);
    }

    private static JSONObject feedJson(Context context, Feed feed) throws JSONException {
        JSONObject json = new JSONObject();
        json.put("url", feed.getDownloadUrl());
        json.put("title", feed.getTitle() != null ? feed.getTitle() : JSONObject.NULL);
        FeedPreferences prefs = feed.getPreferences();
        if (prefs == null) {
            return json;
        }
        FeedPreferences.NewEpisodesAction action = prefs.getNewEpisodesAction();
        if (action == FeedPreferences.NewEpisodesAction.GLOBAL) {
            action = UserPreferences.getNewEpisodesAction();
        }
        if (action == FeedPreferences.NewEpisodesAction.ADD_TO_QUEUE) {
            json.put("newEpisodeAction", "queue");
        } else if (action == FeedPreferences.NewEpisodesAction.NOTHING) {
            json.put("newEpisodeAction", "nothing");
        } else {
            json.put("newEpisodeAction", "inbox");
        }
        JSONArray autoPlaylists = new JSONArray();
        for (Long playlistId : PlaylistDB.getFeedPlaylistIds(feed.getId())) {
            autoPlaylists.put(PlusSyncSettings.getPlaylistUuid(context, playlistId));
        }
        json.put("autoPlaylists", autoPlaylists);
        float speed = prefs.getFeedPlaybackSpeed();
        json.put("speed", speed == FeedPreferences.SPEED_USE_GLOBAL || speed <= 0 ? JSONObject.NULL : round(speed));
        json.put("skipIntro", prefs.getFeedSkipIntro());
        json.put("skipEnding", prefs.getFeedSkipEnding());
        json.put("skipAds", AdSkipPreferences.getAdsMode(context, feed.getId()));
        json.put("skipIntros", AdSkipPreferences.getIntrosMode(context, feed.getId()));
        if (AdSkipPreferences.hasSummariesSetting(context, feed.getId())) {
            json.put("summaries", AdSkipPreferences.getSummaries(context, feed.getId()) ? 1 : 0);
        }
        return json;
    }

    private static JSONArray refs(List<FeedItem> items, Set<String> feedUrls) throws JSONException {
        JSONArray array = new JSONArray();
        for (FeedItem item : items) {
            JSONObject ref = ref(item, feedUrls);
            if (ref != null) {
                array.put(ref);
            }
        }
        return array;
    }

    private static JSONObject ref(FeedItem item, Set<String> feedUrls) throws JSONException {
        Feed feed = item.getFeed();
        if (feed == null || !feedUrls.contains(feed.getDownloadUrl())) {
            return null;
        }
        FeedMedia media = item.getMedia();
        String mediaUrl = media != null ? media.getDownloadUrl() : null;
        String guid = item.getItemIdentifier();
        if (guid == null || guid.isEmpty()) {
            guid = mediaUrl != null ? mediaUrl : item.getTitle();
        }
        if (guid == null) {
            return null;
        }
        JSONObject json = new JSONObject();
        json.put("feedUrl", feed.getDownloadUrl());
        json.put("guid", guid);
        json.put("mediaUrl", mediaUrl != null ? mediaUrl : JSONObject.NULL);
        json.put("title", item.getTitle() != null ? item.getTitle() : JSONObject.NULL);
        json.put("pubDate", item.getPubDate() != null ? item.getPubDate().getTime() : JSONObject.NULL);
        json.put("duration", media != null && media.getDuration() > 0 ? media.getDuration() / 1000 : JSONObject.NULL);
        return json;
    }

    private static JSONObject setting(String key, Object value) throws JSONException {
        JSONObject json = new JSONObject();
        json.put("key", key);
        json.put("value", value);
        return json;
    }

    private static String addPosition(int addLocation) {
        if (addLocation == PlaylistDB.ADD_LOCATION_FRONT) {
            return "front";
        } else if (addLocation == PlaylistDB.ADD_LOCATION_RANDOM) {
            return "random";
        }
        return "back";
    }

    private static String enqueueLocation(UserPreferences.EnqueueLocation location) {
        switch (location) {
            case FRONT:
                return "front";
            case AFTER_CURRENTLY_PLAYING:
                return "after_current";
            case RANDOM:
                return "random";
            default:
                return "back";
        }
    }

    private static double round(float value) {
        return Math.round(value * 100) / 100.0;
    }
}
