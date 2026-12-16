package de.danoeh.antennapod.ui.screen.feed.preferences;

import android.content.Context;

import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import de.danoeh.antennapod.R;
import de.danoeh.antennapod.storage.preferences.AdSkipPreferences;
import de.danoeh.antennapod.storage.preferences.PlusSyncSettings;

public final class AdSkipFeedPreferences {
    private AdSkipFeedPreferences() {
    }

    public static void setup(Preference ads, Preference intros, long feedId) {
        if (ads == null || intros == null) {
            return;
        }
        Context context = ads.getContext();
        updateSummaries(ads, intros, feedId);
        ads.setOnPreferenceClickListener(p -> {
            showDialog(context, R.string.skip_ads_pref_title, AdSkipPreferences.getAdsMode(context, feedId), mode -> {
                AdSkipPreferences.setAdsMode(context, feedId, mode);
                updateSummaries(ads, intros, feedId);
            });
            return true;
        });
        intros.setOnPreferenceClickListener(p -> {
            showDialog(context, R.string.skip_intros_pref_title, AdSkipPreferences.getIntrosMode(context, feedId),
                    mode -> {
                        AdSkipPreferences.setIntrosMode(context, feedId, mode);
                        updateSummaries(ads, intros, feedId);
                    });
            return true;
        });
    }

    public static void setupSummaries(SwitchPreferenceCompat summaries, long feedId) {
        if (summaries == null) {
            return;
        }
        Context context = summaries.getContext();
        summaries.setVisible(PlusSyncSettings.isLinked(context));
        summaries.setChecked(AdSkipPreferences.getSummaries(context, feedId));
        summaries.setOnPreferenceChangeListener((p, value) -> {
            AdSkipPreferences.setSummaries(context, feedId, (Boolean) value);
            return true;
        });
    }

    private interface OnPicked {
        void onPicked(int mode);
    }

    private static void updateSummaries(Preference ads, Preference intros, long feedId) {
        Context context = ads.getContext();
        int adsMode = AdSkipPreferences.getAdsMode(context, feedId);
        ads.setSummary(adsMode == AdSkipPreferences.MODE_AUTO ? R.string.skip_ads_auto_summary
                : adsMode == AdSkipPreferences.MODE_ASK ? R.string.skip_ads_ask_summary : R.string.skip_mode_off);
        int introsMode = AdSkipPreferences.getIntrosMode(context, feedId);
        intros.setSummary(introsMode == AdSkipPreferences.MODE_AUTO ? R.string.skip_intros_auto_summary
                : introsMode == AdSkipPreferences.MODE_ASK ? R.string.skip_intros_ask_summary
                : R.string.skip_mode_off);
    }

    private static void showDialog(Context context, int title, int current, OnPicked onPicked) {
        CharSequence[] items = {
            context.getString(R.string.skip_mode_off) + "\n" + context.getString(R.string.skip_mode_off_summary),
            context.getString(R.string.skip_mode_ask) + "\n" + context.getString(R.string.skip_mode_ask_explained),
            context.getString(R.string.skip_mode_auto) + "\n" + context.getString(R.string.skip_mode_auto_explained)
        };
        new MaterialAlertDialogBuilder(context)
                .setTitle(title)
                .setSingleChoiceItems(items, current, (dialog, which) -> {
                    onPicked.onPicked(which);
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.cancel_label, null)
                .show();
    }
}
