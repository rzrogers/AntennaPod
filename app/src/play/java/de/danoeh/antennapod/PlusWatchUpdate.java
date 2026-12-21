package de.danoeh.antennapod;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.wear.remote.interactions.RemoteActivityHelper;
import com.google.android.gms.wearable.ChannelClient;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.Wearable;
import de.danoeh.antennapod.net.sync.wearinterface.PlusWear;
import de.danoeh.antennapod.ui.screen.plussync.PlusWatchApp;
import org.apache.commons.io.IOUtils;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;

final class PlusWatchUpdate {
    enum Step {
        CHECKING, NO_WATCH, NO_ANSWER, UP_TO_DATE, AVAILABLE, SENDING, INSTALLING, CONFIRM, PERMISSION, BUSY, FAILED,
        DONE
    }

    static final class State {
        final Step step;
        final int progress;

        State(Step step, int progress) {
            this.step = step;
            this.progress = progress;
        }
    }

    private static final String TAG = "PlusWatchUpdate";
    private static final String ASSET_APK = "plus-watch.apk";
    private static final String PREF_WATCH_CODE = "watch_code";
    private static final String PREF_ASKED_CODE = "asked_code";
    private static final String UPDATE_SCREEN = "antennapodplus://watch-update";
    private static final long ANSWER_MILLIS = 10_000;
    private static final long SENDING_MILLIS = 90_000;
    private static final long INSTALLING_MILLIS = 120_000;
    private static final long INSTALLING_POLL_MILLIS = 5_000;
    private static final MutableLiveData<State> STATE = new MutableLiveData<>();
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static final Handler TIMEOUTS = new Handler(Looper.getMainLooper());
    private static String nodeId;
    private static String nodeName = "";
    private static int watchBuild;
    private static long backgroundCheckAt = -ANSWER_MILLIS;

    private PlusWatchUpdate() {
    }

    static LiveData<State> getState() {
        return STATE;
    }

    static String getWatchName() {
        return nodeName;
    }

    static int getWatchBuild() {
        return watchBuild;
    }

    static boolean isRunning() {
        State state = STATE.getValue();
        return state != null && (state.step == Step.SENDING || state.step == Step.INSTALLING);
    }

    private static boolean isExpectingWatch() {
        State state = STATE.getValue();
        return isRunning() || state != null && (state.step == Step.CONFIRM || state.step == Step.PERMISSION);
    }

    @Nullable
    static JSONObject getBundled(Context context) {
        try (InputStream in = context.getAssets().open(PlusWatchApp.ASSET_INFO)) {
            return new JSONObject(IOUtils.toString(in, StandardCharsets.UTF_8));
        } catch (IOException | JSONException e) {
            Log.d(TAG, "This build has no watch app inside", e);
            return null;
        }
    }

    static int getBundledBuild(Context context) {
        JSONObject bundled = getBundled(context);
        return bundled == null ? 0 : bundled.optInt("build");
    }

    static void checkInBackground(Context context) {
        JSONObject bundled = getBundled(context);
        if (bundled == null || isRunning()
                || bundled.optString("code").equals(getPrefs(context).getString(PREF_WATCH_CODE, null))) {
            return;
        }
        backgroundCheckAt = SystemClock.elapsedRealtime();
        askVersion(context);
    }

    static void check(Context context) {
        setState(Step.CHECKING, 0);
        failAfter(ANSWER_MILLIS, Step.NO_ANSWER);
        askVersion(context);
    }

    static void send(Context context) {
        JSONObject bundled = getBundled(context);
        if (bundled == null || nodeId == null) {
            setState(Step.FAILED, 0);
            return;
        }
        setState(Step.SENDING, 0);
        failAfter(SENDING_MILLIS, Step.FAILED);
        message(context, PlusWear.WATCH_APP_OFFER, bundled.toString().getBytes(StandardCharsets.UTF_8));
    }

    static void cancel(Context context) {
        TIMEOUTS.removeCallbacksAndMessages(null);
        STATE.setValue(null);
        message(context, PlusWear.WATCH_APP_CANCEL, new byte[0]);
    }

    static void markAsked(Context context) {
        JSONObject bundled = getBundled(context);
        if (bundled != null) {
            getPrefs(context).edit().putString(PREF_ASKED_CODE, bundled.optString("code")).apply();
        }
    }

    static boolean handle(Context context, String path, String sourceNodeId, byte[] data) {
        if (!PlusWear.WATCH_APP_VERSION.equals(path) && !PlusWear.WATCH_APP_STATUS.equals(path)) {
            return false;
        }
        try {
            JSONObject json = new JSONObject(new String(data, StandardCharsets.UTF_8));
            Context app = context.getApplicationContext();
            HANDLER.post(() -> {
                if (PlusWear.WATCH_APP_VERSION.equals(path)) {
                    onVersion(app, sourceNodeId, json);
                } else {
                    onStatus(app, json);
                }
            });
        } catch (JSONException e) {
            Log.w(TAG, "Ignoring malformed message: " + path, e);
        }
        return true;
    }

    static boolean onChannelOpened(Context context, ChannelClient.Channel channel) {
        if (!PlusWear.WATCH_APP_CHANNEL.equals(channel.getPath())) {
            return false;
        }
        Context app = context.getApplicationContext();
        Wearable.getChannelClient(app).getOutputStream(channel).addOnSuccessListener(stream -> new Thread(() -> {
            try (OutputStream out = stream; InputStream in = app.getAssets().open(ASSET_APK)) {
                IOUtils.copy(in, out);
            } catch (IOException e) {
                Log.w(TAG, "Sending the watch app ended early", e);
            }
        }, TAG).start()).addOnFailureListener(e -> Log.w(TAG, "Could not open channel output", e));
        return true;
    }

