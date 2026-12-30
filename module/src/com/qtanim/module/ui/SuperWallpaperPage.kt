package com.qtanim.module.ui

import com.qtanim.module.SliderPref
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * 自定义超级壁纸（原 SwpBridge 模块管理页）—— Miuix / Compose 重写版。
 *
 * 旧版是 997 行 Java 手工拼 LinearLayout 的界面（固定浅 / 深两套颜色、原生 SeekBar、
 * 原生 AlertDialog），与 App 其余页面的 Miuix 风格割裂。这里只保留它的数据层逻辑：
 * 通过场景容器（com.swp.starfall.scene）的 StyleProvider 查询 / 切换 / 删除 / 导入样式、
 * 读写运动速度；界面全部改用 Miuix 组件（SubPageScaffold、SmallTitle、GlassCard、
 * ArrowPreference、SliderPreference、Button/TextButton、WindowDialog、
 * CircularProgressIndicator）并与 App 其余二级页共用同一套 MIUI 侧滑转场。
 * 桥接日志的抓取 / 导出已并入「关于 → 日志与诊断」页（见 MainActivity.captureSwpLog）。
 */

private const val SWP_PROVIDER = "content://com.swp.starfall.scene.styles"
private const val SWP_PROVIDER_AUTH = "com.swp.starfall.scene.styles"
private const val SWP_PKG = "com.swp.starfall.scene"
private const val SWP_TAG = "StarfallUI"

internal data class SwpStyle(
    val id: String,
    val name: String,
    val desc: String,
    val builtin: Boolean,
    val selected: Boolean,
    val preview: ImageBitmap?,
)

internal data class SwpSnapshot(
    val styles: List<SwpStyle>,
    val speed: Float,
    val speedSupported: Boolean,
    val containerVersion: String,
    val selectedName: String?,
)

internal object SwpRepository {
    private val providerUri: Uri get() = Uri.parse(SWP_PROVIDER)

    fun containerVersion(ctx: Context): String = try {
        val pi = ctx.packageManager.getPackageInfo(SWP_PKG, 0)
        "${pi.versionName} (${pi.longVersionCode})"
    } catch (_: Throwable) {
        "未安装"
    }

