package com.simple.launcher;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.BatteryManager;
import android.os.Build;
import android.os.StatFs;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 内置迷你 HTTP 服务器（纯 Java 实现，无第三方依赖）。
 *
 * 监听 0.0.0.0，因此无论通过本机 IP（127.0.0.1）还是连接 WiFi 后的局域网 IP，
 * 都能访问到同一个 Web 控制台。
 *
 * 网页后台（LEDE 风格，侧边导航 + 卡片式布局）共五个页面：
 *   1. 首页      —— 资源仪表盘（信号/CPU/运存/储存/温度/电量） / 联网状态 / IP 地址 / 快捷开关 / SIM 卡 / 网络模式 /
 *                  无线 ADB / Root / 关于本机 / 证书 / 软件更新 / 系统信息
 *   2. WiFi 设置 —— 热点开关、WiFi 模式切换（热点 / WiFi 客户端）、扫描连接、USB 共享
 *   3. 网页投屏  —— 返回 / 主页 / 后台键 + 右键菜单 + 禁拖拽 + 点击控制（手机兼容）
 *   4. 应用管理  —— 已安装应用网格，点击启动
 *   5. 短信转发  —— 发送短信、转发渠道配置、短信记录
 * 页面样式与脚本位于 assets/web/style.css 与 assets/web/app.js。
 */
public class HttpServer implements Runnable {

    private static final String TAG = "HttpServer";

    /** 实际监听端口，供 UI 与网页展示使用 */
    public static volatile int currentPort = 8080;

    private final Context context;
    private final int preferredPort;
    private ServerSocket serverSocket;
    private volatile boolean running = false;
    private Thread thread;

