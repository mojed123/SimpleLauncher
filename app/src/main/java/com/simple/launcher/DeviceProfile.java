package com.simple.launcher;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import java.io.BufferedReader;
import java.io.FileReader;
import java.lang.reflect.Method;
import java.util.Locale;

/**
 * 设备平台识别（由桌面 APK 本体完成，不依赖网页端或安装脚本）。
 *
 * 主线是骁龙 410 / msm8916 纸盒系，目前分两类：
 *   1. 纸盒 410 —— 原厂 nanoWeb(com.wowi.nanowebyl)，PhoneFeatures 带
 *      ELINK_NETWORK_MODE 广播接收者，网络模式走 ELINK 广播。
 *   2. JZ09 —— 原厂 com.youdo.server（ufilauncherzx.apk，带 HOME），
 *      persist.sys.juzhen.type=ufi，PhoneFeatures 为精简版；
 *      9008 提取的 system 镜像里 ELINK_NETWORK_MODE 出现 0 次，
 *      网络模式不走纸盒 410 的广播链路。
 *
 * 其它（SP970 / 展锐、未知设备）按非纸盒处理：像「自动关闭飞行模式」
 * 这类会与原厂后台抢射频控制权的开关默认关闭；纸盒类（含 JZ09）默认开启，
 * 用户在网页端手动切换后以用户设置为准。
 *
 * UZ801（mifiservice + iwprivservice + /ajax funcNo）适配已于 2026-11-16 整体移除。
 *
 * 判定顺序（先排除非纸盒，再细分纸盒系；识别不了的一律保守按非纸盒处理）：
 *   1. SP970 —— 展锐芯片与型号关键字、或 com.webkey 原厂后台
 *   2. 纸盒410 —— nanoWeb 包 / UFI 项目号
 *   3. JZ09 —— com.youdo.server / juzhen.type=ufi / 型号 JZ09
 *   4. 其它 msm8916 纸盒系 / 其它设备
 *
 * 结果进程内缓存：设备型号不会在运行中变化，避免每次开关读取都查 PackageManager。
 */
public final class DeviceProfile {

    public static final String PAPERBOX = "paperbox";
    public static final String JZ09 = "jz09";
    public static final String SP970 = "sp970";
    public static final String OTHER = "other";

    /** 纸盒 410 原厂后台（nanoWeb）。 */
    private static final String PKG_NANOWEB = "com.wowi.nanowebyl";
    /** JZ09 原厂桌面/后台（ufilauncherzx.apk）。 */
    private static final String PKG_YOUDO = "com.youdo.server";
    /** SP970V2 原厂后台（Webkey + SL4A）。 */
    private static final String PKG_WEBKEY = "com.webkey";

    private static final String[] SPD_KEYS = {
            "sp970", "sprd", "spreadtrum", "unisoc",
            "sc983", "sc985", "sc986", "sl854", "sharkl", "pike2",
            "ums312", "ums512", "udx710"
    };

    private static volatile String sCachedType = null;

    private DeviceProfile() {
    }

    /** 设备类型 key，供 JSON / 日志使用。 */
    public static String type(Context c) {
        String t = sCachedType;
        if (t != null) return t;
        t = detect(c);
        sCachedType = t;
        return t;
    }

    /** 是否纸盒类（纸盒 410 或 JZ09）。 */
    public static boolean isPaperBox(Context c) {
        String t = type(c);
        return PAPERBOX.equals(t) || JZ09.equals(t);
    }

    /** 是否 JZ09 主板（com.youdo.server / ufi 固件）。 */
    public static boolean isJz09(Context c) {
        return JZ09.equals(type(c));
    }

    /** 中文显示名，网页「关于本机」与开关状态里展示 APK 识别结果。 */
    public static String label(Context c) {
        String t = type(c);
        if (PAPERBOX.equals(t)) return "纸盒 410（骁龙 410）";
        if (JZ09.equals(t)) return "JZ09（UFI / 骁龙 410）";
        if (SP970.equals(t)) return "SP970 / 展锐";
        return "非纸盒设备";
    }

