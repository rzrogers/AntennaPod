package de.danoeh.antennapod.ui.screen.plussync;

import android.content.Context;
import android.content.Intent;

import de.danoeh.antennapod.R;

import java.io.IOException;
import java.io.InputStream;

public final class PlusWatchApp {
    public static final String PREFS = "plus_watch_app";
    public static final String PREF_READY_FOR = "ready_for";
    public static final String ASSET_INFO = "plus-watch.json";
    private static final String ACTION_OPEN = "de.danoeh.antennapod.intents.PLUS_WATCH_APP";
    private static final String ACTION_CHECK = "de.danoeh.antennapod.intents.PLUS_WATCH_CHECK";

    private PlusWatchApp() {
    }

    public static boolean isAvailable(Context context) {
        try (InputStream in = context.getAssets().open(ASSET_INFO)) {
            return in.read() >= 0;
        } catch (IOException e) {
            return false;
        }
    }

    public static String getSummary(Context context) {
        String readyFor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PREF_READY_FOR, null);
        return readyFor == null ? context.getString(R.string.plus_watch_app_summary)
                : context.getString(R.string.plus_watch_app_summary_ready, readyFor);
    }

    public static void open(Context context) {
        context.startActivity(new Intent(ACTION_OPEN).setPackage(context.getPackageName()));
    }

    public static void check(Context context) {
        context.sendBroadcast(new Intent(ACTION_CHECK).setPackage(context.getPackageName()));
    }
}
