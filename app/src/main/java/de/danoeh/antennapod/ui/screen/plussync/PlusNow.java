package de.danoeh.antennapod.ui.screen.plussync;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.media3.session.MediaController;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;
import org.json.JSONObject;

import java.util.Date;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import de.danoeh.antennapod.R;
import de.danoeh.antennapod.event.PlayerStatusEvent;
import de.danoeh.antennapod.model.feed.Feed;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedItemFilter;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.SortOrder;
import de.danoeh.antennapod.playback.service.Media3PlaybackService;
import de.danoeh.antennapod.playback.service.PlaybackController;
import de.danoeh.antennapod.playback.service.PlaybackServiceStarter;
import de.danoeh.antennapod.storage.database.DBReader;
import de.danoeh.antennapod.storage.database.DBWriter;
import de.danoeh.antennapod.storage.preferences.PlaybackPreferences;
import de.danoeh.antennapod.storage.preferences.PlusSyncSettings;
import de.danoeh.antennapod.ui.appstartintent.MainActivityStarter;
import de.danoeh.antennapod.ui.notifications.NotificationUtils;

public final class PlusNow {
    private static final String TAG = "PlusNow";
    private static final String PREFS = "antennapod_plus_now";
    private static final String LOCAL_AT = "local_at";
    private static final String STATUS_AT = "status_at";
    private static final String STATUS_ERROR = "status_error";
    private static final int NOTIFICATION_ID = 0x504c5553;
    private static final long TICK_MS = 10000;

    private static Context context;
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile boolean playing = false;
    private static volatile long claimedAt = 0;
    private static volatile long version = 0;
    private static volatile JSONObject remote = null;
    private static volatile long receivedAt = 0;
    private static volatile boolean polling = false;
    private static int visible = 0;
    private static final Runnable TICK = PlusNow::check;

    private PlusNow() {
    }

    static void register(Context appContext) {
        context = appContext.getApplicationContext();
        EventBus.getDefault().register(new Subscriber());
    }

    public static class Subscriber {
        @Subscribe(threadMode = ThreadMode.MAIN)
        public void onPlayerStatusEvent(PlayerStatusEvent event) {
            check();
        }
    }

    public static void addListener(Runnable listener) {
        LISTENERS.add(listener);
        visible++;
        ensurePolling();
    }

    public static void removeListener(Runnable listener) {
        LISTENERS.remove(listener);
        visible = Math.max(0, visible - 1);
    }

    @Nullable
    public static JSONObject otherDevicePlaying() {
        JSONObject now = remote;
        if (now == null || now.optBoolean("self") || !now.optBoolean("playing") || playing
                || !PlusSyncSettings.isLinked(context)) {
            return null;
        }
        return now;
    }

    public static int remotePositionSeconds() {
        JSONObject now = remote;
        if (now == null) {
            return 0;
        }
        double position = now.optDouble("position", 0);
        if (now.optBoolean("playing")) {
            position += (System.currentTimeMillis() - receivedAt) / 1000.0 * now.optDouble("speed", 1);
        }
        return (int) position;
    }

    private static void check() {
        HANDLER.removeCallbacks(TICK);
        if (context == null || !PlusSyncSettings.isLinked(context)) {
            return;
        }
        if (!Media3PlaybackService.plusAlive) {
            onState(false, null, 0, 1);
            return;
        }
        HANDLER.postDelayed(TICK, TICK_MS);
        boolean isPlaying = PlaybackPreferences.getCurrentPlayerStatus() == PlaybackPreferences.PLAYER_STATUS_PLAYING;
        long mediaId = PlaybackPreferences.getCurrentlyPlayingFeedMediaId();
        if (mediaId <= 0 || (!isPlaying && !playing)) {
            onState(false, null, 0, 1);
            return;
        }
        PlaybackController.bindToMedia3Service(context, controller -> {
            if (isCurrent(controller, mediaId)) {
                onState(isPlaying, String.valueOf(mediaId), controller.getCurrentPosition(),
                        controller.getPlaybackParameters().speed);
            } else if (!isPlaying) {
                onState(false, null, 0, 1);
            }
        });
    }

    private static boolean isCurrent(MediaController controller, long mediaId) {
        return controller.getCurrentMediaItem() != null
                && String.valueOf(mediaId).equals(controller.getCurrentMediaItem().mediaId);
    }