    /**
     * 样式库加载失败时的现场诊断：容器应用/组件的启用状态、Provider 是否声明、
     * resolveContentProvider 能否解析、QUERY_ALL_PACKAGES 是否已授予。
     * 用于区分「包可见性被系统过滤」与「容器侧 Provider 没注册/被停用」。
     */
    fun diagnose(ctx: Context): String {
        val pm = ctx.packageManager
        val sb = StringBuilder()
        try {
            val flags = android.content.pm.PackageManager.GET_PROVIDERS or
                    android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS
            val pi = pm.getPackageInfo(SWP_PKG, flags)
            sb.append("应用启用状态：").append(when (pm.getApplicationEnabledSetting(SWP_PKG)) {
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> "已启用"
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> "已停用"
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> "用户停用"
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> "禁用至使用"
                else -> "默认"
            })
            val p = pi.providers?.firstOrNull { it.authority == SWP_PROVIDER_AUTH }
            sb.append("\n声明样式服务：").append(
                if (p == null) "未找到" else "exported=${p.exported}, enabled=${p.isEnabled}"
            )
        } catch (t: Throwable) {
            sb.append("读容器信息失败：").append(t.message ?: t.javaClass.simpleName)
        }
        try {
            val rp = pm.resolveContentProvider(SWP_PROVIDER_AUTH, 0)
            sb.append("\n解析 Provider：").append(
                if (rp == null) "null（未注册或被过滤）" else "${rp.packageName}/${rp.name}"
            )
        } catch (t: Throwable) {
            sb.append("\n解析 Provider 异常：").append(t.message ?: t.javaClass.simpleName)
        }
        val granted = try {
            pm.checkPermission(android.Manifest.permission.QUERY_ALL_PACKAGES, ctx.packageName) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
        sb.append("\n包可见性权限：").append(if (granted) "已授予" else "未授予")
        return sb.toString()
    }

    /**
     * 以 root 身份运行系统 `content query` 探测容器样式服务：
     * 成功 → Provider 本身存在、只是 MuQi 进程被包可见性过滤；
     * Unknown authority → 设备上安装的容器确实没有注册样式服务（需要重装新版容器）。
     */
    fun probeViaRoot(): String {
        val out = runRoot("content query --uri $SWP_PROVIDER 2>&1 | head -c 400")
        val rows = out.lines().count { it.trim().startsWith("Row:") }
        return when {
            rows > 0 -> "成功（读到 $rows 个样式，Provider 存在；仅 MuQi 直连被系统过滤）"
            out.contains("Unknown authority", ignoreCase = true) -> "失败：Unknown authority（设备上的容器未注册样式服务，需重装新版容器）"
            out.isBlank() -> "无输出（可能未授予 Root 权限）"
            else -> "失败：" + out.trim().replace("\n", " ").take(100)
        }
    }

    /** 读取样式列表、预览图与当前速度；容器未安装 / 版本过旧时抛出带说明的异常。 */
    fun load(ctx: Context): SwpSnapshot {
        val cr = ctx.contentResolver
        val uri = providerUri
        val ver = containerVersion(ctx)
        val ping = cr.call(uri, "ping", null, null)
        if (ping == null || !ping.getBoolean("ok", false)) {
            throw IllegalStateException("场景包没有提供样式服务（当前容器：$ver，需要 ALPHA-4.0 及以上）")
        }
        val items = ArrayList<SwpStyle>()
        cr.query(uri, null, null, null, null)?.use { c ->
            val iId = c.getColumnIndex("id")
            val iName = c.getColumnIndex("name")
            val iDesc = c.getColumnIndex("desc")
            val iBuiltin = c.getColumnIndex("builtin")
            val iSel = c.getColumnIndex("selected")
            while (c.moveToNext()) {
                val id = c.getString(iId)
                val name = c.getString(iName)
                val desc = if (iDesc >= 0) c.getString(iDesc) ?: "" else ""
                val builtin = c.getInt(iBuiltin) != 0
                val selected = c.getInt(iSel) != 0
                var preview: ImageBitmap? = null
                try {
                    cr.openInputStream(Uri.parse("$SWP_PROVIDER/preview/$id"))?.use { input ->
                        preview = BitmapFactory.decodeStream(input)?.asImageBitmap()
                    }
                } catch (_: Throwable) {
                }
                items += SwpStyle(id, name, desc, builtin, selected, preview)
            }
        }
        var speed = 1f
        var speedOk = false
        try {
            val b = cr.call(uri, "get_speed", null, null)
            if (b != null && b.getBoolean("ok", false)) {
                speed = b.getFloat("speed", 1f)
                speedOk = true
            }
        } catch (_: Throwable) {
        }
        Log.i(SWP_TAG, "styles loaded: ${items.size} container=$ver speed=$speed ok=$speedOk")
        return SwpSnapshot(
            styles = items,
            speed = speed,
            speedSupported = speedOk,
            containerVersion = ver,
            selectedName = items.firstOrNull { it.selected }?.name,
        )
    }

    fun select(ctx: Context, id: String): Pair<Boolean, String> = try {
        val res = ctx.contentResolver.call(providerUri, "select", id, null)
        val ok = res != null && res.getBoolean("ok", false)
        if (ok) true to "" else false to (res?.getString("error") ?: "无响应")
    } catch (t: Throwable) {
        false to "请确认已安装场景包（$t）"
    }

    /** @return Triple(是否成功, 是否自动切回内置样式, 错误信息) */
    fun delete(ctx: Context, id: String): Triple<Boolean, Boolean, String> = try {
        val res = ctx.contentResolver.call(providerUri, "delete", id, null)
        val ok = res != null && res.getBoolean("ok", false)
        val switched = res != null && res.getBoolean("switched", false)
        val err = if (ok) "" else (res?.getString("error") ?: "无响应")
        Triple(ok, switched, err)
    } catch (t: Throwable) {
        Triple(false, false, t.toString())
    }

    fun setSpeed(ctx: Context, value: Float): Pair<Boolean, String> = try {
        val res = ctx.contentResolver.call(providerUri, "set_speed", value.toString(), null)
        val ok = res != null && res.getBoolean("ok", false)
        if (ok) true to "" else false to (res?.getString("error") ?: "场景包无响应")
    } catch (t: Throwable) {
        false to t.toString()
    }

    /** 判断选中的文件是否是 iOS .tendies / .tendiex 素材（应转交内嵌样式工坊解析，而不是当作样式包导入）。 */
    fun looksLikeTendies(ctx: Context, uri: Uri): Boolean {
        val displayName = try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Throwable) {
            null
        }
        val byExt = displayName != null &&
            (displayName.endsWith(".tendies", true) || displayName.endsWith(".tendiex", true))
        var zin: ZipInputStream? = null
        var hasScene = false
        var hasTendies = false
        try {
            val input = ctx.contentResolver.openInputStream(uri)
            if (input != null) {
                zin = ZipInputStream(input.buffered())
                var guard = 0
                while (guard++ < 4000) {
                    val e = zin.nextEntry ?: break
                    val n = e.name
                    if (n.endsWith("scene.json")) {
                        hasScene = true
                        break
                    }
                    // 合集包（例如 ios.zip 内含 iPhone15Pro.tendies 等）也算 .tendies 素材
                    if (n.endsWith("Wallpaper.plist") || n.endsWith(".caml") ||
                        n.endsWith(".tendies", true) || n.endsWith(".tendiex", true) ||
                        n.contains(".wallpaper/") || n.contains("posterkit") ||
                        n.contains("PRBPosterExtensionDataStore") || n.contains("MercuryPoster")
                    ) hasTendies = true
                }
            }
        } catch (_: Throwable) {
        } finally {
            try {
                zin?.close()
            } catch (_: Throwable) {
            }
        }
        if (hasScene) return false
        // 加密的 .tendiex 里 ZipInputStream 可能读不到条目名，按扩展名兜底
        return hasTendies || byExt
    }

