package de.danoeh.antennapod.ui.screen.plussync;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import de.danoeh.antennapod.event.AdSkipActionEvent;
import de.danoeh.antennapod.event.FeedItemEvent;
import de.danoeh.antennapod.event.FeedListUpdateEvent;
import de.danoeh.antennapod.event.PlayerStatusEvent;
import de.danoeh.antennapod.event.PlaylistEvent;
import de.danoeh.antennapod.event.QueueEvent;
import de.danoeh.antennapod.storage.preferences.PlusSyncSettings;

public class PlusSyncWorker extends Worker {
    private static final String TAG = "PlusSyncWorker";
    private static final String WORK_PERIODIC = "PlusSyncPeriodic";
    private static final String WORK_SOON = "PlusSyncSoon";

    public PlusSyncWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    public static void register(Context context) {
        Context appContext = context.getApplicationContext();
        EventBus.getDefault().register(new Trigger(appContext));
        PlusNow.register(appContext);
        if (PlusSyncSettings.isLinked(appContext)) {
            enqueuePeriodic(appContext);
        }
        if (PlusSyncSettings.isRestored(appContext)) {
            syncSoon(appContext);
        }
    }

    public static void importDatabase(Context context, Uri uri) throws IOException {
        PlusSync.importDatabase(context.getApplicationContext(), uri);
    }

    private static Constraints constraints() {
        return new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
    }

    static void enqueuePeriodic(Context context) {
        PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(PlusSyncWorker.class, 15, TimeUnit.MINUTES)
                .setConstraints(constraints())
                .build();
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_PERIODIC,
                ExistingPeriodicWorkPolicy.KEEP, request);
    }

    static void syncSoon(Context context) {
        if (!PlusSyncSettings.isLinked(context)) {
            return;
        }
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(PlusSyncWorker.class)
                .setConstraints(constraints())
                .setInitialDelay(30, TimeUnit.SECONDS)
                .build();
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_SOON, ExistingWorkPolicy.REPLACE, request);
    }

    static void cancel(Context context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_PERIODIC);
        WorkManager.getInstance(context).cancelUniqueWork(WORK_SOON);
    }

    @NonNull
    @Override
    public Result doWork() {
        try {
            PlusSync.sync(getApplicationContext());
            return Result.success();
        } catch (Exception e) {
            Log.e(TAG, Log.getStackTraceString(e));
            return Result.retry();
        }
    }

    public static class Trigger {
        private final Context context;

        Trigger(Context context) {
            this.context = context;
        }

        @Subscribe(threadMode = ThreadMode.ASYNC)
        public void onFeedItemEvent(FeedItemEvent event) {
            syncSoon(context);
        }

        @Subscribe(threadMode = ThreadMode.ASYNC)
        public void onPlayerStatusEvent(PlayerStatusEvent event) {
            syncSoon(context);
        }

        @Subscribe(threadMode = ThreadMode.ASYNC)
        public void onQueueEvent(QueueEvent event) {
            syncSoon(context);
        }

        @Subscribe(threadMode = ThreadMode.ASYNC)
        public void onPlaylistEvent(PlaylistEvent event) {
            syncSoon(context);
        }

        @Subscribe(threadMode = ThreadMode.ASYNC)
        public void onFeedListUpdateEvent(FeedListUpdateEvent event) {
            syncSoon(context);
        }

        @Subscribe(threadMode = ThreadMode.ASYNC)
        public void onAdSkipActionEvent(AdSkipActionEvent event) {
            syncSoon(context);
        }
    }
}
