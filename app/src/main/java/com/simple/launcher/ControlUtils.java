package com.simple.launcher;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSuggestion;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 系统控制工具：WiFi 开关/扫描/连接、移动数据开关、root 检测、屏幕截图（投屏）、模拟点击。
 *
 * 策略：优先使用系统 API；在 Android 10+ 上系统 API 被限制时，自动回退到 root（su）方式，
 * 因此同时覆盖 Android 4.4.4 ～ 16 的设备。
 */
public class ControlUtils {

    private static final String[] SU_PATHS = {
            "su", "/system/bin/su", "/system/xbin/su", "/sbin/su",
            "/su/bin/su", "/data/local/xbin/su", "/data/local/bin/su"
    };

    // ---------------- WiFi ----------------

    public static boolean isWifiEnabled(Context c) {
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            return wm != null && wm.isWifiEnabled();
        } catch (Exception e) {
            return false;
        }
    }

    /** 开关 WiFi。API 29+ 系统限制时用 root 的 svc wifi 回退。 */
    public static boolean setWifiEnabled(Context c, boolean enable) {
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null && Build.VERSION.SDK_INT < 29) {
                if (wm.setWifiEnabled(enable)) return true;
            }
        } catch (Exception ignored) {
        }
        String r = execRoot(enable ? "/system/bin/svc wifi enable" : "/system/bin/svc wifi disable");
        return r != null && !r.toLowerCase().contains("denied");
    }

    /**
     * 强制重开关 WiFi（关→开），用于让 wcnss 驱动/固件/NV 重新加载。
     *
     * 背景：JZ09（msm8916 + wcnss/prima）在长时间运行或反复关联失败后，STA 会卡在
     * 「wifi_on=1 但底层 ASSOC_REJECT / AUTH failure timeout」的僵死状态，此时单纯
     * enableNetwork 无效。真机验证：svc wifi disable → enable（等价于 setWifiEnabled
     * false → true）一次即可让驱动重新加载、STA 恢复正常关联并拿到 IP。
     * 因此此方法是「连接失败后的恢复手段」，不是常规开关。
     */
    public static void restartWifi(Context c) {
        Log.i("ControlUtils", "强制重开关 WiFi（重载 wcnss 驱动/NV）");
        setWifiEnabled(c, false);
        try {
            Thread.sleep(2500);   // 等驱动真正卸载
        } catch (InterruptedException ignored) {
        }
        setWifiEnabled(c, true);
        // 重开后给固件/NV 加载 + wpa_supplicant 起链留时间
        try {
            Thread.sleep(6000);
        } catch (InterruptedException ignored) {
        }
        Log.i("ControlUtils", "WiFi 重开关完成");
    }

    public static class WifiEntry {
        public final String ssid;
        public final int level;
        public final String security; // OPEN / PSK / WEP
        WifiEntry(String ssid, int level, String security) {
            this.ssid = ssid;
            this.level = level;
            this.security = security;
        }
    }

    /** 扫描周围 WiFi，返回去重后的列表。 */
    public static List<WifiEntry> scanWifi(Context c) {
        List<WifiEntry> out = new ArrayList<>();
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return out;
            wm.startScan();
            // 扫描是异步的，稍等片刻以提高拿到结果的概率
            try {
                Thread.sleep(1800);
            } catch (InterruptedException ignored) {
            }
            List<ScanResult> results = wm.getScanResults();
            List<String> seen = new ArrayList<>();
            if (results != null) {
                for (ScanResult r : results) {
                    if (r == null || r.SSID == null || r.SSID.isEmpty()) continue;
                    String key = r.SSID;
                    if (seen.contains(key)) continue;
                    seen.add(key);
                    String sec = "OPEN";
                    String cap = r.capabilities == null ? "" : r.capabilities;
                    if (cap.contains("WPA") || cap.contains("WEP")) sec = "PSK";
                    out.add(new WifiEntry(r.SSID, r.level, sec));
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** 获取本机已保存（曾配置过）的 WiFi 网络列表。 */
    public static List<WifiEntry> getSavedWifi(Context c) {
        List<WifiEntry> out = new ArrayList<>();
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return out;
            List<WifiConfiguration> cfgs = wm.getConfiguredNetworks();
            if (cfgs == null) return out;
            for (WifiConfiguration cfg : cfgs) {
                if (cfg == null || cfg.SSID == null || cfg.SSID.isEmpty()) continue;
                String ssid = stripQuotes(cfg.SSID);
                if (ssid.isEmpty()) continue;
                String sec = "OPEN";
                boolean psk = false;
                if (cfg.allowedKeyManagement != null) {
                    psk = cfg.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.WPA_PSK)
                            || cfg.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.WPA_EAP)
                            || cfg.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.IEEE8021X);
                }
                boolean wep = cfg.wepKeys != null && cfg.wepKeys.length > 0 && cfg.wepKeys[0] != null;
                if (psk || wep) sec = "PSK";
                out.add(new WifiEntry(ssid, -100, sec));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** 连接指定 WiFi。返回结果提示文案。 */
    public static String connectWifi(Context c, String ssid, String password, String security) {
        if (ssid == null || ssid.isEmpty()) return "SSID 不能为空";
        boolean psk = "PSK".equals(security) || "WEP".equals(security);
        String pwd = password == null ? "" : password;

        // 2026-11-21 修复「连接新 WiFi 时不时掉线」：热点(SoftAP) 与 WiFi 客户端(STA)
        // 互斥。手动/网页连接 WiFi 时若热点还开着，STA 会连不上或连上即被挤掉。
        // 这里与 autoConnect 的「先关热点再连」保持一致，幂等（已关则跳过）。
        try {
            if (isWifiApEnabled(c)) {
                Log.i("ControlUtils", "连接 WiFi 前检测到热点开启，先关闭热点再连");
                setWifiApEnabled(c, false);
                sleep(1500);
            }
        } catch (Exception ignored) {
        }

        // Android 10+：优先 root 的 cmd wifi connect-network，最可靠
        if (Build.VERSION.SDK_INT >= 29 && isRootAvailable()) {
            String secType = psk ? "wpa2" : "open";
            String cmd = "/system/bin/cmd wifi connect-network \"" + ssid + "\" " + secType;
            if (psk && !pwd.isEmpty()) cmd += " \"" + pwd + "\"";
            String r = execRoot(cmd);
            if (r != null && !r.toLowerCase().contains("denied") && !r.toLowerCase().contains("error")) {
                return "已通过 root 连接 " + ssid;
            }
        }

        WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm == null) return "无法获取 WiFi 管理器";

        if (Build.VERSION.SDK_INT >= 29) {
            // 无 root 时用 WifiNetworkSuggestion（系统自动连接）
            try {
                WifiNetworkSuggestion.Builder b = new WifiNetworkSuggestion.Builder().setSsid(ssid);
                if (psk && !pwd.isEmpty()) b.setWpa2Passphrase(pwd);
                List<WifiNetworkSuggestion> list = new ArrayList<>();
                list.add(b.build());
                int status = wm.addNetworkSuggestions(list);
                return status == 0 ? "已提交连接建议（系统将自动连接）" : "提交失败，状态码 " + status;
            } catch (Exception e) {
                return "连接失败：" + e.getMessage();
            }
        }

        // Android 4.4 ～ 9：WifiConfiguration（幂等化改造，重复执行结果一致）
        //
        // 判断顺序（优先级从高到低）：
        //   1. 同 SSID 已有配置 → 复用（仅 updateNetwork 更新密码/priority），不 remove+add
        //      重建，避免 networkId 反复变化、配置漂移；
        //   2. 同 SSID 无配置     → 新增一条（priority=40，目标网络最高优先级）；
        //   3. 去重：同 SSID 若残留多条历史配置（多轮 autoConnect / 反复手动连接积累），
        //      仅保留第一条，删除其余——消除「同 SSID 多条配置互相冲突」。
        // 连接时 enableNetwork(netId, false)：不 disable 其它网络，靠 priority 保证优先，
        // 避免「抢夺模式」下互相禁用；目标网络不可用时 wpa_supplicant 仍可回退到备用网络。
        try {
            List<WifiConfiguration> cfgs = wm.getConfiguredNetworks();
            int keepNetId = -1;
            if (cfgs != null) {
                for (WifiConfiguration cfg : cfgs) {
                    if (cfg == null || cfg.SSID == null) continue;
                    String cid = stripQuotes(cfg.SSID);
                    if (!ssid.equals(cid)) continue;
                    if (keepNetId < 0) {
                        keepNetId = cfg.networkId;      // 复用第一条
                    } else {
                        wm.removeNetwork(cfg.networkId); // 删除重复项
                    }
                }
            }

            int netId;
            if (keepNetId >= 0) {
                // 复用已有配置：只更新必要字段，避免重建导致 networkId 变化 / 配置漂移
                WifiConfiguration cfg = new WifiConfiguration();
                cfg.networkId = keepNetId;
                cfg.SSID = "\"" + ssid + "\"";
                cfg.priority = 40;
                if (psk) {
                    cfg.preSharedKey = "\"" + pwd + "\"";
                    cfg.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
                } else {
                    cfg.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
                }
                wm.updateNetwork(cfg);
                netId = keepNetId;
                Log.i("ControlUtils", "复用已有 WiFi 配置 networkId=" + keepNetId);
            } else {
                WifiConfiguration conf = new WifiConfiguration();
                conf.SSID = "\"" + ssid + "\"";
                conf.priority = 40; // 目标网络最高优先级，防止被其它已保存网络抢回
                if (psk) {
                    conf.preSharedKey = "\"" + pwd + "\"";
                    conf.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
                } else {
                    conf.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
                }
                netId = wm.addNetwork(conf);
                if (netId == -1) return "添加网络失败";
            }
            // 先写配置：新增/更新目标网络后立即持久化（saveConfiguration），
            // 确保目标网络块（SSID/密码/priority=40）已落盘。这样即使之后被「抢网」
            // 挤掉，wpa_supplicant 也能依据已保存的配置自动重连回目标网络，而不是
            // 因为配置没先写进去而永久掉线。
            wm.saveConfiguration();

            // 后连接：断开当前连接，启用目标网络并重连。
            wm.disconnect();
            boolean ok = wm.enableNetwork(netId, false); // 不 disable 其它网络，靠 priority 保证优先
            wm.reconnect();
            return ok ? "正在连接 " + ssid : "连接失败";
        } catch (Exception e) {
            return "连接失败：" + e.getMessage();
        }
    }

    // ---------------- 移动数据 ----------------

    public static boolean isMobileDataEnabled(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            Method m = cm.getClass().getMethod("getMobileDataEnabled");
            m.setAccessible(true);
            return (Boolean) m.invoke(cm);
        } catch (Exception e) {
            // 新系统反射读不到时，用 root 读全局设置 mobile_data（1=开 0=关）
            String r = execRoot("/system/bin/settings get global mobile_data");
            if (r != null) {
                r = r.trim();
                if (r.contains("1")) return true;
            }
            return false;
        }
    }

    /** 开关移动数据。反射失败时用 root 的 svc data 回退。 */
    public static boolean setMobileDataEnabled(Context c, boolean enable) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            Method m = cm.getClass().getDeclaredMethod("setMobileDataEnabled", boolean.class);
            m.setAccessible(true);
            m.invoke(cm, enable);
            return true;
        } catch (Exception e) {
            String r = execRoot(enable ? "/system/bin/svc data enable" : "/system/bin/svc data disable");
            return r != null && !r.toLowerCase().contains("denied");
        }
    }

    // ---------------- root ----------------

    private static Boolean rootCache = null;
    private static long rootCacheAt = 0L;
    /** su 明确被拒/挂起后的短路截止时间戳。 */
    private static volatile long sRootDeniedUntil = 0L;

    /** 单条命令超时：Magisk 未给本应用放行时，su 会一直等授权框。 */
    private static final long ROOT_CMD_TIMEOUT_MS = 2500L;
    /** 被拒后的短路时长，避免单次 /device 里十几次 su 请求叠加。 */
    private static final long ROOT_DENIED_COOLDOWN_MS = 8000L;
    /** root 检测缓存有效期：未授权时定期重试，用户放行后能自动恢复。 */
    private static final long ROOT_CACHE_TTL_MS = 30000L;

    /** 检测并缓存 root 是否可用。带超时，未授权时不会卡住调用线程。 */
    public static boolean isRootAvailable() {
        long now = System.currentTimeMillis();
        Boolean c = rootCache;
        if (c != null && (c || now - rootCacheAt < ROOT_CACHE_TTL_MS)) return c;
        String out = execRoot("id");
        boolean ok = out != null && out.contains("uid=0");
        rootCache = ok;
        rootCacheAt = now;
        return ok;
    }

    /** 清除 root 缓存与拒绝冷却（用户在 Magisk 放行后可立即重试）。 */
    public static void resetRootCache() {
        rootCache = null;
        rootCacheAt = 0L;
        sRootDeniedUntil = 0L;
    }

    /** 执行 root 命令，返回输出；失败/被拒/超时返回 null。 */
    public static String execRoot(String cmd) {
        return execRoot(cmd, ROOT_CMD_TIMEOUT_MS);
    }

    /**
     * 带超时的 root 命令。首次授权场景传较长超时（如 20000），
     * 让用户有时间在 Magisk 弹窗里点「允许」。
     * 2026-11-16 JZ09 实测：Magisk 未放行应用时 su 会挂起，旧实现无超时
     * 会让 /device 等接口永久阻塞；这里超时后立即放弃并短路后续请求。
     */
    public static String execRoot(String cmd, long timeoutMs) {
        boolean shortCall = timeoutMs <= ROOT_CMD_TIMEOUT_MS;
        if (shortCall && System.currentTimeMillis() < sRootDeniedUntil) return null;
        for (String su : SU_PATHS) {
            Process p = null;
            try {
                p = new ProcessBuilder(su, "-c", cmd).redirectErrorStream(true).start();
                final Process fp = p;
                final String[] holder = new String[1];
                Thread reader = new Thread(new Runnable() {
                    @Override public void run() { holder[0] = readString(fp.getInputStream()); }
                }, "su-reader");
                reader.setDaemon(true);
                reader.start();
                reader.join(timeoutMs);
                if (reader.isAlive()) {
                    sRootDeniedUntil = System.currentTimeMillis() + ROOT_DENIED_COOLDOWN_MS;
                    return null;
                }
                try { p.waitFor(); } catch (InterruptedException ignored) { }
                String out = holder[0];
                if (out == null || out.toLowerCase().contains("denied")
                        || out.toLowerCase().contains("not found")) {
                    sRootDeniedUntil = System.currentTimeMillis() + ROOT_DENIED_COOLDOWN_MS;
                    return null;
                }
                sRootDeniedUntil = 0L;
                return out;
            } catch (Exception ignored) {
            } finally {
                if (p != null) {
                    try { p.destroy(); } catch (Exception ignored) { }
                }
            }
        }
        return null;
    }

    /** 普通 shell 命令（不需要 root），同样带超时。 */
    public static String execShell(String cmd) {
        Process p = null;
        try {
            p = new ProcessBuilder("/system/bin/sh", "-c", cmd)
                    .redirectErrorStream(true).start();
            final Process fp = p;
            final String[] holder = new String[1];
            Thread reader = new Thread(new Runnable() {
                @Override public void run() { holder[0] = readString(fp.getInputStream()); }
            }, "sh-reader");
            reader.setDaemon(true);
            reader.start();
            reader.join(ROOT_CMD_TIMEOUT_MS);
            if (reader.isAlive()) return null;
            try { p.waitFor(); } catch (InterruptedException ignored) { }
            return holder[0];
        } catch (Exception ignored) {
            return null;
        } finally {
            if (p != null) {
                try { p.destroy(); } catch (Exception ignored) { }
            }
        }
    }

    // ---------------- 屏幕截图（投屏） ----------------

    /** 用 root 的 screencap 截取当前屏幕，返回 PNG 字节；无 root/失败返回 null。 */
    public static byte[] captureScreen() {
        return captureScreen(-1);
    }

    /**
     * 截取指定显示器的屏幕。display>0 时带 -d 参数；<=0 表示主屏/默认。
     * 由投屏模块（ScreenCastManager）依据「投屏位置」配置调用。
     */
    public static byte[] captureScreen(final int display) {
        final String cmd = "/system/bin/screencap -p" + (display > 0 ? " -d " + display : "");
        final Process[] holder = new Process[1];
        final byte[][] out = new byte[1][];
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                Process p = null;
                for (String su : SU_PATHS) {
                    try {
                        p = new ProcessBuilder(su, "-c", cmd).start();
                        break;
                    } catch (Exception ignored) {
                        p = null;
                    }
                }
                if (p == null) return;
                holder[0] = p;
                try {
                    out[0] = readBytes(p.getInputStream());
                    readBytes(p.getErrorStream());
                    p.waitFor();
                } catch (Exception ignored) {
                }
            }
        });
        t.start();
        try {
            t.join(10000);
        } catch (InterruptedException ignored) {
        }
        if (t.isAlive()) {
            if (holder[0] != null) holder[0].destroy();
            return null;
        }
        byte[] data = out[0];
        // 校验 PNG 魔数，避免拿到错误输出
        if (data != null && data.length > 8
                && (data[0] & 0xFF) == 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G') {
            return data;
        }
        return null;
    }

    /** 模拟点击。返回提示文案。 */
    public static String tap(int x, int y) {
        String r = execRoot("/system/bin/input tap " + x + " " + y);
        return r != null ? "已点击 (" + x + "," + y + ")" : "需要 root 权限";
    }

    // ---------------- 热点开关 ----------------

    /** 热点是否已开启（反射 isWifiApEnabled）。 */
    public static boolean isWifiApEnabled(Context c) {
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return false;
            Method m = wm.getClass().getMethod("isWifiApEnabled");
            m.setAccessible(true);
            Object r = m.invoke(wm);
            return r instanceof Boolean && (Boolean) r;
        } catch (Exception ignored) {
            return false;
        }
    }

    /** 开关热点（反射 setWifiApEnabled）。热点与 WiFi STA 互斥，开启前先关 WiFi。 */
    public static boolean setWifiApEnabled(Context c, boolean enabled) {
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return false;
            if (enabled && Build.VERSION.SDK_INT < 29) {
                try {
                    wm.setWifiEnabled(false); // 关闭 WiFi 客户端模式，避免冲突
                } catch (Exception ignored) {
                }
            }
            Method m = wm.getClass().getMethod("setWifiApEnabled",
                    WifiConfiguration.class, boolean.class);
            m.setAccessible(true);
            Object r = m.invoke(wm, null, enabled);
            if (r instanceof Boolean && (Boolean) r) return true;
        } catch (Exception ignored) {
        }
        // 反射失败时用 root 的 hostapd 控制不太通用，直接返回失败由调用方决定
        return false;
    }

    // ---------------- WiFi 模式切换 ----------------

    /**
     * 切换 WiFi 工作模式。
     *
     * @param mode "ap" = 热点模式（设备共享 4G 给其它设备）；"sta" = WiFi 客户端模式（连接已有网络）
     * @return 提示文案
     */
    public static String setWifiMode(Context c, String mode) {
        if ("ap".equals(mode)) {
            boolean ok = setWifiApEnabled(c, true);
            return ok ? "已切换到热点模式" : "切换热点失败（可能需 root 或系统不支持）";
        }
        if ("sta".equals(mode)) {
            setWifiApEnabled(c, false);
            boolean ok = setWifiEnabled(c, true);
            return ok ? "已切换到 WiFi 模式" : "切换 WiFi 模式失败";
        }
        return "未知模式";
    }

    // ---------------- 按键 ----------------

    /** 发送按键事件：4=返回、3=主页、187=最近任务/后台。需要 root。 */
    public static String sendKey(int keycode) {
        String r = execRoot("/system/bin/input keyevent " + keycode);
        return (r != null && !r.toLowerCase().contains("denied")) ? "ok" : "需要 root";
    }

    // ---------------- 电源（快捷按钮：重启 / 关机） ----------------

    /** 重启设备（root，下发后设备立即断开网页/adb）。 */
    public static boolean powerReboot() {
        String r = execRoot("/system/bin/reboot");
        return r != null && !r.toLowerCase().contains("denied");
    }

    /** 关机（root，Android 4.4 用 reboot -p，下发后设备直接断电）。 */
    public static boolean powerOff() {
        String r = execRoot("/system/bin/reboot -p");
        return r != null && !r.toLowerCase().contains("denied");
    }

    /**
     * 把本桌面 Activity 拉回前台（无头设备开机防原厂 persistent 应用抢占）。
     *
     * 背景：JZ09 原厂 com.wowi.nanowebyl 是 SYSTEM/PERSISTENT 应用，开机时其
     * SignalChangedReceiver 会主动 startActivity 把自己的 MainActivity 压到前台，
     * 即使默认 HOME 已是本桌面也会盖住它，无头设备无人点击就停在原厂页。
     * 实测 `input keyevent 3`(HOME) 在该机不可靠，而 `am start -n 本组件`
     * 能稳定 bring task to front 且不再被抢回，故用显式组件启动。
     */
    public static boolean bringLauncherToFront() {
        String r = execRoot("am start -n com.simple.launcher/.MainActivity "
                + "-a android.intent.action.MAIN -c android.intent.category.LAUNCHER");
        return r != null && !r.toLowerCase().contains("denied")
                && !r.toLowerCase().contains("error");
    }

    // ---------------- Magisk ----------------

    /** 检测并返回 Magisk 版本字符串；未安装返回 null。 */
    public static String getMagiskVersion() {
        String[] cmds = {
                "magisk -v",
                "/data/adb/magisk/magisk -v",
                "/sbin/magisk -v",
                "/data/magisk/magisk -v",
                "magisk -c"
        };
        // 普通 shell 即可读 magisk -v；避免应用未获授权时反复拉起 su 授权框
        for (String cmd : cmds) {
            String out = execShell(cmd);
            if (out == null) continue;
            String s = out.trim();
            if (s.isEmpty()) continue;
            String low = s.toLowerCase();
            if (low.contains("not found") || low.contains("denied") || low.contains("no such")) continue;
            return s;
        }
        for (String cmd : cmds) {
            String out = execRoot(cmd);
            if (out == null) continue;
            String s = out.trim();
            if (s.isEmpty()) continue;
            String low = s.toLowerCase();
            if (low.contains("not found") || low.contains("denied") || low.contains("no such")) continue;
            return s;
        }
        // 回退：读 util_functions.sh 里的 MAGISK_VER
        String v = execRoot("grep -m1 'MAGISK_VER' /data/adb/magisk/util_functions.sh 2>/dev/null");
        if (v != null && !v.trim().isEmpty()) {
            return v.trim();
        }
        // 回退：读版本文件
        for (String p : new String[]{"/cache/magisk.version", "/data/adb/magisk/.magisk"}) {
            String c = execRoot("cat " + p + " 2>/dev/null");
            if (c != null && !c.trim().isEmpty()) return c.trim();
        }
        return null;
    }

    /** 判断是否安装了 Magisk（获取不到版本时兜底，靠特征目录判断）。 */
    public static boolean isMagiskInstalled() {
        if (getMagiskVersion() != null) return true;
        String[] paths = {"/data/adb/magisk", "/sbin/.magisk", "/data/adb/magisk.db"};
        for (String p : paths) {
            String r = execRoot("test -e " + p + " && echo yes");
            if (r != null && r.contains("yes")) return true;
        }
        return false;
    }

    // ---------------- 飞行模式 ----------------

    /** 飞行模式是否开启（读 Settings.Global）。 */
    public static boolean isAirplaneModeOn(Context c) {
        try {
            return Settings.Global.getInt(c.getContentResolver(), "airplane_mode_on", 0) != 0;
        } catch (Exception e) {
            return false;
        }
    }

    /** 开关飞行模式。普通应用无 WRITE_SECURE_SETTINGS，因此走 root。 */
    public static boolean setAirplaneMode(Context c, boolean enable) {
        String on = enable ? "1" : "0";
        String state = enable ? "true" : "false";
        String r = execRoot("settings put global airplane_mode_on " + on
                + " && am broadcast -a android.intent.action.AIRPLANE_MODE --ez state " + state);
        return r != null && !r.toLowerCase().contains("denied");
    }

    /** 本应用的无障碍服务是否已在系统设置中开启。 */
    public static boolean isAccessibilityServiceEnabled(Context c) {
        try {
            String enabled = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null) return false;
            String prefix = c.getPackageName() + "/";
            for (String s : enabled.split(":")) {
                if (s != null && s.startsWith(prefix)) return true;
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------- 强制亮屏 ----------------

    /** 强制屏幕常亮。on=true 常亮；false 恢复系统默认息屏。 */
    public static boolean setScreenAlwaysOn(boolean on) {
        String r = execRoot(on ? "svc power stayon true" : "svc power stayon false");
        boolean ok = r != null && !r.toLowerCase().contains("denied")
                && !r.toLowerCase().contains("not found");
        if (ok) {
            // 双保险：同步把息屏超时设为极大值（永不息屏）或恢复默认 30 秒
            execRoot(on
                    ? "settings put system screen_off_timeout 2147483647"
                    : "settings put system screen_off_timeout 30000");
        }
        return ok;
    }

    /** 查询是否处于强制常亮（按息屏超时是否被设为永不判断）。 */
    public static boolean isScreenAlwaysOn() {
        String r = execRoot("settings get system screen_off_timeout");
        if (r != null) {
            r = r.trim();
            try {
                long t = Long.parseLong(r);
                return t >= 2147483647L || t < 0; // 极大值或 -1 都视为永不
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    // ---------------- 无线 ADB ----------------

    /** 读取当前无线 ADB 实际端口（getprop service.adb.tcp.port），非空且非 0/-1 返回端口字符串，否则 null。 */
    public static String getWirelessAdbPort() {
        String r = execRoot("getprop service.adb.tcp.port");
        if (r == null) return null;
        r = r.trim();
        if (r.isEmpty() || "0".equals(r) || "-1".equals(r)) return null;
        return r;
    }

    /**
     * 无线 ADB 是否已真正开启（以「端口已监听」为准，而不是只读 getprop）。
     *
     * 修复背景：部分随身 WiFi 出厂预置 persist.adb.tcp.port=10242，
     * 开机后 adbd 自动监听 10242。旧实现只读 getprop 非空就返回 true，会把「监听 10242」
     * 误判为「已开启 5555」→ 开机编排跳过设置、面板又硬编码显示 5555，导致手机连不上。
     */
    public static boolean isWirelessAdbEnabled() {
        return isAdbPortListening();
    }

    /** 判断当前无线 ADB 端口是否真的在监听（以 getprop 实际端口为准，netstat 优先、/proc/net/tcp 兜底）。 */
    public static boolean isAdbPortListening() {
        String port = getWirelessAdbPort();
        if (port == null) return false;
        String r = execRoot("netstat -tln 2>/dev/null | grep ':" + port + "'");
        if (r != null && r.trim().length() > 0) return true;
        try {
            String hex = String.format("%04X", Integer.parseInt(port));
            String r2 = execRoot("cat /proc/net/tcp 2>/dev/null | grep -i :" + hex);
            return r2 != null && r2.trim().length() > 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * 开关无线 ADB（root 执行 setprop service.adb.tcp.port + 重启 adbd，KitKat 4.4.4 兼容）。
     *
     * 关键修复：原实现用 `&&` 串联，一旦 `stop adbd` 报「service adbd does not exist」
     * 就会短路、导致 `start adbd` 不执行，端口设置了却不生效——这正是「甲壳虫扫描不到」的原因之一。
     * 现改为分号串联 + kill 兜底 + 端口监听校验。
     */
    public static boolean setWirelessAdb(boolean enable) {
        String port = enable ? "5555" : "-1";
        // 分号串联：即使 stop 失败，start 也照常执行
        execRoot("setprop service.adb.tcp.port " + port
                + "; setprop persist.adb.tcp.port " + port
                + "; stop adbd 2>/dev/null; sleep 1; start adbd 2>/dev/null");
        sleep(2000); // 等 adbd 重启并监听

        if (!enable) {
            return true;
        }
        // 兜底：若仍未监听，直接 kill adbd，由 init 自动重启并读取新端口
        if (!isAdbPortListening()) {
            execRoot("kill -9 $(pidof adbd) 2>/dev/null");
            sleep(2000);
        }
        return isAdbPortListening();
    }

    // ---------------- IO 辅助 ----------------

    /** 去掉 WiFi SSID 配置里系统包裹的首尾双引号（"{ssid}" → ssid）。 */
    private static String stripQuotes(String s) {
        if (s == null) return "";
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static String readString(InputStream in) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            return bos.toString("UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] readBytes(InputStream in) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            return bos.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
