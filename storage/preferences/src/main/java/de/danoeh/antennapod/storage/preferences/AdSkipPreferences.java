package de.danoeh.antennapod.storage.preferences;

import android.content.Context;
import android.content.SharedPreferences;

public final class AdSkipPreferences {
    public static final int MODE_OFF = 0;
    public static final int MODE_ASK = 1;
    public static final int MODE_AUTO = 2;
    public static final int KIND_AD = 0;
    public static final int KIND_INTRO = 1;
    public static final int KIND_OUTRO = 2;

    private static final String PREF_NAME = "antennapod_plus_ad_skip";
    private static final String ADS_PREFIX = "ads_";
    private static final String INTROS_PREFIX = "intros_";
    private static final String PLAYLIST_ADS_PREFIX = "playlist_ads_";
    private static final String PLAYLIST_INTROS_PREFIX = "playlist_intros_";
    private static final String SUMMARIES_PREFIX = "summaries_";

    private AdSkipPreferences() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    private static String key(long feedId, boolean ads) {
        return (ads ? ADS_PREFIX : INTROS_PREFIX) + feedId;
    }

    public static int getAdsMode(Context context, long feedId) {
        return prefs(context).getInt(key(feedId, true), MODE_OFF);
    }

    public static void setAdsMode(Context context, long feedId, int mode) {
        prefs(context).edit().putInt(key(feedId, true), mode).apply();
    }

    public static int getIntrosMode(Context context, long feedId) {
        return prefs(context).getInt(key(feedId, false), MODE_OFF);
    }

    public static void setIntrosMode(Context context, long feedId, int mode) {
        prefs(context).edit().putInt(key(feedId, false), mode).apply();
    }

    public static int getMode(Context context, long feedId, int kind) {
        return kind == KIND_AD ? getAdsMode(context, feedId) : getIntrosMode(context, feedId);
    }

    public static int getPlaylistMode(Context context, long playlistId, boolean ads) {
        return prefs(context).getInt((ads ? PLAYLIST_ADS_PREFIX : PLAYLIST_INTROS_PREFIX) + playlistId, MODE_OFF);
    }

    public static void setPlaylistMode(Context context, long playlistId, boolean ads, int mode) {
        prefs(context).edit().putInt((ads ? PLAYLIST_ADS_PREFIX : PLAYLIST_INTROS_PREFIX) + playlistId, mode).apply();
    }

    public static boolean hasSummariesSetting(Context context, long feedId) {
        return prefs(context).contains(SUMMARIES_PREFIX + feedId);
    }

    public static boolean getSummaries(Context context, long feedId) {
        return prefs(context).getBoolean(SUMMARIES_PREFIX + feedId, false);
    }

    public static void setSummaries(Context context, long feedId, boolean on) {
        prefs(context).edit().putBoolean(SUMMARIES_PREFIX + feedId, on).apply();
    }

    public static int getMode(Context context, long feedId, Iterable<Long> playlistIds, int kind) {
        int mode = getMode(context, feedId, kind);
        for (Long playlistId : playlistIds) {
            mode = Math.max(mode, getPlaylistMode(context, playlistId, kind == KIND_AD));
        }
        return mode;
    }
}
