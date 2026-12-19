package com.simple.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 桌面设置（从桌面顶部「设置」按钮进入），共五项：
 *   1 主屏幕权限  2 获取 Root 权限  3 关于软件  4 网页证书（桌面本体集成的最新 CA 根证书）
 *   5 检测更新（GitHub Releases + 镜像源选择，支持静默安装/调起系统安装）
 * 与系统设置、网页后台的功能互不重叠。
 */
public class SettingsActivity extends Activity {

    private LinearLayout cards;
    private TextView homeStatus;
    private TextView rootStatus;
    private TextView certStatus;
    private TextView updateStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        cards = (LinearLayout) findViewById(R.id.cards);

        findViewById(R.id.back).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });

        TextView[] s1 = new TextView[1];
        addCard("1  主屏幕权限", "把「简易桌面」设为系统默认主屏幕", "设为默认主屏幕",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { openHomeSettings(); }
                }, s1);
        homeStatus = s1[0];

        TextView[] s2 = new TextView[1];
        addCard("2  获取 Root 权限", "检测 / 触发 Magisk 授权，授予桌面 Root 权限", "检测 / 请求授权",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { requestRoot(); }
                }, s2);
        rootStatus = s2[0];

        TextView[] s3 = new TextView[1];
        addCard("3  关于软件", "版本、包名、后台访问地址与设备信息", "查看关于",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showAbout(); }
                }, s3);
        s3[0].setText("简易桌面 · 内置 Web 后台");

        TextView[] s4 = new TextView[1];
        addCard("4  网页证书", "桌面本体已集成最新 Mozilla CA 根证书包，供 HTTPS 网页请求使用",
                "查看 / 测试",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showCertificate(); }
                }, s4);
        certStatus = s4[0];

        TextView[] s5 = new TextView[1];
        addCard("5  检测更新", "从 GitHub Releases 检查新版本，支持直连或镜像加速下载，校验后安装",
                "检测更新",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { checkUpdate(); }
                }, s5);
        updateStatus = s5[0];

        refreshHome();
        refreshRoot();
        refreshCert();
        refreshUpdateStatus();
        // 确保即使从设置直接进来，证书也已安装为全局 HTTPS 信任库
        CertificateManager.installDefault(getApplicationContext());
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshHome();
        refreshUpdateStatus();
    }

    private LinearLayout addCard(String title, String desc, String buttonText,
                                 View.OnClickListener listener, TextView[] statusOut) {
        int pad = dp(14);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setCornerRadius(dp(10));
        bg.setStroke(1, 0xFFE5E7EB);
        card.setBackgroundDrawable(bg);
        card.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(0xFF111827);
        t.setTextSize(16);
        t.getPaint().setFakeBoldText(true);
        card.addView(t);

        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextColor(0xFF6B7280);
        d.setTextSize(12);
        d.setPadding(0, dp(6), 0, 0);
        card.addView(d);

        TextView s = new TextView(this);
        s.setText("检测中…");
        s.setTextColor(0xFF2563EB);
        s.setTextSize(12);
        s.setPadding(0, dp(8), 0, dp(4));
        card.addView(s);
        statusOut[0] = s;

        Button b = new Button(this);
        b.setText(buttonText);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setOnClickListener(listener);
        card.addView(b);

        cards.addView(card);
        return card;
    }

    // ---------------- 1 主屏幕权限 ----------------

    private void refreshHome() {
        boolean isDefault = isDefaultHome();
        homeStatus.setText(isDefault
                ? "当前已是默认主屏幕（HOME）"
                : "尚未设为默认主屏幕，退出时可能会反复返回");
    }

    private boolean isDefaultHome() {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = getPackageManager().resolveActivity(
                    home, PackageManager.MATCH_DEFAULT_ONLY);
            return ri != null && ri.activityInfo != null
                    && getPackageName().equals(ri.activityInfo.packageName);
        } catch (Exception e) {
            return false;
        }
    }

    private void openHomeSettings() {
        // 1) Android 5.0+ 若系统有「主屏幕」设置页，直接打开（先判断，避免无效跳转）
        try {
            Intent s = new Intent("android.settings.HOME_SETTINGS");
            if (s.resolveActivity(getPackageManager()) != null) {
                s.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(s);
                toast("在「主屏幕」里选择「简易桌面」");
                return;
            }
        } catch (Exception ignored) {
        }

        // 2) Android 4.4 没有 HOME_SETTINGS 页面。
        //    关键：若「简易桌面」已经是默认 HOME，直接发 HOME Intent 会被系统解析回自己，
        //    设置页瞬间被顶掉、看不到任何跳转（表现像闪退）。必须先清掉默认，
        //    系统才会弹 ResolverActivity 让用户选「简易桌面」+「始终」。
        final boolean cleared = clearHomePreferred();
        if (!cleared && isDefaultHome()) {
            // 清不掉默认但本来就已经是默认桌面：什么都不做，只如实告知，
            // 绝不再发一个会把当前页面顶掉的 HOME Intent。
            toast("当前已是默认主屏幕，无需重设");
            return;
        }

        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        home.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            if (cleared) {
                startActivity(home);
                toast("请选择「简易桌面」并点「始终」");
            } else {
                // 兜底：至少给一个可见的选择列表（此列表无「始终」按钮）
                Intent chooser = Intent.createChooser(home, "选择主屏幕");
                chooser.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(chooser);
                toast("请选择「简易桌面」；如需设为默认请再点一次本按钮");
            }
        } catch (Exception e) {
            android.util.Log.w("SettingsActivity", "openHomeSettings failed", e);
            toast("无法打开主屏幕选择：" + e.getClass().getSimpleName());
        }
    }

    /** 清除本包在系统里登记的 HOME 默认项，让 HOME 选择框能重新出现。 */
    private boolean clearHomePreferred() {
        try {
            getPackageManager().clearPackagePreferredActivities(getPackageName());
            // 验证：清掉后 resolve 不应再直接指向自己（指向 ResolverActivity / android 或返回 null）
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = getPackageManager().resolveActivity(
                    home, PackageManager.MATCH_DEFAULT_ONLY);
            boolean ok = ri == null || ri.activityInfo == null
                    || !getPackageName().equals(ri.activityInfo.packageName);
            android.util.Log.i("SettingsActivity", "clearHomePreferred=" + ok
                    + " resolve=" + (ri == null || ri.activityInfo == null
                        ? "null" : ri.activityInfo.packageName));
            return ok;
        } catch (Exception e) {
            android.util.Log.w("SettingsActivity", "clearHomePreferred failed", e);
            return false;
        }
    }

    // ---------------- 2 获取 Root 权限 ----------------

    private void refreshRoot() {
        refreshRootAsync(false);
    }

    private void requestRoot() {
        rootStatus.setText("正在请求授权（如弹出 Magisk 提示请点允许）…");
        refreshRootAsync(true);
    }

    private void refreshRootAsync(final boolean showToast) {
        new Thread(new Runnable() {
            @Override public void run() {
                // execRoot("id") 会真实拉起 su，首次会触发 Magisk 授权弹窗。
                // 主动点「获取 root 权限」时清缓存并留 20 秒给用户点允许；
                // 普通刷新走短超时，避免未授权时卡住后台线程。
                final String r;
                if (showToast) {
                    ControlUtils.resetRootCache();
                    r = ControlUtils.execRoot("id", 20000L);
                } else {
                    r = ControlUtils.execRoot("id");
                }
                final boolean ok = r != null && r.contains("uid=0");
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        rootStatus.setText(ok
                                ? "已获取 Root（uid=0）"
                                : "未获取 Root（请确认已刷 root boot 并在 Magisk 中允许）");
                        if (showToast) toast(ok ? "Root 权限可用" : "未检测到 Root 权限");
                    }
                });
            }
        }, "root-check").start();
    }

    // ---------------- 3 关于软件 ----------------

    private void showAbout() {
        String version = UpdateManager.getCurrentVersion(this);
        DeviceInfoUtils.VolteInfo vi = DeviceInfoUtils.getVolteInfo(this);
        String msg = "简易桌面 v" + version + "\n"
                + "包名：com.simple.launcher\n\n"
                + "内置后台地址：\n" + NetworkUtils.getAccessUrls(getApplicationContext()) + "\n\n"
                + "系统：Android " + Build.VERSION.RELEASE + "（API " + Build.VERSION.SDK_INT + "）\n"
                + "设备：" + Build.MANUFACTURER + " " + Build.MODEL + "\n"
                + "VoLTE：" + vi.status + "\n（" + vi.detail + "）\n\n"
                + "内置网页证书：Mozilla CA 根证书包（见第 4 项）";
        new AlertDialog.Builder(this)
                .setTitle("关于软件")
                .setMessage(msg)
                .setPositiveButton("关闭", null)
                .show();
    }

    // ---------------- 4 网页证书 ----------------

    private void refreshCert() {
        new Thread(new Runnable() {
            @Override public void run() {
                final String info = CertificateManager.getInfo(getApplicationContext());
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        String first = info.split("\n")[0] + "\n" + info.split("\n")[1]
                                + "\n" + info.split("\n")[2];
                        certStatus.setText(first.replace("\n", " · "));
                    }
                });
            }
        }, "cert-info").start();
    }

    private void showCertificate() {
        new Thread(new Runnable() {
            @Override public void run() {
                final String info = CertificateManager.getInfo(getApplicationContext());
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        new AlertDialog.Builder(SettingsActivity.this)
                                .setTitle("网页证书 · 已集成到桌面本体")
                                .setMessage(info)
                                .setPositiveButton("测试 HTTPS", new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface d, int w) {
                                        testHttps();
                                    }
                                })
                                .setNegativeButton("关闭", null)
                                .show();
                    }
                });
            }
        }, "cert-info2").start();
    }

    private void testHttps() {
        toast("正在测试 HTTPS…");
        new Thread(new Runnable() {
            @Override public void run() {
                final String result = CertificateManager.test(getApplicationContext());
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        new AlertDialog.Builder(SettingsActivity.this)
                                .setTitle("HTTPS 测试")
                                .setMessage(result)
                                .setPositiveButton("关闭", null)
                                .show();
                    }
                });
            }
        }, "cert-test").start();
    }

    // ---------------- 5 检测更新 ----------------

    private void refreshUpdateStatus() {
        if (updateStatus == null) return;
        if (UpdateManager.isBusy()) {
            updateStatus.setText(UpdateManager.getStatusMessage());
        } else {
            updateStatus.setText("当前 v" + UpdateManager.getCurrentVersion(this)
                    + " · 更新源：" + UpdateManager.getMirrorLabel(this));
        }
    }

    private void checkUpdate() {
        if (UpdateManager.isBusy()) {
            toast("更新任务进行中，请稍候");
            return;
        }
        updateStatus.setText("正在检测更新…");
        new Thread(new Runnable() {
            @Override public void run() {
                final UpdateManager.Info info = UpdateManager.check(SettingsActivity.this);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        refreshUpdateStatus();
                        if (isFinishing()) return;
                        showUpdateResult(info);
                    }
                });
            }
        }, "update-check").start();
    }

    private void showUpdateResult(final UpdateManager.Info info) {
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        if (!info.ok) {
            b.setTitle("检测更新失败").setMessage(info.error)
                    .setPositiveButton("重试", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) { checkUpdate(); }
                    })
                    .setNeutralButton("切换更新源", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) { showMirrorDialog(); }
                    })
                    .setNegativeButton("关闭", null).show();
            return;
        }
        if (info.hasUpdate) {
            StringBuilder msg = new StringBuilder();
            msg.append("当前版本：v").append(info.currentVersion).append("\n");
            msg.append("最新版本：v").append(info.latestVersion).append("\n");
            msg.append("更新来源：").append(info.source).append("\n");
            if (info.assetName != null && !info.assetName.isEmpty()) {
                msg.append("安装包：").append(info.assetName);
                if (info.assetSize > 0) {
                    msg.append(String.format("（%.1f KB）", info.assetSize / 1024.0));
                }
                msg.append("\n");
            }
            if (info.notes != null && !info.notes.isEmpty()) {
                msg.append("\n更新说明：\n").append(info.notes);
            }
            b.setTitle("发现新版本 v" + info.latestVersion)
                    .setMessage(msg.toString())
                    .setPositiveButton("下载并安装", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) { startUpdateInstall(); }
                    })
                    .setNeutralButton("切换更新源", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) { showMirrorDialog(); }
                    })
                    .setNegativeButton("关闭", null).show();
        } else {
            b.setTitle("已是最新版本")
                    .setMessage("当前版本：v" + info.currentVersion
                            + "\n最新版本：v" + info.latestVersion
                            + "\n更新来源：" + info.source)
                    .setPositiveButton("关闭", null)
                    .setNeutralButton("切换更新源", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) { showMirrorDialog(); }
                    }).show();
        }
    }

    private void showMirrorDialog() {
        final String[][] opts = UpdateManager.options();
        String[] labels = new String[opts.length];
        String cur = UpdateManager.getMirrorId(this);
        int checked = 0;
        for (int i = 0; i < opts.length; i++) {
            labels[i] = opts[i][1];
            if (opts[i][0].equals(cur)) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("更新源 / 镜像源")
                .setSingleChoiceItems(labels, checked, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dlg, int which) {
                        String id = opts[which][0];
                        if (UpdateManager.MIRROR_CUSTOM.equals(id)) {
                            dlg.dismiss();
                            showCustomMirrorDialog();
                            return;
                        }
                        UpdateManager.setMirror(SettingsActivity.this, id);
                        refreshUpdateStatus();
                        toast("已切换更新源：" + UpdateManager.getMirrorLabel(SettingsActivity.this));
                        dlg.dismiss();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showCustomMirrorDialog() {
        final EditText et = new EditText(this);
        et.setHint("https://gh-proxy.com/");
        et.setText(UpdateManager.getCustomPrefix(this));
        new AlertDialog.Builder(this)
                .setTitle("自定义镜像前缀")
                .setMessage("把完整 GitHub 地址拼在这个前缀后面，需以 http:// 或 https:// 开头")
                .setView(et)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        boolean ok = UpdateManager.setCustomPrefix(SettingsActivity.this, et.getText().toString());
                        if (!ok) {
                            toast("地址无效，需为 http:// 或 https:// 开头的地址");
                            return;
                        }
                        UpdateManager.setMirror(SettingsActivity.this, UpdateManager.MIRROR_CUSTOM);
                        refreshUpdateStatus();
                        toast("已启用自定义镜像");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void startUpdateInstall() {
        if (UpdateManager.isBusy()) {
            toast("更新任务进行中，请稍候");
            return;
        }
        updateStatus.setText("准备下载更新…");
        toast("开始下载更新，请保持设备联网");
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                UpdateManager.installBlocking(app, new UpdateManager.ProgressListener() {
                    @Override public void onProgress(String state, final int percent, final String message) {
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (updateStatus != null) {
                                    updateStatus.setText(message + (percent >= 0 ? " " + percent + "%" : ""));
                                }
                            }
                        });
                    }
                });
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        String st = UpdateManager.getState();
                        String msg = UpdateManager.getStatusMessage();
                        if ("error".equals(st)) {
                            if (!isFinishing()) {
                                new AlertDialog.Builder(SettingsActivity.this)
                                        .setTitle("更新失败").setMessage(msg)
                                        .setPositiveButton("关闭", null).show();
                            }
                        } else {
                            toast(msg);
                        }
                        refreshUpdateStatus();
                    }
                });
            }
        }, "update-install").start();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
