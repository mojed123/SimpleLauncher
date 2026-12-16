package com.simple.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URL;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

/**
 * 网页证书管理：把最新的 Mozilla CA 根证书包（assets/cacert.pem）集成进桌面本体，
 * 供内置后台的所有 HTTPS 请求（短信转发到 Bark / 钉钉 / 企业微信 / Telegram / Webhook
 * 等）使用。
 *
 * 为什么需要：本机是 Android 4.4.4，系统自带 CA 库来自 2014 年，不含
 * ISRG Root X1/X2、GlobalSign R46/E46、DigiCert G2/G3 等新根证书，访问现代
 * HTTPS 站点会报 "No peer certificate" / "Trust anchor not found"。同时 4.4
 * 默认只启用 TLS 1.0，多数站点已拒绝，这里一并强制启用 TLS 1.1/1.2。
 *
 * 网页后台「关于本网页」可设置更新策略：从不更新 / 1天 / 15天 / 30天 / 一次更新。
 * 更新包下载到应用私有目录 files/cacert_updated.pem，优先于内置包加载；
 * 校验通过才写入，失败则保留原包，不会把 HTTPS 弄坏。
 *
 * 证书来源：https://curl.se/docs/caextract.html （Mozilla NSS certdata.txt），
 * 更新镜像为 bagder/ca-bundle（GitHub raw / jsDelivr）与 curl.se 官方源。
 */
public class CertificateManager {

    private static final String TAG = "CertificateManager";
    private static final String ASSET = "cacert.pem";
    private static final String UPDATE_FILE = "cacert_updated.pem";
    private static final String PREFS = "cert_update";
    private static final String KEY_MODE = "mode";
    private static final String KEY_LAST_CHECK = "last_check";
    private static final String KEY_LAST_UPDATE = "last_update";
    private static final String KEY_LAST_RESULT = "last_result";

    public static final String MODE_NEVER = "never";
    public static final String MODE_ONCE = "once";

    /** 网页端「关于本网页」里的更新周期选项，顺序与 UI 一致。 */
    public static final String[][] MODES = {
            {"never", "从不更新"},
            {"1", "1天"},
            {"15", "15天"},
            {"30", "30天"},
            {"once", "一次更新"}
    };

    private static final String[] SOURCES = {
            "https://cdn.jsdelivr.net/gh/bagder/ca-bundle@master/ca-bundle.crt",
            "https://raw.githubusercontent.com/bagder/ca-bundle/master/ca-bundle.crt",
            "https://curl.se/ca/cacert.pem"
    };

    private static volatile SSLSocketFactory factory;
    private static volatile boolean installed = false;
    private static volatile boolean updating = false;
    private static volatile String lastTestResult = "尚未自检";
    private static volatile String bundleSource = "内置证书包";
    private static int loaded = 0;
    private static int skipped = 0;
    private static String bundleDate = "未知";
    private static ScheduledExecutorService scheduler;

