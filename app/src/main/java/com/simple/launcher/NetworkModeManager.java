package com.simple.launcher;

import android.content.Context;
import android.provider.Settings;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * 网络模式管理 —— 骁龙410(msm8916) 纸盒系。
 *
 * 纸盒 410：系统 com.qualcomm.qti.phonefeature 注册了
 * {@code android.intent.action.ELINK_NETWORK_MODE} 广播，收到后把 int extra
 * {@code network_mode} 通过 REQUEST_SET_PREFERRED_NETWORK_TYPE 真正下发给 RIL，
 * 并同步写入 ELINK_NETWORK_TYPE / preferred_network_mode / default_network。
 * 实测只写 settings put global preferred_network_mode 无效（电话进程会用
 * RIL 当前值覆盖回来），必须发带 --ei network_mode 的广播；普通 shell 权限即可生效。
 *
 * JZ09：9008 提取的 system 镜像里 ELINK_NETWORK_MODE 出现 0 次，
 * dumpsys package r 也没有该广播接收者；真机实测 am broadcast 返回 result=0
 * 且 settings 不变 —— 纸盒 410 的广播链路在这里完全无效。
 * 该机改由 root 写 Settings.Global.preferred_network_mode 并读回确认：
 * 2026-11-16 实测写入成功、5 秒不被覆盖，但 logcat -b radio 未出现
 * RIL_REQUEST_SET_PREFERRED_NETWORK_TYPE，即不会即时下发基带；
 * 原厂 com.qualcomm.qti.phonefeature/.FeatureService 的 Intent extra 试探也无效。
 * 该机当前无 SIM（CARDSTATE_ABSENT），基带最终是否生效未能验证，
 * 因此只以「settings 读回一致」作为判定，网页端文案如实标注，不声称已切换基带。
 *
 * 取值与原厂网页后台（netWorkMode）保持一致：
 *   11 = 4G（仅 LTE），12 = 3/4G（LTE/WCDMA，出厂默认），2 = 3G（仅 WCDMA）。
 * 原 web 没有锁频段功能，本模块同样不提供锁频段。
 *
 * UZ801 的原厂 /ajax（funcNo:1005）适配已于 2026-11-16 整体移除。
 */
public class NetworkModeManager {

    private static final String TAG = "NetworkModeManager";

    private static final String ACTION_ELINK_NETWORK_MODE =
            "android.intent.action.ELINK_NETWORK_MODE";
    private static final String KEY_ELINK = "ELINK_NETWORK_TYPE";
    private static final String KEY_STANDARD = "preferred_network_mode";

    /** 出厂默认：3/4G（与原 web 的 netWorkMode 默认值一致）。 */
    public static final int DEFAULT_MODE = 12;

    /** 网络模式定义：value = RIL 的 preferred network type。 */
    public static final class NetMode {
        public final int value;
        public final String key;
        public final String label;
        NetMode(int value, String key, String label) {
            this.value = value;
            this.key = key;
            this.label = label;
        }
    }

    /** 支持的网络模式（顺序即网页端按钮顺序）。不含 CDMA/EVDO 等展锐平台取值。 */
    public static final NetMode[] MODES = {
            new NetMode(12, "auto", "3/4G 自动（推荐）"),
            new NetMode(11, "4g",   "仅 4G（LTE）"),
            new NetMode(2,  "3g",   "仅 3G（WCDMA）"),
    };

    /**
     * 读取当前生效的网络模式。纸盒 410 优先读厂商同步键 ELINK_NETWORK_TYPE，
     * JZ09 没有该键，只读标准键；都失败时返回出厂默认 12。
     */
    public static int getCurrentMode(Context context) {
        if (DeviceProfile.isJz09(context)) {
            int v = readGlobal(context, KEY_STANDARD);
            if (!isValid(v)) v = parseMode(runCmd("settings get global " + KEY_STANDARD));
            return isValid(v) ? v : DEFAULT_MODE;
        }
        int v = readGlobal(context, KEY_ELINK);
        if (!isValid(v)) v = readGlobal(context, KEY_STANDARD);
        if (!isValid(v)) {
            String r = runCmd("settings get global " + KEY_ELINK);
            v = parseMode(r);
        }
        if (!isValid(v)) v = DEFAULT_MODE;
        return v;
    }

