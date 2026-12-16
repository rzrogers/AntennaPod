package de.danoeh.antennapod.ui.screen.plussync;

import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.MenuItem;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.button.MaterialButton;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import de.danoeh.antennapod.R;
import de.danoeh.antennapod.model.feed.Feed;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedItemFilter;
import de.danoeh.antennapod.model.feed.SortOrder;
import de.danoeh.antennapod.storage.database.DBReader;
import de.danoeh.antennapod.storage.preferences.AdScans;
import de.danoeh.antennapod.ui.common.ThemeUtils;
import de.danoeh.antennapod.ui.common.ToolbarActivity;
import de.danoeh.antennapod.ui.episodeslist.EpisodeMultiSelectActionHandler;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

public class PlusCatchUpActivity extends ToolbarActivity {
    public static final String EXTRA_FEED_ID = "feedId";
    private static final String TAG = "PlusCatchUpActivity";
    private static final int BITS_SHOWN = 5;

    private LinearLayout content;
    private Disposable disposable;
    private boolean allBits = false;

    public static void start(Context context, long feedId) {
        context.startActivity(new Intent(context, PlusCatchUpActivity.class).putExtra(EXTRA_FEED_ID, feedId));
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        setTitle(R.string.catch_up_title);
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

    private static class Data {
        Feed feed;
        List<FeedItem> backlog;
        JSONObject show;
    }

    private void load() {
        long feedId = getIntent().getLongExtra(EXTRA_FEED_ID, 0);
        disposable = Observable.fromCallable(() -> {
            Data data = new Data();
            data.feed = DBReader.getFeed(feedId, false, 0, Integer.MAX_VALUE);
            List<FeedItem> items = DBReader.getFeedItemList(data.feed, FeedItemFilter.unfiltered(),
                    SortOrder.DATE_NEW_OLD, 0, Integer.MAX_VALUE);
            for (FeedItem item : items) {
                item.setFeed(data.feed);
            }
            data.backlog = PlusSummaries.backlog(this, items);
            data.show = PlusSummaries.getShow(this, data.feed);
            return data;
        })
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::show, error -> Log.e(TAG, Log.getStackTraceString(error)));
    }

    private void show(Data data) {
        content.removeAllViews();
        List<FeedItem> eps = data.backlog;
        addText(data.feed.getTitle(), 14, false, true);
        if (eps.isEmpty()) {
            addText(getString(R.string.catch_up_none), 15, false, false);
            return;
        }
        FeedItem newest = eps.get(0);
        FeedItem oldest = eps.get(eps.size() - 1);
        addText(getString(R.string.catch_up_range, eps.size(), date(oldest), date(newest)), 14, false, true);

        Map<String, FeedItem> byGuid = new HashMap<>();
        for (FeedItem item : eps) {
            String key = AdScans.keyOf(item);
            if (key != null) {
                byGuid.put(key.substring(key.indexOf(AdScans.SEP) + AdScans.SEP.length()), item);
            }
        }
        JSONObject catchup = data.show == null ? null : data.show.optJSONObject("catchup");
        boolean fresh = catchup != null && sameSet(catchup.optJSONArray("episodes"), byGuid.keySet());
        List<CharSequence> story = new ArrayList<>();
        List<CharSequence> hosts = new ArrayList<>();
        if (fresh) {
            addLines(story, catchup.optJSONArray("story"), byGuid);
            addLines(hosts, catchup.optJSONArray("hosts"), byGuid);
        } else {
            for (int i = eps.size() - 1; i >= 0; i--) {
                JSONObject summary = PlusSummaries.getEpisode(this, eps.get(i));
                if (summary != null) {
                    addItems(story, summary.optJSONArray("covered"), eps.get(i));
                    addItems(hosts, summary.optJSONArray("hosts"), eps.get(i));
                }
            }
        }

        addHeading(getString(R.string.catch_up_story));
        if (!fresh) {
            addText(getString(R.string.catch_up_per_episode), 13, false, true);
        }
        for (CharSequence line : story) {
            addText(line, 15, false, false);
        }
        if (!hosts.isEmpty()) {
            addHeading(getString(R.string.summary_hosts));
            for (CharSequence line : hosts) {
                addText(line, 15, false, false);
            }
        }

        JSONArray bits = data.show == null ? null : data.show.optJSONArray("bits");
        long since = oldest.getPubDate() == null ? Long.MAX_VALUE : oldest.getPubDate().getTime();
        List<JSONObject> newBits = new ArrayList<>();
        for (int i = 0; bits != null && i < bits.length(); i++) {
            JSONObject bit = bits.optJSONObject(i);
            if (bit != null && !bit.isNull("firstPub") && bit.optLong("firstPub") >= since) {
                newBits.add(bit);
            }
        }
        if (!newBits.isEmpty()) {
            addHeading(getString(R.string.catch_up_new_bits));
            for (JSONObject bit : newBits) {
                addText(bitLine(bit), 15, false, false);
            }
        }
        if (bits != null && bits.length() > 0) {
            addHeading(getString(R.string.catch_up_show_bits) + "  ·  "
                    + getString(R.string.catch_up_bits_kept, bits.length()));
            int shown = allBits ? bits.length() : Math.min(BITS_SHOWN, bits.length());
            for (int i = 0; i < shown; i++) {
                addText(bitLine(bits.optJSONObject(i)), 15, false, false);
            }
            if (shown < bits.length()) {
                Button more = new MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle);
                more.setText(getString(R.string.catch_up_show_all, bits.length()));
                more.setOnClickListener(v -> {
                    allBits = true;
                    show(data);
                });
                content.addView(more);
            }
        }

