package com.huanghuang.rsintegration.util;

import com.huanghuang.rsintegration.core.RsiCore;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Reflection & {@link MethodHandle} toolbox — replaces scattered {@code getMethod/getField/invoke}
 * patterns with per-class {@link ClassValue} caching and pre-unreflected {@link MethodHandle}s.
 * Every helper handles expected failures internally via {@code LOGGER.debug}.
 */
public final class Reflect {
    private static final Logger LOG = RsiCore.LOGGER;
    private static final String TAG = "[RSI-Reflect]";
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();
    private static final Class<?>[] NO_PARAMS = new Class<?>[0];
    private static final Object[] NO_ARGS = new Object[0];

    private static final ClassValue<ClassCache> CACHE = new ClassValue<>() {
        @Override
        protected ClassCache computeValue(Class<?> type) {
            return new ClassCache();
        }
    };
    private static final ConcurrentHashMap<String, Optional<Class<?>>> CLASS_CACHE = new ConcurrentHashMap<>();

    private Reflect() {}

    private static final class ClassCache {
        final ConcurrentHashMap<String, Optional<Field>> fields = new ConcurrentHashMap<>();
        final ConcurrentHashMap<String, Optional<MethodHandle>> getters = new ConcurrentHashMap<>();
        final ConcurrentHashMap<String, Optional<MethodHandle>> setters = new ConcurrentHashMap<>();
        final ConcurrentHashMap<MethodKey, Optional<Method>> methods = new ConcurrentHashMap<>();
        final ConcurrentHashMap<MethodKey, Optional<MethodHandle>> invokers = new ConcurrentHashMap<>();
    }