    /** 当前模式对应的中文名。 */
    public static String getCurrentModeLabel(Context context) {
        int cur = getCurrentMode(context);
        NetMode m = findMode(cur);
        return m != null ? m.label : "未知(" + cur + ")";
    }

    /**
     * 切换网络模式并复查 settings 是否已同步到目标值。
     * 纸盒 410 走 ELINK 广播；JZ09 额外用 root 直写标准键（无 ELINK 接收者）。
     */
    public static boolean setMode(Context context, int value) {
        if (!isValid(value) || findMode(value) == null) {
            Log.w(TAG, "setMode 拒绝非法值: " + value);
            return false;
        }
        // 已是目标值则无需再下发
        if (getCurrentMode(context) == value) {
            Log.i(TAG, "setMode(" + value + ") 已是当前模式，跳过下发");
            return true;
        }

        final boolean jz = DeviceProfile.isJz09(context);
        if (jz) {
            // JZ09 无 ELINK 接收者：由 root 写 Settings.Global，再读回确认。
            // 无 root 时该命令会被拒绝，下面的复查会如实返回失败。
            String r = runCmd("settings put global " + KEY_STANDARD + " " + value);
            Log.i(TAG, "setMode(" + value + ") JZ09 settings put -> " + brief(r));
        }
        // 纸盒 410 的主链路；JZ09 上也发一次（无害，且兼容后续固件补上接收者）
        String cmd = "am broadcast -a " + ACTION_ELINK_NETWORK_MODE
                + " --ei network_mode " + value;
        String r = runCmd(cmd);
        Log.i(TAG, "setMode(" + value + ") broadcast -> " + brief(r));

        // 固件收到请求后异步写 settings + 下发 RIL，留时间复查
        int rounds = jz ? 8 : 4;
        long interval = 700;
        int now = -1;
        for (int i = 0; i < rounds; i++) {
            sleepQuietly(interval);
            now = getCurrentMode(context);
            if (now == value) break;
        }
        boolean ok = (now == value);
        Log.i(TAG, "setMode(" + value + ") verify -> " + now + " ok=" + ok);
        return ok;
    }

    /** 按前端 key 切换（auto/4g/3g）。 */
    public static boolean setModeByKey(Context context, String key) {
        NetMode m = findModeByKey(key);
        return m != null && setMode(context, m.value);
    }

    private static int readGlobal(Context context, String key) {
        if (context == null) return -1;
        try {
            return Settings.Global.getInt(context.getContentResolver(), key, -1);
        } catch (Exception e) {
            return -1;
        }
    }

    private static int parseMode(String r) {
        if (r == null) return -1;
        String s = r.trim();
        int comma = s.indexOf(',');
        if (comma >= 0) s = s.substring(0, comma);
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return -1;
        }
    }

    /**
     * 优先以 root 执行；无 root 时回退到普通 shell。
     * 实测普通 shell 身份发送 ELINK 广播同样会触发 RIL 下发。
     */
    private static String runCmd(String cmd) {
        String r = ControlUtils.execRoot(cmd);
        if (r != null) return r;
        return execShell(cmd);
    }

    private static String execShell(String cmd) {
        BufferedReader br = null;
        try {
            Process p = new ProcessBuilder("/system/bin/sh", "-c", cmd)
                    .redirectErrorStream(true).start();
            br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            p.waitFor();
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (br != null) {
                try { br.close(); } catch (Exception ignored) { }
            }
        }
    }

    private static String brief(String s) {
        if (s == null) return "null";
        String t = s.replace('\n', ' ').trim();
        return t.length() > 120 ? t.substring(0, 120) : t;
    }

    private static void sleepQuietly(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    private static boolean isValid(int value) {
        // 读取时允许固件上报列表外的合法 RIL 值，界面会显示「未知(x)」
        return value > 0;
    }

    private static NetMode findMode(int value) {
        for (NetMode m : MODES) {
            if (m.value == value) return m;
        }
        return null;
    }

    private static NetMode findModeByKey(String key) {
        if (key == null) return null;
        for (NetMode m : MODES) {
            if (key.equals(m.key)) return m;
        }
        return null;
    }
}