    fun importZip(ctx: Context, uri: Uri): Pair<Boolean, String> {
        return try {
            val cr = ctx.contentResolver
            val input: InputStream = cr.openInputStream(uri) ?: return false to "无法读取文件"
            val out: OutputStream = cr.openOutputStream(Uri.parse("$SWP_PROVIDER/import"), "w")
                ?: run {
                    input.close()
                    return false to "场景包未响应"
                }
            input.use { ins ->
                out.use { os ->
                    val buf = ByteArray(32768)
                    var total = 0L
                    while (true) {
                        val r = ins.read(buf)
                        if (r <= 0) break
                        total += r
                        if (total > 120L * 1024 * 1024) throw IllegalStateException("文件过大（>120MB）")
                        os.write(buf, 0, r)
                    }
                }
            }
            val res = cr.call(providerUri, "import_commit", null, null)
            if (res != null && res.getBoolean("ok", false)) {
                val name = res.getString("name", res.getString("id", ""))
                true to "已导入样式「$name」，点「使用」即可切换"
            } else {
                false to ("导入失败：" + (res?.getString("error") ?: "无响应"))
            }
        } catch (t: Throwable) {
            Log.w(SWP_TAG, "import failed: $t", t)
            false to "导入失败：${t.message}"
        }
    }

    // ---------------- 调试日志（供「日志与诊断」页调用） ----------------

    fun captureLog(): String {
        val out = runRoot(
            "logcat -d -v threadtime | grep -E \"SWP-BRIDGE|StarfallPlayer|StarfallStyle|StarfallUI|" +
                "WallpaperManagerService|SuperWallpaper\\.12\\.5|MiWallpaper-\""
        )
        return if (out.trim().isEmpty()) "(empty)\n" else out
    }

