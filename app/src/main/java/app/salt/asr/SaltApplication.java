package app.salt.asr;

import android.app.ActivityManager;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.PowerManager;

public final class SaltApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        SharedConfig.init(this);
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                    Transcriber.trim("熄屏");
                } else if (getSystemService(PowerManager.class).isPowerSaveMode()) {
                    Transcriber.trim("进入省电模式");
                }
            }
        }, filter);
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level == TRIM_MEMORY_UI_HIDDEN) return;
        if (level == TRIM_MEMORY_BACKGROUND) {
            // Android also sends this before freezing a cached input method.
            ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
            getSystemService(ActivityManager.class).getMemoryInfo(memory);
            if (!memory.lowMemory) return;
        }
        Transcriber.trim("内存紧张");
    }
}
