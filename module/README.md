# module/ — 接入模块源码副本（com.swp.bridge）

「幕启·自定义超级壁纸」接入层当前**并入「幕启 MuQi」LSPosed 模块工程**中一起构建，本目录是从主工程抽取的相关源码与配置副本，便于单独查阅；这里没有独立的 Gradle 工程，不能在本仓库内直接编译。

## 文件

| 文件 | 说明 |
|---|---|
| `src/com/swp/bridge/BridgeModule.java` | libxposed 模块入口（`META-INF/xposed/java_init.list` 中加载 `com.swp.bridge.BridgeModule`） |
| `src/com/swp/bridge/BridgeEntry.java` | 宿主进程 hook：向超级壁纸列表注入容器条目、状态/解锁/AOD 联动等 |
| `src/com/swp/bridge/Xp.java` | 反射 hook 辅助 |
| `src/com/swp/bridge/StudioActivity.java` | 内嵌 WebView 样式工坊宿主，提供 JS 桥（`StarfallStudio`：待导入 `.tendies` 分块读取、HEIC 原生解码、导出保存等） |
| `src/com/qtanim/module/ui/SuperWallpaperPage.kt` | 模块 App 内「超级壁纸」页面（样式库管理、导入/选择/删除、运动速度等）。依赖主工程的 `SliderPref` 与 Miuix 主题组件 |
| `xposed/java_init.list` / `module.prop` / `scope.list` | libxposed 入口清单、API 版本与作用域清单 |

## 在主工程中的接入要点

- 依赖：`io.github.libxposed:api:102.0.0`（compileOnly）、AndroidX / Jetpack Compose、Miuix（页面 UI）。
- 样式工坊页面放到 `app/src/main/assets/studio/style_studio.html`（即本仓库 `studio/style_studio.html`）。
- `AndroidManifest.xml` 增加 `com.swp.bridge.StudioActivity`（`exported=false`，`configChanges` 防旋转重建）以及 `com.swp.starfall.scene` / `com.swp.starfall.scene.styles` 的 `<queries>`（或 `QUERY_ALL_PACKAGES`）。
- ProGuard：`-keep class com.swp.bridge.** { *; }`（类名/成员名不混淆，按字符串反射宿主类）。
- 容器侧对应 `StyleProvider`（authority `com.swp.starfall.scene.styles`，导出）与播放器 dex，见 `scene/player/`。
