# 幕启 · 自定义超级壁纸（MuQi SuperWallpaper）

在**不刷 Magisk / KernelSU、不改系统分区**的前提下，用 **LSPosed 模块 + 独立渲染容器 APK** 接入小米 HyperOS 官方「超级壁纸」流程，把 iOS 的 `.tendies` 交互壁纸（PosterBoard / Core Animation 包）变成自制超级壁纸：锁屏 → 解锁 → 桌面 → 息屏过渡、陀螺仪视差、循环动画、运动速度可调。

> 本仓库是「幕启」项目的**自定义超级壁纸**部分：样式工坊、容器播放器源码、场景转换工具、容器打包脚本以及接入模块的源码副本。飞入动画 / 上滑解锁等其余部分不在本仓库。

## 组成

| 路径 | 说明 |
|---|---|
| `studio/style_studio.html` | 样式工坊：单文件 Web 应用，浏览器直接打开。导入 `.tendies` 包 → 解析图层/状态/循环 → 锁屏·解锁·息屏三态预览 → 导出样式包 zip；在模块 App 内通过 `StudioActivity` 的 WebView 加载，支持原生 HEIC 解码通道 |
| `scene/player/` | 容器播放器 Java 源码：`StarfallPlayer`（状态机、弹簧过渡、循环、传感器视差、帧调度）、`StarfallRenderer`（EGL + GLES2）、`SceneModel`、`StyleStore`、`StyleProvider`（样式库 ContentProvider）、`SceneSource`，以及编译用 `stub/FilamentPlayer.java` 和 `build.sh` |
| `tools/` | `build_ios_scene.py`（`.tendies` → `scene.json + img/`）、`make_style_pack.py`（场景目录 → 样式包 zip）、`make_style_from_tendies.sh`（一键转换）、`build_scene_apk.sh`（容器 APK 打包） |
| `module/` | 接入模块源码副本（`com.swp.bridge.*` 与超级壁纸页面），当前并入「幕启 MuQi」LSPosed 模块内构建，详见 [`module/README.md`](module/README.md) |
| `branding/` | 容器图标（`build_scene_apk.sh` 会用它替换容器图标） |

## 工作原理

1. **样式工坊**把 `.tendies` 解析为统一样式格式：`manifest.json` + `scene.json` + `img/*`（三态 `Locked / Unlock / Sleep` 的图层位置、透明度、旋转、循环动画、视差系数、粒子等；字段定义见 `scene/player/src/.../SceneModel.java`）。
2. **模块**是 LSPosed 模块，向系统「超级壁纸」列表注入「幕启·自定义超级壁纸容器」条目，并在 App 内提供样式库管理（导入/选择/删除样式包、运动速度等）。
3. **容器**是独立 APK（`com.swp.starfall.scene`）：运行时从 `StyleProvider` 读取样式，`StarfallPlayer` 替换宿主的 `FilamentPlayer` 接收系统状态消息，用 GLES2 渲染 `scene.json`。

## 构建

### 1. 样式工坊

直接用浏览器打开 `studio/style_studio.html`（`file://` 即可，无需服务器）。

### 2. 样式转换 / 导出（可选）

需要 Python 3 与 Pillow：

```bash
# 场景目录（scene.json + img/ + preview.jpg）→ 样式包 zip
python3 tools/make_style_pack.py <scene_dir> <id> <名称> [描述] --out out.zip
# 一键：.tendies → 样式包 zip
bash tools/make_style_from_tendies.sh <input.tendies> <style_id> <名称> [描述] [out.zip]
```

### 3. 编译播放器

需要 JDK（javac）、Android SDK build-tools 的 `d8` 与 `android.jar`（可用环境变量 `JAVAC` / `D8` / `ANDROID_JAR` 覆盖）：

```bash
bash scene/player/build.sh
# → scene/player/build/dex/classes.dex
```

### 4. 打包容器 APK

`tools/build_scene_apk.sh` 在**小米官方「地球超级壁纸」容器的 apktool 反编译工程**上替换内置场景、播放器 dex 与图标后重新打包、签名：

```bash
BASE_PROJ=<官方容器 apktool 工程目录> \
KEYSTORE=<你的keystore> KS_PASS=<密码> KS_ALIAS=<别名> \
bash tools/build_scene_apk.sh <scene_dir> <应用名> <versionName> <out.apk> [scene_key] [versionCode] [内置样式名]
```

- `BASE_PROJ` 必填，且**不随本仓库分发**：该工程含小米版权资源与原生库，请从自己设备上的官方包自行反编译获得。
- 其他依赖：`apktool.jar`、`uber-apk-signer.jar`、`android.jar`、`zipalign`（默认路径 `/opt/...`，均可用环境变量覆盖，见脚本头部注释）。
- 未提供 keystore 时，设置 `KS_PASS` 后脚本会用 `keytool` 自动生成一个。

### 5. 接入模块

见 [`module/README.md`](module/README.md)。模块当前随「幕启 MuQi」LSPosed 模块工程一起构建，本仓库提供对应源码副本与 Xposed 配置清单。

## 声明

- 本仓库不包含任何第三方壁纸素材（`.tendies`、示例场景图片等）；导入的壁纸素材版权归原作者。
- 官方容器基础工程、官方 APK 中的资源与原生库版权归小米所有，不在本仓库中；基于其打包的容器 APK 仅供个人学习研究使用，请勿再分发。
- 本项目与小米、苹果无关联；iOS / OriginOS 等仅作视觉参考。

## License

[AGPL-3.0](LICENSE)
