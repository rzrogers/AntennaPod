package de.danoeh.antennapod.ui.screen.plussync;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.format.Formatter;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import de.danoeh.antennapod.R;
import de.danoeh.antennapod.databinding.PlusAppUpdateDialogBinding;
import de.danoeh.antennapod.ui.common.ThemeSwitcher;

public class PlusAppUpdateActivity extends AppCompatActivity {
    static final String EXTRA_OFFER = "offer";
    private PlusAppUpdateDialogBinding viewBinding;
    private AlertDialog dialog;
    private boolean askedForPermission;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        setTheme(ThemeSwitcher.getTranslucentTheme(this));
        super.onCreate(savedInstanceState);
        boolean offer = getIntent().getBooleanExtra(EXTRA_OFFER, false);
        if (offer) {
            PlusAppUpdate.markAsked(this);
        }
        if (PlusAppUpdate.getState().getValue() == null
                || !offer && savedInstanceState == null && !PlusAppUpdate.isRunning()) {
            PlusAppUpdate.check(getApplicationContext());
        }
        viewBinding = PlusAppUpdateDialogBinding.inflate(getLayoutInflater());
        dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.plus_app_update_title)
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
        PlusAppUpdate.getState().observe(this, this::show);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (askedForPermission && !PlusAppUpdate.needsPermission(this)) {
            askedForPermission = false;
            PlusAppUpdate.proceed(getApplicationContext());
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        dialog.dismiss();
    }

    private void show(PlusAppUpdate.State state) {
        PlusAppUpdate.Release release = PlusAppUpdate.getNewer(this);
        int installed = PlusAppUpdate.getInstalledBuild();
        viewBinding.newsTitle.setVisibility(View.GONE);
        viewBinding.newsText.setVisibility(View.GONE);
        viewBinding.footnoteText.setVisibility(View.GONE);
        viewBinding.steps.setVisibility(View.GONE);
        viewBinding.checkingProgress.setVisibility(state.step == PlusAppUpdate.Step.CHECKING
                ? View.VISIBLE : View.GONE);
        switch (state.step) {
            case CHECKING:
                message(R.string.plus_app_update_title, getString(R.string.plus_app_update_checking));
                closeButton(R.string.cancel_label);
                break;
            case UP_TO_DATE:
                message(R.string.plus_app_update_title, getString(R.string.plus_app_update_up_to_date, installed));
                closeButton(android.R.string.ok);
                break;
            case AVAILABLE:
                if (release == null) {
                    finish();
                    return;
                }
                message(R.string.plus_app_update_offer_title, getString(R.string.plus_app_update_offer,
                        release.build, Formatter.formatShortFileSize(this, release.size), installed));
                if (!release.news.isEmpty()) {
                    viewBinding.newsTitle.setVisibility(View.VISIBLE);
                    viewBinding.newsText.setVisibility(View.VISIBLE);
                    viewBinding.newsText.setText("• " + String.join("\n• ", release.news));
                }
                viewBinding.footnoteText.setVisibility(View.VISIBLE);
                viewBinding.footnoteText.setText(PlusAppUpdate.isBackupPossible(this)
                        ? R.string.plus_app_update_backup_first : R.string.plus_app_update_not_linked);
                closeButton(R.string.plus_watch_app_later);
                actionButton(R.string.plus_watch_app_update, () -> PlusAppUpdate.start(getApplicationContext()));
                break;
            case PERMISSION:
                message(R.string.plus_app_update_allow_title, getString(R.string.plus_app_update_allow));
                closeButton(R.string.plus_watch_app_later);
                actionButton(R.string.plus_wear_update_open_settings, this::openPermissionSettings);
                break;
            case PLAYING:
                message(R.string.plus_app_update_playing_title, getString(R.string.plus_app_update_playing));
                closeButton(R.string.plus_watch_app_later);
                actionButton(R.string.plus_app_update_pause_and_update,
                        () -> PlusAppUpdate.pauseAndProceed(getApplicationContext()));
                break;
            case NO_BACKUP:
                boolean linked = PlusAppUpdate.isBackupPossible(this);
                message(linked ? R.string.plus_app_update_no_server_title : R.string.plus_app_update_no_link_title,
                        getString(linked ? R.string.plus_app_update_no_server : R.string.plus_app_update_no_link));
                button(AlertDialog.BUTTON_NEGATIVE, R.string.plus_app_update_anyway,
                        () -> PlusAppUpdate.updateWithoutBackup(getApplicationContext()));
                actionButton(linked ? R.string.plus_app_update_try_again : R.string.plus_watch_app_later, linked
                        ? () -> PlusAppUpdate.start(getApplicationContext()) : dialog::dismiss);
                break;
            case BACKING_UP:
            case DOWNLOADING:
            case INSTALLING:
                showSteps(state, release != null ? release.build : 0);
                break;
            case CONFIRM:
                message(R.string.plus_app_update_running_title, getString(R.string.plus_app_update_confirm));
                closeButton(android.R.string.ok);
                Intent confirmation = PlusAppUpdate.takeConfirmation();
                if (confirmation != null) {
                    startActivity(confirmation);
                }
                break;
            case CHECK_FAILED:
                message(R.string.plus_app_update_title, getString(R.string.plus_app_update_check_failed));
                closeButton(android.R.string.ok);
                break;
            default:
                message(R.string.plus_app_update_title, getString(R.string.plus_app_update_failed, installed));
                closeButton(R.string.close_label);
                actionButton(R.string.plus_app_update_try_again,
                        () -> PlusAppUpdate.proceed(getApplicationContext()));
                break;
        }
    }

    private void showSteps(PlusAppUpdate.State state, int build) {
        dialog.setTitle(R.string.plus_app_update_running_title);
        viewBinding.messageText.setVisibility(View.GONE);
        viewBinding.steps.setVisibility(View.VISIBLE);
        boolean skipped = PlusAppUpdate.isWithoutBackup();
        int now = state.step.ordinal();
        viewBinding.backupStep.setVisibility(skipped ? View.GONE : View.VISIBLE);
        step(viewBinding.backupStep, now, PlusAppUpdate.Step.BACKING_UP,
                getString(state.step == PlusAppUpdate.Step.BACKING_UP ? R.string.plus_app_update_step_backing_up
                        : R.string.plus_app_update_step_backed_up));
        step(viewBinding.downloadStep, now, PlusAppUpdate.Step.DOWNLOADING,
                state.step == PlusAppUpdate.Step.DOWNLOADING
                        ? getString(R.string.plus_app_update_step_downloading, build, state.progress)
                        : getString(R.string.plus_app_update_step_download, build));
        step(viewBinding.installStep, now, PlusAppUpdate.Step.INSTALLING,
                getString(R.string.plus_app_update_step_install));
        viewBinding.downloadProgress.setVisibility(state.step == PlusAppUpdate.Step.DOWNLOADING
                ? View.VISIBLE : View.GONE);
        viewBinding.downloadProgress.setProgressCompat(state.progress, true);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setVisibility(View.GONE);
        button(AlertDialog.BUTTON_NEGATIVE, R.string.cancel_label, PlusAppUpdate::cancel);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setVisibility(state.step == PlusAppUpdate.Step.INSTALLING
                ? View.GONE : View.VISIBLE);
    }

    private void step(TextView view, int now, PlusAppUpdate.Step step, String text) {
        int icon = now > step.ordinal() ? R.drawable.ic_plus_step_done
                : now == step.ordinal() ? R.drawable.ic_plus_step_now : R.drawable.ic_plus_step_next;
        view.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
        view.setText(text);
    }

    private void message(@StringRes int title, String text) {
        dialog.setTitle(title);
        viewBinding.messageText.setVisibility(View.VISIBLE);
        viewBinding.messageText.setText(text);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setVisibility(View.GONE);
    }

    private void closeButton(@StringRes int label) {
        button(AlertDialog.BUTTON_NEGATIVE, label, dialog::dismiss);
    }

    private void actionButton(@StringRes int label, Runnable action) {
        button(AlertDialog.BUTTON_POSITIVE, label, action);
    }

    private void button(int which, @StringRes int label, Runnable action) {
        Button button = dialog.getButton(which);
        button.setVisibility(View.VISIBLE);
        button.setText(label);
        button.setOnClickListener(v -> action.run());
    }

    private void openPermissionSettings() {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        askedForPermission = true;
        Uri app = Uri.parse("package:" + getPackageName());
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, app));
        } catch (ActivityNotFoundException e) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app));
        }
    }
}
