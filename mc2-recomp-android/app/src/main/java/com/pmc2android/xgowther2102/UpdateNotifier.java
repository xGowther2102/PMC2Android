package com.pmc2android.xgowther2102;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import java.util.Properties;

/**
 * Notificacion opcional del sistema cuando hay una nueva release en GitHub.
 * Persiste el ultimo tag notificado via ProcessPrefs (sin SharedPreferences).
 */
public final class UpdateNotifier {
    public static final String CHANNEL_ID = "pmc2_updates";
    public static final int NOTIF_ID = 4002;
    public static final String EXTRA_OPEN_UPDATES = "pmc2_open_updates";
    private static final String PREFS_NAME = "pmc2_updates";

    private UpdateNotifier() {}

    public static boolean hasPermission(Context ctx) {
        if (ctx == null) return false;
        if (Build.VERSION.SDK_INT < 33) return true;
        return ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED;
    }

    public static void ensureChannel(Context ctx, boolean es) {
        if (ctx == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                es ? "Actualizaciones de PMC2Android" : "PMC2Android Updates",
                NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription(es
                ? "Avisos opcionales cuando sale una nueva version en GitHub."
                : "Optional alerts when a new release is published on GitHub.");
            nm.createNotificationChannel(ch);
        } catch (Throwable ignored) {}
    }

    public static void postUpdateNotification(Context ctx, UpdateChecker.Result res, boolean es) {
        if (ctx == null || res == null || !res.ok || !res.updateAvailable) return;
        if (!hasPermission(ctx)) return;

        Properties p = ProcessPrefs.load(ctx, PREFS_NAME);
        final String tag = (res.latestTag != null) ? res.latestTag.trim() : "";
        if (!tag.isEmpty() && tag.equals(ProcessPrefs.getString(p, "last_notified_tag", ""))) return;

        ensureChannel(ctx, es);
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            Intent intent = new Intent(ctx, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            intent.putExtra(EXTRA_OPEN_UPDATES, true);
            PendingIntent pi = PendingIntent.getActivity(ctx, NOTIF_ID, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            String title = es ? "Nueva version disponible" : "New version available";
            String body = tag.isEmpty()
                ? (es ? "Hay una actualizacion de PMC2Android lista." : "A PMC2Android update is available.")
                : (es ? ("PMC2Android " + tag + " lista. Toca para ver los cambios.")
                      : ("PMC2Android " + tag + " is out. Tap to view changes."));

            Notification.Builder b = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(ctx, CHANNEL_ID)
                : new Notification.Builder(ctx);
            b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title)
                .setContentText(body)
                .setAutoCancel(true)
                .setContentIntent(pi);

            nm.notify(NOTIF_ID, b.build());
            if (!tag.isEmpty()) {
                ProcessPrefs.update(ctx, PREFS_NAME, pr -> ProcessPrefs.putString(pr, "last_notified_tag", tag));
            }
        } catch (RuntimeException ignored) {}
    }
}
