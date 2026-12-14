package com.example.livetv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * 在背景常驻：电视从待机唤醒（屏幕亮起）时，自动把播放画面叫回来。
 * 很多电视按电源键只是进入待机，不会真正重新开机，所以收不到开机广播。
 */
public class KeepAliveService extends Service {

    static final String CHANNEL = "livetv";
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final BroadcastReceiver screenOn = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            guard(60000);   // 屏幕亮起后 1 分钟内，确保播放画面在最前面
        }
    };

    private long guardUntil = 0;

    /** 在接下来一段时间内，每 5 秒检查一次：播放画面不在最前面就把它叫回来。
     *  因为有些电视开机后，系统主页会比我们晚出现，把播放画面盖住。 */
    private void guard(long durationMs) {
        guardUntil = android.os.SystemClock.elapsedRealtime() + durationMs;
        handler.removeCallbacks(guardTask);
        handler.postDelayed(guardTask, 5000);
    }

    private final Runnable guardTask = new Runnable() {
        @Override
        public void run() {
            if (!MainActivity.visible) launch(KeepAliveService.this);
            if (android.os.SystemClock.elapsedRealtime() < guardUntil) {
                handler.postDelayed(this, 5000);
            }
        }
    };

    static void startFromBoot(Context c) {
        Intent i = new Intent(c, KeepAliveService.class);
        i.putExtra("boot", true);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {
        }
    }

    static void start(Context c) {
        Intent i = new Intent(c, KeepAliveService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {
        }
    }

    static void launch(Context c) {
        Intent a = new Intent(c, MainActivity.class);
        a.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        try {
            c.startActivity(a);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "自动播放", NotificationManager.IMPORTANCE_MIN));
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        Notification n = b.setContentTitle("无上师电视台")
                .setContentText("自动播放待命中")
                .setSmallIcon(R.drawable.ic_tv)
                .build();
        startForeground(1, n);

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_USER_PRESENT);
        registerReceiver(screenOn, f);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getBooleanExtra("boot", false)) {
            guard(180000);   // 开机后 3 分钟内，确保播放画面在最前面
        }
        return START_STICKY;   // 被系统关掉后会自动重启
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        try {
            unregisterReceiver(screenOn);
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