    private record MethodKey(String name, Class<?>[] params) {
        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof MethodKey other
                    && name.equals(other.name) && Arrays.equals(params, other.params));
        }

        @Override
        public int hashCode() {
            return 31 * name.hashCode() + Arrays.hashCode(params);
        }
    }

    // ── Pre-bound MethodHandle API (zero-overhead hot paths) ────

    @Nullable
    public static MethodHandle getterHandle(Class<?> clazz, String... candidateNames) {
        ClassCache cc = CACHE.get(clazz);
        for (String name : candidateNames) {
            MethodHandle mh = cc.getters.computeIfAbsent(name, n -> resolveGetter(clazz, n)).orElse(null);
            if (mh != null) return mh;
        }
        return null;
    }

    @Nullable
    public static MethodHandle setterHandle(Class<?> clazz, String... candidateNames) {
        ClassCache cc = CACHE.get(clazz);
        for (String name : candidateNames) {
            MethodHandle mh = cc.setters.computeIfAbsent(name, n -> resolveSetter(clazz, n)).orElse(null);
            if (mh != null) return mh;
        }
        return null;
    }

    @Nullable
    public static MethodHandle methodHandle(Class<?> clazz, String name, Class<?>... paramTypes) {
        Class<?>[] keyParams = paramTypes.length == 0 ? NO_PARAMS : paramTypes;
        return CACHE.get(clazz).invokers
                .computeIfAbsent(new MethodKey(name, keyParams), k -> resolveInvoker(clazz, k.name, k.params))
                .orElse(null);
    }

    @Nullable
    public static MethodHandle methodHandleAny(Class<?> clazz, String[] candidateNames, Class<?>... paramTypes) {
        for (String name : candidateNames) {
            MethodHandle mh = methodHandle(clazz, name, paramTypes);
            if (mh != null) return mh;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    @Nullable
    public static <T> T read(@Nullable MethodHandle getter, @Nullable Object target) {
        if (getter == null) return null;
        try {
            if (getter.type().parameterCount() == 0) return (T) getter.invoke();
            if (target == null) return null;
            return (T) getter.invoke(target);
        } catch (Throwable t) {
            LOG.debug("{} MethodHandle read failed on {}", TAG, target == null ? "<static>" : target.getClass().getName(), t);
            return null;
        }
    }

    public static int readInt(@Nullable MethodHandle getter, @Nullable Object target, int fallback) {
        if (getter == null) return fallback;
        try {
            Object v = getter.type().parameterCount() == 0 ? getter.invoke()
                    : target == null ? null : getter.invoke(target);
            return v instanceof Number n ? n.intValue() : fallback;
        } catch (Throwable t) {
            LOG.debug("{} MethodHandle readInt failed on {}", TAG, target == null ? "<static>" : target.getClass().getName(), t);
            return fallback;
        }
    }

    public static void write(@Nullable MethodHandle setter, @Nullable Object target, @Nullable Object value) {
        if (setter == null) return;
        try {
            if (setter.type().parameterCount() == 1) setter.invoke(value);
            else if (target != null) setter.invoke(target, value);
        } catch (Throwable t) {
            LOG.debug("{} MethodHandle write failed on {}", TAG, target == null ? "<static>" : target.getClass().getName(), t);
        }
    }

    @SuppressWarnings("unchecked")
    @Nullable
    public static <T> T call(@Nullable MethodHandle invoker, @Nullable Object target) {
        if (invoker == null) return null;
        try {
            if (invoker.type().parameterCount() == 0) return (T) invoker.invoke();
            if (target == null) return null;
            return (T) invoker.invoke(target);
        } catch (Throwable t) {
            LOG.debug("{} MethodHandle call failed on {}", TAG, target == null ? "<static>" : target.getClass().getName(), t);
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    @Nullable
    public static <T> T callWithArgs(@Nullable MethodHandle invoker, @Nullable Object target, Object... args) {
        if (invoker == null) return null;
        try {
            if (invoker.type().parameterCount() == args.length) {
                return (T) invoker.invokeWithArguments(args);
            }
            if (target == null) return null;
            Object[] all = new Object[args.length + 1];
            all[0] = target;
            System.arraycopy(args, 0, all, 1, args.length);
            return (T) invoker.invokeWithArguments(all);
        } catch (Throwable t) {
            LOG.debug("{} MethodHandle callWithArgs failed on {}", TAG, target == null ? "<static>" : target.getClass().getName(), t);
            return null;
        }
    }

    // ── Method discovery (throwing variant) ────────────────────

    public static Method getMethodOrThrow(Class<?> clazz, String mcp, String srg, Class<?>... params)
            throws NoSuchMethodException {
        Method found = findMethod(clazz, mcp, params);
        if (found != null) return found;
        found = findMethod(clazz, srg, params);
        if (found != null) return found;
        throw new NoSuchMethodException(clazz.getName() + "." + mcp + "/" + srg);
    }

    // ── Holder value extraction ─────────────────────────────────

    public static Object extractHolderValue(Object holder) {
        if (holder == null) return null;
        MethodHandle mh = getterHandle(holder.getClass(), "value", "f_205752_", "delegate", "wrapped");
        if (mh != null) {
            Object raw = read(mh, holder);
            return raw instanceof Supplier<?> s ? s.get() : raw;
        }
        Field[] holderFields;
        try {
            holderFields = holder.getClass().getDeclaredFields();
        } catch (LinkageError e) {
            LOG.warn("{} Cannot inspect holder fields: {}", TAG, e.toString());
            return null;
        }
        for (Field f : holderFields) {
            if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic() || f.getType() != Object.class) continue;
            f.setAccessible(true);
            try {
                Object raw = f.get(holder);
                return raw instanceof Supplier<?> s ? s.get() : raw;
            } catch (Exception e) {
                LOG.debug("{} reflection probe failed", TAG, e);
            }
        }
        return null;
    }

    // ── Class loading ────────────────────────────────────────────

    public static Optional<Class<?>> forName(String className) {
        return CLASS_CACHE.computeIfAbsent(className, name -> {
            try {
                return Optional.of(Class.forName(name));
            } catch (ClassNotFoundException | LinkageError e) {
                LOG.debug("{} Class not found: {}", TAG, name);
                return Optional.empty();
            }
        });
    }

    // ── Method invocation ────────────────────────────────────────

    public static <T> Optional<T> invoke(Object obj, String methodName) {
        return invokeExact(obj, methodName, NO_PARAMS, NO_ARGS);
    }

    public static <T> Optional<T> invoke(Object obj, String mcpName, String srgName) {
        Optional<T> result = invokeExact(obj, mcpName, NO_PARAMS, NO_ARGS);
        return result.isPresent() ? result : invokeExact(obj, srgName, NO_PARAMS, NO_ARGS);
    }

    public static <T> Optional<T> invoke(Object obj, String methodName, Object... args) {
        Class<?>[] paramTypes = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) {
            paramTypes[i] = args[i] != null ? args[i].getClass() : Object.class;
        }
        return invokeExact(obj, methodName, paramTypes, args);
    }

    public static <T> Optional<T> invokeInt(Object obj, String methodName, int arg) {
        return invokeExact(obj, methodName, new Class<?>[]{int.class}, arg);
    }

    @SuppressWarnings("unchecked")
    public static <T> Optional<T> invokeExact(Object obj, String methodName,
                                               Class<?>[] paramTypes, Object... args) {
        if (obj == null) return Optional.empty();
        MethodHandle mh = methodHandle(obj.getClass(), methodName, paramTypes);
        if (mh != null) {
            try {
                if (mh.type().parameterCount() == args.length) {
                    return Optional.ofNullable((T) mh.invokeWithArguments(args));
                }
                Object value = switch (args.length) {
                    case 0 -> mh.invoke(obj);
                    case 1 -> mh.invoke(obj, args[0]);
                    case 2 -> mh.invoke(obj, args[0], args[1]);
                    default -> {
                        Object[] all = new Object[args.length + 1];
                        all[0] = obj;
                        System.arraycopy(args, 0, all, 1, args.length);
                        yield mh.invokeWithArguments(all);
                    }
                };
                return Optional.ofNullable((T) value);
            } catch (Throwable e) {
                LOG.debug("{} invoke failed: {}.{}", TAG, obj.getClass().getName(), methodName, e);
                return Optional.empty();
            }
        }
        try {
            Method m = findMethod(obj.getClass(), methodName, paramTypes);
            if (m == null) {
                LOG.debug("{} Method not found: {}.{}", TAG, obj.getClass().getName(), methodName);
                return Optional.empty();
            }
            return Optional.ofNullable((T) m.invoke(obj, args));
        } catch (Exception e) {
            LOG.debug("{} invoke failed: {}.{}", TAG, obj.getClass().getName(), methodName, e);
            return Optional.empty();
        }
    }

    // ── Field access ─────────────────────────────────────────────

    @SuppressWarnings("unchecked")
    public static <T> Optional<T> getField(Object obj, String fieldName) {
        if (obj == null) return Optional.empty();
        MethodHandle mh = getterHandle(obj.getClass(), fieldName);
        if (mh != null) {
            try {
                return Optional.ofNullable((T) mh.invoke(obj));
            } catch (Throwable e) {
                LOG.debug("{} getField failed: {}.{}", TAG, obj.getClass().getName(), fieldName, e);
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    public static OptionalInt getIntField(Object obj, String fieldName) {
        if (obj == null) return OptionalInt.empty();
        MethodHandle mh = getterHandle(obj.getClass(), fieldName);
        if (mh != null) {
            try {
                Object v = mh.invoke(obj);
                if (v instanceof Number n) return OptionalInt.of(n.intValue());
            } catch (Throwable e) {
                LOG.debug("{} getIntField failed: {}.{}", TAG, obj.getClass().getName(), fieldName, e);
            }
        }
        return OptionalInt.empty();
    }

    public static void setField(Object obj, String fieldName, @Nullable Object value) {
        if (obj == null) return;
        MethodHandle mh = setterHandle(obj.getClass(), fieldName);
        if (mh != null) {
            try {
                mh.invoke(obj, value);
                return;
            } catch (Throwable e) {
                LOG.debug("{} setField failed: {}.{}", TAG, obj.getClass().getName(), fieldName, e);
                return;
            }
        }
        LOG.debug("{} setField: field not found {}.{}", TAG, obj.getClass().getName(), fieldName);
    }

    // ── Field & method discovery ─────────────────────────────────

    public static Optional<Field> findField(Class<?> clazz, String name) {
        return CACHE.get(clazz).fields.computeIfAbsent(name, n -> scanField(clazz, n));
    }

    @Nullable
    public static Method findMethod(Class<?> clazz, String name, Class<?>[] paramTypes) {
        Class<?>[] keyParams = paramTypes.length == 0 ? NO_PARAMS : paramTypes;
        return CACHE.get(clazz).methods
                .computeIfAbsent(new MethodKey(name, keyParams), k -> Optional.ofNullable(scanMethod(clazz, k.name, k.params)))
                .orElse(null);
    }

    private static Optional<MethodHandle> resolveGetter(Class<?> clazz, String name) {
        Field f = findField(clazz, name).orElse(null);
        if (f == null) return Optional.empty();
        try {
            return Optional.of(LOOKUP.unreflectGetter(f));
        } catch (IllegalAccessException e) {
            return Optional.empty();
        }
    }

    private static Optional<MethodHandle> resolveSetter(Class<?> clazz, String name) {
        Field f = findField(clazz, name).orElse(null);
        if (f == null) return Optional.empty();
        try {
            return Optional.of(LOOKUP.unreflectSetter(f));
        } catch (IllegalAccessException e) {
            return Optional.empty();
        }
    }

    private static Optional<MethodHandle> resolveInvoker(Class<?> clazz, String name, Class<?>[] params) {
        Method m = findMethod(clazz, name, params);
        if (m == null) return Optional.empty();
        try {
            return Optional.of(LOOKUP.unreflect(m));
        } catch (IllegalAccessException e) {
            return Optional.empty();
        }
    }

    private static Optional<Field> scanField(Class<?> clazz, String name) {
        for (Class<?> scan = clazz; scan != null && scan != Object.class; scan = scan.getSuperclass()) {
            try {
                Field f = scan.getDeclaredField(name);
                f.setAccessible(true);
                return Optional.of(f);
            } catch (NoSuchFieldException ignored) {
            } catch (LinkageError e) {
                LOG.warn("{} Cannot inspect fields for {} without unavailable side-only class: {}",
                        TAG, scan.getName(), e.toString());
                return Optional.empty();
            }
        }
        LOG.debug("{} Field not found in hierarchy: {}.{}", TAG, clazz.getName(), name);
        return Optional.empty();
    }

    @Nullable
    private static Method scanMethod(Class<?> clazz, String name, Class<?>[] paramTypes) {
        for (Class<?> scan : methodHierarchy(clazz)) {
            try {
                Method m = scan.getDeclaredMethod(name, paramTypes);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException e) {
                for (int attempt = 0; attempt < 2; attempt++) {
                    try {
                        Class<?>[] relaxed = relaxParamTypes(paramTypes, attempt == 1);
                        if (relaxed != paramTypes) {
                            Method m = scan.getDeclaredMethod(name, relaxed);
                            m.setAccessible(true);
                            return m;
                        }
                    } catch (NoSuchMethodException ex) {
                        LOG.debug("{} reflection probe failed", TAG, ex);
                    } catch (LinkageError ex) {
                        LOG.warn("{} Cannot inspect relaxed method signature for {}: {}",
                                TAG, scan.getName(), ex.toString());
                        return null;
                    }
                }
            } catch (LinkageError e) {
                LOG.warn("{} Cannot inspect methods for {} without unavailable side-only class: {}",
                        TAG, scan.getName(), e.toString());
                return null;
            }
        }
        Method found = findAssignable(clazz, name, paramTypes);
        if (found != null) return found;
        LOG.debug("{} Method not found in hierarchy: {}.{}({})", TAG, clazz.getName(), name, paramTypes.length);
        return null;
    }

    @Nullable
    private static Method findAssignable(Class<?> clazz, String name, Class<?>[] paramTypes) {
        for (Class<?> scan : methodHierarchy(clazz)) {
            Method[] methods;
            try {
                methods = scan.getDeclaredMethods();
            } catch (LinkageError e) {
                LOG.warn("{} Cannot scan methods for {}: {}", TAG, scan.getName(), e.toString());
                return null;
            }
            for (Method m : methods) {
                if (!m.getName().equals(name)) continue;
                Class<?>[] declared = m.getParameterTypes();
                if (declared.length == paramTypes.length && paramsAssignable(paramTypes, declared)) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        return null;
    }

    private static List<Class<?>> methodHierarchy(Class<?> clazz) {
        LinkedHashSet<Class<?>> hierarchy = new LinkedHashSet<>();
        ArrayDeque<Class<?>> interfaces = new ArrayDeque<>();
        for (Class<?> scan = clazz; scan != null && scan != Object.class; scan = scan.getSuperclass()) {
            hierarchy.add(scan);
            interfaces.addAll(Arrays.asList(scan.getInterfaces()));
        }
        while (!interfaces.isEmpty()) {
            Class<?> type = interfaces.removeFirst();
            if (hierarchy.add(type)) {
                interfaces.addAll(Arrays.asList(type.getInterfaces()));
            }
        }
        return List.copyOf(hierarchy);
    }

    private static boolean paramsAssignable(Class<?>[] actual, Class<?>[] declared) {
        for (int i = 0; i < actual.length; i++) {
            if (!declared[i].isAssignableFrom(actual[i])
                    && !(declared[i].isPrimitive() && unwrap(actual[i]) == declared[i])
                    && !(actual[i].isPrimitive() && wrap(actual[i]) == declared[i])) {
                return false;
            }
        }
        return true;
    }

    private static Class<?>[] relaxParamTypes(Class<?>[] types, boolean unwrap) {
        Class<?>[] result = null;
        for (int i = 0; i < types.length; i++) {
            Class<?> alt = unwrap ? unwrap(types[i]) : wrap(types[i]);
            if (alt != types[i]) {
                if (result == null) result = types.clone();
                result[i] = alt;
            }
        }
        return result != null ? result : types;
    }

    private static Class<?> wrap(Class<?> c) {
        if (c == int.class) return Integer.class;
        if (c == long.class) return Long.class;
        if (c == boolean.class) return Boolean.class;
        if (c == float.class) return Float.class;
        if (c == double.class) return Double.class;
        if (c == byte.class) return Byte.class;
        if (c == short.class) return Short.class;
        if (c == char.class) return Character.class;
        return c;
    }

    private static Class<?> unwrap(Class<?> c) {
        if (c == Integer.class) return int.class;
        if (c == Long.class) return long.class;
        if (c == Boolean.class) return boolean.class;
        if (c == Float.class) return float.class;
        if (c == Double.class) return double.class;
        if (c == Byte.class) return byte.class;
        if (c == Short.class) return short.class;
        if (c == Character.class) return char.class;
        return c;
    }
}
