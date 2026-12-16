package com.simple.launcher;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.List;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;

/**
 * 版本更新检查与镜像源下载。
 *
 * 数据来源：GitHub Releases（mojed123/SimpleLauncher）。
 * 检查流程：
 *   1) 按「更新源」顺序请求 Releases API（直连 api.github.com，或镜像前缀 + API 地址）；
 *   2) 所有 API 都失败时（例如未认证限流 403 / DNS 不通），退回直连
 *      https://github.com/<repo>/releases/latest 的 302 Location 解析最新 tag；
 *   3) 比较 tag 与当前 versionName（按数字段比较：1.10 > 1.9）。
 * 下载流程：
 *   按「更新源」顺序依次尝试拼接镜像前缀下载 APK，校验 ZIP 头 + 包名 + versionName 一致后落盘；
 *   有 Root 时用 su 静默 pm install -r，失败或无 Root 时通过 ApkContentProvider 调起系统安装界面。
 *
 * 更新源（SharedPreferences "update_prefs"）：
 *   auto   自动：直连优先，失败自动换镜像
 *   direct 仅直连 GitHub
 *   gh-proxy / ghfile 内置镜像
 *   custom 自定义镜像前缀（拼在原始 GitHub 地址前）
 * 自定义镜像 / 内置镜像都只是「前缀 + GitHub 原始地址」，与 check/下载同一套解析逻辑。
 */
public class UpdateManager {

    private static final String TAG = "UpdateManager";
    public static final String REPO = "mojed123/SimpleLauncher";
    private static final String API_LATEST = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final String RELEASES_LATEST = "https://github.com/" + REPO + "/releases/latest";
    private static final String RELEASE_TAG_BASE = "https://github.com/" + REPO + "/releases/tag/";
    private static final String DOWNLOAD_BASE = "https://github.com/" + REPO + "/releases/download/";

    private static final String PREFS = "update_prefs";
    private static final String KEY_MIRROR = "mirror";
    private static final String KEY_CUSTOM = "custom_prefix";

    public static final String MIRROR_AUTO = "auto";
    public static final String MIRROR_DIRECT = "direct";
    public static final String MIRROR_CUSTOM = "custom";

    /** 更新源选项（id, 界面文案）。顺序即原生设置页与网页下拉框的顺序。 */
    private static final String[][] OPTIONS = {
            {MIRROR_AUTO, "自动（直连优先，失败自动换镜像）"},
            {MIRROR_DIRECT, "仅直连 GitHub"},
            {"gh-proxy", "镜像 gh-proxy.com"},
            {"ghfile", "镜像 ghfile.geekertao.top"},
            {MIRROR_CUSTOM, "自定义镜像前缀…"}
    };

    /** 内置镜像：prefix 直接拼在原 GitHub 地址（API / releases/latest / 下载地址）前面。 */
    private static final Mirror[] BUILTINS = {
            new Mirror("gh-proxy", "gh-proxy.com", "https://gh-proxy.com/"),
            new Mirror("ghfile", "ghfile.geekertao.top", "https://ghfile.geekertao.top/")
    };

    private static final long MAX_APK_BYTES = 80L * 1024 * 1024;
    private static final long MIN_APK_BYTES = 50L * 1024;
    private static final int MAX_NOTES_CHARS = 1500;

    private static final Object STATE_LOCK = new Object();

    // 后台任务状态（网页 /update/state 轮询显示，原生设置页也可读取）
    private static volatile String sState = "idle";   // idle / downloading / verifying / installing / done / error
    private static volatile String sMessage = "";
    private static volatile int sProgress = -1;       // 0~100，-1 表示未知
    private static volatile long sDone = 0L;
    private static volatile long sTotal = 0L;
    private static volatile boolean sRunning = false;
    private static volatile Info sLastInfo = null;

    private UpdateManager() {
    }

    /** 一次检查 / 更新的结果。 */
    public static class Info {
        public boolean ok = false;
        public boolean hasUpdate = false;
        public String currentVersion = "";
        public String latestVersion = "";
        public String tag = "";
        public String notes = "";
        public String htmlUrl = "";
        public String publishedAt = "";
        public String assetName = "";
        public String downloadUrl = "";
        public long assetSize = 0L;
        public String source = "";
        public String sourceId = "";
        public String error = "";

