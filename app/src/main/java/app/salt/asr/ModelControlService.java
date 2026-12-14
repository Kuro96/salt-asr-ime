package app.salt.asr;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.widget.Toast;

import java.io.IOException;

public final class ModelControlService extends Service {
    static final String PREWARM = "app.salt.asr.action.PREWARM";
    static final String RELEASE = "app.salt.asr.action.RELEASE";
    private static final String CHANNEL = "model";
    private static final String SHOW_RESULT = "show_result";
    private final Handler main = new Handler(Looper.getMainLooper());

    static boolean request(Context context, String action, boolean showResult) {
        try {
            context.startForegroundService(new Intent(context, ModelControlService.class)
                    .setAction(action).putExtra(SHOW_RESULT, showResult));
            return true;
        } catch (IllegalStateException e) {
            Toast.makeText(context, "系统限制后台运行，请在应用内操作", Toast.LENGTH_LONG).show();
            return false;
        }
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent.getAction();
        boolean showResult = intent.getBooleanExtra(SHOW_RESULT, true);
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "离线模型", NotificationManager.IMPORTANCE_LOW));
        Notification notification = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(RELEASE.equals(action) ? "正在释放模型" : "正在预热模型")
                .setOngoing(true)
                .build();
        startForeground(1, notification);
        Transcriber.submit(() -> {
            String result = execute(action);
            main.post(() -> {
                if (stopSelfResult(startId) && showResult) Toast.makeText(this, result, Toast.LENGTH_SHORT).show();
            });
        });
        return START_NOT_STICKY;
    }

    @Override public void onTimeout(int startId) {
        stopSelf();
        Toast.makeText(this, "模型操作超时", Toast.LENGTH_SHORT).show();
    }

    private String execute(String action) {
        if (RELEASE.equals(action)) {
            Transcriber.release("手动释放");
            return "模型已释放";
        }
        try {
            return "已用 " + Transcriber.prewarm(getApplicationContext()) + " 预热模型";
        } catch (IOException e) {
            return e.getMessage();
        }
    }
}
