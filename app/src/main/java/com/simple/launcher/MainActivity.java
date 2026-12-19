package com.simple.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.ConnectivityManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 桌面启动器：以网格展示所有可启动应用，点击即可打开；
 * 同时负责启动内置 Web 服务器服务，并在顶部显示 Web 访问地址。
 */
public class MainActivity extends Activity {

    /** 供 Web 服务器回调启动应用（前台时） */
    public static MainActivity instance;
    public static boolean foreground;

    private GridView gridView;
    private TextView ipInfoText;
    private final List<AppInfo> apps = new ArrayList<>();
    private AppAdapter adapter;

    private final BroadcastReceiver networkReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateIpInfo();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        gridView = findViewById(R.id.grid);
        ipInfoText = findViewById(R.id.ipInfo);

        // 桌面设置（4 项）与 usb网络（仅手动开启），见顶部两个按钮
        findViewById(R.id.btnSettings).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        });
        findViewById(R.id.btnUsb).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                enableUsbNetworkManually();
            }
        });
        // 快捷按钮：重启 / 关机（需 root，带确认弹窗）
        findViewById(R.id.btnReboot).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmPowerAction("确认重启设备？",
                        "设备将立即重启，网页后台约 1~2 分钟后恢复。", true);
            }
        });
        findViewById(R.id.btnPoweroff).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmPowerAction("确认关机？",
                        "关机后设备直接断电，需重新插电开机。", false);
            }
        });

        // 集成的最新网页 CA 根证书：设为进程内全局 HTTPS 信任库（后台加载）
        CertificateManager.installDefault(getApplicationContext());

        loadApps();
        adapter = new AppAdapter();
        gridView.setAdapter(adapter);
        gridView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < apps.size()) {
                    launchApp(apps.get(position));
                }
            }
        });

        updateIpInfo();
        startWebServer();
        requestNotificationPermission();
        requestLocationPermission();
        maybeFirstRunGuide();
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter();
        filter.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
        filter.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(networkReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(networkReceiver, filter);
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        try {
            unregisterReceiver(networkReceiver);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        instance = this;
        foreground = true;
        loadApps();
        if (adapter != null) adapter.notifyDataSetChanged();
        updateIpInfo();
    }

    @Override
    protected void onPause() {
        super.onPause();
        foreground = false;
    }

    /**
     * 简易桌面作为默认主屏幕时，按返回键不应结束自己：
     * 否则会直接露出系统备用桌面 l.l（6K.apk），它的 5 列图标标签会互相挤压重叠。
     * 与 AOSP Launcher 一致，主屏按返回键保持不动。
     */
    @Override
    public void onBackPressed() {
        // 留在桌面，不 finish、不 moveTaskToBack
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (instance == this) instance = null;
    }

    /** 「usb网络」按钮：仅手动开启一次 USB 网络共享，不提供自动/开机等附加功能。 */
    private void enableUsbNetworkManually() {
        android.widget.Toast.makeText(this, "正在手动开启 usb网络…",
                android.widget.Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                final boolean ok = UsbTetherManager.ensure(MainActivity.this);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        android.widget.Toast.makeText(MainActivity.this,
                                ok ? "usb网络已开启" : "usb网络开启失败（需 root 或用 USB 连接电脑）",
                                android.widget.Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }, "usb-tether").start();
    }

    /** 桌面快捷电源按钮：确认后 root 下发重启/关机。 */
    private void confirmPowerAction(String title, String msg, final boolean reboot) {
        try {
            new AlertDialog.Builder(this)
                    .setTitle(title)
                    .setMessage(msg)
                    .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface dialog, int which) {
                            android.widget.Toast.makeText(MainActivity.this,
                                    reboot ? "正在重启设备…" : "正在关机…",
                                    android.widget.Toast.LENGTH_SHORT).show();
                            new Thread(new Runnable() {
                                @Override public void run() {
                                    if (reboot) {
                                        ControlUtils.powerReboot();
                                    } else {
                                        ControlUtils.powerOff();
                                    }
                                }
                            }, "PowerAction").start();
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Exception ignored) {
        }
    }

    private void startWebServer() {
        Intent intent = new Intent(this, WebServerService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(intent);
            } else {
                startService(intent);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 100);
            }
        }
    }

    /** WiFi 扫描在 Android 6.0+ 需要定位权限 */
    private void requestLocationPermission() {
        if (Build.VERSION.SDK_INT >= 23) {
            if (checkSelfPermission("android.permission.ACCESS_FINE_LOCATION")
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.ACCESS_FINE_LOCATION"}, 101);
            }
        }
    }

    /**
     * 首次进入应用：后台检测 root 权限，完成后弹窗告知结果，
     * 并按结果引导跳转到设置（无 root → 无障碍设置；有 root → 系统设置）。
     * 仅首次运行执行一次（用 SharedPreferences 标记）。
     */
    private void maybeFirstRunGuide() {
        final SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
        if (sp.getBoolean("first_run_done", false)) return;
        sp.edit().putBoolean("first_run_done", true).apply();

        // root 检测需要起 su 进程，放后台线程避免阻塞主线程
        new Thread(new Runnable() {
            @Override
            public void run() {
                final boolean hasRoot = ControlUtils.isRootAvailable();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        showFirstRunDialog(hasRoot);
                    }
                });
            }
        }).start();
    }

    /** 首次引导对话框：展示 root 检测结果，并引导跳转到设置。 */
    private void showFirstRunDialog(final boolean hasRoot) {
        String title;
        String message;
        String positive;
        if (hasRoot) {
            title = "已检测到 Root 权限";
            message = "设备已授予 Root 权限，关闭飞行模式 / USB 网络共享 / 无线 ADB / 切卡等所有功能均可正常使用。";
            positive = "进入设置";
        } else {
            title = "未检测到 Root 权限";
            message = "当前设备未检测到 Root，部分功能（关闭飞行模式 / USB 网络 / 无线 ADB 等）将受限。"
                    + (Build.VERSION.SDK_INT >= 24
                        ? "可开启「无障碍服务」作为替代方案（用于自动关闭飞行模式）。"
                        : "建议检查设备是否已 Root。");
            positive = "去开启设置";
        }
        try {
            new AlertDialog.Builder(this)
                    .setTitle(title)
                    .setMessage(message)
                    .setPositiveButton(positive, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            if (hasRoot) {
                                openSystemSettings();
                            } else {
                                openAccessibilitySettings();
                            }
                        }
                    })
                    .setNegativeButton("稍后", null)
                    .show();
        } catch (Exception ignored) {
        }
    }

    private void openSystemSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        } catch (Exception ignored) {
        }
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Exception e) {
            openSystemSettings();
        }
    }

    private void loadApps() {
        PackageManager pm = getPackageManager();
        Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
        mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> infos = pm.queryIntentActivities(mainIntent, 0);

        // 过滤掉同时声明了 HOME 的「桌面」组件（例如系统备用桌面 l.l，标签显示为 Launcher）：
        // 它只是主屏幕实现，不应作为普通应用出现在桌面网格里，点进去会露出那套图标挤压的备用桌面。
        Set<String> homeComponents = new HashSet<>();
        try {
            Intent homeIntent = new Intent(Intent.ACTION_MAIN);
            homeIntent.addCategory(Intent.CATEGORY_HOME);
            List<ResolveInfo> homes = pm.queryIntentActivities(homeIntent, 0);
            if (homes != null) {
                for (ResolveInfo hr : homes) {
                    if (hr != null && hr.activityInfo != null) {
                        homeComponents.add(hr.activityInfo.packageName + "/" + hr.activityInfo.name);
                    }
                }
            }
        } catch (Exception ignored) {
        }

        apps.clear();
        final String selfPkg = getPackageName();
        for (ResolveInfo ri : infos) {
            if (ri == null || ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (pkg == null || pkg.equals(selfPkg)) continue;
            if (homeComponents.contains(pkg + "/" + ri.activityInfo.name)) continue;

            AppInfo info = new AppInfo();
            info.label = ri.loadLabel(pm).toString();
            info.icon = ri.loadIcon(pm);
            info.packageName = pkg;

            Intent launch = new Intent(Intent.ACTION_MAIN);
            launch.addCategory(Intent.CATEGORY_LAUNCHER);
            launch.setClassName(pkg, ri.activityInfo.name);
            launch.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            info.launchIntent = launch;

            apps.add(info);
        }
        Collections.sort(apps, new Comparator<AppInfo>() {
            @Override
            public int compare(AppInfo a, AppInfo b) {
                return a.label.toLowerCase().compareTo(b.label.toLowerCase());
            }
        });
    }

    private void launchApp(AppInfo info) {
        try {
            startActivity(info.launchIntent);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /** 供 Web 服务器调用：启动指定包名应用 */
    public void launchPackage(String pkg) {
        for (AppInfo a : apps) {
            if (a.packageName.equals(pkg)) {
                launchApp(a);
                return;
            }
        }
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) startActivity(i);
        } catch (Exception ignored) {
        }
    }

    private void updateIpInfo() {
        ipInfoText.setText(NetworkUtils.getAccessUrls(getApplicationContext()));
    }

    private class AppAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return apps.size();
        }

        @Override
        public Object getItem(int position) {
            return apps.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ViewHolder holder;
            if (convertView == null) {
                convertView = getLayoutInflater().inflate(R.layout.item_app, parent, false);
                holder = new ViewHolder();
                holder.icon = convertView.findViewById(R.id.icon);
                holder.label = convertView.findViewById(R.id.label);
                convertView.setTag(holder);
            } else {
                holder = (ViewHolder) convertView.getTag();
            }
            AppInfo info = apps.get(position);
            holder.icon.setImageDrawable(info.icon);
            holder.label.setText(info.label);
            return convertView;
        }
    }

    static class ViewHolder {
        ImageView icon;
        TextView label;
    }
}
