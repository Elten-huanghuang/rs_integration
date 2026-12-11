package com.huanghuang.rsintegration.api;

import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.ApiStatus;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * 公共 API 内部服务与注册表存储底座。
 *
 * <p>仅依赖 JDK 与 Minecraft 基础值类型，不引用任何非 {@code api} 业务包或上层
 * API 接口，保证公共 API 与内部实现之间的单向依赖。</p>
 */
@ApiStatus.Internal
public final class ApiServiceRegistry {
    private static final Map<Class<?>, Object> SERVICES = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Map<ResourceLocation, Object>> ORDERED_REGISTRIES = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Map<ResourceLocation, Object>> SORTED_REGISTRIES = new ConcurrentHashMap<>();
    private static final Map<Object, Object> MACHINE_GUI_OPENERS = new ConcurrentHashMap<>();
    private static volatile Function<Object, Object> itemRetriever;

    private ApiServiceRegistry() {}

    public static <T> void install(Class<T> type, T implementation) {
        SERVICES.put(Objects.requireNonNull(type, "type"),
                Objects.requireNonNull(implementation, "implementation"));
    }

    public static void clear(Class<?> type) {
        SERVICES.remove(Objects.requireNonNull(type, "type"));
    }

    @SuppressWarnings("unchecked")
    public static <T> Optional<T> get(Class<T> type) {
        Object value = SERVICES.get(Objects.requireNonNull(type, "type"));
        return value == null ? Optional.empty() : Optional.of((T) value);
    }

    /** 按插入顺序注册命名条目（如客户端计划扩展）。 */
    public static boolean registerOrdered(Class<?> bucket, ResourceLocation id, Object entry) {
        Objects.requireNonNull(bucket, "bucket");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(entry, "entry");
        Map<ResourceLocation, Object> map = ORDERED_REGISTRIES.computeIfAbsent(bucket, k -> new LinkedHashMap<>());
        synchronized (map) {
            return map.putIfAbsent(id, entry) == null;
        }
    }

    @SuppressWarnings("unchecked")
    public static <T> Map<ResourceLocation, T> orderedSnapshot(Class<?> bucket, Class<T> valueType) {
        Map<ResourceLocation, Object> map = ORDERED_REGISTRIES.get(bucket);
        if (map == null) return new LinkedHashMap<>();
        synchronized (map) {
            Map<ResourceLocation, T> copy = new LinkedHashMap<>(map.size());
            map.forEach((k, v) -> copy.put(k, valueType.cast(v)));
            return copy;
        }
    }

    /** 按 ID 字典序注册命名条目（如食物源、材料源、取物后备处理器）。 */
    public static boolean registerSorted(Class<?> bucket, ResourceLocation id, Object entry) {
        Objects.requireNonNull(bucket, "bucket");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(entry, "entry");
        Map<ResourceLocation, Object> map = SORTED_REGISTRIES.computeIfAbsent(bucket, k -> new TreeMap<>());
        synchronized (map) {
            return map.putIfAbsent(id, entry) == null;
        }
    }

    @SuppressWarnings("unchecked")
    public static <T> Map<ResourceLocation, T> sortedSnapshot(Class<?> bucket, Class<T> valueType) {
        Map<ResourceLocation, Object> map = SORTED_REGISTRIES.get(bucket);
        if (map == null) return new TreeMap<>();
        synchronized (map) {
            Map<ResourceLocation, T> copy = new TreeMap<>();
            map.forEach((k, v) -> copy.put(k, valueType.cast(v)));
            return copy;
        }
    }

    public static Map<Object, Object> machineGuiOpeners() {
        return Collections.unmodifiableMap(MACHINE_GUI_OPENERS);
    }

    public static boolean registerMachineGuiOpener(Object type, Object opener) {
        return MACHINE_GUI_OPENERS.putIfAbsent(
                Objects.requireNonNull(type, "type"),
                Objects.requireNonNull(opener, "opener")) == null;
    }

    public static void installItemRetriever(Function<Object, Object> retriever) {
        itemRetriever = Objects.requireNonNull(retriever, "retriever");
    }

    @Nullable
    public static Object retrieveItem(Object request) {
        Function<Object, Object> handler = itemRetriever;
        if (handler == null) return null;
        return handler.apply(Objects.requireNonNull(request, "request"));
    }
}
