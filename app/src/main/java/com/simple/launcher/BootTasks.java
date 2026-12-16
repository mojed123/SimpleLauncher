package com.simple.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 开机自动化任务（重构后的独立职责单元）。
 *
 * 由 BootReceiver（开机广播）与 WebServerService（前台服务启动兜底）共同触发，
 * 内部以「本机启动时间 btime」+ 进程内标志去重，保证「加强开机自启」的同时不会重复执行，
 * 且快速重启（5 分钟内）不会被误跳过。
 *
 * 触发后延迟 {@link #DELAY_MS}（5 秒）才开始执行，等待系统网络/服务初始化完成。
 * 任务按序执行（各项均为独立开关；关闭飞行模式的默认值按设备类型自动决定，
 * 纸盒类开启、其它非纸盒设备关闭，见 AirplaneModeReceiver）：
 *
 *   1. 关闭飞行模式（系统准备）
 *   2. 关闭移动数据流量（防流量偷跑）
 *   3. 自动切换外置卡（卡一）
 *   4. 网络编排（见 ensureNetwork，与「插充电头 / 插数据线」无关）：
 *        a. 用户配置了自动连 WiFi → 无条件优先执行；成功即以 STA 上网；
 *        b. 自动连 WiFi 失败 → 直接开自带热点(AP)兜底，不再看 USB 状态；
 *        c. 未配置自动连 WiFi：已有 USB 网络 → 不动；否则开 USB 共享 / 热点兜底。
 *   5. 开启无线 ADB
 *   6. 主动把桌面拉回前台（无头设备防原厂 persistent 应用抢占，默认开）
 *
 * 原则：系统方面（飞行模式/切卡/网络）在前，收尾任务（无线 ADB、夺回前台）在后；
 * 「自动连 WiFi」不跟供电方式绑定——插充电头或插数据线都同样优先尝试，
 * 连不上就换成自带热点，保证设备任何情况下都有可用网络。
 */
public class BootTasks {

    private static final String TAG = "BootTasks";

    /** SharedPreferences 名，与其它模块共用一份。 */
    public static final String PREFS = "settings";
    /** 上次执行的「本机启动时间 btime（秒）」，用于跨进程去重。 */
    private static final String KEY_LAST_RUN = "last_boot_ensure_ts";
    /** 降级去重窗口（仅当 btime 读取失败时退回墙钟时间去重使用）。 */
    private static final long DEDUP_MS = 5 * 60 * 1000L;
    /** 自动任务开始前的延迟（5 秒）。 */
    private static final long DELAY_MS = 5000L;
    /** 进程内去重：BootReceiver 与 WebServerService 可能在同一进程内并发触发，只跑一个。 */
    private static final AtomicBoolean sRunning = new AtomicBoolean(false);

    /** 关闭飞行模式（复用 AirplaneModeReceiver 开关）。 */
    public static final String KEY_AUTO_CLOSE_AIRPLANE = AirplaneModeReceiver.KEY_AUTO_CLOSE;
    /** 开机自动切外置卡（卡一）。 */
    public static final String KEY_AUTO_SWITCH_EXTERNAL_SIM = "auto_switch_external_sim";
    /** 开机自动开启 USB 网络共享。 */
    public static final String KEY_AUTO_USB_TETHER = "auto_usb_tether";
    /** 开机自动开启无线 ADB。 */
    public static final String KEY_AUTO_WIRELESS_ADB = "auto_wireless_adb";
    /** 开机后主动把桌面拉回前台（无头设备防原厂 persistent 应用抢占，默认开）。 */
    public static final String KEY_AUTO_REFRONT = "auto_refront";
    /** 开机自动关闭移动数据流量（防流量偷跑，默认开）。 */
    public static final String KEY_AUTO_CLOSE_MOBILE_DATA = "auto_close_mobile_data";

    /** 延迟 5 秒后在后台线程执行开机编排（内部去重）。 */
    public static void schedule(final Context c) {
        final Context app = c.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                sleep(DELAY_MS);
                ensureAll(app);
            }
        }, "BootTasks").start();
    }

    /** 开机编排主流程（幂等，可被多次触发，内部去重）。 */
    public static void ensureAll(Context c) {
        // 去重：以「本机启动时间 btime」为键。
        //   同一 boot 内 BootReceiver 与 WebServerService 双触发 → btime 相同 → 只执行一次；
        //   即使 5 分钟内快速重启，btime 也会变化 → 新 boot 依然会执行，
        //   不会被旧的墙钟时间戳误跳过（旧实现用墙钟 5 分钟窗口，装完 APK 立即重启会被误跳过）。
        SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long bootTime = readBootTime();
        long last = sp.getLong(KEY_LAST_RUN, 0);
        boolean skip;
        if (bootTime > 0) {
            skip = (last == bootTime); // 同一次 boot 已执行过
        } else {
            // btime 读不到时降级：退回墙钟时间窗口去重
            skip = (System.currentTimeMillis() - last < DEDUP_MS);
        }
        if (skip) {
            Log.i(TAG, "开机编排已在本次启动执行过，跳过");
            return;
        }
        // 进程内并发去重（双触发可能同时进入）
        if (!sRunning.compareAndSet(false, true)) {
            Log.i(TAG, "开机编排正在执行中，跳过并发调用");
            return;
        }
        sp.edit().putLong(KEY_LAST_RUN, bootTime > 0 ? bootTime : System.currentTimeMillis()).apply();
        try {
            runBootTasks(c);
        } finally {
            sRunning.set(false);
        }
    }

    /** 实际执行开机编排各任务（调用前已通过去重）。 */
    private static void runBootTasks(Context c) {
        // 1. 关闭飞行模式（默认值按设备类型：纸盒类开 / 其它设备关）
        if (AirplaneModeReceiver.isAutoCloseEnabled(c)) {
            try {
                if (ControlUtils.isAirplaneModeOn(c)) {
                    ControlUtils.setAirplaneMode(c, false);
                    Log.i(TAG, "开机：已发起关闭飞行模式");
                }
            } catch (Exception e) {
                Log.e(TAG, "关闭飞行模式失败", e);
            }
            sleep(2000); // 关闭飞行模式后，等 WiFi/数据恢复（供后续网络编排使用）
        }

        // 2. 关闭移动数据流量（防流量偷跑）
        if (pref(c, KEY_AUTO_CLOSE_MOBILE_DATA, true)) {
            try {
                if (ControlUtils.isMobileDataEnabled(c)) {
                    boolean ok = ControlUtils.setMobileDataEnabled(c, false);
                    Log.i(TAG, "开机：关闭移动数据流量 " + (ok ? "成功" : "失败"));
                }
            } catch (Exception e) {
                Log.e(TAG, "关闭移动数据失败", e);
            }
        }

        // 3. 自动切换外置卡（卡一）
        if (pref(c, KEY_AUTO_SWITCH_EXTERNAL_SIM, true)) {
            try {
                int slot = SimCardUtils.getCurrentSimSlot(c);
                if (slot != SimCardUtils.SLOT_EXTERNAL) {
                    SimCardUtils.switchSimSlot(c, SimCardUtils.SLOT_EXTERNAL);
                    Log.i(TAG, "开机：已发起切换外置卡（卡一）");
                }
            } catch (Exception e) {
                Log.e(TAG, "切卡失败", e);
            }
            sleep(1000);
        }

        // 4. 网络编排（USB 网络共享 > 自动连接 WiFi > 开热点兜底，串行互斥）
        ensureNetwork(c);

        // 5. 开启无线 ADB
        if (pref(c, KEY_AUTO_WIRELESS_ADB, true)) {
            try {
                if (!ControlUtils.isWirelessAdbEnabled()) {
                    boolean ok = ControlUtils.setWirelessAdb(true);
                    Log.i(TAG, "开机：开启无线 ADB " + (ok ? "成功" : "失败"));
                } else {
                    Log.i(TAG, "开机：无线 ADB 已开启（端口 " + ControlUtils.getWirelessAdbPort() + "），跳过");
                }
            } catch (Exception e) {
                Log.e(TAG, "开启无线 ADB 失败", e);
            }
        }

        // 6. 主动把桌面拉回前台（无头设备防原厂 persistent 应用抢占）
        //    nanoWeb(SYSTEM/PERSISTENT) 开机时自启压前台，无头设备无人点击就停在原厂页；
        //    这里在网络编排之后延迟夺回，并二次确认，确保最终停在简易桌面。
        if (pref(c, KEY_AUTO_REFRONT, true)) {
            try {
                sleep(6000); // 晚于 nanoWeb 开机自启
                boolean ok = ControlUtils.bringLauncherToFront();
                Log.i(TAG, "开机：主动拉回桌面前台(第1次)：" + (ok ? "成功" : "失败"));
                sleep(3000);
                boolean ok2 = ControlUtils.bringLauncherToFront();
                Log.i(TAG, "开机：主动拉回桌面前台(第2次)：" + (ok2 ? "成功" : "失败"));
            } catch (Exception e) {
                Log.e(TAG, "拉回桌面前台失败", e);
            }
        }
    }

    /** 读取本机本次启动时间（/proc/stat 的 btime，单位秒），失败返回 0。 */
    private static long readBootTime() {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new FileReader("/proc/stat"));
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("btime ")) {
                    return Long.parseLong(line.substring(6).trim());
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "读取 btime 失败", e);
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (Exception ignored) {
                }
            }
        }
        return 0;
    }

    /** 开机网络编排：自动连 WiFi 无条件优先（不看供电方式）→ 失败则开自带热点兜底。 */
    private static void ensureNetwork(Context c) {
        try {
            // 2026-11-18 修复：原实现里只要 rndis0 UP（USB 插着即如此，adb 调试也会）
            // 就整个 return，导致用户显式配置的「自动连接 WiFi」永远不执行。
            // WiFi(STA) 与 USB 网络可共存，rndis0 UP 也不代表真在用 USB 上网。
            // 新的优先级：用户显式配置的自动连 WiFi 优先 → 否则已有 USB 网络则不动
            //            → 主动开 USB 共享 → 开热点兜底。

            // a. 用户配置了自动连 WiFi → 无条件优先执行（不看插的是充电头还是数据线）
            boolean autoWifi = WifiAutoConnectManager.isEnabled(c)
                    && !WifiAutoConnectManager.getSsid(c).isEmpty();
            if (autoWifi) {
                boolean ok = WifiAutoConnectManager.autoConnect(c);
                if (ok) {
                    Log.i(TAG, "自动连接 WiFi 成功，网络就绪（STA）");
                    return;
                }
                // 连不上就直接换成自带热点(AP)，不要再看 USB 状态 / 不要尝试 USB tether：
                // 现场证据——插充电头时 rndis0 可能仍 UP（但无默认路由），hasUsbNetwork()
                // 会误判为「已有 USB 网络」而 return，导致既没连上 WiFi 也没开热点、设备彻底无网。
                Log.w(TAG, "自动连接 WiFi 失败，改用自带热点(AP)兜底");
                if (!ControlUtils.isWifiApEnabled(c)) {
                    boolean ap = ControlUtils.setWifiApEnabled(c, true);
                    Log.i(TAG, "自动开启自带热点(AP)：" + (ap ? "成功" : "失败"));
                } else {
                    Log.i(TAG, "自带热点(AP)已开启");
                }
                return;
            }

            // b. 未配置自动连 WiFi：已有 USB 网络（电脑已连上）→ 不动，避免重复操作
            boolean usb = NetworkUtils.hasUsbNetwork();
            Log.i(TAG, "开机检测：USB 网络 " + (usb ? "存在" : "不存在"));
            if (usb) {
                return;
            }

            // c. 主动开启 USB 网络共享（优先，设备插电脑时给电脑供网）
            if (pref(c, KEY_AUTO_USB_TETHER, true)) {
                boolean ok = UsbTetherManager.ensure(c);
                if (ok) {
                    Log.i(TAG, "自动开启 USB 网络共享成功");
                    return;
                }
                Log.w(TAG, "USB 网络共享开启失败，继续开热点兜底");
            }

            // d. 开热点兜底
            if (ControlUtils.isWifiApEnabled(c)) {
                return; // 热点已开，不动
            }
            boolean ok = ControlUtils.setWifiApEnabled(c, true);
            Log.i(TAG, "自动开启 WiFi 热点：" + (ok ? "成功" : "失败"));
        } catch (Exception e) {
            Log.e(TAG, "开机网络检测失败", e);
        }
    }

    private static boolean pref(Context c, String key, boolean def) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(key, def);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
