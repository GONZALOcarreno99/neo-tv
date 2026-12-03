package com.gonzalo.neolauncher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Después de actualizarse, NEO vuelve a levantar el control web (si no, el iPhone no conecta hasta abrir NEO). */
public class UpdatedReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) WebRemoteService.start(c);
    }
}
