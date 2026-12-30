package com.swp.bridge;

import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 旧版 Xposed API（de.robv.android.xposed.XposedHelpers / XC_MethodHook）在
 * libxposed API 102 上的最小兼容层。
 *
 * <p>BridgeEntry 原先按 legacy API 82 编写，并入 Hyper幕启 后统一走 modern
 * libxposed（与 com.qtanim.module.Main / SystemUIUnlockModule 同一模块入口）。
 * 本类只提供 BridgeEntry 实际用到的那部分语义：
 * <ul>
 *   <li>{@code findAndHookMethod} / {@code hookAllMethods} + before/after 回调；</li>
 *   <li>before 里 {@code setResult} 跳过原方法、after 里 {@code setResult} 替换返回值；</li>
 *   <li>字段/方法/构造器反射读写（跨父类查找 + setAccessible）。</li>
 * </ul>
 */
final class Xp {

    private static final String TAG = "SWP-BRIDGE";

    private Xp() {
    }

    /** 对应旧版 XC_MethodHook。 */
    abstract static class Hook {
        public void before(Param p) {
        }

        public void after(Param p) {
        }
    }

    /** 对应旧版 XC_MethodHook.MethodHookParam 里被用到的字段/方法。 */
    static final class Param {
        public Object thisObject;
        public Object[] args;
        public Executable method;
        Object result;
        Throwable throwable;
        boolean skipOriginal;
        private int phase;

        public Object getResult() {
            return result;
        }

        public void setResult(Object r) {
            result = r;
            if (phase == 0) {
                // legacy 语义：before 里 setResult 会跳过原方法直接返回该值
                skipOriginal = true;
            }
        }

        public boolean hasThrowable() {
            return throwable != null;
        }

        public Throwable getThrowable() {
            return throwable;
        }
    }