    /**
     * 「自动关闭飞行模式」的设备默认值：纸盒类（纸盒 410 / JZ09）默认开启，
     * SP970 / 其它（含未知）一律默认关闭。
     */
    public static boolean defaultAutoCloseAirplane(Context c) {
        return isPaperBox(c);
    }

    private static String detect(Context c) {
        // 1) 展锐平台先排除
        if (isSpreadtrum(c)) return SP970;
        // 2) 纸盒 410：nanoWeb 或 UFI 项目号
        if (hasPackage(c, PKG_NANOWEB)) return PAPERBOX;
        String cust = getProp("ro.product.cust_proj");
        if (cust.toUpperCase(Locale.US).startsWith("UFI")) return PAPERBOX;
        // 3) JZ09：原厂 youdo 包 / juzhen.type=ufi / 型号
        if (isJz09Device(c)) return JZ09;
        // 4) 其它 msm8916 纸盒系
        if (containsAny(blob(c), new String[]{"msm8916"})) return PAPERBOX;
        return OTHER;
    }

    private static boolean isSpreadtrum(Context c) {
        String blob = blob(c);
        if (containsAny(blob, SPD_KEYS)) return true;
        return hasPackage(c, PKG_WEBKEY);
    }

    private static boolean isJz09Device(Context c) {
        if (hasPackage(c, PKG_YOUDO)) return true;
        if ("ufi".equalsIgnoreCase(getProp("persist.sys.juzhen.type").trim())) return true;
        return containsAny(blob(c), new String[]{"jz09"});
    }

    private static String blob(Context c) {
        StringBuilder sb = new StringBuilder();
        append(sb, Build.MODEL);
        append(sb, Build.DEVICE);
        append(sb, Build.BOARD);
        append(sb, Build.HARDWARE);
        append(sb, Build.PRODUCT);
        append(sb, Build.BRAND);
        append(sb, Build.MANUFACTURER);
        append(sb, Build.FINGERPRINT);
        append(sb, getProp("ro.board.platform"));
        append(sb, getProp("ro.product.board"));
        append(sb, getProp("ro.hardware"));
        append(sb, getProp("ro.build.product"));
        return sb.toString();
    }

    private static void append(StringBuilder sb, String s) {
        if (s != null && s.length() > 0) sb.append(s).append(' ');
    }

    private static boolean containsAny(String blob, String[] keys) {
        if (blob == null || blob.length() == 0) return false;
        String s = blob.toLowerCase(Locale.US);
        for (String k : keys) {
            if (s.contains(k)) return true;
        }
        return false;
    }

    private static boolean hasPackage(Context c, String pkg) {
        if (c == null) return false;
        try {
            PackageManager pm = c.getPackageManager();
            pm.getPackageInfo(pkg, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 读系统属性：优先反射 SystemProperties.get（普通应用可读），兜底读 /system/build.prop。
     * 兜底解析时同名属性以文件中最后一处为准（后定义覆盖前面，与 init 行为一致），
     * 兼容 `key = value` 带空格写法；注释行跳过。
     */
    static String getProp(String key) {
        try {
            Class<?> cls = Class.forName("android.os.SystemProperties");
            Method get = cls.getMethod("get", String.class);
            Object v = get.invoke(null, key);
            if (v instanceof String && ((String) v).length() > 0) return (String) v;
        } catch (Throwable ignored) {
        }
        BufferedReader br = null;
        String found = null;
        try {
            br = new BufferedReader(new FileReader("/system/build.prop"));
            String line;
            String target = key.trim();
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                if (t.length() == 0 || t.startsWith("#")) continue;
                int eq = t.indexOf('=');
                if (eq <= 0) continue;
                if (t.substring(0, eq).trim().equals(target)) {
                    found = t.substring(eq + 1).trim();
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (br != null) {
                try {
                    br.close();
                } catch (Exception ignored) {
                }
            }
        }
        return found != null ? found : "";
    }
}
