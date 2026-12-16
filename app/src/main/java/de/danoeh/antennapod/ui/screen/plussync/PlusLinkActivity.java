package de.danoeh.antennapod.ui.screen.plussync;

import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.format.DateUtils;
import android.util.Log;
import android.view.MenuItem;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import de.danoeh.antennapod.R;
import de.danoeh.antennapod.databinding.PlusLinkActivityBinding;
import de.danoeh.antennapod.storage.preferences.PlusSyncSettings;
import de.danoeh.antennapod.ui.common.ToolbarActivity;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import org.json.JSONObject;

public class PlusLinkActivity extends ToolbarActivity {
    private static final String TAG = "PlusLinkActivity";
    private PlusLinkActivityBinding viewBinding;
    private Disposable disposable;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        setTitle(R.string.plus_link_title);
        viewBinding = PlusLinkActivityBinding.inflate(getLayoutInflater());
        setContentView(viewBinding.getRoot());
        viewBinding.exportedCheckbox.setOnCheckedChangeListener((button, checked) ->
                viewBinding.linkButton.setEnabled(checked));
        viewBinding.linkButton.setOnClickListener(v -> link());
        viewBinding.copyUpButton.setOnClickListener(v -> copyUp());
        viewBinding.unlinkButton.setOnClickListener(v -> unlink());
        viewBinding.syncNowButton.setOnClickListener(v -> syncNow());
        viewBinding.scanButton.setOnClickListener(v -> startActivity(new Intent(this, PlusScanActivity.class)));
        fillFromIntent(getIntent());
        updateScreen();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        fillFromIntent(intent);
        updateScreen();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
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

    private void fillFromIntent(Intent intent) {
        Uri data = intent != null ? intent.getData() : null;
        if (data == null || !"antennapodplus".equals(data.getScheme())) {
            return;
        }
        String server = data.getQueryParameter("server");
        String code = data.getQueryParameter("code");
        if (server != null) {
            viewBinding.serverInput.setText(server);
        }
        if (code != null) {
            viewBinding.codeInput.setText(code);
        }
    }

    private void updateScreen() {
        boolean linked = PlusSyncSettings.isLinked(this);
        viewBinding.linkForm.setVisibility(linked ? View.GONE : View.VISIBLE);
        viewBinding.linkedView.setVisibility(linked ? View.VISIBLE : View.GONE);
        if (!linked) {
            return;
        }
        String server = PlusSyncSettings.getServer(this);
        String host = Uri.parse(server).getHost();
        viewBinding.linkedStatus.setText(getString(R.string.plus_linked_status, host != null ? host : server));
        long lastSync = PlusSyncSettings.getLastSync(this);
        if (lastSync > 0) {
            viewBinding.lastSynced.setText(getString(R.string.plus_last_synced,
                    DateUtils.getRelativeTimeSpanString(lastSync, System.currentTimeMillis(),
                            DateUtils.MINUTE_IN_MILLIS)));
        } else {
            viewBinding.lastSynced.setText(R.string.plus_not_copied_up);
        }
        long nowAt = PlusNow.getStatusAt(this);
        if (nowAt > 0) {
            CharSequence when = DateUtils.getRelativeTimeSpanString(nowAt, System.currentTimeMillis(),
                    DateUtils.SECOND_IN_MILLIS);
            String error = PlusNow.getStatusError(this);
            viewBinding.lastSynced.append("\n" + (error == null ? getString(R.string.plus_now_sent, when)
                    : getString(R.string.plus_now_failed, when, error)));
        }
        boolean copiedUp = PlusSyncSettings.getCursor(this) >= 0;
        viewBinding.copyUpButton.setVisibility(copiedUp ? View.GONE : View.VISIBLE);
        viewBinding.syncNowButton.setVisibility(copiedUp ? View.VISIBLE : View.GONE);
    }

    private void setWorking(boolean working, @Nullable String message) {
        viewBinding.progress.setVisibility(working ? View.VISIBLE : View.GONE);
        viewBinding.linkButton.setEnabled(!working && viewBinding.exportedCheckbox.isChecked());
        viewBinding.copyUpButton.setEnabled(!working);
        viewBinding.syncNowButton.setEnabled(!working);
        viewBinding.unlinkButton.setEnabled(!working);
        viewBinding.statusText.setVisibility(message != null ? View.VISIBLE : View.GONE);
        viewBinding.statusText.setText(message);
    }

    private void link() {
        String serverText = viewBinding.serverInput.getText() != null
                ? viewBinding.serverInput.getText().toString() : "";
        String code = viewBinding.codeInput.getText() != null
                ? viewBinding.codeInput.getText().toString().trim() : "";
        if (serverText.trim().isEmpty() || code.isEmpty()) {
            setWorking(false, getString(R.string.plus_link_missing_fields));
            return;
        }
        String server = PlusServer.normalizeServer(serverText);
        setWorking(true, getString(R.string.plus_link_working));
        disposable = Observable.fromCallable(() -> {
            JSONObject body = new JSONObject();
            body.put("code", code);
            body.put("name", Build.MODEL);
            JSONObject result = PlusServer.post(server, null, "/api/link", body);
            PlusSyncSettings.setLinked(getApplicationContext(), server,
                    result.getString("token"), result.optString("deviceId"));
            return uploadSnapshot();
        })
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(cursor -> done(), this::failed);
    }

    private void copyUp() {
        setWorking(true, getString(R.string.plus_link_working));
        disposable = Observable.fromCallable(this::uploadSnapshot)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(cursor -> done(), this::failed);
    }

    private long uploadSnapshot() throws Exception {
        PlusSync.firstSync(getApplicationContext());
        PlusSyncWorker.enqueuePeriodic(getApplicationContext());
        return PlusSyncSettings.getCursor(this);
    }

    private void syncNow() {
        setWorking(true, getString(R.string.plus_syncing));
        disposable = Observable.fromCallable(() -> {
            PlusSync.sync(getApplicationContext());
            return true;
        })
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(ok -> {
                    updateScreen();
                    setWorking(false, getString(R.string.plus_sync_done));
                }, this::failed);
    }

    private void done() {
        updateScreen();
        setWorking(false, getString(R.string.plus_link_done));
    }

    private void failed(Throwable error) {
        Log.e(TAG, Log.getStackTraceString(error));
        updateScreen();
        setWorking(false, getString(R.string.plus_link_failed, error.getMessage()));
    }

    private void unlink() {
        String server = PlusSyncSettings.getServer(this);
        String token = PlusSyncSettings.getToken(this);
        String deviceId = PlusSyncSettings.getDeviceId(this);
        PlusSyncSettings.unlink(this);
        PlusSyncWorker.cancel(this);
        PlusSync.clear(this);
        updateScreen();
        setWorking(false, getString(R.string.plus_unlinked));
        if (server == null || token == null || deviceId == null || deviceId.isEmpty()) {
            return;
        }
        Observable.fromCallable(() -> PlusServer.delete(server, token, "/api/devices/" + Uri.encode(deviceId)))
                .subscribeOn(Schedulers.io())
                .subscribe(result -> { }, error -> Log.d(TAG, "Unlink on server failed: " + error.getMessage()));
    }
}
