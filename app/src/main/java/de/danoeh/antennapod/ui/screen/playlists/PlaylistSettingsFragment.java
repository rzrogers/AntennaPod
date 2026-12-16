package de.danoeh.antennapod.ui.screen.playlists;

import android.content.Context;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import de.danoeh.antennapod.R;
import de.danoeh.antennapod.activity.MainActivity;
import de.danoeh.antennapod.event.PlaylistEvent;
import de.danoeh.antennapod.model.feed.Feed;
import de.danoeh.antennapod.model.feed.Playlist;
import de.danoeh.antennapod.model.feed.PlaylistSpeedTier;
import de.danoeh.antennapod.storage.database.DBReader;
import de.danoeh.antennapod.storage.database.PlaylistDB;
import de.danoeh.antennapod.storage.preferences.AdSkipPreferences;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

public class PlaylistSettingsFragment extends Fragment {
    public static final String TAG = "PlaylistSettingsFragment";
    private static final String ARG_PLAYLIST_ID = "playlist_id";

    private long playlistId;
    private LinearLayout rows;
    private Disposable disposable;

    public static PlaylistSettingsFragment newInstance(long playlistId) {
        PlaylistSettingsFragment fragment = new PlaylistSettingsFragment();
        Bundle args = new Bundle();
        args.putLong(ARG_PLAYLIST_ID, playlistId);
        fragment.setArguments(args);
        return fragment;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        playlistId = requireArguments().getLong(ARG_PLAYLIST_ID);
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        View root = inflater.inflate(R.layout.playlist_settings_fragment, container, false);
        MaterialToolbar toolbar = root.findViewById(R.id.toolbar);
        ((MainActivity) getActivity()).setupToolbarToggle(toolbar, true);
        rows = root.findViewById(R.id.rows);
        return root;
    }

    @Override
    public void onStart() {
        super.onStart();
        EventBus.getDefault().register(this);
        load();
    }