        Button mark = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        mark.setText(getString(R.string.catch_up_mark, eps.size()));
        mark.setOnClickListener(v -> {
            new EpisodeMultiSelectActionHandler(this, R.id.mark_read_item).handleAction(eps);
            finish();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(24);
        content.addView(mark, lp);
        addText(getString(R.string.catch_up_mark_note), 13, false, true);
    }

    private static boolean sameSet(JSONArray guids, Set<String> have) {
        if (guids == null || guids.length() != have.size()) {
            return false;
        }
        Set<String> set = new HashSet<>();
        for (int i = 0; i < guids.length(); i++) {
            set.add(guids.optString(i));
        }
        return set.equals(have);
    }

    private void addLines(List<CharSequence> out, JSONArray lines, Map<String, FeedItem> byGuid) {
        for (int i = 0; lines != null && i < lines.length(); i++) {
            JSONObject line = lines.optJSONObject(i);
            if (line == null) {
                continue;
            }
            List<String> dates = new ArrayList<>();
            JSONArray guids = line.optJSONArray("episodes");
            for (int j = 0; guids != null && j < guids.length(); j++) {
                FeedItem item = byGuid.get(guids.optString(j));
                if (item != null) {
                    dates.add(date(item));
                }
            }
            out.add(withDates(line.optString("text"), String.join(", ", dates)));
        }
    }

    private void addItems(List<CharSequence> out, JSONArray items, FeedItem item) {
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            if (it != null) {
                out.add(withDates(it.optString("text"), date(item)));
            }
        }
    }

    private CharSequence withDates(String text, String dates) {
        SpannableStringBuilder s = new SpannableStringBuilder(text);
        if (!dates.isEmpty()) {
            int start = s.length() + 1;
            s.append(" ").append(dates);
            s.setSpan(new ForegroundColorSpan(ThemeUtils.getColorFromAttr(this, androidx.appcompat.R.attr.colorAccent)),
                    start, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return s;
    }

    private CharSequence bitLine(JSONObject bit) {
        SpannableStringBuilder s = new SpannableStringBuilder(bit.optString("name"));
        s.setSpan(new StyleSpan(Typeface.BOLD), 0, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (!bit.optString("meaning").isEmpty()) {
            s.append(" · ").append(bit.optString("meaning"));
        }
        if (!bit.isNull("firstPub") && bit.has("firstPub")) {
            s.append("  ").append(getString(R.string.catch_up_since, PlusSummaries.date(this, bit.optLong("firstPub"))));
        }
        return s;
    }

    private String date(FeedItem item) {
        return item.getPubDate() == null ? "" : PlusSummaries.date(this, item.getPubDate().getTime());
    }

    private void addHeading(String text) {
        TextView view = addText(text, 13, true, false);
        view.setTextColor(ThemeUtils.getColorFromAttr(this, androidx.appcompat.R.attr.colorAccent));
        view.setAllCaps(true);
        ((LinearLayout.LayoutParams) view.getLayoutParams()).topMargin = dp(18);
    }

    private TextView addText(CharSequence text, int sp, boolean bold, boolean muted) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setLineSpacing(0, 1.2f);
        if (bold) {
            view.setTypeface(view.getTypeface(), Typeface.BOLD);
        }
        if (muted) {
            view.setAlpha(0.7f);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        content.addView(view, lp);
        return view;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }
}