    public HttpServer(Context context, int preferredPort) {
        this.context = context.getApplicationContext();
        this.preferredPort = preferredPort;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        thread = new Thread(this, "HttpServer");
        thread.start();
    }

    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
        serverSocket = null;
    }

    @Override
    public void run() {
        // 首选端口被占用时自动向后尝试
        for (int port = preferredPort; port < preferredPort + 20 && running; port++) {
            try {
                serverSocket = new ServerSocket();
                serverSocket.setReuseAddress(true);
                serverSocket.bind(new InetSocketAddress("0.0.0.0", port));
                currentPort = port;
                break;
            } catch (IOException e) {
                serverSocket = null;
            }
        }
        if (serverSocket == null) {
            Log.e(TAG, "无法绑定端口，Web 服务启动失败");
            return;
        }
        Log.i(TAG, "Web 服务已启动，端口 " + currentPort);
        while (running) {
            try {
                final Socket socket = serverSocket.accept();
                // 每个连接单独线程处理，避免截图等耗时操作阻塞其它请求
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        handleClient(socket);
                    }
                }, "HttpClient").start();
            } catch (IOException e) {
                if (running) Log.e(TAG, "接受连接失败", e);
            }
        }
    }

    private void handleClient(Socket socket) {
        try {
            socket.setSoTimeout(15000);
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), "UTF-8"));
            String requestLine = reader.readLine();
            if (requestLine == null) {
                socket.close();
                return;
            }
            String[] parts = requestLine.split(" ");
            String path = parts.length > 1 ? parts[1] : "/";

            String query = "";
            int qIdx = path.indexOf('?');
            if (qIdx >= 0) {
                query = path.substring(qIdx + 1);
                path = path.substring(0, qIdx);
            }

            // 消费请求头
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
            }

            byte[] body;
            String contentType = "text/html; charset=utf-8";

            if ("/launch".equals(path)) {
                String pkg = getParam(query, "pkg");
                body = launchApp(pkg).getBytes("UTF-8");
                contentType = "text/plain; charset=utf-8";
            } else if ("/app-icon".equals(path)) {
                // 应用图标：按包名从 PackageManager 读取真实图标，转 PNG 返回
                byte[] png = appIconPng(getParam(query, "pkg"));
                body = png != null ? png : new byte[0];
                contentType = "image/png";
            } else if ("/info".equals(path)) {
                body = buildInfoJson().getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/wifi/state".equals(path)) {
                body = wifiStateJson().getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/wifi/toggle".equals(path)) {
                boolean now = ControlUtils.isWifiEnabled(context);
                ControlUtils.setWifiEnabled(context, !now);
                body = wifiStateJson().getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/wifi/scan".equals(path)) {
                body = wifiScanJson().getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/wifi/saved".equals(path)) {
                body = wifiSavedJson().getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/wifi/connect".equals(path)) {
                String ssid = getParam(query, "ssid");
                String sec = getParam(query, "sec");
                String pwd = getParam(query, "pwd");
                String msg = ControlUtils.connectWifi(context, ssid, pwd, sec);
                body = ("{\"msg\":\"" + escapeJson(msg) + "\"}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/data/state".equals(path)) {
                body = ("{\"enabled\":" + ControlUtils.isMobileDataEnabled(context) + "}")
                        .getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/data/toggle".equals(path)) {
                boolean now = ControlUtils.isMobileDataEnabled(context);
                ControlUtils.setMobileDataEnabled(context, !now);
                body = ("{\"enabled\":" + ControlUtils.isMobileDataEnabled(context) + "}")
                        .getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/data/auto".equals(path)) {
                String on = getParam(query, "on");
                if (on != null) {
                    boolean want = "true".equals(on) || "1".equals(on);
                    setDataAuto(want);
                }
                body = ("{\"auto\":" + dataAuto() + "}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/root/check".equals(path)) {
                ControlUtils.resetRootCache();
                boolean root = ControlUtils.isRootAvailable();
                body = ("{\"root\":" + root + "}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/screen".equals(path)) {
                byte[] png = ScreenCastManager.capture(context);
                if (png == null) {
                    body = "{\"error\":\"截图失败，请确认已授予 root 权限\"}".getBytes("UTF-8");
                    contentType = "application/json; charset=utf-8";
                } else {
                    body = png;
                    contentType = "image/png";
                }
            } else if ("/screen/config".equals(path)) {
                body = ScreenCastManager.configJson(context).getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/screen/config/save".equals(path)) {
                String d = getParam(query, "display");
                String r = getParam(query, "rotation");
                String b = getParam(query, "background");
                try {
                    if (d != null) ScreenCastManager.setDisplay(context, Integer.parseInt(d));
                } catch (Exception ignored) {
                }
                try {
                    if (r != null) ScreenCastManager.setRotation(context, Integer.parseInt(r));
                } catch (Exception ignored) {
                }
                if (b != null) {
                    ScreenCastManager.setBackgroundEnabled(context, "1".equals(b) || "true".equals(b));
                }
                body = ScreenCastManager.configJson(context).getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/tap".equals(path)) {
                String x = getParam(query, "x");
                String y = getParam(query, "y");
                String msg;
                try {
                    msg = ScreenCastManager.tap(Integer.parseInt(x), Integer.parseInt(y));
                } catch (Exception e) {
                    msg = "坐标无效";
                }
                body = ("{\"msg\":\"" + escapeJson(msg) + "\"}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/device".equals(path)) {
                body = deviceInfoJson().getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/wifi/ap/state".equals(path)) {
                body = ("{\"enabled\":" + ControlUtils.isWifiApEnabled(context) + "}")
                        .getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/wifi/ap/toggle".equals(path)) {
                boolean now = ControlUtils.isWifiApEnabled(context);
                boolean ok = ControlUtils.setWifiApEnabled(context, !now);
                body = ("{\"enabled\":" + ControlUtils.isWifiApEnabled(context)
                        + ",\"ok\":" + ok + "}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/wifi/mode".equals(path)) {
                String mode = getParam(query, "mode");
                String msg = ControlUtils.setWifiMode(context, mode);
                body = ("{\"msg\":\"" + escapeJson(msg) + "\"}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/wifi/autoconnect".equals(path)) {
                body = WifiAutoConnectManager.configJson(context).getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/wifi/autoconnect/save".equals(path)) {
                String enabled = getParam(query, "enabled");
                String ssid = getParam(query, "ssid");
                String pwd = getParam(query, "pwd");
                String sec = getParam(query, "sec");
                if (enabled != null) {
                    WifiAutoConnectManager.setEnabled(context, "1".equals(enabled) || "true".equals(enabled));
                }
                if (ssid != null) WifiAutoConnectManager.setSsid(context, ssid);
                if (pwd != null) WifiAutoConnectManager.setPwd(context, pwd);
                if (sec != null) WifiAutoConnectManager.setSec(context, sec);
                body = WifiAutoConnectManager.configJson(context).getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/wifi/autoconnect/connect".equals(path)) {
                // 手动立即触发一次连接（后台线程执行，避免阻塞 HTTP）
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        WifiAutoConnectManager.autoConnect(context);
                    }
                }, "ManualAutoConnect").start();
                body = ("{\"msg\":\"已提交连接\"}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/key".equals(path)) {
                String code = getParam(query, "code");
                String msg;
                try {
                    msg = ControlUtils.sendKey(Integer.parseInt(code));
                } catch (Exception e) {
                    msg = "按键码无效";
                }
                body = ("{\"msg\":\"" + escapeJson(msg) + "\"}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/magisk".equals(path)) {
                String v = ControlUtils.getMagiskVersion();
                boolean installed = v != null || ControlUtils.isMagiskInstalled();
                body = ("{\"installed\":" + installed
                        + ",\"version\":\"" + escapeJson(v == null ? "" : v) + "\"}")
                        .getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/screen/stayon".equals(path)) {
                String on = getParam(query, "on");
                boolean want = "true".equals(on) || "1".equals(on);
                boolean ok = ControlUtils.setScreenAlwaysOn(want);
                body = ("{\"ok\":" + ok
                        + ",\"alwaysOn\":" + ControlUtils.isScreenAlwaysOn() + "}")
                        .getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/sim/current".equals(path)) {
                body = ("{\"slot\":" + SimCardUtils.getCurrentSimSlot(context)
                        + ",\"state\":\"" + escapeJson(SimCardUtils.getSimStateLabel(context)) + "\"}")
                        .getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/sim/switch".equals(path)) {
                String slot = getParam(query, "slot");
                String msg;
                try {
                    int s = Integer.parseInt(slot);
                    boolean ok = SimCardUtils.switchSimSlot(context, s);
                    msg = ok ? "已发送切卡指令，请耐心等待" : "切卡失败";
                } catch (Exception e) {
                    msg = "卡槽参数无效";
                }
                body = ("{\"msg\":\"" + escapeJson(msg) + "\"}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/airplane/state".equals(path)) {
                body = ("{\"on\":" + ControlUtils.isAirplaneModeOn(context)
                        + ",\"accessibilityEnabled\":" + ControlUtils.isAccessibilityServiceEnabled(context)
                        + ",\"autoClose\":" + autoCloseAirplane()
                        + "," + autoCloseInfoJson()
                        + "}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/airplane/toggle".equals(path)) {
                boolean cur = ControlUtils.isAirplaneModeOn(context);
                boolean ok = ControlUtils.setAirplaneMode(context, !cur);
                body = ("{\"on\":" + ControlUtils.isAirplaneModeOn(context)
                        + ",\"ok\":" + ok
                        + ",\"msg\":\"" + escapeJson(ok ? "已发送指令" : "切换失败（需要 root）") + "\"}")
                        .getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/airplane/autoclose".equals(path)) {
                String on = getParam(query, "on");
                boolean want = "true".equals(on) || "1".equals(on);
                setAutoCloseAirplane(want);
                body = ("{\"autoClose\":" + autoCloseAirplane()
                        + "," + autoCloseInfoJson() + "}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/adb/state".equals(path)) {
                body = adbStateJson().getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/adb/toggle".equals(path)) {
                boolean now = ControlUtils.isWirelessAdbEnabled();
                boolean ok = ControlUtils.setWirelessAdb(!now);
                body = ("{\"enabled\":" + ControlUtils.isWirelessAdbEnabled()
                        + ",\"ok\":" + ok
                        + ",\"ips\":[" + ipListJson() + "]}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/adb/auto".equals(path)) {
                String on = getParam(query, "on");
                if (on != null) {
                    boolean want = "true".equals(on) || "1".equals(on);
                    setAdbAuto(want);
                }
                body = ("{\"auto\":" + adbAuto() + "}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/sim/auto".equals(path)) {
                String on = getParam(query, "on");
                if (on != null) {
                    boolean want = "true".equals(on) || "1".equals(on);
                    setSimAuto(want);
                }
                body = ("{\"auto\":" + simAuto() + "}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/usb/state".equals(path)) {
                body = usbStateJson().getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/usb/toggle".equals(path)) {
                // 立即开启 USB 网络共享（后台线程，避免阻塞 HTTP）
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        UsbTetherManager.ensure(context);
                    }
                }, "UsbToggle").start();
                body = ("{\"msg\":\"已提交开启 USB 网络共享\"}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/usb/auto".equals(path)) {
                String on = getParam(query, "on");
                if (on != null) {
                    boolean want = "true".equals(on) || "1".equals(on);
                    setUsbAuto(want);
                }
                body = ("{\"auto\":" + usbAuto() + "}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/netmode/state".equals(path)) {
                int cur = NetworkModeManager.getCurrentMode(context);
                String label = NetworkModeManager.getCurrentModeLabel(context);
                StringBuilder modes = new StringBuilder();
                for (int i = 0; i < NetworkModeManager.MODES.length; i++) {
                    if (i > 0) modes.append(",");
                    NetworkModeManager.NetMode m = NetworkModeManager.MODES[i];
                    modes.append("{\"key\":\"").append(m.key).append("\",\"label\":\"")
                            .append(escapeJson(m.label)).append("\",\"value\":").append(m.value)
                            .append(",\"active\":").append(m.value == cur).append("}");
                }
                body = ("{\"current\":" + cur + ",\"label\":\"" + escapeJson(label)
                        + "\",\"modes\":[" + modes + "]}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/netmode/set".equals(path)) {
                String key = getParam(query, "key");
                boolean ok = NetworkModeManager.setModeByKey(context, key);
                body = ("{\"ok\":" + ok + ",\"label\":\"" + escapeJson(NetworkModeManager.getCurrentModeLabel(context))
                        + "\",\"msg\":\"" + (ok
                                ? (DeviceProfile.isJz09(context)
                                        ? "已写入系统设置（需 SIM 注册/原厂后台生效）"
                                        : "已生效")
                                : "切换失败，请确认已插卡并稍后重试")
                        + "\"}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/cert/state".equals(path)) {
                // 打开「关于本网页」时顺带按周期检查一次是否该自动更新（非阻塞）
                CertificateManager.maybeAutoUpdate(context);
                body = CertificateManager.getStateJson(context).getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/cert/mode".equals(path)) {
                String value = getParam(query, "value");
                boolean ok = CertificateManager.setMode(context, value);
                String msg;
                if (!ok) {
                    msg = "无效的更新周期";
                } else if (CertificateManager.MODE_ONCE.equals(value)) {
                    boolean started = CertificateManager.startUpdate(context);
                    msg = started ? "已切为「一次更新」，正在更新一次…" : "更新正在进行中";
                } else {
                    msg = "已保存：" + CertificateManager.modeLabel(value);
                }
                body = ("{\"ok\":" + ok + ",\"msg\":\"" + escapeJson(msg) + "\"}")
                        .getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/cert/update".equals(path)) {
                // 手动立即更新一次，不改变当前更新周期
                boolean started = CertificateManager.startUpdate(context);
                body = ("{\"ok\":" + started + ",\"msg\":\""
                        + (started ? "已开始更新一次" : "更新正在进行中") + "\"}")
                        .getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/update/state".equals(path)) {
                body = UpdateManager.stateJson(context).getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/update/check".equals(path)) {
                // 阻塞数秒（按更新源顺序尝试 API / releases/latest），每连接独立线程处理
                UpdateManager.Info info = UpdateManager.check(context);
                body = info.toJson().getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/update/install".equals(path)) {
                boolean started = UpdateManager.startInstall(context);
                String msg = started
                        ? "已开始下载更新，请保持页面打开…"
                        : "更新任务正在进行中，请稍候";
                body = ("{\"ok\":" + started + ",\"msg\":\"" + escapeJson(msg) + "\"}")
                        .getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/update/mirror".equals(path)) {
                String id = getParam(query, "id");
                boolean ok = UpdateManager.setMirror(context, id);
                body = ("{\"ok\":" + ok + ",\"mirror\":\"" + escapeJson(UpdateManager.getMirrorId(context))
                        + "\",\"mirrorLabel\":\"" + escapeJson(UpdateManager.getMirrorLabel(context)) + "\"}")
                        .getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/update/custom".equals(path)) {
                String prefix = getParam(query, "prefix");
                boolean ok = UpdateManager.setCustomPrefix(context, prefix);
                body = ("{\"ok\":" + ok + ",\"customPrefix\":\""
                        + escapeJson(UpdateManager.getCustomPrefix(context)) + "\",\"msg\":\""
                        + escapeJson(ok ? "已保存自定义镜像" : "镜像地址无效，需为 http:// 或 https:// 开头的地址") + "\"}")
                        .getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/sms/list".equals(path)) {
                body = SmsForwarder.recordsJson().getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/sms/delete".equals(path)) {
                int days = 0;
                try {
                    days = Integer.parseInt(getParam(query, "days"));
                } catch (Exception ignored) {
                }
                if (days != 1 && days != 3 && days != 7 && days != 15 && days != 30) {
                    body = ("{\"ok\":false,\"msg\":\"仅支持删除 1/3/7/15/30 天前的记录\"}").getBytes("UTF-8");
                } else {
                    int removed = SmsForwarder.deleteRecordsOlderThan(days);
                    int remain = SmsForwarder.recordCount();
                    String msg = removed > 0
                            ? ("已删除 " + days + " 天前的 " + removed + " 条短信，剩余 " + remain + " 条")
                            : (days + " 天前没有需要删除的短信");
                    body = ("{\"ok\":true,\"deleted\":" + removed + ",\"remain\":" + remain
                            + ",\"msg\":\"" + escapeJson(msg) + "\"}").getBytes("UTF-8");
                }
                contentType = "application/json; charset=utf-8";
            } else if ("/sms/config".equals(path)) {
                body = ("{\"enabled\":" + SmsForwarder.isEnabled(context)
                        + ",\"channel\":\"" + escapeJson(SmsForwarder.getChannel(context)) + "\""
                        + ",\"barkKey\":\"" + escapeJson(SmsForwarder.getConfig(context, "bark_key")) + "\""
                        + ",\"barkServer\":\"" + escapeJson(SmsForwarder.getConfig(context, "bark_server")) + "\""
                        + ",\"webhookUrl\":\"" + escapeJson(SmsForwarder.getConfig(context, "webhook_url")) + "\""
                        + ",\"dingtalkToken\":\"" + escapeJson(SmsForwarder.getConfig(context, "dingtalk_token")) + "\""
                        + ",\"dingtalkSecret\":\"" + escapeJson(SmsForwarder.getConfig(context, "dingtalk_secret")) + "\""
                        + ",\"wecomKey\":\"" + escapeJson(SmsForwarder.getConfig(context, "wecom_key")) + "\""
                        + ",\"emailHost\":\"" + escapeJson(SmsForwarder.getConfig(context, "email_host")) + "\""
                        + ",\"emailPort\":\"" + escapeJson(SmsForwarder.getConfig(context, "email_port")) + "\""
                        + ",\"emailUser\":\"" + escapeJson(SmsForwarder.getConfig(context, "email_user")) + "\""
                        + ",\"emailPass\":\"" + escapeJson(SmsForwarder.getConfig(context, "email_pass")) + "\""
                        + ",\"emailTo\":\"" + escapeJson(SmsForwarder.getConfig(context, "email_to")) + "\""
                        + ",\"smsPhone\":\"" + escapeJson(SmsForwarder.getConfig(context, "sms_phone")) + "\""
                        + ",\"serverchanKey\":\"" + escapeJson(SmsForwarder.getConfig(context, "serverchan_key")) + "\""
                        + ",\"telegramToken\":\"" + escapeJson(SmsForwarder.getConfig(context, "telegram_token")) + "\""
                        + ",\"telegramChatid\":\"" + escapeJson(SmsForwarder.getConfig(context, "telegram_chatid")) + "\""
                        + ",\"hideLocal\":" + SmsForwarder.hideLocal(context)
                        + ",\"maskSender\":" + SmsForwarder.maskSender(context)
                        + ",\"localNumber\":\"" + escapeJson(SmsForwarder.getConfig(context, "local_number")) + "\""
                        + "}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/sms/save".equals(path)) {
                java.util.HashMap<String, String> m = new java.util.HashMap<>();
                putCfg(m, query, "channel", "channel");
                putCfg(m, query, "barkKey", "bark_key");
                putCfg(m, query, "barkServer", "bark_server");
                putCfg(m, query, "webhookUrl", "webhook_url");
                putCfg(m, query, "dingtalkToken", "dingtalk_token");
                putCfg(m, query, "dingtalkSecret", "dingtalk_secret");
                putCfg(m, query, "wecomKey", "wecom_key");
                putCfg(m, query, "emailHost", "email_host");
                putCfg(m, query, "emailPort", "email_port");
                putCfg(m, query, "emailUser", "email_user");
                putCfg(m, query, "emailPass", "email_pass");
                putCfg(m, query, "emailTo", "email_to");
                putCfg(m, query, "smsPhone", "sms_phone");
                putCfg(m, query, "serverchanKey", "serverchan_key");
                putCfg(m, query, "telegramToken", "telegram_token");
                putCfg(m, query, "telegramChatid", "telegram_chatid");
                putCfg(m, query, "localNumber", "local_number");
                String hide = getParam(query, "hideLocal");
                if (hide != null) m.put("hide_local_number", ("true".equals(hide) || "1".equals(hide)) ? "true" : "false");
                String mask = getParam(query, "maskSender");
                if (mask != null) m.put("mask_sender", ("true".equals(mask) || "1".equals(mask)) ? "true" : "false");
                SmsForwarder.saveConfig(context, m);
                body = ("{\"ok\":true}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/sms/toggle".equals(path)) {
                String on = getParam(query, "on");
                boolean want = "true".equals(on) || "1".equals(on);
                SmsForwarder.setEnabled(context, want);
                body = ("{\"enabled\":" + SmsForwarder.isEnabled(context) + "}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/sms/test".equals(path)) {
                boolean ok = SmsForwarder.push(context, "TEST", "短信转发测试消息", System.currentTimeMillis());
                String msg = ok ? "测试推送已发送" : "推送失败，请检查当前渠道配置";
                if (!ok) {
                    String detail = SmsForwarder.getMailError();
                    if (detail != null && detail.length() > 0) msg = "推送失败：" + detail;
                }
                body = ("{\"ok\":" + ok + ",\"msg\":\"" + escapeJson(msg) + "\"}")
                        .getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/sms/send".equals(path)) {
                String phone = getParam(query, "phone");
                String text = getParam(query, "text");
                boolean ok = SmsForwarder.sendSms(context, phone, text);
                body = ("{\"ok\":" + ok + ",\"msg\":\""
                        + escapeJson(ok ? "短信已发送" : "发送失败（请检查号码或短信权限）") + "\"}")
                        .getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/sms/hidelocal".equals(path)) {
                String on = getParam(query, "on");
                boolean want = "true".equals(on) || "1".equals(on);
                SmsForwarder.setHideLocal(context, want);
                body = ("{\"hideLocal\":" + SmsForwarder.hideLocal(context) + "}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/sms/masksender".equals(path)) {
                String on = getParam(query, "on");
                boolean want = "true".equals(on) || "1".equals(on);
                SmsForwarder.setMaskSender(context, want);
                body = ("{\"maskSender\":" + SmsForwarder.maskSender(context) + "}").getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/system/metrics".equals(path)) {
                body = systemMetricsJson().getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/system/reboot".equals(path)) {
                body = powerActionJson(true).getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else if ("/system/poweroff".equals(path)) {
                body = powerActionJson(false).getBytes("UTF-8");
                contentType = "application/json; charset=utf-8";
            } else {
                body = buildHtml().getBytes("UTF-8");
            }

            OutputStream out = socket.getOutputStream();
            String header = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: " + contentType + "\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Connection: close\r\n"
                    + "Cache-Control: no-cache\r\n"
                    + "Access-Control-Allow-Origin: *\r\n"
                    + "\r\n";
            out.write(header.getBytes("UTF-8"));
            out.write(body);
            out.flush();
            socket.close();
        } catch (Exception e) {
            Log.e(TAG, "处理请求失败", e);
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** 启动应用；桌面在前台时经由 Activity 启动（前台启动不受后台限制） */
    private String launchApp(String pkg) {
        if (pkg == null || pkg.trim().isEmpty()) {
            return "错误：未指定应用包名";
        }
        pkg = pkg.trim();
        MainActivity act = MainActivity.instance;
        if (act != null && MainActivity.foreground) {
            act.launchPackage(pkg);
            return "已启动 " + pkg;
        }
        try {
            Intent launch = context.getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch == null) {
                return "错误：未找到应用 " + pkg;
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(launch);
            return "已启动 " + pkg;
        } catch (Exception e) {
            return "启动失败：" + e.getMessage();
        }
    }

    private List<ResolveInfo> getLaunchableApps() {
        Intent main = new Intent(Intent.ACTION_MAIN, null);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        final PackageManager pm = context.getPackageManager();
        List<ResolveInfo> list = pm.queryIntentActivities(main, 0);
        Collections.sort(list, new Comparator<ResolveInfo>() {
            @Override
            public int compare(ResolveInfo a, ResolveInfo b) {
                String la = a.loadLabel(pm).toString().toLowerCase();
                String lb = b.loadLabel(pm).toString().toLowerCase();
                return la.compareTo(lb);
            }
        });
        return list;
    }

    /** 读取应用真实图标并转成 PNG（96x96）；读取失败返回 null。 */
    private byte[] appIconPng(String pkg) {
        if (pkg == null || pkg.trim().isEmpty()) return null;
        try {
            PackageManager pm = context.getPackageManager();
            android.graphics.drawable.Drawable d = pm.getApplicationIcon(pkg.trim());
            if (d == null) return null;
            int size = 96;
            android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                    size, size, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas cv = new android.graphics.Canvas(bmp);
            d.setBounds(0, 0, size, size);
            d.draw(cv);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bos);
            bmp.recycle();
            return bos.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private String encodePkg(String pkg) {
        try {
            return java.net.URLEncoder.encode(pkg, "UTF-8");
        } catch (Exception e) {
            return pkg;
        }
    }

    private String wifiStateJson() {
        boolean on = ControlUtils.isWifiEnabled(context);
        return "{\"enabled\":" + on + ",\"ssid\":\"" + escapeJson(NetworkUtils.getWifiSsid(context)) + "\"}";
    }

    private String wifiScanJson() {
        List<ControlUtils.WifiEntry> list = ControlUtils.scanWifi(context);
        List<ControlUtils.WifiEntry> saved = ControlUtils.getSavedWifi(context);
        java.util.Set<String> savedSet = new java.util.HashSet<>();
        for (ControlUtils.WifiEntry s : saved) savedSet.add(s.ssid);
        StringBuilder sb = new StringBuilder();
        sb.append("{\"networks\":[");
        for (int i = 0; i < list.size(); i++) {
            ControlUtils.WifiEntry e = list.get(i);
            if (i > 0) sb.append(",");
            sb.append("{\"ssid\":\"").append(escapeJson(e.ssid)).append("\",")
                    .append("\"level\":").append(e.level).append(",")
                    .append("\"sec\":\"").append(e.security).append("\",")
                    .append("\"saved\":").append(savedSet.contains(e.ssid)).append("}");
        }
        sb.append("],\"saved\":[");
        for (int i = 0; i < saved.size(); i++) {
            ControlUtils.WifiEntry s = saved.get(i);
            if (i > 0) sb.append(",");
            sb.append("{\"ssid\":\"").append(escapeJson(s.ssid)).append("\",")
                    .append("\"sec\":\"").append(s.security).append("\"}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private String wifiSavedJson() {
        List<ControlUtils.WifiEntry> saved = ControlUtils.getSavedWifi(context);
        StringBuilder sb = new StringBuilder();
        sb.append("{\"saved\":[");
        for (int i = 0; i < saved.size(); i++) {
            ControlUtils.WifiEntry s = saved.get(i);
            if (i > 0) sb.append(",");
            sb.append("{\"ssid\":\"").append(escapeJson(s.ssid)).append("\",")
                    .append("\"sec\":\"").append(s.security).append("\"}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private String deviceInfoJson() {
        int dbm = DeviceInfoUtils.getMobileSignalDbm(context);
        StringBuilder sb = new StringBuilder();
        sb.append("{");
        sb.append("\"signalDbm\":").append(dbm == DeviceInfoUtils.NO_SIGNAL ? "null" : dbm).append(",");
        sb.append("\"signalLevel\":").append(DeviceInfoUtils.signalLevel(dbm)).append(",");
        sb.append("\"imei\":\"").append(escapeJson(DeviceInfoUtils.getImei(context))).append("\",");
        sb.append("\"ssid\":\"").append(escapeJson(NetworkUtils.getWifiSsid(context))).append("\",");
        sb.append("\"mac\":\"").append(escapeJson(DeviceInfoUtils.getMacAddress())).append("\",");
        sb.append("\"operator\":\"").append(escapeJson(DeviceInfoUtils.getSimOperator(context))).append("\",");
        sb.append("\"networkType\":\"").append(escapeJson(DeviceInfoUtils.getNetworkTypeName(context))).append("\",");
        sb.append("\"wifiEnabled\":").append(ControlUtils.isWifiEnabled(context)).append(",");
        sb.append("\"wifiApEnabled\":").append(ControlUtils.isWifiApEnabled(context)).append(",");
        sb.append("\"dataEnabled\":").append(ControlUtils.isMobileDataEnabled(context)).append(",");
        sb.append("\"dataAuto\":").append(dataAuto()).append(",");
        sb.append("\"root\":").append(ControlUtils.isRootAvailable()).append(",");
        sb.append("\"magisk\":\"").append(escapeJson(magiskLabel())).append("\",");
        sb.append("\"screenAlwaysOn\":").append(ControlUtils.isScreenAlwaysOn()).append(",");
        sb.append("\"simSlot\":").append(SimCardUtils.getCurrentSimSlot(context)).append(",");
        sb.append("\"airplaneMode\":").append(ControlUtils.isAirplaneModeOn(context)).append(",");
        sb.append("\"accessibilityEnabled\":").append(ControlUtils.isAccessibilityServiceEnabled(context)).append(",");
        sb.append("\"autoCloseAirplane\":").append(autoCloseAirplane()).append(",");
        sb.append(autoCloseInfoJson()).append(",");
        sb.append("\"baseband\":\"").append(escapeJson(DeviceInfoUtils.getBasebandVersion())).append("\",");
        sb.append("\"hardware\":\"").append(escapeJson(DeviceInfoUtils.getHardware())).append("\",");
        sb.append("\"kernel\":\"").append(escapeJson(DeviceInfoUtils.getKernelVersion())).append("\",");
        sb.append("\"manufacturer\":\"").append(escapeJson(Build.MANUFACTURER)).append("\",");
        sb.append("\"model\":\"").append(escapeJson(Build.MODEL)).append("\",");
        sb.append("\"android\":\"").append(escapeJson(Build.VERSION.RELEASE)).append("\",");
        DeviceInfoUtils.VolteInfo vi = DeviceInfoUtils.getVolteInfo(context);
        sb.append("\"volte\":\"").append(escapeJson(vi.status)).append("\",");
        sb.append("\"volteDetail\":\"").append(escapeJson(vi.detail)).append("\"");
        sb.append("}");
        return sb.toString();
    }

    /**
     * 是否开启「自动关闭飞行模式」。
     * 默认值由 APK 本体识别设备后决定：纸盒类（纸盒 410 / JZ09）开启，其它设备关闭；
     * 用户在网页端手动切换后以用户设置为准。
     */
    private boolean autoCloseAirplane() {
        return AirplaneModeReceiver.isAutoCloseEnabled(context);
    }

    private void setAutoCloseAirplane(boolean on) {
        AirplaneModeReceiver.setAutoCloseEnabled(context, on);
    }

    /** 自动关闭开关的设备识别信息（供网页端说明默认值来源）。 */
    private String autoCloseInfoJson() {
        return "\"deviceType\":\"" + escapeJson(DeviceProfile.type(context)) + "\""
                + ",\"deviceLabel\":\"" + escapeJson(DeviceProfile.label(context)) + "\""
                + ",\"autoCloseDefault\":" + DeviceProfile.defaultAutoCloseAirplane(context)
                + ",\"autoCloseUserSet\":" + AirplaneModeReceiver.isUserSet(context);
    }

    /** 无线 ADB 状态 JSON：是否开启 + 端口是否监听 + 是否开机自动 + 实际端口 + 设备 IP 列表。 */
    private String adbStateJson() {
        boolean enabled = ControlUtils.isWirelessAdbEnabled();
        boolean listening = ControlUtils.isAdbPortListening();
        String port = ControlUtils.getWirelessAdbPort();
        if (port == null) port = "5555";
        return "{\"enabled\":" + enabled
                + ",\"listening\":" + listening
                + ",\"auto\":" + adbAuto()
                + ",\"port\":" + port
                + ",\"ips\":[" + ipListJson() + "]}";
    }

    /** 设备 IPv4 地址列表（JSON 数组元素，不含方括号）。 */
    private String ipListJson() {
        List<String> ips = NetworkUtils.getIpv4Addresses();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ips.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append("\"").append(ips.get(i)).append("\"");
        }
        return sb.toString();
    }

    private boolean adbAuto() {
        return context.getSharedPreferences(BootTasks.PREFS, Context.MODE_PRIVATE)
                .getBoolean(BootTasks.KEY_AUTO_WIRELESS_ADB, true);
    }

    private void setAdbAuto(boolean on) {
        context.getSharedPreferences(BootTasks.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(BootTasks.KEY_AUTO_WIRELESS_ADB, on).apply();
    }

    private boolean simAuto() {
        return context.getSharedPreferences(BootTasks.PREFS, Context.MODE_PRIVATE)
                .getBoolean(BootTasks.KEY_AUTO_SWITCH_EXTERNAL_SIM, true);
    }

    private void setSimAuto(boolean on) {
        context.getSharedPreferences(BootTasks.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(BootTasks.KEY_AUTO_SWITCH_EXTERNAL_SIM, on).apply();
    }

    private boolean usbAuto() {
        return context.getSharedPreferences(BootTasks.PREFS, Context.MODE_PRIVATE)
                .getBoolean(BootTasks.KEY_AUTO_USB_TETHER, true);
    }

    private void setUsbAuto(boolean on) {
        context.getSharedPreferences(BootTasks.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(BootTasks.KEY_AUTO_USB_TETHER, on).apply();
    }

    private boolean dataAuto() {
        return context.getSharedPreferences(BootTasks.PREFS, Context.MODE_PRIVATE)
                .getBoolean(BootTasks.KEY_AUTO_CLOSE_MOBILE_DATA, true);
    }

    private void setDataAuto(boolean on) {
        context.getSharedPreferences(BootTasks.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(BootTasks.KEY_AUTO_CLOSE_MOBILE_DATA, on).apply();
    }

    /** USB 网络共享状态 JSON（enabled=电脑是否已通过 USB 连上，auto=开机自动开启开关）。 */
    private String usbStateJson() {
        return "{\"enabled\":" + NetworkUtils.hasUsbNetwork()
                + ",\"auto\":" + usbAuto() + "}";
    }

    /** Magisk 状态文案：未安装 / 版本号 */
    private String magiskLabel() {
        String v = ControlUtils.getMagiskVersion();
        if (v != null && !v.trim().isEmpty()) return v.trim();
        return ControlUtils.isMagiskInstalled() ? "已安装" : "未安装";
    }

    private String buildInfoJson() {
        StringBuilder sb = new StringBuilder();
        sb.append("{");
        sb.append("\"model\":\"").append(escapeJson(Build.MODEL)).append("\",");
        sb.append("\"manufacturer\":\"").append(escapeJson(Build.MANUFACTURER)).append("\",");
        sb.append("\"android\":\"").append(escapeJson(Build.VERSION.RELEASE)).append("\",");
        sb.append("\"api\":").append(Build.VERSION.SDK_INT).append(",");
        sb.append("\"wifi\":\"").append(escapeJson(NetworkUtils.getWifiSsid(context))).append("\",");
        sb.append("\"port\":").append(currentPort).append(",");
        sb.append("\"ips\":[");
        List<String> ips = NetworkUtils.getIpv4Addresses();
        for (int i = 0; i < ips.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append("\"").append(ips.get(i)).append("\"");
        }
        sb.append("]}");
        return sb.toString();
    }

    private String buildHtml() {
        // 设备类别由 APK 本体识别（纸盒 410 / JZ09 / 其它），网页端按机型展示
        final String devLabel = DeviceProfile.label(context);
        final String selfPkg = context.getPackageName();
        StringBuilder cards = new StringBuilder();
        List<ResolveInfo> list = getLaunchableApps();
        int count = 0;
        for (ResolveInfo ri : list) {
            if (ri == null || ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (pkg == null || pkg.equals(selfPkg)) continue;
            String label = ri.loadLabel(context.getPackageManager()).toString();
            String initial = label.isEmpty() ? "?" : label.substring(0, 1).toUpperCase();
            cards.append("<div class=\"app\" onclick=\"launch('")
                    .append(escapeHtml(pkg)).append("')\">");
            cards.append("<div class=\"avatar\"><span>").append(escapeHtml(initial)).append("</span>")
                    .append("<img loading=\"lazy\" alt=\"\" src=\"/app-icon?pkg=").append(encodePkg(pkg))
                    .append("\" onerror=\"this.parentNode.removeChild(this)\"></div>");
            cards.append("<div class=\"name\" title=\"").append(escapeHtml(label)).append("\">")
                    .append(escapeHtml(label)).append("</div>");
            cards.append("</div>");
            count++;
        }

        // 首页「IP 地址」卡片内容（构建时读取一次当前地址）
        StringBuilder ipRows = new StringBuilder();
        ipRows.append("<div class=\"row\"><b>本机地址</b><span>127.0.0.1:")
                .append(currentPort).append("</span></div>");
        for (String ip : NetworkUtils.getIpv4Addresses()) {
            ipRows.append("<div class=\"row\"><b>局域网</b><span>").append(escapeHtml(ip))
                    .append(":").append(currentPort).append("</span></div>");
        }
        ipRows.append("<div class=\"row\"><b>WiFi</b><span>")
                .append(escapeHtml(NetworkUtils.getWifiSsid(context))).append("</span></div>");
        ipRows.append("<div class=\"row\"><b>网页端口</b><span>").append(currentPort).append("</span></div>");

        String css = readAsset("web/style.css");
        String js = readAsset("web/app.js");

        StringBuilder h = new StringBuilder(40000 + js.length());
        h.append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no\">")
                .append("<title>简易桌面 · 设备后台</title><style>").append(css).append("</style>")
                .append("<script>(function(){try{")
                .append("var t=JSON.parse(localStorage.getItem('sl_theme')||'{}')||{};")
                .append("var d=document.documentElement,dark=!!t.dark;")
                .append("if(dark)d.setAttribute('data-theme','dark');")
                .append("if(t.p){var m=/^#?([0-9a-fA-F]{6})$/.exec(t.p);if(m){")
                .append("var h=m[1],rgb=parseInt(h.substr(0,2),16)+','+parseInt(h.substr(2,2),16)+','+parseInt(h.substr(4,2),16);")
                .append("d.style.setProperty('--p',t.p);d.style.setProperty('--p2',t.p2||t.p);")
                .append("d.style.setProperty('--p-rgb',rgb);")
                .append("d.style.setProperty('--p-soft','rgba('+rgb+','+(dark?.24:.08)+')');")
                .append("d.style.setProperty('--p-soft2','rgba('+rgb+','+(dark?.36:.16)+')');")
                .append("d.style.setProperty('--p-line','rgba('+rgb+','+(dark?.5:.36)+')');")
                .append("d.style.setProperty('--p-glow','rgba('+rgb+','+(dark?.4:.3)+')');}}")
                .append("var bg=localStorage.getItem('sl_theme_bg');")
                .append("if(bg){d.style.setProperty('--user-bg','url(\"'+bg+'\")');d.className+=' bg-image';")
                .append("var mask=(t.mask==null?45:t.mask)/100;")
                .append("d.style.setProperty('--bg-shade','rgba('+(dark?'14,17,24':'244,245,250')+','+mask+')');}")
                .append("}catch(e){}})();</script></head><body>");

        // ---------- 使用声明 ----------
        h.append("<div class=\"notice-mask\" id=\"noticeMask\"><div class=\"notice-card\">")
                .append("<h2>使用声明</h2>")
                .append("<p>本软件以 MIT 许可证开源发布，可免费获取源码、使用、修改与分发；在收费渠道购买前请先确认来源，谨防受骗。</p>")
                .append("<p>继续使用即表示你已阅读并同意以上声明。</p>")
                .append("<button class=\"btn\" onclick=\"agreeNotice()\">同意</button></div></div>");

        // ---------- 侧边栏 ----------
        h.append("<div class=\"layout\"><aside class=\"sidebar\">")
                .append("<div class=\"brand\"><div class=\"logo\">简</div><div class=\"brand-t\">简易桌面<span>设备后台</span></div></div>")
                .append("<nav class=\"nav\">")
                .append("<button class=\"nav-item active\" id=\"tab0\" onclick=\"showTab(0)\">")
                .append("<svg viewBox=\"0 0 24 24\"><path d=\"M3 10.5 12 3l9 7.5\"/><path d=\"M5 9.5V21h14V9.5\"/></svg><span>首页</span></button>")
                .append("<div class=\"sub-jumps\" id=\"subJumps\">")
                .append("<button class=\"pill\" data-sub=\"sub-device\" onclick=\"jumpSec(this,'sub-device')\">设备信息</button>")
                .append("<button class=\"pill\" data-sub=\"sub-switch\" onclick=\"jumpSec(this,'sub-switch')\">快捷开关</button>")
                .append("<button class=\"pill\" data-sub=\"sub-sim\" onclick=\"jumpSec(this,'sub-sim')\">SIM 卡</button>")
                .append("<button class=\"pill\" data-sub=\"sub-net\" onclick=\"jumpSec(this,'sub-net')\">网络模式</button>")
                .append("<button class=\"pill\" data-sub=\"sub-adb\" onclick=\"jumpSec(this,'sub-adb')\">无线 ADB</button>")
                .append("<button class=\"pill\" data-sub=\"sub-root\" onclick=\"jumpSec(this,'sub-root')\">Root 权限</button>")
                .append("<button class=\"pill\" data-sub=\"sub-about\" onclick=\"jumpSec(this,'sub-about')\">关于本机</button>")
                .append("<button class=\"pill\" data-sub=\"sub-cert\" onclick=\"jumpSec(this,'sub-cert')\">网页证书</button>")
                .append("<button class=\"pill\" data-sub=\"sub-update\" onclick=\"jumpSec(this,'sub-update')\">软件更新</button>")
                .append("<button class=\"pill\" data-sub=\"sub-sys\" onclick=\"jumpSec(this,'sub-sys')\">系统信息</button>")
                .append("</div>")
                .append("<button class=\"nav-item\" id=\"tab1\" onclick=\"showTab(1)\">")
                .append("<svg viewBox=\"0 0 24 24\"><path d=\"M2 8.5a15 15 0 0 1 20 0\"/><path d=\"M5 12a10 10 0 0 1 14 0\"/><path d=\"M8.5 15.5a5 5 0 0 1 7 0\"/><path d=\"M12 19h.01\"/></svg><span>WiFi 设置</span></button>")
                .append("<button class=\"nav-item\" id=\"tab2\" onclick=\"showTab(2)\">")
                .append("<svg viewBox=\"0 0 24 24\"><rect x=\"2\" y=\"4\" width=\"20\" height=\"13\" rx=\"2\"/><path d=\"M8 21h8\"/><path d=\"M12 17v4\"/></svg><span>网页投屏</span></button>")
                .append("<button class=\"nav-item\" id=\"tab3\" onclick=\"showTab(3)\">")
                .append("<svg viewBox=\"0 0 24 24\"><rect x=\"3\" y=\"3\" width=\"7\" height=\"7\" rx=\"1.5\"/><rect x=\"14\" y=\"3\" width=\"7\" height=\"7\" rx=\"1.5\"/><rect x=\"3\" y=\"14\" width=\"7\" height=\"7\" rx=\"1.5\"/><rect x=\"14\" y=\"14\" width=\"7\" height=\"7\" rx=\"1.5\"/></svg><span>应用管理</span></button>")
                .append("<button class=\"nav-item\" id=\"tab4\" onclick=\"showTab(4)\">")
                .append("<svg viewBox=\"0 0 24 24\"><path d=\"M21 12a8 8 0 0 1-11.6 7.1L4 21l1.9-5.4A8 8 0 1 1 21 12z\"/></svg><span>短信转发</span></button>")
                .append("</nav>")
                .append("<div class=\"side-foot\"><button class=\"nav-item\" onclick=\"powerAction('reboot')\">")
                .append("<svg viewBox=\"0 0 24 24\"><path d=\"M21 12a9 9 0 1 1-2.6-6.4\"/><path d=\"M21 3v6h-6\"/></svg><span>重启设备</span></button></div>")
                .append("</aside>");

        // ---------- 顶栏 ----------
        h.append("<main class=\"main\"><header class=\"topbar\"><div class=\"t\" id=\"pageTitle\">首页</div>")
                .append("<div class=\"r\"><span class=\"dev-tag\">").append(escapeHtml(devLabel)).append(" · 简易桌面后台</span>")
                .append("<button class=\"theme-btn\" onclick=\"toggleThemePanel(event)\" title=\"主题设置\">")
                .append("<svg viewBox=\"0 0 24 24\"><path d=\"M12 3a9 9 0 1 0 0 18c1.2 0 2-.9 2-2 0-.5-.2-.9-.5-1.3-.3-.4-.5-.8-.5-1.2 0-1.1.9-2 2-2h2.4A4.6 4.6 0 0 0 22 9.9C21.4 5.9 17.1 3 12 3z\"/><circle cx=\"7.5\" cy=\"11\" r=\"1\"/><circle cx=\"10.5\" cy=\"7.5\" r=\"1\"/><circle cx=\"15\" cy=\"7.5\" r=\"1\"/></svg>")
                .append("<span>主题</span></button></div></header>")
                .append(themePanelHtml())
                .append("<div class=\"content\">");

        // ---------- 第一页：首页（概览 + 各子页；侧边栏跳转按钮切换显示） ----------
        h.append("<div id=\"page0\">");

        // 子页：首页概览（仪表盘 + 状态卡）
        h.append("<div class=\"subpage\" id=\"sub-home\">")
                .append("<div class=\"card sec-card dash-card\"><div class=\"card-title\">资源监控")
                .append("<span class=\"sub\" id=\"dashSub\">实时采样</span>")
                .append("<div class=\"act\"><button class=\"link-btn\" onclick=\"refreshDash()\">刷新</button></div></div>")
                .append("<div class=\"gauges\" id=\"gauges\">")
                .append(gaugeHtml("Sig", "信号", "#5b6bfa"))
                .append(gaugeHtml("Cpu", "CPU", "#38bdf8"))
                .append(gaugeHtml("Mem", "运存", "#8b5cf6"))
                .append(gaugeHtml("Store", "储存", "#f59e0b"))
                .append(gaugeHtml("Temp", "温度", "#f97316"))
                .append(gaugeHtml("Bat", "电量", "#22c55e"))
                .append("</div></div>")
                .append("<div class=\"dash-cards\">")
                .append("<div class=\"mini-cards\">")
                .append("<div class=\"card stat-card\"><div class=\"stat-ico ok\">✓</div><div><div class=\"stat-k\">已联网</div>")
                .append("<div class=\"stat-v\" id=\"netStat\">加载中…</div></div></div>")
                .append("<div class=\"card stat-card\"><div class=\"stat-ico blue\">▦</div><div><div class=\"stat-k\">已安装应用</div>")
                .append("<div class=\"stat-v\">共 ").append(count).append(" 个</div></div></div>")
                .append("</div>")
                .append("<div class=\"card\"><div class=\"card-title\">IP 地址（局域网）</div>")
                .append("<div class=\"kv\" id=\"ipCard\">").append(ipRows).append("</div></div>")
                .append("<div class=\"card\"><div class=\"card-title\">网络接口状态</div><div class=\"if-row\">")
                .append("<div class=\"if-chip\"><b>WiFi</b><span id=\"ifWifi\">")
                .append(escapeHtml(NetworkUtils.getWifiSsid(context))).append("</span></div>")
                .append("<div class=\"if-chip\"><b>移动数据</b><span id=\"ifData\">加载中…</span></div>")
                .append("</div></div></div></div>");

        // 子页：设备信息（整行卡片，对应旧版第一页的实时状态网格）
        h.append("<div class=\"subpage\" id=\"sub-device\" style=\"display:none\">")
                .append("<div class=\"card sec-card\" id=\"sec-device\"><div class=\"card-title\">设备信息")
                .append("<div class=\"act\"><button class=\"link-btn\" onclick=\"loadDevice()\">刷新</button></div></div>")
                .append("<div class=\"info-grid\" id=\"deviceInfo\"><div class=\"muted\">加载中…</div></div></div></div>");

        // 子页：快捷开关
        h.append("<div class=\"subpage\" id=\"sub-switch\" style=\"display:none\">")
                .append("<div class=\"card sec-card\" id=\"sec-switch\"><div class=\"card-title\">快捷开关</div>")
                .append("<div class=\"switches\">")
                .append(swRow("wifiSw", "wifiState", "WiFi", "toggleWifi()"))
                .append(swRow("dataSw", "dataState", "移动数据", "toggleData()"))
                .append(swRow("dataAutoSw", "dataAutoState", "开机自动关移动数据", "toggleDataAuto()"))
                .append(swRow("apSw", "apState", "热点", "toggleAp()"))
                .append(swRow("stayonSw", "stayonState", "强制亮屏", "toggleStayOn()"))
                .append(swRow("airplaneSw", "airplaneState", "飞行模式", "toggleAirplane()"))
                .append(swRow("autocloseSw", "autocloseState", "自动关闭飞行模式", "toggleAutoClose()"))
                .append("</div>")
                .append("<div class=\"muted\" style=\"margin-top:10px\">按设备自动设定：纸盒类（纸盒 410 / JZ09）默认开启；")
                .append("其它带原厂后台的设备默认关闭，避免抢飞行模式控制权。可手动切换。</div></div></div>");

        // 子页：SIM 卡
        h.append("<div class=\"subpage\" id=\"sub-sim\" style=\"display:none\">")
                .append("<div class=\"card sec-card\" id=\"sec-sim\"><div class=\"card-title\">SIM 卡（切卡）")
                .append("<div class=\"act\"><button class=\"link-btn\" onclick=\"loadSim()\">刷新</button></div></div>")
                .append("<div class=\"mode-btns\">")
                .append("<button class=\"mode-btn\" id=\"simSlot0\" onclick=\"switchSim(0)\">卡一 · 外置卡<small>SIM 1</small></button>")
                .append("<button class=\"mode-btn\" id=\"simSlot1\" onclick=\"switchSim(1)\">卡二 · 内置卡<small>SIM 2</small></button>")
                .append("</div>")
                .append("<div class=\"muted\" id=\"simState\" style=\"margin-top:10px\">当前卡：加载中…</div>")
                .append("<div class=\"muted\" style=\"margin-top:6px\">")
                .append(DeviceProfile.isJz09(context)
                        ? "JZ09：按原厂机制发送 android.led.sim.switch（slot 1/2），切卡由底层固件执行。"
                        : "按原厂机制发送 ELINK 切卡广播。")
                .append("</div>")
                .append("<div class=\"sw\" style=\"margin-top:10px\"><div><div class=\"k\">开机自动切外置卡</div>")
                .append("<div class=\"v\" id=\"simAutoState\">加载中…</div></div>")
                .append("<button class=\"switch\" id=\"simAutoSw\" onclick=\"toggleSimAuto()\"></button></div></div></div>");

        // 子页：网络模式
        h.append("<div class=\"subpage\" id=\"sub-net\" style=\"display:none\">")
                .append("<div class=\"card sec-card\" id=\"sec-net\"><div class=\"card-title\">网络模式（")
                .append(escapeHtml(devLabel)).append(" · 4G/3G）")
                .append("<div class=\"act\"><button class=\"link-btn\" onclick=\"loadNetMode()\">刷新</button></div></div>")
                .append("<div class=\"mode-btns\" id=\"netmodeBtns\"><div class=\"muted\">加载中…</div></div>")
                .append("<div class=\"muted\" id=\"netmodeState\" style=\"margin-top:8px\">当前模式：加载中…</div>")
                .append("<div class=\"muted\" style=\"margin-top:6px\">")
                .append(DeviceProfile.isJz09(context)
                        ? "JZ09：写入系统设置并读回确认；radio log 未见基带即时下发，实际以 SIM 注册后原厂后台为准。"
                        : "切换后基带会重新搜网（约数秒），设置写入固件、重启后保持。")
                .append("</div></div></div>");

        // 子页：无线 ADB
        h.append("<div class=\"subpage\" id=\"sub-adb\" style=\"display:none\">")
                .append("<div class=\"card sec-card\" id=\"sec-adb\"><div class=\"card-title\">无线 ADB（手机甲壳虫控制）")
                .append("<div class=\"act\"><button class=\"link-btn\" onclick=\"loadAdb()\">刷新</button></div></div>")
                .append(swRow("adbSw", "adbState", "无线 ADB", "toggleAdb()"))
                .append(swRow("adbAutoSw", "adbAutoState", "开机自动开启", "toggleAdbAuto()"))
                .append("<div class=\"muted\" id=\"adbInfo\" style=\"margin-top:8px\">连接地址：加载中…</div></div></div>");

        // 子页：Root 权限
        h.append("<div class=\"subpage\" id=\"sub-root\" style=\"display:none\">")
                .append("<div class=\"card sec-card\" id=\"sec-root\"><div class=\"card-title\">Root 权限</div>")
                .append("<div class=\"status-row\"><span id=\"rootBadge\" class=\"badge unk\">未检查</span>")
                .append("<button class=\"btn ghost\" onclick=\"checkRoot()\">检查 / 获取 Root</button></div></div></div>");

        // 子页：关于本机
        h.append("<div class=\"subpage\" id=\"sub-about\" style=\"display:none\">")
                .append("<div class=\"card sec-card\" id=\"sec-about\"><div class=\"card-title\">关于本机</div>")
                .append("<div class=\"info-grid\" id=\"aboutInfo\"><div class=\"muted\">加载中…</div></div></div></div>");

        // 子页：网页证书 + 电源
        h.append("<div class=\"subpage\" id=\"sub-cert\" style=\"display:none\">")
                .append("<div class=\"card sec-card\" id=\"sec-cert\"><div class=\"card-title\">关于本网页")
                .append("<div class=\"act\"><button class=\"link-btn\" onclick=\"loadCert()\">刷新</button></div></div>")
                .append("<div class=\"muted\">简易桌面内置网页后台 · 网页证书为 Mozilla CA 根证书包，")
                .append("用于本页发起的 HTTPS 请求与短信转发。</div>")
                .append("<div class=\"form\"><label>网页证书更新</label>")
                .append("<select id=\"certMode\" onchange=\"setCertMode(this.value)\">")
                .append("<option value=\"never\">从不更新</option><option value=\"1\">1天</option>")
                .append("<option value=\"15\">15天</option><option value=\"30\">30天</option>")
                .append("<option value=\"once\">一次更新（立即更新一次，之后不再自动）</option></select></div>")
                .append("<div class=\"status-row\" style=\"margin-top:10px\">")
                .append("<button class=\"btn ghost\" onclick=\"updateCertOnce()\">立即更新一次</button>")
                .append("<span class=\"muted\" id=\"certState\">加载中…</span></div>")
                .append("<div class=\"info-grid\" id=\"certInfo\" style=\"margin-top:12px\"></div>")
                .append("<div class=\"muted\" style=\"margin-top:8px\">更新包仅保存在本机应用目录，校验通过才替换，失败自动保留原证书。</div>")
                .append("<div class=\"status-row\" style=\"margin-top:12px\">")
                .append("<button class=\"btn ghost\" onclick=\"powerAction('reboot')\">重启设备</button>")
                .append("<button class=\"btn ghost\" onclick=\"powerAction('poweroff')\">关机设备</button></div>")
                .append("<div class=\"muted\" style=\"margin-top:8px\">重启约 1~2 分钟恢复；关机后设备直接断电，需重新插电开机。")
                .append("执行后本网页连接断开属正常现象。</div></div></div>");

        // 子页：软件更新
        h.append("<div class=\"subpage\" id=\"sub-update\" style=\"display:none\">")
                .append("<div class=\"card sec-card\" id=\"sec-update\"><div class=\"card-title\">软件更新")
                .append("<div class=\"act\"><button class=\"link-btn\" onclick=\"loadUpdate()\">刷新</button></div></div>")
                .append("<div class=\"muted\" id=\"updateState\">当前版本：加载中…</div>")
                .append("<div class=\"form\"><label>更新源 / 镜像源（下载失败自动切换备用源）</label>")
                .append("<select id=\"updateMirror\" onchange=\"setUpdateMirror(this.value)\"></select></div>")
                .append("<div class=\"form\" id=\"updateCustomWrap\" style=\"display:none\">")
                .append("<label>自定义镜像前缀（拼在 GitHub 原始地址前，例如 https://gh-proxy.com/）</label>")
                .append("<input id=\"updateCustomPrefix\" placeholder=\"https://example.com/\">")
                .append("<div class=\"status-row\" style=\"margin-top:8px\">")
                .append("<button class=\"btn ghost\" onclick=\"saveUpdateCustom()\">保存镜像</button></div></div>")
                .append("<div class=\"status-row\" style=\"margin-top:10px\">")
                .append("<button class=\"btn\" onclick=\"checkUpdate()\">检测更新</button>")
                .append("<button class=\"btn ghost\" id=\"updateInstallBtn\" style=\"display:none\" onclick=\"installUpdate()\">下载并安装</button></div>")
                .append("<div class=\"muted\" id=\"updateProgress\" style=\"margin-top:8px\"></div>")
                .append("<div class=\"muted\" id=\"updateNotes\" style=\"white-space:pre-wrap;margin-top:6px\"></div>")
                .append("<div class=\"muted\" style=\"margin-top:8px\">检查走 GitHub Releases（API 限流或失败时改用 releases/latest 重定向探测）；")
                .append("有 Root 时静默安装，无 Root 时调起系统安装界面。若桌面正在重启导致读取状态失败，稍等几秒刷新即可。</div></div></div>");

        // 子页：系统信息
        h.append("<div class=\"subpage\" id=\"sub-sys\" style=\"display:none\">")
                .append("<div class=\"card sec-card\" id=\"sec-sys\"><div class=\"card-title\">系统信息")
                .append("<span class=\"sub\">实时采样</span>")
                .append("<div class=\"act\"><button class=\"link-btn\" onclick=\"loadMetrics()\">刷新</button></div></div>")
                .append("<div class=\"metric\"><div class=\"metric-k\">CPU 使用率</div>")
                .append("<div class=\"track\"><div class=\"fill\" id=\"cpuFill\" style=\"width:0%\"></div></div>")
                .append("<div class=\"metric-v\" id=\"cpuVal\">读取中…</div></div>")
                .append("<div class=\"metric\"><div class=\"metric-k\">内存使用率</div>")
                .append("<div class=\"track\"><div class=\"fill\" id=\"memFill\" style=\"width:0%\"></div></div>")
                .append("<div class=\"metric-v\" id=\"memVal\">读取中…</div></div>")
                .append("<div class=\"metric\"><div class=\"metric-k\">信号强度</div>")
                .append("<div class=\"track\"><div class=\"fill blue\" id=\"sigFill\" style=\"width:0%\"></div></div>")
                .append("<div class=\"metric-v\" id=\"sigVal\">—</div></div>")
                .append("<div class=\"info-grid sys-meta\">")
                .append(cellHtml("设备型号", Build.MANUFACTURER + " " + Build.MODEL))
                .append(cellHtml("Android 版本", Build.VERSION.RELEASE + "（API " + Build.VERSION.SDK_INT + "）"))
                .append(cellHtml("内核版本", DeviceInfoUtils.getKernelVersion()))
                .append("<div class=\"cell\"><b>运行时长</b><span id=\"metaUptime\">读取中…</span></div>")
                .append("</div></div></div>");

        h.append("</div>"); // #page0

        // ---------- 第二页：WiFi 设置 ----------
        h.append("<div id=\"page1\" style=\"display:none\"><div class=\"cols\">")
                .append("<div class=\"card\"><div class=\"card-title\">WiFi 模式</div><div class=\"mode-btns\">")
                .append("<button class=\"mode-btn\" id=\"modeAp\" onclick=\"setMode('ap')\">热点模式")
                .append("<small>设备共享 4G 给其它设备</small></button>")
                .append("<button class=\"mode-btn\" id=\"modeSta\" onclick=\"setMode('sta')\">WiFi 模式")
                .append("<small>设备连接已有 WiFi 网络</small></button></div>")
                .append("<div class=\"muted\" style=\"margin-top:10px\">热点模式与 WiFi 模式互斥，切换会短暂断开当前网页连接。</div></div>")

                .append("<div class=\"card\"><div class=\"card-title\">开机自动连接 WiFi")
                .append("<div class=\"act\"><button class=\"link-btn\" onclick=\"loadAutoWifi()\">刷新</button></div></div>")
                .append("<div class=\"sw\"><div><div class=\"k\">自动连接</div><div class=\"v\" id=\"autoWifiState\">加载中…</div></div>")
                .append("<button class=\"switch\" id=\"autoWifiSw\" onclick=\"toggleAutoWifi()\"></button></div>")
                .append("<div class=\"form\">")
                .append("<label>WiFi 名称（SSID）</label><input id=\"autoWifiSsid\" placeholder=\"例如 MyHomeWiFi\">")
                .append("<div id=\"savedWifiChips\" class=\"saved-chips\"><div class=\"muted\">本机已保存的 WiFi 加载中…</div></div>")
                .append("<label>WiFi 密码</label><input id=\"autoWifiPwd\" type=\"password\" placeholder=\"WiFi 密码\">")
                .append("<label>安全类型</label><select id=\"autoWifiSec\">")
                .append("<option value=\"PSK\">WPA/WPA2（需要密码）</option>")
                .append("<option value=\"OPEN\">开放网络（无密码）</option></select>")
                .append("<div class=\"status-row\" style=\"margin-top:14px\">")
                .append("<button class=\"btn\" onclick=\"saveAutoWifi()\">保存</button>")
                .append("<button class=\"btn ghost\" onclick=\"connectAutoWifiNow()\">立即连接</button></div>")
                .append("<div class=\"muted\" id=\"autoWifiInfo\" style=\"margin-top:8px\"></div></div></div>")

                .append("<div class=\"card\"><div class=\"card-title\">WiFi 管理")
                .append("<div class=\"act\"><button class=\"link-btn\" onclick=\"scanWifi()\">扫描</button></div></div>")
                .append("<div id=\"wifiList\"><div class=\"muted\">点击「扫描」查看附近 WiFi（WiFi 模式下可用）</div></div></div>")

                .append("<div class=\"card\"><div class=\"card-title\">USB 网络共享")
                .append("<div class=\"act\"><button class=\"link-btn\" onclick=\"loadUsb()\">刷新</button></div></div>")
                .append("<div class=\"sw\"><div><div class=\"k\">开机自动开启</div>")
                .append("<div class=\"v\" id=\"usbAutoState\">加载中…</div></div>")
                .append("<button class=\"switch\" id=\"usbAutoSw\" onclick=\"toggleUsbAuto()\"></button></div>")
                .append("<div class=\"status-row\" style=\"margin-top:10px\">")
                .append("<button class=\"btn\" onclick=\"usbToggle()\">立即开启 USB 网络</button></div>")
                .append("<div class=\"muted\" id=\"usbInfo\" style=\"margin-top:8px\"></div></div>")
                .append("</div></div>");

        // ---------- 第三页：网页投屏 ----------
        h.append("<div id=\"page2\" style=\"display:none\"><div class=\"cast-grid\">")
                .append("<div class=\"card\"><div class=\"card-title\">网页投屏")
                .append("<span class=\"sub\" id=\"screenState\">未开始</span></div>")
                .append("<div class=\"status-row\" style=\"margin-bottom:10px\">")
                .append("<button class=\"btn\" id=\"screenBtn\" onclick=\"toggleScreen()\">开始投屏</button>")
                .append("<button class=\"btn ghost\" onclick=\"checkRoot()\">检测 Root</button></div>")
                .append("<div class=\"key-row\">")
                .append("<button class=\"key-btn\" onclick=\"sendKey(4)\">◀ 返回</button>")
                .append("<button class=\"key-btn\" onclick=\"sendKey(3)\">● 主页</button>")
                .append("<button class=\"key-btn\" onclick=\"sendKey(187)\">▣ 后台</button></div>")
                .append("<div class=\"screen-box\" id=\"screenBox\">")
                .append("<img id=\"screenImg\" style=\"display:none\">")
                .append("<div class=\"screen-empty\" id=\"screenEmpty\">点击「开始投屏」后显示设备屏幕</div></div>")
                .append("<div class=\"muted\" style=\"margin-top:10px\">点击画面=点击屏幕；桌面右键 / 移动端长按画面=弹出菜单；画面不会拖动。</div></div>")

                .append("<div class=\"card\"><div class=\"card-title\">投屏位置")
                .append("<div class=\"act\"><button class=\"link-btn\" onclick=\"loadScreenConfig()\">刷新</button></div></div>")
                .append("<div class=\"key-row\">")
                .append("<button class=\"key-btn\" id=\"rotBtn\" onclick=\"toggleRotation()\">方向：竖屏</button>")
                .append("<button class=\"key-btn\" id=\"dispBtn\" onclick=\"toggleDisplay()\">屏幕：主屏</button>")
                .append("<button class=\"key-btn\" id=\"bgBtn\" onclick=\"toggleBackground()\">背景：深色</button></div>")
                .append("<div class=\"muted\">横屏显示请选「横屏」；部分设备支持副屏（display 1）。设置立即生效。</div></div>")
                .append("</div></div>");

        // ---------- 第四页：应用管理 ----------
        h.append("<div id=\"page3\" style=\"display:none\"><div class=\"card\">")
                .append("<div class=\"bar\"><span>已安装应用（").append(count).append("）· 点击图标即可启动</span>")
                .append("<button class=\"link-btn\" onclick=\"location.reload()\">刷新</button></div>")
                .append("<div class=\"grid\">")
                .append(count == 0 ? "<div class=\"empty\">暂无应用</div>" : cards.toString())
                .append("</div></div></div>");

        // ---------- 第五页：短信 ----------
        h.append("<div id=\"page4\" style=\"display:none\"><div class=\"cols\">")
                .append("<div class=\"card\"><div class=\"card-title\">发送短信</div><div class=\"form\">")
                .append("<label>收件号码</label><input id=\"sendPhone\" placeholder=\"手机号码\">")
                .append("<label>短信内容</label><textarea id=\"sendText\" placeholder=\"要发送的内容\"></textarea>")
                .append("<div class=\"status-row\" style=\"margin-top:14px\">")
                .append("<button class=\"btn\" onclick=\"sendSms()\">发送短信</button></div>")
                .append("</div></div>")
                .append("<div class=\"card\"><div class=\"card-title\">短信记录")
                .append("<div class=\"act\"><button class=\"link-btn\" onclick=\"loadSms()\">刷新</button></div></div>")
                .append("<div class=\"sms-tools\"><span>删除早于</span>")
                .append("<button class=\"link-btn danger\" onclick=\"delSms(1)\">1 天</button>")
                .append("<button class=\"link-btn danger\" onclick=\"delSms(3)\">3 天</button>")
                .append("<button class=\"link-btn danger\" onclick=\"delSms(7)\">7 天</button>")
                .append("<button class=\"link-btn danger\" onclick=\"delSms(15)\">15 天</button>")
                .append("<button class=\"link-btn danger\" onclick=\"delSms(30)\">30 天</button>")
                .append("</div>")
                .append("<div id=\"smsList\"><div class=\"muted\">暂无短信（收/发后自动显示，最多保留 200 条）</div></div></div>")
                .append("</div>")

                .append("<div class=\"card\"><div class=\"card-title\">短信转发")
                .append("<span class=\"sub\" id=\"smsEnabledState\"></span></div>")
                .append("<div class=\"switches\">")
                .append("<div class=\"sw\"><div><div class=\"k\">短信转发</div>")
                .append("<div class=\"v\" id=\"smsState\">加载中…</div></div>")
                .append("<button class=\"switch\" id=\"smsSw\" onclick=\"toggleSms()\"></button></div>")
                .append("<div class=\"sw\"><div><div class=\"k\">本机号码隐藏</div>")
                .append("<div class=\"v\">转发内容不附带本机卡号（隐私/简洁）</div></div>")
                .append("<button class=\"switch\" id=\"hideLocalSw\" onclick=\"toggleHideLocal()\"></button></div>")
                .append("<div class=\"sw\"><div><div class=\"k\">来信号码脱敏</div>")
                .append("<div class=\"v\">转发时号码打码显示，如 138****1234</div></div>")
                .append("<button class=\"switch\" id=\"maskSenderSw\" onclick=\"toggleMaskSender()\"></button></div>")
                .append("</div>")
                .append("<div class=\"form\">")
                .append("<label>推送渠道</label>")
                .append("<select id=\"chSelect\" onchange=\"pickChannel(this.value)\">")
                .append("<option value=\"bark\">Bark（iPhone 推送）</option>")
                .append("<option value=\"webhook\">自定义 Webhook</option>")
                .append("<option value=\"dingtalk\">钉钉群机器人</option>")
                .append("<option value=\"wecom\">企业微信机器人</option>")
                .append("<option value=\"email\">邮箱（SMTP）</option>")
                .append("<option value=\"sms\">转发到手机号</option>")
                .append("<option value=\"serverchan\">Server酱</option>")
                .append("<option value=\"telegram\">Telegram Bot</option></select>")

                .append("<div id=\"f_bark\" class=\"ch-fields\">")
                .append("<label>Bark Key</label><input id=\"barkKey\" placeholder=\"Bark 推送密钥\">")
                .append("<label>Bark 服务器（可空，默认官方）</label><input id=\"barkServer\" placeholder=\"https://api.day.app\"></div>")

                .append("<div id=\"f_webhook\" class=\"ch-fields\">")
                .append("<label>Webhook URL</label><input id=\"webhookUrl\" placeholder=\"https://example.com/hook\"></div>")

                .append("<div id=\"f_dingtalk\" class=\"ch-fields\">")
                .append("<label>钉钉机器人 access_token</label><input id=\"dingtalkToken\" placeholder=\"粘贴机器人 Webhook 完整地址，或仅填 access_token 部分\">")
                .append("<label>加签密钥（可选，不填则不加签）</label><input id=\"dingtalkSecret\" placeholder=\"SEC 开头密钥\"></div>")

                .append("<div id=\"f_wecom\" class=\"ch-fields\">")
                .append("<label>企业微信机器人 key</label><input id=\"wecomKey\" placeholder=\"粘贴机器人 Webhook 完整地址，或仅填 key 部分\"></div>")

                .append("<div id=\"f_email\" class=\"ch-fields\">")
                .append("<label>SMTP 服务器</label><input id=\"emailHost\" placeholder=\"smtp.qq.com\">")
                .append("<label>端口</label><input id=\"emailPort\" placeholder=\"465\">")
                .append("<small>端口 465 自动走 SSL；25/587 会自动升级 TLS（StartTLS），不用手动选</small>")
                .append("<label>发件邮箱</label><input id=\"emailUser\" placeholder=\"you@qq.com\">")
                .append("<label>授权码 / 密码</label><input id=\"emailPass\" type=\"password\" placeholder=\"SMTP 授权码（不是邮箱登录密码）\">")
                .append("<label>收件邮箱</label><input id=\"emailTo\" placeholder=\"target@example.com\">")
                .append("<small>QQ/163 邮箱需在网页版「设置-账户」开启 SMTP 并获取授权码；多个收件人用逗号分隔</small></div>")

                .append("<div id=\"f_sms\" class=\"ch-fields\">")
                .append("<label>转发目标手机号</label><input id=\"smsPhone\" placeholder=\"13800000000\">")
                .append("<small>收到的短信会用本机 SIM 再发一条到该号码</small></div>")

                .append("<div id=\"f_serverchan\" class=\"ch-fields\">")
                .append("<label>Server酱 SendKey</label><input id=\"serverchanKey\" placeholder=\"SCT 开头的 key\"></div>")

                .append("<div id=\"f_telegram\" class=\"ch-fields\">")
                .append("<label>Bot Token</label><input id=\"telegramToken\" placeholder=\"123456:ABC...\">")
                .append("<label>Chat ID</label><input id=\"telegramChatid\" placeholder=\"聊天 ID\"></div>")

                .append("<label>本机号码（可选）</label><input id=\"localNumber\" placeholder=\"留空则自动读取设备卡号\">")
                .append("<div class=\"status-row\" style=\"margin-top:14px\">")
                .append("<button class=\"btn\" onclick=\"saveSms()\">保存配置</button>")
                .append("<button class=\"btn ghost\" onclick=\"testSms()\">测试推送</button></div>")
                .append("</div></div>");

        h.append("</div>"); // #page4

        h.append("</div>"); // .content
        h.append("</main></div>"); // main + .layout

        // ---------- 右键菜单 / 提示 ----------
        h.append("<div class=\"ctx-menu\" id=\"ctxMenu\">")
                .append("<div onclick=\"sendKey(4)\">◀ 返回键</div>")
                .append("<div onclick=\"sendKey(3)\">● 主页键</div>")
                .append("<div onclick=\"sendKey(187)\">▣ 后台任务</div>")
                .append("<div onclick=\"refreshScreen()\">刷新画面</div></div>")
                .append("<div id=\"toast\"></div>")
                .append("<script>").append(js).append("</script></body></html>");
        return h.toString();
    }

    /** 开关行 HTML 片段（id / 状态文本 id / 标题 / 点击处理函数）。 */
    private String swRow(String id, String stateId, String title, String handler) {
        return "<div class=\"sw\"><div><div class=\"k\">" + escapeHtml(title)
                + "</div><div class=\"v\" id=\"" + stateId + "\">加载中…</div></div>"
                + "<button class=\"switch\" id=\"" + id + "\" onclick=\"" + handler + "\"></button></div>";
    }

    /** 信息格 HTML 片段。 */
    private String cellHtml(String key, String value) {
        return "<div class=\"cell\"><b>" + escapeHtml(key) + "</b><span>"
                + escapeHtml(value) + "</span></div>";
    }

    /** 读取 assets 下的文本资源（CSS / JS），失败时返回空串。 */
    private String readAsset(String name) {
        java.io.InputStream in = null;
        try {
            in = context.getAssets().open(name);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            Log.e(TAG, "读取资源失败：" + name, e);
            return "";
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** 系统运行指标 JSON（/proc 只读采样；内核限制读取时返回 0/空值）。 */
    private String systemMetricsJson() {
        long memTotal = 0, memAvail = 0, memFree = 0, buffers = 0, cached = 0;
        double load1 = 0, load5 = 0, load15 = 0, upSec = 0;
        try (BufferedReader br = new BufferedReader(new java.io.FileReader("/proc/meminfo"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("MemTotal:")) memTotal = parseFirstKb(line);
                else if (line.startsWith("MemAvailable:")) memAvail = parseFirstKb(line);
                else if (line.startsWith("MemFree:")) memFree = parseFirstKb(line);
                else if (line.startsWith("Buffers:")) buffers = parseFirstKb(line);
                else if (line.startsWith("Cached:")) cached = parseFirstKb(line);
            }
        } catch (Exception ignored) {
        }
        if (memAvail <= 0) memAvail = memFree + buffers + cached;
        try (BufferedReader br = new BufferedReader(new java.io.FileReader("/proc/loadavg"))) {
            String line = br.readLine();
            if (line != null) {
                String[] p = line.trim().split("\\s+");
                if (p.length > 0) load1 = Double.parseDouble(p[0]);
                if (p.length > 1) load5 = Double.parseDouble(p[1]);
                if (p.length > 2) load15 = Double.parseDouble(p[2]);
            }
        } catch (Exception ignored) {
        }
        try (BufferedReader br = new BufferedReader(new java.io.FileReader("/proc/uptime"))) {
            String line = br.readLine();
            if (line != null) upSec = Double.parseDouble(line.trim().split("\\s+")[0]);
        } catch (Exception ignored) {
        }
        long memUsed = Math.max(0, memTotal - memAvail);
        int memPct = memTotal > 0 ? (int) Math.round(memUsed * 100.0 / memTotal) : 0;
        int cores = Runtime.getRuntime().availableProcessors();
        if (cores <= 0) cores = 1;
        int cpuPct = sampleCpuPct(cores, load1);
        long up = (long) upSec;
        String uptime = (up / 86400) + " 天 " + ((up % 86400) / 3600) + " 小时 " + ((up % 3600) / 60) + " 分";

        // 储存：总容量读 eMMC 实际容量（/sys/block/mmcblk0/size，等同 adb shell cat 读取）；
        // 剩余/已用取 /data 可写分区（普通应用可读）。
        long storeDataTotal = 0, storeAvail = 0;
        try {
            StatFs sf = new StatFs("/data");
            storeDataTotal = sf.getTotalBytes();
            storeAvail = sf.getAvailableBytes();
        } catch (Exception ignored) {
        }
        if (storeDataTotal < 0) storeDataTotal = 0;
        if (storeAvail < 0) storeAvail = 0;
        long emmcTotal = readEmmcTotalBytes();
        long storeTotal = emmcTotal > 0 ? emmcTotal : storeDataTotal;
        if (storeAvail > storeTotal) storeAvail = storeTotal;
        long storeUsed = Math.max(0, storeDataTotal - storeAvail);
        int storePct = storeTotal > 0 ? (int) Math.round(storeUsed * 100.0 / storeTotal) : 0;

        // 温度：读取 thermal_zone 中合理范围内的最高值
        double tempC = readThermalMaxC();
        String tempZone = "";

        // 电量/电池温度：读取系统粘性广播
        int batteryPct = -1;
        double batteryTempC = -1;
        boolean charging = false;
        try {
            Intent bi = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                int level = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bi.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (level >= 0 && scale > 0) batteryPct = (int) Math.round(level * 100.0 / scale);
                int bt = bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1000);
                if (bt > 0 && bt < 1000) batteryTempC = bt / 10.0;
                int status = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL;
            }
        } catch (Exception ignored) {
        }

        return "{"
                + "\"memTotal\":" + memTotal + ","
                + "\"memUsed\":" + memUsed + ","
                + "\"memPct\":" + memPct + ","
                + "\"cpuPct\":" + cpuPct + ","
                + "\"cores\":" + cores + ","
                + "\"load1\":\"" + String.format(java.util.Locale.US, "%.2f", load1) + "\","
                + "\"load5\":\"" + String.format(java.util.Locale.US, "%.2f", load5) + "\","
                + "\"load15\":\"" + String.format(java.util.Locale.US, "%.2f", load15) + "\","
                + "\"uptimeSec\":" + up + ","
                + "\"uptime\":\"" + uptime + "\","
                + "\"storageTotal\":" + storeTotal + ","
                + "\"storageUsed\":" + storeUsed + ","
                + "\"storageFree\":" + storeAvail + ","
                + "\"storageDataTotal\":" + storeDataTotal + ","
                + "\"storagePct\":" + storePct + ","
                + "\"tempC\":" + (tempC > 0 ? String.format(java.util.Locale.US, "%.1f", tempC) : "null") + ","
                + "\"tempZone\":\"" + escapeJson(tempZone) + "\","
                + "\"batteryPct\":" + batteryPct + ","
                + "\"batteryTemp\":" + (batteryTempC > 0 ? String.format(java.util.Locale.US, "%.1f", batteryTempC) : "null") + ","
                + "\"charging\":" + charging
                + "}";
    }

    /** 读取 eMMC 总容量（字节）：/sys/block/mmcblk0/size 存的是 512 字节扇区数（eq adb shell cat）。 */
    private static long readEmmcTotalBytes() {
        String[] paths = {"/sys/block/mmcblk0/size", "/sys/block/mmcblk1/size"};
        for (String p : paths) {
            try (BufferedReader br = new BufferedReader(new java.io.FileReader(p))) {
                String line = br.readLine();
                if (line != null) {
                    long sectors = Long.parseLong(line.trim());
                    if (sectors > 0) return sectors * 512L;
                }
            } catch (Exception ignored) {
            }
        }
        return 0;
    }

    /** /proc/stat 两次采样的 CPU 占用；首次或读取失败时退回 loadavg 估算。 */
    private static long lastCpuTotal = -1, lastCpuIdle = -1;

    private synchronized int sampleCpuPct(int cores, double load1) {
        try (BufferedReader br = new BufferedReader(new java.io.FileReader("/proc/stat"))) {
            String line = br.readLine();
            if (line != null && line.startsWith("cpu")) {
                String[] p = line.trim().split("\\s+");
                long total = 0, idle = 0;
                for (int i = 1; i < p.length; i++) {
                    long v = Long.parseLong(p[i]);
                    total += v;
                    if (i == 4 || i == 5) idle += v; // idle + iowait
                }
                int pct = -1;
                if (lastCpuTotal > 0 && total > lastCpuTotal) {
                    long dt = total - lastCpuTotal;
                    long di = Math.max(0, idle - lastCpuIdle);
                    pct = (int) Math.max(0, Math.min(100, Math.round((dt - di) * 100.0 / dt)));
                }
                lastCpuTotal = total;
                lastCpuIdle = idle;
                if (pct >= 0) return pct;
            }
        } catch (Exception ignored) {
        }
        return (int) Math.max(0, Math.min(100, Math.round(load1 * 100.0 / Math.max(1, cores))));
    }

    /** 读取 thermal_zone 的 temp 节点，取有效温度（摄氏度）的最大值；读不到返回 -1。 */
    private double readThermalMaxC() {
        double max = -1;
        try {
            String[] bases = new String[]{"/sys/class/thermal", "/sys/devices/virtual/thermal"};
            for (int b = 0; b < bases.length; b++) {
                java.io.File dir = new java.io.File(bases[b]);
                java.io.File[] subs = dir.listFiles();
                if (subs == null) continue;
                for (int i = 0; i < subs.length; i++) {
                    String name = subs[i].getName();
                    if (name == null || !name.startsWith("thermal_zone")) continue;
                    java.io.File f = new java.io.File(subs[i], "temp");
                    if (!f.exists()) continue;
                    BufferedReader br = null;
                    try {
                        br = new BufferedReader(new java.io.FileReader(f));
                        String line = br.readLine();
                        if (line == null) continue;
                        double v = Double.parseDouble(line.trim());
                        if (v > 1000) v = v / 1000.0;
                        if (v >= 5 && v <= 120 && v > max) max = v;
                    } catch (Exception ignored) {
                    } finally {
                        if (br != null) {
                            try {
                                br.close();
                            } catch (Exception ignored) {
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return max;
    }

    private long parseFirstKb(String line) {
        try {
            String[] p = line.trim().split("\\s+");
            if (p.length > 1) return Long.parseLong(p[1]);
        } catch (Exception ignored) {
        }
        return 0;
    }

    private String infoRow(String key, String value) {
        return "<div class=\"cell\"><b>" + escapeHtml(key) + "</b>"
                + escapeHtml(value) + "</div>";
    }

    /** 主题设置面板（顶栏「主题」按钮展开）：主题色 / 深色模式 / 自定义背景图片 / 背景遮罩。 */
    private String themePanelHtml() {
        return "<div class=\"theme-mask\" id=\"themeMask\" onclick=\"toggleThemePanel()\"></div>"
                + "<div class=\"theme-panel\" id=\"themePanel\">"
                + "<div class=\"tp-head\"><b>主题设置</b>"
                + "<button class=\"tp-close\" onclick=\"toggleThemePanel()\" title=\"关闭\">×</button></div>"
                + "<div class=\"tp-sec\"><div class=\"tp-k\">主题色</div>"
                + "<div class=\"swatches\" id=\"themeSwatches\"></div></div>"
                + "<div class=\"tp-sec tp-line\"><div><div class=\"tp-k\">深色模式</div>"
                + "<div class=\"tp-desc\">夜间或弱光环境更护眼</div></div>"
                + "<button class=\"switch\" id=\"darkSw\" onclick=\"toggleDark()\"></button></div>"
                + "<div class=\"tp-sec\"><div class=\"tp-k\">自定义背景图片</div>"
                + "<div class=\"tp-desc\">仅保存在当前浏览器，建议选择清晰横图</div>"
                + "<div class=\"tp-bg-btns\">"
                + "<label class=\"link-btn\">选择图片<input type=\"file\" id=\"bgFile\" accept=\"image/*\" hidden onchange=\"pickBg(event)\"></label>"
                + "<button class=\"link-btn\" onclick=\"clearBg()\">清除背景</button>"
                + "</div></div>"
                + "<div class=\"tp-sec\" id=\"bgMaskRow\"><div class=\"tp-k\">背景遮罩<span id=\"bgMaskVal\">45%</span></div>"
                + "<input type=\"range\" id=\"bgMask\" min=\"0\" max=\"90\" step=\"5\" oninput=\"setBgMask(this.value)\">"
                + "</div>"
                + "<div class=\"tp-foot\"><button class=\"btn ghost\" onclick=\"resetTheme()\">恢复默认主题</button></div>"
                + "</div>";
    }

    /** 单个圆形仪表盘（SVG 环形进度 + 居中读数 + 标签/副标题），由 app.js 的 setGauge 更新。 */
    private String gaugeHtml(String id, String label, String color) {
        return "<div class=\"gauge\" id=\"g" + id + "\">"
                + "<div class=\"gauge-ring\"><svg viewBox=\"0 0 100 100\">"
                + "<circle class=\"g-bg\" cx=\"50\" cy=\"50\" r=\"42\"/>"
                + "<circle class=\"g-arc\" id=\"g" + id + "Arc\" cx=\"50\" cy=\"50\" r=\"42\" stroke=\"" + color + "\"/>"
                + "</svg><div class=\"g-val\"><b id=\"g" + id + "Val\">—</b>"
                + "<small id=\"g" + id + "Unit\"></small></div></div>"
                + "<div class=\"g-label\">" + label + "</div>"
                + "<div class=\"g-sub\" id=\"g" + id + "Sub\">读取中…</div></div>";
    }

    private String getParam(String query, String key) {
        if (query == null) return null;
        for (String pair : query.split("&")) {
            int idx = pair.indexOf('=');
            if (idx < 0) continue;
            String k = pair.substring(0, idx);
            String v = pair.substring(idx + 1);
            if (k.equals(key)) {
                try {
                    return URLDecoder.decode(v, "UTF-8");
                } catch (Exception e) {
                    return v;
                }
            }
        }
        return null;
    }

    /** 从 query 读一个参数，若非空则写入配置 Map（paramKey → 存储 key）。 */
    private void putCfg(java.util.HashMap<String, String> map, String query,
                        String paramKey, String storeKey) {
        String v = getParam(query, paramKey);
        if (v != null) map.put(storeKey, v);
    }

    /** 重启/关机快捷操作：校验 root → 延迟下发（先让响应送达网页）→ 返回提示 JSON。 */
    private String powerActionJson(boolean reboot) {
        if (!ControlUtils.isRootAvailable()) {
            return "{\"ok\":false,\"msg\":\"需要 root 权限才能重启/关机\"}";
        }
        final boolean rb = reboot;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(800); // 等响应写回客户端再断开
                } catch (Exception ignored) {
                }
                if (rb) {
                    ControlUtils.powerReboot();
                } else {
                    ControlUtils.powerOff();
                }
            }
        }, "PowerAction").start();
        return "{\"ok\":true,\"msg\":\"" + escapeJson(rb
                ? "重启命令已下发，设备马上断开（约 1~2 分钟后恢复）"
                : "关机命令已下发，设备即将断电") + "\"}";
    }

    private String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;");
    }

    private String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
