package com.simple.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

/**
 * 飞行模式监听：检测到飞行模式被开启时自动关闭。
 *
 * 背景：纸盒 410（骁龙 410 / UFI 系列）固件会"自带开启飞行模式"导致断网，
 * 因此这里监听 ACTION_AIRPLANE_MODE_CHANGED，一旦发现被开启就自动关掉。
 *
 * 关闭方式：
 *   1. 优先 root（settings put + am broadcast）
 *   2. Android 7+（API 24）无 root 时回退到无障碍服务点击快捷设置开关
 *
 * 是否启用由「自动关闭飞行模式」开关控制，且**默认值按设备类型自动决定**：
 *   纸盒类                    -> 默认开启
 *   其它设备                 -> 默认关闭（原厂后台自己管理射频，避免抢控制权）
 * 识别在 APK 本体完成（{@link DeviceProfile}），用户手动改过之后以用户设置为准。
 */
public class AirplaneModeReceiver extends BroadcastReceiver {

    private static final String TAG = "AirplaneModeReceiver";

    /** SharedPreferences 名与"自动关闭"开关键（与 HttpServer 保持一致）。 */
    public static final String PREFS = "settings";
    public static final String KEY_AUTO_CLOSE = "auto_close_airplane";

    /** 已应用「按设备默认值」策略的标记（用于升级旧版本遗留的写死 true）。 */
    private static final String KEY_POLICY_V2 = "auto_close_policy_v2";
    /** 用户在网页端手动改过开关：之后不再被设备默认值覆盖。 */
    private static final String KEY_USER_SET = "auto_close_user_set";

    /**
     * 统一的开关读取入口。接收器 / 开机任务 / 无障碍服务 / 网页后台都走这里，
     * 保证「设备默认 + 用户覆盖」只有一份逻辑。
     */
    public static boolean isAutoCloseEnabled(Context c) {
        try {
            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (!sp.getBoolean(KEY_POLICY_V2, false)) {
                // 旧版本默认值写死 true，且可能已经写进 prefs。
                // 用户没手动设置过时清掉旧值，让设备默认值生效（非纸盒类会变成关闭）。
                SharedPreferences.Editor e = sp.edit();
                if (!sp.getBoolean(KEY_USER_SET, false)) e.remove(KEY_AUTO_CLOSE);
                e.putBoolean(KEY_POLICY_V2, true).apply();
                Log.i(TAG, "按设备类型初始化自动关闭飞行模式：" + DeviceProfile.label(c)
                        + " -> " + DeviceProfile.defaultAutoCloseAirplane(c));
            }
            if (sp.contains(KEY_AUTO_CLOSE)) return sp.getBoolean(KEY_AUTO_CLOSE, false);
            return DeviceProfile.defaultAutoCloseAirplane(c);
        } catch (Exception e) {
            // 读不到配置时保守处理：不主动改写系统飞行模式
            return false;
        }
    }

    /**
     * 网页端手动切换开关：与设备默认值不同的选择记为「用户设置」，之后不再被覆盖；
     * 用户手动切回设备默认值时清除标记，重新回到「按设备默认」。
     */
    public static void setAutoCloseEnabled(Context c, boolean on) {
        SharedPreferences.Editor e = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        if (on == DeviceProfile.defaultAutoCloseAirplane(c)) {
            e.remove(KEY_AUTO_CLOSE).remove(KEY_USER_SET);
        } else {
            e.putBoolean(KEY_AUTO_CLOSE, on).putBoolean(KEY_USER_SET, true);
        }
        e.putBoolean(KEY_POLICY_V2, true).apply();
    }

    /** 当前值是否为用户手动设置（用于网页端区分「设备默认」与「手动」）。 */
    public static boolean isUserSet(Context c) {
        isAutoCloseEnabled(c); // 确保迁移标记已落盘
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_USER_SET, false);
    }

    @Override
    public void onReceive(final Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        // 兼容系统标准广播 AIRPLANE_MODE_CHANGED 与部分旧 ROM 的 AIRPLANE_MODE
        boolean isAirplaneAction = Intent.ACTION_AIRPLANE_MODE_CHANGED.equals(action)
                || "android.intent.action.AIRPLANE_MODE".equals(action);
        if (!isAirplaneAction) return;

        // 只处理"飞行模式被开启"的事件，关闭事件直接忽略（避免死循环）
        boolean isOn = intent.getBooleanExtra("state", false);
        // 兜底：个别 ROM 不带 state extra，此时读系统设置判断当前是否开启
        if (!isOn && !ControlUtils.isAirplaneModeOn(context)) return;

        // 受"自动关闭"开关控制（默认值由 APK 识别设备后决定）
        if (!isAutoCloseEnabled(context)) return;

        final PendingResult pendingResult = goAsync();
        final Context app = context.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(1500); // 等状态稳定，避免与系统抢占
                } catch (InterruptedException ignored) {
                }
                closeAirplaneMode(app);
                pendingResult.finish();
            }
        }, "AutoCloseAirplane").start();
    }

    private void closeAirplaneMode(Context c) {
        // 1. root 优先
        try {
            boolean ok = ControlUtils.setAirplaneMode(c, false);
            if (ok) {
                Log.i(TAG, "已通过 root 自动关闭飞行模式");
                return;
            }
        } catch (Exception e) {
            Log.e(TAG, "root 关闭飞行模式异常", e);
        }
        // 2. Android 7+ 用无障碍兜底
        if (Build.VERSION.SDK_INT >= 24) {
            boolean acc = AirplaneAccessibilityService.closeAirplaneMode();
            if (acc) {
                Log.i(TAG, "已通过无障碍发起关闭飞行模式");
                return;
            }
        }
        Log.w(TAG, "无法自动关闭飞行模式（无 root 且无障碍未开启）");
    }
}