    private static void onState(boolean isPlaying, @Nullable String mediaId, long positionMs, float speed) {
        boolean started = isPlaying && !playing;
        boolean changed = isPlaying != playing;
        playing = isPlaying;
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long localBefore = prefs.getLong(LOCAL_AT, 0);
        if (isPlaying || changed) {
            prefs.edit().putLong(LOCAL_AT, System.currentTimeMillis()).apply();
        }
        if (isPlaying) {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID);
            ensurePolling();
        }
        if (mediaId == null || !(isPlaying || changed)) {
            notifyListeners();
            return;
        }
        if (started) {
            claimedAt = System.currentTimeMillis();
        }
        EXECUTOR.execute(() -> {
            FeedItem item = itemForMediaId(mediaId);
            if (item == null) {
                setStatus("no episode for media " + mediaId);
                return;
            }
            long position = positionMs;
            if (started) {
                position = catchUp(item, positionMs, localBefore);
            }
            report(item, position, speed, isPlaying);
            if (started) {
                claimedAt = System.currentTimeMillis();
            }
        });
        notifyListeners();
    }

    @Nullable
    private static FeedItem itemForMediaId(String mediaId) {
        try {
            FeedMedia media = DBReader.getFeedMedia(Long.parseLong(mediaId));
            return media != null ? DBReader.getFeedItem(media.getItemId()) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Nullable
    private static JSONObject ref(FeedItem item) {
        try {
            Feed feed = item.getFeed();
            if (feed == null || feed.getDownloadUrl() == null) {
                return null;
            }
            FeedMedia media = item.getMedia();
            String mediaUrl = media != null ? media.getDownloadUrl() : null;
            String guid = item.getItemIdentifier();
            if (guid == null || guid.isEmpty()) {
                guid = mediaUrl != null ? mediaUrl : item.getTitle();
            }
            JSONObject json = new JSONObject();
            json.put("feedUrl", feed.getDownloadUrl());
            json.put("guid", guid);
            json.put("mediaUrl", mediaUrl != null ? mediaUrl : JSONObject.NULL);
            json.put("title", item.getTitle() != null ? item.getTitle() : JSONObject.NULL);
            json.put("duration", media != null && media.getDuration() > 0
                    ? media.getDuration() / 1000 : JSONObject.NULL);
            return json;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean sameEpisode(JSONObject now, JSONObject ref) {
        return now != null && ref != null && ref.optString("feedUrl").equals(now.optString("feedUrl"))
                && ref.optString("guid").equals(now.optString("guid"));
    }

    private static long catchUp(FeedItem item, long positionMs, long localBefore) {
        try {
            JSONObject result = PlusServer.get(PlusSyncSettings.getServer(context),
                    PlusSyncSettings.getToken(context), "/api/now", 2);
            JSONObject now = result.optJSONObject("now");
            if (now == null || now.optBoolean("self") || !sameEpisode(now, ref(item))
                    || now.optLong("at") <= localBefore) {
                return positionMs;
            }
            long target = (long) (now.optDouble("position", 0) * 1000);
            if (Math.abs(target - positionMs) < 2000) {
                return positionMs;
            }
            long mediaId = item.getMedia().getId();
            HANDLER.post(() -> PlaybackController.bindToMedia3Service(context, c -> {
                if (isCurrent(c, mediaId)) {
                    c.seekTo(target);
                }
            }));
            return target;
        } catch (Exception e) {
            Log.d(TAG, "No latest spot: " + e.getMessage());
            return positionMs;
        }
    }

    private static void report(FeedItem item, long positionMs, float speed, boolean isPlaying) {
        JSONObject body = ref(item);
        if (body == null) {
            setStatus("no show address for this episode");
            return;
        }
        try {
            body.put("position", positionMs / 1000.0);
            body.put("speed", speed);
            body.put("playing", isPlaying);
            PlusServer.post(PlusSyncSettings.getServer(context), PlusSyncSettings.getToken(context), "/api/now", body);
            setStatus(null);
        } catch (Exception e) {
            Log.d(TAG, "Couldn't report: " + e.getMessage());
            setStatus(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
    }

    private static void setStatus(@Nullable String error) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(STATUS_AT, System.currentTimeMillis()).putString(STATUS_ERROR, error).apply();
    }

    public static long getStatusAt(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(STATUS_AT, 0);
    }

    @Nullable
    public static String getStatusError(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(STATUS_ERROR, null);
    }

    private static synchronized void ensurePolling() {
        if (polling || context == null || !PlusSyncSettings.isLinked(context)) {
            return;
        }
        polling = true;
        new Thread(PlusNow::pollLoop, TAG).start();
    }

    private static void pollLoop() {
        int failures = 0;
        while ((playing || visible > 0) && PlusSyncSettings.isLinked(context)) {
            long askedAt = System.currentTimeMillis();
            try {
                JSONObject result = PlusServer.get(PlusSyncSettings.getServer(context),
                        PlusSyncSettings.getToken(context), "/api/now?since=" + version + "&wait=25", 35);
                failures = 0;
                version = result.optLong("version");
                remote = result.optJSONObject("now");
                receivedAt = System.currentTimeMillis();
                if (askedAt >= claimedAt) {
                    HANDLER.post(() -> handleRemote(remote));
                }
                HANDLER.post(PlusNow::notifyListeners);
            } catch (Exception e) {
                failures++;
                try {
                    Thread.sleep(Math.min(60000, 5000L * failures));
                } catch (InterruptedException ignored) {
                    break;
                }
            }
        }
        polling = false;
    }

    private static void handleRemote(@Nullable JSONObject now) {
        if (now == null || !playing) {
            return;
        }
        boolean takenOver = !now.optBoolean("self") && now.optBoolean("playing");
        boolean pauseAsked = now.optBoolean("self") && now.optBoolean("pauseRequested");
        if (!takenOver && !pauseAsked) {
            return;
        }
        PlaybackController.bindToMedia3Service(context, MediaController::pause);
        if (takenOver) {
            showTakenOver(now);
        }
    }

    private static void showTakenOver(JSONObject now) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        JSONObject episode = now.optJSONObject("episode");
        String title = episode != null ? episode.optString("title") : "";
        NotificationCompat.Builder builder = new NotificationCompat.Builder(context,
                NotificationUtils.CHANNEL_ID_PLAYING)
                .setSmallIcon(R.drawable.ic_notification_sync)
                .setContentTitle(context.getString(R.string.plus_now_paused_title, now.optString("deviceName")))
                .setContentText(title)
                .setContentIntent(new MainActivityStarter(context).withOpenPlayer().getPendingIntent())
                .setAutoCancel(true);
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, builder.build());
    }

    public static void playHere(Context activityContext) {
        JSONObject now = remote;
        if (now == null) {
            return;
        }
        int position = remotePositionSeconds() * 1000;
        EXECUTOR.execute(() -> {
            FeedMedia media = findMedia(now);
            if (media == null) {
                HANDLER.post(() -> Toast.makeText(activityContext,
                        R.string.plus_now_not_on_phone, Toast.LENGTH_LONG).show());
                return;
            }
            media.setPosition(position);
            media.setLastPlayedTimeStatistics(System.currentTimeMillis());
            if (media.getLastPlayedTimeHistory() == null) {
                media.setLastPlayedTimeHistory(new Date());
            }
            try {
                DBWriter.setFeedMediaPlaybackInformation(media).get();
            } catch (Exception e) {
                Log.w(TAG, "Couldn't save position", e);
            }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(LOCAL_AT, System.currentTimeMillis()).apply();
            HANDLER.post(() -> {
                if (Media3PlaybackService.plusAlive) {
                    PlaybackController.bindToMedia3Service(context, c -> {
                        if (c.getCurrentMediaItem() != null
                                && String.valueOf(media.getId()).equals(c.getCurrentMediaItem().mediaId)) {
                            c.seekTo(position);
                            c.play();
                        } else {
                            new PlaybackServiceStarter(context, media).callEvenIfRunning(true).start();
                        }
                    });
                } else {
                    new PlaybackServiceStarter(context, media).callEvenIfRunning(true).start();
                }
            });
        });
    }

    @Nullable
    private static FeedMedia findMedia(JSONObject now) {
        String feedUrl = now.optString("feedUrl");
        String guid = now.optString("guid");
        JSONObject episode = now.optJSONObject("episode");
        String mediaUrl = episode != null ? episode.optString("mediaUrl") : "";
        for (Feed feed : DBReader.getFeedList()) {
            if (!feedUrl.equals(feed.getDownloadUrl())) {
                continue;
            }
            List<FeedItem> items = DBReader.getFeedItemList(feed, FeedItemFilter.unfiltered(),
                    SortOrder.DATE_NEW_OLD, 0, Integer.MAX_VALUE);
            for (FeedItem item : items) {
                String identifier = item.getItemIdentifier();
                if (identifier == null || identifier.isEmpty()) {
                    identifier = item.getMedia() != null ? item.getMedia().getDownloadUrl() : item.getTitle();
                }
                if (guid.equals(identifier) && item.getMedia() != null) {
                    return item.getMedia();
                }
            }
            for (FeedItem item : items) {
                if (item.getMedia() != null && !mediaUrl.isEmpty()
                        && mediaUrl.equals(item.getMedia().getDownloadUrl())) {
                    return item.getMedia();
                }
            }
        }
        return null;
    }

    private static void notifyListeners() {
        for (Runnable listener : LISTENERS) {
            listener.run();
        }
    }
}