    /** 把日志写到 下载/swp-bridge.log，返回可分享的 Uri（失败返回 null）。 */
    fun publishLog(ctx: Context, text: String): Uri? {
        val f = File(ctx.cacheDir, "swp-bridge.log")
        try {
            f.writeText(text, StandardCharsets.UTF_8)
        } catch (_: Throwable) {
        }
        var uri: Uri? = null
        try {
            val cr = ctx.contentResolver
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "swp-bridge.log")
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val inserted = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
            if (inserted != null) {
                cr.openOutputStream(inserted)?.use { os ->
                    f.inputStream().use { ins -> ins.copyTo(os, 65536) }
                }
                v.clear()
                v.put(MediaStore.MediaColumns.IS_PENDING, 0)
                cr.update(inserted, v, null, null)
                uri = inserted
            }
        } catch (_: Throwable) {
            uri = null
        }
        if (uri == null) {
            try {
                runRoot("cp '${f.absolutePath}' /sdcard/Download/swp-bridge.log && chmod 644 /sdcard/Download/swp-bridge.log")
                uri = Uri.fromFile(File("/sdcard/Download/swp-bridge.log"))
            } catch (_: Throwable) {
            }
        }
        return uri
    }

    fun shareLog(ctx: Context, uri: Uri) {
        try {
            val i = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(Intent.createChooser(i, "发送 swp-bridge.log"))
        } catch (_: Throwable) {
            Toast.makeText(ctx, "请到 文件管理 → 下载 取 swp-bridge.log", Toast.LENGTH_LONG).show()
        }
    }

    private fun runRoot(cmd: String): String {
        return try {
            val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
            val bo = ByteArrayOutputStream()
            p.inputStream.use { ins ->
                val buf = ByteArray(8192)
                while (true) {
                    val r = ins.read(buf)
                    if (r <= 0) break
                    bo.write(buf, 0, r)
                }
            }
            if (!p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) p.destroy()
            String(bo.toByteArray(), StandardCharsets.UTF_8)
        } catch (t: Throwable) {
            "ERROR: $t"
        }
    }
}

