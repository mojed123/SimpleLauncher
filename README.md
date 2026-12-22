# SimpleLauncher · 简易桌面

一个面向老设备与随身 WiFi 设备的轻量 Android 桌面启动器（Launcher），自带 Web 控制台。特别适合高通（Qualcomm）纸盒 410 系列随身 WiFi（msm8916 / Android 4.4.4）等设备使用。

**零第三方依赖**：全部用 Android 系统 API 与原生 Java 实现（含一个内置迷你 HTTP 服务器），可运行在 Android 4.4.4（API 19）及以上系统，并向上兼容到 Android 16（API 36）。

> SimpleLauncher is a lightweight Android home screen replacement with a built-in web console, designed for legacy Android 4.4+ devices and portable Wi-Fi routers, especially Qualcomm-based "paper box 410" series portable Wi-Fi devices. It has zero third-party dependencies and is licensed under the MIT License.

## 下载

编译好的 APK 可在 [Releases](https://github.com/mojed123/SimpleLauncher/releases) 页面下载（最新版 v1.14，armeabi-v7a / x86）。安装后需在系统弹出的选择框里选择「简易桌面」并点「始终」，将其设为默认主屏幕。

> v1.10 起内置「检测更新」：可在设置页或网页后台检查 GitHub 新版本，并选择直连或镜像源下载安装。
> v1.11 起设备信息新增「VoLTE 支持检测」：只读判断本机 IMS/VoLTE 支持情况，设置页「关于软件」同步显示检测依据。
> v1.12 起修复桌面图标问题：按返回键留在桌面不再退出到系统备用桌面（`l.l` / 6K.apk）；应用网格过滤其它主屏幕入口（不再出现 Launcher 图标）；图标标签锁定格宽、超长省略号收尾，不再溢出遮挡相邻标签。
> 配套的「纸盒410桌面安装器」压缩包（含 ADB、Magisk、清理脚本与一键安装）自 v1.13 的 Release 起也随附件提供：v1.14 对应 `PaperBox410-Installer-v1.15-20261222.zip`（v1.13 对应 `PaperBox410-Installer-v1.14-20261219.zip`）。
> v1.13 起 Web 控制台全面重构（仿 LEDE 布局）：左侧导航 + 顶部标题栏；首页 6 个环形资源仪表盘（信号 / CPU / 运存 / 储存 / 温度 / 电量）与胶囊子页切换；左侧导航独立出「关于本机」（设备信息 / 关于本机 / 系统信息）与「软件更新」（软件更新 / 网页证书 / 电源）两页；新增主题设置（主题色 / 深色模式 / 自定义背景图）；应用管理显示应用真实图标；短信记录支持按 1 / 3 / 7 / 15 / 30 天删除。
> v1.14 起 Web 后台布局优化：首页顶部胶囊行精简为 6 个（总览 / 快捷开关 / SIM 卡 / 网络模式 / 无线 ADB / Root 权限）；左侧导航固定「关于本机」「软件更新」两个合并页；WiFi 设置页改为两列独立排布（左：WiFi 模式 + WiFi 管理，右：开机自动连接 + USB 共享），消除卡片下方空白。

### 历史版本

早期（v1.9 之前）桌面内部 `versionName` 固定为 `1.0`、`versionCode` 固定为 `1`，当年未随构建递增，因此历史版本按**配套的「纸盒 410 桌面安装器」版本**标注并命名。以下均为测试版归档，**仅用于旧设备回退、行为对照与留档，新装请下载最新版**：

| 版本（下载） | 构建日期 | 配套安装器 | APK 大小 / MD5 | 说明 |
| --- | --- | --- | --- | --- |
| [开发原型](https://github.com/mojed123/SimpleLauncher/releases/tag/legacy-prototype-20261108) | 2026-11-08 | — | release 34,791 B / `35a95f67…`<br>debug 52,192 B / `cf4c4d1e…` | 最早的骨架原型，仅网页服务与 WiFi 基础；debug 版为调试签名，**不建议安装** |
| [安装器 v1.2 配套](https://github.com/mojed123/SimpleLauncher/releases/tag/legacy-installer-v1.2) | 2026-11-11 | v1.2 | 206,997 B / `e6a49842…` | 基础桌面（未 Root / 已 Root 两种安装模式） |
| [安装器 v1.3 配套](https://github.com/mojed123/SimpleLauncher/releases/tag/legacy-installer-v1.3) | 2026-11-20 | v1.3 | 209,494 B / `0b58ffcc…` | 钉钉 / 企微推送修复（TLS 1.2）、开机关移动数据、WiFi 已保存优先、短信远控、顶栏 2×2 适配窄屏 |
| [安装器 v1.4 配套](https://github.com/mojed123/SimpleLauncher/releases/tag/legacy-installer-v1.4) | 2026-11-21 | v1.4 | 209,648 B / `fdcb45b6…` | 同期配套构建（该版更新主要为安装器新增 vivo USB 驱动检测） |
| [安装器 v1.5–v1.7 配套](https://github.com/mojed123/SimpleLauncher/releases/tag/legacy-installer-v1.5) | 2026-11-21 | v1.5 / v1.6 / v1.7 | 210,415 B / `4b0e7050…` | WiFi 连接逻辑重构（配置先落盘 + 30 秒看门狗重连）、新网络优先去重；安装器 v1.5–v1.7 内嵌同一个 APK |
| [安装器 v1.8 配套](https://github.com/mojed123/SimpleLauncher/releases/tag/legacy-installer-v1.8) | 2026-12-10 | v1.8 | 210,668 B / `5f9e793a…` | 企业微信机器人支持粘贴完整 Webhook 地址（自动提取 key，同钉钉） |
| [v1.9](https://github.com/mojed123/SimpleLauncher/releases/tag/v1.9) | 2026-12-14 | v1.9 / v1.10 | 213,328 B / `f48eb465…` | 邮箱 SMTP 修复（开源时用源码重建；安装器 v1.9/v1.10 内嵌原构建 213,292 B / `f6380948…`，功能一致） |
| [v1.10](https://github.com/mojed123/SimpleLauncher/releases/tag/v1.10) | 2026-12-16 | v1.11 | 227,905 B / `c6d601c8…` | 检测更新 + GitHub 镜像源 |
| [v1.11](https://github.com/mojed123/SimpleLauncher/releases/tag/v1.11) | 2026-12-19 | v1.12 | 229,078 B / `ef69f81a…` | VoLTE 支持检测 |
| [v1.12](https://github.com/mojed123/SimpleLauncher/releases/tag/v1.12) | 2026-12-19 | v1.13 | 229,216 B / `acb95337…` | 修复桌面图标：屏蔽返回键退出、过滤备用桌面入口、标签不溢出 |
| [v1.13](https://github.com/mojed123/SimpleLauncher/releases/tag/v1.13) | 2026-12-19 | v1.14 | 246,119 B / `04f90137…` | Web 后台界面重构：资源仪表盘 / 子页切换 / 主题设置（主题色·深色·背景图）/ 应用真实图标 / 短信按天删除 |
| [v1.14](https://github.com/mojed123/SimpleLauncher/releases/tag/v1.14) | 2026-12-22 | v1.15 | 246,122 B / `93f05ea2…` | Web 后台布局优化：顶部胶囊行精简为 6 个，侧栏新增「关于本机」「软件更新」合并页，WiFi 设置两列排布（**当前最新**，推荐下载） |

- 历史 Release 标题带 `[历史版本]` 前缀，并已设为 `make_latest=false`，不会影响应用内「检测更新」（`/releases/latest` 仍指向最新版）。
- 旧版 `versionCode=1`，无法直接覆盖 v1.10+（`versionCode` 20/21），系统会按降级拒绝。确需回退可用 `adb install -r -d` 或 Root 下 `pm install -r -d`；卸载新版再装旧版会清空桌面配置。
- 除开发原型 debug 版外，历史 APK 与现行版本使用同一 Release 签名证书（SHA-256 `E8:20:A3:57:…:17:2F:D5`）。
- 仓库源码 2026-12-16 才开源并初始化 Git 历史，历史 Release 页面自动附带的 "Source code" 压缩包**不是**当年对应源码，仅指向开源时快照。

---

## 功能特性

### 桌面启动器

- 应用网格展示所有已安装应用（自动过滤同时声明 HOME 的备用桌面组件），点击即可打开；图标标签单行省略号收尾、不溢出相邻格
- 默认主屏幕按返回键保持不动（不退出到系统备用桌面）
- 顶部常驻显示访问地址（本机 + 局域网 IP），窄屏（240dp）自动换行适配
- 快捷按钮：设置、usb 网络、重启、关机
- 设置页提供：设为默认主屏幕、获取 Root 权限、关于软件、网页证书、检测更新（含镜像源切换）

### 内置 Web 控制台

监听 `0.0.0.0:8080`（被占用时自动顺延 8081–8099），同一局域网的任意设备都可通过浏览器访问。

| 页面 | 能力 |
| --- | --- |
| 首页（v1.13 重构） | 6 个环形资源仪表盘（信号、CPU、运存、储存剩余、温度、电量）；已联网 / 已安装应用 / IP 地址 / 网络接口状态；顶部胶囊行切换子页：总览、快捷开关、SIM 卡、网络模式、无线 ADB、Root 权限 |
| 关于本机 | 合并页：设备信息（IMEI、运营商、网络制式、VoLTE 检测、飞行模式、无障碍等）、关于本机（基带、厂商、硬件平台、内核、设备类别、VoLTE 检测依据）、系统信息（CPU / 内存 / 信号进度条、运行时长） |
| 软件更新 | 合并页：软件更新（检测更新 / 镜像源 / 下载安装）、关于本网页（网页证书更新与状态）、重启设备 / 关机设备 |
| WiFi 设置 | 热点（AP）与客户端（STA）模式切换、扫描并连接 WiFi、已保存网络、自动连接与掉线重连（看门狗）、USB 网络共享 |
| 网页投屏 | 网页实时查看屏幕、模拟点击/滑动、返回/主页/后台/电源键 |
| 应用管理 | 已安装应用网格（读取并显示应用真实图标），点击远程启动 |
| 短信与转发 | 短信记录（支持按 1 / 3 / 7 / 15 / 30 天删除）、网页发送短信、短信转发到多种渠道、本机号码隐藏、来信号码脱敏、短信命令远控 |

#### 短信转发渠道

`Bark`、`自定义 Webhook`、`钉钉机器人`、`企业微信机器人`、`邮箱 SMTP`、`短信转发`、`Server酱`、`Telegram Bot`。

- 钉钉 / 企业微信支持直接粘贴完整 Webhook 地址（自动提取 key/token）
- 邮箱支持 465/994 隐式 SSL，以及 25/587 自动 STARTTLS 升级；内置兼容老系统的 TLS 1.2 套接字工厂
- 「测试推送」会直接显示服务器返回的失败原因，方便排查

#### 开机自动化

开机后延迟执行，由 `BootTasks` 统一编排（均可单独开关，按设备能力自动跳过不支持的项）：

- 自动关闭飞行模式
- 自动 / 手动关闭移动数据（防止抢网）
- 自动切换 SIM 卡、USB 网络共享（RNDIS）
- 自动连接指定 WiFi（先写配置后连接 + 看门狗 30 秒巡检掉线重连）
- WiFi 断线回退开启热点
- 自动开启无线 ADB

### 软件更新与镜像源（v1.10 起）

- **检测更新**：比较当前 `versionName` 与 GitHub 最新 Release 的 tag（按数字段比较，`1.10 > 1.9`）
  - 优先请求 GitHub Releases API（直连 `api.github.com`，或「镜像前缀 + API 地址」）
  - API 全部失败（限流 403 / DNS 不通）时，退回直连 `releases/latest` 的 302 `Location` 解析最新 tag
- **镜像源**：可选 `自动（直连优先，失败自动换镜像）`、`仅直连 GitHub`、内置镜像 `gh-proxy.com` / `ghfile.geekertao.top`、或自定义镜像前缀
  - 检查与下载均按「选中的源 → 其它源依次兜底」尝试；镜像规则为 `镜像前缀 + 原始 GitHub 地址`
  - 网页后台「设备信息 → 软件更新」与桌面「设置 → 检测更新」共享同一份更新源配置
- **下载校验**：校验 ZIP 头、包名（`com.simple.launcher`）与 `versionName` 必须等于最新 tag，校验不过自动丢弃并换下一个源
- **安装**：有 Root 时 `su -c pm install -r` 静默安装（更新自身进程会被系统重启）；无 Root 或静默失败时通过内置 `ApkContentProvider` 只读授权调起系统安装界面
- APK 下载与安装包缓存仅保存在应用私有 `cache/update/` 目录，新版本下载前会清理旧包

### VoLTE 支持检测（v1.11 起）

- 网页「设备信息」展示一行 VoLTE 状态；「关于本机」与桌面「设置 → 关于软件」附完整检测依据
- 检测**只读**，不会修改任何属性。Android 4.4 没有公开的 VoLTE API（ImsManager 为 API 21+），综合两类线索：
  - **系统属性**：高通平台开启 IMS 语音的开关 `persist.radio.calls.on.ims`、`persist.radio.jbims`、`persist.dbg.volte_avail_ovr`、`persist.dbg.ims_volte_enable`
  - **IMS 用户态组件**：常见 IMS 包（`com.android.ims` / `com.qualcomm.ims` / `org.codeaurora.ims` / `com.mediatek.ims` 等）或 `libims.so` / `libqmi_ims.so` 等库
- 结论：
  - 属性开 + 有组件 → `支持（VoLTE 已开启）`
  - 仅属性开（没找到 IMS 组件）→ `仅 IMS 属性开启（未见 IMS 组件）`
  - 仅组件（属性未开）→ `支持（VoLTE 未开启）`
  - 都没有 → `不支持（未检测到 IMS）`
- 读取系统属性优先反射 `SystemProperties`，失败时回退解析 `/system/build.prop`（同名属性以最后一处为准）
- `/device` JSON 新增 `volte`（结论）与 `volteDetail`（属性值 + 组件有无）

### Web 后台界面与主题（v1.13 起）

- **界面布局**：仿 LEDE 风格，左侧白色导航（首页 / WiFi 设置 / 网页投屏 / 应用管理 / 短信转发 / 关于本机 / 软件更新，底部重启设备）+ 顶部标题栏 + 卡片式内容区；样式与脚本独立在 `app/src/main/assets/web/style.css`、`web/app.js`，由内置服务器注入页面
- **资源仪表盘**：信号强度（dBm，按强弱变色）、CPU（`/proc/stat` 两次采样差值）、运存（`/proc/meminfo`）、储存（总容量读 `/sys/block/mmcblk0/size` 即 eMMC 容量，剩余取 `/data` 可写分区，显示剩余百分比）、温度（`thermal_zone` 有效读数最高值，副标题附电池温度）、电量（系统电池广播）
- **首页子页切换**：内容区顶部横向胶囊行切换首页子页（总览 / 快捷开关 / SIM 卡 / 网络模式 / 无线 ADB / Root 权限），只显示所选卡片，不是滚动锚点；设备信息 / 关于本机 / 系统信息合并为侧栏「关于本机」页，网页证书 / 软件更新合并为侧栏「软件更新」页
- **主题设置**（顶栏「主题」按钮）：8 个预设主题色 + 自定义取色，全站 CSS 变量联动；深色模式；自定义背景图片（压缩至长边 ≤1920px，可调 0–90% 遮罩、毛玻璃卡片）；设置保存在浏览器 `localStorage`，并在首屏渲染前应用避免闪烁；「恢复默认主题」一键还原
- **应用真实图标**：`/app-icon?pkg=<包名>` 读取应用图标绘制为 96×96 PNG，卡片显示真实图标，读取失败自动回退首字母块
- **短信按时间段删除**：`/sms/delete?days=1|3|7|15|30` 删除早于 N×24 小时的记录（带确认提示）；仅接受这五个值
- **自适应**：按窗口宽度自动切换布局（>1100px 仪表盘 6 列；≤1100px 3 列；≤900px 单列；≤760px 侧栏变顶部导航）
- 实时指标接口 `/system/metrics` 额外提供 `cpuPct / memPct / storagePct / storageFree / tempC / batteryPct` 等字段

### 兼容性与机型适配

- `minSdk 19`（Android 4.4.4），`targetSdk 34`，兼容至 Android 16
- 32 位 ABI：`armeabi-v7a`、`x86`
- 内置 `DeviceProfile` 自动识别设备类型：高通 msm8916 纸盒系 / JZ01 / SP970 / 其它
  - 匹配到特定机型时启用对应的网络模式、SIM 切卡、WiFi 抢占处理等适配逻辑
  - 普通 Android 设备可直接作为桌面启动器使用，机型专属功能自动跳过
- 部分进阶功能需要 Root（Magisk）或系统特权权限，未授权时相关入口会提示而不会影响其它功能

---

## 权限说明

| 权限 | 用途 |
| --- | --- |
| `INTERNET`、`ACCESS_NETWORK_STATE`、`ACCESS_WIFI_STATE`、`CHANGE_WIFI_STATE`、`CHANGE_NETWORK_STATE` | 内置 Web 控制台、WiFi 开关与连接管理 |
| `READ_PHONE_STATE` | 读取 IMEI、信号强度、运营商信息 |
| `RECEIVE_SMS`、`READ_SMS`、`SEND_SMS` | 短信转发、网页发送短信、短信命令 |
| `RECEIVE_BOOT_COMPLETED` | 开机自动化任务 |
| `ACCESS_FINE_LOCATION`、`ACCESS_COARSE_LOCATION` | Android 6.0+ 扫描 WiFi 所需 |
| `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_DATA_SYNC`、`POST_NOTIFICATIONS` | 保持 Web 服务常驻运行（Android 13+ 通知权限可选） |
| `QUERY_ALL_PACKAGES` | 列出并启动已安装应用 |
| 无障碍服务（可选） | 无 Root 时自动关闭系统飞行模式 |
| Root（可选） | 网络模式、SIM 切卡、无线 ADB 等机型专属能力 |

---

## 构建

### 环境要求

- JDK 17
- Android SDK Platform 34（`compileSdk 34`）
- Gradle 8.7（仓库自带 wrapper，首次使用需联网下载）

### 步骤

```bash
# 1. 克隆仓库
git clone https://github.com/<your-name>/SimpleLauncher.git
cd SimpleLauncher

# 2. 指定 Android SDK 路径（Android Studio 打开项目会自动生成 local.properties）
#    命令行示例（Windows）：
#    echo sdk.dir=C:\\Users\\<you>\\AppData\\Local\\Android\\Sdk > local.properties
#    或 echo sdk.dir=/home/<you>/Android/Sdk > local.properties

# 3. 编译 Release（无签名配置时自动回退 debug 签名）
./gradlew assembleRelease
# Windows: gradlew.bat assembleRelease
```

产物位置：`app/build/outputs/apk/release/app-release.apk`

也可以用 Android Studio 直接 `File → Open` 本项目目录，等待 Gradle 同步后 `Build → Build APK(s)`。

### 发布签名配置

签名信息从项目根目录的 `keystore.properties` 读取（已在 `.gitignore` 中忽略，**不要提交**）。
参考 `keystore.properties.example` 创建：

```properties
storeFile=release.keystore
storePassword=your-store-password
keyAlias=your-key-alias
keyPassword=your-key-password
```

`storeFile` 相对项目根目录解析，也可写绝对路径。**没有该文件时 Release 构建使用 debug 签名**，可直接安装试跑，但不能用于正式升级分发。

### 发版约定（应用内更新依赖）

1. 修改 `app/build.gradle` 的 `versionName`（如 `1.11`）并递增 `versionCode`；
2. 打 tag `v<versionName>` 创建 GitHub Release，附件名保持 `SimpleLauncher-v<tag>.apk`（如 `SimpleLauncher-v1.11.apk`）；
3. 应用内检测更新读取最新 Release 的 `tag_name` 与该 APK 附件。若附件缺失仍会按 `releases/download/<tag>/SimpleLauncher-<tag>.apk` 拼接下载地址，因此请保持附件命名一致。

生成自己的密钥库：

```bash
keytool -genkeypair -v -keystore release.keystore -alias simplelauncher \
  -keyalg RSA -keysize 2048 -validity 10000
```

---

## 目录结构

```
SimpleLauncher/
├── app/
│   ├── build.gradle
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── assets/cacert.pem          # Mozilla CA 根证书包
│       ├── assets/web/style.css       # Web 控制台样式（主题变量 / 深色 / 响应式）
│       ├── assets/web/app.js          # Web 控制台脚本（仪表盘 / 子页 / 主题 / 短信）
│       ├── java/com/simple/launcher/
│       │   ├── MainActivity.java             # 桌面主界面
│       │   ├── SettingsActivity.java         # 桌面设置页
│       │   ├── HttpServer.java               # 内置 HTTP 服务器 + Web 控制台页面
│       │   ├── WebServerService.java         # 前台服务（常驻）
│       │   ├── BootReceiver.java             # 开机广播入口
│       │   ├── BootTasks.java                # 开机自动化编排
│       │   ├── ControlUtils.java             # Root / WiFi / 系统控制工具
│       │   ├── WifiAutoConnectManager.java   # WiFi 自动连接与看门狗
│       │   ├── UpdateManager.java            # 检测更新 / 镜像源下载 / 安装校验
│       │   ├── ApkContentProvider.java       # 更新包只读 ContentProvider（无 Root 安装用）
│       │   ├── SmsReceiver.java              # 短信接收
│       │   ├── SmsForwarder.java             # 多渠道转发 / 远程命令
│       │   ├── CertificateManager.java       # 内置 CA 与证书更新
│       │   ├── ScreenCastManager.java        # 网页投屏与触控
│       │   ├── DeviceProfile.java            # 机型识别
│       │   ├── NetworkModeManager.java       # 网络模式（机型适配）
│       │   ├── SimCardUtils.java             # SIM 切卡（机型适配）
│       │   ├── UsbTetherManager.java         # USB 网络共享
│       │   ├── AirplaneModeReceiver.java     # 飞行模式自动关闭
│       │   ├── AirplaneAccessibilityService.java
│       │   ├── DeviceInfoUtils.java          # 设备信息采集（含 VoLTE 检测）
│       │   ├── NetworkUtils.java             # 网络 / IP 工具
│       │   └── AppInfo.java
│       └── res/                              # 布局、图标、字符串
├── gradle/wrapper/
├── keystore.properties.example
├── build.gradle
├── settings.gradle
├── LICENSE
└── THIRD_PARTY_NOTICES.md
```

---

## 使用与安全说明

- **Web 控制台没有登录鉴权**，默认监听 `0.0.0.0:8080`。请仅在可信局域网内使用，**不要将端口映射到公网**，也不要部署在不受信任的网络中。
- 应用**不包含任何统计、遥测或云端上报**；配置、短信记录均只保存在本机应用私有目录（SharedPreferences）。
- 开启短信转发后，短信内容会被发送到你在配置中填写的第三方渠道（钉钉、企业微信、Telegram、SMTP 等），请自行评估这些渠道的隐私与安全风险。
- 网络模式、SIM 切卡、Root 相关能力依赖特定机型的系统接口或 Root 权限，不同设备/固件上可能不可用；使用 Root 功能产生的任何后果由使用者自行承担。
- **请仅在你拥有或已获明确授权的设备上使用短信转发、远程控制等功能，并遵守当地法律法规；严禁用于侵犯他人隐私或未经授权的监控。**
- 本项目与任何设备厂商无关，不包含、不分发任何厂商的闭源固件或应用。

### 远程启动限制

Android 10 及以上系统限制后台启动 Activity：当桌面处于前台时，Web 端点击启动应用可正常生效；若设备停留在其它应用界面，启动可能被系统拦截并返回提示（系统安全策略，非 Bug）。

### 资源占用

- 端口 8080 被占用时自动尝试 8081–8099，实际端口以顶部显示与通知为准
- 32 位包无法安装到仅支持 64 位的设备（如 Pixel 7 及之后机型）；如有需要可在 `app/build.gradle` 的 `abiFilters` 中增加 `arm64-v8a` 重新编译

## 安装与设为默认桌面

1. 将 APK 安装到设备；
2. 打开「设置 → 应用 → 默认应用 → 主屏幕应用」选择「简易桌面」，或在按 HOME 键后弹出的选择框中选择「简易桌面」→「始终」；
3. 桌面顶部会显示访问地址，例如 `本机访问: http://127.0.0.1:8080 | 192.168.1.5:8080`，用浏览器打开即可进入 Web 控制台。

> 首次运行 Android 13+ 设备会请求通知权限，允许与否都不影响功能（仅影响状态栏常驻通知显示）。

## 第三方组件

- `app/src/main/assets/cacert.pem`：Mozilla CA 根证书包（经 [curl.se caextract](https://curl.se/docs/caextract.html) 导出），按 MPL-2.0 许可分发，详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

## 参与贡献

欢迎提交 Issue 和 Pull Request。提交前请确认：

1. 不包含任何密钥、签名文件、个人配置或真实设备隐私数据；
2. 只改动与问题相关的范围，并说明是否经过真机验证；
3. 新功能不引入第三方依赖。

## 开源许可

本项目基于 [MIT License](LICENSE) 开源。