    /** 把 before/after 语义装到 libxposed 的 intercept 链上。 */
    static void install(XposedModule module, Executable exe, Hook cb) {
        if (exe == null || cb == null) {
            throw new IllegalArgumentException("install: exe/cb is null");
        }
        module.hook(exe)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    Param p = new Param();
                    p.method = chain.getExecutable();
                    p.thisObject = chain.getThisObject();
                    List<Object> argList = chain.getArgs();
                    p.args = argList.toArray(new Object[0]);
                    Object[] snapshot = p.args.clone();

                    p.phase = 0;
                    try {
                        cb.before(p);
                    } catch (Throwable t) {
                        log("before hook error: " + t);
                    }

                    boolean modified = p.args.length != snapshot.length;
                    if (!modified) {
                        for (int i = 0; i < snapshot.length; i++) {
                            if (snapshot[i] != p.args[i]) {
                                modified = true;
                                break;
                            }
                        }
                    }

                    p.phase = 1;
                    if (!p.skipOriginal) {
                        try {
                            p.result = modified ? chain.proceed(p.args) : chain.proceed();
                        } catch (Throwable t) {
                            p.throwable = t;
                        }
                    }

                    try {
                        cb.after(p);
                    } catch (Throwable t) {
                        log("after hook error: " + t);
                    }

                    if (p.throwable != null) {
                        throw p.throwable;
                    }
                    return p.result;
                });
    }

    // ---------------- hook 安装 ----------------

    static void findAndHookMethod(XposedModule module, String className, ClassLoader cl,
                                  String methodName, Object... paramsAndCallback) {
        try {
            findAndHookMethod(module, findClass(className, cl), methodName, paramsAndCallback);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    static void findAndHookMethod(XposedModule module, Class<?> clazz, String methodName,
                                  Object... paramsAndCallback) {
        Object[] args = paramsAndCallback;
        Hook cb = null;
        int n = (args == null) ? 0 : args.length;
        if (n > 0 && args[n - 1] instanceof Hook) {
            cb = (Hook) args[n - 1];
            n--;
        }
        Class<?>[] paramTypes = new Class<?>[n];
        for (int i = 0; i < n; i++) {
            paramTypes[i] = (Class<?>) args[i];
        }
        Method m = findMethodExact(clazz, methodName, paramTypes);
        install(module, m, cb);
    }

    static void hookAllMethods(XposedModule module, Class<?> clazz, String methodName, Hook cb) {
        int count = 0;
        for (Method m : clazz.getDeclaredMethods()) {
            if (!m.getName().equals(methodName)) {
                continue;
            }
            try {
                m.setAccessible(true);
                install(module, m, cb);
                count++;
            } catch (Throwable t) {
                log("hookAllMethods " + m + " failed: " + t);
            }
        }
        if (count == 0) {
            // 与 legacy 一致：本类找不到同名方法时再向父类找一层
            Class<?> c = clazz.getSuperclass();
            while (c != null && count == 0) {
                for (Method m : c.getDeclaredMethods()) {
                    if (!m.getName().equals(methodName)) {
                        continue;
                    }
                    try {
                        m.setAccessible(true);
                        install(module, m, cb);
                        count++;
                    } catch (Throwable t) {
                        log("hookAllMethods " + m + " failed: " + t);
                    }
                }
                c = c.getSuperclass();
            }
        }
        if (count == 0) {
            throw new NoSuchMethodError(clazz.getName() + "#" + methodName);
        }
    }

    static Method findMethodExact(Class<?> clazz, String methodName, Class<?>... parameterTypes) {
        Class<?> c = clazz;
        while (c != null) {
            try {
                Method m = c.getDeclaredMethod(methodName, parameterTypes);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
            c = c.getSuperclass();
        }
        throw new NoSuchMethodError(clazz.getName() + "#" + methodName);
    }

    // ---------------- 类加载 ----------------

    static Class<?> findClass(String name, ClassLoader cl) throws ClassNotFoundException {
        if (cl != null) {
            return cl.loadClass(name);
        }
        return Class.forName(name);
    }

    static Class<?> findClassIfExists(String name, ClassLoader cl) {
        try {
            return findClass(name, cl);
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------- 字段反射 ----------------

    static Field findField(Class<?> clazz, String name) {
        Class<?> c = clazz;
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
            c = c.getSuperclass();
        }
        throw new NoSuchFieldError(clazz.getName() + "#" + name);
    }

    static Object getObjectField(Object obj, String name) {
        try {
            return findField(obj.getClass(), name).get(obj);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    static void setObjectField(Object obj, String name, Object value) {
        try {
            findField(obj.getClass(), name).set(obj, value);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    static Object getStaticObjectField(Class<?> clazz, String name) {
        try {
            return findField(clazz, name).get(null);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    static int getIntField(Object obj, String name) {
        try {
            return findField(obj.getClass(), name).getInt(obj);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    static boolean getBooleanField(Object obj, String name) {
        try {
            return findField(obj.getClass(), name).getBoolean(obj);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    // ---------------- 方法 / 构造器调用 ----------------

    static Object callMethod(Object obj, String name, Object... args) {
        if (obj == null) {
            throw new NullPointerException("callMethod " + name + " on null");
        }
        Method m = findCompatibleMethod(obj.getClass(), name, args, false);
        return invoke(m, obj, args);
    }

    static Object callStaticMethod(Class<?> clazz, String name, Object... args) {
        Method m = findCompatibleMethod(clazz, name, args, true);
        return invoke(m, null, args);
    }

    static Object newInstance(Class<?> clazz, Object... args) {
        Class<?>[] types = argTypes(args);
        for (Constructor<?> c : clazz.getDeclaredConstructors()) {
            if (compatible(c.getParameterTypes(), args)) {
                try {
                    c.setAccessible(true);
                    return c.newInstance(args);
                } catch (InvocationTargetException ite) {
                    throw rethrow(ite.getCause());
                } catch (Throwable t) {
                    throw new RuntimeException(t);
                }
            }
        }
        throw new NoSuchMethodError(clazz.getName() + ".<init>" + types.length);
    }

    private static Method findCompatibleMethod(Class<?> clazz, String name, Object[] args, boolean wantStatic) {
        Class<?> c = clazz;
        while (c != null) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name)) {
                    continue;
                }
                if (wantStatic != Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                if (compatible(m.getParameterTypes(), args)) {
                    m.setAccessible(true);
                    return m;
                }
            }
            c = c.getSuperclass();
        }
        throw new NoSuchMethodError(clazz.getName() + "#" + name);
    }

    private static Class<?>[] argTypes(Object[] args) {
        if (args == null) {
            return new Class<?>[0];
        }
        Class<?>[] out = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) {
            out[i] = args[i] == null ? Object.class : args[i].getClass();
        }
        return out;
    }

    private static boolean compatible(Class<?>[] params, Object[] args) {
        if (params.length != (args == null ? 0 : args.length)) {
            return false;
        }
        for (int i = 0; i < params.length; i++) {
            Object a = args[i];
            if (a == null) {
                if (params[i].isPrimitive()) {
                    return false;
                }
                continue;
            }
            if (!wrap(params[i]).isInstance(a)) {
                return false;
            }
        }
        return true;
    }

    private static Class<?> wrap(Class<?> c) {
        if (!c.isPrimitive()) {
            return c;
        }
        if (c == int.class) return Integer.class;
        if (c == long.class) return Long.class;
        if (c == boolean.class) return Boolean.class;
        if (c == float.class) return Float.class;
        if (c == double.class) return Double.class;
        if (c == short.class) return Short.class;
        if (c == byte.class) return Byte.class;
        if (c == char.class) return Character.class;
        return c;
    }

    private static Object invoke(Method m, Object target, Object[] args) {
        try {
            return m.invoke(target, args);
        } catch (InvocationTargetException ite) {
            throw rethrow(ite.getCause());
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private static RuntimeException rethrow(Throwable cause) {
        if (cause instanceof RuntimeException) {
            return (RuntimeException) cause;
        }
        if (cause instanceof Error) {
            throw (Error) cause;
        }
        return new RuntimeException(cause);
    }

    // ---------------- 日志 ----------------

    static void xlog(XposedModule module, String msg) {
        try {
            Log.i(TAG, msg);
        } catch (Throwable ignored) {
        }
        try {
            if (module != null) {
                module.log(Log.INFO, TAG, msg);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void log(String msg) {
        try {
            Log.w(TAG, msg);
        } catch (Throwable ignored) {
        }
    }
}
