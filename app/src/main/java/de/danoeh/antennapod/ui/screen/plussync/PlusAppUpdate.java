package de.danoeh.antennapod.ui.screen.plussync;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.IntentCompat;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.danoeh.antennapod.BuildConfig;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.net.common.AntennapodHttpClient;
import de.danoeh.antennapod.storage.importexport.DatabaseExporter;
import de.danoeh.antennapod.storage.preferences.PlaybackPreferences;
import de.danoeh.antennapod.storage.preferences.PlusSyncSettings;
import de.danoeh.antennapod.ui.appstartintent.MediaButtonStarter;
import okhttp3.CacheControl;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;

public final class PlusAppUpdate {
    enum Step {
        CHECKING, CHECK_FAILED, UP_TO_DATE, AVAILABLE, PERMISSION, PLAYING, BACKING_UP, NO_BACKUP, DOWNLOADING,
        INSTALLING, CONFIRM, FAILED
    }

    static final class State {
        final Step step;
        final int progress;

        State(Step step, int progress) {
            this.step = step;
            this.progress = progress;
        }
    }

    static final class Release {
        final int build;
        final long size;
        final String url;
        final String sha256;
        final List<String> news;

        Release(int build, long size, String url, String sha256, List<String> news) {
            this.build = build;
            this.size = size;
            this.url = url;
            this.sha256 = sha256;
            this.news = news;
        }
    }

    private static final String TAG = "PlusAppUpdate";
    private static final String RELEASES = "https://api.github.com/repos/rzrogers/AntennaPod/releases?per_page=30";
    private static final String PREFS = "plus_app_update";
    private static final String PREF_CHECKED_AT = "checked_at";
    private static final String PREF_RELEASE = "release";
    private static final String PREF_ASKED = "asked_build";
    private static final String PREF_INSTALLING = "installing_build";
    private static final String DIRECTORY = "plus_app_update";
    private static final long CHECK_EVERY_MILLIS = TimeUnit.HOURS.toMillis(6);
    private static final long PAUSE_WAIT_MILLIS = 5000;
    private static final Pattern VERSION = Pattern.compile("-plus(\\d+)$");
    private static final Pattern TAG_NAME = Pattern.compile("build-(\\d+)");
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final MutableLiveData<State> STATE = new MutableLiveData<>();
    private static volatile State current;
    private static volatile Call call;
    private static volatile boolean cancelled;
    private static volatile boolean backedUp;
    private static volatile boolean skipBackup;
    private static volatile Intent confirmation;

    private PlusAppUpdate() {
    }

    static LiveData<State> getState() {
        return STATE;
    }

    static boolean isRunning() {
        State state = current;
        return state != null && (state.step == Step.BACKING_UP || state.step == Step.DOWNLOADING
                || state.step == Step.INSTALLING);
    }

    private static void setState(Step step, int progress) {
        current = new State(step, progress);
        STATE.postValue(current);
    }

    static int buildOf(@Nullable String versionName) {
        Matcher matcher = VERSION.matcher(versionName == null ? "" : versionName);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
    }

    public static int getInstalledBuild() {
        return buildOf(BuildConfig.VERSION_NAME);
    }

