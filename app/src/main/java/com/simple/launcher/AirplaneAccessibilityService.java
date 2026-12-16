package com.simple.launcher;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * 无障碍服务：在无 root 时（Android 7+）通过点击系统快捷设置里的"飞行模式"开关来关闭飞行模式。
 *
 * 飞行模式没有对应的 GLOBAL_ACTION，因此做法是：
 *   1. performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS) 展开快捷设置面板
 *   2. 异步遍历无障碍节点树，找到 text/contentDescription 含"飞行模式/Airplane"的节点
 *   3. 向上找到可点击的祖先（开关 tile）并触发点击，最后收起面板
 */
public class AirplaneAccessibilityService extends AccessibilityService {

    private static final String TAG = "AirplaneAccService";
    private static volatile AirplaneAccessibilityService instance;

    // "自动关闭飞行模式"开关统一走 AirplaneModeReceiver.isAutoCloseEnabled()：
    // 默认值由 APK 识别设备后决定（纸盒类开 / 其它设备关），手动设置覆盖默认值。

    /** 防抖：距上次检测最小间隔。 */
    private long lastCheck = 0;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Log.i(TAG, "无障碍服务已连接");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 状态栏/快捷设置变化时（例如飞行模式开启后状态栏出现"飞机图标"）触发检测：
        // 读系统设置判断飞行模式是否开启，是则自动关闭。
        if (event == null) return;
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastCheck < 3000) return; // 防抖
        lastCheck = now;

        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                if (!isAutoCloseEnabled(app)) return;
                boolean on = readAirplaneOn(app);
                if (on) {
                    Log.i(TAG, "无障碍检测到飞行模式已开启（飞机图标），发起自动关闭");
                    doCloseAirplaneMode();
                }
            }
        }, "AccIconCheck").start();
    }

    private static boolean isAutoCloseEnabled(Context c) {
        try {
            return AirplaneModeReceiver.isAutoCloseEnabled(c);
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean readAirplaneOn(Context c) {
        try {
            return Settings.Global.getInt(c.getContentResolver(), "airplane_mode_on", 0) != 0;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (instance == this) instance = null;
    }

    /**
     * 通过无障碍关闭飞行模式。
     *
     * @return true 表示已发起关闭动作（不代表一定成功，受设备 UI 差异影响）
     */
    public static boolean closeAirplaneMode() {
        AirplaneAccessibilityService s = instance;
        if (s == null) return false;
        s.doCloseAirplaneMode();
        return true;
    }

    /**
     * 通用：在当前活跃窗口查找「文本同时包含所有关键词」的节点并点击。
     * 用于 USB 网络共享等无 GLOBAL_ACTION 的场景下的模拟点击。
     *
     * @param keywords 需同时命中的关键词（如 {"USB","共享"}）
     * @return true 表示已点击到目标节点
     */
    public static boolean clickByText(final String[] keywords) {
        AirplaneAccessibilityService s = instance;
        if (s == null) return false;
        return s.doClickByText(keywords);
    }

    private boolean doClickByText(final String[] keywords) {
        final long deadline = System.currentTimeMillis() + 6000;
        while (System.currentTimeMillis() < deadline) {
            try {
                AccessibilityNodeInfo root = getRootInActiveWindow();
                if (root != null) {
                    boolean hit = searchAndClickAny(root, keywords);
                    root.recycle();
                    if (hit) return true;
                }
            } catch (Exception ignored) {
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                return false;
            }
        }
        return false;
    }

    /** 递归遍历，匹配「同时包含所有关键词」的节点并点击。 */
    private boolean searchAndClickAny(AccessibilityNodeInfo node, String[] keywords) {
        if (node == null) return false;
        CharSequence t = node.getText();
        CharSequence d = node.getContentDescription();
        String s = (t != null ? t.toString() : "") + " " + (d != null ? d.toString() : "");
        if (!s.trim().isEmpty()) {
            boolean match = true;
            for (String kw : keywords) {
                if (kw == null || kw.isEmpty()) continue;
                if (!s.contains(kw)) {
                    match = false;
                    break;
                }
            }
            if (match && tryClickClickable(node)) return true;
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null && searchAndClickAny(child, keywords)) return true;
        }
        return false;
    }

    private void doCloseAirplaneMode() {
        try {
            performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS);
        } catch (Exception e) {
            Log.e(TAG, "打开快捷设置失败", e);
            return;
        }
        final long deadline = System.currentTimeMillis() + 4000;
        new Thread(new Runnable() {
            @Override
            public void run() {
                while (System.currentTimeMillis() < deadline) {
                    try {
                        AccessibilityNodeInfo root = getRootInActiveWindow();
                        if (root != null) {
                            boolean done = searchAndClick(root);
                            root.recycle();
                            if (done) {
                                collapse();
                                return;
                            }
                        }
                    } catch (Exception ignored) {
                    }
                    try {
                        Thread.sleep(250);
                    } catch (InterruptedException e) {
                        collapse();
                        return;
                    }
                }
                collapse();
            }
        }, "AccCloseAirplane").start();
    }

    private void collapse() {
        try {
            performGlobalAction(GLOBAL_ACTION_BACK);
        } catch (Exception ignored) {
        }
    }

    /** 向上找可点击节点并触发点击。 */
    private boolean tryClickClickable(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo cur = n;
        int depth = 0;
        while (cur != null && depth < 8) {
            if (cur.isClickable()) {
                try {
                    if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
                } catch (Exception ignored) {
                }
            }
            cur = cur.getParent();
            depth++;
        }
        return false;
    }

    /** 递归遍历，匹配 text/contentDescription 含关键词的节点并点击。 */
    private boolean searchAndClick(AccessibilityNodeInfo node) {
        if (node == null) return false;
        CharSequence t = node.getText();
        CharSequence d = node.getContentDescription();
        String s = (t != null ? t.toString() : "") + " " + (d != null ? d.toString() : "");
        if (!s.trim().isEmpty()
                && (s.contains("飞行") || s.toLowerCase().contains("airplane")
                || s.toLowerCase().contains("flight"))) {
            if (tryClickClickable(node)) return true;
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null && searchAndClick(child)) return true;
        }
        return false;
    }
}
