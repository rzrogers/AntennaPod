package de.danoeh.antennapod.ui.screen.plussync;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.net.common.NetworkUtils;
import de.danoeh.antennapod.net.download.serviceinterface.DownloadServiceInterface;
import de.danoeh.antennapod.storage.database.PodDBAdapter;
import de.danoeh.antennapod.storage.preferences.AdScans;
import de.danoeh.antennapod.storage.preferences.PlaybackPreferences;
import de.danoeh.antennapod.storage.preferences.PlusSyncSettings;

final class PlusScanSync {
    private static final String TAG = "PlusScanSync";

    private PlusScanSync() {
    }

    static List<String> addWrong(JSONArray changes, long now) throws Exception {
        List<String> keys = new ArrayList<>();
        for (Map.Entry<String, JSONArray> entry : AdScans.getWrong().entrySet()) {
            String[] parts = entry.getKey().split(AdScans.SEP, 2);
            if (parts.length != 2) {
                continue;
            }
            JSONObject change = new JSONObject();
            change.put("kind", "scan");
            change.put("at", now);
            change.put("feedUrl", parts[0]);
            change.put("guid", parts[1]);
            change.put("wrong", entry.getValue());
            changes.put(change);
            keys.add(entry.getKey());
        }
        return keys;
    }

    static List<String> addHints(JSONArray changes, long now) throws Exception {
        List<String> keys = new ArrayList<>();
        for (Map.Entry<String, JSONArray> entry : AdScans.getHints().entrySet()) {
            String[] parts = entry.getKey().split(AdScans.SEP, 2);
            if (parts.length != 2) {
                continue;
            }
            JSONObject change = new JSONObject();
            change.put("kind", "scan");
            change.put("at", now);
            change.put("feedUrl", parts[0]);
            change.put("guid", parts[1]);
            change.put("hints", entry.getValue());
            changes.put(change);
            keys.add(entry.getKey());
        }
        return keys;
    }

    static void apply(Context context, PlusSync.Lookup lookup, List<JSONObject> scans) {
        boolean canSwap = NetworkUtils.isAutoDownloadAllowed();
        for (JSONObject change : scans) {
            try {
                String key = AdScans.key(change.getString("feedUrl"), change.getString("guid"));
                AdScans.store(key, change, PlusSyncSettings.getServer(context));
                if (canSwap && !change.isNull("url") && !change.optString("url").isEmpty()) {
                    swap(context, lookup.findItem(change), key);
                }
            } catch (Exception e) {
                Log.e(TAG, Log.getStackTraceString(e));
            }
        }
    }

    private static void swap(Context context, FeedItem item, String key) {
        if (item == null || item.isPlayed() || AdScans.isSwapped(key)) {
            return;
        }
        FeedMedia media = item.getMedia();
        if (media == null || !media.isDownloaded() || media.getPosition() > 0 || media.getLocalFileUrl() == null
                || media.getLocalFileUrl().startsWith("content://")
                || media.getId() == PlaybackPreferences.getCurrentlyPlayingFeedMediaId()) {
            return;
        }
        AdScans.Scan scan = AdScans.get(key);
        AdScans.setSwapped(key);
        if (AdScans.matches(scan, media.getDuration())) {
            return;
        }
        File file = new File(media.getLocalFileUrl());
        if (file.exists() && !file.delete()) {
            return;
        }
        media.setDownloaded(false, 0);
        media.setLocalFileUrl(null);
        media.setHasEmbeddedPicture(false);
        PodDBAdapter adapter = PodDBAdapter.getInstance();
        adapter.open();
        adapter.setMediaDownloadInformation(media);
        adapter.close();
        DownloadServiceInterface.get().download(context, item);
    }
}
