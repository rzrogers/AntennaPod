package de.danoeh.antennapod.playback.service.internal;

import android.content.Context;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import de.danoeh.antennapod.event.AdSkipActionEvent;
import de.danoeh.antennapod.event.AdSkipStateEvent;
import de.danoeh.antennapod.event.MessageEvent;
import de.danoeh.antennapod.model.feed.Chapter;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.playback.service.R;
import de.danoeh.antennapod.storage.database.PlaylistDB;
import de.danoeh.antennapod.storage.preferences.AdScans;
import de.danoeh.antennapod.storage.preferences.AdSkipPreferences;
import org.greenrobot.eventbus.EventBus;

public class AdSkipper {
    private static final long UNDO_MS = 8000;
    private static final long END_SLACK_MS = 1000;
    private static final Pattern AD_CONTAINS = Pattern.compile(
            ".*(sponsor|advert|\\bad break|\\bads? read|commercial|paid promotion|\\bmid-?roll|\\bpre-?roll|\\bpost-?roll).*",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern AD_WHOLE = Pattern.compile(
            "^\\W*(ad|ads|promo|promos|break)\\W*\\d*\\W*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern INTRO_WHOLE = Pattern.compile(
            "^\\W*(intro|introduction|cold open|opening|theme|theme song)\\W*\\d*\\W*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern OUTRO_WHOLE = Pattern.compile(
            "^\\W*(outro|credits|end credits|closing|closing credits)\\W*\\d*\\W*$", Pattern.CASE_INSENSITIVE);

    public interface Host {
        void seekTo(long positionMs);

        void onButtonsChanged();
    }

    public static class Range {
        public final long start;
        public final long end;
        public final int kind;
        public final String scanKey;

        Range(long start, long end, int kind) {
            this(start, end, kind, null);
        }

        Range(long start, long end, int kind, String scanKey) {
            this.start = start;
            this.end = end;
            this.kind = kind;
            this.scanKey = scanKey;
        }
    }

    private static volatile AdSkipStateEvent current = AdSkipStateEvent.none();

    private final Context context;
    private final Host host;
    private long mediaId = -1;
    private Set<Long> playlistIds;
    private final Set<Long> ignored = new HashSet<>();
    private Range activeRange;
    private long undoUntil;

    public AdSkipper(Context context, Host host) {
        this.context = context;
        this.host = host;
    }

    public static AdSkipStateEvent getState() {
        return current;
    }

    public void onPosition(FeedMedia media, long position, long duration) {
        if (media == null) {
            reset();
            return;
        }
        if (media.getId() != mediaId) {
            reset();
            mediaId = media.getId();
        }
        if (current.state == AdSkipStateEvent.STATE_UNDO) {
            if (System.currentTimeMillis() < undoUntil) {
                return;
            }
            setState(null, AdSkipStateEvent.STATE_NONE);
        }
        Range range = findRange(media, position, duration);
        if (range == null || ignored.contains(range.start)) {
            if (current.state == AdSkipStateEvent.STATE_ASK) {
                setState(null, AdSkipStateEvent.STATE_NONE);
            }
            return;
        }
        long feedId = media.getItem() != null ? media.getItem().getFeedId() : 0;
        if (playlistIds == null) {
            playlistIds = media.getItem() != null ? PlaylistDB.getItemPlaylistIds(media.getItem().getId())
                    : new HashSet<>();
        }
        int mode = AdSkipPreferences.getMode(context, feedId, playlistIds, range.kind);
        if (mode == AdSkipPreferences.MODE_AUTO) {
            ignored.add(range.start);
            host.seekTo(range.end);
            undoUntil = System.currentTimeMillis() + UNDO_MS;
            setState(range, AdSkipStateEvent.STATE_UNDO);
            EventBus.getDefault().post(new MessageEvent(skippedMessage(range),
                    ctx -> EventBus.getDefault().post(new AdSkipActionEvent(AdSkipActionEvent.ACTION_UNDO)),
                    context.getString(R.string.undo)));
        } else if (mode == AdSkipPreferences.MODE_ASK) {
            if (current.state != AdSkipStateEvent.STATE_ASK || activeRange == null
                    || activeRange.start != range.start) {
                setState(range, AdSkipStateEvent.STATE_ASK);
            }
        } else if (current.state == AdSkipStateEvent.STATE_ASK) {
            setState(null, AdSkipStateEvent.STATE_NONE);
        }
    }

    public void onAction(int action) {
        if (activeRange == null) {
            return;
        }
        Range range = activeRange;
        if (action == AdSkipActionEvent.ACTION_SKIP && current.state == AdSkipStateEvent.STATE_ASK) {
            ignored.add(range.start);
            setState(null, AdSkipStateEvent.STATE_NONE);
            host.seekTo(range.end);
        } else if (action == AdSkipActionEvent.ACTION_UNDO && current.state == AdSkipStateEvent.STATE_UNDO) {
            setState(null, AdSkipStateEvent.STATE_NONE);
            host.seekTo(range.start);
            if (range.scanKey != null) {
                AdScans.addWrong(range.scanKey, range.start, range.end);
            }
        }
    }

    public void reset() {
        mediaId = -1;
        playlistIds = null;
        ignored.clear();
        if (current.state != AdSkipStateEvent.STATE_NONE) {
            setState(null, AdSkipStateEvent.STATE_NONE);
        }
    }

    private void setState(Range range, int state) {
        activeRange = range;
        current = range == null ? AdSkipStateEvent.none()
                : new AdSkipStateEvent(state, range.kind, range.end - range.start);
        EventBus.getDefault().postSticky(current);
        host.onButtonsChanged();
    }

    public void markAdHere(FeedMedia media, long position) {
        String key = media != null ? AdScans.keyOf(media.getItem()) : null;
        if (key == null) {
            return;
        }
        AdScans.addHint(key, position);
        long seconds = position / 1000;
        String at = seconds >= 3600
                ? String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60);
        EventBus.getDefault().post(new MessageEvent(context.getString(R.string.ad_here_sent, at)));
    }

