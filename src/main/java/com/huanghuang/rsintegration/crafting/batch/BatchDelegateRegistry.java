package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.registry.ModType;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Maps {@link ModType} instances to {@link IBatchDelegate} factories so {@link ModType}
 * remains a pure identity/classification registry without execution dependencies.
 */
public final class BatchDelegateRegistry {
    private static final Map<String, Supplier<IBatchDelegate>> FACTORIES = new ConcurrentHashMap<>();
    private static final Map<String, Supplier<IBatchDelegate>> INFER_FACTORIES = new ConcurrentHashMap<>();

    static {
        registerDelegate(ModType.GENERIC, GenericBatchDelegate::new);
        registerDelegate(ModType.FLUID_CONTAINER, HandlerVirtualExchangeBatchDelegate::new);
        registerDelegate(ModType.CUSTOM_GUI, GenericBatchDelegate::new);
    }

    private BatchDelegateRegistry() {}

    public static ModType register(String id, String[] recipePrefixes,
                                   String[] blockKeyKeywords,
                                   String[] blockKeyPrefixes,
                                   Supplier<IBatchDelegate> delegateFactory) {
        return register(id, recipePrefixes, blockKeyKeywords, blockKeyPrefixes, delegateFactory, null);
    }

    public static ModType register(String id, String[] recipePrefixes,
                                   String[] blockKeyKeywords,
                                   String[] blockKeyPrefixes,
                                   Supplier<IBatchDelegate> delegateFactory,
                                   @Nullable Supplier<IBatchDelegate> inferDelegateFactory) {
        ModType type = ModType.register(id, recipePrefixes, blockKeyKeywords, blockKeyPrefixes);
        registerDelegate(type, delegateFactory, inferDelegateFactory);
        return type;
    }

    public static ModType registerVirtual(String id, String[] recipePrefixes,
                                          Supplier<IBatchDelegate> delegateFactory) {
        ModType type = ModType.registerVirtual(id, recipePrefixes);
        registerDelegate(type, delegateFactory);
        return type;
    }

    public static void registerDelegate(ModType type, Supplier<IBatchDelegate> delegateFactory) {
        registerDelegate(type, delegateFactory, null);
    }

    public static void registerDelegate(ModType type, @Nullable Supplier<IBatchDelegate> delegateFactory,
                                        @Nullable Supplier<IBatchDelegate> inferDelegateFactory) {
        Objects.requireNonNull(type, "type");
        if (delegateFactory != null) {
            FACTORIES.put(type.id(), delegateFactory);
        } else {
            FACTORIES.remove(type.id());
        }
        if (inferDelegateFactory != null) {
            INFER_FACTORIES.put(type.id(), inferDelegateFactory);
        } else {
            INFER_FACTORIES.remove(type.id());
        }
    }

    @Nullable
    public static IBatchDelegate createDelegate(@Nullable ModType type) {
        if (type == null) return null;
        Supplier<IBatchDelegate> factory = FACTORIES.get(type.id());
        return factory != null ? factory.get() : null;
    }

    @Nullable
    public static IBatchDelegate createInferDelegate(@Nullable ModType type) {
        if (type == null) return null;
        Supplier<IBatchDelegate> infer = INFER_FACTORIES.get(type.id());
        if (infer != null) return infer.get();
        return createDelegate(type);
    }

    @SuppressWarnings("unchecked")
    public static Supplier<IBatchDelegate> delegateSupplier(String className) {
        return () -> {
            try {
                Class<? extends IBatchDelegate> clazz =
                        (Class<? extends IBatchDelegate>) Class.forName(className);
                return clazz.getDeclaredConstructor().newInstance();
            } catch (Exception | LinkageError e) {
                RsiCore.LOGGER.error("[RSI] Failed to load delegate class '{}'", className, e);
                return null;
            }
        };
    }
}
