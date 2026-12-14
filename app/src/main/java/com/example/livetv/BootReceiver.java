package com.example.livetv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机后自动打开播放画面 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        KeepAliveService.startFromBoot(context);   // 开机后持续确保播放画面在最前面
        KeepAliveService.launch(context);
    }
}
