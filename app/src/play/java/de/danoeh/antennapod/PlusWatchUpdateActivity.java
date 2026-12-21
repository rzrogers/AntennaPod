package de.danoeh.antennapod;

import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import de.danoeh.antennapod.databinding.PlusWatchUpdateDialogBinding;
import de.danoeh.antennapod.ui.common.ThemeSwitcher;

public class PlusWatchUpdateActivity extends AppCompatActivity {
    static final String EXTRA_OFFER = "offer";
    private static final int FIRST_SELF_UPDATING_BUILD = 39;
    private static final int NO_PROGRESS = -2;
    private static final int INDETERMINATE = -1;
    private PlusWatchUpdateDialogBinding viewBinding;
    private AlertDialog dialog;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        setTheme(ThemeSwitcher.getTranslucentTheme(this));
        super.onCreate(savedInstanceState);
        boolean offer = getIntent().getBooleanExtra(EXTRA_OFFER, false);
        if (offer) {
            PlusWatchUpdate.markAsked(this);
        } else if (savedInstanceState == null && !PlusWatchUpdate.isRunning()) {
            PlusWatchUpdate.check(getApplicationContext());
        }
        viewBinding = PlusWatchUpdateDialogBinding.inflate(getLayoutInflater());
        dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.plus_watch_app_title)
                .setView(viewBinding.getRoot())
                .setPositiveButton(R.string.plus_watch_app_update, null)
                .setNegativeButton(R.string.cancel_label, null)
                .setOnDismissListener(d -> {
                    if (!isChangingConfigurations()) {
                        finish();
                    }
                })
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
        PlusWatchUpdate.getState().observe(this, this::show);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        dialog.dismiss();
    }

    private void show(@Nullable PlusWatchUpdate.State state) {
        if (state == null) {
            finish();
            return;
        }
        String watch = PlusWatchUpdate.getWatchName();
        int watchBuild = PlusWatchUpdate.getWatchBuild();
        int bundledBuild = PlusWatchUpdate.getBundledBuild(this);
        switch (state.step) {
            case CHECKING:
                update(R.string.plus_watch_app_title, getString(R.string.plus_watch_app_checking), INDETERMINATE,
                        R.string.cancel_label);
                break;
            case NO_WATCH:
                update(R.string.plus_watch_app_title, getString(R.string.plus_watch_app_no_watch), NO_PROGRESS,
                        android.R.string.ok);
                break;
            case NO_ANSWER:
                update(R.string.plus_watch_app_title, getString(R.string.plus_watch_app_no_answer,
                        FIRST_SELF_UPDATING_BUILD), NO_PROGRESS, android.R.string.ok);
                break;
            case UP_TO_DATE:
                update(R.string.plus_watch_app_title,
                        getString(R.string.plus_watch_app_up_to_date, watch, watchBuild), NO_PROGRESS,
                        android.R.string.ok);
                break;
            case AVAILABLE:
                update(R.string.plus_watch_app_update_title,
                        getString(R.string.plus_watch_app_update_text, watch, watchBuild, bundledBuild), NO_PROGRESS,
                        R.string.plus_watch_app_later);
                Button updateButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                updateButton.setVisibility(View.VISIBLE);
                updateButton.setOnClickListener(v -> PlusWatchUpdate.send(getApplicationContext()));
                break;
            case SENDING:
                update(R.string.plus_watch_app_updating_title,
                        getString(R.string.plus_watch_app_sending, watch, state.progress), state.progress,
                        R.string.cancel_label);
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v ->
                        PlusWatchUpdate.cancel(getApplicationContext()));
                break;
            case INSTALLING:
                update(R.string.plus_watch_app_updating_title,
                        getString(R.string.plus_watch_app_installing, watch), INDETERMINATE, android.R.string.ok);
                break;
            case CONFIRM:
                update(R.string.plus_watch_app_updating_title, getString(R.string.plus_watch_app_confirm), NO_PROGRESS,
                        android.R.string.ok);
                break;
            case PERMISSION:
                update(R.string.plus_watch_app_updating_title, getString(R.string.plus_watch_app_permission),
                        NO_PROGRESS, android.R.string.ok);
                break;
            case BUSY:
                update(R.string.plus_watch_app_title, getString(R.string.plus_watch_app_busy), NO_PROGRESS,
                        android.R.string.ok);
                break;
            case DONE:
                update(R.string.plus_watch_app_done_title,
                        getString(R.string.plus_watch_app_done, watch, watchBuild), NO_PROGRESS, android.R.string.ok);
                break;
            default:
                update(R.string.plus_watch_app_title, getString(R.string.plus_watch_app_failed), NO_PROGRESS,
                        android.R.string.ok);
                break;
        }
    }

    private void update(@StringRes int title, String message, int progress, @StringRes int closeLabel) {
        dialog.setTitle(title);
        viewBinding.messageText.setText(message);
        viewBinding.progressBar.setVisibility(progress == NO_PROGRESS ? View.GONE : View.VISIBLE);
        if (progress != NO_PROGRESS && viewBinding.progressBar.isIndeterminate() != (progress == INDETERMINATE)) {
            viewBinding.progressBar.setVisibility(View.INVISIBLE);
            viewBinding.progressBar.setIndeterminate(progress == INDETERMINATE);
            viewBinding.progressBar.setVisibility(View.VISIBLE);
        }
        if (progress >= 0) {
            viewBinding.progressBar.setProgressCompat(progress, true);
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setVisibility(View.GONE);
        Button close = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        close.setText(closeLabel);
        close.setOnClickListener(v -> dialog.dismiss());
    }
}
