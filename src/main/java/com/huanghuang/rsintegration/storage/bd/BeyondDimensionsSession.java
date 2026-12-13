package com.huanghuang.rsintegration.storage.bd;
import com.huanghuang.rsintegration.reflection.probes.BeyondDimensionsReflection;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import java.lang.reflect.Method;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.huanghuang.rsintegration.storage.*;
import com.huanghuang.rsintegration.core.RsiItems;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraftforge.fluids.FluidStack;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.core.RsiCore;
import java.util.Optional;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

public final class BeyondDimensionsSession implements StorageSession {
    static {
        registerFactory();
    }

    static void registerFactory() {
        BeyondDimensionsReflection.registerSessionFactory(BeyondDimensionsSession::new);
    }

    private static final String ISTACK_KEY_CLASS = "com.wintercogs.beyonddimensions.api.storage.key.IStackKey";
    private static final ClassValue<NetworkMethods> NETWORK_METHODS = new ClassValue<>() {
        @Override
        protected NetworkMethods computeValue(Class<?> type) {
            return new NetworkMethods(findMethod(type, "getUnifiedStorage"), findMethod(type, "getId"));
        }
    };
    private static final ClassValue<StorageMethods> STORAGE_METHODS = new ClassValue<>() {
        @Override
        protected StorageMethods computeValue(Class<?> type) {
            Class<?> stackKeyType = resolveStackKeyClass(type.getClassLoader());
            Method extract = stackKeyType == null ? null
                    : findMethod(type, "extract", stackKeyType, long.class, boolean.class, boolean.class);
            Method insert = stackKeyType == null ? null
                    : findMethod(type, "insert", stackKeyType, long.class, boolean.class);
            return new StorageMethods(findMethod(type, "getStorage"), stackKeyType, extract, insert);
        }
    };

    private record NetworkMethods(Method getUnifiedStorage, Method getId) {}

    private record StorageMethods(Method getStorage, Class<?> keyType, Method extract, Method insert) {
        void checkKey(Object key) {
            // 同名接口可能来自不同加载器。参数不匹配时尚未调用原生存储，不能记作写入结果未知。
            if (keyType == null || !keyType.isInstance(key)) {
                throw new IllegalArgumentException("次元存储键与后端接口不匹配");
            }
        }
    }

    private static Class<?> resolveStackKeyClass(ClassLoader loader) {
        try {
            return Class.forName(ISTACK_KEY_CLASS, false, loader);
        } catch (ClassNotFoundException | LinkageError ignored) {
            try {
                return Class.forName(ISTACK_KEY_CLASS);
            } catch (ClassNotFoundException | LinkageError fallbackIgnored) {
                return null;
            }
        }
    }

    private static Method findMethod(Class<?> type, String name, Class<?>... params) {
        try {
            return type.getMethod(name, params);
        } catch (NoSuchMethodException | LinkageError ignored) {
            return null;
        }
    }

    private static Method requireMethod(Method cached, Class<?> owner, String name) throws NoSuchMethodException {
        if (cached == null) throw new NoSuchMethodException(owner.getName() + "." + name);
        return cached;
    }

    private static final Cache<String, Boolean> SKIPPED_ITEM_WARNINGS = CacheBuilder.newBuilder()
            .maximumSize(256).expireAfterWrite(1, TimeUnit.MINUTES).build();
    private final Object network;
    private final StorageReference reference;
    /** 仅在单次同步提取作用域内复用的快照。 */
    private ExtractionSnapshotScope extractionSnapshotScope;

    private static final class ExtractionSnapshotScope {
        private final ServerPlayer player;
        private StorageSnapshotResult snapshot;

        private ExtractionSnapshotScope(ServerPlayer player) {
            this.player = player;
        }
    }

