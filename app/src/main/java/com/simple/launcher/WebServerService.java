package com.simple.launcher;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/**
 * 前台服务：承载内置 HTTP 服务器，使其在后台持续运行，
 * 保证本机 IP / WiFi 局域网 IP 始终可访问 Web 控制台。
 */
public class WebServerService extends Service {

    private static final String TAG = "WebServerService";
    /** WiFi 连接看门狗轮询间隔（毫秒）。 */
    private static final long WIFI_WATCHDOG_INTERVAL_MS = 30000L;

    private HttpServer server;
    private Thread wifiWatchdog;
    private volatile boolean wifiWatchdogStop = false;

    @Override
    public void onCreate() {
        super.onCreate();
        // 桌面本体集成的最新网页 CA 根证书：即使桌面界面未打开，
        // 短信转发等 HTTPS 请求也能用上新根证书与 TLS 1.2
        CertificateManager.installDefault(getApplicationContext());
        // 按「关于本网页」里设置的周期，后台每小时检查一次是否该更新 CA 根证书包
        CertificateManager.startPeriodicCheck(getApplicationContext());
        server = new HttpServer(this, 8080);
        server.start();
        startWifiWatchdog();
    }

    /**
     * 启动 WiFi 连接看门狗：后台线程每 30 秒检查一次自动连 WiFi 是否掉线，
     * 掉线则自动重连（内部带 5 分钟失败退避，见 WifiAutoConnectManager.watchdogTick）。
     */
    private void startWifiWatchdog() {
        wifiWatchdog = new Thread(new Runnable() {
            @Override
            public void run() {
                while (!wifiWatchdogStop) {
                    try {
                        WifiAutoConnectManager.watchdogTick(getApplicationContext());
                    } catch (Exception e) {
                        Log.e(TAG, "WiFi 看门狗执行异常", e);
                    }
                    try {
                        Thread.sleep(WIFI_WATCHDOG_INTERVAL_MS);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
            }
        }, "WifiWatchdog");
        wifiWatchdog.setDaemon(true);
        wifiWatchdog.start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (Build.VERSION.SDK_INT >= 26) {
            startForeground(1, buildNotification());
        }
        // 加强开机自启：服务启动时兜底触发一次开机编排（BootTasks 内部去重，不会重复执行）
        BootTasks.schedule(this);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        wifiWatchdogStop = true;
        if (wifiWatchdog != null) {
            wifiWatchdog.interrupt();
        }
        if (server != null) {
            server.stop();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private Notification buildNotification() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel channel = new NotificationChannel(
                    "web_service",
                    getString(R.string.notif_channel),
                    NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(channel);

            Notification.Builder b = new Notification.Builder(this, "web_service")
                    .setContentTitle(getString(R.string.notif_title))
                    .setContentText(NetworkUtils.getAccessUrls(this))
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setOngoing(true);
            return b.build();
        }

        Notification.Builder b = new Notification.Builder(this)
                .setContentTitle(getString(R.string.notif_title))
                .setContentText(getString(R.string.notif_text))
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setOngoing(true);
        return b.build();
    }
}
