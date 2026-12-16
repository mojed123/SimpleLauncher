package com.simple.launcher;

import android.content.Context;

/**
 * 投屏模块（重构后的独立职责单元）。
 *
 * 统一管理「网页投屏」的全部业务逻辑，取代原先散落在 HttpServer 与 ControlUtils 中的实现：
 *
 *   1. 投屏位置配置 —— 显示器（主屏/副屏）、方向（横屏/竖屏）、背景（深色/原图）的读写与持久化；
 *   2. 截图 —— 依据当前配置的显示器调用底层 screencap；
 *   3. 触控 —— 坐标点击的转发；
 *   4. 状态查询 —— 供 Web 路由直接序列化为 JSON。
 *
 * 职责边界：本类只负责「投屏」这一件事，不涉及 HTTP 收发（由 HttpServer 转发）、
 * 不涉及具体 shell 命令细节（由 ControlUtils 提供原子能力）。
 */
public class ScreenCastManager {

    /** SharedPreferences 名，与其它模块共用一份。 */
    public static final String PREFS = "settings";

    /** 投屏显示器：0=主屏，1=副屏。 */
    public static final String KEY_DISPLAY = "screen_display";
    /** 投屏方向（度）：0=竖屏/跟随系统，90=横屏，180/270 备用。 */
    public static final String KEY_ROTATION = "screen_rotation";
    /** 是否启用深色背景（1/0），用于突出画面主体。 */
    public static final String KEY_BACKGROUND = "screen_background";

    public static final int DISPLAY_MAIN = 0;
    public static final int DISPLAY_SECONDARY = 1;

    // ---------------- 投屏位置配置 ----------------

    /** 读取投屏显示器：0=主屏，1=副屏。 */
    public static int getDisplay(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_DISPLAY, DISPLAY_MAIN);
    }

    public static void setDisplay(Context c, int display) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_DISPLAY, display).apply();
    }

    /** 读取投屏方向：0=竖屏，90=横屏。 */
    public static int getRotation(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_ROTATION, 0);
    }

    public static void setRotation(Context c, int rotation) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_ROTATION, rotation).apply();
    }

    /** 是否启用深色背景。 */
    public static boolean isBackgroundEnabled(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_BACKGROUND, true);
    }

    public static void setBackgroundEnabled(Context c, boolean enabled) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_BACKGROUND, enabled).apply();
    }

    // ---------------- 截图 / 触控 ----------------

    /** 按当前配置的显示器截图，返回 PNG 字节；失败返回 null。 */
    public static byte[] capture(Context c) {
        int display = getDisplay(c);
        return ControlUtils.captureScreen(display);
    }

    /** 转发点击坐标（实际屏幕坐标）。 */
    public static String tap(int x, int y) {
        return ControlUtils.tap(x, y);
    }

    // ---------------- 状态 JSON ----------------

    /** 投屏配置 JSON，供 /screen/config 路由直接返回。 */
    public static String configJson(Context c) {
        return "{\"display\":" + getDisplay(c)
                + ",\"rotation\":" + getRotation(c)
                + ",\"background\":" + isBackgroundEnabled(c)
                + "}";
    }
}
