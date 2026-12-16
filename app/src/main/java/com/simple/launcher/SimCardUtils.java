package com.simple.launcher;

import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.telephony.TelephonyManager;

/**
 * SIM 卡切换工具（针对 4G 随身 WiFi 设备，双卡：卡一=外置、卡二=内置）。
 *
 * 两套底层机制，由 DeviceProfile 自动分流（2026-11-18）：
 *
 * 1) 纸盒 410（原厂 nanoWeb com.wowi.nanowebyl）：
 *    - 读当前卡：Settings.Global 的 sim_slot_index（0=卡一，1=卡二）
 *    - 切卡：广播 android.intent.action.ELINK_SIM_SWITCH，extra sim_slot=0/1
 *
 * 2) JZ09（原厂 com.youdo.server / ufi 固件）：
 *    脱壳确认原厂 UWifiManager.switchSim 走的是另一套，ELINK 广播在 9008 镜像
 *    出现 0 次、真机 result=0 无效：
 *    - 切卡：广播 android.led.sim.switch，extra slot=1/2（其它值原厂当 3）
 *    - 当前卡：原厂存 /data/data/com.youdo.server/shared_prefs/spUtils.xml 的
 *      sp_sim_slot（1/2/3，3=兜底未知）。桌面无读权限，用 root 读取。
 *
 * 网页 UI 统一用 0=卡一(外置)、1=卡二(内置)，本类内部映射成各平台的槽位值，
 * 网页端无需关心平台差异。
 */
public class SimCardUtils {

    /** 纸盒 410 切卡广播（设备底层固件监听）。 */
    public static final String ACTION_SIM_SWITCH = "android.intent.action.ELINK_SIM_SWITCH";
    public static final String ACTION_SIM_SWITCH_STATUS = "android.intent.action.ELINK_SIM_SWITCH_STATUS";

    /** JZ09 切卡广播（脱壳 com.youdo.server 确认）。 */
    private static final String ACTION_SIM_SWITCH_JZ09 = "android.led.sim.switch";

    private static final String KEY_SIM_SLOT_INDEX = "sim_slot_index";
    /** 原厂 JZ09 存卡槽的 sp（root 读取）。 */
    private static final String YOUDO_SP = "/data/data/com.youdo.server/shared_prefs/spUtils.xml";
    private static final String KEY_YOUDO_SLOT = "sp_sim_slot";

    /** 槽位含义（与网页 UI 约定一致） */
    public static final int SLOT_EXTERNAL = 0; // 卡一：外置卡
    public static final int SLOT_INTERNAL = 1; // 卡二：内置卡

    /**
     * 读取当前使用的 SIM 卡槽：0=卡一(外置)、1=卡二(内置)、-1=未知。
     * JZ09 优先读原厂 sp_sim_slot(root)，读不到再退回本地 sim_slot_index。
     */
    public static int getCurrentSimSlot(Context c) {
        if (DeviceProfile.isJz09(c)) {
            int jz = readJz09Slot();
            if (jz == 1) return SLOT_EXTERNAL;
            if (jz == 2) return SLOT_INTERNAL;
            // 3(兜底)/读不到 -> 再用本地记录兜底
        }
        try {
            return Settings.Global.getInt(c.getApplicationContext().getContentResolver(),
                    KEY_SIM_SLOT_INDEX, -1);
        } catch (Exception e) {
            return -1;
        }
    }

    /**
     * 切换到指定卡槽。slot 用网页约定：0=卡一(外置)、1=卡二(内置)。
     * JZ09 发 android.led.sim.switch(slot=1/2)；纸盒410 发 ELINK(sim_slot=0/1)。
     * 成功后把槽位写入 sim_slot_index 供网页回显（root，JZ09 无写权限）。
     */
    public static boolean switchSimSlot(Context c, int slot) {
        try {
            if (DeviceProfile.isJz09(c)) {
                int jzSlot = (slot == SLOT_INTERNAL) ? 2 : 1; // 0->1, 1->2；其它按卡一
                Intent i = new Intent(ACTION_SIM_SWITCH_JZ09);
                i.putExtra("slot", jzSlot);
                c.getApplicationContext().sendBroadcast(i);
                // 同时置本地记录，供 UI 立即回显（原厂后续会更新 sp_sim_slot）
                ControlUtils.execRoot("settings put global " + KEY_SIM_SLOT_INDEX + " " + slot);
            } else {
                Intent i = new Intent(ACTION_SIM_SWITCH);
                i.putExtra("sim_slot", slot);
                c.getApplicationContext().sendBroadcast(i);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** root 读原厂 sp_sim_slot，返回 1/2/3，读不到返回 -1。 */
    private static int readJz09Slot() {
        try {
            String out = ControlUtils.execRoot(
                    "grep -o 'name=\"" + KEY_YOUDO_SLOT + "\" value=\"[0-9]*\"' " + YOUDO_SP
                            + " 2>/dev/null");
            if (out == null) return -1;
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("value=\"(\\d+)\"").matcher(out);
            if (m.find()) return Integer.parseInt(m.group(1));
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /** 读取 SIM 卡状态文案：有效 / 无效 / 无卡。 */
    public static String getSimStateLabel(Context c) {
        try {
            TelephonyManager tm = (TelephonyManager) c.getApplicationContext()
                    .getSystemService(Context.TELEPHONY_SERVICE);
            if (tm == null) return "未知";
            int state = tm.getSimState();
            switch (state) {
                case TelephonyManager.SIM_STATE_READY:
                    return "有效";
                case TelephonyManager.SIM_STATE_ABSENT:
                    return "无卡";
                case TelephonyManager.SIM_STATE_PIN_REQUIRED:
                    return "需 PIN";
                case TelephonyManager.SIM_STATE_PUK_REQUIRED:
                    return "需 PUK";
                case TelephonyManager.SIM_STATE_NETWORK_LOCKED:
                    return "网络锁";
                default:
                    return "无效";
            }
        } catch (Exception e) {
            return "未知";
        }
    }
}
