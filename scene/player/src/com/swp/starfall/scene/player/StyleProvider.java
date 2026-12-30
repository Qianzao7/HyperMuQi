package com.swp.starfall.scene.player;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 样式管理 Provider（供 SwpBridge 模块的样式管理界面调用）。
 * authority: com.swp.starfall.scene.styles
 *   query()                           -> 列出样式：id,name,desc,builtin,selected
 *   openFile("preview/<id>", "r")     -> 样式预览图 preview.jpg
 *   openFile("import", "w")           -> 写入待导入的样式 zip 临时文件
 *   call("select", id)                -> 选中样式并通知场景重载
 *   call("delete", id)                -> 删除外部样式
 *   call("import_commit", null)       -> 解压并校验临时 zip 成为新样式包
 */
public class StyleProvider extends ContentProvider {
    private static final String TAG = "StarfallStyleProvider";
    public static final String AUTHORITY = "com.swp.starfall.scene.styles";
    public static final String ACTION_RELOAD = "com.swp.starfall.scene.action.RELOAD_STYLE";
    public static final String ACTION_SPEED = "com.swp.starfall.scene.action.RELOAD_SPEED";
    private static final long MAX_ZIP_BYTES = 120L * 1024 * 1024;
    private static final long MAX_UNZIP_BYTES = 200L * 1024 * 1024;
    private static final int MAX_ENTRIES = 256;