    private String skippedMessage(Range range) {
        String length = formatLength(range.end - range.start);
        if (range.kind == AdSkipPreferences.KIND_INTRO) {
            return context.getString(R.string.skipped_intro_message, length);
        } else if (range.kind == AdSkipPreferences.KIND_OUTRO) {
            return context.getString(R.string.skipped_outro_message, length);
        }
        return context.getString(R.string.skipped_ad_message, length);
    }

    public static String formatLength(long ms) {
        long seconds = Math.max(1, ms / 1000);
        return String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60);
    }

    private static Range findRange(FeedMedia media, long position, long duration) {
        for (Range range : getRanges(media, duration)) {
            if (position >= range.start && position < range.end - END_SLACK_MS) {
                return range;
            }
        }
        return null;
    }

    public static List<Range> getRanges(FeedMedia media, long duration) {
        List<Range> ranges = new ArrayList<>();
        if (duration <= 0) {
            return ranges;
        }
        String scanKey = AdScans.keyOf(media.getItem());
        AdScans.Scan scan = AdScans.get(scanKey);
        if (AdScans.matches(scan, duration)) {
            for (AdScans.Range range : scan.ranges) {
                ranges.add(new Range(range.start, Math.min(range.end, duration), range.kind, scanKey));
            }
        }
        List<Chapter> chapters = media.getChapters();
        if (chapters == null) {
            return ranges;
        }
        for (int i = 0; i < chapters.size(); i++) {
            Chapter chapter = chapters.get(i);
            int kind = kindOf(chapter.getTitle());
            if (kind < 0) {
                continue;
            }
            long start = chapter.getStart();
            long end = i + 1 < chapters.size() ? chapters.get(i + 1).getStart() : duration;
            if (end <= start || end - start > duration / 2) {
                continue;
            }
            ranges.add(new Range(start, Math.min(end, duration), kind));
        }
        return ranges;
    }

    static int kindOf(String title) {
        if (title == null) {
            return -1;
        }
        String trimmed = title.trim();
        if (AD_WHOLE.matcher(trimmed).matches() || AD_CONTAINS.matcher(trimmed).matches()) {
            return AdSkipPreferences.KIND_AD;
        } else if (INTRO_WHOLE.matcher(trimmed).matches()) {
            return AdSkipPreferences.KIND_INTRO;
        } else if (OUTRO_WHOLE.matcher(trimmed).matches()) {
            return AdSkipPreferences.KIND_OUTRO;
        }
        return -1;
    }
}
