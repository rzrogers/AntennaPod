package de.danoeh.antennapod.ui.screen.plussync;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;
import android.util.Log;
import android.util.TypedValue;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Date;
import java.util.Locale;

import de.danoeh.antennapod.R;
import de.danoeh.antennapod.storage.preferences.PlusSyncSettings;
import de.danoeh.antennapod.ui.common.ToolbarActivity;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

public class PlusScanActivity extends ToolbarActivity {
    private static final String TAG = "PlusScanActivity";
    private static final long REFRESH_MS = 10000;
    private static final int COLOR_AD = 0xFFE0742B;
    private static final int COLOR_INTRO = 0xFF1565C0;
    private static final int COLOR_OUTRO = 0xFF7A5BC7;

    private LinearLayout content;
    private Disposable disposable;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresh = this::load;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        setTitle(R.string.plus_scan_title);
        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        content.setPadding(pad, pad, pad, pad);
        scroll.addView(content);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        load();
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refresh);
        if (disposable != null) {
            disposable.dispose();
        }
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void load() {
        handler.removeCallbacks(refresh);
        if (disposable != null) {
            disposable.dispose();
        }
        String server = PlusSyncSettings.getServer(this);
        String token = PlusSyncSettings.getToken(this);
        disposable = Observable.fromCallable(() -> {
            JSONObject scans = PlusServer.get(server, token, "/api/scans", 20);
            try {
                scans.put("transcripts", PlusServer.get(server, token, "/api/transcripts", 20));
            } catch (Exception e) {
                Log.e(TAG, Log.getStackTraceString(e));
            }
            return scans;
        })
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::show, error -> {
                    Log.e(TAG, Log.getStackTraceString(error));
                    content.removeAllViews();
                    addText(getString(R.string.plus_scan_error, String.valueOf(error.getMessage())), false);
                    handler.postDelayed(refresh, REFRESH_MS);
                });
    }

    private String left(long at) {
        long minutes = Math.max(0, Math.round((at - System.currentTimeMillis()) / 60000.0));
        String time = DateFormat.getTimeFormat(this).format(new Date(at));
        if (minutes < 1) {
            return getString(R.string.plus_scan_left_soon);
        }
        String span = minutes >= 60 ? getString(R.string.plus_scan_left_hours, minutes / 60, minutes % 60)
                : getString(R.string.plus_scan_left_minutes, minutes);
        return getString(R.string.plus_scan_left, span, time);
    }

    private void retry(long episodeId) {
        String server = PlusSyncSettings.getServer(this);
        String token = PlusSyncSettings.getToken(this);
        disposable = Observable.fromCallable(() ->
                        PlusServer.post(server, token, "/api/scans/" + episodeId + "/retry", new JSONObject()))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(r -> load(), error -> Log.e(TAG, Log.getStackTraceString(error)));
    }

    private void show(JSONObject data) {
        content.removeAllViews();
        addText(getString(R.string.plus_scan_intro), false);
        addText(getString(R.string.plus_scan_totals, data.optInt("done"), data.optInt("waiting"),
                data.optInt("failed"), formatBytes(data.optLong("usedBytes"))), true);

        JSONObject current = data.optJSONObject("current");
        if (current != null) {
            addHeading(getString(R.string.plus_scan_now));
            addText(current.optString("title"), true);
            addText(current.optString("feedTitle") + " · " + stepName(current.optString("step")), false);
        }

        JSONObject transcripts = data.optJSONObject("transcripts");
        if (transcripts != null) {
            addHeading(getString(R.string.plus_scan_worker));
            JSONArray workers = transcripts.optJSONArray("workers");
            if (workers == null || workers.length() == 0) {
                addText(getString(R.string.plus_scan_worker_none), false);
            } else {
                addText(getString(R.string.plus_scan_worker_totals, transcripts.optInt("done"),
                        transcripts.optInt("waiting")), false);
                JSONObject estimate = transcripts.optJSONObject("estimate");
                JSONObject now = transcripts.optJSONObject("current");
                if (now != null) {
                    addText(now.optString("title"), true);
                    addText(estimate != null && !estimate.isNull("currentDoneAt")
                            ? getString(R.string.plus_scan_transcribing_left, left(estimate.optLong("currentDoneAt")))
                            : getString(R.string.plus_scan_transcribing), false);
                }
                if (estimate != null && estimate.optInt("backlogCount") > 0) {
                    addText(getString(R.string.plus_scan_transcripts_left, estimate.optInt("backlogCount"),
                            left(estimate.optLong("backlogDoneAt"))), false);
                }
                JSONObject summaries = transcripts.optJSONObject("summaryEstimate");
                if (transcripts.optInt("shows") > 0) {
                    addText(getString(R.string.plus_scan_summaries, transcripts.optInt("summaries"),
                            transcripts.optInt("summariesWaiting")), false);
                }
                if (summaries != null && summaries.optInt("backlogCount") > 0) {
                    addText(getString(R.string.plus_scan_summaries_left, left(summaries.optLong("backlogDoneAt"))),
                            false);
                }
            }
            JSONArray hints = transcripts.optJSONArray("hints");
            if (hints != null && hints.length() > 0) {
                addHeading(getString(R.string.plus_scan_hints));
                for (int i = 0; i < hints.length(); i++) {
                    JSONObject h = hints.optJSONObject(i);
                    String result = h.isNull("result") ? getString(R.string.plus_scan_hint_waiting)
                            : "found".equals(h.optString("result")) ? getString(R.string.plus_scan_hint_found)
                            : getString(R.string.plus_scan_hint_not_found);
                    addText(h.optString("title"), true);
                    addText(h.optString("feedTitle") + " · " + result, false);
                }
            }
        }

        addHeading(getString(R.string.plus_scan_recent));
        JSONArray recent = data.optJSONArray("recent");
        if (recent == null || recent.length() == 0) {
            addText(getString(R.string.plus_scan_none_yet), false);
        }
        for (int i = 0; recent != null && i < recent.length(); i++) {
            JSONObject r = recent.optJSONObject(i);
            addText(r.optString("title"), true);
            addText(r.optString("feedTitle"), false);
            JSONArray ranges = r.optJSONArray("ranges");
            ScanBar bar = new ScanBar(this, ranges, r.optLong("durationMs"));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(8));
            params.setMargins(0, dp(6), 0, dp(4));
            content.addView(bar, params);
            addText(foundText(ranges), false);
            space(12);
        }

        addHeading(getString(R.string.plus_scan_next));
        JSONArray next = data.optJSONArray("next");
        if (next == null || next.length() == 0) {
            addText(getString(R.string.plus_scan_none_yet), false);
        }
        for (int i = 0; next != null && i < next.length(); i++) {
            JSONObject n = next.optJSONObject(i);
            addText((i + 1) + ". " + n.optString("title"), true);
            addText(n.optString("feedTitle") + " · " + n.optString("reason"), false);
            space(8);
        }
        int more = data.optInt("waiting") - (next != null ? next.length() : 0);
        if (more > 0) {
            addText(getString(R.string.plus_scan_more, more), false);
        }

        JSONArray failed = data.optJSONArray("failedRows");
        if (failed != null && failed.length() > 0) {
            addHeading(getString(R.string.plus_scan_failed));
            for (int i = 0; i < failed.length(); i++) {
                JSONObject f = failed.optJSONObject(i);
                addText(f.optString("title"), true);
                addText(f.optString("feedTitle") + " · " + f.optString("error"), false);
                Button button = new Button(this);
                button.setText(R.string.plus_scan_retry);
                long id = f.optLong("id");
                button.setOnClickListener(v -> retry(id));
                content.addView(button);
                space(8);
            }
        }

        addHeading(getString(R.string.plus_scan_turned_on));
        JSONArray playlists = data.optJSONArray("playlists");
        JSONArray shows = data.optJSONArray("shows");
        int count = 0;
        for (int i = 0; playlists != null && i < playlists.length(); i++) {
            JSONObject p = playlists.optJSONObject(i);
            addText(p.optString("name") + " · " + modesText(p), false);
            count++;
        }
        for (int i = 0; shows != null && i < shows.length(); i++) {
            JSONObject s = shows.optJSONObject(i);
            addText(s.optString("title") + " · " + modesText(s), false);
            count++;
        }
        if (count == 0) {
            addText(getString(R.string.plus_scan_none_on), false);
        }
        handler.postDelayed(refresh, REFRESH_MS);
    }

    private String modesText(JSONObject o) {
        String[] names = {getString(R.string.skip_mode_off), getString(R.string.skip_mode_ask),
                getString(R.string.skip_mode_auto)};
        int ads = Math.max(0, Math.min(2, o.optInt("skipAds")));
        int intros = Math.max(0, Math.min(2, o.optInt("skipIntros")));
        return getString(R.string.plus_scan_modes, names[ads], names[intros]);
    }

    private String foundText(JSONArray ranges) {
        if (ranges == null || ranges.length() == 0) {
            return getString(R.string.plus_scan_found_none);
        }
        int ads = 0;
        long adMs = 0;
        StringBuilder text = new StringBuilder();
        String intro = null;
        String outro = null;
        for (int i = 0; i < ranges.length(); i++) {
            JSONObject r = ranges.optJSONObject(i);
            long length = r.optLong("end") - r.optLong("start");
            if ("intro".equals(r.optString("kind"))) {
                intro = getString(R.string.plus_scan_intro_found, clock(length));
            } else if ("outro".equals(r.optString("kind"))) {
                outro = getString(R.string.plus_scan_outro_found, clock(length));
            } else {
                ads++;
                adMs += length;
            }
        }
        if (ads > 0) {
            text.append(getResources().getQuantityString(R.plurals.plus_scan_ads_found, ads, ads, clock(adMs)));
        }
        for (String part : new String[]{intro, outro}) {
            if (part != null) {
                text.append(text.length() > 0 ? " · " : "").append(part);
            }
        }
        return text.toString();
    }

    private String stepName(String step) {
        if ("downloading again".equals(step)) {
            return getString(R.string.plus_scan_step_again);
        } else if ("comparing".equals(step)) {
            return getString(R.string.plus_scan_step_comparing);
        }
        return getString(R.string.plus_scan_step_downloading);
    }

    private static String clock(long ms) {
        long seconds = Math.round(ms / 1000.0);
        return String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60);
    }

    private static String formatBytes(long bytes) {
        if (bytes >= 1_000_000_000L) {
            return String.format(Locale.US, "%.1f GB", bytes / 1e9);
        }
        return String.format(Locale.US, "%d MB", bytes / 1_000_000L);
    }

    private void addHeading(String text) {
        space(16);
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setPadding(0, 0, 0, dp(8));
        content.addView(view);
    }

    private void addText(String text, boolean bold) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, bold ? 16 : 14);
        if (bold) {
            view.setTypeface(Typeface.DEFAULT_BOLD);
        } else {
            view.setAlpha(0.75f);
        }
        content.addView(view);
    }

    private void space(int heightDp) {
        View view = new View(this);
        content.addView(view, new LinearLayout.LayoutParams(1, dp(heightDp)));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static class ScanBar extends View {
        private final JSONArray ranges;
        private final long durationMs;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        ScanBar(Context context, JSONArray ranges, long durationMs) {
            super(context);
            this.ranges = ranges;
            this.durationMs = durationMs;
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            float width = getWidth();
            float height = getHeight();
            paint.setColor(0x33808080);
            canvas.drawRoundRect(0, 0, width, height, height / 2, height / 2, paint);
            if (ranges == null || durationMs <= 0) {
                return;
            }
            for (int i = 0; i < ranges.length(); i++) {
                JSONObject r = ranges.optJSONObject(i);
                String kind = r.optString("kind");
                paint.setColor("intro".equals(kind) ? COLOR_INTRO : "outro".equals(kind) ? COLOR_OUTRO : COLOR_AD);
                float start = width * r.optLong("start") / durationMs;
                float end = Math.max(start + 3, width * r.optLong("end") / durationMs);
                canvas.drawRect(start, 0, Math.min(width, end), height, paint);
            }
        }
    }
}
