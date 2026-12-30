# Hyper幕启

> 小米 HyperOS 桌面 / 锁屏美化 LSPosed 模块：iOS 26 风格桌面飞入动画、图标文字调节、iOS 式上滑解锁与自定义超级壁纸。

Hyper幕启是一款基于 **LSPosed / Xposed** 的小米 HyperOS 美化模块，包含四个核心能力：

1. **iOS 26 飞入动画**：解锁桌面时图标错峰飞入，带横向错峰、回弹等可调参数。
2. **图标文字调节**：桌面图标名称（含文件夹名、小部件标题）的粗细、大小、与图标距离可调。
3. **iOS 式上滑解锁**：锁屏上滑时，上层内容（时钟 / 通知）跟手整体划走，小白条联动，卡片底边左右两角呈现 iOS 式弧形圆角。
4. **自定义超级壁纸（样式工坊）**：内置 WebView 样式工坊，可导入 iOS `.tendies` 交互壁纸；通过 Bridge 模块联动外部渲染容器（`com.swp.starfall.scene`），支持锁屏 / 息屏 / 解锁过渡与 120fps 播放。

---

## 功能

### iOS 26 飞入动画

解锁进入桌面时，图标以中间图标为中心，按错峰节奏从下方带回弹地飞入。

- 总开关
- 错峰强度：纵向错峰节奏（0–200，100 为默认）
- 横向错峰：左右方向错峰强度（0–200，100 为默认）
- 回弹幅度：飞入过冲后的回弹力度（0–300，100 为默认）
- 图标动画速度：50–300（100 为默认）
- 调整后重启系统桌面生效

### 图标文字调节

调节桌面图标名称（含文件夹名、小部件标题）文字的外观。

- 总开关（关闭后恢复系统默认）
- 文字粗细：100–900 滑杆；桌面仅内置「常规」「加粗」两档字重（≤400 显示常规，>400 统一按加粗显示，500–900 效果相同）
- 文字大小：相对系统默认字号的百分比（50%–200%，100% 为系统默认）
- 文字与图标距离：50 最贴近图标，800 离图标最远（100 为系统默认）
- 调整后重启系统桌面生效

### iOS 式上滑解锁

锁屏上滑解锁的 iOS 样式分层滑动：上层内容（时钟 / 通知）随手指整体划走，小白条跟手，卡片底边左右两角呈弧形圆角；支持松手回弹与上抛解锁。

- 总开关
- 卡片底边圆角：8–48dp（28 为默认）
- 背景明暗度：0–100（30 为默认）
- 解锁触发阈值：20–100（50 为默认）
- 上抛解锁速度：500–3000（1200 为默认）
- 自动上滑速度：1–20（10 为默认）
- 小白条宽度：40–300（130 为默认）
- 小白条透明度：0–100（90 为默认）
- 内容划出距离：50%–100%（100 为默认）
- 调整后重启系统界面生效
- 仅底部中央小白条区域接管触摸，屏幕其它区域（通知、快捷应用、时钟卡片）不受影响
- 崩溃守护：SystemUI 短时间内连续崩溃时模块主动停用自身，避免卡在崩溃循环导致无法解锁

### 自定义超级壁纸（样式工坊）

内置 WebView 样式工坊，可导入 iOS `.tendies` / `.tendiex` 交互壁纸（PosterBoard / Core Animation 包），通过 `com.swp.bridge` 模块联动外部渲染容器（`com.swp.starfall.scene`），把 iOS 交互壁纸变成自制超级壁纸：

- **样式工坊**（`assets/studio/style_studio.html`）：单文件 Web 应用；导入 `.tendies` / 合集包 → 解析图层、状态与循环 → 锁屏·解锁·息屏三态预览 → 导出样式包 zip；支持原生 HEIC 解码通道
- **样式库管理**（App「自定义超级壁纸」页）：样式切换（锁屏 / 解锁 / 息屏自动热重载，无需重启手机）、删除、导入样式包 / 素材、现场创作新样式；运动速度与「息屏直达 · 动画延迟微调」
- **渲染容器**（`com.swp.starfall.scene`，独立组件，不在本仓库内）：三态过渡、陀螺仪视差、循环动画、粒子；锁屏亮屏与过渡期间按 120fps 调度，静止 / 息屏自动休眠，传感器仅在解锁态且样式带视差时注册
- 未安装容器时，该页面仅提示不可用，不影响模块其余功能

### 模块 App 其余功能

- **主题设置**：深浅色模式（跟随系统 / 固定）、悬浮底栏（类 Apple 风格）、液态玻璃（真实折射 + 色散）、界面背景模糊、二级页面转场（MIUI 侧滑）、流光效果范围与关于页背景
- **日志与诊断**：收集日志开关；一键生成并分享桌面日志与超级壁纸桥接日志，用于排查崩溃 / 异常
- **作用域重启**：在 App 内按作用域（系统桌面 / 系统界面 / 超级壁纸 / 息屏显示 / 主题管理 / 超级壁纸场景）单独重启，改动立即生效，无需重启手机

---

## 环境要求

