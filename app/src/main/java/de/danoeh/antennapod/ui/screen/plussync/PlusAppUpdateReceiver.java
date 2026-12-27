package de.danoeh.antennapod.ui.screen.plussync;

import android.Manifest;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import de.danoeh.antennapod.R;
import de.danoeh.antennapod.ui.notifications.NotificationUtils;

public class PlusAppUpdateReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {
            PlusAppUpdate.onInstallStatus(intent);
            return;
        }
        if (!PlusAppUpdate.finishInstalled(context) || ContextCompat.checkSelfPermission(context,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        Intent launch = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        Notification notification = new NotificationCompat.Builder(context, NotificationUtils.CHANNEL_ID_USER_ACTION)
                .setContentTitle(context.getString(R.string.plus_app_update_done,
                        PlusAppUpdate.getInstalledBuild()))
                .setContentText(context.getString(R.string.plus_app_update_done_text))
                .setSmallIcon(R.drawable.ic_notification)
                .setContentIntent(PendingIntent.getActivity(context, R.id.pending_intent_plus_app_updated, launch,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .build();
        NotificationManagerCompat.from(context).notify(R.id.notification_plus_app_updated, notification);
    }
}
