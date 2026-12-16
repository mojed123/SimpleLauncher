package com.simple.launcher;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 网络工具：获取本机 IPv4 地址、WiFi 名称、访问 URL。
 */
public class NetworkUtils {

    /** 获取所有非回环的 IPv4 地址（含 WiFi、热点、以太网等） */
    public static List<String> getIpv4Addresses() {
        List<String> result = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp()) continue;
                for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
                    if (addr.isLoopbackAddress()) continue;
                    if (addr instanceof Inet4Address) {
                        result.add(addr.getHostAddress());
                    }
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return result;
    }

    /**
     * 返回「真正已连上」的 WiFi SSID（去除系统包裹的双引号）。
     * 未真正连上（仅关联中/扫描中/无 IP）或 WiFi 关闭返回 null。
     *
     * 重要（2026-11-18 修复）：不能只看 {@code WifiInfo.getSSID()}。真机验证在这台
     * msm8916 设备上，即使处于 SCANNING / NetworkInfo DISCONNECTED / wlan0=0.0.0.0
     * （根本没连上），getSSID() 仍返回正在尝试的目标 SSID。旧实现据此误判「已连上」，
     * 导致自动连接直接跳过、失败重试与重开关恢复都永不触发。
     * 故这里必须三重确认：Supplicant 状态 COMPLETED + 网络层 CONNECTED + 拿到非 0 IP。
     */
    public static String getConnectedSsid(Context context) {
        try {
            WifiManager wm = (WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm == null || !wm.isWifiEnabled()) return null;
            WifiInfo info = wm.getConnectionInfo();
            if (info == null) return null;

            // 1) Supplicant 必须完成握手（COMPLETED），排除 SCANNING/ASSOCIATING 等中间态
            SupplicantState sup = info.getSupplicantState();
            if (sup != SupplicantState.COMPLETED) return null;

            // 2) 网络层必须已连接（排除 DISCONNECTING / CONNECTING）
            ConnectivityManager cm = (ConnectivityManager) context.getApplicationContext()
                    .getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm != null ? cm.getNetworkInfo(ConnectivityManager.TYPE_WIFI) : null;
            if (ni == null || !ni.isConnected()) return null;

            // 3) wlan 接口必须真的拿到 IP（排除 0.0.0.0 的假连接）。
            //    只读 wlan* 接口，避免 USB(rndis0)/热点(bridge) 的 IP 造成误判。
            boolean hasIp = false;
            for (NetworkInterface wlanNi : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (wlanNi == null || !wlanNi.isUp()) continue;
                String n = wlanNi.getName();
                if (n == null || !n.startsWith("wlan")) continue;
                for (InetAddress addr : Collections.list(wlanNi.getInetAddresses())) {
                    if (addr instanceof Inet4Address) {
                        String ip = addr.getHostAddress();
                        if (ip != null && !ip.startsWith("0.0.0.0")) {
                            hasIp = true;
                            break;
                        }
                    }
                }
                if (hasIp) break;
            }
            if (!hasIp) return null;

            String ssid = info.getSSID();
            if (ssid != null && !ssid.isEmpty() && !"<unknown ssid>".equals(ssid)) {
                if (ssid.length() >= 2 && ssid.startsWith("\"") && ssid.endsWith("\"")) {
                    ssid = ssid.substring(1, ssid.length() - 1);
                }
                return ssid;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** 获取当前 WiFi 名称（SSID） */
    public static String getWifiSsid(Context context) {
        try {
            WifiManager wm = (WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                String ssid = wm.getConnectionInfo().getSSID();
                if (ssid != null && !ssid.isEmpty() && !"<unknown ssid>".equals(ssid)) {
                    return ssid;
                }
            }
        } catch (Exception ignored) {
        }
        return "未连接 WiFi";
    }

    /** 拼装访问地址文案：始终包含本机地址 + 所有局域网地址 */
    public static String getAccessUrls(Context context) {
        int port = HttpServer.currentPort;
        StringBuilder sb = new StringBuilder();
        sb.append("本机访问: http://127.0.0.1:").append(port);
        for (String ip : getIpv4Addresses()) {
            sb.append("   |   ").append(ip).append(":").append(port);
        }
        return sb.toString();
    }

    /**
     * 检测 USB 网络共享（RNDIS Tethering）是否已真正开启。
     *
     * 用于开机判断：设备通过 USB 共享网络时（电脑经设备上网），无需再开 WiFi 热点或 USB 共享。
     *
     * 实机（高通 msm8916 / Android 4.4.4）验证结论：
     *   - 未开启 tethering 时 rndis0 接口为 DOWN；
     *   - 开启 tethering（setUsbTethering）后 rndis0 变为 UP，但 IP 分配在桥接口 bridge1
     *     （192.168.100.1）上，rndis0 自身并不持有 IPv4。
     * 因此「是否开启」应以 rndis0 接口 isUp 为准，而不是要求 rndis0 持有 IPv4——
     * 后者在这类桥接架构下会恒为 false，导致开机编排反复尝试开启 USB 网络。
     */
    public static boolean hasUsbNetwork() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (ni == null || !ni.isUp()) continue;
                String name = ni.getName();
                if (name == null) continue;
                name = name.toLowerCase();
                // RNDIS / USB 网络共享接口 UP 即认为 tethering 已开启
                if (name.startsWith("rndis") || name.startsWith("usb")) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }
}