        public String toJson() {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"ok\":").append(ok)
                    .append(",\"hasUpdate\":").append(hasUpdate)
                    .append(",\"currentVersion\":\"").append(esc(currentVersion)).append("\"")
                    .append(",\"latestVersion\":\"").append(esc(latestVersion)).append("\"")
                    .append(",\"tag\":\"").append(esc(tag)).append("\"")
                    .append(",\"notes\":\"").append(esc(notes)).append("\"")
                    .append(",\"htmlUrl\":\"").append(esc(htmlUrl)).append("\"")
                    .append(",\"publishedAt\":\"").append(esc(publishedAt)).append("\"")
                    .append(",\"assetName\":\"").append(esc(assetName)).append("\"")
                    .append(",\"downloadUrl\":\"").append(esc(downloadUrl)).append("\"")
                    .append(",\"assetSize\":").append(assetSize)
                    .append(",\"source\":\"").append(esc(source)).append("\"")
                    .append(",\"error\":\"").append(esc(error)).append("\"")
                    .append("}");
            return sb.toString();
        }
    }

    /** 下载/安装进度回调（后台线程调用）。 */
    public interface ProgressListener {
        void onProgress(String state, int percent, String message);
    }

    private static class Mirror {
        final String id;
        final String label;
        final String prefix;

        Mirror(String id, String label, String prefix) {
            this.id = id;
            this.label = label;
            this.prefix = prefix;
        }
    }

    private static class DownloadResult {
        final File file;
        final Mirror mirror;

        DownloadResult(File file, Mirror mirror) {
            this.file = file;
            this.mirror = mirror;
        }
    }

    // ---------------- 当前版本 / 版本比较 ----------------

    public static String getCurrentVersion(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName == null ? "0" : pi.versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    /** 按数字段比较版本：1.10 > 1.9；忽略前缀 v 与后缀（-beta 等）。a>b 返回 1，相等 0，小于 -1。 */
    public static int compareVersions(String a, String b) {
        int[] pa = parseVersion(a);
        int[] pb = parseVersion(b);
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? pa[i] : 0;
            int vb = i < pb.length ? pb[i] : 0;
            if (va != vb) return va > vb ? 1 : -1;
        }
        return 0;
    }

    private static int[] parseVersion(String s) {
        List<Integer> nums = new ArrayList<Integer>();
        if (s == null) return new int[0];
        int cur = -1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                if (cur < 0) cur = 0;
                if (cur < 1000000) cur = cur * 10 + (c - '0');
            } else if (cur >= 0) {
                nums.add(cur);
                cur = -1;
            }
        }
        if (cur >= 0) nums.add(cur);
        int[] out = new int[nums.size()];
        for (int i = 0; i < out.length; i++) out[i] = nums.get(i);
        return out;
    }

    // ---------------- 更新源配置 ----------------

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String[][] options() {
        return OPTIONS;
    }

    public static String getMirrorId(Context ctx) {
        String v = prefs(ctx).getString(KEY_MIRROR, MIRROR_AUTO);
        for (String[] o : OPTIONS) {
            if (o[0].equals(v)) return v;
        }
        return MIRROR_AUTO;
    }

    public static boolean setMirror(Context ctx, String id) {
        if (id == null) return false;
        for (String[] o : OPTIONS) {
            if (o[0].equals(id)) {
                prefs(ctx).edit().putString(KEY_MIRROR, id).apply();
                return true;
            }
        }
        return false;
    }

    /** 已保存的自定义镜像前缀（规范化为以 / 结尾），未设置为空串。 */
    public static String getCustomPrefix(Context ctx) {
        return prefs(ctx).getString(KEY_CUSTOM, "");
    }

    public static boolean setCustomPrefix(Context ctx, String raw) {
        String p = normalizePrefix(raw);
        if (p == null) return false;
        prefs(ctx).edit().putString(KEY_CUSTOM, p).apply();
        return true;
    }

    /** 规范化镜像前缀：补 https:// 与结尾 /，必须是合法 http(s) 地址；空或非法返回 null。 */
    public static String normalizePrefix(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://" + s;
        if (!s.endsWith("/")) s = s + "/";
        try {
            URL u = new URL(s);
            if (u.getHost() == null || u.getHost().isEmpty()) return null;
        } catch (Exception e) {
            return null;
        }
        return s;
    }

    public static String getMirrorLabel(Context ctx) {
        String id = getMirrorId(ctx);
        if (MIRROR_CUSTOM.equals(id)) {
            String p = getCustomPrefix(ctx);
            return p.isEmpty() ? "自动（未配置自定义镜像）" : ("自定义 " + p);
        }
        for (String[] o : OPTIONS) {
            if (o[0].equals(id)) return o[1];
        }
        return "自动";
    }

    /** 所有可用更新源：直连 + 内置镜像 + 已配置的自定义镜像。 */
    private static List<Mirror> allMirrors(Context ctx) {
        List<Mirror> all = new ArrayList<Mirror>();
        all.add(new Mirror(MIRROR_DIRECT, "直连 GitHub", ""));
        for (Mirror m : BUILTINS) all.add(m);
        String cp = getCustomPrefix(ctx);
        if (cp != null && !cp.isEmpty()) all.add(new Mirror(MIRROR_CUSTOM, "自定义镜像", cp));
        return all;
    }

    /** 按用户选择排序的候选源：选中的源排第一，其余按默认顺序兜底；auto = 直连优先。 */
    private static List<Mirror> resolveOrder(Context ctx, String preferId) {
        List<Mirror> all = allMirrors(ctx);
        String id = preferId;
        if (id == null || id.isEmpty() || MIRROR_AUTO.equals(id)) id = getMirrorId(ctx);
        if (id == null || id.isEmpty() || MIRROR_AUTO.equals(id)) return all;
        List<Mirror> out = new ArrayList<Mirror>();
        for (Mirror m : all) {
            if (id.equals(m.id)) out.add(m);
        }
        for (Mirror m : all) {
            if (!id.equals(m.id)) out.add(m);
        }
        return out;
    }

    // ---------------- 检查更新 ----------------

    /**
     * 检查最新版本（同步，可能耗时数秒到十几秒，请勿在主线程调用）。
     * 永远返回 Info；网络失败时 ok=false、error 带原因。
     */
    public static synchronized Info check(Context ctx) {
        ctx = ctx.getApplicationContext();
        sState = "checking";
        sMessage = "正在检查更新…";
        sProgress = -1;

        Info result = null;
        String lastErr = null;

        // 1) 按顺序尝试各更新源的 Releases API
        List<Mirror> order = resolveOrder(ctx, null);
        for (Mirror m : order) {
            try {
                Info info = fetchApiInfo(ctx, m);
                result = info;
                break;
            } catch (Exception e) {
                lastErr = m.label + "：" + shortError(e);
                Log.w(TAG, "API check failed via " + m.label + ": " + e.getMessage());
            }
        }

        // 2) API 都失败 → 直连 releases/latest 的 302 解析 tag（不受 API 限流影响）
        if (result == null) {
            try {
                result = fetchRedirectInfo(ctx);
            } catch (Exception e) {
                String re = "releases/latest：" + shortError(e);
                Log.w(TAG, "redirect check failed: " + e.getMessage());
                lastErr = lastErr == null ? re : (lastErr + "；" + re);
            }
        }

        if (result == null) {
            Info fail = new Info();
            fail.currentVersion = getCurrentVersion(ctx);
            fail.ok = false;
            fail.error = lastErr == null ? "网络不可用，请检查设备联网后重试" : lastErr;
            sLastInfo = fail;
            sState = "error";
            sMessage = "检测失败：" + fail.error;
            return fail;
        }

        result.currentVersion = getCurrentVersion(ctx);
        result.ok = true;
        if (result.assetName.isEmpty() && !result.tag.isEmpty()) {
            result.assetName = "SimpleLauncher-" + result.tag + ".apk";
        }
        if (result.downloadUrl.isEmpty() && !result.tag.isEmpty()) {
            result.downloadUrl = DOWNLOAD_BASE + result.tag + "/" + result.assetName;
        }
        result.hasUpdate = compareVersions(result.latestVersion, result.currentVersion) > 0;
        result.error = "";

        sLastInfo = result;
        sState = "idle";
        sProgress = -1;
        sMessage = result.hasUpdate
                ? ("发现新版本 v" + result.latestVersion)
                : ("已是最新版本 v" + result.currentVersion);
        return result;
    }

    private static Info fetchApiInfo(Context ctx, Mirror m) throws Exception {
        String api = m.prefix.isEmpty() ? API_LATEST : (m.prefix + API_LATEST);
        HttpURLConnection conn = open(ctx, api, 8000, 10000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        int code = conn.getResponseCode();
        String body = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
        conn.disconnect();
        if (code != 200) {
            throw new IOException("HTTP " + code + (code == 403 ? "（API 限流）" : "")
                    + (body != null && body.contains("rate limit") ? " 限流" : ""));
        }
        JSONObject root = new JSONObject(body);
        String tag = root.optString("tag_name", "").trim();
        if (tag.isEmpty()) throw new IOException("响应缺少 tag_name");

        Info info = new Info();
        info.tag = tag;
        info.latestVersion = normalizeTag(tag);
        info.notes = trimNotes(root.optString("body", ""));
        info.htmlUrl = root.optString("html_url", "");
        info.publishedAt = root.optString("published_at", "");
        JSONArray assets = root.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a == null) continue;
                String n = a.optString("name", "");
                if (!n.toLowerCase().endsWith(".apk")) continue;
                info.assetName = n;
                info.downloadUrl = a.optString("browser_download_url", "");
                info.assetSize = a.optLong("size", 0L);
                if (n.contains("SimpleLauncher")) break;
            }
        }
        info.sourceId = m.id;
        info.source = m.prefix.isEmpty() ? "直连 GitHub" : ("镜像 " + m.label);
        return info;
    }

    private static Info fetchRedirectInfo(Context ctx) throws Exception {
        HttpURLConnection conn = open(ctx, RELEASES_LATEST, 8000, 10000);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*");
        int code = conn.getResponseCode();
        String tag = null;
        if (code >= 300 && code < 400) {
            tag = extractTag(conn.getHeaderField("Location"));
        }
        if (tag == null) {
            // 某些实现可能无视 no-follow 自动跟随到 /releases/tag/vX
            tag = extractTag(conn.getURL() == null ? null : conn.getURL().toString());
        }
        conn.disconnect();
        if (tag == null) throw new IOException("HTTP " + code + "，未找到版本重定向");

        Info info = new Info();
        info.tag = tag;
        info.latestVersion = normalizeTag(tag);
        info.htmlUrl = RELEASE_TAG_BASE + tag;
        info.assetName = "SimpleLauncher-" + tag + ".apk";
        info.downloadUrl = DOWNLOAD_BASE + tag + "/" + info.assetName;
        info.sourceId = MIRROR_DIRECT;
        info.source = "直连 GitHub（releases/latest）";
        return info;
    }

    private static String extractTag(String url) {
        if (url == null) return null;
        int idx = url.indexOf("/tag/");
        if (idx < 0) return null;
        String t = url.substring(idx + 5);
        int cut = t.length();
        for (char c : new char[]{'?', '#', '/', ' '}) {
            int p = t.indexOf(c);
            if (p >= 0 && p < cut) cut = p;
        }
        t = t.substring(0, cut);
        try {
            t = URLDecoder.decode(t, "UTF-8");
        } catch (Exception ignored) {
        }
        t = t.trim();
        return t.isEmpty() ? null : t;
    }

    private static String normalizeTag(String tag) {
        if (tag == null) return "";
        String t = tag.trim();
        if (t.startsWith("v") || t.startsWith("V")) t = t.substring(1);
        return t;
    }

    private static String trimNotes(String body) {
        if (body == null) return "";
        String s = body.trim();
        if (s.length() > MAX_NOTES_CHARS) s = s.substring(0, MAX_NOTES_CHARS) + "…";
        return s;
    }

    // ---------------- 下载并安装 ----------------

    /** 异步开始下载更新（网页 /update/install 调用），返回 false 表示已有任务在跑。 */
    public static boolean startInstall(final Context ctx) {
        synchronized (STATE_LOCK) {
            if (sRunning) return false;
            sRunning = true;
        }
        final Context app = ctx.getApplicationContext();
        sState = "downloading";
        sMessage = "正在准备下载更新…";
        sProgress = 0;
        sDone = 0L;
        sTotal = 0L;
        new Thread(new Runnable() {
            @Override
            public void run() {
                installInternal(app, null);
            }
        }, "update-install").start();
        return true;
    }

    public static boolean isBusy() {
        return sRunning;
    }

    public static String getState() {
        return sState;
    }

    public static String getStatusMessage() {
        return sMessage;
    }

    /**
     * 下载并安装更新（同步，阻塞当前线程）。可供后台线程或测试直接调用。
     * @return true 表示已下载并调起安装/安装成功；false 表示失败（原因见 getStatusMessage）。
     */
    public static boolean installBlocking(Context ctx, ProgressListener listener) {
        synchronized (STATE_LOCK) {
            if (sRunning) return false;
            sRunning = true;
        }
        return installInternal(ctx.getApplicationContext(), listener);
    }

    private static boolean installInternal(Context app, ProgressListener listener) {
        try {
            Info info = sLastInfo;
            if (info == null || !info.ok) {
                info = check(app);
            }
            if (!info.ok) {
                setState(listener, "error", "检测更新失败：" + info.error);
                return false;
            }
            if (!info.hasUpdate) {
                setState(listener, "idle", "已是最新版本 v" + info.currentVersion);
                return false;
            }
            if (info.downloadUrl == null || info.downloadUrl.isEmpty()) {
                setState(listener, "error", "没有可用的下载地址");
                return false;
            }

            // 下载顺序：优先使用检查时成功的那个源，其后按用户设置顺序依次兜底
            List<Mirror> order = resolveOrder(app, info.sourceId);
            File apk = null;
            Mirror usedMirror = null;
            String lastErr = null;
            for (Mirror m : order) {
                try {
                    sState = "downloading";
                    sProgress = 0;
                    sDone = 0L;
                    sTotal = info.assetSize > 0 ? info.assetSize : -1;
                    DownloadResult r = downloadFrom(app, info, m, listener);
                    apk = r.file;
                    usedMirror = r.mirror;
                    break;
                } catch (Exception e) {
                    lastErr = m.label + "：" + shortError(e);
                    Log.w(TAG, "download failed via " + m.label + ": " + e.getMessage());
                }
            }
            if (apk == null) {
                setState(listener, "error", "下载失败（" + (lastErr == null ? "所有更新源均不可用" : lastErr) + "）");
                return false;
            }

            String srcLabel = usedMirror == null ? "" : ("，来源：" + (usedMirror.prefix.isEmpty() ? "直连 GitHub" : ("镜像 " + usedMirror.label)));
            setState(listener, "installing", "下载完成" + srcLabel + "，正在安装…");
            Log.i(TAG, "downloaded to " + apk.getAbsolutePath() + " size=" + apk.length());

            // 1) 有 Root：静默安装（应用更新自身时进程可能被系统直接重启）
            if (ControlUtils.isRootAvailable()) {
                String out = rootInstall(app, apk);
                if (out != null && out.toLowerCase().contains("success")) {
                    setState(listener, "done", "安装成功，桌面正在重启…");
                    return true;
                }
                Log.w(TAG, "root install failed: " + out);
            }

            // 2) 无 Root 或静默安装失败：调起系统安装界面
            try {
                openInstaller(app, apk);
                setState(listener, "done", "已调起系统安装界面，请在设备屏幕上点「安装」");
                return true;
            } catch (Exception e) {
                setState(listener, "error", "无法调起系统安装界面：" + shortError(e));
                return false;
            }
        } catch (Exception e) {
            setState(listener, "error", "更新失败：" + shortError(e));
            return false;
        } finally {
            sRunning = false;
        }
    }

    private static void setState(ProgressListener l, String state, String msg) {
        sState = state;
        sMessage = msg;
        if (!"downloading".equals(state)) {
            sProgress = "error".equals(state) ? -1 : 100;
        }
        if (l != null) {
            try {
                l.onProgress(state, "downloading".equals(state) ? sProgress : -1, msg);
            } catch (Exception ignored) {
            }
        }
    }

    private static File updateDir(Context ctx) {
        File dir = new File(ctx.getCacheDir(), "update");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static DownloadResult downloadFrom(Context ctx, Info info, Mirror m,
                                               ProgressListener l) throws Exception {
        String url = m.prefix.isEmpty() ? info.downloadUrl : (m.prefix + info.downloadUrl);
        File dir = updateDir(ctx);
        String name = safeApkName(info.assetName);
        File tmp = new File(dir, name + ".part");
        File out = new File(dir, name);

        // 清理旧缓存包，避免小容量设备 /data 被占满
        File[] olds = dir.listFiles();
        if (olds != null) {
            for (File f : olds) {
                if (f.isFile() && !f.equals(tmp)) {
                    try { f.delete(); } catch (Exception ignored) { }
                }
            }
        }

        HttpURLConnection conn = null;
        InputStream in = null;
        FileOutputStream fos = null;
        try {
            conn = open(ctx, url, 10000, 20000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("Accept", "*/*");
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);

            long total = conn.getContentLength();
            if (total <= 0 && info.assetSize > 0) total = info.assetSize;
            sTotal = total;
            sDone = 0L;
            sProgress = 0;
            if (l != null) l.onProgress("downloading", 0, "正在从 " + (m.prefix.isEmpty() ? "GitHub" : m.label) + " 下载…");

            in = conn.getInputStream();
            fos = new FileOutputStream(tmp);
            byte[] buf = new byte[8192];
            int n;
            int lastPct = -1;
            long done = 0L;
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
                done += n;
                if (done > MAX_APK_BYTES) throw new IOException("文件过大");
                sDone = done;
                int pct = total > 0 ? (int) Math.min(99L, done * 100L / total) : -1;
                if (pct != lastPct) {
                    lastPct = pct;
                    sProgress = pct;
                    if (l != null) {
                        l.onProgress("downloading", pct,
                                "正在下载更新（" + (m.prefix.isEmpty() ? "直连" : m.label) + "）…");
                    }
                }
            }
            fos.flush();
            if (done < MIN_APK_BYTES) throw new IOException("文件过小（" + done + " 字节）");

            sState = "verifying";
            sMessage = "正在校验安装包…";
            if (l != null) l.onProgress("verifying", 100, sMessage);

            if (!looksLikeZip(tmp)) throw new IOException("下载内容不是有效 APK");
            PackageManager pm = ctx.getPackageManager();
            PackageInfo pi = pm.getPackageArchiveInfo(tmp.getAbsolutePath(), 0);
            if (pi == null || !ctx.getPackageName().equals(pi.packageName)) {
                throw new IOException("安装包校验失败（包名不符）");
            }
            if (pi.versionName == null || compareVersions(pi.versionName, info.latestVersion) != 0) {
                throw new IOException("安装包版本不符（" + pi.versionName + " ≠ " + info.latestVersion + "）");
            }

            if (out.exists()) out.delete();
            if (!tmp.renameTo(out)) throw new IOException("保存安装包失败");
            return new DownloadResult(out, m);
        } finally {
            try { if (fos != null) fos.close(); } catch (Exception ignored) { }
            try { if (in != null) in.close(); } catch (Exception ignored) { }
            if (conn != null) conn.disconnect();
            if (tmp.exists()) tmp.delete();
        }
    }

    private static String safeApkName(String name) {
        if (name == null) return "SimpleLauncher-update.apk";
        String n = name.replaceAll("[^A-Za-z0-9._-]", "_");
        if (!n.toLowerCase().endsWith(".apk")) n = n + ".apk";
        return n;
    }

    private static boolean looksLikeZip(File f) {
        java.io.FileInputStream in = null;
        try {
            in = new java.io.FileInputStream(f);
            int a = in.read();
            int b = in.read();
            return a == 'P' && b == 'K';
        } catch (Exception e) {
            return false;
        } finally {
            try { if (in != null) in.close(); } catch (Exception ignored) { }
        }
    }

    /** Root 静默安装：先直接 pm install，失败则复制到 /data/local/tmp 再装。返回命令输出。 */
    private static String rootInstall(Context ctx, File apk) {
        String path = apk.getAbsolutePath();
        String out = ControlUtils.execRoot("pm install -r \"" + path + "\"", 90000L);
        if (out != null && out.toLowerCase().contains("success")) return out;
        Log.w(TAG, "pm install direct failed: " + out);
        String tmp = "/data/local/tmp/_sl_update.apk";
        String cmd = "cp -f \"" + path + "\" " + tmp + " && chmod 644 " + tmp
                + " && pm install -r " + tmp;
        String out2 = ControlUtils.execRoot(cmd, 90000L);
        ControlUtils.execRoot("rm -f " + tmp);
        if (out2 != null && out2.toLowerCase().contains("success")) return out2;
        return out2 != null ? out2 : out;
    }

    private static void openInstaller(Context ctx, File apk) {
        Uri uri = Uri.parse("content://" + ApkContentProvider.AUTHORITY + "/" + apk.getName());
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        ctx.startActivity(i);
    }

    // ---------------- 状态 JSON（网页轮询） ----------------

    public static String stateJson(Context ctx) {
        ctx = ctx.getApplicationContext();
        Info info = sLastInfo;
        StringBuilder sb = new StringBuilder();
        sb.append("{\"currentVersion\":\"").append(esc(getCurrentVersion(ctx))).append("\"");
        sb.append(",\"mirror\":\"").append(esc(getMirrorId(ctx))).append("\"");
        sb.append(",\"mirrorLabel\":\"").append(esc(getMirrorLabel(ctx))).append("\"");
        sb.append(",\"customPrefix\":\"").append(esc(getCustomPrefix(ctx))).append("\"");
        sb.append(",\"mirrors\":[");
        for (int i = 0; i < OPTIONS.length; i++) {
            if (i > 0) sb.append(",");
            sb.append("{\"id\":\"").append(esc(OPTIONS[i][0]))
                    .append("\",\"label\":\"").append(esc(OPTIONS[i][1])).append("\"}");
        }
        sb.append("]");
        sb.append(",\"running\":").append(sRunning);
        sb.append(",\"state\":\"").append(esc(sState)).append("\"");
        sb.append(",\"message\":\"").append(esc(sMessage)).append("\"");
        sb.append(",\"progress\":").append(sProgress);
        sb.append(",\"done\":").append(sDone);
        sb.append(",\"total\":").append(sTotal);
        sb.append(",\"info\":").append(info == null ? "null" : info.toJson());
        sb.append("}");
        return sb.toString();
    }

    // ---------------- HTTP / 工具 ----------------

    private static HttpURLConnection open(Context ctx, String urlStr, int connectTimeout, int readTimeout)
            throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(connectTimeout);
        conn.setReadTimeout(readTimeout);
        conn.setUseCaches(false);
        conn.setRequestProperty("User-Agent",
                "SimpleLauncher/" + getCurrentVersion(ctx) + " (Android " + Build.VERSION.RELEASE + ")");
        if (conn instanceof HttpsURLConnection) {
            SSLSocketFactory f = CertificateManager.getFactory(ctx);
            if (f != null) ((HttpsURLConnection) conn).setSSLSocketFactory(f);
        }
        return conn;
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        int total = 0;
        try {
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 1024 * 1024) throw new IOException("响应过大");
                bos.write(buf, 0, n);
            }
        } finally {
            try { in.close(); } catch (Exception ignored) { }
        }
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static String shortError(Exception e) {
        String m = e.getMessage();
        if (m == null || m.isEmpty()) m = e.getClass().getSimpleName();
        return m;
    }

    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.toString();
    }
}
