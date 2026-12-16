package com.simple.launcher;

import android.content.Context;
import android.util.Log;

/**
 * 开机自动连接 WiFi 热点模块（重构后的独立职责单元）。
 *
 * 背景：设备「WiFi 模式」（STA 客户端）下，希望开机后自动连回某个固定的 WiFi 热点，
 * 而不是每次手动连接。本类负责这块逻辑的配置、触发判断与重试。
 *
 * 判断顺序（优先级从高到低，任一命中即短路，保证重复执行结果一致）：
 *   1. 「自动连接 WiFi」开关未开启        → 不动作；
 *   2. 目标 SSID 未配置（空）             → 不动作；
 *   3. 已连接目标 SSID（三重确认已连上）  → 保持，幂等跳过（不重复配置、不重建网络）；
 *   4. 否则                               → 执行连接。连接内部幂等：
 *       系统里已有同 SSID 配置 → 复用（updateNetwork），不 add 重复项；
 *       系统里无同 SSID 配置   → 新增一次。
 *
 * 注意：WiFi(STA) 与 USB 网络共享(rndis0)可以共存——设备通过 WiFi 连外网、
 * 再把网络共享给电脑是典型用法。插着 USB（adb 调试 / 共享给电脑）不再作为
 * 跳过 WiFi 连接的理由；否则用户配置了目标 WiFi 却永远连不上。
 *
 * 失败重试策略：
 *   - 最多 3 轮，每轮「关热点 → 开 WiFi → 连接 → 探测 8s」；
 *   - 第 1 轮失败后强制重开关一次 WiFi（重载 wcnss 驱动/NV）再进第 2 轮——
 *     真机验证 JZ09 的 STA 僵死（ASSOC_REJECT / AUTH failure）靠这一步恢复；
 *   - 每轮开始先探测「是否已连上」，连上即提前成功返回。
 */
public class WifiAutoConnectManager {

    private static final String TAG = "WifiAutoConnect";

    /** SharedPreferences 名，与其它模块共用一份。 */
    public static final String PREFS = "settings";

    /** 自动连接开关。 */
    public static final String KEY_ENABLED = "auto_connect_wifi";
    /** 目标 SSID。 */
    public static final String KEY_SSID = "auto_connect_ssid";
    /** 目标密码。 */
    public static final String KEY_PWD = "auto_connect_pwd";
    /** 安全类型：OPEN / PSK（默认 PSK）。 */
    public static final String KEY_SEC = "auto_connect_sec";

    /** 最大抢占轮数（每轮：关热点 → 开 WiFi → 连接 → 探测）。 */
    private static final int MAX_ROUNDS = 3;
    /** 每轮连接后的探测等待时长（毫秒）。 */
    private static final int CONNECT_WAIT_MS = 8000;
    /** 轮与轮之间的等待（毫秒），留出厂商热点完全启动的时间再抢。 */
    private static final long ROUND_DELAY_MS = 3000;
    /** 看门狗重连失败后的退避时长（毫秒），避免热点被反复关开抖动。 */
    private static final long WATCHDOG_BACKOFF_MS = 5 * 60 * 1000L;
    /** 看门狗退避截止时间戳（0=不处于退避期）。 */
    private static volatile long sWatchdogBackoffUntil = 0L;

    // ---------------- 配置读写 ----------------

