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
import de.danoeh.antennapod.storage.preferences.PlusSyncSettings;
import de.danoeh.antennapod.storage.preferences.UserPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class PlusSnapshot {
    private PlusSnapshot() {
    }

    static JSONObject build(Context context) throws JSONException {
        Set<String> feedUrls = new HashSet<>();
        JSONArray feeds = new JSONArray();
        for (Feed feed : DBReader.getFeedList()) {
            String url = feed.getDownloadUrl();
            if (feed.getState() != Feed.STATE_SUBSCRIBED || feed.isLocalFeed() || url == null
                    || !(url.startsWith("http://") || url.startsWith("https://"))) {
                continue;
            }
            feedUrls.add(url);
            feeds.put(feedJson(context, feed));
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
        JSONArray episodeList = new JSONArray();
        for (FeedItem item : episodes.values()) {
            JSONObject ref = ref(item, feedUrls);
            if (ref == null) {
                continue;
            }
            FeedMedia media = item.getMedia();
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
            episodeList.put(ref);
        }

        JSONArray playlists = new JSONArray();
        for (Playlist playlist : PlaylistDB.getPlaylists()) {
            JSONObject entry = new JSONObject();
            entry.put("uuid", PlusSyncSettings.getPlaylistUuid(context, playlist.getId()));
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
            entry.put("items", refs(PlaylistDB.getItems(playlist.getId()), feedUrls));
            playlists.put(entry);
        }

        JSONObject queue = new JSONObject();
        queue.put("items", refs(DBReader.getQueue(), feedUrls));
        Playlist loaded = PlaylistDB.getLoadedPlaylist();
        queue.put("loadedPlaylist", loaded != null
                ? PlusSyncSettings.getPlaylistUuid(context, loaded.getId()) : JSONObject.NULL);

        JSONArray settings = new JSONArray();
        settings.put(setting("speed", round(UserPreferences.getPlaybackSpeed())));
        JSONArray presets = new JSONArray();
        for (Float speed : UserPreferences.getPlaybackSpeedArray()) {
            presets.put(round(speed));
        }
        settings.put(setting("speedPresets", presets));
        settings.put(setting("skipBack", UserPreferences.getRewindSecs()));
        settings.put(setting("skipForward", UserPreferences.getFastForwardSecs()));
        settings.put(setting("enqueueLocation", enqueueLocation(UserPreferences.getEnqueueLocation())));
        settings.put(setting("smartMarkAsPlayedSecs", UserPreferences.getSmartMarkAsPlayedSecs()));

        JSONObject root = new JSONObject();
        root.put("feeds", feeds);
        root.put("episodes", episodeList);
        root.put("playlists", playlists);
        root.put("queue", queue);
        root.put("settings", settings);
        return root;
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
