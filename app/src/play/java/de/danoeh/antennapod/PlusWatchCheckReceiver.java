package de.danoeh.antennapod;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class PlusWatchCheckReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        PlusWatchUpdate.checkInBackground(context.getApplicationContext());
    }
}