    @Override
    public void onStop() {
        super.onStop();
        EventBus.getDefault().unregister(this);
        if (disposable != null) {
            disposable.dispose();
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onPlaylistEvent(PlaylistEvent event) {
        load();
    }

    private static class Content {
        Playlist playlist;
        List<PlaylistSpeedTier> tiers;
        List<Feed> feeds;
        Set<Long> feedIds;
    }

    private void load() {
        if (disposable != null) {
            disposable.dispose();
        }
        disposable = Observable.fromCallable(() -> {
            Content content = new Content();
            for (Playlist playlist : PlaylistDB.getPlaylists()) {
                if (playlist.getId() == playlistId) {
                    content.playlist = playlist;
                }
            }
            content.tiers = PlaylistDB.getSpeedTiers(playlistId);
            content.feeds = DBReader.getFeedList();
            content.feedIds = PlaylistDB.getPlaylistFeedIds(playlistId);
            return content;
        })
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::show, error -> Log.e(TAG, Log.getStackTraceString(error)));
    }

    private void show(Content content) {
        if (!isAdded() || rows == null) {
            return;
        }
        if (content.playlist == null) {
            getParentFragmentManager().popBackStack();
            return;
        }
        Context context = requireContext();
        Playlist playlist = content.playlist;
        rows.removeAllViews();
        addRow(getString(R.string.playlist_name_label), playlist.getTitle(),
                v -> PlaylistDialogs.showRename(context, playlist));
        addRow(getString(R.string.playlist_add_location_label), addLocationName(playlist.getAddLocation()),
                v -> PlaylistDialogs.showAddLocation(context, playlistId, playlist.getAddLocation()));
        addRow(getString(R.string.playlist_auto_download_label), autoDownloadName(playlist.getAutoDownload()),
                v -> PlaylistDialogs.showAutoDownload(context, playlistId, playlist.getAutoDownload()));
        addRow(getString(R.string.playlist_speed_label), speedSummary(content.tiers),
                v -> PlaylistSpeedDialog.show(context, playlist));
        addRow(getString(R.string.skip_ads_pref_title),
                skipModeName(AdSkipPreferences.getPlaylistMode(context, playlistId, true)),
                v -> showSkipDialog(true));
        addRow(getString(R.string.skip_intros_pref_title),
                skipModeName(AdSkipPreferences.getPlaylistMode(context, playlistId, false)),
                v -> showSkipDialog(false));
        addRow(getString(R.string.playlist_feeds_label), feedsSummary(content.feeds, content.feedIds),
                v -> showFeedsDialog(content.feeds, content.feedIds));
        View delete = addRow(getString(R.string.delete_playlist_label), null,
                v -> PlaylistDialogs.showDelete(context, playlist, () -> {
                    if (isAdded()) {
                        getParentFragmentManager().popBackStack();
                    }
                }));
        TextView deleteTitle = delete.findViewById(R.id.row_title);
        deleteTitle.setTextColor(0xFFB3261E);
    }

    private View addRow(String title, @Nullable String summary, View.OnClickListener onClick) {
        View row = LayoutInflater.from(requireContext()).inflate(R.layout.playlist_settings_row, rows, false);
        ((TextView) row.findViewById(R.id.row_title)).setText(title);
        TextView summaryView = row.findViewById(R.id.row_summary);
        if (summary == null) {
            summaryView.setVisibility(View.GONE);
        } else {
            summaryView.setText(summary);
        }
        row.setOnClickListener(onClick);
        rows.addView(row);
        return row;
    }

    private String skipModeName(int mode) {
        if (mode == AdSkipPreferences.MODE_AUTO) {
            return getString(R.string.skip_mode_auto);
        } else if (mode == AdSkipPreferences.MODE_ASK) {
            return getString(R.string.skip_mode_ask);
        }
        return getString(R.string.skip_mode_off);
    }

    private void showSkipDialog(boolean ads) {
        String[] names = {getString(R.string.skip_mode_off), getString(R.string.skip_mode_ask),
                getString(R.string.skip_mode_auto)};
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(ads ? R.string.skip_ads_pref_title : R.string.skip_intros_pref_title)
                .setSingleChoiceItems(names, AdSkipPreferences.getPlaylistMode(requireContext(), playlistId, ads),
                        (dialog, which) -> {
                            AdSkipPreferences.setPlaylistMode(requireContext(), playlistId, ads, which);
                            dialog.dismiss();
                            load();
                        })
                .setNegativeButton(R.string.cancel_label, null)
                .show();
    }

    private String addLocationName(int location) {
        if (location == PlaylistDB.ADD_LOCATION_FRONT) {
            return getString(R.string.playlist_add_location_front);
        } else if (location == PlaylistDB.ADD_LOCATION_RANDOM) {
            return getString(R.string.playlist_add_location_random);
        }
        return getString(R.string.playlist_add_location_back);
    }

    private String autoDownloadName(int value) {
        if (value == 0) {
            return getString(R.string.playlist_auto_download_off);
        } else if (value < 0) {
            return getString(R.string.playlist_auto_download_all);
        }
        return getResources().getQuantityString(R.plurals.playlist_auto_download_next, value, value);
    }

    private String speedSummary(List<PlaylistSpeedTier> tiers) {
        if (tiers == null || tiers.isEmpty()) {
            return getString(R.string.playlist_speed_off);
        }
        List<String> parts = new ArrayList<>();
        for (PlaylistSpeedTier tier : tiers) {
            parts.add(getString(R.string.playlist_speed_tier_summary, tier.getHours(),
                    PlaylistSpeedDialog.formatSpeed(tier.getSpeed())));
        }
        return TextUtils.join(", ", parts);
    }

    private String feedsSummary(List<Feed> feeds, Set<Long> feedIds) {
        List<String> names = new ArrayList<>();
        for (Feed feed : feeds) {
            if (feedIds.contains(feed.getId())) {
                names.add(feed.getTitle());
            }
        }
        if (names.isEmpty()) {
            return getString(R.string.playlist_none_label);
        }
        Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
        return TextUtils.join(", ", names);
    }

    private void showFeedsDialog(List<Feed> feeds, Set<Long> feedIds) {
        List<Feed> ordered = new ArrayList<>(feeds);
        Collections.sort(ordered, (a, b) -> {
            boolean inA = feedIds.contains(a.getId());
            boolean inB = feedIds.contains(b.getId());
            if (inA != inB) {
                return inA ? -1 : 1;
            }
            return String.CASE_INSENSITIVE_ORDER.compare(titleOf(a), titleOf(b));
        });
        String[] names = new String[ordered.size()];
        boolean[] checked = new boolean[ordered.size()];
        for (int i = 0; i < ordered.size(); i++) {
            names[i] = titleOf(ordered.get(i));
            checked[i] = feedIds.contains(ordered.get(i).getId());
        }
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.playlist_feeds_dialog_title)
                .setMultiChoiceItems(names, checked, (dialog, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    Set<Long> selected = new HashSet<>();
                    for (int i = 0; i < ordered.size(); i++) {
                        if (checked[i]) {
                            selected.add(ordered.get(i).getId());
                        }
                    }
                    PlaylistDB.setPlaylistFeeds(playlistId, selected);
                })
                .setNegativeButton(R.string.cancel_label, null)
                .show();
    }

    private static String titleOf(Feed feed) {
        return feed.getTitle() != null ? feed.getTitle() : "";
    }
}