    public static boolean isEnabled(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, false);
    }

    public static void setEnabled(Context c, boolean enabled) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    public static String getSsid(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_SSID, "");
    }

    public static void setSsid(Context c, String ssid) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_SSID, ssid == null ? "" : ssid.trim()).apply();
    }

    public static String getPwd(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_PWD, "");
    }

    public static void setPwd(Context c, String pwd) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_PWD, pwd == null ? "" : pwd).apply();
    }

    public static String getSec(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_SEC, "PSK");
    }

    public static void setSec(Context c, String sec) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_SEC, sec == null ? "PSK" : sec).apply();
    }

    // ---------------- 触发时机判断 ----------------

    /**
     * 判断当前是否满足「需要自动连接」的条件。
     * 判断顺序（任一命中即返回，保证重复执行结果一致）：
     *   1. 开关未开启 → false；
     *   2. 目标 SSID 空 → false；
     *   3. 已连接目标 SSID（三重确认）→ false（保持，不重复配置）；
     *   4. 否则 → true（需要连接，连接内部幂等：复用已有配置，不 add 重复项）。
     * 注意：不因 USB 网络而跳过。rndis0 UP 只说明 USB 插着（调试/供电/共享），
     * 不代表设备正在用 USB 上网，且 WiFi(STA) 与 USB 网络可共存。
     */
    public static boolean shouldAutoConnect(Context c) {
        if (!isEnabled(c)) return false;
        String ssid = getSsid(c);
        if (ssid == null || ssid.isEmpty()) return false;
        // 已连上目标 SSID 则幂等跳过
        String cur = NetworkUtils.getConnectedSsid(c);
        return !ssid.equals(cur);
    }

    // ---------------- 连接执行（含重试） ----------------

    /**
     * 执行「自动连接」主流程（带重试）。调用方需保证在后台线程执行。
     *
     * 判断顺序（重复执行结果一致）：
     *   1. 开关未开启 / 目标 SSID 空 → 直接返回 false，不动作；
     *   2. 每轮开始先探测「是否已连上目标 SSID」→ 已连上则成功返回（幂等）；
     *   3. 否则按序执行「关热点 → 开 WiFi → 连接 → 探测 8s」；
     *   4. 连接动作幂等：connectWifi 内部复用同 SSID 已有配置，不 add 重复项。
     *
     * @return true=最终已连上目标热点，false=重试耗尽仍未连上
     */
    public static boolean autoConnect(Context c) {
        if (!isEnabled(c)) return false;
        String ssid = getSsid(c);
        if (ssid == null || ssid.isEmpty()) {
            Log.w(TAG, "未配置自动连接的目标 SSID，跳过");
            return false;
        }
        // 2026-11-18 修复：删除「有 USB 网络就跳过」的判断。
        // 现场证据：rndis0 UP 但路由表无默认路由（仅 192.168.42.0/24 本地网段），
        // 说明只是 USB 插着，并非真在用 USB 网络。该判断会把自动连接整个短路，
        // 而用户手动点「连接」走的是另一条路径所以正常。WiFi(STA) 与 USB 可共存。

        String sec = getSec(c);
        String pwd = getPwd(c);

        // 2026-11-18：本机器（JZ09/msm8916 + wcnss）STA 会在反复关联失败后僵死
        // （wifi_on=1 但底层 ASSOC_REJECT / AUTH failure timeout），单纯 enableNetwork
        // 无效，必须重开关 WiFi 让驱动/NV 重新加载。标记保证整次自动连接最多重开关一次。
        boolean wifiResetDone = false;

        // 多轮抢占：每轮都「关热点 → 开 WiFi → 连接 → 探测」，而不是只做一次。
        // 背景：这台随身 WiFi 的厂商应用(com.xnauto.mifi)开机会自动开启热点(SoftAP)，
        // 与我们「连目标 WiFi(STA)」存在竞态——厂商开热点可能晚于/早于本方法执行，
        // 单次「关热点 + 连接」会被厂商随后启动的热点挤掉。多轮重抢可对抗这种竞态。
        for (int round = 0; round < MAX_ROUNDS; round++) {

            if (ssid.equals(NetworkUtils.getConnectedSsid(c))) {
                Log.i(TAG, "已连接目标热点 " + ssid);
                return true;
            }

            // 1) 关热点（AP 与 STA 互斥，热点开着连不上目标 WiFi）
            if (ControlUtils.isWifiApEnabled(c)) {
                Log.i(TAG, "第 " + (round + 1) + " 轮：检测到热点，关闭并切 WiFi 客户端(STA)模式");
                ControlUtils.setWifiApEnabled(c, false);
                sleep(2000);
            }

            // 2) 确保 WiFi 开启（自动关闭飞行模式后 WiFi 可能仍关闭）
            if (!ControlUtils.isWifiEnabled(c)) {
                Log.i(TAG, "第 " + (round + 1) + " 轮：开启 WiFi");
                ControlUtils.setWifiEnabled(c, true);
                sleep(3000);
            }

            // 3) 连接目标热点
            String msg = ControlUtils.connectWifi(c, ssid, pwd, sec);
            Log.i(TAG, "第 " + (round + 1) + " 轮连接提交：" + msg);

            // 4) 探测等待（给 STA 建连留时间）
            for (int w = 0; w < CONNECT_WAIT_MS; w += 2000) {
                sleep(2000);
                if (ssid.equals(NetworkUtils.getConnectedSsid(c))) {
                    Log.i(TAG, "自动连接 " + ssid + " 成功（第 " + (round + 1) + " 轮）");
                    return true;
                }
            }

            // 本轮未连上：第一次失败时强制重开关 WiFi，让僵死的 wcnss 驱动/NV 重新加载
            // （真机验证 svc wifi disable→enable 一次即可让 STA 从 ASSOC_REJECT 恢复），
            // 之后的重试才有效。仅做一次，避免反复断网。
            if (round < MAX_ROUNDS - 1) {
                if (!wifiResetDone) {
                    Log.i(TAG, "第 " + (round + 1) + " 轮未连上，强制重开关 WiFi 重载驱动后重试");
                    ControlUtils.restartWifi(c);
                    wifiResetDone = true;
                } else {
                    Log.i(TAG, "第 " + (round + 1) + " 轮未连上，稍后重抢");
                    sleep(ROUND_DELAY_MS);
                }
            }
        }

        Log.w(TAG, "自动连接 " + ssid + " 失败（重试耗尽）");
        return false;
    }

    // ---------------- 连接看门狗 ----------------

    /**
     * 连接看门狗：由 WebServerService 的后台线程周期性调用（约每 30 秒一次）。
     *
     * 背景：自动连接 WiFi(STA) 与设备自带热点(AP) 共用同一片 wcnss 单频芯片，
     * 原厂/云控会在开机后或运行中重新把热点拉起来「抢网」，导致 STA 掉线。
     * 开机编排只跑一次（按 btime 去重），掉线后无人再纠正。本方法补齐这个缺口：
     *
     *   1. 自动连接开关未开 / 目标 SSID 空 → 不动作；
     *   2. 已连上目标 SSID（三重确认）→ 幂等跳过，并复位退避计时；
     *   3. 处于退避期 → 跳过（上一次重连失败后 5 分钟内不折腾，避免热点被反复关开）；
     *   4. 否则判定「掉线」→ 重新自动连接（关热点 → 写配置 → 连接）；
     *      连不上则回退开自带热点兜底，并进入退避期。
     */
    public static void watchdogTick(Context c) {
        if (!isEnabled(c)) return;
        String ssid = getSsid(c);
        if (ssid == null || ssid.isEmpty()) return;

        // 已连上目标（三重确认）→ 幂等跳过，并复位退避
        if (ssid.equals(NetworkUtils.getConnectedSsid(c))) {
            sWatchdogBackoffUntil = 0L;
            return;
        }

        // 退避期内不折腾，避免热点被反复关开
        if (System.currentTimeMillis() < sWatchdogBackoffUntil) return;

        Log.i(TAG, "看门狗：检测到目标 WiFi " + ssid + " 掉线，自动重连");
        boolean ok = autoConnect(c);
        if (!ok) {
            // 连不上就回退开自带热点，保证设备始终有网；进入退避期防抖动
            sWatchdogBackoffUntil = System.currentTimeMillis() + WATCHDOG_BACKOFF_MS;
            if (!ControlUtils.isWifiApEnabled(c)) {
                ControlUtils.setWifiApEnabled(c, true);
                Log.i(TAG, "看门狗：WiFi 重连失败，回退开自带热点，5 分钟后重试");
            }
        }
    }

    // ---------------- 状态 JSON ----------------

    /** 自动连接配置 JSON，供 /wifi/autoconnect 路由返回。 */
    public static String configJson(Context c) {
        return "{\"enabled\":" + isEnabled(c)
                + ",\"ssid\":\"" + escapeJson(getSsid(c)) + "\""
                + ",\"pwd\":\"" + escapeJson(getPwd(c)) + "\""
                + ",\"sec\":\"" + escapeJson(getSec(c)) + "\""
                + ",\"connected\":\"" + escapeJson(NetworkUtils.getConnectedSsid(c)) + "\""
                + "}";
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