    private static void onVersion(Context context, String sourceNodeId, JSONObject version) {
        JSONObject bundled = getBundled(context);
        if (bundled == null) {
            return;
        }
        String code = version.optString("code");
        nodeId = sourceNodeId;
        watchBuild = version.optInt("build");
        boolean changed = !bundled.optString("code").equals(code) && bundled.optInt("build") > watchBuild;
        SharedPreferences prefs = getPrefs(context);
        prefs.edit()
                .putString(PREF_WATCH_CODE, code)
                .putString(PlusWatchApp.PREF_READY_FOR, changed ? nodeName : null)
                .apply();
        State state = STATE.getValue();
        if (isExpectingWatch()) {
            if (!changed) {
                TIMEOUTS.removeCallbacksAndMessages(null);
                setState(Step.DONE, 100);
            }
        } else if (state != null && (state.step == Step.CHECKING || state.step == Step.NO_ANSWER)) {
            TIMEOUTS.removeCallbacksAndMessages(null);
            setState(changed ? Step.AVAILABLE : Step.UP_TO_DATE, 0);
        } else if (changed && SystemClock.elapsedRealtime() - backgroundCheckAt < ANSWER_MILLIS
                && !bundled.optString("code").equals(prefs.getString(PREF_ASKED_CODE, null))) {
            backgroundCheckAt = -ANSWER_MILLIS;
            setState(Step.AVAILABLE, 0);
            context.startActivity(new Intent(context, PlusWatchUpdateActivity.class)
                    .putExtra(PlusWatchUpdateActivity.EXTRA_OFFER, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    }

    private static void onStatus(Context context, JSONObject status) {
        if (!isExpectingWatch()) {
            return;
        }
        switch (status.optString("state")) {
            case PlusWear.APP_STATE_RECEIVING:
                setState(Step.SENDING, status.optInt("progress"));
                failAfter(SENDING_MILLIS, Step.FAILED);
                break;
            case PlusWear.APP_STATE_INSTALLING:
                setState(Step.INSTALLING, 100);
                failAfter(INSTALLING_MILLIS, Step.FAILED);
                pollWhileInstalling(context);
                break;
            case PlusWear.APP_STATE_CONFIRM:
                TIMEOUTS.removeCallbacksAndMessages(null);
                openOnWatch(context, Step.CONFIRM);
                break;
            case PlusWear.APP_STATE_PERMISSION:
                TIMEOUTS.removeCallbacksAndMessages(null);
                openOnWatch(context, Step.PERMISSION);
                break;
            case PlusWear.APP_STATE_BUSY:
                TIMEOUTS.removeCallbacksAndMessages(null);
                setState(Step.BUSY, 0);
                break;
            case PlusWear.APP_STATE_FAILED:
                TIMEOUTS.removeCallbacksAndMessages(null);
                setState(Step.FAILED, 0);
                break;
            default:
                break;
        }
    }

    private static void openOnWatch(Context context, Step step) {
        State state = STATE.getValue();
        setState(step, 100);
        if (state != null && state.step == step) {
            return;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW)
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .setData(Uri.parse(UPDATE_SCREEN));
        new RemoteActivityHelper(context, Executors.newSingleThreadExecutor()).startRemoteActivity(intent, nodeId);
    }

    private static void pollWhileInstalling(Context context) {
        TIMEOUTS.postDelayed(() -> {
            State state = STATE.getValue();
            if (state != null && state.step == Step.INSTALLING) {
                message(context, PlusWear.WATCH_APP_VERSION, new byte[0]);
                pollWhileInstalling(context);
            }
        }, INSTALLING_POLL_MILLIS);
    }

    private static void askVersion(Context context) {
        Wearable.getNodeClient(context).getConnectedNodes().addOnSuccessListener(nodes -> {
            Node found = null;
            for (Node node : nodes) {
                if (found == null || node.isNearby() && !found.isNearby()) {
                    found = node;
                }
            }
            if (found == null) {
                noWatch();
                return;
            }
            nodeId = found.getId();
            nodeName = found.getDisplayName();
            message(context, PlusWear.WATCH_APP_VERSION, new byte[0]);
        }).addOnFailureListener(e -> {
            Log.d(TAG, "Could not look for a watch", e);
            noWatch();
        });
    }

    private static void noWatch() {
        State state = STATE.getValue();
        if (state != null && state.step == Step.CHECKING) {
            TIMEOUTS.removeCallbacksAndMessages(null);
            setState(Step.NO_WATCH, 0);
        }
    }

    private static void message(Context context, String path, byte[] data) {
        if (nodeId == null) {
            return;
        }
        Wearable.getMessageClient(context).sendMessage(nodeId, path, data)
                .addOnFailureListener(e -> Log.w(TAG, "Could not send " + path, e));
    }

    private static void failAfter(long millis, Step step) {
        TIMEOUTS.removeCallbacksAndMessages(null);
        TIMEOUTS.postDelayed(() -> {
            TIMEOUTS.removeCallbacksAndMessages(null);
            setState(step, 0);
        }, millis);
    }

    private static void setState(Step step, int progress) {
        STATE.setValue(new State(step, progress));
    }

    private static SharedPreferences getPrefs(Context context) {
        return context.getSharedPreferences(PlusWatchApp.PREFS, Context.MODE_PRIVATE);
    }
}
