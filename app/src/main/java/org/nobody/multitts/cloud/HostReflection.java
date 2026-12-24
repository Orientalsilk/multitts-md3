package org.nobody.multitts.cloud;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.ConcurrentHashMap;

/**
 * fix146：宿主混淆符号反射访问的唯一入口。
 * 统一收口 Class.forName / getField / getMethod 的缓存与安全失败，
 * 业务层只表达“要读哪个宿主字段/调哪个宿主方法”，不再各自写 try/catch 反射样板。
 */
public final class HostReflection {

    private HostReflection() {
    }

    private static final ConcurrentHashMap<String, Class<?>> CLASS_CACHE = new ConcurrentHashMap<>();
    private static final java.util.Set<String> MISSING_CLASSES =
            java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static final ConcurrentHashMap<String, Method> METHOD_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Field> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Constructor<?>> CTOR_CACHE = new ConcurrentHashMap<>();

    /** 按类名找宿主类；缺失时返回 null，并缓存缺失结果避免每句都抛 ClassNotFoundException。 */
    public static Class<?> findClass(String name) {
        if (name == null || name.isEmpty()) return null;
        Class<?> cached = CLASS_CACHE.get(name);
        if (cached != null) return cached;
        if (MISSING_CLASSES.contains(name)) return null;
        try {
            Class<?> cls = Class.forName(name);
            CLASS_CACHE.put(name, cls);
            return cls;
        } catch (Throwable ignored) {
            MISSING_CLASSES.add(name);
            return null;
        }
    }

    public static boolean classExists(String name) {
        return findClass(name) != null;
    }

