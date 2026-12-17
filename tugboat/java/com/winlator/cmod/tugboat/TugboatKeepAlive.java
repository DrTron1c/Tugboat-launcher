package com.winlator.cmod.tugboat;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;
import android.widget.Toast;

import com.winlator.cmod.core.ProcessHelper;

import java.io.File;
import java.io.FileWriter;
import java.util.List;

/**
 * Keeps the app alive while the game runs. Without it, Android (HyperOS above all) treats the app
 * as an ordinary background app as soon as another app opens and may close it to free memory;
 * the game (several GB) goes with it, and coming back shows a black screen while Android rebuilds
 * the game screen and Windows starts the game again from scratch. A foreground service with a
 * "Tugboat is running" notification gives the app the priority of a music player instead.
 */
public class TugboatKeepAlive extends Service {
    private static final String TAG = "Tugboat";
    private static final String CHANNEL = "tugboat_game";
    private static final int NOTIFICATION_ID = 1704;

    public static void start(Context context) {
        try {
            context.startForegroundService(new Intent(context, TugboatKeepAlive.class));
        }
        catch (Exception e) {
            Log.e(TAG, "keep-alive start", e);
            TugboatEvents.log("keep-alive service couldn't start: " + e);
        }
    }

    public static void stop(Context context) {
        try {
            context.stopService(new Intent(context, TugboatKeepAlive.class));
        }
        catch (Exception e) {
            Log.e(TAG, "keep-alive stop", e);
        }
    }

    /**
     * Called first thing when the game screen is created. restored = Android re-created it after
     * closing the app (or the screen) in the background: the old game is gone or orphaned, so any
     * game processes left over are closed before the game starts again, or the new Windows session
     * would fight the old one for memory and files.
     */
    public static void onGameScreenCreated(Activity activity, boolean restored) {
        TugboatEvents.init(activity);
        if (restored) {
            List<String> left = ProcessHelper.listRunningWineProcesses();
            TugboatEvents.log("game screen RE-CREATED by Android; game processes still running: " + left.size());
            if (!left.isEmpty()) killAll(left);
            Toast.makeText(activity, "Android closed Tugboat while it was in the background, so the game is starting again",
                    Toast.LENGTH_LONG).show();
        }
        else {
            TugboatEvents.log("game screen opened");
        }
        start(activity);
    }

    /** Game screen closed for good (game quit or finished): no need to stay alive. */
    public static void onGameScreenFinished(Activity activity) {
        TugboatEvents.log("game screen closed");
        stop(activity);
    }

    private static void killAll(List<String> pids) {
        for (String pid : pids) {
            try {
                int p = Integer.parseInt(pid);
                android.os.Process.sendSignal(p, 18); // SIGCONT: they may be paused
                android.os.Process.killProcess(p);    // SIGKILL
            }
            catch (Exception ignored) {}
        }
        for (int i = 0; i < 20 && !ProcessHelper.listRunningWineProcesses().isEmpty(); i++) {
            try {
                Thread.sleep(50);
            }
            catch (InterruptedException e) {
                break;
            }
        }
        TugboatEvents.log("closed " + pids.size() + " left-over game processes");
    }

    @Override
    public void onCreate() {
        super.onCreate();
        TugboatEvents.init(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "Game running", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Shown while Tugboat's game is running, so Android keeps it open when you switch apps");
            channel.setShowBadge(false);
            nm.createNotificationChannel(channel);
        }
        // tapping it brings the running game back, the same as the app icon
        Intent open = Intent.makeMainActivity(new ComponentName(this, TugboatActivity.class))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification notification = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(com.winlator.cmod.R.drawable.tugboat_notify)
                .setContentTitle("Tugboat is running")
                .setContentText("Your game stays open while you use other apps")
                .setContentIntent(pi)
                .setOngoing(true)
                .setShowWhen(false)
                .build();
        try {
            startForeground(NOTIFICATION_ID, notification);
            TugboatEvents.log("keep-alive service on");
        }
        catch (Exception e) {
            Log.e(TAG, "startForeground", e);
            TugboatEvents.log("keep-alive startForeground failed: " + e);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    /** Swiped away in Recents: close the game like Android would have without this service. */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        TugboatEvents.log("app swiped away in Recents: closing the game");
        List<String> pids = ProcessHelper.listRunningWineProcesses();
        killAll(pids);
        stopForeground(true);
        stopSelf();
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    @Override
    public void onDestroy() {
        TugboatEvents.log("keep-alive service off");
        super.onDestroy();
    }

    /** Short timestamped log of leaving/returning, GL context changes and restarts, for "Save game logs". */
    public static final class TugboatEvents {
        private static File file;

        public static synchronized void init(Context context) {
            if (file == null) file = new File(context.getApplicationContext().getFilesDir(), "tugboat-events.log");
        }

        public static synchronized void log(String message) {
            Log.i(TAG, message);
            if (file == null) return;
            try {
                if (file.length() > 256 * 1024) {
                    File old = new File(file.getPath() + ".old");
                    old.delete();
                    file.renameTo(old);
                }
                try (FileWriter w = new FileWriter(file, true)) {
                    w.write(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.UK).format(new java.util.Date())
                            + "  " + message + "\n");
                }
            }
            catch (Exception ignored) {}
        }
    }
}