    public static boolean isAvailable() {
        return getInstalledBuild() > 0;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    @Nullable
    static Release getNewer(Context context) {
        String json = prefs(context).getString(PREF_RELEASE, null);
        if (json == null) {
            return null;
        }
        try {
            Release release = newest(new JSONArray(json), getInstalledBuild());
            return release != null && release.build > getInstalledBuild() ? release : null;
        } catch (JSONException e) {
            return null;
        }
    }

    public static String getSummary(Context context) {
        Release release = getNewer(context);
        return release == null ? context.getString(R.string.plus_app_update_summary, getInstalledBuild())
                : context.getString(R.string.plus_app_update_summary_ready, release.build, getInstalledBuild());
    }

    public static void open(Context context) {
        context.startActivity(new Intent(context, PlusAppUpdateActivity.class));
    }

    public static void checkInBackground(AppCompatActivity activity) {
        if (!isAvailable() || isRunning()) {
            return;
        }
        Context context = activity.getApplicationContext();
        WORKER.execute(() -> {
            long since = System.currentTimeMillis() - prefs(context).getLong(PREF_CHECKED_AT, 0);
            if (since < 0 || since >= CHECK_EVERY_MILLIS) {
                try {
                    fetch(context);
                } catch (IOException | JSONException e) {
                    Log.d(TAG, "Could not check for a new build", e);
                }
            }
            Release release = getNewer(context);
            if (release != null && prefs(context).getInt(PREF_ASKED, 0) < release.build) {
                activity.runOnUiThread(() -> {
                    if (activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED) && !isRunning()) {
                        setState(Step.AVAILABLE, 0);
                        activity.startActivity(new Intent(activity, PlusAppUpdateActivity.class)
                                .putExtra(PlusAppUpdateActivity.EXTRA_OFFER, true));
                    }
                });
            }
        });
    }

    static void markAsked(Context context) {
        Release release = getNewer(context);
        if (release != null) {
            prefs(context).edit().putInt(PREF_ASKED, release.build).apply();
        }
    }

    static void check(Context context) {
        setState(Step.CHECKING, 0);
        WORKER.execute(() -> {
            try {
                fetch(context);
                setState(getNewer(context) != null ? Step.AVAILABLE : Step.UP_TO_DATE, 0);
            } catch (IOException | JSONException e) {
                Log.w(TAG, "Could not check for a new build", e);
                setState(Step.CHECK_FAILED, 0);
            }
        });
    }