    @Override
    public boolean onCreate() {
        try {
            StyleStore.ensureBuiltin(getContext());
        } catch (Throwable t) {
            Log.w(TAG, "onCreate ensureBuiltin", t);
        }
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        MatrixCursor mc = new MatrixCursor(new String[]{"id", "name", "desc", "builtin", "selected"});
        try {
            Context ctx = getContext();
            String selected = StyleStore.getSelectedId(ctx);
            StyleStore.ensureBuiltin(ctx);
            File base = StyleStore.stylesDir(ctx);
            File[] dirs = base.listFiles();
            List<JSONObject> rows = new ArrayList<JSONObject>();
            if (dirs != null) {
                for (File d : dirs) {
                    if (!d.isDirectory() || d.getName().startsWith(".")) continue;
                    if (!StyleStore.validId(d.getName())) continue;
                    if (!new File(d, "scene.json").isFile()) continue;
                    JSONObject row = new JSONObject();
                    row.put("id", d.getName());
                    row.put("name", d.getName());
                    row.put("desc", "");
                    File mf = new File(d, "manifest.json");
                    if (mf.isFile()) {
                        try {
                            JSONObject m = new JSONObject(new String(StyleStore.readAll(
                                    new FileInputStream(mf)), StandardCharsets.UTF_8));
                            row.put("name", m.optString("name", d.getName()));
                            row.put("desc", m.optString("desc", ""));
                        } catch (Throwable ignored) {
                        }
                    }
                    row.put("builtin", StyleStore.BUILTIN.equals(d.getName()) ? 1 : 0);
                    row.put("selected", d.getName().equals(selected) ? 1 : 0);
                    rows.add(row);
                }
            }
            Collections.sort(rows, new Comparator<JSONObject>() {
                @Override
                public int compare(JSONObject a, JSONObject b) {
                    int ba = a.optInt("builtin", 0) != 0 ? 0 : 1;
                    int bb = b.optInt("builtin", 0) != 0 ? 0 : 1;
                    if (ba != bb) return ba - bb;
                    String na = a.optString("name", "");
                    String nb = b.optString("name", "");
                    return na.compareToIgnoreCase(nb);
                }
            });
            for (JSONObject r : rows) {
                mc.addRow(new Object[]{
                        r.optString("id"),
                        r.optString("name"),
                        r.optString("desc"),
                        r.optInt("builtin", 0),
                        r.optInt("selected", 0)
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "query failed", t);
        }
        return mc;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        try {
            Context ctx = getContext();
            List<String> seg = uri.getPathSegments();
            if (seg != null && seg.size() >= 2 && "preview".equals(seg.get(0))) {
                String id = seg.get(1);
                if (!StyleStore.validId(id)) throw new FileNotFoundException("bad id");
                if (StyleStore.BUILTIN.equals(id)) StyleStore.ensureBuiltin(ctx);
                File f = new File(StyleStore.styleDir(ctx, id), "preview.jpg");
                if (!f.isFile()) throw new FileNotFoundException("no preview");
                return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
            }
            if (seg != null && seg.size() >= 1 && "import".equals(seg.get(0))) {
                File tmp = new File(StyleStore.filesDir(ctx), "import.tmp");
                int flags = ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE
                        | ParcelFileDescriptor.MODE_WRITE_ONLY;
                return ParcelFileDescriptor.open(tmp, flags);
            }
        } catch (FileNotFoundException e) {
            throw e;
        } catch (Throwable t) {
            Log.w(TAG, "openFile failed", t);
        }
        throw new FileNotFoundException("unsupported uri " + uri);
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle out = new Bundle();
        try {
            Context ctx = getContext();
            if ("ping".equals(method)) {
                out.putBoolean("ok", true);
                try {
                    android.content.pm.PackageInfo pi = ctx.getPackageManager()
                            .getPackageInfo(ctx.getPackageName(), 0);
                    out.putString("versionName", pi.versionName);
                    out.putLong("versionCode", pi.getLongVersionCode());
                } catch (Throwable ignored) {
                }
                StyleStore.ensureBuiltin(ctx);
                out.putBoolean("builtinReady", new File(StyleStore.styleDir(ctx, StyleStore.BUILTIN),
                        "scene.json").isFile());
                out.putFloat("animSpeed", StyleStore.getAnimSpeed(ctx));
                return out;
            }
            if ("get_speed".equals(method)) {
                out.putBoolean("ok", true);
                out.putFloat("speed", StyleStore.getAnimSpeed(ctx));
                return out;
            }
            if ("set_speed".equals(method)) {
                float v = Float.NaN;
                if (extras != null && extras.containsKey("speed")) v = extras.getFloat("speed", Float.NaN);
                if (Float.isNaN(v) && arg != null) {
                    try {
                        v = Float.parseFloat(arg.trim());
                    } catch (Throwable ignored) {
                    }
                }
                if (Float.isNaN(v) || Float.isInfinite(v)) {
                    out.putBoolean("ok", false);
                    out.putString("error", "速度参数不合法");
                    return out;
                }
                if (v < StyleStore.SPEED_MIN) v = StyleStore.SPEED_MIN;
                if (v > StyleStore.SPEED_MAX) v = StyleStore.SPEED_MAX;
                StyleStore.setAnimSpeed(ctx, v);
                sendSpeedChanged(ctx);
                out.putBoolean("ok", true);
                out.putFloat("speed", v);
                return out;
            }
            if ("select".equals(method)) {
                String id = arg;
                if (!StyleStore.validId(id)) {
                    out.putBoolean("ok", false);
                    out.putString("error", "样式 id 不合法");
                    return out;
                }
                if (StyleStore.BUILTIN.equals(id)) StyleStore.ensureBuiltin(ctx);
                if (StyleStore.findSceneDir(ctx, id) == null) {
                    out.putBoolean("ok", false);
                    out.putString("error", "样式不存在: " + id);
                    return out;
                }
                StyleStore.setSelectedId(ctx, id);
                sendReload(ctx);
                out.putBoolean("ok", true);
                out.putString("id", id);
                return out;
            }
            if ("delete".equals(method)) {
                String id = arg;
                if (!StyleStore.validId(id) || StyleStore.BUILTIN.equals(id)) {
                    out.putBoolean("ok", false);
                    out.putString("error", "内置样式不可删除");
                    return out;
                }
                File dir = StyleStore.styleDir(ctx, id);
                StyleStore.deleteRecursive(dir);
                boolean switched = false;
                if (id.equals(StyleStore.getSelectedId(ctx))) {
                    StyleStore.setSelectedId(ctx, StyleStore.BUILTIN);
                    switched = true;
                }
                sendReload(ctx);
                out.putBoolean("ok", true);
                out.putBoolean("switched", switched);
                return out;
            }
            if ("import_commit".equals(method)) {
                return commitImport(ctx);
            }
            out.putBoolean("ok", false);
            out.putString("error", "未知操作: " + method);
            return out;
        } catch (Throwable t) {
            Log.w(TAG, "call " + method + " failed", t);
            out.putBoolean("ok", false);
            out.putString("error", String.valueOf(t));
            return out;
        }
    }

    private Bundle commitImport(Context ctx) {
        Bundle out = new Bundle();
        File tmp = new File(StyleStore.filesDir(ctx), "import.tmp");
        File work = new File(StyleStore.filesDir(ctx), ".import_work");
        File target = null;
        try {
            if (!tmp.isFile() || tmp.length() == 0) {
                out.putBoolean("ok", false);
                out.putString("error", "没有收到样式包文件");
                return out;
            }
            if (tmp.length() > MAX_ZIP_BYTES) {
                out.putBoolean("ok", false);
                out.putString("error", "样式包过大");
                return out;
            }
            StyleStore.deleteRecursive(work);
            if (!work.mkdirs()) throw new Exception("无法创建解压目录");
            unzipSafe(tmp, work);

            File root = work;
            if (!new File(root, "scene.json").isFile()) {
                File[] cs = work.listFiles();
                if (cs != null) {
                    for (File c : cs) {
                        if (c.isDirectory() && new File(c, "scene.json").isFile()) {
                            root = c;
                            break;
                        }
                    }
                }
            }
            File sceneF = new File(root, "scene.json");
            if (!sceneF.isFile()) {
                if (hasFileLike(work, "Wallpaper.plist") || hasFileLike(work, "main.caml")) {
                    throw new Exception("这是 iOS .tendies 素材，不是样式包：请从「导入样式包 / 素材」重选该文件，或到「创作样式」→「导入 .tendies 文件」导入");
                }
                if (hasFileLike(work, "posterkit") || hasFileLike(work, "PRBPosterExtensionDataStore")
                        || hasFileLike(work, "MercuryPoster")) {
                    throw new Exception("这是 iOS 26「独立容器 / Mercury 海报」导出包（里面只有空描述文件，没有可渲染的壁纸图层），暂不支持导入");
                }
                throw new Exception("样式包缺少 scene.json（请确认选的是幕启导出的样式 .zip，或改选 .tendies 素材）");
            }

            String id = null;
            String name = null;
            String desc = "";
            JSONObject manifest = new JSONObject();
            File mf = new File(root, "manifest.json");
            if (mf.isFile()) {
                manifest = new JSONObject(new String(StyleStore.readAll(
                        new FileInputStream(mf)), StandardCharsets.UTF_8));
                id = manifest.optString("id", null);
                name = manifest.optString("name", null);
                desc = manifest.optString("desc", "");
            }
            if (!StyleStore.validId(id) || StyleStore.BUILTIN.equals(id)) {
                // manifest 缺失或 id 不合法：用文件名生成一个
                id = "style_" + Long.toString(System.currentTimeMillis() / 1000L, 36);
            }
            if (name == null || name.trim().isEmpty()) name = id;

            // 校验 scene.json 基本结构与图层图片是否存在
            JSONObject scene = new JSONObject(new String(StyleStore.readAll(
                    new FileInputStream(sceneF)), StandardCharsets.UTF_8));
            JSONArray layers = scene.optJSONArray("layers");
            if (layers == null || layers.length() == 0) throw new Exception("scene.json 没有图层");
            for (int i = 0; i < layers.length(); i++) {
                JSONObject L = layers.getJSONObject(i);
                String img = L.optString("image", "");
                if (img.isEmpty()) continue;
                if (img.contains("..") || img.startsWith("/")) throw new Exception("图片路径不合法");
                File imf = new File(root, img);
                if (!imf.isFile()) throw new Exception("缺少图片: " + img);
            }

            manifest.put("id", id);
            manifest.put("name", name);
            manifest.put("desc", desc);
            if (!manifest.has("version")) manifest.put("version", 1);
            if (!manifest.has("format")) manifest.put("format", 1);
            try (OutputStream os = new FileOutputStream(new File(root, "manifest.json"))) {
                os.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
            }

            target = StyleStore.styleDir(ctx, id);
            File staging = new File(StyleStore.stylesDir(ctx), ".staging_" + id);
            StyleStore.deleteRecursive(staging);
            if (!root.renameTo(staging)) {
                throw new Exception("保存样式失败");
            }
            StyleStore.deleteRecursive(target);
            if (!staging.renameTo(target)) throw new Exception("保存样式失败");
            StyleStore.deleteRecursive(work);

            boolean wasSelected = id.equals(StyleStore.getSelectedId(ctx));
            if (wasSelected) sendReload(ctx);
            out.putBoolean("ok", true);
            out.putString("id", id);
            out.putString("name", name);
            out.putString("desc", desc);
            out.putBoolean("selected", wasSelected);
            return out;
        } catch (Throwable t) {
            Log.w(TAG, "import failed", t);
            out.putBoolean("ok", false);
            out.putString("error", String.valueOf(t.getMessage() == null ? t : t.getMessage()));
            return out;
        } finally {
            StyleStore.deleteRecursive(tmp);
            StyleStore.deleteRecursive(work);
        }
    }

    private static void unzipSafe(File zip, File dst) throws Exception {
        long total = 0;
        int count = 0;
        String dstPath = dst.getCanonicalPath();
        try (ZipInputStream zin = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry e;
            byte[] buf = new byte[16384];
            while ((e = zin.getNextEntry()) != null) {
                count++;
                if (count > MAX_ENTRIES) throw new Exception("样式包文件数过多");
                String name = e.getName();
                if (name == null) continue;
                name = name.replace('\\', '/');
                while (name.startsWith("/")) name = name.substring(1);
                if (name.isEmpty()) continue;
                if (name.contains("..")) throw new Exception("样式包路径不合法");
                File out = new File(dst, name);
                String outPath = out.getCanonicalPath();
                if (!outPath.startsWith(dstPath + File.separator) && !outPath.equals(dstPath)) {
                    throw new Exception("样式包路径不合法");
                }
                if (e.isDirectory()) {
                    out.mkdirs();
                    continue;
                }
                File parent = out.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                try (OutputStream os = new FileOutputStream(out)) {
                    int r;
                    while ((r = zin.read(buf)) > 0) {
                        total += r;
                        if (total > MAX_UNZIP_BYTES) throw new Exception("样式包解压后过大");
                        os.write(buf, 0, r);
                    }
                }
            }
        }
        if (count == 0) throw new Exception("无效的 zip 文件");
    }

    private static boolean hasFileLike(File dir, String name) {
        if (dir == null) return false;
        File[] cs = dir.listFiles();
        if (cs == null) return false;
        for (File c : cs) {
            if (c.isDirectory()) {
                if (hasFileLike(c, name)) return true;
            } else if (c.getName().contains(name)) {
                return true;
            }
        }
        return false;
    }

    private static void sendReload(Context ctx) {
        try {
            Intent i = new Intent(ACTION_RELOAD);
            i.setPackage(ctx.getPackageName());
            ctx.sendBroadcast(i);
        } catch (Throwable t) {
            Log.w(TAG, "sendReload failed", t);
        }
    }

    private static void sendSpeedChanged(Context ctx) {
        try {
            Intent i = new Intent(ACTION_SPEED);
            i.setPackage(ctx.getPackageName());
            ctx.sendBroadcast(i);
        } catch (Throwable t) {
            Log.w(TAG, "sendSpeedChanged failed", t);
        }
    }

    @Override
    public String getType(Uri uri) {
        return "vnd.android.cursor.dir/vnd.swp.style";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