    /** 读静态字段（含父类字段）；失败返回 null。 */
    public static Object getStaticField(Class<?> cls, String fieldName) {
        Field f = findField(cls, fieldName);
        if (f == null) return null;
        try {
            return f.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Object getStaticField(String className, String fieldName) {
        return getStaticField(findClass(className), fieldName);
    }

    /** 写静态字段；成功返回 true。 */
    public static boolean setStaticField(Class<?> cls, String fieldName, Object value) {
        Field f = findField(cls, fieldName);
        if (f == null || !Modifier.isStatic(f.getModifiers())) return false;
        try {
            f.set(null, value);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean setStaticField(String className, String fieldName, Object value) {
        return setStaticField(findClass(className), fieldName, value);
    }

    /** 读实例字段（含父类字段）；失败返回 null。 */
    public static Object getField(Object target, String fieldName) {
        if (target == null) return null;
        Field f = findField(target.getClass(), fieldName);
        if (f == null) return null;
        try {
            return f.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 写实例字段；成功返回 true。 */
    public static boolean setField(Object target, String fieldName, Object value) {
        if (target == null) return false;
        Field f = findField(target.getClass(), fieldName);
        if (f == null) return false;
        try {
            f.set(target, value);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 静态方法调用；失败返回 null。 */
    public static Object callStatic(Class<?> cls, String methodName, Object... args) {
        if (cls == null) return null;
        Method m = findMethod(cls, methodName, args);
        if (m == null) return null;
        try {
            return m.invoke(null, args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Object callStatic(String className, String methodName, Object... args) {
        return callStatic(findClass(className), methodName, args);
    }

    /** 实例方法调用；失败返回 null。 */
    public static Object call(Object target, String methodName, Object... args) {
        if (target == null) return null;
        Method m = findMethod(target.getClass(), methodName, args);
        if (m == null) return null;
        try {
            return m.invoke(target, args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 取构造器；失败返回 null。 */
    public static Constructor<?> findConstructor(Class<?> cls, Class<?>... paramTypes) {
        if (cls == null) return null;
        Class<?>[] types = paramTypes == null ? new Class<?>[0] : paramTypes;
        String key = ctorKey(cls, types);
        Constructor<?> cached = CTOR_CACHE.get(key);
        if (cached != null) return cached;
        try {
            Constructor<?> c = cls.getConstructor(types);
            CTOR_CACHE.put(key, c);
            return c;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 新建实例；失败返回 null。 */
    public static Object newInstance(Class<?> cls, Class<?>[] paramTypes, Object... args) {
        Constructor<?> c = findConstructor(cls, paramTypes);
        if (c == null) return null;
        try {
            return c.newInstance(args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 按显式参数类型查方法（用于把 Class 本身当参数类型、而非实参的场景）；失败返回 null。 */
    public static Method findMethodExact(Class<?> cls, String name, Class<?>... paramTypes) {
        if (cls == null || name == null) return null;
        Class<?>[] types = paramTypes == null ? new Class<?>[0] : paramTypes;
        String key = methodKey(cls, name, types);
        Method cached = METHOD_CACHE.get(key);
        if (cached != null) return cached;
        try {
            Method m = cls.getMethod(name, types);
            METHOD_CACHE.put(key, m);
            return m;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Object invokeStatic(Method m, Object... args) {
        if (m == null) return null;
        try {
            return m.invoke(null, args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Object invoke(Method m, Object target, Object... args) {
        if (m == null || target == null) return null;
        try {
            return m.invoke(target, args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Method findMethod(Class<?> cls, String name, Object... args) {
        if (cls == null || name == null) return null;
        Object[] actual = args == null ? new Object[0] : args;
        boolean cacheable = true;
        Class<?>[] argTypes = new Class<?>[actual.length];
        for (int i = 0; i < actual.length; i++) {
            if (actual[i] == null) {
                cacheable = false;
                argTypes[i] = Object.class;
            } else {
                argTypes[i] = actual[i].getClass();
            }
        }
        String key = methodKey(cls, name, argTypes);
        if (cacheable) {
            Method cached = METHOD_CACHE.get(key);
            if (cached != null) return cached;
        }
        Method found = resolveMethod(cls, name, actual, argTypes);
        if (found != null && cacheable) METHOD_CACHE.put(key, found);
        return found;
    }

    private static Method resolveMethod(Class<?> cls, String name, Object[] args, Class<?>[] argTypes) {
        // 先按精确参数类型查
        try {
            return cls.getMethod(name, argTypes);
        } catch (Throwable ignored) {
        }
        // 再按可赋值兼容匹配（处理子类实参、接口实参）
        try {
            Method best = null;
            for (Method m : cls.getMethods()) {
                if (!m.getName().equals(name)) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length != args.length) continue;
                boolean ok = true;
                for (int i = 0; i < p.length; i++) {
                    if (args[i] == null) {
                        if (p[i].isPrimitive()) { ok = false; break; }
                    } else if (!wrap(p[i]).isAssignableFrom(args[i].getClass())) {
                        ok = false;
                        break;
                    }
                }
                if (ok) { best = m; break; }
            }
            return best;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Field findField(Class<?> cls, String fieldName) {
        if (cls == null || fieldName == null) return null;
        String key = cls.getName() + "#" + fieldName;
        Field cached = FIELD_CACHE.get(key);
        if (cached != null) return cached;
        Class<?> cur = cls;
        while (cur != null) {
            try {
                Field f = cur.getDeclaredField(fieldName);
                try { f.setAccessible(true); } catch (Throwable ignored) {}
                FIELD_CACHE.put(key, f);
                return f;
            } catch (Throwable ignored) {
                cur = cur.getSuperclass();
            }
        }
        try {
            Field f = cls.getField(fieldName);
            FIELD_CACHE.put(key, f);
            return f;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Class<?> wrap(Class<?> c) {
        if (c == null || !c.isPrimitive()) return c;
        if (c == int.class) return Integer.class;
        if (c == long.class) return Long.class;
        if (c == float.class) return Float.class;
        if (c == double.class) return Double.class;
        if (c == boolean.class) return Boolean.class;
        if (c == byte.class) return Byte.class;
        if (c == short.class) return Short.class;
        if (c == char.class) return Character.class;
        return c;
    }

    private static String methodKey(Class<?> cls, String name, Class<?>[] types) {
        StringBuilder sb = new StringBuilder(cls.getName()).append('#').append(name).append('(');
        for (Class<?> t : types) {
            sb.append(t == null ? "*" : t.getName()).append(',');
        }
        return sb.append(')').toString();
    }

    private static String ctorKey(Class<?> cls, Class<?>[] types) {
        StringBuilder sb = new StringBuilder(cls.getName()).append("(new(");
        for (Class<?> t : types) {
            sb.append(t == null ? "*" : t.getName()).append(',');
        }
        return sb.append("))").toString();
    }
}