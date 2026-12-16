package com.simple.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 开机自启入口：收到开机广播后，交给 {@link BootTasks} 延迟 5 秒执行开机自动化任务。
 *
 * 具体任务逻辑（关飞行模式 / 切外置卡 / USB 网络共享 / 自动连接 WiFi / 开热点 / 无线 ADB）
 * 均在 BootTasks 中实现，本类只负责「监听广播 → 调度」。
 *
 * 同时兼容部分设备使用的快速开机广播 QUICKBOOT_POWERON。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (action == null) return;
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            return;
        }
        // 交给 BootTasks 延迟执行（内部去重，避免与 Service 兜底触发重复）
        BootTasks.schedule(context);
    }
}
