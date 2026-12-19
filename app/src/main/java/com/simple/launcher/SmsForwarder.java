package com.simple.launcher;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.telephony.SmsManager;
import android.telephony.TelephonyManager;
import android.util.Base64;
import android.util.Log;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 短信收发 + 多渠道路由转发。
 *
 * 转发渠道：bark / webhook / dingtalk(钉钉) / wecom(企业微信) /
 *          email(邮箱 SMTP) / sms(转发到手机号) / serverchan(Server酱) / telegram
 *
 * 纯 Framework API + Socket/HttpURLConnection 实现，零第三方依赖。
 */
public class SmsForwarder {

    private static final String TAG = "SmsForwarder";
    private static final String PREFS = "sms_config";
    private static final int MAX_RECORDS = 200;

    /** 单条短信记录（含收发方向）。 */
    public static class SmsRecord {
        public final String from;
        public final String body;
        public final long time;
        public final boolean pushed;
        public final String type; // recv=收到 / send=发出

        SmsRecord(String from, String body, long time, boolean pushed, String type) {
            this.from = from;
            this.body = body;
            this.time = time;
            this.pushed = pushed;
            this.type = type;
        }
    }

    private static final List<SmsRecord> records = new ArrayList<>();

    /** 处理一条收到的短信：先判断是否命令（命令只回复不转发），否则记录 + （若开启）转发。 */
    public static void onSmsReceived(Context context, String from, String body, long time) {
        String reply = handleCommand(context, from, body);
        if (reply != null) {
            sendSms(context, from, reply);
            addRecord(from, body, time, true, "cmd");
            return;
        }
        boolean enabled = isEnabled(context);
        boolean pushed = false;
        if (enabled) {
            pushed = push(context, from, body, time);
        }
        addRecord(from, body, time, pushed, "recv");
    }

    private static void addRecord(String from, String body, long time, boolean pushed, String type) {
        synchronized (records) {
            records.add(0, new SmsRecord(from, body, time, pushed, type));
            while (records.size() > MAX_RECORDS) {
                records.remove(records.size() - 1);
            }
        }
    }

    // ---------------- 配置 ----------------

    public static boolean isEnabled(Context c) {
        return prefs(c).getBoolean("enabled", true);
    }

