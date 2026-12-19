package com.simple.launcher;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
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
 * 控制台为四标签页：
 *   1. 设备信息 —— 4G 信号 / IMEI / SSID / MAC / 运营商 / 网络制式
 *   2. WiFi      —— 热点开关、WiFi 模式切换（热点 / WiFi 客户端）、扫描连接
 *   3. 投屏      —— 返回 / 主页 / 后台键 + 右键菜单 + 禁拖拽 + 点击控制（手机兼容）
 *   4. 应用      —— 已安装应用网格，点击启动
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
        StringBuilder cards = new StringBuilder();
        List<ResolveInfo> list = getLaunchableApps();
        int count = 0;
        final String selfPkg = context.getPackageName();
        for (ResolveInfo ri : list) {
            if (ri == null || ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (pkg == null || pkg.equals(selfPkg)) continue;
            String label = ri.loadLabel(context.getPackageManager()).toString();
            String initial = label.isEmpty() ? "?" : label.substring(0, 1).toUpperCase();
            cards.append("<div class=\"app\" onclick=\"launch('")
                    .append(escapeHtml(pkg)).append("')\">");
            cards.append("<div class=\"avatar\">").append(escapeHtml(initial)).append("</div>");
            cards.append("<div class=\"name\" title=\"").append(escapeHtml(label)).append("\">")
                    .append(escapeHtml(label)).append("</div>");
            cards.append("</div>");
            count++;
        }

        StringBuilder info = new StringBuilder();
        info.append(infoRow("设备型号", Build.MANUFACTURER + " " + Build.MODEL));
        info.append(infoRow("Android", Build.VERSION.RELEASE + "（API " + Build.VERSION.SDK_INT + "）"));
        info.append(infoRow("WiFi", NetworkUtils.getWifiSsid(context)));
        info.append(infoRow("本机地址", "127.0.0.1:" + currentPort));
        for (String ip : NetworkUtils.getIpv4Addresses()) {
            info.append(infoRow("局域网地址", ip + ":" + currentPort));
        }

        return "<!DOCTYPE html>"
                + "<html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no\">"
                + "<title>简易桌面 · 设备后台</title>"
                + "<style>"
                + "*{box-sizing:border-box;margin:0;padding:0}"
                + "html,body{-webkit-text-size-adjust:100%}"
                + "body{font-family:-apple-system,'Segoe UI','PingFang SC','Microsoft YaHei',sans-serif;"
                + "background:#f4f5f7;color:#1a1a1a;min-height:100vh}"
                + ".top{background:linear-gradient(135deg,#3b82f6,#2563eb);color:#fff;padding:20px 20px 16px}"
                + ".top h1{font-size:20px;font-weight:600;margin-bottom:14px}"
                + ".tabs{display:flex;gap:8px;margin-bottom:14px;overflow-x:auto;white-space:nowrap;"
                + "-webkit-overflow-scrolling:touch}"
                + ".tab{border:none;background:rgba(255,255,255,.16);color:#fff;padding:8px 16px;"
                + "border-radius:20px;font-size:13px;cursor:pointer;transition:background .15s;flex-shrink:0}"
                + ".tab.active{background:#fff;color:#2563eb;font-weight:600}"
                + ".info{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:10px}"
                + ".info .cell{background:rgba(255,255,255,.14);border-radius:10px;padding:10px 12px;"
                + "font-size:13px;word-break:break-all}"
                + ".info .cell b{display:block;font-size:11px;font-weight:500;opacity:.8;margin-bottom:3px}"
                + ".panel{background:#fff;border-radius:14px;margin:14px 20px;padding:16px;"
                + "box-shadow:0 1px 4px rgba(0,0,0,.06)}"
                + ".panel-title{font-size:14px;font-weight:600;margin-bottom:12px;color:#111827;"
                + "display:flex;align-items:center;justify-content:space-between}"
                + ".panel-title .mini{border:none;background:#eef2ff;color:#2563eb;padding:5px 12px;"
                + "border-radius:8px;font-size:12px;cursor:pointer}"
                + ".switches{display:flex;gap:12px;flex-wrap:wrap}"
                + ".sw{flex:1;min-width:140px;display:flex;align-items:center;justify-content:space-between;"
                + "background:#f8fafc;border-radius:12px;padding:14px 16px}"
                + ".sw .k{font-size:14px;font-weight:500}"
                + ".sw .v{font-size:12px;color:#9ca3af;margin-top:2px}"
                + ".switch{position:relative;width:50px;height:28px;border-radius:14px;border:none;"
                + "cursor:pointer;transition:background .2s;background:#d1d5db}"
                + ".switch.on{background:#3b82f6}"
                + ".switch::after{content:'';position:absolute;top:3px;left:3px;width:22px;height:22px;"
                + "border-radius:50%;background:#fff;transition:left .2s;box-shadow:0 1px 3px rgba(0,0,0,.2)}"
                + ".switch.on::after{left:25px}"
                + ".info-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(160px,1fr));gap:10px}"
                + ".info-grid .cell{background:#f8fafc;border-radius:12px;padding:12px 14px}"
                + ".info-grid .cell b{display:block;font-size:12px;font-weight:500;color:#6b7280;margin-bottom:6px}"
                + ".info-grid .cell span{font-size:15px;font-weight:600;word-break:break-all}"
                + ".mode-btns{display:flex;gap:10px}"
                + ".mode-btn{flex:1;border:2px solid #e5e7eb;background:#fff;color:#374151;padding:14px 12px;"
                + "border-radius:12px;font-size:14px;font-weight:600;cursor:pointer;transition:all .15s}"
                + ".mode-btn.active{border-color:#3b82f6;background:#eef2ff;color:#2563eb}"
                + ".mode-btn small{display:block;font-weight:400;font-size:11px;color:#9ca3af;margin-top:4px}"
                + ".wifi-item{display:flex;align-items:center;justify-content:space-between;"
                + "padding:10px 12px;border-bottom:1px solid #f1f5f9}"
                + ".wifi-item:last-child{border-bottom:none}"
                + ".wifi-item .ssid{font-size:14px;font-weight:500;display:flex;align-items:center;gap:6px}"
                + ".wifi-item .ssid .sig{font-size:11px;color:#9ca3af}"
                + ".wifi-item .sec{font-size:11px;color:#9ca3af;margin-right:10px}"
                + ".wifi-item .go{border:none;background:#2563eb;color:#fff;padding:5px 12px;"
                + "border-radius:8px;font-size:12px;cursor:pointer}"
                + ".wifi-item .pick{border:1px solid #3b82f6;background:#fff;color:#2563eb;padding:4px 10px;"
                + "border-radius:8px;font-size:12px;cursor:pointer;margin-right:6px}"
                + ".saved-chips{display:flex;flex-wrap:wrap;gap:6px;align-items:center;margin-top:8px}"
                + ".saved-chips .chip-lbl{font-size:12px;color:#6b7280}"
                + ".saved-chips .chip{border:1px solid #3b82f6;color:#2563eb;background:#fff;border-radius:12px;"
                + "padding:3px 10px;font-size:12px;cursor:pointer;touch-action:manipulation}"
                + ".saved-chips .chip:active{background:#eef2ff}"
                + ".muted{color:#9ca3af;font-size:13px;padding:8px 0;line-height:1.5}"
                + ".bar{display:flex;align-items:center;justify-content:space-between;"
                + "padding:16px 20px 8px;font-size:14px;color:#6b7280}"
                + ".bar button{border:none;background:#eef2ff;color:#2563eb;padding:7px 14px;"
                + "border-radius:8px;font-size:13px;cursor:pointer}"
                + ".grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(84px,1fr));"
                + "gap:14px;padding:8px 20px 30px}"
                + ".app{display:flex;flex-direction:column;align-items:center;gap:8px;cursor:pointer;"
                + "padding:10px 4px;border-radius:12px;transition:background .15s}"
                + ".app:hover{background:#eef2ff}"
                + ".avatar{width:52px;height:52px;border-radius:14px;background:#3b82f6;color:#fff;"
                + "display:flex;align-items:center;justify-content:center;font-size:22px;font-weight:600;"
                + "box-shadow:0 3px 8px rgba(59,130,246,.3)}"
                + ".name{font-size:12px;text-align:center;max-width:80px;"
                + "overflow:hidden;text-overflow:ellipsis;white-space:nowrap}"
                + ".empty{padding:30px;text-align:center;color:#9ca3af}"
                + ".status-row{display:flex;align-items:center;gap:8px;font-size:14px;flex-wrap:wrap}"
                + ".badge{display:inline-block;padding:3px 12px;border-radius:12px;font-size:12px;font-weight:600}"
                + ".badge.ok{background:#dcfce7;color:#16a34a}"
                + ".badge.no{background:#fee2e2;color:#dc2626}"
                + ".badge.unk{background:#f1f5f9;color:#64748b}"
                + ".btn{border:none;background:#2563eb;color:#fff;padding:9px 18px;border-radius:10px;"
                + "font-size:13px;cursor:pointer;touch-action:manipulation}"
                + ".btn.ghost{background:#eef2ff;color:#2563eb}"
                + ".btn:active{opacity:.75}"
                + ".key-row{display:flex;gap:8px;margin-bottom:12px;flex-wrap:wrap}"
                + ".key-btn{border:none;background:#f1f5f9;color:#334155;padding:9px 16px;border-radius:10px;"
                + "font-size:13px;font-weight:500;cursor:pointer;touch-action:manipulation}"
                + ".key-btn:active{background:#e2e8f0}"
                + ".screen-box{position:relative;background:#0f172a;border-radius:12px;"
                + "min-height:200px;display:flex;align-items:center;justify-content:center;overflow:hidden}"
                + ".screen-box img{max-width:100%;display:block;cursor:crosshair;"
                + "-webkit-user-drag:none;user-select:none;-webkit-user-select:none;touch-action:none}"
                + ".screen-empty{color:#94a3b8;font-size:13px;padding:40px 0;text-align:center}"
                + ".form label{display:block;font-size:12px;color:#6b7280;margin:12px 0 4px;font-weight:500}"
                + ".form input{width:100%;box-sizing:border-box;padding:10px 12px;border:1px solid #e5e7eb;"
                + "border-radius:10px;font-size:14px;background:#fff;color:#111827}"
                + ".form select{width:100%;box-sizing:border-box;padding:10px 12px;border:1px solid #e5e7eb;"
                + "border-radius:10px;font-size:14px;background:#fff;color:#111827}"
                + ".form textarea{width:100%;box-sizing:border-box;padding:10px 12px;border:1px solid #e5e7eb;"
                + "border-radius:10px;font-size:14px;background:#fff;color:#111827;resize:vertical;"
                + "font-family:inherit;min-height:70px}"
                + ".ch-fields{display:none}"
                + ".sms-item{padding:12px;border-bottom:1px solid #f1f5f9}"
                + ".sms-item:last-child{border-bottom:none}"
                + ".sms-item .head{display:flex;justify-content:space-between;align-items:center;margin-bottom:6px}"
                + ".sms-item .from{font-weight:600;font-size:14px}"
                + ".sms-item .time{font-size:11px;color:#9ca3af}"
                + ".sms-item .body{font-size:13px;color:#374151;white-space:pre-wrap;word-break:break-all}"
                + ".sms-item .tag{font-size:11px;padding:1px 8px;border-radius:8px;font-weight:600}"
                + ".sms-item .tag.ok{background:#dcfce7;color:#16a34a}"
                + ".sms-item .tag.no{background:#fee2e2;color:#dc2626}"
                + ".ctx-menu{position:fixed;background:#fff;border-radius:10px;box-shadow:0 8px 30px rgba(0,0,0,.2);"
                + "padding:6px;z-index:999;min-width:140px;display:none}"
                + ".ctx-menu div{padding:10px 14px;font-size:14px;border-radius:8px;cursor:pointer;"
                + "white-space:nowrap;touch-action:manipulation}"
                + ".ctx-menu div:hover{background:#f1f5f9}"
                + ".ctx-menu div:active{background:#e2e8f0}"
                + "#toast{position:fixed;left:50%;bottom:30px;transform:translateX(-50%);"
                + "background:rgba(17,24,39,.92);color:#fff;padding:10px 18px;border-radius:20px;"
                + "font-size:13px;opacity:0;transition:opacity .25s;pointer-events:none;max-width:80%;"
                + "word-break:break-all;z-index:1000}"
                + "@media(prefers-color-scheme:dark){body{background:#111827;color:#e5e7eb}"
                + ".panel{background:#1f2937;box-shadow:none}.panel-title{color:#e5e7eb}"
                + ".sw{background:#111827}.wifi-item{border-color:#374151}"
                + ".bar{color:#9ca3af}.app:hover{background:#1f2937}.bar button{background:#1f2937;color:#93c5fd}"
                + ".panel-title .mini{background:#1f2937;color:#93c5fd}"
                + ".info-grid .cell{background:#111827}.info-grid .cell b{color:#9ca3af}"
                + ".mode-btn{border-color:#374151;background:#1f2937;color:#e5e7eb}"
                + ".mode-btn.active{border-color:#3b82f6;background:#1f2937;color:#93c5fd}"
                + ".key-btn{background:#1f2937;color:#e5e7eb}.key-btn:active{background:#374151}"
                + ".ctx-menu{background:#1f2937}.ctx-menu div:hover{background:#374151}.ctx-menu div:active{background:#4b5563}"
                + ".form label{color:#9ca3af}.form input{background:#111827;border-color:#374151;color:#e5e7eb}"
                + ".form select{background:#111827;border-color:#374151;color:#e5e7eb}"
                + ".form textarea{background:#111827;border-color:#374151;color:#e5e7eb}"
                + ".sms-item{border-color:#374151}.sms-item .body{color:#e5e7eb}}"
                + ".notice-mask{position:fixed;left:0;top:0;right:0;bottom:0;"
                + "background:rgba(15,23,42,.78);z-index:1100;display:none;"
                + "align-items:center;justify-content:center;padding:20px}"
                + ".notice-card{background:#fff;border-radius:16px;padding:22px;max-width:420px;"
                + "width:100%;box-shadow:0 12px 40px rgba(0,0,0,.35);color:#111827}"
                + ".notice-card h2{font-size:17px;margin-bottom:12px}"
                + ".notice-card p{font-size:14px;line-height:1.8;color:#374151;margin-bottom:10px}"
                + ".notice-card .btn{width:100%;margin-top:12px;padding:12px;font-size:15px}"
                + "@media(prefers-color-scheme:dark){.notice-card{background:#1f2937;color:#e5e7eb}"
                + ".notice-card p{color:#d1d5db}}"
                + "</style></head><body>"
                + "<div class=\"notice-mask\" id=\"noticeMask\">"
                + "<div class=\"notice-card\"><h2>使用声明</h2>"
                + "<p>本软件以 MIT 许可证开源发布，可免费获取源码、使用、修改与分发；在收费渠道购买前请先确认来源，谨防受骗。</p>"
                + "<p>继续使用即表示你已阅读并同意以上声明。</p>"
                + "<button class=\"btn\" onclick=\"agreeNotice()\">同意</button></div></div>"
                + "<div class=\"top\"><h1>简易桌面 · 设备后台</h1>"
                + "<div class=\"tabs\">"
                + "<button class=\"tab active\" id=\"tab0\" onclick=\"showTab(0)\">设备信息</button>"
                + "<button class=\"tab\" id=\"tab1\" onclick=\"showTab(1)\">WiFi</button>"
                + "<button class=\"tab\" id=\"tab2\" onclick=\"showTab(2)\">投屏</button>"
                + "<button class=\"tab\" id=\"tab3\" onclick=\"showTab(3)\">应用</button>"
                + "<button class=\"tab\" id=\"tab4\" onclick=\"showTab(4)\">短信</button>"
                + "</div>"
                + "<div class=\"info\">" + info + "</div></div>"

                // ---------- 第一页：设备信息 ----------
                + "<div id=\"page0\">"
                + "<div class=\"panel\"><div class=\"panel-title\">设备信息"
                + "<button class=\"mini\" onclick=\"loadDevice()\">刷新</button></div>"
                + "<div class=\"info-grid\" id=\"deviceInfo\"><div class=\"muted\">加载中…</div></div>"
                + "</div>"

                + "<div class=\"panel\"><div class=\"panel-title\">快捷开关</div>"
                + "<div class=\"switches\">"
                + "<div class=\"sw\"><div><div class=\"k\">WiFi</div><div class=\"v\" id=\"wifiState\">加载中…</div></div>"
                + "<button class=\"switch\" id=\"wifiSw\" onclick=\"toggleWifi()\"></button></div>"
                + "<div class=\"sw\"><div><div class=\"k\">移动数据</div><div class=\"v\" id=\"dataState\">加载中…</div></div>"
                + "<button class=\"switch\" id=\"dataSw\" onclick=\"toggleData()\"></button></div>"
                + "<div class=\"sw\"><div><div class=\"k\">开机自动关移动数据</div><div class=\"v\" id=\"dataAutoState\">加载中…</div></div>"
                + "<button class=\"switch\" id=\"dataAutoSw\" onclick=\"toggleDataAuto()\"></button></div>"
                + "<div class=\"sw\"><div><div class=\"k\">热点</div><div class=\"v\" id=\"apState\">加载中…</div></div>"
                + "<button class=\"switch\" id=\"apSw\" onclick=\"toggleAp()\"></button></div>"
                + "<div class=\"sw\"><div><div class=\"k\">强制亮屏</div><div class=\"v\" id=\"stayonState\">加载中…</div></div>"
                + "<button class=\"switch\" id=\"stayonSw\" onclick=\"toggleStayOn()\"></button></div>"
                + "<div class=\"sw\"><div><div class=\"k\">飞行模式</div><div class=\"v\" id=\"airplaneState\">加载中…</div></div>"
                + "<button class=\"switch\" id=\"airplaneSw\" onclick=\"toggleAirplane()\"></button></div>"
                + "<div class=\"sw\"><div><div class=\"k\">自动关闭飞行模式</div><div class=\"v\" id=\"autocloseState\">加载中…</div></div>"
                + "<button class=\"switch\" id=\"autocloseSw\" onclick=\"toggleAutoClose()\"></button></div>"
                + "</div>"
                + "<div class=\"muted\" style=\"margin-top:8px\">按设备自动设定：纸盒类（纸盒 410 / JZ09）默认开启；"
                + "其它带原厂后台的设备默认关闭，避免抢飞行模式控制权。可手动切换。</div>"
                + "</div>"

                + "<div class=\"panel\"><div class=\"panel-title\">SIM 卡（切卡）"
                + "<button class=\"mini\" onclick=\"loadSim()\">刷新</button></div>"
                + "<div class=\"mode-btns\">"
                + "<button class=\"mode-btn\" id=\"simSlot0\" onclick=\"switchSim(0)\">卡一 · 外置卡"
                + "<small>SIM 1</small></button>"
                + "<button class=\"mode-btn\" id=\"simSlot1\" onclick=\"switchSim(1)\">卡二 · 内置卡"
                + "<small>SIM 2</small></button>"
                + "</div>"
                + "<div class=\"muted\" id=\"simState\">当前卡：加载中…</div>"
                + "<div class=\"muted\" style=\"margin-top:6px\">" + (DeviceProfile.isJz09(context)
                        ? "JZ09：按原厂机制发送 android.led.sim.switch（slot 1/2），切卡由底层固件执行。"
                        : "按原厂机制发送 ELINK 切卡广播。") + "</div>"
                + "<div class=\"sw\" style=\"margin-top:10px\"><div><div class=\"k\">开机自动切外置卡</div>"
                + "<div class=\"v\" id=\"simAutoState\">加载中…</div></div>"
                + "<button class=\"switch\" id=\"simAutoSw\" onclick=\"toggleSimAuto()\"></button></div>"
                + "</div>"

                + "<div class=\"panel\"><div class=\"panel-title\">网络模式（" + devLabel + " · 4G/3G）"
                + "<button class=\"mini\" onclick=\"loadNetMode()\">刷新</button></div>"
                + "<div class=\"mode-btns\" id=\"netmodeBtns\"><div class=\"muted\">加载中…</div></div>"
                + "<div class=\"muted\" id=\"netmodeState\" style=\"margin-top:8px\">当前模式：加载中…</div>"
                + "<div class=\"muted\">" + (DeviceProfile.isJz09(context)
                        ? "JZ09：写入系统设置并读回确认；radio log 未见基带即时下发，实际以 SIM 注册后原厂后台为准。"
                        : "切换后基带会重新搜网（约数秒），设置写入固件、重启后保持。") + "</div></div>"


                + "<div class=\"panel\"><div class=\"panel-title\">无线 ADB（手机甲壳虫控制）"
                + "<button class=\"mini\" onclick=\"loadAdb()\">刷新</button></div>"
                + "<div class=\"sw\"><div><div class=\"k\">无线 ADB</div><div class=\"v\" id=\"adbState\">加载中…</div></div>"
                + "<button class=\"switch\" id=\"adbSw\" onclick=\"toggleAdb()\"></button></div>"
                + "<div class=\"sw\"><div><div class=\"k\">开机自动开启</div><div class=\"v\" id=\"adbAutoState\">加载中…</div></div>"
                + "<button class=\"switch\" id=\"adbAutoSw\" onclick=\"toggleAdbAuto()\"></button></div>"
                + "<div class=\"muted\" id=\"adbInfo\">连接地址：加载中…</div></div>"

                + "<div class=\"panel\"><div class=\"panel-title\">Root 权限</div>"
                + "<div class=\"status-row\"><span id=\"rootBadge\" class=\"badge unk\">未检查</span>"
                + "<button class=\"btn ghost\" onclick=\"checkRoot()\">检查 / 获取 Root</button></div></div>"

                + "<div class=\"panel\"><div class=\"panel-title\">关于本机</div>"
                + "<div class=\"info-grid\" id=\"aboutInfo\"><div class=\"muted\">加载中…</div></div></div>"

                + "<div class=\"panel\"><div class=\"panel-title\">关于本网页"
                + "<button class=\"mini\" onclick=\"loadCert()\">刷新</button></div>"
                + "<div class=\"muted\">简易桌面内置网页后台 · 网页证书为 Mozilla CA 根证书包，"
                + "用于本页发起的 HTTPS 请求与短信转发。</div>"
                + "<div class=\"form\"><label>网页证书更新</label>"
                + "<select id=\"certMode\" onchange=\"setCertMode(this.value)\">"
                + "<option value=\"never\">从不更新</option>"
                + "<option value=\"1\">1天</option>"
                + "<option value=\"15\">15天</option>"
                + "<option value=\"30\">30天</option>"
                + "<option value=\"once\">一次更新（立即更新一次，之后不再自动）</option>"
                + "</select></div>"
                + "<div class=\"status-row\" style=\"margin-top:10px\">"
                + "<button class=\"btn ghost\" onclick=\"updateCertOnce()\">立即更新一次</button>"
                + "<span class=\"muted\" id=\"certState\" style=\"padding:0\">加载中…</span></div>"
                + "<div class=\"info-grid\" id=\"certInfo\" style=\"margin-top:12px\"></div>"
                + "<div class=\"muted\">更新包仅保存在本机应用目录，校验通过才替换，失败自动保留原证书。</div>"
                + "<div class=\"status-row\" style=\"margin-top:12px\">"
                + "<button class=\"btn ghost\" onclick=\"powerAction('reboot')\">重启设备</button>"
                + "<button class=\"btn ghost\" onclick=\"powerAction('poweroff')\">关机设备</button>"
                + "</div>"
                + "<div class=\"muted\">重启约 1~2 分钟恢复；关机后设备直接断电，需重新插电开机。"
                + "执行后本网页连接断开属正常现象。</div></div>"

                + "<div class=\"panel\"><div class=\"panel-title\">软件更新"
                + "<button class=\"mini\" onclick=\"loadUpdate()\">刷新</button></div>"
                + "<div class=\"muted\" id=\"updateState\">当前版本：加载中…</div>"
                + "<div class=\"form\"><label>更新源 / 镜像源（下载失败自动切换备用源）</label>"
                + "<select id=\"updateMirror\" onchange=\"setUpdateMirror(this.value)\"></select></div>"
                + "<div class=\"form\" id=\"updateCustomWrap\" style=\"display:none\">"
                + "<label>自定义镜像前缀（拼在 GitHub 原始地址前，例如 https://gh-proxy.com/）</label>"
                + "<input id=\"updateCustomPrefix\" placeholder=\"https://example.com/\">"
                + "<div class=\"status-row\" style=\"margin-top:8px\">"
                + "<button class=\"btn ghost\" onclick=\"saveUpdateCustom()\">保存镜像</button></div></div>"
                + "<div class=\"status-row\" style=\"margin-top:10px\">"
                + "<button class=\"btn\" onclick=\"checkUpdate()\">检测更新</button>"
                + "<button class=\"btn ghost\" id=\"updateInstallBtn\" style=\"display:none\" onclick=\"installUpdate()\">下载并安装</button></div>"
                + "<div class=\"muted\" id=\"updateProgress\" style=\"margin-top:8px\"></div>"
                + "<div class=\"muted\" id=\"updateNotes\" style=\"white-space:pre-wrap;margin-top:6px\"></div>"
                + "<div class=\"muted\">检查走 GitHub Releases（API 限流或失败时改用 releases/latest 重定向探测）；"
                + "有 Root 时静默安装，无 Root 时调起系统安装界面。若桌面正在重启导致读取状态失败，稍等几秒刷新即可。</div></div>"
                + "</div>"

                // ---------- 第二页：WiFi ----------
                + "<div id=\"page1\" style=\"display:none\">"
                + "<div class=\"panel\"><div class=\"panel-title\">WiFi 模式</div>"
                + "<div class=\"mode-btns\">"
                + "<button class=\"mode-btn\" id=\"modeAp\" onclick=\"setMode('ap')\">热点模式"
                + "<small>设备共享 4G 给其它设备</small></button>"
                + "<button class=\"mode-btn\" id=\"modeSta\" onclick=\"setMode('sta')\">WiFi 模式"
                + "<small>设备连接已有 WiFi 网络</small></button>"
                + "</div>"
                + "<div class=\"muted\">热点模式与 WiFi 模式互斥，切换会短暂断开当前网页连接。</div></div>"

                + "<div class=\"panel\"><div class=\"panel-title\">WiFi 管理"
                + "<button class=\"mini\" onclick=\"scanWifi()\">扫描</button></div>"
                + "<div id=\"wifiList\"><div class=\"muted\">点击「扫描」查看附近 WiFi（WiFi 模式下可用）</div></div>"
                + "</div>"

                + "<div class=\"panel\"><div class=\"panel-title\">开机自动连接 WiFi"
                + "<button class=\"mini\" onclick=\"loadAutoWifi()\">刷新</button></div>"
                + "<div class=\"sw\"><div><div class=\"k\">自动连接</div><div class=\"v\" id=\"autoWifiState\">加载中…</div></div>"
                + "<button class=\"switch\" id=\"autoWifiSw\" onclick=\"toggleAutoWifi()\"></button></div>"
                + "<div class=\"form\">"
                + "<label>WiFi 名称（SSID）</label><input id=\"autoWifiSsid\" placeholder=\"例如 MyHomeWiFi\">"
                + "<div id=\"savedWifiChips\" class=\"saved-chips\"><div class=\"muted\">本机已保存的 WiFi 加载中…</div></div>"
                + "<label>WiFi 密码</label><input id=\"autoWifiPwd\" type=\"password\" placeholder=\"WiFi 密码\">"
                + "<label>安全类型</label><select id=\"autoWifiSec\">"
                + "<option value=\"PSK\">WPA/WPA2（需要密码）</option>"
                + "<option value=\"OPEN\">开放网络（无密码）</option>"
                + "</select>"
                + "<div class=\"status-row\" style=\"margin-top:14px\">"
                + "<button class=\"btn\" onclick=\"saveAutoWifi()\">保存</button>"
                + "<button class=\"btn ghost\" onclick=\"connectAutoWifiNow()\">立即连接</button></div>"
                + "<div class=\"muted\" id=\"autoWifiInfo\" style=\"margin-top:8px\"></div>"
                + "</div></div>"

                + "<div class=\"panel\"><div class=\"panel-title\">USB 网络共享"
                + "<button class=\"mini\" onclick=\"loadUsb()\">刷新</button></div>"
                + "<div class=\"sw\"><div><div class=\"k\">开机自动开启</div><div class=\"v\" id=\"usbAutoState\">加载中…</div></div>"
                + "<button class=\"switch\" id=\"usbAutoSw\" onclick=\"toggleUsbAuto()\"></button></div>"
                + "<div class=\"status-row\" style=\"margin-top:10px\">"
                + "<button class=\"btn\" onclick=\"usbToggle()\">立即开启 USB 网络</button></div>"
                + "<div class=\"muted\" id=\"usbInfo\" style=\"margin-top:8px\"></div></div>"
                + "</div>"

                // ---------- 第三页：投屏 ----------
                + "<div id=\"page2\" style=\"display:none\">"
                + "<div class=\"panel\"><div class=\"panel-title\">网页投屏"
                + "<span style=\"font-weight:400;font-size:12px;color:#9ca3af\" id=\"screenState\">未开始</span></div>"
                + "<div class=\"status-row\" style=\"margin-bottom:10px\">"
                + "<button class=\"btn\" id=\"screenBtn\" onclick=\"toggleScreen()\">开始投屏</button>"
                + "<button class=\"btn ghost\" onclick=\"checkRoot()\">检测 Root</button></div>"
                + "<div class=\"key-row\">"
                + "<button class=\"key-btn\" onclick=\"sendKey(4)\">◀ 返回</button>"
                + "<button class=\"key-btn\" onclick=\"sendKey(3)\">● 主页</button>"
                + "<button class=\"key-btn\" onclick=\"sendKey(187)\">▣ 后台</button>"
                + "</div>"
                + "<div class=\"screen-box\" id=\"screenBox\">"
                + "<img id=\"screenImg\" style=\"display:none\">"
                + "<div class=\"screen-empty\" id=\"screenEmpty\">点击「开始投屏」后显示设备屏幕</div></div>"
                + "<div class=\"muted\">点击画面=点击屏幕；桌面右键 / 移动端长按画面=弹出菜单；画面不会拖动。</div></div>"

                + "<div class=\"panel\"><div class=\"panel-title\">投屏位置"
                + "<button class=\"mini\" onclick=\"loadScreenConfig()\">刷新</button></div>"
                + "<div class=\"key-row\">"
                + "<button class=\"key-btn\" id=\"rotBtn\" onclick=\"toggleRotation()\">方向：竖屏</button>"
                + "<button class=\"key-btn\" id=\"dispBtn\" onclick=\"toggleDisplay()\">屏幕：主屏</button>"
                + "<button class=\"key-btn\" id=\"bgBtn\" onclick=\"toggleBackground()\">背景：深色</button>"
                + "</div>"
                + "<div class=\"muted\">横屏显示请选「横屏」；部分设备支持副屏（display 1）。设置立即生效。</div></div>"
                + "</div>"

                // ---------- 第四页：应用 ----------
                + "<div id=\"page3\" style=\"display:none\">"
                + "<div class=\"bar\"><span>已安装应用（" + count + "）· 点击图标即可启动</span>"
                + "<button onclick=\"location.reload()\">刷新</button></div>"
                + "<div class=\"grid\">" + cards + "</div>"
                + "</div>"

                // ---------- 第五页：短信 ----------
                + "<div id=\"page4\" style=\"display:none\">"

                // 发送短信
                + "<div class=\"panel\"><div class=\"panel-title\">发送短信</div>"
                + "<div class=\"form\">"
                + "<label>收件号码</label><input id=\"sendPhone\" placeholder=\"手机号码\">"
                + "<label>短信内容</label><textarea id=\"sendText\" placeholder=\"要发送的内容\"></textarea>"
                + "<div class=\"status-row\" style=\"margin-top:14px\">"
                + "<button class=\"btn\" onclick=\"sendSms()\">发送短信</button></div>"
                + "</div></div>"

                // 短信转发配置
                + "<div class=\"panel\"><div class=\"panel-title\">短信转发"
                + "<span style=\"font-weight:400;font-size:12px;color:#9ca3af\" id=\"smsEnabledState\"></span></div>"
                + "<div class=\"sw\"><div><div class=\"k\">短信转发</div><div class=\"v\" id=\"smsState\">加载中…</div></div>"
                + "<button class=\"switch\" id=\"smsSw\" onclick=\"toggleSms()\"></button></div>"

                + "<div class=\"sw\"><div><div class=\"k\">本机号码隐藏</div>"
                + "<div class=\"v\">转发内容不附带本机卡号（隐私/简洁）</div></div>"
                + "<button class=\"switch\" id=\"hideLocalSw\" onclick=\"toggleHideLocal()\"></button></div>"

                + "<div class=\"sw\"><div><div class=\"k\">来信号码脱敏</div>"
                + "<div class=\"v\">转发时号码打码显示，如 138****1234</div></div>"
                + "<button class=\"switch\" id=\"maskSenderSw\" onclick=\"toggleMaskSender()\"></button></div>"

                + "<div class=\"form\">"
                + "<label>推送渠道</label>"
                + "<select id=\"chSelect\" onchange=\"pickChannel(this.value)\">"
                + "<option value=\"bark\">Bark（iPhone 推送）</option>"
                + "<option value=\"webhook\">自定义 Webhook</option>"
                + "<option value=\"dingtalk\">钉钉群机器人</option>"
                + "<option value=\"wecom\">企业微信机器人</option>"
                + "<option value=\"email\">邮箱（SMTP）</option>"
                + "<option value=\"sms\">转发到手机号</option>"
                + "<option value=\"serverchan\">Server酱</option>"
                + "<option value=\"telegram\">Telegram Bot</option>"
                + "</select>"

                + "<div id=\"f_bark\" class=\"ch-fields\">"
                + "<label>Bark Key</label><input id=\"barkKey\" placeholder=\"Bark 推送密钥\">"
                + "<label>Bark 服务器（可空，默认官方）</label><input id=\"barkServer\" placeholder=\"https://api.day.app\">"
                + "</div>"

                + "<div id=\"f_webhook\" class=\"ch-fields\">"
                + "<label>Webhook URL</label><input id=\"webhookUrl\" placeholder=\"https://example.com/hook\">"
                + "</div>"

                + "<div id=\"f_dingtalk\" class=\"ch-fields\">"
                + "<label>钉钉机器人 access_token</label><input id=\"dingtalkToken\" placeholder=\"粘贴机器人 Webhook 完整地址，或仅填 access_token 部分\">"
                + "<label>加签密钥（可选，不填则不加签）</label><input id=\"dingtalkSecret\" placeholder=\"SEC 开头密钥\">"
                + "</div>"

                + "<div id=\"f_wecom\" class=\"ch-fields\">"
                + "<label>企业微信机器人 key</label><input id=\"wecomKey\" placeholder=\"粘贴机器人 Webhook 完整地址，或仅填 key 部分\">"
                + "</div>"

                + "<div id=\"f_email\" class=\"ch-fields\">"
                + "<label>SMTP 服务器</label><input id=\"emailHost\" placeholder=\"smtp.qq.com\">"
                + "<label>端口</label><input id=\"emailPort\" placeholder=\"465\">"
                + "<small style=\"color:#9ca3af\">端口 465 自动走 SSL；25/587 会自动升级 TLS（StartTLS），不用手动选</small>"
                + "<label>发件邮箱</label><input id=\"emailUser\" placeholder=\"you@qq.com\">"
                + "<label>授权码 / 密码</label><input id=\"emailPass\" type=\"password\" placeholder=\"SMTP 授权码（不是邮箱登录密码）\">"
                + "<label>收件邮箱</label><input id=\"emailTo\" placeholder=\"target@example.com\">"
                + "<small style=\"color:#9ca3af\">QQ/163 邮箱需在网页版「设置-账户」开启 SMTP 并获取授权码；多个收件人用逗号分隔</small>"
                + "</div>"

                + "<div id=\"f_sms\" class=\"ch-fields\">"
                + "<label>转发目标手机号</label><input id=\"smsPhone\" placeholder=\"13800000000\">"
                + "<small style=\"color:#9ca3af\">收到的短信会用本机 SIM 再发一条到该号码</small>"
                + "</div>"

                + "<div id=\"f_serverchan\" class=\"ch-fields\">"
                + "<label>Server酱 SendKey</label><input id=\"serverchanKey\" placeholder=\"SCT 开头的 key\">"
                + "</div>"

                + "<div id=\"f_telegram\" class=\"ch-fields\">"
                + "<label>Bot Token</label><input id=\"telegramToken\" placeholder=\"123456:ABC...\">"
                + "<label>Chat ID</label><input id=\"telegramChatid\" placeholder=\"聊天 ID\">"
                + "</div>"

                + "<label>本机号码（可选）</label><input id=\"localNumber\" placeholder=\"留空则自动读取设备卡号\">"

                + "<div class=\"status-row\" style=\"margin-top:14px\">"
                + "<button class=\"btn\" onclick=\"saveSms()\">保存配置</button>"
                + "<button class=\"btn ghost\" onclick=\"testSms()\">测试推送</button></div>"
                + "</div></div>"

                // 短信记录
                + "<div class=\"panel\"><div class=\"panel-title\">短信记录"
                + "<button class=\"mini\" onclick=\"loadSms()\">刷新</button></div>"
                + "<div id=\"smsList\"><div class=\"muted\">暂无短信（收/发后自动显示，最多保留 200 条）</div></div></div>"
                + "</div>"

                // ---------- 右键菜单 ----------
                + "<div class=\"ctx-menu\" id=\"ctxMenu\">"
                + "<div onclick=\"sendKey(4)\">◀ 返回键</div>"
                + "<div onclick=\"sendKey(3)\">● 主页键</div>"
                + "<div onclick=\"sendKey(187)\">▣ 后台任务</div>"
                + "<div onclick=\"refreshScreen()\">刷新画面</div>"
                + "</div>"

                + "<div id=\"toast\"></div>"
                + "<script>"
                + "var PAGES=5;"
                + "var screenTimer=null,screenRunning=false;"
                + "var touchStart=null,longPressTimer=null;"
                + "var screenCfg={display:0,rotation:0,background:true};"
                + "function toast(t){var e=document.getElementById('toast');e.textContent=t;"
                + "e.style.opacity=1;clearTimeout(e._t);e._t=setTimeout(function(){e.style.opacity=0},2600)}"
                + "function esc(s){return String(s==null?'':s).replace(/&/g,'&amp;').replace(/</g,'&lt;')"
                + ".replace(/>/g,'&gt;').replace(/\"/g,'&quot;')}"
                + "function showTab(i){"
                + "for(var n=0;n<PAGES;n++){"
                + "document.getElementById('page'+n).style.display=(n===i?'block':'none');"
                + "document.getElementById('tab'+n).className='tab'+(n===i?' active':'')}}"
                + "function setSw(btn,on){if(btn)btn.className='switch'+(on?' on':'')}"
                + "function sigBar(l){var p=Math.max(0,Math.min(4,Math.round(l)));"
                + "var s='';for(var i=0;i<4;i++){s+=(i<p?'▮':'▯')}return s}"
                + "function cell(k,v){return '<div class=\"cell\"><b>'+esc(k)+'</b><span>'+esc(v)+'</span></div>'}"
                + "async function loadDevice(){"
                + "try{var d=await (await fetch('/device')).json();"
                + "var sig=(d.signalDbm===null)?'无信号':(d.signalDbm+' dBm · '+sigBar(d.signalLevel));"
                + "var h=cell('信号强度',sig)+cell('网络制式',d.networkType)+cell('运营商',d.operator)"
                + "+cell('VoLTE',d.volte||'未知')"
                + "+cell('IMEI',d.imei)+cell('WiFi SSID',d.ssid)+cell('MAC 地址',d.mac)"
                + "+cell('设备型号',d.model)+cell('Android 版本',d.android)"
                + "+cell('Root 权限',d.root?'已获取':'未获取')+cell('Magisk 版本',d.magisk)"
                + "+cell('飞行模式',d.airplaneMode?'已开启':'已关闭')"
                + "+cell('无障碍服务',d.accessibilityEnabled?'已开启':'未开启');"
                + "document.getElementById('deviceInfo').innerHTML=h;"
                + "var about=cell('基带版本',d.baseband)+cell('设备型号',d.model)+cell('厂商',d.manufacturer)"
                + "+cell('硬件平台',d.hardware)+cell('内核版本',d.kernel)+cell('Android 版本',d.android)"
                + "+cell('设备类别（APK 识别）',d.deviceLabel||'未知')"
                + "+cell('VoLTE 检测',(d.volte||'未知')+'（'+(d.volteDetail||'')+'）');"
                + "document.getElementById('aboutInfo').innerHTML=about;"
                + "setSw(document.getElementById('wifiSw'),d.wifiEnabled);"
                + "setSw(document.getElementById('dataSw'),d.dataEnabled);"
                + "setSw(document.getElementById('dataAutoSw'),d.dataAuto);"
                + "setSw(document.getElementById('apSw'),d.wifiApEnabled);"
                + "setSw(document.getElementById('stayonSw'),d.screenAlwaysOn);"
                + "setSw(document.getElementById('airplaneSw'),d.airplaneMode);"
                + "setSw(document.getElementById('autocloseSw'),d.autoCloseAirplane);"
                + "document.getElementById('wifiState').textContent=d.wifiEnabled?('已连接 '+(d.ssid||'')):'已关闭';"
                + "document.getElementById('dataState').textContent=d.dataEnabled?'已开启':'已关闭';"
                + "document.getElementById('dataAutoState').textContent=d.dataAuto?'已开启':'已关闭';"
                + "document.getElementById('apState').textContent=d.wifiApEnabled?'已开启':'已关闭';"
                + "document.getElementById('stayonState').textContent=d.screenAlwaysOn?'已常亮':'系统默认';"
                + "document.getElementById('airplaneState').textContent=d.airplaneMode?'已开启':'已关闭';"
                + "document.getElementById('autocloseState').textContent=autoCloseText(d.autoCloseAirplane,d.autoCloseUserSet,d.deviceLabel);"
                + "var rb=document.getElementById('rootBadge');"
                + "rb.className='badge '+(d.root?'ok':'no');rb.textContent=d.root?'已获取 Root 权限':'未获取 Root 权限';"
                + "document.getElementById('modeAp').className='mode-btn'+(d.wifiApEnabled?' active':'');"
                + "document.getElementById('modeSta').className='mode-btn'+(!d.wifiApEnabled?' active':'');"
                + "document.getElementById('simSlot0').className='mode-btn'+(d.simSlot===0?' active':'');"
                + "document.getElementById('simSlot1').className='mode-btn'+(d.simSlot===1?' active':'');"
                + "document.getElementById('simState').textContent='当前卡：'+(d.simSlot===0?'卡一（外置）':(d.simSlot===1?'卡二（内置）':'未知'))}"
                + "catch(e){document.getElementById('deviceInfo').innerHTML='<div class=\"muted\">读取失败</div>'}}"
                + "async function toggleWifi(){var b=document.getElementById('wifiSw');"
                + "try{var w=await (await fetch('/wifi/toggle')).json();setSw(b,w.enabled);"
                + "document.getElementById('wifiState').textContent=w.enabled?('已连接 '+(w.ssid||'')):'已关闭';"
                + "toast(w.enabled?'WiFi 已开启':'WiFi 已关闭')}catch(e){toast('操作失败')}}"
                + "async function toggleData(){var b=document.getElementById('dataSw');"
                + "try{var d=await (await fetch('/data/toggle')).json();setSw(b,d.enabled);"
                + "document.getElementById('dataState').textContent=d.enabled?'已开启':'已关闭';"
                + "toast(d.enabled?'数据已开启':'数据已关闭')}catch(e){toast('操作失败')}}"
                + "async function toggleDataAuto(){var b=document.getElementById('dataAutoSw');"
                + "var cur=b.className.indexOf('on')>=0;"
                + "try{var d=await (await fetch('/data/auto?on='+(!cur))).json();"
                + "setSw(b,d.auto);document.getElementById('dataAutoState').textContent=d.auto?'已开启':'已关闭';"
                + "toast(d.auto?'已开启自动关流量':'已关闭自动关流量')}catch(e){toast('操作失败')}}"
                + "async function toggleAp(){var b=document.getElementById('apSw');"
                + "toast('切换热点中…');"
                + "try{var d=await (await fetch('/wifi/ap/toggle')).json();setSw(b,d.enabled);"
                + "document.getElementById('apState').textContent=d.enabled?'已开启':'已关闭';"
                + "toast(d.enabled?'热点已开启':'热点已关闭');setTimeout(loadDevice,1200)}"
                + "catch(e){toast('操作失败')}}"
                + "async function toggleStayOn(){var b=document.getElementById('stayonSw');"
                + "var cur=b.className.indexOf('on')>=0;"
                + "toast(cur?'关闭常亮中…':'开启常亮中…');"
                + "try{var d=await (await fetch('/screen/stayon?on='+(!cur))).json();setSw(b,d.alwaysOn);"
                + "document.getElementById('stayonState').textContent=d.alwaysOn?'已常亮':'系统默认';"
                + "toast(d.alwaysOn?'已强制常亮':'已恢复系统默认')}catch(e){toast('操作失败')}}"
                + "async function toggleAirplane(){var b=document.getElementById('airplaneSw');"
                + "var cur=b.className.indexOf('on')>=0;"
                + "toast(cur?'关闭飞行模式中…':'开启飞行模式中…');"
                + "try{var d=await (await fetch('/airplane/toggle')).json();"
                + "setSw(b,d.on);document.getElementById('airplaneState').textContent=d.on?'已开启':'已关闭';"
                + "toast(d.on?'飞行模式已开启':'飞行模式已关闭');if(!d.ok)toast(d.msg||'')}"
                + "catch(e){toast('操作失败')}}"
                + "function autoCloseText(auto,userSet,label){"
                + "if(auto)return userSet?'已开启 · 手动':'已开启 · 设备默认';"
                + "return userSet?'已关闭 · 手动':'已关闭 · '+(label||'非纸盒设备')+' 默认'}"
                + "async function toggleAutoClose(){var b=document.getElementById('autocloseSw');"
                + "var cur=b.className.indexOf('on')>=0;"
                + "try{var d=await (await fetch('/airplane/autoclose?on='+(!cur))).json();"
                + "setSw(b,d.autoClose);document.getElementById('autocloseState').textContent=autoCloseText(d.autoClose,d.autoCloseUserSet,d.deviceLabel);"
                + "toast(d.autoClose?'已开启自动关闭':'已关闭自动关闭')}catch(e){toast('操作失败')}}"
                + "async function loadSms(){var box=document.getElementById('smsList');"
                + "try{var d=await (await fetch('/sms/list')).json();"
                + "if(!d.length){box.innerHTML='<div class=\"muted\">暂无短信（收/发后自动显示，最多保留 200 条）</div>';return}"
                + "var h='';"
                + "for(var i=0;i<d.length;i++){var s=d[i];var isSend=s.type==='send';"
                + "var tag=isSend?'<span class=\"tag ok\">已发出</span>':"
                + "'<span class=\"tag '+(s.pushed?'ok':'no')+'\">'+(s.pushed?'已推送':'未推送')+'</span>';"
                + "h+='<div class=\"sms-item\"><div class=\"head\"><span class=\"from\">'"
                + "+(isSend?'发 → ':'收 ← ')+esc(s.from||'未知号码')+'</span>'"
                + "+'<span class=\"time\">'+esc(s.time)+'</span></div>'"
                + "+'<div class=\"body\">'+esc(s.body)+'</div>'+tag+'</div>'}"
                + "box.innerHTML=h}catch(e){box.innerHTML='<div class=\"muted\">读取失败</div>'}}"
                + "async function loadSmsConfig(){try{var d=await (await fetch('/sms/config')).json();"
                + "setSw(document.getElementById('smsSw'),d.enabled);"
                + "setSw(document.getElementById('hideLocalSw'),d.hideLocal);"
                + "setSw(document.getElementById('maskSenderSw'),d.maskSender);"
                + "document.getElementById('smsState').textContent=d.enabled?'已开启':'已关闭';"
                + "document.getElementById('smsEnabledState').textContent=d.enabled?'· 已开启':'· 已关闭';"
                + "var sv=function(id,v){var e=document.getElementById(id);if(e)e.value=v||''};"
                + "sv('barkKey',d.barkKey);sv('barkServer',d.barkServer);sv('webhookUrl',d.webhookUrl);"
                + "sv('dingtalkToken',d.dingtalkToken);sv('dingtalkSecret',d.dingtalkSecret);"
                + "sv('wecomKey',d.wecomKey);sv('emailHost',d.emailHost);sv('emailPort',d.emailPort);"
                + "sv('emailUser',d.emailUser);sv('emailPass',d.emailPass);"
                + "sv('emailTo',d.emailTo);sv('smsPhone',d.smsPhone);sv('serverchanKey',d.serverchanKey);"
                + "sv('telegramToken',d.telegramToken);sv('telegramChatid',d.telegramChatid);"
                + "sv('localNumber',d.localNumber);"
                + "pickChannel(d.channel||'bark')"
                + "}catch(e){}}"
                + "function pickChannel(c){var ids=['bark','webhook','dingtalk','wecom','email','sms','serverchan','telegram'];"
                + "for(var i=0;i<ids.length;i++){var el=document.getElementById('f_'+ids[i]);"
                + "if(el)el.style.display=(ids[i]===c?'block':'none')}"
                + "var s=document.getElementById('chSelect');if(s)s.value=c}"
                + "async function saveSms(){var ch=document.getElementById('chSelect').value;"
                + "var g=function(id){var e=document.getElementById(id);return e?e.value:''};"
                + "var q='channel='+ch"
                + "+'&barkKey='+encodeURIComponent(g('barkKey'))+'&barkServer='+encodeURIComponent(g('barkServer'))"
                + "+'&webhookUrl='+encodeURIComponent(g('webhookUrl'))"
                + "+'&dingtalkToken='+encodeURIComponent(g('dingtalkToken'))+'&dingtalkSecret='+encodeURIComponent(g('dingtalkSecret'))"
                + "+'&wecomKey='+encodeURIComponent(g('wecomKey'))"
                + "+'&emailHost='+encodeURIComponent(g('emailHost'))+'&emailPort='+encodeURIComponent(g('emailPort'))"
                + "+'&emailUser='+encodeURIComponent(g('emailUser'))"
                + "+'&emailPass='+encodeURIComponent(g('emailPass'))+'&emailTo='+encodeURIComponent(g('emailTo'))"
                + "+'&smsPhone='+encodeURIComponent(g('smsPhone'))+'&serverchanKey='+encodeURIComponent(g('serverchanKey'))"
                + "+'&telegramToken='+encodeURIComponent(g('telegramToken'))+'&telegramChatid='+encodeURIComponent(g('telegramChatid'))"
                + "+'&localNumber='+encodeURIComponent(g('localNumber'))"
                + "+'&hideLocal='+(document.getElementById('hideLocalSw').className.indexOf('on')>=0)"
                + "+'&maskSender='+(document.getElementById('maskSenderSw').className.indexOf('on')>=0);"
                + "try{var r=await (await fetch('/sms/save?'+q)).json();toast(r.ok?'配置已保存':'保存失败')}catch(e){toast('保存失败')}}"
                + "async function testSms(){toast('正在发送测试推送…');"
                + "try{var r=await (await fetch('/sms/test')).json();toast(r.msg||'已发送')}catch(e){toast('测试失败')}}"
                + "async function toggleSms(){var b=document.getElementById('smsSw');"
                + "var cur=b.className.indexOf('on')>=0;"
                + "try{var d=await (await fetch('/sms/toggle?on='+(!cur))).json();"
                + "setSw(b,d.enabled);document.getElementById('smsState').textContent=d.enabled?'已开启':'已关闭';"
                + "document.getElementById('smsEnabledState').textContent=d.enabled?'· 已开启':'· 已关闭';"
                + "toast(d.enabled?'短信转发已开启':'短信转发已关闭')}catch(e){toast('操作失败')}}"
                + "async function toggleHideLocal(){var b=document.getElementById('hideLocalSw');"
                + "var cur=b.className.indexOf('on')>=0;"
                + "try{var d=await (await fetch('/sms/hidelocal?on='+(!cur))).json();"
                + "setSw(b,d.hideLocal);toast(d.hideLocal?'已开启本机号码隐藏':'已关闭本机号码隐藏')}catch(e){toast('操作失败')}}"
                + "async function toggleMaskSender(){var b=document.getElementById('maskSenderSw');"
                + "var cur=b.className.indexOf('on')>=0;"
                + "try{var d=await (await fetch('/sms/masksender?on='+(!cur))).json();"
                + "setSw(b,d.maskSender);toast(d.maskSender?'已开启来信号码脱敏':'已关闭来信号码脱敏')}catch(e){toast('操作失败')}}"
                + "async function sendSms(){var p=document.getElementById('sendPhone').value.trim();"
                + "var t=document.getElementById('sendText').value.trim();"
                + "if(!p||!t){toast('请填写收件号码和内容');return}"
                + "toast('正在发送…');"
                + "try{var r=await (await fetch('/sms/send?phone='+encodeURIComponent(p)+'&text='+encodeURIComponent(t))).json();"
                + "toast(r.msg||'已发送');if(r.ok){document.getElementById('sendText').value='';loadSms()}}"
                + "catch(e){toast('发送失败')}}"
                + "async function loadSim(){"
                + "try{var d=await (await fetch('/sim/current')).json();"
                + "document.getElementById('simSlot0').className='mode-btn'+(d.slot===0?' active':'');"
                + "document.getElementById('simSlot1').className='mode-btn'+(d.slot===1?' active':'');"
                + "document.getElementById('simState').textContent='当前卡：'+(d.slot===0?'卡一（外置）':(d.slot===1?'卡二（内置）':'未知'))+' · 卡状态：'+d.state;"
                + "}catch(e){document.getElementById('simState').textContent='读取失败'}}"
                + "async function switchSim(slot){toast('切卡中，请耐心等待…');"
                + "try{var r=await (await fetch('/sim/switch?slot='+slot)).json();toast(r.msg||'已提交');"
                + "setTimeout(loadSim,3000)}catch(e){toast('切卡请求失败')}}"
                + "async function loadSimAuto(){"
                + "try{var d=await (await fetch('/sim/auto')).json();"
                + "setSw(document.getElementById('simAutoSw'),d.auto);"
                + "document.getElementById('simAutoState').textContent=d.auto?'已开启':'已关闭'}"
                + "catch(e){}}"
                + "async function toggleSimAuto(){var b=document.getElementById('simAutoSw');"
                + "var cur=b.className.indexOf('on')>=0;"
                + "try{var d=await (await fetch('/sim/auto?on='+(!cur))).json();"
                + "setSw(b,d.auto);document.getElementById('simAutoState').textContent=d.auto?'已开启':'已关闭';"
                + "toast(d.auto?'已开启开机自动切外置卡':'已关闭开机自动切外置卡')}catch(e){toast('操作失败')}}"
                + "async function loadNetMode(){"
                + "try{var d=await (await fetch('/netmode/state')).json();"
                + "var box=document.getElementById('netmodeBtns');var html='';"
                + "(d.modes||[]).forEach(function(m){"
                + "html+='<button class=\"mode-btn'+(m.active?' active':'')+'\" onclick=\"setNetMode(\\''+m.key+'\\')\">'+m.label+'</button>';});"
                + "box.innerHTML=html;"
                + "document.getElementById('netmodeState').textContent='当前模式：'+d.label;"
                + "}catch(e){document.getElementById('netmodeState').textContent='读取失败'}}"
                + "async function setNetMode(key){toast('"
                + "切换网络模式中，基带会重新搜网…"
                + "');"
                + "var b=(typeof event!=='undefined'&&event.target)?event.target:null;if(b)b.disabled=true;"
                + "try{var r=await (await fetch('/netmode/set?key='+key)).json();"
                + "toast(r.ok?((r.msg||'已生效')+'：'+r.label):(r.msg||'切换失败'));"
                + "setTimeout(loadNetMode,2500)}catch(e){toast('切换请求失败')}"
                + "finally{if(b)b.disabled=false}}"
                + "async function loadCert(){"
                + "try{var d=await (await fetch('/cert/state')).json();"
                + "var sel=document.getElementById('certMode');"
                + "(d.modes||[]).forEach(function(m){"
                + "var o=null;for(var i=0;i<sel.options.length;i++){"
                + "if(sel.options[i].value===m.value)o=sel.options[i];}"
                + "if(!o){o=document.createElement('option');o.value=m.value;sel.add(o);}"
                + "o.text=(m.value==='once')?'一次更新（立即更新一次，之后不再自动）':m.label;});"
                + "sel.value=d.mode;"
                + "document.getElementById('certState').textContent="
                + "d.updating?'正在更新证书…':d.lastResult;"
                + "document.getElementById('certInfo').innerHTML="
                + "cell('当前证书包',d.source)+cell('发布日期',d.bundleDate)"
                + "+cell('根证书',d.count+' 张')+cell('上次更新',d.lastUpdate)"
                + "+cell('下次检查',d.nextCheck)+cell('HTTPS 自检',d.test);"
                + "if(d.updating)setTimeout(loadCert,2000);"
                + "}catch(e){document.getElementById('certState').textContent='读取失败'}}"
                + "async function setCertMode(v){"
                + "try{var r=await (await fetch('/cert/mode?value='+encodeURIComponent(v))).json();"
                + "toast(r.msg);setTimeout(loadCert,1500)}catch(e){toast('设置失败')}}"
                + "async function updateCertOnce(){"
                + "try{var r=await (await fetch('/cert/update')).json();toast(r.msg);"
                + "setTimeout(loadCert,1500)}catch(e){toast('更新请求失败')}}"
                + "var updateInfo=null,updateTimer=null;"
                + "function renderUpdateState(d){"
                + "var cur=d.currentVersion||'';var st=document.getElementById('updateState');"
                + "if(!st)return;var info=d.info||updateInfo;"
                + "if(d.state==='downloading'||d.state==='verifying'){"
                + "var pct=d.total>0?Math.floor(d.done*100/d.total):d.progress;"
                + "st.textContent='当前版本：v'+cur+' · '+(d.message||'正在下载…')+(pct>=0?(' '+pct+'%'):'');}"
                + "else if(d.state==='installing'){st.textContent='当前版本：v'+cur+' · '+(d.message||'正在安装…');}"
                + "else if(d.state==='error'){st.textContent='当前版本：v'+cur+' · '+(d.message||'操作失败');}"
                + "else{st.textContent='当前版本：v'+cur+' · 更新源：'+(d.mirrorLabel||'自动');}"
                + "var sel=document.getElementById('updateMirror');"
                + "if(sel&&d.mirrors){if(!sel.options.length){d.mirrors.forEach(function(m){"
                + "var o=document.createElement('option');o.value=m.id;o.text=m.label;sel.add(o);});}"
                + "sel.value=d.mirror||'auto';}"
                + "var cw=document.getElementById('updateCustomWrap');"
                + "if(cw)cw.style.display=(d.mirror==='custom')?'block':'none';"
                + "var cp=document.getElementById('updateCustomPrefix');"
                + "if(cp&&document.activeElement!==cp)cp.value=d.customPrefix||'';"
                + "var pr=document.getElementById('updateProgress');"
                + "if(pr)pr.textContent=(d.message&&d.state!=='idle')?d.message:'';"
                + "if(info){var btn=document.getElementById('updateInstallBtn');"
                + "if(btn)btn.style.display=(info.hasUpdate&&d.state!=='downloading'&&d.state!=='verifying'&&d.state!=='installing')?'inline-block':'none';"
                + "var nt=document.getElementById('updateNotes');"
                + "if(nt){if(info.hasUpdate){nt.textContent='发现新版本 v'+(info.latestVersion||'')+' · 来源：'+(info.source||'')+(info.publishedAt?(' · '+info.publishedAt):'')+(info.notes?('\\n'+info.notes):'');}"
                + "else if(info.ok){nt.textContent='已是最新版本（来源：'+(info.source||'')+'）';}else{nt.textContent='';}}}}"
                + "async function loadUpdate(){"
                + "try{var d=await (await fetch('/update/state')).json();"
                + "if(d.info)updateInfo=d.info;renderUpdateState(d);clearTimeout(updateTimer);"
                + "if(d.state==='downloading'||d.state==='verifying'||d.state==='installing'){updateTimer=setTimeout(loadUpdate,1500);}"
                + "}catch(e){var st=document.getElementById('updateState');"
                + "if(st)st.textContent='状态读取失败（若正在安装，桌面重启后刷新页面即可）';}}"
                + "async function checkUpdate(){"
                + "var st=document.getElementById('updateState');if(st)st.textContent='正在检测更新…';"
                + "toast('正在检查更新…');"
                + "try{var info=await (await fetch('/update/check')).json();updateInfo=info;"
                + "if(!info.ok){toast('检测失败：'+(info.error||'网络不可用'));}"
                + "else if(info.hasUpdate){toast('发现新版本 v'+info.latestVersion);}"
                + "else{toast('已是最新版本 v'+info.currentVersion);}"
                + "loadUpdate();}catch(e){toast('检测请求失败');loadUpdate();}}"
                + "async function installUpdate(){"
                + "if(!updateInfo||!updateInfo.hasUpdate){toast('请先检测更新');return;}"
                + "toast('开始下载更新…');"
                + "try{var r=await (await fetch('/update/install')).json();toast(r.msg||'');loadUpdate();}"
                + "catch(e){toast('请求失败');loadUpdate();}}"
                + "async function setUpdateMirror(v){"
                + "try{var r=await (await fetch('/update/mirror?id='+encodeURIComponent(v))).json();"
                + "toast(r.ok?'已切换更新源：'+(r.mirrorLabel||v):'设置失败');loadUpdate();}"
                + "catch(e){toast('设置失败');}}"
                + "async function saveUpdateCustom(){"
                + "var el=document.getElementById('updateCustomPrefix');var v=el?el.value:'';"
                + "try{var r=await (await fetch('/update/custom?prefix='+encodeURIComponent(v))).json();"
                + "toast(r.msg||'');loadUpdate();}catch(e){toast('保存失败');}}"
                + "async function loadAdb(){"
                + "try{var d=await (await fetch('/adb/state')).json();"
                + "setSw(document.getElementById('adbSw'),d.enabled);"
                + "setSw(document.getElementById('adbAutoSw'),d.auto);"
                + "document.getElementById('adbState').textContent=d.enabled?(d.listening?('已开启 · 端口 '+d.port):'已开启 · 端口未监听(重启adbd中)'):'已关闭';"
                + "document.getElementById('adbAutoState').textContent=d.auto?'已开启':'已关闭';"
                + "var ips=d.ips||[];"
                + "var addr=ips.map(function(ip){return ip+':'+d.port}).join('  ');"
                + "document.getElementById('adbInfo').textContent=d.enabled?"
                + "('连接地址：'+(addr||'未知')+'  · 手机需与设备同一网络(连设备热点)，再用「甲壳虫 ADB」输入该地址'):"
                + "'开启后，手机连上设备热点、用「甲壳虫 ADB 助手」输入地址即可连接/投屏';"
                + "}catch(e){document.getElementById('adbInfo').textContent='读取失败'}}"
                + "async function toggleAdb(){var b=document.getElementById('adbSw');"
                + "var cur=b.className.indexOf('on')>=0;toast(cur?'关闭无线 ADB 中…':'开启无线 ADB 中…');"
                + "try{var d=await (await fetch('/adb/toggle')).json();setSw(b,d.enabled);"
                + "loadAdb();toast(d.enabled?'无线 ADB 已开启':'无线 ADB 已关闭')}catch(e){toast('操作失败')}}"
                + "async function toggleAdbAuto(){var b=document.getElementById('adbAutoSw');"
                + "var cur=b.className.indexOf('on')>=0;"
                + "try{var d=await (await fetch('/adb/auto?on='+(!cur))).json();"
                + "setSw(b,d.auto);document.getElementById('adbAutoState').textContent=d.auto?'已开启':'已关闭';"
                + "toast(d.auto?'已开启开机自动':'已关闭开机自动')}catch(e){toast('操作失败')}}"
                + "function applyScreenCfg(){var img=document.getElementById('screenImg');"
                + "var box=document.getElementById('screenBox');"
                + "if(img)img.style.transform=screenCfg.rotation?'rotate('+screenCfg.rotation+'deg)':'none';"
                + "if(box)box.style.background=screenCfg.background?'#0f172a':'#ffffff'}"
                + "function updateScreenCfgUi(){"
                + "document.getElementById('rotBtn').textContent='方向：'+(screenCfg.rotation?'横屏':'竖屏');"
                + "document.getElementById('dispBtn').textContent='屏幕：'+(screenCfg.display?'副屏':'主屏');"
                + "document.getElementById('bgBtn').textContent='背景：'+(screenCfg.background?'深色':'浅色');"
                + "applyScreenCfg()}"
                + "async function saveScreenCfg(){"
                + "try{await fetch('/screen/config/save?display='+screenCfg.display"
                + "+'&rotation='+screenCfg.rotation+'&background='+(screenCfg.background?1:0))}catch(e){}}"
                + "async function loadScreenConfig(){try{var d=await (await fetch('/screen/config')).json();"
                + "screenCfg=d;updateScreenCfgUi()}catch(e){}}"
                + "function toggleRotation(){screenCfg.rotation=screenCfg.rotation?0:90;updateScreenCfgUi();"
                + "saveScreenCfg();toast(screenCfg.rotation?'已切换横屏':'已切换竖屏')}"
                + "function toggleDisplay(){screenCfg.display=screenCfg.display?0:1;updateScreenCfgUi();"
                + "saveScreenCfg();toast(screenCfg.display?'已切换副屏':'已切换主屏')}"
                + "function toggleBackground(){screenCfg.background=!screenCfg.background;updateScreenCfgUi();"
                + "saveScreenCfg();toast(screenCfg.background?'已启用深色背景':'已启用浅色背景')}"
                + "async function loadAutoWifi(){try{var d=await (await fetch('/wifi/autoconnect')).json();"
                + "setSw(document.getElementById('autoWifiSw'),d.enabled);"
                + "document.getElementById('autoWifiState').textContent=d.enabled?'已开启':'已关闭';"
                + "var g=function(id,v){var e=document.getElementById(id);if(e)e.value=v||''};"
                + "g('autoWifiSsid',d.ssid);g('autoWifiPwd',d.pwd);g('autoWifiSec',d.sec);"
                + "document.getElementById('autoWifiInfo').textContent=d.connected"
                + "?('当前已连接：'+d.connected):(d.ssid?('目标热点：'+d.ssid+' · 未连接'):'请填写目标热点信息');"
                + "try{var sv=await (await fetch('/wifi/saved')).json();var ss=sv.saved||[];"
                + "var cb=document.getElementById('savedWifiChips');"
                + "if(!ss.length){cb.innerHTML='<div class=\"muted\">本机暂无已保存的 WiFi</div>'}"
                + "else{var ch='<span class=\"chip-lbl\">本机已保存：</span>';"
                + "for(var i=0;i<ss.length;i++){ch+='<button class=\"chip\" onclick=\"pickSaved(this)\" data-ssid=\"'+esc(ss[i].ssid)+'\" data-sec=\"'+ss[i].sec+'\">'+esc(ss[i].ssid)+'</button>'}"
                + "cb.innerHTML=ch}"
                + "}catch(e){}"
                + "}catch(e){}}"
                + "async function toggleAutoWifi(){var b=document.getElementById('autoWifiSw');"
                + "var cur=b.className.indexOf('on')>=0;var next=!cur;"
                + "setSw(b,next);document.getElementById('autoWifiState').textContent=next?'已开启':'已关闭';"
                + "try{await fetch('/wifi/autoconnect/save?enabled='+(next?1:0));"
                + "toast(next?'已开启自动连接':'已关闭自动连接');loadAutoWifi()}"
                + "catch(e){setSw(b,cur);document.getElementById('autoWifiState').textContent=cur?'已开启':'已关闭';"
                + "toast('操作失败')}}"
                + "async function saveAutoWifi(){var g=function(id){var e=document.getElementById(id);return e?e.value:''};"
                + "var ssid=g('autoWifiSsid').trim();"
                + "if(!ssid){toast('请填写 WiFi 名称');return}"
                + "try{await fetch('/wifi/autoconnect/save?ssid='+encodeURIComponent(ssid)"
                + "+'&pwd='+encodeURIComponent(g('autoWifiPwd'))+'&sec='+g('autoWifiSec'));"
                + "toast('已保存');loadAutoWifi()}catch(e){toast('保存失败')}}"
                + "async function connectAutoWifiNow(){toast('正在连接…');"
                + "try{var r=await (await fetch('/wifi/autoconnect/connect')).json();toast(r.msg||'已提交');"
                + "setTimeout(loadAutoWifi,3000)}catch(e){toast('连接失败')}}"
                + "async function loadUsb(){try{var d=await (await fetch('/usb/state')).json();"
                + "setSw(document.getElementById('usbAutoSw'),d.auto);"
                + "document.getElementById('usbAutoState').textContent=d.auto?'已开启':'已关闭';"
                + "document.getElementById('usbInfo').textContent=d.enabled"
                + "?'USB 网络已连接电脑':'USB 网络未连接（开机将自动开启）'}"
                + "catch(e){}}"
                + "async function toggleUsbAuto(){var b=document.getElementById('usbAutoSw');"
                + "var cur=b.className.indexOf('on')>=0;"
                + "try{await fetch('/usb/auto?on='+(!cur));loadUsb();"
                + "toast(cur?'已关闭开机自动开启 USB 网络':'已开启开机自动开启 USB 网络')}catch(e){toast('操作失败')}}"
                + "async function usbToggle(){toast('正在开启 USB 网络共享…');"
                + "try{var r=await (await fetch('/usb/toggle')).json();toast(r.msg||'已提交');"
                + "setTimeout(loadUsb,4000)}catch(e){toast('操作失败')}}"
                + "async function setMode(mode){toast('切换模式中…');"
                + "try{var r=await (await fetch('/wifi/mode?mode='+mode)).json();toast(r.msg||'完成');"
                + "setTimeout(loadDevice,1500)}catch(e){toast('切换失败')}}"
                + "async function scanWifi(){var box=document.getElementById('wifiList');"
                + "box.innerHTML='<div class=\"muted\">扫描中…</div>';"
                + "try{var d=await (await fetch('/wifi/scan')).json();var ns=d.networks||[];"
                + "if(!ns.length){box.innerHTML='<div class=\"muted\">未发现 WiFi（请确认定位权限已开启）</div>';return}"
                + "ns.sort(function(a,b){if(a.saved!=b.saved)return a.saved?-1:1;return b.level-a.level});"
                + "var h='';"
                + "for(var i=0;i<ns.length;i++){var n=ns[i];"
                + "h+='<div class=\"wifi-item\"><div class=\"ssid\">'+esc(n.ssid)"
                + "+(n.saved?' <span class=\"badge ok\">已保存</span>':'')"
                + "+'<span class=\"sig\">'+sigBar(Math.round((n.level+100)/20))+' '+n.level+'dBm</span></div>'"
                + "+'<div><span class=\"sec\">'+n.sec+'</span>'"
                + "+'<button class=\"pick\" onclick=\"pickSaved(this)\" data-ssid=\"'+esc(n.ssid)+'\" data-sec=\"'+n.sec+'\">选定</button>'"
                + "+'<button class=\"go\" onclick=\"connectWifi(this)\" data-ssid=\"'+esc(n.ssid)+'\" data-sec=\"'+n.sec+'\">连接</button></div></div>'}"
                + "box.innerHTML=h"
                + "}catch(e){box.innerHTML='<div class=\"muted\">扫描失败</div>'}}"
                + "function pickSaved(btn){var ssid=btn.getAttribute('data-ssid');var sec=btn.getAttribute('data-sec');"
                + "var e=document.getElementById('autoWifiSsid');if(e)e.value=ssid;"
                + "var s=document.getElementById('autoWifiSec');if(s&&sec)s.value=sec;"
                + "toast('已选定 '+ssid+'，请填写密码后点「保存」')}"
                + "async function connectWifi(btn){var ssid=btn.getAttribute('data-ssid');"
                + "var sec=btn.getAttribute('data-sec');var pwd='';"
                + "if(sec!=='OPEN'){pwd=prompt('请输入 '+ssid+' 的密码：');if(pwd===null)return}"
                + "toast('连接中…');"
                + "try{var r=await (await fetch('/wifi/connect?ssid='+encodeURIComponent(ssid)"
                + "+'&sec='+sec+'&pwd='+encodeURIComponent(pwd))).json();toast(r.msg||'已提交')}"
                + "catch(e){toast('连接请求失败')}}"
                + "async function checkRoot(){var b=document.getElementById('rootBadge');"
                + "b.className='badge unk';b.textContent='检测中…';"
                + "try{var r=await (await fetch('/root/check')).json();"
                + "b.className='badge '+(r.root?'ok':'no');"
                + "b.textContent=r.root?'已获取 Root 权限':'未获取 Root 权限'}"
                + "catch(e){b.className='badge no';b.textContent='检测失败'}}"
                + "async function launch(pkg){try{var r=await fetch('/launch?pkg='+encodeURIComponent(pkg));"
                + "toast(await r.text())}catch(err){toast('请求失败：'+err)}}"
                + "async function sendKey(code){try{var r=await (await fetch('/key?code='+code)).json();"
                + "toast(r.msg==='ok'?'已发送按键':'发送失败（需 root）')}catch(e){toast('请求失败')}}"
                + "async function toggleScreen(){var btn=document.getElementById('screenBtn');"
                + "if(!screenRunning){screenRunning=true;btn.textContent='停止投屏';"
                + "document.getElementById('screenState').textContent='运行中';"
                + "document.getElementById('screenEmpty').style.display='none';"
                + "document.getElementById('screenImg').style.display='block';tickScreen()}"
                + "else{screenRunning=false;clearTimeout(screenTimer);btn.textContent='开始投屏';"
                + "document.getElementById('screenState').textContent='已停止'}}"
                + "async function tickScreen(){if(!screenRunning)return;"
                + "var img=document.getElementById('screenImg');"
                + "img.onerror=function(){img.style.opacity=.3};"
                + "img.onload=function(){img.style.opacity=1};"
                + "img.src='/screen?t='+Date.now();screenTimer=setTimeout(tickScreen,1200)}"
                + "function refreshScreen(){if(screenRunning){var img=document.getElementById('screenImg');"
                + "img.src='/screen?t='+Date.now()}else{toast('请先开始投屏')}}"
                + "function doTap(cx,cy){if(!screenRunning)return;var img=document.getElementById('screenImg');"
                + "var r=img.getBoundingClientRect();if(!r.width||!r.height)return;"
                + "var x=Math.round((cx-r.left)/r.width*img.naturalWidth);"
                + "var y=Math.round((cy-r.top)/r.height*img.naturalHeight);"
                + "toast('点击 ('+x+','+y+')');fetch('/tap?x='+x+'&y='+y).catch(function(){})}"
                + "function showCtx(x,y){var m=document.getElementById('ctxMenu');"
                + "m.style.display='block';"
                + "var mw=m.offsetWidth||140,mh=m.offsetHeight||180;"
                + "m.style.left=Math.min(x,window.innerWidth-mw-8)+'px';"
                + "m.style.top=Math.min(y,window.innerHeight-mh-8)+'px'}"
                + "function hideCtx(){document.getElementById('ctxMenu').style.display='none'}"
                + "function bindScreen(){var img=document.getElementById('screenImg');"
                + "var box=document.getElementById('screenBox');"
                + "img.addEventListener('dragstart',function(e){e.preventDefault()});"
                + "img.addEventListener('mousedown',function(e){touchStart={x:e.clientX,y:e.clientY}});"
                + "img.addEventListener('mouseup',function(e){if(!touchStart)return;"
                + "var dx=e.clientX-touchStart.x,dy=e.clientY-touchStart.y;"
                + "if(Math.abs(dx)<10&&Math.abs(dy)<10)doTap(e.clientX,e.clientY);touchStart=null});"
                + "img.addEventListener('touchstart',function(e){var t=e.touches[0];"
                + "touchStart={x:t.clientX,y:t.clientY}},{passive:true});"
                + "img.addEventListener('touchend',function(e){var t=e.changedTouches[0];"
                + "if(!touchStart)return;var dx=t.clientX-touchStart.x,dy=t.clientY-touchStart.y;"
                + "if(Math.abs(dx)<10&&Math.abs(dy)<10)doTap(t.clientX,t.clientY);touchStart=null},{passive:true});"
                + "box.addEventListener('contextmenu',function(e){e.preventDefault();showCtx(e.clientX,e.clientY)});"
                + "box.addEventListener('touchstart',function(e){var t=e.touches[0];"
                + "longPressTimer=setTimeout(function(){showCtx(t.clientX,t.clientY)},550)},{passive:true});"
                + "box.addEventListener('touchend',function(){clearTimeout(longPressTimer)},{passive:true});"
                + "box.addEventListener('touchmove',function(){clearTimeout(longPressTimer)},{passive:true});"
                + "document.addEventListener('click',function(e){if(!e.target.closest||!e.target.closest('#ctxMenu'))hideCtx()})}"
                + "function agreeNotice(){try{localStorage.setItem('ufi_notice_agreed','1')}catch(e){}"
                + "document.getElementById('noticeMask').style.display='none'}"
                + "function checkNotice(){var ok=false;"
                + "try{ok=localStorage.getItem('ufi_notice_agreed')==='1'}catch(e){}"
                + "if(!ok)document.getElementById('noticeMask').style.display='flex'}"
                + "async function powerAction(kind){"
                + "var msg=kind==='reboot'?'确认重启设备？网页会断开，约 1~2 分钟后恢复。'"
                + ":'确认关机？关机后设备断电，需重新插电开机。';"
                + "if(!window.confirm(msg))return;"
                + "try{var r=await (await fetch('/system/'+kind)).json();"
                + "toast(r.msg||'命令已下发')}catch(e){toast('命令已下发，网页即将断开')}}"
                + "checkNotice();"
                + "bindScreen();loadDevice();loadSmsConfig();loadSms();loadSimAuto();loadAdb();"
                + "loadScreenConfig();loadAutoWifi();loadUsb();loadNetMode();loadCert();loadUpdate();"
                + "</script></body></html>";
    }

    private String infoRow(String key, String value) {
        return "<div class=\"cell\"><b>" + escapeHtml(key) + "</b>"
                + escapeHtml(value) + "</div>";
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