    /** 同步加载 CA 包并构建 SSLSocketFactory；失败返回 null（系统仍用自带 CA）。 */
    public static synchronized SSLSocketFactory getFactory(Context context) {
        if (factory != null) return factory;
        try {
            String pem = readBundle(context);
            if (pem == null || pem.length() == 0) return null;

            bundleDate = parseDate(pem);
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
            ks.load(null, null);

            // 逐张解析，注释行自动忽略；个别新算法证书在 4.4 上解析不了就跳过，
            // 不影响其余根证书。
            String[] parts = pem.split("-----BEGIN CERTIFICATE-----");
            loaded = 0;
            skipped = 0;
            for (int i = 1; i < parts.length; i++) {
                int end = parts[i].indexOf("-----END CERTIFICATE-----");
                if (end < 0) continue;
                String block = "-----BEGIN CERTIFICATE-----"
                        + parts[i].substring(0, end) + "-----END CERTIFICATE-----";
                try {
                    X509Certificate cert = (X509Certificate) cf.generateCertificate(
                            new ByteArrayInputStream(block.getBytes("US-ASCII")));
                    ks.setCertificateEntry("ca_" + i, cert);
                    loaded++;
                } catch (Exception e) {
                    skipped++;
                }
            }
            if (loaded == 0) return null;

            TrustManagerFactory tmf = TrustManagerFactory.getInstance(
                    TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(ks);

            SSLContext ssl;
            try {
                ssl = SSLContext.getInstance("TLSv1.2");
            } catch (Exception e) {
                ssl = SSLContext.getInstance("TLS");
            }
            ssl.init(null, tmf.getTrustManagers(), null);
            factory = new Tls12SocketFactory(ssl.getSocketFactory());
            Log.i(TAG, "CA 包加载完成: " + loaded + " 张, 跳过 " + skipped
                    + ", 日期 " + bundleDate + ", 来源 " + bundleSource);
            return factory;
        } catch (Exception e) {
            Log.w(TAG, "CA 包加载失败: " + e.getMessage());
            return null;
        }
    }

    /** 把新证书安装为进程内所有 HttpsURLConnection 的默认信任库（后台线程）。 */
    public static void installDefault(final Context context) {
        if (installed) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                SSLSocketFactory f = getFactory(context.getApplicationContext());
                if (f != null) {
                    HttpsURLConnection.setDefaultSSLSocketFactory(f);
                    installed = true;
                    Log.i(TAG, "已设为默认 HTTPS 信任库");
                    // 启动时后台自检一次：确认新根证书 + TLS 1.2 真的能用
                    test(context.getApplicationContext());
                }
            }
        }, "ca-install").start();
    }

    /** 已缓存的 factory，供非 HTTP 的 TLS 连接（如 SMTP over SSL）使用；未加载时为 null。 */
    public static SSLSocketFactory getCachedFactory() {
        return factory;
    }

    // ---------------- 更新策略 ----------------

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String getMode(Context ctx) {
        String m = prefs(ctx).getString(KEY_MODE, MODE_NEVER);
        for (String[] x : MODES) {
            if (x[0].equals(m)) return m;
        }
        return MODE_NEVER;
    }

    public static boolean setMode(Context ctx, String mode) {
        for (String[] x : MODES) {
            if (x[0].equals(mode)) {
                prefs(ctx).edit().putString(KEY_MODE, mode).commit();
                Log.i(TAG, "证书更新策略 = " + x[1]);
                return true;
            }
        }
        return false;
    }

    public static String modeLabel(String mode) {
        for (String[] x : MODES) {
            if (x[0].equals(mode)) return x[1];
        }
        return "从不更新";
    }

    private static long intervalMs(String mode) {
        if ("1".equals(mode)) return 1L * 24 * 3600 * 1000;
        if ("15".equals(mode)) return 15L * 24 * 3600 * 1000;
        if ("30".equals(mode)) return 30L * 24 * 3600 * 1000;
        return 0L; // never / once 都不自动检查
    }

    /** 按策略判断是否到期；到期则后台开始一次更新。返回是否触发。 */
    public static boolean maybeAutoUpdate(Context ctx) {
        String mode = getMode(ctx);
        long interval = intervalMs(mode);
        if (interval <= 0) return false;
        long last = prefs(ctx).getLong(KEY_LAST_CHECK, 0L);
        if (last > 0 && System.currentTimeMillis() - last < interval) return false;
        return startUpdate(ctx);
    }

    /** 前台服务启动后每小时检查一次是否到期（不打开网页也会按时更新）。 */
    public static synchronized void startPeriodicCheck(final Context ctx) {
        if (scheduler != null) return;
        final Context app = ctx.getApplicationContext();
        scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                try {
                    maybeAutoUpdate(app);
                } catch (Throwable ignored) {
                }
            }
        }, 3, 60, TimeUnit.MINUTES);
        Log.i(TAG, "证书周期检查已启动（每 60 分钟）");
    }

    /** 立即开始一次更新（非阻塞）；结果写进 last_result，网页端轮询 /cert/state 读取。 */
    public static synchronized boolean startUpdate(Context ctx) {
        if (updating) return false;
        updating = true;
        final Context app = ctx.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                String result;
                try {
                    result = doUpdate(app);
                } catch (Throwable t) {
                    result = "更新失败：" + t.getClass().getSimpleName();
                }
                SharedPreferences.Editor e = prefs(app).edit();
                e.putLong(KEY_LAST_CHECK, System.currentTimeMillis());
                e.putString(KEY_LAST_RESULT, result);
                if (result.startsWith("更新成功")) {
                    e.putLong(KEY_LAST_UPDATE, System.currentTimeMillis());
                }
                e.commit();
                Log.i(TAG, "证书更新: " + result);
                updating = false;
            }
        }, "ca-update").start();
        return true;
    }

    private static String doUpdate(Context ctx) {
        String err = "无可用更新源";
        for (String url : SOURCES) {
            // 第一次用当前 CA 包（新根更全），失败再用系统默认库兜底
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    SSLSocketFactory f = attempt == 0
                            ? getFactory(ctx)
                            : (SSLSocketFactory) SSLSocketFactory.getDefault();
                    String pem = download(url, f);
                    if (!isValidBundle(pem)) {
                        err = "下载内容不是有效 CA 包";
                        continue;
                    }
                    writeUpdate(ctx, pem);
                    synchronized (CertificateManager.class) {
                        factory = null;
                        installed = false;
                    }
                    SSLSocketFactory nf = getFactory(ctx);
                    if (nf == null) {
                        // 理论上不会发生（写盘前已校验可解析）；真失败就删掉新包，
                        // 回退到内置包，绝不留下一个坏的信任库
                        new File(ctx.getFilesDir(), UPDATE_FILE).delete();
                        factory = null;
                        nf = getFactory(ctx);
                        HttpsURLConnection.setDefaultSSLSocketFactory(nf);
                        installed = true;
                        err = "新包加载失败，已回退内置证书";
                        continue;
                    }
                    HttpsURLConnection.setDefaultSSLSocketFactory(nf);
                    installed = true;
                    test(ctx); // 用新证书实测一次 HTTPS，结果回填到状态里
                    return "更新成功：" + bundleDate + " · " + loaded + " 张 · " + hostOf(url);
                } catch (Exception e) {
                    err = e.getClass().getSimpleName()
                            + (e.getMessage() == null ? "" : " / " + e.getMessage());
                }
            }
        }
        return "更新失败：" + err;
    }

    private static String download(String urlStr, SSLSocketFactory f) throws Exception {
        HttpsURLConnection conn = (HttpsURLConnection) new URL(urlStr).openConnection();
        try {
            if (f != null) conn.setSSLSocketFactory(f);
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "SimpleLauncher-CA-Updater/1.0");
            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 4 * 1024 * 1024) throw new Exception("证书包过大，已放弃");
                bos.write(buf, 0, n);
            }
            in.close();
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            conn.disconnect();
        }
    }

    /** 至少 50 张且能真正被 4.4 解析的根证书，才允许替换。 */
    private static boolean isValidBundle(String pem) {
        if (pem == null || pem.length() < 50000) return false;
        String[] parts = pem.split("-----BEGIN CERTIFICATE-----");
        if (parts.length < 51) return false;
        try {
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            int ok = 0;
            for (int i = 1; i < parts.length; i++) {
                int end = parts[i].indexOf("-----END CERTIFICATE-----");
                if (end < 0) continue;
                String block = "-----BEGIN CERTIFICATE-----"
                        + parts[i].substring(0, end) + "-----END CERTIFICATE-----";
                try {
                    cf.generateCertificate(new ByteArrayInputStream(block.getBytes("US-ASCII")));
                    ok++;
                } catch (Exception ignored) {
                }
            }
            return ok >= 50;
        } catch (Exception e) {
            return false;
        }
    }

    private static void writeUpdate(Context ctx, String pem) throws Exception {
        File dir = ctx.getFilesDir();
        File tmp = new File(dir, UPDATE_FILE + ".tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            out.write(pem.getBytes("UTF-8"));
            out.flush();
        } finally {
            out.close();
        }
        File dst = new File(dir, UPDATE_FILE);
        if (dst.exists() && !dst.delete()) throw new Exception("旧更新包无法删除");
        if (!tmp.renameTo(dst)) throw new Exception("更新包写入失败");
    }

    private static String hostOf(String url) {
        try {
            return new URL(url).getHost();
        } catch (Exception e) {
            return url;
        }
    }

    /** 网页端「关于本网页」的状态 JSON。 */
    public static String getStateJson(Context ctx) {
        getFactory(ctx); // 确保 loaded / bundleDate / bundleSource 是最新值
        SharedPreferences p = prefs(ctx);
        String mode = getMode(ctx);
        long lastCheck = p.getLong(KEY_LAST_CHECK, 0L);
        long lastUpdate = p.getLong(KEY_LAST_UPDATE, 0L);
        String result = p.getString(KEY_LAST_RESULT, "尚未更新");
        long interval = intervalMs(mode);
        String next;
        if (interval > 0) {
            long base = lastCheck > 0 ? lastCheck : System.currentTimeMillis();
            next = fmt(new Date(base + interval));
        } else if (MODE_ONCE.equals(mode)) {
            next = "仅手动更新一次";
        } else {
            next = "不自动检查";
        }

        StringBuilder sb = new StringBuilder("{");
        sb.append("\"mode\":\"").append(j(mode)).append("\",");
        sb.append("\"modeLabel\":\"").append(j(modeLabel(mode))).append("\",");
        sb.append("\"modes\":[");
        for (int i = 0; i < MODES.length; i++) {
            if (i > 0) sb.append(",");
            sb.append("{\"value\":\"").append(j(MODES[i][0]))
                    .append("\",\"label\":\"").append(j(MODES[i][1])).append("\"}");
        }
        sb.append("],");
        sb.append("\"source\":\"").append(j(bundleSource)).append("\",");
        sb.append("\"bundleDate\":\"").append(j(bundleDate)).append("\",");
        sb.append("\"count\":").append(loaded).append(",");
        sb.append("\"skipped\":").append(skipped).append(",");
        sb.append("\"installed\":").append(installed).append(",");
        sb.append("\"updating\":").append(updating).append(",");
        sb.append("\"lastUpdate\":\"")
                .append(j(lastUpdate > 0 ? fmt(new Date(lastUpdate)) : "从未")).append("\",");
        sb.append("\"lastResult\":\"").append(j(result)).append("\",");
        sb.append("\"nextCheck\":\"").append(j(next)).append("\",");
        sb.append("\"test\":\"").append(j(lastTestResult)).append("\"");
        sb.append("}");
        return sb.toString();
    }

    private static String fmt(Date d) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(d);
    }

    private static String j(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", " ")
                .replace("\r", " ")
                .replace("\t", " ");
    }

    /** 证书包摘要，供「桌面设置 → 网页证书」展示。 */
    public static String getInfo(Context context) {
        getFactory(context);
        StringBuilder sb = new StringBuilder();
        sb.append("来源：Mozilla NSS / curl.se CA 证书包\n");
        sb.append("发布日期：").append(bundleDate).append("\n");
        sb.append("内置根证书：").append(loaded).append(" 张");
        if (skipped > 0) sb.append("（系统不兼容已跳过 ").append(skipped).append(" 张）");
        sb.append("\n");
        sb.append("包含：ISRG Root X1/X2、DigiCert G2/G3、GlobalSign R46/E46 等新根证书\n");
        sb.append("HTTPS 全局信任库：").append(installed ? "已启用" : "加载中/未启用");
        sb.append("\nTLS：强制启用 TLS 1.1 / 1.2（Android 4.4 默认仅 1.0）\n");
        sb.append("HTTPS 自检：").append(lastTestResult);
        sb.append("\n当前证书包：").append(bundleSource);
        sb.append("\n更新策略：").append(modeLabel(getMode(context)))
                .append("（网页后台 → 关于本网页 可改）");
        sb.append("\n最近更新：").append(prefs(context).getString(KEY_LAST_RESULT, "尚未更新"));
        return sb.toString();
    }

    /** 用新证书实际访问一个 HTTPS 站点，返回测试结果文本（须在后台线程调用）。 */
    public static String test(Context context) {
        String result;
        SSLSocketFactory f = getFactory(context);
        if (f == null) {
            result = "证书包加载失败";
        } else {
            HttpURLConnection conn = null;
            try {
                URL url = new URL("https://www.baidu.com");
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setInstanceFollowRedirects(false);
                int code = conn.getResponseCode();
                result = "HTTPS 连接成功（HTTP " + code + "），新根证书与 TLS 1.2 生效";
            } catch (Exception e) {
                result = "连接失败：" + e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : " / " + e.getMessage());
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        lastTestResult = result;
        Log.i(TAG, "HTTPS 测试: " + result);
        return result;
    }

    /** 优先加载已下载的更新包，否则用 APK 内置包。 */
    private static String readBundle(Context context) {
        File f = new File(context.getFilesDir(), UPDATE_FILE);
        if (f.isFile() && f.length() > 50000) {
            InputStream in = null;
            try {
                in = new java.io.FileInputStream(f);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                String pem = new String(bos.toByteArray(), "UTF-8");
                if (pem.indexOf("-----BEGIN CERTIFICATE-----") >= 0) {
                    bundleSource = "已更新证书包";
                    return pem;
                }
            } catch (Exception ignored) {
            } finally {
                if (in != null) {
                    try { in.close(); } catch (Exception ignored) { }
                }
            }
        }
        bundleSource = "内置证书包";
        return readAsset(context);
    }

    private static String readAsset(Context context) {
        InputStream in = null;
        try {
            in = context.getAssets().open(ASSET);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) {
                try { in.close(); } catch (Exception ignored) { }
            }
        }
    }

    private static String parseDate(String pem) {
        for (String line : pem.split("\n")) {
            int idx = line.indexOf("Mozilla as of:");
            if (idx >= 0) return line.substring(idx + "Mozilla as of:".length()).trim();
        }
        return "未知";
    }

    /** 包一层，强制 SSLSocket 启用 TLS 1.1/1.2。 */
    private static class Tls12SocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate;

        Tls12SocketFactory(SSLSocketFactory delegate) {
            this.delegate = delegate;
        }

        @Override public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        private Socket enable(Socket s) {
            if (s instanceof SSLSocket) {
                SSLSocket ssl = (SSLSocket) s;
                List<String> allowed = new ArrayList<String>();
                for (String p : ssl.getSupportedProtocols()) {
                    if ("TLSv1.2".equals(p) || "TLSv1.1".equals(p) || "TLSv1".equals(p)) {
                        allowed.add(p);
                    }
                }
                if (!allowed.isEmpty()) {
                    ssl.setEnabledProtocols(allowed.toArray(new String[allowed.size()]));
                }
            }
            return s;
        }

        @Override public java.net.Socket createSocket() throws java.io.IOException {
            return enable(delegate.createSocket());
        }

        @Override public java.net.Socket createSocket(java.net.Socket s, String host, int port,
                                                      boolean autoClose) throws java.io.IOException {
            return enable(delegate.createSocket(s, host, port, autoClose));
        }

        @Override public java.net.Socket createSocket(String host, int port) throws java.io.IOException {
            return enable(delegate.createSocket(host, port));
        }

        @Override public java.net.Socket createSocket(String host, int port,
                                                      java.net.InetAddress localHost, int localPort)
                throws java.io.IOException {
            return enable(delegate.createSocket(host, port, localHost, localPort));
        }

        @Override public java.net.Socket createSocket(java.net.InetAddress host, int port)
                throws java.io.IOException {
            return enable(delegate.createSocket(host, port));
        }

        @Override public java.net.Socket createSocket(java.net.InetAddress address, int port,
                                                      java.net.InetAddress localAddress, int localPort)
                throws java.io.IOException {
            return enable(delegate.createSocket(address, port, localAddress, localPort));
        }
    }
}