    BeyondDimensionsSession(Object network, StorageReference reference) {
        this.network = Objects.requireNonNull(network, "network");
        this.reference = Objects.requireNonNull(reference, "reference");
    }
    @Override public StorageReference reference() { return reference; }
    @Override public boolean isAvailable() {
        try {
            return BeyondDimensionsReflection.isCurrentNetwork(network, reference.networkId());
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }
    @Override public Set<StorageCapability> capabilities() {
        return Set.of(StorageCapability.ITEM_STORAGE, StorageCapability.FLUID_STORAGE);
    }
    @Override public StorageItemKey itemKey(ItemStack stack) {
        return BeyondDimensionsItemKeys.fromStack(reference.backendId(), stack);
    }

    @Override
    public Optional<StorageItemSubscription> subscribeItemChanges(
            StorageItemChangeListener listener) {
        Objects.requireNonNull(listener, "listener");
        try {
            Object nativeStorage = storage();
            return Optional.of(BeyondDimensionsReflection.subscribeItemChanges(
                    network, nativeStorage, reference.networkId(), listener));
        } catch (Exception | LinkageError failure) {
            RsiCore.LOGGER.debug(
                    "[RSI-JEI] BD item subscription unavailable", failure);
            return Optional.empty();
        }
    }

    private Object storage() throws Exception {
        Method method = requireMethod(NETWORK_METHODS.get(network.getClass()).getUnifiedStorage(),
                network.getClass(), "getUnifiedStorage");
        return method.invoke(network);
    }

    @Override public StorageSnapshotResult snapshotItems(ServerPlayer player) {
        return snapshotItems(player, null);
    }

    @Override public StorageSnapshotResult snapshotItems(ServerPlayer player, Set<Item> itemTypes) {
        StorageThreadGuard.requireServerThread(player);
        StoragePermissionResult permission = checkPermission(player, StoragePermission.VIEW);
        if (!permission.allowedAccess()) return snapshotFailure(permission);
        try {
            Object nativeStorage = storage();
            Method getStorage = requireMethod(STORAGE_METHODS.get(nativeStorage.getClass()).getStorage(),
                    nativeStorage.getClass(), "getStorage");
            Object list = getStorage.invoke(nativeStorage);
            return StorageSnapshotResult.success(readSnapshot(reference.backendId(), list, itemTypes,
                    (stack, failure) -> warnSkippedItem(player, stack, failure)));
        } catch (Exception | LinkageError e) {
            RsiCore.LOGGER.warn(
                    "[RSI-Storage] BD item snapshot failed player={} network={} cause={}",
                    player.getGameProfile().getName(), reference.networkId(), e.toString());
            return StorageSnapshotResult.failure(StorageSnapshotStatus.FAILED,
                    StorageDiagnosticCode.BACKEND_EXCEPTION);
        }
    }

    static StorageSnapshot readSnapshot(StorageBackendId backendId, Object nativeEntries,
                                        Set<Item> itemTypes,
                                        BiConsumer<ItemStack, IllegalArgumentException> skipped) throws Exception {
        StorageSnapshot items = readItemSnapshot(backendId, nativeEntries, itemTypes, skipped);
        if (!RsiItems.ALCHEMIST_INK_FLUID.isPresent()
                || itemTypes != null && !itemTypes.contains(RsiItems.ALCHEMIST_INK_FLUID.get())) return items;
        return withFluids(items, nativeEntries, RsiItems.ALCHEMIST_INK_FLUID.get());
    }

    static StorageSnapshot withFluids(StorageSnapshot items, Object nativeEntries, Item tokenItem) throws Exception {
        List<StoredItem> combined = new ArrayList<>(items.items());
        for (Object entry : (Iterable<?>) nativeEntries) {
            Object key = BeyondDimensionsReflection.key(entry);
            if (!BeyondDimensionsReflection.isFluidKey(key)) continue;
            long amount = BeyondDimensionsReflection.amount(entry);
            FluidStack fluid = BeyondDimensionsReflection.fluidStack(key);
            if (amount <= 0 || fluid.isEmpty()) continue;
            // mB 总量只从 KeyAmount 的 long 字段读取，不能再乘只读堆叠的数量。
            fluid.setAmount(1);
            ItemStack token = FluidTokenItem.token(tokenItem, fluid);
            combined.add(new StoredItem(BeyondDimensionsItemKeys.fromStack(items.backendId(), token), amount));
        }
        return new StorageSnapshot(items.backendId(), combined);
    }

    static StorageSnapshot readItemSnapshot(StorageBackendId backendId, Object nativeEntries,
                                           BiConsumer<ItemStack, IllegalArgumentException> skipped) throws Exception {
        return readItemSnapshot(backendId, nativeEntries, null, skipped);
    }

    static StorageSnapshot readItemSnapshot(StorageBackendId backendId, Object nativeEntries,
                                           Set<Item> itemTypes,
                                           BiConsumer<ItemStack, IllegalArgumentException> skipped) throws Exception {
        if (!(nativeEntries instanceof Iterable<?> values)) {
            throw new IllegalArgumentException("BD storage did not return iterable entries");
        }
        List<StoredItem> items = new ArrayList<>();
        for (Object value : values) {
            Object key = BeyondDimensionsReflection.key(value);
            if (!BeyondDimensionsReflection.isItemKey(key)) continue;
            ItemStack stack = BeyondDimensionsReflection.keyStack(key, itemTypes);
            long amount = BeyondDimensionsReflection.amount(value);
            if (stack.isEmpty() || amount <= 0) continue;
            StorageItemKey itemKey;
            try {
                itemKey = BeyondDimensionsItemKeys.fromStack(backendId, stack);
            } catch (IllegalArgumentException failure) {
                // 仅跳过无法表示的物品键，不改动原生物品 NBT。
                skipped.accept(stack, failure);
                continue;
            }
            items.add(new StoredItem(itemKey, amount));
        }
        return new StorageSnapshot(backendId, items);
    }

    private void warnSkippedItem(ServerPlayer player, ItemStack stack, IllegalArgumentException failure) {
        var itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        String warningKey = reference.backendId() + ":" + reference.networkId() + ":" + itemId;
        if (SKIPPED_ITEM_WARNINGS.asMap().putIfAbsent(warningKey, Boolean.TRUE) != null) return;
        RsiCore.LOGGER.warn(
                "[RSI-Storage] BD snapshot skipped unsupported item player={} network={} item={} cause={}; "
                        + "native item unchanged, other items remain available (once per minute per network/item)",
                player.getGameProfile().getName(), reference.networkId(), itemId, failure.toString());
    }

    @Override public StoragePermissionResult checkPermission(ServerPlayer player, StoragePermission permission) {
        StorageThreadGuard.requireServerThread(player);
        try {
            if (!BeyondDimensionsReflection.isCurrentNetwork(network, reference.networkId())) {
                return StoragePermissionResult.unavailable();
            }
            Method getId = requireMethod(NETWORK_METHODS.get(network.getClass()).getId(),
                    network.getClass(), "getId");
            int networkId = ((Number) getId.invoke(network)).intValue();
            return (BeyondDimensionsReflection.hasPlayerAccess(network, player)
                    || BeyondDimensionsReflection.hasBoundNetworkItem(player, networkId))
                    ? StoragePermissionResult.allowed() : StoragePermissionResult.denied();
        } catch (Exception | LinkageError e) {
            return StoragePermissionResult.failed(StorageDiagnosticCode.PERMISSION_CHECK_FAILED);
        }
    }

    @Override public StorageOperationResult extractExact(ServerPlayer player, StorageItemKey key, long amount, boolean simulate) {
        return extractNative(player, key, amount, simulate, false);
    }

    @Override public StorageOperationResult extractMatching(ServerPlayer player, Ingredient ingredient, long amount, boolean simulate) {
        return withExtractionSnapshotScope(player,
                () -> extractMatchingInScope(player, ingredient, amount, simulate));
    }

    private StorageOperationResult extractMatchingInScope(ServerPlayer player, Ingredient ingredient,
                                                          long amount, boolean simulate) {
        if (amount < 0) throw new IllegalArgumentException("amount must not be negative");
        if (amount == 0) return StorageOperationResult.extracted(mode(simulate), 0, List.of());
        StorageSnapshotResult snapshot;
        try {
            snapshot = snapshotForExtraction(player, extractionItemTypes(ingredient));
        } catch (RuntimeException | LinkageError failure) {
            return StorageOperationResult.failedExtraction(mode(simulate), amount,
                    StorageOperationStatus.FAILED, List.of(), List.of(),
                    StorageDiagnosticCode.INGREDIENT_MATCH_FAILED);
        }
        if (!snapshot.successful()) return StorageOperationResult.failedExtraction(mode(simulate), amount,
                snapshot.status() == StorageSnapshotStatus.DENIED ? StorageOperationStatus.DENIED
                        : snapshot.status() == StorageSnapshotStatus.UNAVAILABLE ? StorageOperationStatus.UNAVAILABLE
                        : StorageOperationStatus.FAILED,
                List.of(), List.of(), snapshot.diagnosticCode());
        StorageSnapshot.MatchResult match = snapshot.snapshot().orElseThrow().match(ingredient);
        if (match.status() == StorageSnapshot.MatchStatus.EMPTY_INGREDIENT) {
            return StorageOperationResult.failedExtraction(mode(simulate), amount,
                    StorageOperationStatus.INVALID_REQUEST, List.of(), List.of());
        }
        if (!match.successful()) {
            return StorageOperationResult.failedExtraction(mode(simulate), amount,
                    StorageOperationStatus.FAILED, List.of(), List.of(), match.diagnosticCode());
        }
        List<ItemStack> result = new ArrayList<>();
        long remaining = amount;
        for (StoredItem item : match.items()) {
            if (remaining <= 0) break;
            StorageOperationResult extracted = extractExact(player, item.key(), Math.min(remaining, item.amount()), simulate);
            result.addAll(extracted.extractedStacks());
            long transferred = extracted.transferredAmount().orElse(0);
            remaining -= transferred;
            if (extracted.status() != StorageOperationStatus.SUCCESS
                    && extracted.status() != StorageOperationStatus.PARTIAL
                    && extracted.status() != StorageOperationStatus.NOT_FOUND) {
                return extracted.status() == StorageOperationStatus.INDETERMINATE
                        ? StorageOperationResult.indeterminateExtraction(amount, result,
                        extracted.recoveryStacks(), extracted.diagnosticCode())
                        : StorageOperationResult.failedExtraction(mode(simulate), amount,
                        extracted.status(), result, extracted.recoveryStacks(),
                        extracted.diagnosticCode());
            }
        }
        return StorageOperationResult.extracted(mode(simulate), amount, result);
    }

    static Set<Item> extractionItemTypes(Ingredient ingredient) {
        return IngredientMatcher.itemTypesForMatching(ingredient);
    }

    private StorageSnapshotResult snapshotForExtraction(ServerPlayer player, Set<Item> itemTypes) {
        ExtractionSnapshotScope scope = extractionSnapshotScope;
        if (scope == null || scope.player != player) return snapshotItems(player, itemTypes);
        if (scope.snapshot == null) scope.snapshot = snapshotItems(player, itemTypes);
        return scope.snapshot;
    }

    private <T> T withExtractionSnapshotScope(ServerPlayer player, Supplier<T> action) {
        ExtractionSnapshotScope previous = extractionSnapshotScope;
        // 嵌套匹配可能需要外层快照未覆盖的物品类型。
        ExtractionSnapshotScope scope = new ExtractionSnapshotScope(player);
        extractionSnapshotScope = scope;
        try {
            return action.get();
        } finally {
            // 真实提取可能已改变原生存储状态，不能让该快照越出本次同步操作边界。
            scope.snapshot = null;
            extractionSnapshotScope = previous;
        }
    }

    private StorageOperationResult extractNative(ServerPlayer player, StorageItemKey key, long amount, boolean simulate, boolean fuzzy) {
        StorageThreadGuard.requireServerThread(player);
        if (amount < 0) throw new IllegalArgumentException("amount must not be negative");
        if (amount > Integer.MAX_VALUE) return StorageOperationResult.failedExtraction(mode(simulate), amount,
                StorageOperationStatus.UNAVAILABLE, List.of(), List.of());
        if (!reference.backendId().equals(key.backendId())) return StorageOperationResult.failedExtraction(mode(simulate), amount, StorageOperationStatus.INVALID_REQUEST, List.of(), List.of());
        StoragePermissionResult permission = checkPermission(player, StoragePermission.EXTRACT);
        if (!permission.allowedAccess()) return permissionFailureExtraction(mode(simulate), amount, permission);
        Object nativeKey;
        Object nativeStorage;
        Method extract;
        try {
            nativeStorage = storage();
            StorageItemKey storedKey = snapshotForExtraction(player,
                    Set.of(BuiltInRegistries.ITEM.get(key.itemType()))).snapshot()
                    .map(snapshot -> storedPayloadKey(snapshot, key))
                    .orElse(key);
            ItemStack template = ItemStack.of(storedKey.backendPayload());
            nativeKey = FluidTokenItem.isToken(template)
                    ? BeyondDimensionsReflection.fluidKey(FluidTokenItem.fluid(template))
                    : BeyondDimensionsReflection.itemKey(template);
            StorageMethods methods = STORAGE_METHODS.get(nativeStorage.getClass());
            extract = requireMethod(methods.extract(), nativeStorage.getClass(), "extract");
            methods.checkKey(nativeKey);
        } catch (Exception | LinkageError e) {
            return StorageOperationResult.failedExtraction(mode(simulate), amount,
                    StorageOperationStatus.FAILED, List.of(), List.of(),
                    StorageDiagnosticCode.BACKEND_EXCEPTION);
        }
        try {
            Object got = extract.invoke(nativeStorage, nativeKey, amount, simulate, fuzzy);
            long transferred = BeyondDimensionsReflection.amount(got);
            if (transferred < 0 || transferred > amount) {
                return simulate
                        ? StorageOperationResult.failedExtraction(mode(simulate), amount,
                        StorageOperationStatus.INVALID_RESPONSE, List.of(), List.of(),
                        StorageDiagnosticCode.INVALID_NATIVE_RESPONSE)
                        : StorageOperationResult.indeterminateExtraction(amount, List.of(), List.of(),
                        StorageDiagnosticCode.INVALID_NATIVE_RESPONSE);
            }
            if (transferred > Integer.MAX_VALUE) {
                return simulate
                        ? StorageOperationResult.failedExtraction(mode(simulate), amount,
                        StorageOperationStatus.UNAVAILABLE, List.of(), List.of(),
                        StorageDiagnosticCode.NATIVE_LIMIT_EXCEEDED)
                        : StorageOperationResult.indeterminateExtraction(amount, List.of(), List.of(),
                        StorageDiagnosticCode.NATIVE_LIMIT_EXCEEDED);
            }
            ItemStack template = transferred <= 0 ? ItemStack.EMPTY
                    : nativeStack(BeyondDimensionsReflection.key(got), key.displayStack());
            if (transferred > 0 && (template.isEmpty() || !key.equals(itemKey(template)))) {
                List<ItemStack> recovery = template.isEmpty() ? List.of() : split(template, transferred);
                return simulate
                        ? StorageOperationResult.failedExtraction(mode(simulate), amount,
                        StorageOperationStatus.INVALID_RESPONSE, List.of(), recovery,
                        StorageDiagnosticCode.INVALID_NATIVE_RESPONSE)
                        : StorageOperationResult.indeterminateExtraction(amount, List.of(), recovery,
                        StorageDiagnosticCode.INVALID_NATIVE_RESPONSE);
            }
            List<ItemStack> out = split(template, transferred);
            return StorageOperationResult.extracted(mode(simulate), amount, out);
        } catch (Exception | LinkageError e) {
            return simulate
                    ? StorageOperationResult.failedExtraction(mode(simulate), amount,
                    StorageOperationStatus.FAILED, List.of(), List.of(),
                    StorageDiagnosticCode.BACKEND_EXCEPTION)
                    : StorageOperationResult.indeterminateExtraction(amount, List.of(), List.of(),
                    StorageDiagnosticCode.NATIVE_OPERATION_FAILED_AFTER_MUTATION);
        }
    }

    @Override public StorageOperationResult insert(ServerPlayer player, ItemStack stack, boolean simulate) {
        StorageThreadGuard.requireServerThread(player);
        if (stack.isEmpty()) return StorageOperationResult.inserted(mode(simulate), ItemStack.EMPTY, ItemStack.EMPTY);
        StoragePermissionResult permission = checkPermission(player, StoragePermission.INSERT);
        if (!permission.allowedAccess()) return permissionFailureInsert(mode(simulate), stack, permission);
        Object nativeKey;
        Object storage;
        Method insert;
        try {
            storage = storage();
            nativeKey = FluidTokenItem.isToken(stack)
                    ? BeyondDimensionsReflection.fluidKey(FluidTokenItem.fluid(stack))
                    : BeyondDimensionsReflection.itemKey(stack);
            StorageMethods methods = STORAGE_METHODS.get(storage.getClass());
            insert = requireMethod(methods.insert(), storage.getClass(), "insert");
            methods.checkKey(nativeKey);
        } catch (Exception | LinkageError e) {
            return StorageOperationResult.failedInsert(mode(simulate), stack,
                    StorageOperationStatus.FAILED, StorageDiagnosticCode.BACKEND_EXCEPTION);
        }
        try {
            Object remainder = insert.invoke(storage, nativeKey, (long) stack.getCount(), simulate);
            long left = BeyondDimensionsReflection.amount(remainder);
            if (left < 0 || left > stack.getCount()) {
                return simulate
                        ? StorageOperationResult.failedInsert(mode(simulate), stack,
                        StorageOperationStatus.INVALID_RESPONSE, StorageDiagnosticCode.INVALID_NATIVE_RESPONSE)
                        : StorageOperationResult.indeterminateInsert(stack,
                        StorageDiagnosticCode.INVALID_NATIVE_RESPONSE);
            }
            if (left > 0) {
                ItemStack remainderStack = nativeStack(
                        BeyondDimensionsReflection.key(remainder), stack);
                if (remainderStack.isEmpty() || !itemKey(stack).equals(itemKey(remainderStack))) {
                    return simulate
                            ? StorageOperationResult.failedInsert(mode(simulate), stack,
                            StorageOperationStatus.INVALID_RESPONSE, StorageDiagnosticCode.INVALID_NATIVE_RESPONSE)
                            : StorageOperationResult.indeterminateInsert(stack,
                            StorageDiagnosticCode.INVALID_NATIVE_RESPONSE);
                }
                return StorageOperationResult.inserted(mode(simulate), stack,
                        remainderStack.copyWithCount((int) left), (a, b) -> itemKey(a).equals(itemKey(b)));
            }
            return StorageOperationResult.inserted(mode(simulate), stack, ItemStack.EMPTY);
        } catch (Exception | LinkageError e) {
            return simulate
                    ? StorageOperationResult.failedInsert(mode(simulate), stack,
                    StorageOperationStatus.FAILED, StorageDiagnosticCode.BACKEND_EXCEPTION)
                    : StorageOperationResult.indeterminateInsert(stack,
                    StorageDiagnosticCode.NATIVE_OPERATION_FAILED_AFTER_MUTATION);
        }
    }

    @Override
    public StorageFluidSnapshotResult snapshotFluids(ServerPlayer player) {
        StorageThreadGuard.requireServerThread(player);
        StoragePermissionResult permission = checkPermission(
                player, StoragePermission.VIEW);
        if (!permission.allowedAccess()) {
            return switch (permission.status()) {
                case DENIED -> StorageFluidSnapshotResult.failure(
                        StorageSnapshotStatus.DENIED);
                case UNAVAILABLE -> StorageFluidSnapshotResult.failure(
                        StorageSnapshotStatus.UNAVAILABLE);
                case FAILED -> StorageFluidSnapshotResult.failure(
                        StorageSnapshotStatus.FAILED,
                        permission.diagnosticCode());
                case ALLOWED -> throw new IllegalStateException(
                        "allowed permission cannot be a failure");
            };
        }
        try {
            Object nativeStorage = storage();
            Method getStorage = requireMethod(STORAGE_METHODS.get(nativeStorage.getClass()).getStorage(),
                    nativeStorage.getClass(), "getStorage");
            Object entries = getStorage.invoke(nativeStorage);
            List<StoredFluid> fluids = new ArrayList<>();
            for (Object entry : (Iterable<?>) entries) {
                Object key = BeyondDimensionsReflection.key(entry);
                if (!BeyondDimensionsReflection.isFluidKey(key)) continue;
                long amount = BeyondDimensionsReflection.amount(entry);
                if (amount <= 0L) continue;
                FluidStack stack = BeyondDimensionsReflection.fluidStack(key);
                if (stack.isEmpty()) continue;
                stack.setAmount(1);
                fluids.add(new StoredFluid(
                        StorageFluidKey.fromStack(reference.backendId(), stack),
                        amount
                ));
            }
            return StorageFluidSnapshotResult.success(
                    new StorageFluidSnapshot(reference.backendId(), fluids));
        } catch (Exception | LinkageError failure) {
            RsiCore.LOGGER.warn(
                    "[RSI-Storage] BD fluid snapshot failed player={} network={} cause={}",
                    player.getGameProfile().getName(),
                    reference.networkId(),
                    failure.toString()
            );
            return StorageFluidSnapshotResult.failure(
                    StorageSnapshotStatus.FAILED,
                    StorageDiagnosticCode.BACKEND_EXCEPTION
            );
        }
    }

    @Override
    public StorageFluidOperationResult extractFluidExact(
            ServerPlayer player,
            StorageFluidKey key,
            long amount,
            boolean simulate
    ) {
        StorageThreadGuard.requireServerThread(player);
        Objects.requireNonNull(key, "key");
        if (amount < 0L) {
            throw new IllegalArgumentException("amount must not be negative");
        }
        if (!reference.backendId().equals(key.backendId())) {
            return StorageFluidOperationResult.failedExtraction(
                    mode(simulate), amount,
                    StorageOperationStatus.INVALID_REQUEST,
                    List.of(), List.of(), StorageDiagnosticCode.NONE);
        }
        StoragePermissionResult permission = checkPermission(
                player, StoragePermission.EXTRACT);
        if (!permission.allowedAccess()) {
            return StorageFluidOperationResult.failedExtraction(
                    mode(simulate), amount,
                    toOperationStatus(permission),
                    List.of(), List.of(), permission.diagnosticCode());
        }
        try {
            Object nativeStorage = storage();
            Object nativeKey = BeyondDimensionsReflection.fluidKey(
                    key.toStack(1));
            StorageMethods methods = STORAGE_METHODS.get(nativeStorage.getClass());
            Method extract = requireMethod(methods.extract(), nativeStorage.getClass(), "extract");
            methods.checkKey(nativeKey);
            // 先限制实际扣量，保证取出的每一份流体都能放进有界回执。
            long request = Math.min(amount, StorageFluidChunks.MAX_AMOUNT_PER_CALL);
            Object got = extract.invoke(
                    nativeStorage, nativeKey, request, simulate, false);
            long transferred = BeyondDimensionsReflection.amount(got);
            if (transferred < 0L || transferred > request) {
                return StorageFluidOperationResult.failedExtraction(
                        mode(simulate), amount,
                        StorageOperationStatus.INVALID_RESPONSE,
                        List.of(), List.of(),
                        StorageDiagnosticCode.INVALID_NATIVE_RESPONSE);
            }
            if (transferred == 0L) {
                return StorageFluidOperationResult.extracted(
                        mode(simulate), amount, List.of());
            }
            FluidStack fluid = BeyondDimensionsReflection.fluidStack(
                    BeyondDimensionsReflection.key(got));
            StorageFluidKey actual = StorageFluidKey.fromStack(
                    reference.backendId(), fluid);
            List<FluidStack> extracted = StorageFluidChunks.split(fluid, transferred);
            if (!key.equals(actual)) {
                return StorageFluidOperationResult.failedExtraction(
                        mode(simulate), amount,
                        StorageOperationStatus.INVALID_RESPONSE,
                        List.of(), extracted,
                        StorageDiagnosticCode.INVALID_NATIVE_RESPONSE);
            }
            return StorageFluidOperationResult.extracted(
                    mode(simulate), amount, extracted);
        } catch (Exception | LinkageError failure) {
            return StorageFluidOperationResult.failedExtraction(
                    mode(simulate), amount,
                    StorageOperationStatus.FAILED,
                    List.of(), List.of(),
                    StorageDiagnosticCode.BACKEND_EXCEPTION);
        }
    }

    @Override
    public StorageFluidOperationResult insertFluid(
            ServerPlayer player,
            FluidStack stack,
            boolean simulate
    ) {
        StorageThreadGuard.requireServerThread(player);
        if (stack == null || stack.isEmpty()) {
            return StorageFluidOperationResult.inserted(
                    mode(simulate), FluidStack.EMPTY, FluidStack.EMPTY);
        }
        StoragePermissionResult permission = checkPermission(
                player, StoragePermission.INSERT);
        if (!permission.allowedAccess()) {
            return StorageFluidOperationResult.failedInsert(
                    mode(simulate), stack,
                    toOperationStatus(permission),
                    permission.diagnosticCode());
        }
        Object nativeStorage;
        Object nativeKey;
        Method insert;
        try {
            nativeStorage = storage();
            FluidStack template = stack.copy();
            template.setAmount(1);
            nativeKey = BeyondDimensionsReflection.fluidKey(template);
            StorageMethods methods = STORAGE_METHODS.get(nativeStorage.getClass());
            insert = requireMethod(methods.insert(), nativeStorage.getClass(), "insert");
            methods.checkKey(nativeKey);
        } catch (Exception | LinkageError failure) {
            return StorageFluidOperationResult.failedInsert(mode(simulate), stack,
                    StorageOperationStatus.FAILED, StorageDiagnosticCode.BACKEND_EXCEPTION);
        }
        try {
            Object remainderValue = insert.invoke(
                    nativeStorage, nativeKey, (long) stack.getAmount(), simulate);
            long remaining = BeyondDimensionsReflection.amount(remainderValue);
            if (remaining < 0L || remaining > stack.getAmount()) {
                return failedFluidInsertAfterCall(stack, simulate, StorageOperationStatus.INVALID_RESPONSE,
                        StorageDiagnosticCode.INVALID_NATIVE_RESPONSE);
            }
            FluidStack remainder = FluidStack.EMPTY;
            if (remaining > 0L) {
                remainder = BeyondDimensionsReflection.fluidStack(
                        BeyondDimensionsReflection.key(remainderValue));
                remainder.setAmount((int) remaining);
                StorageFluidKey requested = StorageFluidKey.fromStack(
                        reference.backendId(), stack);
                StorageFluidKey actual = StorageFluidKey.fromStack(
                        reference.backendId(), remainder);
                if (!requested.equals(actual)) {
                    return failedFluidInsertAfterCall(stack, simulate, StorageOperationStatus.INVALID_RESPONSE,
                            StorageDiagnosticCode.INVALID_NATIVE_RESPONSE);
                }
            }
            return StorageFluidOperationResult.inserted(
                    mode(simulate), stack, remainder);
        } catch (Exception | LinkageError failure) {
            return failedFluidInsertAfterCall(stack, simulate, StorageOperationStatus.FAILED,
                    simulate ? StorageDiagnosticCode.BACKEND_EXCEPTION
                            : StorageDiagnosticCode.NATIVE_OPERATION_FAILED_AFTER_MUTATION);
        }
    }

    private static StorageFluidOperationResult failedFluidInsertAfterCall(
            FluidStack stack, boolean simulate, StorageOperationStatus status, StorageDiagnosticCode code) {
        return simulate ? StorageFluidOperationResult.failedInsert(mode(true), stack, status, code)
                : StorageFluidOperationResult.indeterminateInsert(stack, code);
    }

    private static ItemStack nativeStack(Object nativeKey, ItemStack template) throws Exception {
        return FluidTokenItem.isToken(template)
                ? FluidTokenItem.token(template.getItem(), BeyondDimensionsReflection.fluidStack(nativeKey))
                : BeyondDimensionsReflection.keyStack(nativeKey);
    }

    private static List<ItemStack> split(ItemStack template, long amount) {
        if (template.isEmpty() || amount <= 0) return List.of();
        List<ItemStack> stacks = new ArrayList<>();
        long remaining = amount;
        while (remaining > 0) {
            int count = (int) Math.min(Integer.MAX_VALUE, remaining);
            stacks.add(template.copyWithCount(count));
            remaining -= count;
        }
        return stacks;
    }

    static StorageItemKey storedPayloadKey(StorageSnapshot snapshot, StorageItemKey requested) {
        for (StoredItem item : snapshot.items()) {
            StorageItemKey candidate = item.key();
            if (requested.equals(candidate)) return candidate;
        }
        return requested;
    }

    private static StorageSnapshotResult snapshotFailure(StoragePermissionResult permission) {
        return switch (permission.status()) {
            case DENIED -> StorageSnapshotResult.failure(StorageSnapshotStatus.DENIED);
            case UNAVAILABLE -> StorageSnapshotResult.failure(StorageSnapshotStatus.UNAVAILABLE);
            case FAILED -> StorageSnapshotResult.failure(StorageSnapshotStatus.FAILED,
                    permission.diagnosticCode());
            case ALLOWED -> throw new IllegalArgumentException("allowed permission cannot be a failure");
        };
    }

    private static StorageOperationResult permissionFailureExtraction(StorageOperationMode mode,
                                                                      long amount,
                                                                      StoragePermissionResult permission) {
        return StorageOperationResult.failedExtraction(mode, amount,
                switch (permission.status()) {
                    case DENIED -> StorageOperationStatus.DENIED;
                    case UNAVAILABLE -> StorageOperationStatus.UNAVAILABLE;
                    case FAILED -> StorageOperationStatus.FAILED;
                    case ALLOWED -> throw new IllegalArgumentException("allowed permission cannot be a failure");
                }, List.of(), List.of(), permission.diagnosticCode());
    }

    private static StorageOperationResult permissionFailureInsert(StorageOperationMode mode,
                                                                  ItemStack stack,
                                                                  StoragePermissionResult permission) {
        return switch (permission.status()) {
            case DENIED -> StorageOperationResult.failedInsert(mode, stack, StorageOperationStatus.DENIED);
            case UNAVAILABLE -> StorageOperationResult.failedInsert(mode, stack, StorageOperationStatus.UNAVAILABLE);
            case FAILED -> StorageOperationResult.failedInsert(mode, stack,
                    StorageOperationStatus.FAILED, permission.diagnosticCode());
            case ALLOWED -> throw new IllegalArgumentException("allowed permission cannot be a failure");
        };
    }

    private static StorageOperationMode mode(boolean simulate) { return simulate ? StorageOperationMode.SIMULATE : StorageOperationMode.PERFORM; }

    private static StorageOperationStatus toOperationStatus(
            StoragePermissionResult permission
    ) {
        return switch (permission.status()) {
            case ALLOWED -> StorageOperationStatus.SUCCESS;
            case DENIED -> StorageOperationStatus.DENIED;
            case UNAVAILABLE -> StorageOperationStatus.UNAVAILABLE;
            case FAILED -> StorageOperationStatus.FAILED;
        };
    }
}