| 项 | 要求 |
|---|---|
| 系统 | 小米 HyperOS（Android 13+，minSdk 33） |
| 框架 | LSPosed / Xposed（libxposed） |
| Root | Magisk / KernelSU |
| 作用域 | `com.android.systemui`（上滑解锁）、`com.miui.home`（桌面动画 / 图标文字）、`com.android.thememanager` / `com.miui.miwallpaper` / `com.miui.aod` / `com.swp.starfall.scene` / `android`（自定义超级壁纸） |

> 不同 HyperOS 版本的锁屏实现差异较大，仅针对原生小米 HyperOS 适配，魔改 ROM / 国际版不保证可用。

## 安装

1. 安装 Hyper幕启 APK。
2. 在 LSPosed 中启用本模块，勾选作用域：**系统界面**（`com.android.systemui`）与**系统桌面**（`com.miui.home`）；使用自定义超级壁纸时再勾选其余作用域（`com.android.thememanager`、`com.miui.miwallpaper`、`com.miui.aod`、`com.swp.starfall.scene`、`android`），并安装渲染容器 APK。
3. 重启系统界面 / 桌面（或重启手机）。
4. 打开 Hyper幕启 App，在「动画」页开启并调参。

---

## 项目结构

| 路径 | 说明 |
|---|---|
| `app/src/main/java/com/qtanim/module/` | 模块 App：`MainActivity.kt`（主页 / 关于 / 日志）、`AnimSettingsPages.kt`（飞入动画 / 图标文字 / 上滑解锁设置页）、`ui/ThemeSettingsPage.kt`（主题设置）、`ui/SuperWallpaperPage.kt`（超级壁纸页）、`ui/` 下底栏 / 液态玻璃 / 模糊等 UI 组件 |
| `app/src/main/java/com/qtanim/module/Main.java`、`BridgeReceiver.java`、`ModuleStatusProvider.java` | 桌面进程入口与 App / 桌面进程之间的设置同步通道（广播桥 + ContentProvider） |
| `app/src/main/java/com/qtanim/systemui/` | 锁屏上滑解锁 Hook：`SystemUIHooks`、`UnlockController`、`UnlockHandleView`（小白条手势区）、`DimOverlayView`（圆角压暗层）、`SystemUIConfig`、`CrashGuard`（崩溃守护）等 |
| `app/src/main/java/com/swp/bridge/` | 自定义超级壁纸接入层：`BridgeModule`（libxposed 入口）、`BridgeEntry`（宿主进程 Hook）、`StudioActivity`（内嵌 WebView 样式工坊宿主与 JS 桥）、`Xp` |
| `app/src/main/assets/studio/style_studio.html` | 样式工坊页面（单文件 Web 应用） |
| `app/src/main/jniLibs/arm64-v8a/libhyperbounce_hook.so` | 飞入动画核心（预编译 native 库，闭源）：inline hook 桌面 Flutter AOT 库 `libapp.so` 的弹簧函数，实现错峰飞入与过冲回弹 |
| `app/src/main/resources/META-INF/xposed/` | libxposed 清单：`java_init.list`、`native_init.list`、`module.prop`、`scope.list` |
| `app/build.gradle.kts` | 应用配置（versionCode 238 / versionName 2.3.1） |

---

## 构建

要求 **JDK 17+**。

```bash
# 1. 配置 SDK 路径
cp local.properties.example local.properties
# 编辑 local.properties，把 sdk.dir 改成你的 Android SDK 路径

# 2. 编译 debug APK
./gradlew assembleDebug --console=plain
```

产物：`app/build/outputs/apk/debug/app-debug.apk`

> 构建脚本 `build.sh` 提供 Linux / macOS 一键编译。

---

## 开源说明

本项目采用**部分开源**策略：

| 部分 | 许可证 | 说明 |
|---|---|---|
| 上滑解锁 + 界面 + 自定义超级壁纸接入（Java / Kotlin） | **AGPL-3.0** | 源码开放 |
| 飞入动画核心（`libhyperbounce_hook.so`） | 闭源 | 仅提供编译后二进制，源码不公开 |

> 飞入动画核心以预编译 native 库（`.so`）形式随仓库分发，其源码不包含在本仓库中，且未授权使用。
> 自定义超级壁纸的渲染容器（`com.swp.starfall.scene`）为独立组件，不在本仓库内。

---

## 致谢

特别致谢以下项目与社区（排名不分先后）：

- [Miuix](https://github.com/YuKongA/miuix)（Apache-2.0）—— UI 组件库
- [libxposed](https://github.com/libxposed/api)（Apache-2.0）—— Hook 框架 API
- [Jetpack Compose / AndroidX](https://github.com/androidx/androidx)（Apache-2.0）
- [Kotlin](https://github.com/JetBrains/kotlin)（Apache-2.0）
- [Material Icons](https://github.com/google/material-design-icons)（Apache-2.0）

详情见 [CREDITS.md](./CREDITS.md)。

---

## License

- 上滑解锁与界面部分：**[AGPL-3.0](LICENSE)**。
- 飞入动画核心（native 库）：闭源，未授权使用。
