package com.simple.launcher;

import android.content.Context;
import android.os.Build;
import android.telephony.CellInfo;
import android.telephony.CellInfoGsm;
import android.telephony.CellInfoLte;
import android.telephony.CellInfoWcdma;
import android.telephony.CellSignalStrengthGsm;
import android.telephony.CellSignalStrengthLte;
import android.telephony.CellSignalStrengthWcdma;
import android.telephony.TelephonyManager;

import java.io.BufferedReader;
import java.io.FileReader;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.List;

/**
 * 设备信息读取：4G/3G 信号强度、IMEI、SIM 运营商、网络制式、MAC 地址。
 *
 * 全部使用系统 API，minSdk 19 兼容；针对 4G 随身 WiFi 设备（Android 4.4.4）优先走
 * getAllCellInfo() / getDeviceId() 等老接口，高版本权限受限时返回友好占位文案。
 */
public class DeviceInfoUtils {

    /** 无信号 / 读取失败时返回的哨兵值 */
    public static final int NO_SIGNAL = Integer.MIN_VALUE;

    // ---------------- 信号强度 ----------------

    /** 读取当前移动网络信号强度（dBm）。取不到返回 {@link #NO_SIGNAL}。 */
    public static int getMobileSignalDbm(Context c) {
        try {
            TelephonyManager tm = (TelephonyManager) c.getApplicationContext()
                    .getSystemService(Context.TELEPHONY_SERVICE);
            if (tm == null) return NO_SIGNAL;
            // getAllCellInfo 为 API 17+，minSdk 19 可直接用
            List<CellInfo> cells = tm.getAllCellInfo();
            if (cells != null) {
                for (CellInfo ci : cells) {
                    if (ci == null || !ci.isRegistered()) continue;
                    if (ci instanceof CellInfoLte) {
                        CellSignalStrengthLte s = ((CellInfoLte) ci).getCellSignalStrength();
                        if (s != null) return s.getDbm();
                    } else if (ci instanceof CellInfoWcdma) {
                        CellSignalStrengthWcdma s = ((CellInfoWcdma) ci).getCellSignalStrength();
                        if (s != null) return s.getDbm();
                    } else if (ci instanceof CellInfoGsm) {
                        CellSignalStrengthGsm s = ((CellInfoGsm) ci).getCellSignalStrength();
                        if (s != null) return s.getDbm();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return NO_SIGNAL;
    }

    /** 把 dBm 换算成 0~4 格信号（与前端 sigBar 一致）。 */
    public static int signalLevel(int dbm) {
        if (dbm == NO_SIGNAL) return 0;
        if (dbm >= -60) return 4;
        if (dbm >= -70) return 3;
        if (dbm >= -80) return 2;
        if (dbm >= -100) return 1;
        return 0;
    }

    // ---------------- IMEI ----------------

    /** 读取 IMEI。API 26+ 用 getImei()，以下用 getDeviceId()；权限不足返回占位文案。 */
    public static String getImei(Context c) {
        try {
            TelephonyManager tm = (TelephonyManager) c.getApplicationContext()
                    .getSystemService(Context.TELEPHONY_SERVICE);
            if (tm == null) return "未知";
            if (Build.VERSION.SDK_INT >= 26) {
                String imei = tm.getImei();
                return (imei == null || imei.isEmpty()) ? "未知" : imei;
            } else {
                String imei = tm.getDeviceId();
                return (imei == null || imei.isEmpty()) ? "未知" : imei;
            }
        } catch (Exception e) {
            // Android 10+ 无 READ_PRIVILEGED_PHONE_STATE 会抛 SecurityException
            return "需系统权限";
        }
    }

    // ---------------- SIM / 运营商 ----------------

    /** 运营商名称，如「中国移动」。 */
    public static String getSimOperator(Context c) {
        try {
            TelephonyManager tm = (TelephonyManager) c.getApplicationContext()
                    .getSystemService(Context.TELEPHONY_SERVICE);
            if (tm == null) return "未知";
            String op = tm.getNetworkOperatorName();
            return (op == null || op.isEmpty()) ? "未知" : op;
        } catch (Exception e) {
            return "未知";
        }
    }

    /** 当前网络制式名称：4G LTE / 3G / 2G 等。 */
    public static String getNetworkTypeName(Context c) {
        try {
            TelephonyManager tm = (TelephonyManager) c.getApplicationContext()
                    .getSystemService(Context.TELEPHONY_SERVICE);
            if (tm == null) return "未知";
            int type = tm.getNetworkType();
            switch (type) {
                case TelephonyManager.NETWORK_TYPE_LTE:
                    return "4G LTE";
                case TelephonyManager.NETWORK_TYPE_HSPAP:
                    return "3G H+";
                case TelephonyManager.NETWORK_TYPE_HSPA:
                    return "3G HSPA";
                case TelephonyManager.NETWORK_TYPE_HSDPA:
                    return "3G HSDPA";
                case TelephonyManager.NETWORK_TYPE_HSUPA:
                    return "3G HSUPA";
                case TelephonyManager.NETWORK_TYPE_UMTS:
                    return "3G UMTS";
                case TelephonyManager.NETWORK_TYPE_CDMA:
                    return "2G CDMA";
                case TelephonyManager.NETWORK_TYPE_EVDO_0:
                case TelephonyManager.NETWORK_TYPE_EVDO_A:
                case TelephonyManager.NETWORK_TYPE_EVDO_B:
                    return "3G EVDO";
                case TelephonyManager.NETWORK_TYPE_1xRTT:
                    return "2G 1xRTT";
                case TelephonyManager.NETWORK_TYPE_GPRS:
                    return "2G GPRS";
                case TelephonyManager.NETWORK_TYPE_EDGE:
                    return "2G EDGE";
                default:
                    return "未知(" + type + ")";
            }
        } catch (Exception e) {
            return "未知";
        }
    }

    // ---------------- 关于本机 ----------------

    /** 基带版本，如「UFI103_CT 20220801」。 */
    public static String getBasebandVersion() {
        try {
            String v = Build.getRadioVersion();
            return (v == null || v.trim().isEmpty()) ? "未知" : v.trim();
        } catch (Exception e) {
            return "未知";
        }
    }

    /** 硬件平台名称（Build.HARDWARE）。 */
    public static String getHardware() {
        try {
            String h = Build.HARDWARE;
            return (h == null || h.trim().isEmpty()) ? "未知" : h.trim();
        } catch (Exception e) {
            return "未知";
        }
    }

    /** 内核版本（Linux kernel os.version）。 */
    public static String getKernelVersion() {
        try {
            String v = System.getProperty("os.version");
            return (v == null || v.trim().isEmpty()) ? "未知" : v.trim();
        } catch (Exception e) {
            return "未知";
        }
    }

    // ---------------- MAC 地址 ----------------

    /** 读取本机 MAC 地址（优先 wlan0 sysfs，回退 NetworkInterface 枚举）。 */
    public static String getMacAddress() {
        // 1. 直接读 sysfs（随身 WiFi 设备最常见，最可靠）
        String[] ifaces = {"wlan0", "wlan1", "eth0"};
        for (String iface : ifaces) {
            String mac = readFirstLine("/sys/class/net/" + iface + "/address");
            if (isValidMac(mac)) return mac;
        }
        // 2. NetworkInterface 枚举
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (ni == null || ni.isLoopback()) continue;
                byte[] hw = ni.getHardwareAddress();
                if (hw != null && hw.length == 6 && !isAllZero(hw)) {
                    return formatMac(hw);
                }
            }
        } catch (Exception ignored) {
        }
        return "未知";
    }

    private static String formatMac(byte[] hw) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < hw.length; i++) {
            if (i > 0) sb.append(":");
            sb.append(String.format("%02X", hw[i] & 0xFF));
        }
        return sb.toString();
    }

    private static boolean isAllZero(byte[] hw) {
        for (byte b : hw) {
            if (b != 0) return false;
        }
        return true;
    }

    private static boolean isValidMac(String s) {
        return s != null && s.matches("[0-9a-fA-F]{2}(:[0-9a-fA-F]{2}){5}");
    }

    private static String readFirstLine(String path) {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader(path));
            String line = br.readLine();
            if (line != null) {
                return line.trim();
            }
        } catch (Exception ignored) {
        } finally {
            if (br != null) {
                try {
                    br.close();
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }
}