@Composable
internal fun SuperWallpaperPage(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var snapshot by remember { mutableStateOf<SwpSnapshot?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var busyImport by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<SwpStyle?>(null) }
    var speed by remember { mutableFloatStateOf(1f) }
    var speedEnabled by remember { mutableStateOf(false) }

    fun refresh() {
        refreshKey++
    }

    fun toast(msg: String, long: Boolean = false) {
        Toast.makeText(ctx, msg, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    // 首次进入与每次操作后重新读取样式库（IO 线程，主线程只收快照）
    LaunchedEffect(refreshKey) {
        loading = true
        error = null
        try {
            val s = withContext(Dispatchers.IO) { SwpRepository.load(ctx) }
            snapshot = s
            speed = s.speed.coerceIn(0.4f, 2.4f)
            speedEnabled = s.speedSupported
        } catch (t: Throwable) {
            snapshot = null
            error = t.message ?: t.toString()
            speedEnabled = false
            Log.w(SWP_TAG, "loadStyles failed", t)
        } finally {
            loading = false
        }
    }

    fun commitSpeed(v: Float) {
        val rounded = (Math.round(v * 10f) / 10f).coerceIn(0.4f, 2.4f)
        speed = rounded
        scope.launch {
            val (ok, err) = withContext(Dispatchers.IO) { SwpRepository.setSpeed(ctx, rounded) }
            if (!ok) toast("设置速度失败：$err")
        }
    }

    val studioLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // 从工坊返回后可能已经保存并切换了新样式，刷新列表
        refresh()
    }

    // 把模块当前实际使用的深浅色与流光模式传给工坊页，让 WebView 与 App 页面观感一致
    val studioDark = MiuixTheme.colorScheme.onBackground.luminance() > 0.5f
    val studioGlow = LocalGlowMode.current == 0
    fun openStudio(tendiesUri: Uri?) {
        try {
            val dark = studioDark
            val glow = studioGlow
            val it = Intent(ctx, com.swp.bridge.StudioActivity::class.java)
            it.putExtra(com.swp.bridge.StudioActivity.EXTRA_DARK, dark)
            it.putExtra(com.swp.bridge.StudioActivity.EXTRA_GLOW, glow)
            if (tendiesUri != null) {
                it.putExtra(com.swp.bridge.StudioActivity.EXTRA_TENDIES_URI, tendiesUri.toString())
            }
            studioLauncher.launch(it)
        } catch (t: Throwable) {
            toast("无法打开创作页面：$t", long = true)
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || busyImport) return@rememberLauncherForActivityResult
        busyImport = true
        scope.launch {
            try {
                val isTendies = withContext(Dispatchers.IO) { SwpRepository.looksLikeTendies(ctx, uri) }
                if (isTendies) {
                    toast("这是 iOS .tendies / .tendiex 素材，已切到创作页面导入")
                    openStudio(uri)
                } else {
                    val (ok, msg) = withContext(Dispatchers.IO) { SwpRepository.importZip(ctx, uri) }
                    toast(msg, long = !ok)
                    if (ok) refresh()
                }
            } catch (t: Throwable) {
                toast("导入失败：$t", long = true)
            } finally {
                busyImport = false
            }
        }
    }

    SubPageScaffold(title = "自定义超级壁纸", onBack = onBack) { paddingValues, scrollModifier ->
        LazyColumn(
            modifier = scrollModifier,
            contentPadding = subPageContentPadding(paddingValues),
        ) {
            item {
                MiuixText(
                    text = "管理幕启场景包的样式：点「使用」立即切换，锁屏 / 解锁 / 息屏画面会自动热重载，无需重启手机。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp),
                )
            }

            // —— 状态 ——
            item { SmallTitle(text = "状态") }
            item {
                GlassCard(modifier = Modifier.settingCard(), cornerRadius = 22.dp) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                        SwpInfoRow("场景容器", snapshot?.containerVersion ?: SwpRepository.containerVersion(ctx))
                        SwpInfoRow("当前样式", snapshot?.selectedName ?: "—")
                        SwpInfoRow(
                            "样式数量",
                            snapshot?.styles?.size?.toString() ?: if (loading) "读取中…" else "—",
                            isLast = true,
                        )
                    }
                }
            }

            // —— 样式管理 ——
            item { SmallTitle(text = "样式管理") }
            item {
                GlassCard(modifier = Modifier.settingCard(), cornerRadius = 22.dp) {
                    ArrowPreference(
                        title = if (busyImport) "正在导入样式包…" else "导入样式包 / 素材",
                        summary = ".zip 样式包 · iOS .tendies / .tendiex 素材（自动打开创作页面解析）",
                        enabled = !busyImport,
                        startAction = { ColorfulIcon(MiuixSymbols.File, Color(0xFF3482FF)) },
                        endActions = {
                            if (busyImport) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            }
                        },
                        onClick = { importLauncher.launch(arrayOf("*/*")) },
                    )
                    PrefDivider()
                    ArrowPreference(
                        title = "创作样式",
                        summary = "用自己的图片现场生成一套新样式（内嵌样式工坊）",
                        startAction = { ColorfulIcon(MiuixSymbols.Theme, Color(0xFF7C4DFF)) },
                        onClick = { openStudio(null) },
                    )
                }
            }

            // —— 动画速度 ——
            item { SmallTitle(text = "动画速度") }
            item {
                GlassCard(modifier = Modifier.settingCard(), cornerRadius = 22.dp) {
                    SliderPreference(
                        title = "运动速度",
                        summary = if (speedEnabled) {
                            "锁屏 / 解锁 / 息屏切换与循环动画的快慢，松手立即生效"
                        } else {
                            "场景包不支持速度调节（需要 ALPHA-4.0 及以上）"
                        },
                        value = speed,
                        onValueChange = { v -> speed = (Math.round(v * 10f) / 10f).coerceIn(0.4f, 2.4f) },
                        valueRange = 0.4f..2.4f,
                        steps = 19,
                        enabled = speedEnabled,
                        valueText = String.format(Locale.US, "%.1f×", speed),
                        onValueChangeFinished = { commitSpeed(speed) },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MiuixText(
                            text = "0.4× 最慢 · 1.0× 原始速度 · 2.4× 最快",
                            fontSize = 11.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            text = "恢复 1×",
                            onClick = { commitSpeed(1f) },
                            enabled = speedEnabled,
                            minWidth = 0.dp,
                            minHeight = 32.dp,
                            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                    PrefDivider()
                    val animSp = remember { ctx.getSharedPreferences("qtanim", Context.MODE_PRIVATE) }
                    SliderPref(
                        animSp, "anim_aod_desk_adj", "息屏直达 · 动画延迟微调", -120, 280, 0, step = 10,
                        valueText = { v ->
                            when {
                                v == 0 -> "基准 120 ms"
                                v > 0 -> "+$v ms（更晚 → 共 ${120 + v} ms）"
                                else -> "$v ms（更早 → 共 ${120 + v} ms）"
                            }
                        },
                        note = "基准 120 ms：生物识别亮屏后约 0.12 秒开始「息屏→桌面」过渡；向左更早（最快 0 ms），向右更晚（最多 400 ms）。"
                    )
                    PrefDivider()
                    SliderPref(
                        animSp, "anim_lock_desk_adj", "锁屏解锁 · 动画延迟微调", -100, 200, 0, step = 10,
                        valueText = { v ->
                            when {
                                v == 0 -> "基准 100 ms"
                                v > 0 -> "+$v ms（更晚 → 共 ${100 + v} ms）"
                                else -> "$v ms（更早 → 共 ${100 + v} ms）"
                            }
                        },
                        note = "基准 100 ms：指纹识别通过或上滑解锁后约 0.10 秒开始「锁屏→桌面」过渡；向左更早（最快 0 ms），向右更晚（最多 300 ms）。"
                    )
                }
            }

            // —— 样式库 ——
            item { SmallTitle(text = "样式库") }
            val err = error
            when {
                loading && snapshot == null -> item {
                    GlassCard(modifier = Modifier.settingCard(), cornerRadius = 22.dp) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(24.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
                            MiuixText(
                                text = "正在读取样式库…",
                                fontSize = 14.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(start = 12.dp),
                            )
                        }
                    }
                }

                err != null -> item {
                    val errText = err
                    val diag = remember(errText) { SwpRepository.diagnose(ctx) }
                    var rootProbe by remember(errText) { mutableStateOf<String?>(null) }
                    LaunchedEffect(errText) {
                        rootProbe = withContext(Dispatchers.IO) {
                            try {
                                SwpRepository.probeViaRoot()
                            } catch (t: Throwable) {
                                "探测失败：${t.message ?: t.javaClass.simpleName}"
                            }
                        }
                    }
                    val providerErr = errText.contains("Unknown authority", ignoreCase = true) ||
                            errText.contains("No content provider", ignoreCase = true)
                    GlassCard(modifier = Modifier.settingCard(), cornerRadius = 22.dp) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            MiuixText(
                                text = "样式库加载失败",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = MiuixTheme.colorScheme.onSurface,
                            )
                            MiuixText(
                                text = "当前检测到的场景包：${SwpRepository.containerVersion(ctx)}\n原因：$errText",
                                fontSize = 13.sp,
                                lineHeight = 20.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                            MiuixText(
                                text = if (providerErr) {
                                    "系统找不到容器的样式服务。本版已声明全部包可见性（QUERY_ALL_PACKAGES + queries）。" +
                                            "样式库由容器 App 直接提供，不走 LSPosed Hook：与作用域勾选无关，也不需要重启手机。" +
                                            "请确认容器（包名 com.swp.starfall.scene，ALPHA-4.0 及以上）在「应用信息」里处于启用状态；" +
                                            "若仍失败，请复制下方诊断信息发给作者。"
                                } else {
                                    "需要覆盖安装新版场景容器（StarfallSnoopyMoon.apk，ALPHA-4.0 及以上，包名 com.swp.starfall.scene），安装完成后点下方重试。"
                                },
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            MiuixText(
                                text = "—— 诊断信息 ——\n$diag\nRoot 直连测试：" + (rootProbe ?: "检测中…"),
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                TextButton(
                                    text = "复制诊断",
                                    onClick = {
                                        try {
                                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                            cm.setPrimaryClip(android.content.ClipData.newPlainText(
                                                "swp-diag",
                                                "MuQi 样式库诊断\n容器：${SwpRepository.containerVersion(ctx)}\n原因：$errText\n$diag\nRoot 直连测试：${rootProbe ?: "检测中…"}"
                                            ))
                                            Toast.makeText(ctx, "诊断信息已复制", Toast.LENGTH_SHORT).show()
                                        } catch (_: Throwable) {
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                                Button(
                                    onClick = { refresh() },
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColorsPrimary(),
                                ) {
                                    MiuixText(text = "重试", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                    }
                }

                else -> {
                    val styles = snapshot?.styles.orEmpty()
                    if (styles.isEmpty()) {
                        item {
                            GlassCard(modifier = Modifier.settingCard(), cornerRadius = 22.dp) {
                                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                    MiuixText(
                                        text = "样式库为空",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MiuixTheme.colorScheme.onSurface,
                                    )
                                    MiuixText(
                                        text = "场景包没有返回任何样式，可以点右上角重新读取，或导入一个样式包。",
                                        fontSize = 12.5.sp,
                                        lineHeight = 18.sp,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                    items(styles, key = { it.id }) { style ->
                        SwpStyleCard(
                            style = style,
                            onUse = {
                                scope.launch {
                                    val (ok, errMsg) = withContext(Dispatchers.IO) {
                                        SwpRepository.select(ctx, style.id)
                                    }
                                    if (ok) {
                                        toast("已切换为「${style.name}」")
                                        refresh()
                                    } else {
                                        toast("切换失败：$errMsg", long = true)
                                    }
                                }
                            },
                            onDelete = { pendingDelete = style },
                        )
                    }
                }
            }

        }
    }

    // 删除确认：用 Miuix 原生 WindowDialog（窗口级，不依赖当前页面 Scaffold 的悬浮层）
    val del = pendingDelete
    WindowDialog(
        show = del != null,
        title = "删除样式",
        summary = del?.let { "确定删除「${it.name}」？删除后样式包会从场景包中移除。" },
        onDismissRequest = { pendingDelete = null },
    ) {
        if (del != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(
                    text = "取消",
                    onClick = { pendingDelete = null },
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        pendingDelete = null
                        scope.launch {
                            val (ok, switched, errMsg) = withContext(Dispatchers.IO) {
                                SwpRepository.delete(ctx, del.id)
                            }
                            if (ok) {
                                toast(if (switched) "已删除，并切回内置样式" else "已删除")
                                refresh()
                            } else {
                                toast("删除失败" + if (errMsg.isNotBlank()) "：$errMsg" else "", long = true)
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColorsPrimary(color = MiuixTheme.colorScheme.error),
                ) {
                    MiuixText(text = "删除", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun SwpInfoRow(label: String, value: String, isLast: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MiuixText(
            text = label,
            fontSize = 14.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.weight(1f),
        )
        MiuixText(
            text = value,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1.4f),
        )
    }
    if (!isLast) {
        PrefDivider(startInset = 0.dp)
    }
}

@Composable
private fun SwpTag(text: String, background: Color, foreground: Color) {
    Box(
        modifier = Modifier
            .padding(start = 6.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(background)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        MiuixText(
            text = text,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            color = foreground,
        )
    }
}

@Composable
private fun SwpStyleCard(
    style: SwpStyle,
    onUse: () -> Unit,
    onDelete: () -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    GlassCard(modifier = Modifier.settingCard(), cornerRadius = 22.dp) {
        Row(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            // 预览图：与原版一致的 88×184 竖幅圆角缩略图
            Box(
                modifier = Modifier
                    .width(88.dp)
                    .height(184.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MiuixTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                val preview = style.preview
                if (preview != null) {
                    Image(
                        bitmap = preview,
                        contentDescription = style.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    MiuixIcon(
                        imageVector = MiuixSymbols.Layers,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 14.dp)
                    .height(184.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MiuixText(
                        text = style.name,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (style.builtin) {
                        SwpTag(
                            text = "内置",
                            background = primary.copy(alpha = 0.14f),
                            foreground = primary,
                        )
                    }
                    if (style.selected) {
                        SwpTag(
                            text = "使用中",
                            background = primary,
                            foreground = MiuixTheme.colorScheme.onPrimary,
                        )
                    }
                }
                MiuixText(
                    text = style.desc.ifEmpty { "暂无描述" },
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp),
                )
                Spacer(Modifier.weight(1f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = onUse,
                        enabled = !style.selected,
                        minWidth = 72.dp,
                        minHeight = 36.dp,
                        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        colors = if (style.selected) {
                            ButtonDefaults.buttonColors(
                                color = MiuixTheme.colorScheme.secondaryVariant,
                                disabledColor = MiuixTheme.colorScheme.secondaryVariant,
                                contentColor = primary,
                                disabledContentColor = primary,
                            )
                        } else {
                            ButtonDefaults.buttonColorsPrimary()
                        },
                    ) {
                        MiuixText(
                            text = if (style.selected) "已使用" else "使用",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    if (!style.builtin) {
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            text = "删除",
                            onClick = onDelete,
                            minWidth = 0.dp,
                            minHeight = 36.dp,
                            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            colors = ButtonDefaults.textButtonColors(textColor = MiuixTheme.colorScheme.error),
                        )
                    }
                }
            }
        }
    }
}
