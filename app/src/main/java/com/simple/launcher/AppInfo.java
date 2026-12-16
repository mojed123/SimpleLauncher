package com.simple.launcher;

import android.content.Intent;
import android.graphics.drawable.Drawable;

/**
 * 一个可启动应用的简单数据模型
 */
public class AppInfo {
    public String label;
    public Drawable icon;
    public String packageName;
    public Intent launchIntent;
}
