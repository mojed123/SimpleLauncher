package com.simple.launcher;

import android.content.Context;
import android.net.ConnectivityManager;
import android.util.Log;

import java.lang.reflect.Method;

/**
 * USB 网络共享（USB Tethering / RNDIS）管理模块（重构后的独立职责单元）。
 *
 * 背景：设备通过 USB 线连接电脑时，希望自动共享网络（让电脑经设备 4G 上网）。
 *
 * 实机（高通 msm8916 / Android 4.4.4）验证的关键结论：
 *   1. 仅 setprop sys.usb.config 改 USB 模式「不会」真正开启网络共享——rndis0 接口会一直 DOWN，
 *      电脑无法上网。必须调用 ConnectivityManager.setUsbTethering(true) 才能真正把 rndis0 拉起
 *      并配好桥接/DHCP（IP 分配在 bridge1 192.168.100.1 上）。
 *   2. setUsbTethering 的 IConnectivityManager binder transaction code = 40（4.4.4），
 *      经反编译 framework.jar 确认 + 实机 `service call connectivity 40 i32 1` 验证成功。
 *
 * 开启策略（层层降级）：
 *   1. 已开启（rndis0 UP）→ 直接返回，绝不重复操作；
 *   2. 反射 ConnectivityManager.setUsbTethering(true)（跨版本通用，需 CHANGE_NETWORK_STATE 权限）；
 *   3. root `service call connectivity 40 i32 1`（4.4.4 实机验证）；
 *   4. 模拟点击 —— 打开 TETHER_SETTINGS 设置页，用无障碍点击「USB 共享网络」。
 */
public class UsbTetherManager {

    private static final String TAG = "UsbTether";

    /** 判断 USB 网络共享（tethering）是否已真正开启（rndis0 接口 UP）。 */
    public static boolean isEnabled() {
        return NetworkUtils.hasUsbNetwork();
    }

    /**
     * 确保 USB 网络共享已开启：未开启则依次尝试反射、root service call、模拟点击。
     *
     * @return true 表示最终已开启（或本就开启）
     */
    public static boolean ensure(Context c) {
        if (isEnabled()) return true;

        if (enableByReflect(c)) {
            Log.i(TAG, "已通过反射开启 USB 网络共享");
            return true;
        }

        if (enableByServiceCall()) {
            Log.i(TAG, "已通过 root service call 开启 USB 网络共享");
            return true;
        }

        Log.w(TAG, "root/反射开启 USB 网络共享失败，尝试模拟点击");
        return enableByUi(c);
    }

    /** 反射 ConnectivityManager.setUsbTethering(true)。跨版本通用，需 CHANGE_NETWORK_STATE 权限。 */
    private static boolean enableByReflect(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Method m = cm.getClass().getMethod("setUsbTethering", boolean.class);
            m.invoke(cm, true);
            sleep(3000); // 等 rndis0 up、bridge 配 IP
            return isEnabled();
        } catch (Exception e) {
            Log.w(TAG, "反射开启 USB 网络共享失败", e);
            return false;
        }
    }

    /** root 执行 service call connectivity 40 i32 1（setUsbTethering 的 binder code，4.4.4 实测有效）。 */
    private static boolean enableByServiceCall() {
        ControlUtils.execRoot("service call connectivity 40 i32 1");
        sleep(3000); // 等 rndis0 up、bridge 配 IP
        return isEnabled();
    }

    /** 模拟点击：打开「网络共享与热点」设置页，用无障碍点击「USB 共享网络」。 */
    private static boolean enableByUi(Context c) {
        try {
            ControlUtils.execRoot("am start -a android.settings.TETHER_SETTINGS");
            sleep(1500); // 等设置页加载
            boolean clicked = AirplaneAccessibilityService.clickByText(
                    new String[]{"USB", "共享"});
            if (clicked) {
                sleep(1000);
                Log.i(TAG, "模拟点击「USB 共享网络」成功");
                return true;
            }
            Log.w(TAG, "模拟点击未命中（无障碍服务可能未开启）");
        } catch (Exception e) {
            Log.e(TAG, "模拟点击异常", e);
        }
        return false;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
