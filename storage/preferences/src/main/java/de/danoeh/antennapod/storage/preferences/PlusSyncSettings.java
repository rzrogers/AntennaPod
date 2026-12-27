package de.danoeh.antennapod.storage.preferences;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.UUID;

public final class PlusSyncSettings {
    private static final String PREF_NAME = "antennapod_plus_sync";
    private static final String SERVER = "server";
    private static final String TOKEN = "token";
    private static final String DEVICE_ID = "device_id";
    private static final String CURSOR = "cursor";
    private static final String LAST_SYNC = "last_sync";
    private static final String PLAYLIST_UUID_PREFIX = "playlist_uuid_";
    private static final String FETCH_VERSION = "fetch_version";
    private static final String RESTORED = "restored";

    private PlusSyncSettings() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static boolean isLinked(Context context) {
        return getToken(context) != null;
    }

    public static String getServer(Context context) {
        return prefs(context).getString(SERVER, null);
    }

    public static String getToken(Context context) {
        return prefs(context).getString(TOKEN, null);
    }

    public static String getDeviceId(Context context) {
        return prefs(context).getString(DEVICE_ID, null);
    }

    public static long getCursor(Context context) {
        return prefs(context).getLong(CURSOR, -1);
    }

    public static long getLastSync(Context context) {
        return prefs(context).getLong(LAST_SYNC, 0);
    }

    public static void setLinked(Context context, String server, String token, String deviceId) {
        prefs(context).edit()
                .putString(SERVER, server)
                .putString(TOKEN, token)
                .putString(DEVICE_ID, deviceId)
                .putLong(CURSOR, -1)
                .putLong(LAST_SYNC, 0)
                .putInt(FETCH_VERSION, 1)
                .remove(RESTORED)
                .commit();
    }

    public static void setSynced(Context context, long cursor) {
        prefs(context).edit()
                .putLong(CURSOR, cursor)
                .putLong(LAST_SYNC, System.currentTimeMillis())
                .commit();
    }

    public static void unlink(Context context) {
        prefs(context).edit()
                .remove(SERVER)
                .remove(TOKEN)
                .remove(DEVICE_ID)
                .remove(CURSOR)
                .remove(LAST_SYNC)
                .remove(RESTORED)
                .commit();
    }

    public static synchronized String getPlaylistUuid(Context context, long playlistId) {
        String key = PLAYLIST_UUID_PREFIX + playlistId;
        String uuid = prefs(context).getString(key, null);
        if (uuid == null) {
            uuid = UUID.randomUUID().toString();
            prefs(context).edit().putString(key, uuid).commit();
        }
        return uuid;
    }

    public static void setPlaylistUuid(Context context, long playlistId, String uuid) {
        prefs(context).edit().putString(PLAYLIST_UUID_PREFIX + playlistId, uuid).commit();
    }

    public static boolean isRestored(Context context) {
        return prefs(context).getBoolean(RESTORED, false);
    }

    public static void setRestored(Context context, boolean restored) {
        prefs(context).edit().putBoolean(RESTORED, restored).commit();
    }

    public static int getFetchVersion(Context context) {
        return prefs(context).getInt(FETCH_VERSION, 0);
    }

    public static void setFetchVersion(Context context, int version) {
        prefs(context).edit().putInt(FETCH_VERSION, version).commit();
    }
}