    private static void fetch(Context context) throws IOException, JSONException {
        Request request = new Request.Builder()
                .url(RELEASES)
                .header("Accept", "application/vnd.github+json")
                .cacheControl(CacheControl.FORCE_NETWORK)
                .build();
        try (Response response = AntennapodHttpClient.getHttpClient().newCall(request).execute()) {
            ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null) {
                throw new IOException("HTTP " + response.code());
            }
            JSONArray releases = new JSONArray(body.string());
            JSONArray newer = new JSONArray();
            for (int i = 0; i < releases.length(); i++) {
                if (tagBuild(releases.getJSONObject(i)) > getInstalledBuild()) {
                    newer.put(releases.getJSONObject(i));
                }
            }
            prefs(context).edit()
                    .putLong(PREF_CHECKED_AT, System.currentTimeMillis())
                    .putString(PREF_RELEASE, newer.toString())
                    .apply();
        }
    }

    private static int tagBuild(JSONObject release) {
        Matcher matcher = TAG_NAME.matcher(release.optString("tag_name"));
        boolean usable = matcher.matches() && !release.optBoolean("draft") && !release.optBoolean("prerelease");
        return usable ? Integer.parseInt(matcher.group(1)) : 0;
    }

    @Nullable
    @VisibleForTesting
    static Release newest(JSONArray releases, int installed) throws JSONException {
        List<JSONObject> newer = new ArrayList<>();
        for (int i = 0; i < releases.length(); i++) {
            if (tagBuild(releases.getJSONObject(i)) > installed) {
                newer.add(releases.getJSONObject(i));
            }
        }
        newer.sort((a, b) -> Integer.compare(tagBuild(b), tagBuild(a)));
        for (int i = 0; i < newer.size(); i++) {
            int build = tagBuild(newer.get(i));
            JSONArray assets = newer.get(i).optJSONArray("assets");
            for (int j = 0; assets != null && j < assets.length(); j++) {
                JSONObject asset = assets.getJSONObject(j);
                String digest = asset.optString("digest");
                if (!asset.optString("name").equals("AntennaPod-plus-build-" + build + ".apk")
                        || !digest.startsWith("sha256:")) {
                    continue;
                }
                List<String> news = new ArrayList<>();
                for (JSONObject release : newer.subList(i, newer.size())) {
                    addNews(news, release.optString("body"));
                }
                return new Release(build, asset.getLong("size"), asset.getString("browser_download_url"),
                        digest.substring("sha256:".length()), news);
            }
        }
        return null;
    }

    private static void addNews(List<String> news, String body) {
        for (String line : body.split("\r?\n")) {
            if (line.startsWith("- ") && !news.contains(line.substring(2).trim())) {
                news.add(line.substring(2).trim());
            }
        }
    }

    static void start(Context context) {
        backedUp = false;
        skipBackup = false;
        proceed(context);
    }

    static void updateWithoutBackup(Context context) {
        skipBackup = true;
        proceed(context);
    }

    static void pauseAndProceed(Context context) {
        setState(backedUp || skipBackup ? Step.DOWNLOADING : Step.BACKING_UP, 0);
        context.sendBroadcast(MediaButtonStarter.createIntent(context, KeyEvent.KEYCODE_MEDIA_PAUSE));
        WORKER.execute(() -> {
            long until = SystemClock.elapsedRealtime() + PAUSE_WAIT_MILLIS;
            while (isPlaying() && SystemClock.elapsedRealtime() < until) {
                SystemClock.sleep(200);
            }
            run(context);
        });
    }

    static void proceed(Context context) {
        if (needsPermission(context)) {
            setState(Step.PERMISSION, 0);
        } else if (isPlaying()) {
            setState(Step.PLAYING, 0);
        } else {
            setState(backedUp || skipBackup ? Step.DOWNLOADING : Step.BACKING_UP, 0);
            WORKER.execute(() -> run(context));
        }
    }

    static boolean needsPermission(Context context) {
        return Build.VERSION.SDK_INT >= 26 && !context.getPackageManager().canRequestPackageInstalls();
    }

    private static boolean isPlaying() {
        return PlaybackPreferences.getCurrentPlayerStatus() == PlaybackPreferences.PLAYER_STATUS_PLAYING;
    }

    static void cancel() {
        cancelled = true;
        Call running = call;
        if (running != null) {
            running.cancel();
        }
        setState(Step.AVAILABLE, 0);
    }

    static boolean isWithoutBackup() {
        return skipBackup;
    }

    private static void run(Context context) {
        cancelled = false;
        Release release = getNewer(context);
        if (release == null) {
            setState(Step.UP_TO_DATE, 0);
            return;
        }
        if (!backedUp && !skipBackup) {
            try {
                backUp(context);
                backedUp = !cancelled;
            } catch (Exception e) {
                Log.w(TAG, "The backup before the update failed", e);
                if (!cancelled) {
                    setState(Step.NO_BACKUP, 0);
                }
                return;
            }
        }
        if (cancelled) {
            return;
        }
        try {
            File apk = download(context, release);
            if (!cancelled && isPlaying()) {
                setState(Step.PLAYING, 0);
            } else if (!cancelled) {
                setState(Step.INSTALLING, 100);
                install(context, apk, release.build);
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "The update failed", e);
            if (!cancelled) {
                setState(Step.FAILED, 0);
            }
        }
    }

    static boolean isBackupPossible(Context context) {
        return PlusSyncSettings.isLinked(context) && PlusSyncSettings.getCursor(context) >= 0;
    }

    private static void backUp(Context context) throws Exception {
        if (!isBackupPossible(context)) {
            throw new IOException("This phone is not linked to a server");
        }
        PlusSync.sync(context);
        File copy = File.createTempFile("plus-backup", ".db", context.getCacheDir());
        try {
            try (FileOutputStream out = new FileOutputStream(copy)) {
                DatabaseExporter.exportToStream(out, context);
            }
            if (cancelled) {
                return;
            }
            JSONObject saved = PlusServer.upload(PlusSyncSettings.getServer(context),
                    PlusSyncSettings.getToken(context), "/api/phone-backups?build=" + getInstalledBuild(), copy,
                    running -> call = running);
            if (saved.optLong("size") != copy.length()) {
                throw new IOException("The server saved " + saved.optLong("size") + " of " + copy.length());
            }
        } finally {
            call = null;
            FileUtils.deleteQuietly(copy);
        }
    }

    private static File download(Context context, Release release) throws IOException {
        File directory = new File(context.getFilesDir(), DIRECTORY);
        FileUtils.forceMkdir(directory);
        File apk = new File(directory, "build-" + release.build + ".apk");
        if (apk.isFile() && release.sha256.equalsIgnoreCase(sha256(apk))) {
            return apk;
        }
        FileUtils.cleanDirectory(directory);
        setState(Step.DOWNLOADING, 0);
        OkHttpClient client = AntennapodHttpClient.getHttpClient().newBuilder().cache(null).build();
        call = client.newCall(new Request.Builder().url(release.url).build());
        File part = new File(directory, "download.part");
        try (Response response = call.execute()) {
            ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null) {
                throw new IOException("HTTP " + response.code());
            }
            try (InputStream in = body.byteStream(); OutputStream out = new FileOutputStream(part)) {
                byte[] buffer = new byte[64 * 1024];
                long total = 0;
                int shown = 0;
                int count;
                while ((count = in.read(buffer)) >= 0) {
                    out.write(buffer, 0, count);
                    total += count;
                    int percent = (int) Math.min(100, total * 100 / Math.max(1, release.size));
                    if (percent > shown && !cancelled) {
                        shown = percent;
                        setState(Step.DOWNLOADING, percent);
                    }
                }
            }
        } finally {
            call = null;
        }
        if (part.length() != release.size || !release.sha256.equalsIgnoreCase(sha256(part))) {
            throw new IOException("The update did not arrive whole");
        }
        PackageInfo info = context.getPackageManager().getPackageArchiveInfo(part.getPath(), 0);
        if (info == null || !context.getPackageName().equals(info.packageName)
                || buildOf(info.versionName) != release.build) {
            throw new IOException("The file is not build " + release.build + " of this app");
        }
        FileUtils.moveFile(part, apk);
        return apk;
    }

    private static String sha256(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = in.read(buffer)) >= 0) {
                digest.update(buffer, 0, count);
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest()) {
                hex.append(String.format(Locale.ROOT, "%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static void install(Context context, File apk, int build) throws IOException {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        for (PackageInstaller.SessionInfo old : installer.getMySessions()) {
            installer.abandonSession(old.getSessionId());
        }
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        params.setSize(apk.length());
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }
        prefs(context).edit().putInt(PREF_INSTALLING, build).commit();
        confirmation = null;
        int sessionId = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(sessionId)) {
            try (InputStream in = new FileInputStream(apk);
                    OutputStream out = session.openWrite("phone.apk", 0, apk.length())) {
                IOUtils.copy(in, out);
                session.fsync(out);
            }
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            session.commit(PendingIntent.getBroadcast(context, sessionId,
                    new Intent(context, PlusAppUpdateReceiver.class), flags).getIntentSender());
        }
    }

    static void onInstallStatus(@NonNull Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        Log.d(TAG, "Install status " + status + ": "
                + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
        State state = current;
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            confirmation = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent.class);
            setState(Step.CONFIRM, 100);
        } else if (status != PackageInstaller.STATUS_SUCCESS && state != null
                && (state.step == Step.INSTALLING || state.step == Step.CONFIRM)) {
            setState(status == PackageInstaller.STATUS_FAILURE_ABORTED ? Step.AVAILABLE : Step.FAILED, 0);
        }
    }

    @Nullable
    static Intent takeConfirmation() {
        Intent intent = confirmation;
        confirmation = null;
        return intent;
    }

    static boolean finishInstalled(Context context) {
        FileUtils.deleteQuietly(new File(context.getFilesDir(), DIRECTORY));
        boolean ours = prefs(context).getInt(PREF_INSTALLING, 0) == getInstalledBuild() && isAvailable();
        prefs(context).edit().remove(PREF_INSTALLING).apply();
        return ours;
    }
}