    public static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("enabled", on).apply();
    }

    // ---- 本机号码隐藏 / 来信号码脱敏（布尔开关，存字符串 "true"/"false"） ----

    public static boolean hideLocal(Context c) {
        return "true".equals(getConfig(c, "hide_local_number"));
    }

    public static void setHideLocal(Context c, boolean on) {
        prefs(c).edit().putString("hide_local_number", on ? "true" : "false").apply();
    }

    public static boolean maskSender(Context c) {
        return "true".equals(getConfig(c, "mask_sender"));
    }

    public static void setMaskSender(Context c, boolean on) {
        prefs(c).edit().putString("mask_sender", on ? "true" : "false").apply();
    }

    /** 本机号码：优先用手动填的，读不到再回退系统 getLine1Number（很多卡不返回）。 */
    public static String getLocalNumber(Context c) {
        String manual = getConfig(c, "local_number");
        if (manual != null && !manual.isEmpty()) return manual;
        try {
            TelephonyManager tm = (TelephonyManager) c.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm != null) {
                String line = tm.getLine1Number();
                if (line != null && !line.isEmpty()) return line;
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    public static String getChannel(Context c) {
        return prefs(c).getString("channel", "bark");
    }

    public static String getConfig(Context c, String key) {
        return prefs(c).getString(key, "");
    }

    /** 通用配置保存：把 Map 里的 key/value 写入（value 自动 trim）。 */
    public static void saveConfig(Context c, Map<String, String> params) {
        if (params == null) return;
        SharedPreferences.Editor e = prefs(c).edit();
        for (Map.Entry<String, String> en : params.entrySet()) {
            String v = en.getValue() == null ? "" : en.getValue().trim();
            e.putString(en.getKey(), v);
        }
        e.apply();
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---------------- 发送短信 ----------------

    /**
     * 通过本机 SIM 卡发送一条短信。
     *
     * @return true 表示已提交发送（不代表送达）
     */
    public static boolean sendSms(Context c, String phone, String text) {
        if (phone == null || phone.trim().isEmpty() || text == null || text.isEmpty()) {
            return false;
        }
        try {
            SmsManager sm = SmsManager.getDefault();
            if (sm == null) return false;
            ArrayList<String> parts = sm.divideMessage(text);
            if (parts.size() == 1) {
                sm.sendTextMessage(phone.trim(), null, text, null, null);
            } else {
                ArrayList<PendingIntent> sent = new ArrayList<>();
                ArrayList<PendingIntent> delivered = new ArrayList<>();
                Intent si = new Intent("com.simple.launcher.SMS_SENT");
                sent.add(PendingIntent.getBroadcast(c, 0, si, 0));
                sm.sendMultipartTextMessage(phone.trim(), null, parts, sent, delivered);
            }
            addRecord(phone.trim(), text, System.currentTimeMillis(), true, "send");
            return true;
        } catch (Exception e) {
            Log.w(TAG, "发送短信失败: " + e.getMessage());
            return false;
        }
    }

    // ---------------- 推送分发 ----------------

    /**
     * 推送一条消息到当前渠道。
     *
     * @return true 表示已成功发起（HTTP 请求未抛异常），不代表对方一定收到
     */
    public static boolean push(Context context, String from, String body, long time) {
        mailError = "";
        String channel = getChannel(context);
        String sender = (from == null || from.isEmpty()) ? "(未知号码)" : from;
        if (maskSender(context)) sender = maskNumber(sender);
        String local = getLocalNumber(context);
        String content = (hideLocal(context) || local.isEmpty() ? "" : "本机号码：" + local + "\n")
                + sender + "\n" + (body == null ? "" : body) + "\n"
                + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                        .format(new Date(time == 0 ? System.currentTimeMillis() : time));
        try {
            if ("webhook".equals(channel)) {
                return pushWebhook(context, sender, body, time);
            } else if ("dingtalk".equals(channel)) {
                return pushDingtalk(context, sender, content);
            } else if ("wecom".equals(channel)) {
                return pushWecom(context, sender, content);
            } else if ("email".equals(channel)) {
                return pushEmail(context, sender, content);
            } else if ("sms".equals(channel)) {
                return pushToPhone(context, sender, content);
            } else if ("serverchan".equals(channel)) {
                return pushServerChan(context, sender, content);
            } else if ("telegram".equals(channel)) {
                return pushTelegram(context, sender, content);
            } else {
                return pushBark(context, sender, content);
            }
        } catch (Exception e) {
            Log.w(TAG, "推送失败 channel=" + channel + " : " + e.getMessage());
            return false;
        }
    }

    // ---- Bark ----
    private static boolean pushBark(Context c, String title, String content) {
        String key = getConfig(c, "bark_key");
        if (key.isEmpty()) return false;
        String server = getConfig(c, "bark_server");
        if (server.isEmpty()) server = "https://api.day.app";
        while (server.endsWith("/")) server = server.substring(0, server.length() - 1);
        String json = "{\"title\":\"" + json("短信 " + title) + "\",\"body\":\"" + json(content) + "\"}";
        int code = postJson(c, server + "/" + urlEncode(key), json, null);
        return code >= 200 && code < 300;
    }

    // ---- 自定义 Webhook ----
    private static boolean pushWebhook(Context c, String from, String body, long time) {
        String url = getConfig(c, "webhook_url");
        if (url.isEmpty()) return false;
        String f = maskSender(c) ? maskNumber(from) : from;
        String json = "{\"from\":\"" + json(f) + "\",\"body\":\"" + json(body)
                + "\",\"time\":\"" + json(fmt(time == 0 ? System.currentTimeMillis() : time)) + "\"}";
        int code = postJson(c, url, json, null);
        return code >= 200 && code < 300;
    }

    // ---- 钉钉群机器人 ----
    private static boolean pushDingtalk(Context c, String title, String content) {
        String token = getConfig(c, "dingtalk_token");
        if (token.isEmpty()) return false;
        String secret = getConfig(c, "dingtalk_secret");
        // 兼容两种填法：仅 access_token，或完整的 Webhook 地址（用户常直接粘整段 URL）
        String url;
        if (token.startsWith("http://") || token.startsWith("https://")) {
            url = token;
        } else {
            url = "https://oapi.dingtalk.com/robot/send?access_token=" + token;
        }
        if (!secret.isEmpty()) {
            long ts = System.currentTimeMillis();
            url += (url.contains("?") ? "&" : "?") + "timestamp=" + ts + "&sign=" + dingSign(secret, ts);
        }
        // 消息统一以「短信转发」开头，稳定命中机器人自定义关键词
        String json = "{\"msgtype\":\"text\",\"text\":{\"content\":\"" + json("短信转发 " + title + "\n" + content) + "\"}}";
        String resp = postJsonBody(c, url, json, null);
        if (resp == null) return false;
        boolean ok = robotOk(resp);
        if (!ok) Log.w(TAG, "钉钉返回失败: " + resp);
        return ok;
    }

    /** URL 解码，失败返回原串。 */
    private static String urlDecode(String s) {
        if (s == null) return "";
        try { return URLDecoder.decode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    /** 从 URL 中提取指定 query 参数值（简单实现，适配 webhook 地址）。找不到返回空串。 */
    private static String extractUrlParam(String url, String name) {
        if (url == null) return "";
        int q = url.indexOf('?');
        if (q < 0) return "";
        String query = url.substring(q + 1);
        // 去掉可能的 fragment
        int hash = query.indexOf('#');
        if (hash >= 0) query = query.substring(0, hash);
        String[] pairs = query.split("&");
        String prefix = name + "=";
        for (String p : pairs) {
            if (p.startsWith(prefix)) {
                String v = p.substring(prefix.length());
                // 截到下一个 & 或 #（理论上已 split，保险起见）
                int amp = v.indexOf('&');
                if (amp >= 0) v = v.substring(0, amp);
                return urlDecode(v);
            }
        }
        return "";
    }

    // ---- 企业微信群机器人 ----
    private static boolean pushWecom(Context c, String title, String content) {
        String key = getConfig(c, "wecom_key");
        if (key.isEmpty()) return false;
        // 兼容两种填法（同钉钉）：仅 key，或直接粘贴完整 Webhook 地址。
        // 企业微信 Webhook 形如 https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=xxxx
        String url;
        if (key.startsWith("http://") || key.startsWith("https://")) {
            // 从完整地址里提取 key= 后面的值，避免整段地址再被拼一次导致 key 重复
            String extracted = extractUrlParam(key, "key");
            url = extracted.isEmpty() ? key
                    : "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=" + extracted;
        } else {
            url = "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=" + key;
        }
        String json = "{\"msgtype\":\"text\",\"text\":{\"content\":\"" + json("短信转发 " + title + "\n" + content) + "\"}}";
        String resp = postJsonBody(c, url, json, null);
        if (resp == null) return false;
        boolean ok = robotOk(resp);
        if (!ok) Log.w(TAG, "企业微信返回失败: " + resp);
        return ok;
    }

    // ---- Server酱 ----
    private static boolean pushServerChan(Context c, String title, String content) {
        String key = getConfig(c, "serverchan_key");
        if (key.isEmpty()) return false;
        String url = "https://sctapi.ftqq.com/" + key + ".send";
        String form = "title=" + urlEncode("短信 " + title) + "&desp=" + urlEncode(content);
        int code = postForm(c, url, form);
        return code >= 200 && code < 300;
    }

    // ---- Telegram ----
    private static boolean pushTelegram(Context c, String title, String content) {
        String token = getConfig(c, "telegram_token");
        String chatId = getConfig(c, "telegram_chatid");
        if (token.isEmpty() || chatId.isEmpty()) return false;
        String url = "https://api.telegram.org/bot" + token + "/sendMessage";
        String form = "chat_id=" + urlEncode(chatId) + "&text=" + urlEncode("短信 " + title + "\n" + content);
        int code = postForm(c, url, form);
        return code >= 200 && code < 300;
    }

    // ---- 转发到手机号（用本机 SIM 再发一条短信） ----
    private static boolean pushToPhone(Context c, String title, String content) {
        String phone = getConfig(c, "sms_phone");
        if (phone.isEmpty()) return false;
        return sendSms(c, phone, "【短信转发】" + title + "\n" + content);
    }

    // ---- 邮箱 SMTP ----

    /** 最近一次邮箱推送失败的具体原因（供网页「测试推送」直接显示，方便用户自己排查）。 */
    private static volatile String mailError = "";

    public static String getMailError() {
        return mailError == null ? "" : mailError;
    }

    private static boolean pushEmail(Context c, String title, String content) {
        mailError = "";
        String host = cleanIn(getConfig(c, "email_host")).replace(" ", "");
        String lower = host.toLowerCase(Locale.US);
        if (lower.startsWith("smtps://")) {
            host = host.substring(8);
        } else if (lower.startsWith("smtp://")) {
            host = host.substring(7);
        }
        int slash = host.indexOf('/');
        if (slash > 0) host = host.substring(0, slash);
        String user = cleanIn(getConfig(c, "email_user"));
        // 授权码从网页/手机复制时常带空格，QQ/163 授权码本身不含空格，去掉更稳
        String pass = cleanIn(getConfig(c, "email_pass")).replace(" ", "");
        String to = cleanIn(getConfig(c, "email_to"));
        if (host.isEmpty() || user.isEmpty() || pass.isEmpty() || to.isEmpty()) {
            mailError = "配置不完整：SMTP 服务器 / 发件邮箱 / 授权码 / 收件邮箱都要填写";
            return false;
        }
        int port = 465;
        String portStr = cleanIn(getConfig(c, "email_port"));
        if (!portStr.isEmpty()) {
            try {
                port = Integer.parseInt(portStr);
            } catch (Exception ignored) {
                port = 465;
            }
        }
        // 465/994 走隐式 SSL；25/587 等先明文再自动升级 STARTTLS（现代邮箱服务都要求）
        boolean ssl = (port == 465 || port == 994);
        String err = sendEmail(c, host, port, ssl, user, pass, to, "短信 " + title, content);
        if (err != null) {
            mailError = err;
            Log.w(TAG, "邮件发送失败: " + err);
            return false;
        }
        return true;
    }

    /** 去掉粘贴配置时带入的换行/制表符与首尾空白。 */
    private static String cleanIn(String s) {
        if (s == null) return "";
        return s.replace("\r", "").replace("\n", "").replace("\t", "").trim();
    }

    // ---------------- SMTP 邮件发送（零依赖 Socket 实现） ----------------
    // 成功返回 null，失败返回可读原因（如「登录失败：535 Authentication failed」）。
    // 支持两种加密：465/994 隐式 SSL；25/587 等明文连接后自动 STARTTLS 升级。
    // 现代邮箱（QQ/163/阿里/腾讯企业邮）在 587 上禁止明文 AUTH，旧版固定「非 465 走明文」必然失败。

    private static String sendEmail(Context c, String host, int port, boolean ssl, String user, String pass,
                                    String to, String subject, String bodyText) {
        Socket socket = null;
        BufferedReader reader = null;
        OutputStream os = null;
        try {
            SSLSocketFactory factory = mailTlsFactory(c);
            if (ssl) {
                socket = factory.createSocket();
                forceTls12(socket);
                socket.connect(new InetSocketAddress(host, port), 12000);
                ((SSLSocket) socket).startHandshake();
            } else {
                socket = new Socket();
                socket.connect(new InetSocketAddress(host, port), 12000);
            }
            socket.setSoTimeout(20000);
            reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), "ISO-8859-1"));
            os = socket.getOutputStream();

            String greet = smtpRead(reader);
            if (!isCode(greet, '2')) return "服务器未就绪：" + brief(greet);

            String ehlo = smtpCmd(os, reader, "EHLO " + ehloName(user));
            if (!isCode(ehlo, '2')) {
                // 老服务器只认 HELO
                ehlo = smtpCmd(os, reader, "HELO " + ehloName(user));
                if (!isCode(ehlo, '2')) return "服务器拒绝握手：" + brief(ehlo);
            }

            if (!ssl) {
                String caps = ehlo == null ? "" : ehlo.toUpperCase(Locale.US);
                if (!caps.contains("STARTTLS")) {
                    return "服务器不支持 STARTTLS，端口请改用 465（SSL）";
                }
                String r = smtpCmd(os, reader, "STARTTLS");
                if (!isCode(r, '2')) return "STARTTLS 被拒绝：" + brief(r);
                Socket raw = socket;
                socket = factory.createSocket(raw, host, port, true);
                forceTls12(socket);
                ((SSLSocket) socket).startHandshake();
                socket.setSoTimeout(20000);
                reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), "ISO-8859-1"));
                os = socket.getOutputStream();
                ehlo = smtpCmd(os, reader, "EHLO " + ehloName(user));
                if (!isCode(ehlo, '2')) return "加密后握手失败：" + brief(ehlo);
            }

            // 服务器广告了 AUTH 才登录（少数内网中继不需要认证）
            String caps = ehlo == null ? "" : ehlo.toUpperCase(Locale.US);
            if (caps.contains("AUTH")) {
                String r = smtpCmd(os, reader, "AUTH LOGIN");
                if (!isCode(r, '3')) return "服务器不支持 AUTH LOGIN：" + brief(r);
                r = smtpCmd(os, reader, b64(user));
                if (!isCode(r, '3')) return "账号被拒绝：" + brief(r);
                r = smtpCmd(os, reader, b64(pass));
                if (!isCode(r, '2')) return "登录失败（请核对授权码，注意不是登录密码）：" + brief(r);
            }

            String r = smtpCmd(os, reader, "MAIL FROM:<" + user + ">");
            if (!isCode(r, '2')) return "发件地址被拒：" + brief(r);

            int accepted = 0;
            StringBuilder reject = new StringBuilder();
            for (String one : to.split("[,;\\s]+")) {
                if (one.length() == 0) continue;
                String rr = smtpCmd(os, reader, "RCPT TO:<" + one + ">");
                if (isCode(rr, '2')) {
                    accepted++;
                } else {
                    if (reject.length() > 0) reject.append("；");
                    reject.append(one).append(" → ").append(brief(rr));
                }
            }
            if (accepted == 0) return "收件地址被拒：" + reject;

            r = smtpCmd(os, reader, "DATA");
            if (!isCode(r, '3')) return "服务器拒绝接收正文：" + brief(r);
            send(os, buildMail(user, to, subject, bodyText));
            String done = smtpRead(reader);
            if (!isCode(done, '2')) return "邮件被拒收：" + brief(done);
            try {
                smtpCmd(os, reader, "QUIT");
            } catch (Exception ignored) {
            }
            return null;
        } catch (java.net.SocketTimeoutException e) {
            return "连接超时：检查 SMTP 服务器地址/端口，或网络拦截了该端口";
        } catch (javax.net.ssl.SSLException e) {
            return "SSL 握手失败：465 才走 SSL，其余端口用 25/587；也可能是证书校验失败";
        } catch (Exception e) {
            String m = e.getMessage();
            return "发送异常：" + (m == null || m.length() == 0 ? e.getClass().getSimpleName() : m);
        } finally {
            closeQuietly(os);
            closeQuietly(reader);
            closeQuietly(socket);
        }
    }

    /** SMTP 用 TLS factory：优先桌面本体的新根证书包；不可用时回退默认（随后仍强制开 TLS1.2）。 */
    private static SSLSocketFactory mailTlsFactory(Context c) {
        try {
            SSLSocketFactory f = CertificateManager.getCachedFactory();
            if (f == null && c != null) f = CertificateManager.getFactory(c.getApplicationContext());
            if (f != null) return f;
        } catch (Exception ignored) {
        }
        return (SSLSocketFactory) SSLSocketFactory.getDefault();
    }

    /** Android 4.4 默认只开 TLS1.0，现代邮件服务器已拒绝，这里显式允许 TLS1/1.1/1.2。 */
    private static void forceTls12(Socket s) {
        if (!(s instanceof SSLSocket)) return;
        try {
            SSLSocket ssl = (SSLSocket) s;
            List<String> allowed = new ArrayList<String>();
            for (String p : ssl.getSupportedProtocols()) {
                if ("TLSv1.2".equals(p) || "TLSv1.1".equals(p) || "TLSv1".equals(p)) allowed.add(p);
            }
            if (!allowed.isEmpty()) ssl.setEnabledProtocols(allowed.toArray(new String[allowed.size()]));
        } catch (Exception ignored) {
        }
    }

    /** EHLO 报的域名：用发件邮箱的域名（部分服务器拒绝非 FQDN 的 EHLO）。 */
    private static String ehloName(String user) {
        int at = user.indexOf('@');
        if (at > 0 && at < user.length() - 1) {
            String d = user.substring(at + 1).trim();
            if (d.length() > 0) return d;
        }
        return "localhost";
    }

    /** 组装邮件：补 Date / Message-ID（缺这两项容易被判垃圾邮件或直接拒收），正文 base64 每行 76 字符。 */
    private static String buildMail(String user, String to, String subject, String bodyText) throws Exception {
        String domain = "localhost";
        int at = user.indexOf('@');
        if (at > 0 && at < user.length() - 1) domain = user.substring(at + 1);
        String date = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US).format(new Date());
        String msgId = "<" + System.currentTimeMillis() + "." + Math.abs(user.hashCode()) + "@" + domain + ">";
        return "From: <" + user + ">\r\n"
                + "To: " + to.replace(';', ',') + "\r\n"
                + "Subject: =?UTF-8?B?" + b64(subject) + "?=\r\n"
                + "Date: " + date + "\r\n"
                + "Message-ID: " + msgId + "\r\n"
                + "MIME-Version: 1.0\r\n"
                + "Content-Type: text/plain; charset=UTF-8\r\n"
                + "Content-Transfer-Encoding: base64\r\n"
                + "\r\n"
                + wrap76(b64(bodyText))
                + ".";
    }

    private static String b64(String s) throws Exception {
        return Base64.encodeToString(s.getBytes("UTF-8"), Base64.NO_WRAP);
    }

    /** base64 正文按 RFC 2045 折成 76 字符一行（长行会被严格服务器截断或拒收）。 */
    private static String wrap76(String s) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            int end = Math.min(s.length(), i + 76);
            sb.append(s.substring(i, end)).append("\r\n");
            i = end;
        }
        return sb.toString();
    }

    private static void send(OutputStream os, String s) throws Exception {
        os.write((s + "\r\n").getBytes("UTF-8"));
        os.flush();
    }

    private static String smtpCmd(OutputStream os, BufferedReader reader, String cmd) throws Exception {
        send(os, cmd);
        return smtpRead(reader);
    }

    /** 读一条 SMTP 响应；多行响应的续行以「code-」开头，全部读完后返回合并文本。 */
    private static String smtpRead(BufferedReader reader) throws Exception {
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            sb.append(line).append('\n');
            if (line.length() < 4 || line.charAt(3) != '-') break;
        }
        if (sb.length() == 0) return null;
        return sb.toString().trim();
    }

    private static boolean isCode(String reply, char c) {
        return reply != null && reply.length() >= 3 && reply.charAt(0) == c;
    }

    /** 服务器回复压成一行短文本，便于直接显示给用户。 */
    private static String brief(String reply) {
        if (reply == null || reply.length() == 0) return "无响应";
        String s = reply.replace('\n', ' ').trim();
        return s.length() > 120 ? s.substring(0, 120) + "…" : s;
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Exception ignored) {
        }
    }

    // ---------------- HTTP 辅助 ----------------

    private static int postJson(Context c, String address, String body, String auth) {
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
            try {
                applyTls(conn, c);
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                if (auth != null) conn.setRequestProperty("Authorization", auth);
                OutputStream os = conn.getOutputStream();
                os.write(body.getBytes("UTF-8"));
                os.flush();
                os.close();
                int code = conn.getResponseCode();
                drain(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
                return code;
            } finally {
                conn.disconnect();
            }
        } catch (Exception e) {
            Log.w(TAG, "postJson 异常: " + e.getMessage());
            return -1;
        }
    }

    private static int postForm(Context c, String address, String form) {
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
            try {
                applyTls(conn, c);
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8");
                OutputStream os = conn.getOutputStream();
                os.write(form.getBytes("UTF-8"));
                os.flush();
                os.close();
                int code = conn.getResponseCode();
                drain(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
                return code;
            } finally {
                conn.disconnect();
            }
        } catch (Exception e) {
            Log.w(TAG, "postForm 异常: " + e.getMessage());
            return -1;
        }
    }

    private static void drain(InputStream is) {
        if (is == null) return;
        try {
            byte[] buf = new byte[512];
            while (is.read(buf) != -1) {
                // drain
            }
            is.close();
        } catch (Exception ignored) {
        }
    }

    /** 给 HTTPS 连接显式挂上 TLS1.2 + 新根证书的 factory（Android 4.4 默认 TLS1.0 会握手失败）。 */
    private static void applyTls(HttpURLConnection conn, Context c) {
        try {
            if (!(conn instanceof HttpsURLConnection)) return;
            SSLSocketFactory f = CertificateManager.getCachedFactory();
            if (f == null && c != null) {
                f = CertificateManager.getFactory(c.getApplicationContext());
            }
            if (f != null) {
                ((HttpsURLConnection) conn).setSSLSocketFactory(f);
            }
        } catch (Exception ignored) {
        }
    }

    /** POST JSON 并返回响应 body（HTTP 非 2xx 或异常返回 null）。 */
    private static String postJsonBody(Context c, String address, String body, String auth) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(address).openConnection();
            applyTls(conn, c);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            if (auth != null) conn.setRequestProperty("Authorization", auth);
            OutputStream os = conn.getOutputStream();
            os.write(body.getBytes("UTF-8"));
            os.flush();
            os.close();
            int code = conn.getResponseCode();
            String resp = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            if (code < 200 || code >= 300) {
                Log.w(TAG, "POST " + address + " -> HTTP " + code + " " + resp);
                return null;
            }
            return resp;
        } catch (Exception e) {
            Log.w(TAG, "postJson 异常: " + e.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readAll(InputStream is) {
        if (is == null) return "";
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[512];
            int n;
            while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
            is.close();
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    /** 钉钉/企业微信机器人返回 {"errcode":0,"errmsg":"ok"}，errcode 非 0 即失败。 */
    private static boolean robotOk(String body) {
        if (body == null) return false;
        int i = body.indexOf("errcode");
        if (i < 0) return true; // 无 errcode 字段，按 HTTP 2xx 成功处理
        int colon = body.indexOf(':', i);
        if (colon < 0) return true;
        int s = colon + 1;
        while (s < body.length() && (body.charAt(s) == ' ' || body.charAt(s) == '\t')) s++;
        int e = s;
        while (e < body.length() && (Character.isDigit(body.charAt(e)) || body.charAt(e) == '-')) e++;
        if (e == s) return true;
        try {
            return Integer.parseInt(body.substring(s, e)) == 0;
        } catch (Exception ex) {
            return true;
        }
    }

    // ---------------- 钉钉加签 ----------------

    private static String dingSign(String secret, long timestamp) {
        try {
            String stringToSign = timestamp + "\n" + secret;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes("UTF-8"), "HmacSHA256"));
            byte[] signData = mac.doFinal(stringToSign.getBytes("UTF-8"));
            return URLEncoder.encode(Base64.encodeToString(signData, Base64.NO_WRAP), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    // ---------------- 短信命令（远控） ----------------

    /**
     * 解析收到的短信是否为命令。是则执行并返回回复文本，不是则返回 null。
     * 命令短信只回复、不进入正常转发。
     */
    private static String handleCommand(Context c, String from, String body) {
        if (body == null) return null;
        String cmd = norm(body.trim()).toLowerCase(Locale.US);
        if (cmd.isEmpty()) return null;

        // 帮助
        if ("帮助".equals(cmd) || "help".equals(cmd) || "?".equals(cmd) || "？".equals(cmd)
                || "命令".equals(cmd) || "菜单".equals(cmd)) {
            return helpText();
        }
        // 状态
        if ("状态".equals(cmd) || "status".equals(cmd) || "查询状态".equals(cmd) || "查看状态".equals(cmd)) {
            return statusText(c);
        }
        // 数量统计
        if ("数量".equals(cmd) || "count".equals(cmd) || "短信数量".equals(cmd) || "统计".equals(cmd)) {
            return countText();
        }
        // 本机号码隐藏：查询
        if ("隐藏".equals(cmd) || "隐藏号码".equals(cmd) || "隐藏本机".equals(cmd) || "本机号码".equals(cmd)) {
            return hideLocal(c) ? "本机号码隐藏：已开启（转发内容不附带本机号码）"
                    : "本机号码隐藏：已关闭（转发内容附带本机号码）";
        }
        // 本机号码隐藏：设置
        if ("隐藏开".equals(cmd) || "隐藏号码开".equals(cmd) || "隐藏本机开".equals(cmd)) {
            setHideLocal(c, true);
            return "已开启本机号码隐藏：转发短信不再附带本机号码。";
        }
        if ("隐藏关".equals(cmd) || "隐藏号码关".equals(cmd) || "隐藏本机关".equals(cmd)) {
            setHideLocal(c, false);
            return "已关闭本机号码隐藏：转发短信将附带本机号码。";
        }
        // 来信号码脱敏：查询
        if ("脱敏".equals(cmd) || "号码脱敏".equals(cmd)) {
            return maskSender(c) ? "来信号码脱敏：已开启（如 138****1234）"
                    : "来信号码脱敏：已关闭（显示完整号码）";
        }
        // 来信号码脱敏：设置
        if ("脱敏开".equals(cmd) || "号码脱敏开".equals(cmd)) {
            setMaskSender(c, true);
            return "已开启来信号码脱敏：转发时号码打码显示。";
        }
        if ("脱敏关".equals(cmd) || "号码脱敏关".equals(cmd)) {
            setMaskSender(c, false);
            return "已关闭来信号码脱敏：转发时显示完整号码。";
        }
        return null;
    }

    private static String statusText(Context c) {
        String local = getLocalNumber(c);
        return "【短信转发状态】\n"
                + "转发开关：" + (isEnabled(c) ? "已开启" : "已关闭") + "\n"
                + "推送渠道：" + channelName(getChannel(c)) + "\n"
                + "本机号码：" + (local.isEmpty() ? "未识别" : local) + "\n"
                + "本机号码隐藏：" + (hideLocal(c) ? "开（转发不附带本机号码）" : "关（转发附带本机号码）") + "\n"
                + "来信号码脱敏：" + (maskSender(c) ? "开（号码打码）" : "关（显示完整号码）") + "\n"
                + "回复「帮助」查看所有命令";
    }

    private static String countText() {
        int recv = 0, send = 0, pushedRecv = 0, cmd = 0;
        synchronized (records) {
            for (SmsRecord r : records) {
                if ("send".equals(r.type)) {
                    send++;
                } else if ("cmd".equals(r.type)) {
                    cmd++;
                } else {
                    recv++;
                    if (r.pushed) pushedRecv++;
                }
            }
        }
        return "【短信统计】\n"
                + "共收到：" + recv + " 条\n"
                + "共发出：" + send + " 条\n"
                + "成功转发：" + pushedRecv + " 条\n"
                + "命令：" + cmd + " 条";
    }

    private static String helpText() {
        return "【短信命令】\n"
                + "状态 - 查看转发状态\n"
                + "数量 - 短信统计\n"
                + "隐藏 开/关 - 转发是否附带本机号码\n"
                + "脱敏 开/关 - 来信号码是否打码\n"
                + "帮助 - 本提示";
    }

    private static String channelName(String ch) {
        if ("dingtalk".equals(ch)) return "钉钉";
        if ("wecom".equals(ch)) return "企业微信";
        if ("bark".equals(ch)) return "Bark";
        if ("webhook".equals(ch)) return "Webhook";
        if ("email".equals(ch)) return "邮箱";
        if ("sms".equals(ch)) return "转发到手机号";
        if ("serverchan".equals(ch)) return "Server酱";
        if ("telegram".equals(ch)) return "Telegram";
        return ch == null ? "" : ch;
    }

    /** 去空格（半角+全角），用于命令归一化匹配。 */
    private static String norm(String s) {
        return s.replace(" ", "").replace("\u3000", "");
    }

    /** 号码打码：保留前3后4，如 138****1234；太短则不处理。 */
    private static String maskNumber(String num) {
        if (num == null) return "";
        String s = num.replace(" ", "").replace("-", "");
        if (s.length() < 7) return num;
        return s.substring(0, 3) + "****" + s.substring(s.length() - 4);
    }

    // ---------------- 记录 ----------------

    public static List<SmsRecord> getRecords() {
        synchronized (records) {
            return new ArrayList<>(records);
        }
    }

    /** 删除早于指定天数（24 小时 × days）的短信记录，返回删除条数。 */
    public static int deleteRecordsOlderThan(int days) {
        if (days <= 0) return 0;
        long cutoff = System.currentTimeMillis() - days * 24L * 3600L * 1000L;
        int removed = 0;
        synchronized (records) {
            for (int i = records.size() - 1; i >= 0; i--) {
                if (records.get(i).time < cutoff) {
                    records.remove(i);
                    removed++;
                }
            }
        }
        return removed;
    }

    /** 当前保留的短信记录条数。 */
    public static int recordCount() {
        synchronized (records) {
            return records.size();
        }
    }

    public static String recordsJson() {
        synchronized (records) {
            StringBuilder sb = new StringBuilder();
            sb.append("[");
            for (int i = 0; i < records.size(); i++) {
                SmsRecord r = records.get(i);
                if (i > 0) sb.append(",");
                sb.append("{\"from\":\"").append(json(r.from)).append("\",")
                        .append("\"body\":\"").append(json(r.body)).append("\",")
                        .append("\"time\":\"").append(json(fmt(r.time))).append("\",")
                        .append("\"pushed\":").append(r.pushed).append(",")
                        .append("\"type\":\"").append(r.type == null ? "recv" : r.type).append("\"}");
            }
            sb.append("]");
            return sb.toString();
        }
    }

    private static String fmt(long t) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(t));
    }

    // ---------------- 工具 ----------------

    private static String json(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    private static String urlEncode(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return s == null ? "" : s;
        }
    }
}
