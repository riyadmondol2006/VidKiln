package com.riyadm.vidkiln.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.riyadm.vidkiln.BuildConfig
import com.riyadm.vidkiln.MainActivity
import com.riyadm.vidkiln.R
import com.riyadm.vidkiln.data.Prefs
import java.io.File

/** Runs in the new version after an update. Android closes the app to replace it, so this offers the way back in, but only when the update came from the app itself. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val p = Prefs(c); val mine = System.currentTimeMillis() - p.updating in 0..15 * 60_000L; p.updating = 0; File(c.cacheDir, "updates").deleteRecursively(); if (!mine) return
        val open = Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (Build.VERSION.SDK_INT < 29) { runCatching { c.startActivity(open) }; return }  // later versions do not let an app open itself
        val nm = c.getSystemService(NotificationManager::class.java); nm.createNotificationChannel(NotificationChannel("updates", c.getString(R.string.update_channel), NotificationManager.IMPORTANCE_LOW))
        runCatching { nm.notify(7001, Notification.Builder(c, "updates").setSmallIcon(R.drawable.ic_stat).setContentTitle(c.getString(R.string.updated_title, BuildConfig.VERSION_NAME)).setContentText(c.getString(R.string.updated_text)).setAutoCancel(true).setContentIntent(PendingIntent.getActivity(c, 0, open, PendingIntent.FLAG_IMMUTABLE)).build()) }
    }
}
