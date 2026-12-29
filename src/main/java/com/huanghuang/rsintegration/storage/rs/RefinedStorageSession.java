package com.huanghuang.rsintegration.storage.rs;

import java.util.UUID;
import com.huanghuang.rsintegration.storage.StorageOutputReception;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks.Claim;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks.OwnerKey;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import java.util.Map;
import com.huanghuang.rsintegration.util.LogSampler;
import com.huanghuang.rsintegration.storage.StorageDiagnosticCode;
import com.huanghuang.rsintegration.storage.StorageCapability;
import com.huanghuang.rsintegration.storage.StorageFluidChunks;
import com.huanghuang.rsintegration.storage.StorageFluidKey;
import com.huanghuang.rsintegration.storage.StorageFluidOperationResult;
import com.huanghuang.rsintegration.storage.StorageFluidSnapshot;
import com.huanghuang.rsintegration.storage.StorageFluidSnapshotResult;
import com.huanghuang.rsintegration.storage.StorageItemKey;
import com.huanghuang.rsintegration.storage.StorageInsertObserver;
import com.huanghuang.rsintegration.storage.StorageItemChangeListener;
import com.huanghuang.rsintegration.storage.StorageItemSubscription;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.storage.StoragePermission;
import com.huanghuang.rsintegration.storage.StoragePermissionResult;
import com.huanghuang.rsintegration.storage.StorageNetworkLocation;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import com.huanghuang.rsintegration.storage.StorageSnapshotResult;
import com.huanghuang.rsintegration.storage.StorageSnapshotStatus;
import com.huanghuang.rsintegration.storage.StorageThreadGuard;
import com.huanghuang.rsintegration.storage.StoredItem;
import com.huanghuang.rsintegration.storage.StoredFluid;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.fluids.FluidStack;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import java.util.Set;
import net.minecraft.world.item.Item;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import javax.annotation.Nullable;
import java.util.Optional;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** StorageSession backed by one RS network. Native RS types do not escape the driver. */
public final class RefinedStorageSession implements StorageSession {
    private static final Logger LOGGER = LogManager.getLogger(RefinedStorageSession.class);
    private static final LogSampler SKIPPED_ITEM_WARNINGS = new LogSampler(60_000L);
    private final RefinedStorageDriver driver;
    private final StorageReference reference;
    private final StorageInsertObserver insertObserver;

    RefinedStorageSession(RefinedStorageDriver driver, StorageReference reference,
                          StorageInsertObserver insertObserver) {
        this.driver = Objects.requireNonNull(driver, "driver");
        this.reference = Objects.requireNonNull(reference, "reference");
        this.insertObserver = Objects.requireNonNull(insertObserver, "insertObserver");
    }

    @Override
    public StorageReference reference() { return reference; }

    public long patternVersion(ServerPlayer player) {
        StorageThreadGuard.requireServerThread(player);
        try {
            return driver.patternVersion(player);
        } catch (RuntimeException | LinkageError ignored) {
            return -1;
        }
    }

    public boolean isPatternDirectoryKnownEmpty(ServerPlayer player, long expectedVersion) {
        if (expectedVersion <= 0 || patternVersion(player) != expectedVersion) return false;
        try {
            return driver.isPatternDirectoryKnownEmpty()
                    && patternVersion(player) == expectedVersion;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /** 只读原生样板；即使请求已有授权，也不能使用过期代次的缓存。 */
    @Nullable
    public Boolean probePattern(ServerPlayer player, ItemStack target, long expectedVersion) {
        if (expectedVersion <= 0 || target.isEmpty() || patternVersion(player) != expectedVersion) return null;
        try {
            Boolean result = driver.probePattern(target);
            return patternVersion(player) == expectedVersion ? result : null;
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    public NativePatternPreview previewPattern(ServerPlayer player, ItemStack target, long amount, long expectedVersion) {
        return previewPattern(player, target, amount, expectedVersion, false);
    }

    public NativePatternPreview previewPattern(ServerPlayer player, ItemStack target, long amount, long expectedVersion,
                                               boolean captureRoutes) {
        if (expectedVersion <= 0 || patternVersion(player) != expectedVersion) {
            return NativePatternPreview.failure(NativePatternPreview.Status.STALE);
        }
        try {
            NativePatternPreview result = captureRoutes ? driver.previewPattern(target, amount, true)
                    : driver.previewPattern(target, amount);
            return patternVersion(player) == expectedVersion ? result
                    : NativePatternPreview.failure(NativePatternPreview.Status.STALE, result.calculationNanos());
        } catch (RuntimeException | LinkageError failure) {
            return NativePatternPreview.failure(NativePatternPreview.Status.FAILED);
        }
    }

    @Nullable
    public Map<FrozenKey, Long> readPatternStock(ServerPlayer player, Set<FrozenKey> keys, long expectedVersion) {
        if (expectedVersion <= 0 || patternVersion(player) != expectedVersion) return null;
        try {
            var counts = driver.readPatternStock(keys);
            return patternVersion(player) == expectedVersion ? counts : null;
        } catch (RuntimeException | LinkageError failure) {
            return null;
        }
    }

    @Nullable
    public Map<FrozenKey, Long> simulatePatternStock(ServerPlayer player, Map<FrozenKey, Long> required, long expectedVersion) {
        if (expectedVersion <= 0 || patternVersion(player) != expectedVersion) return null;
        try {
            var counts = driver.simulatePatternStock(required);
            return patternVersion(player) == expectedVersion ? counts : null;
        } catch (RuntimeException | LinkageError failure) {
            return null;
        }
    }

    /** null 表示明确没有启动；取得归属后即使结果未知也返回该归属，不能自动重发。 */
    @Nullable
    public Claim startPatternTask(ServerPlayer player, PatternLeaf leaf, OwnerKey key) {
        StorageThreadGuard.requireServerThread(player);
        if (!reference.equals(leaf.stamp().reference()) || !reference.equals(key.network())) return null;
        return driver.startPatternTask(player, leaf, key);
    }

    /** 取消仅接受已验证由本玩家持有的原生 UUID，不受新功能开关关闭的影响。 */
    public boolean cancelPatternTask(ServerPlayer player, Claim claim) {
        StorageThreadGuard.requireServerThread(player);
        if (!reference.equals(claim.key().network())) return false;
        return driver.cancelPatternTask(player, claim);
    }

    /** 已有委托父图物料的真实回写；非确认、非普通订单入口。null 表示效果不明，不能再退一次。 */
    @Nullable
    public ItemStack returnPatternItem(ServerPlayer player, ItemStack exact, long expectedPatternVersion) {
        StorageThreadGuard.requireServerThread(player);
        Objects.requireNonNull(exact, "exact");
        if (exact.isEmpty()) return ItemStack.EMPTY;
        try {
            return driver.returnPatternItem(player, reference, exact, expectedPatternVersion);
        } catch (RuntimeException | LinkageError unknown) {
            return null;
        }
    }

    public boolean registerPatternParent(ServerPlayer player, UUID parent, long version) {
        StorageThreadGuard.requireServerThread(player);
        return driver.registerPatternParent(player, parent, reference, version);
    }

    /** 已确认委托父图的普通初料实际领取，复用现有账本的物理回执；不自动恢复、不改普通提取。 */
    public StorageOperationResult takePatternItem(ServerPlayer player, ItemStack exact, int amount,
                                                  long expectedPatternVersion) {
        StorageThreadGuard.requireServerThread(player);
        Objects.requireNonNull(exact, "exact");
        if (amount < 0) throw new IllegalArgumentException("无效领取数量");
        if (amount == 0) return StorageOperationResult.extracted(StorageOperationMode.PERFORM, 0, List.of());
        try {
            return driver.takePatternItem(player, reference, exact, amount, expectedPatternVersion);
        } catch (RuntimeException | LinkageError unknown) {
            return StorageOperationResult.indeterminateExtraction(amount, List.of(), List.of(),
                    StorageDiagnosticCode.NATIVE_OPERATION_FAILED_AFTER_MUTATION);
        }
    }
    @Override
    public void bindOutputReception(StorageOutputReception reception) {
        driver.bindOutputReception(reception);
    }

    @Override
    public boolean isAvailable() {
        try {
            return driver.isAvailable();
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    @Override
    public Optional<StorageNetworkLocation> location() {
        return RefinedStorageReference.parse(reference)
                .map(location -> new StorageNetworkLocation(
                        location.dimension(), location.position()));
    }

    @Override
    public StorageItemKey itemKey(ItemStack stack) {
        return RefinedStorageItemKeys.fromStack(stack);
    }

    @Override
    public Set<StorageCapability> capabilities() {
        return Set.of(
                StorageCapability.ITEM_STORAGE,
                StorageCapability.FLUID_STORAGE
        );
    }

    @Override
    public StorageFluidSnapshotResult snapshotFluids(ServerPlayer player) {
        StorageThreadGuard.requireServerThread(player);
        StoragePermissionResult permission = checkPermissionInternal(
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
            List<StoredFluid> fluids = new ArrayList<>();
            driver.forEachSnapshotFluid((stack, amount) -> fluids.add(new StoredFluid(
                    StorageFluidKey.fromStack(reference.backendId(), stack),
                    amount
            )));
            Set<StorageFluidKey> infinite = new HashSet<>();
            if (driver.hasPermission(player, StoragePermission.EXTRACT)) {
                for (FluidStack source : driver.infiniteFluids()) {
                    infinite.add(StorageFluidKey.fromStack(reference.backendId(), source));
                }
            }
            return StorageFluidSnapshotResult.success(
                    new StorageFluidSnapshot(reference.backendId(), fluids, infinite));
        } catch (RefinedStorageUnavailableException exception) {
            return StorageFluidSnapshotResult.failure(
                    StorageSnapshotStatus.UNAVAILABLE);
        } catch (RuntimeException | LinkageError exception) {
            return StorageFluidSnapshotResult.failure(
                    StorageSnapshotStatus.FAILED,
                    StorageDiagnosticCode.BACKEND_EXCEPTION);
        }
    }

    @Override
    public Optional<StorageItemSubscription> subscribeItemChanges(StorageItemChangeListener listener) {
        return driver.subscribeItemChanges(listener);
    }

    @Override
    public StorageSnapshotResult snapshotItems(ServerPlayer player) {
        return snapshotItems(player, null);
    }

    @Override
    public StorageSnapshotResult snapshotItems(ServerPlayer player,
            Set<Item> itemTypes) {
        StorageThreadGuard.requireServerThread(player);
        StoragePermissionResult permission = checkPermissionInternal(player, StoragePermission.VIEW);
        if (!permission.allowedAccess()) {
            return StorageSnapshotResult.failure(toSnapshotStatus(permission), permission.diagnosticCode());
        }
        try {
            return RefinedStorageSnapshotMapper.map(driver.snapshotItems(itemTypes),
                    stack -> driver.exactStoredAmount(stack, stack.getCount()),
                    (stack, failure) -> warnSkippedItem(stack, failure));
        } catch (RefinedStorageUnavailableException e) {
            return StorageSnapshotResult.failure(StorageSnapshotStatus.UNAVAILABLE);
        } catch (RuntimeException | LinkageError e) {
            return StorageSnapshotResult.failure(StorageSnapshotStatus.FAILED,
                    StorageDiagnosticCode.BACKEND_EXCEPTION);
        }
    }

    private void warnSkippedItem(ItemStack stack, IllegalArgumentException failure) {
        var itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (!SKIPPED_ITEM_WARNINGS.allow(reference.networkId() + ":" + itemId)) return;
        LOGGER.warn(
                "[RSI-Storage] RS snapshot skipped unsupported item network={} item={} cause={}; other items remain available",
                reference.networkId(), itemId, failure.toString());
    }

    @Override
    public StoragePermissionResult checkPermission(ServerPlayer player, StoragePermission permission) {
        StorageThreadGuard.requireServerThread(player);
        return checkPermissionInternal(player, permission);
    }

    private StoragePermissionResult checkPermissionInternal(ServerPlayer player, StoragePermission permission) {
        Objects.requireNonNull(permission, "permission");
        try {
            if (!driver.isAvailable()) return StoragePermissionResult.unavailable();
            return driver.hasPermission(player, permission)
                    ? StoragePermissionResult.allowed() : StoragePermissionResult.denied();
        } catch (RefinedStorageUnavailableException e) {
            return StoragePermissionResult.unavailable();
        } catch (RuntimeException | LinkageError e) {
            return StoragePermissionResult.failed(StorageDiagnosticCode.PERMISSION_CHECK_FAILED);
        }
    }

    @Override
    public StorageOperationResult extractExact(ServerPlayer player, StorageItemKey key,
                                               long amount, boolean simulate) {
        StorageThreadGuard.requireServerThread(player);
        Objects.requireNonNull(key, "key");
        validateAmount(amount);
        if (!RefinedStorageIds.BACKEND.equals(key.backendId())) {
            return StorageOperationResult.failedExtraction(mode(simulate), amount,
                    StorageOperationStatus.INVALID_REQUEST, List.of(), List.of());
        }
        if (amount == 0) return StorageOperationResult.extracted(
                mode(simulate), 0, List.of());
        StoragePermissionResult permission = checkPermissionInternal(player, StoragePermission.EXTRACT);
        if (!permission.allowedAccess()) return failedPermissionExtraction(
                amount, permission, mode(simulate));
        // 复用构键时保留的原物品副本。重新读取存档会触发加载钩子并改写 NBT，
        // 导致请求身份与网络里的原物品不一致；执行器仍会校验模板和返回物品。
        ItemStack template = key.displayStack();
        if (template.isEmpty()) return StorageOperationResult.failedExtraction(
                mode(simulate), amount,
                StorageOperationStatus.INVALID_REQUEST, List.of(), List.of());
        // The native extraction result is authoritative and is already checked
        // for amount and exact identity by the executor. Pre-scanning the whole
        // network here only creates a stale upper bound and forced one complete
        // snapshot rebuild per committed exact ledger entry.
        StorageOperationResult result = RefinedStorageOperationExecutor.extract(
                driver, key, template, amount, amount, simulate);
        return result;
    }

    @Override
    public StorageOperationResult extractMatching(ServerPlayer player, Ingredient ingredient,
                                                  long amount, boolean simulate) {
        StorageThreadGuard.requireServerThread(player);
        Objects.requireNonNull(ingredient, "ingredient");
        validateAmount(amount);
        if (amount == 0) return StorageOperationResult.extracted(
                mode(simulate), 0, List.of());
        StoragePermissionResult permission = checkPermissionInternal(player, StoragePermission.EXTRACT);
        if (!permission.allowedAccess()) return failedPermissionExtraction(
                amount, permission, mode(simulate));
        StorageSnapshotResult snapshot;
        try {
            snapshot = snapshotItems(player, IngredientMatcher
                    .itemTypesForMatching(ingredient));
        } catch (RuntimeException | LinkageError failure) {
            return StorageOperationResult.failedExtraction(mode(simulate), amount,
                    StorageOperationStatus.FAILED, List.of(), List.of(),
                    StorageDiagnosticCode.INGREDIENT_MATCH_FAILED);
        }
        if (!snapshot.successful()) return StorageOperationResult.failedExtraction(
                mode(simulate), amount, toOperationStatus(snapshot.status()), List.of(), List.of(),
                snapshot.diagnosticCode());

        StorageSnapshot.MatchResult match = snapshot.snapshot().orElseThrow().match(ingredient);
        if (match.status() == StorageSnapshot.MatchStatus.EMPTY_INGREDIENT) {
            return StorageOperationResult.failedExtraction(mode(simulate), amount,
                    StorageOperationStatus.INVALID_REQUEST, List.of(), List.of());
        }
        if (!match.successful()) return StorageOperationResult.failedExtraction(
                mode(simulate), amount, StorageOperationStatus.FAILED,
                List.of(), List.of(), match.diagnosticCode());

        long remaining = amount;
        List<ItemStack> extracted = new ArrayList<>();
        for (StoredItem stored : match.items()) {
            if (remaining <= 0) break;
            long target = Math.min(remaining, stored.amount());
            StorageOperationResult result = RefinedStorageOperationExecutor.extract(driver,
                    stored.key(), stored.stack(), remaining, target, simulate);
            extracted.addAll(result.extractedStacks());
            if (result.transferredAmount().isEmpty()) {
                return StorageOperationResult.indeterminateExtraction(amount, extracted,
                        result.recoveryStacks(), result.diagnosticCode());
            }
            if (result.status() != StorageOperationStatus.SUCCESS
                    && result.status() != StorageOperationStatus.PARTIAL
                    && result.status() != StorageOperationStatus.NOT_FOUND) {
                return StorageOperationResult.failedExtraction(mode(simulate), amount,
                        result.status(), extracted,
                        result.recoveryStacks(), result.diagnosticCode());
            }
            remaining -= result.transferredAmount().orElseThrow();
        }
        StorageOperationResult result = StorageOperationResult.extracted(mode(simulate), amount, extracted);
        return result;
    }

    @Override
    public StorageOperationResult insertInternal(ItemStack stack, boolean simulate) {
        Objects.requireNonNull(stack, "stack");
        if (stack.isEmpty()) return StorageOperationResult.inserted(
                mode(simulate), ItemStack.EMPTY, ItemStack.EMPTY);
        return RefinedStorageOperationExecutor.insertInternal(driver, stack, simulate);
    }

    @Override
    public StorageOperationResult insert(ServerPlayer player, ItemStack stack, boolean simulate) {
        StorageThreadGuard.requireServerThread(player);
        Objects.requireNonNull(stack, "stack");
        if (stack.isEmpty()) return StorageOperationResult.inserted(
                mode(simulate), ItemStack.EMPTY, ItemStack.EMPTY);
        StoragePermissionResult permission = checkPermissionInternal(player, StoragePermission.INSERT);
        if (!permission.allowedAccess()) {
            return StorageOperationResult.failedInsert(mode(simulate), stack,
                    toOperationStatus(permission),
                    permission.diagnosticCode());
        }
        ItemStack input = stack.copy();
        StorageOperationResult result = RefinedStorageOperationExecutor.insert(driver, input, simulate,
                accepted -> driver.recordInsertion(player, accepted),
                accepted -> insertObserver.beforePerform(player, reference, accepted));
        return result;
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
        validateAmount(amount);
        if (!RefinedStorageIds.BACKEND.equals(key.backendId())) {
            return StorageFluidOperationResult.failedExtraction(
                    mode(simulate), amount,
                    StorageOperationStatus.INVALID_REQUEST,
                    List.of(), List.of(), StorageDiagnosticCode.NONE);
        }
        StoragePermissionResult permission = checkPermissionInternal(
                player, StoragePermission.EXTRACT);
        if (!permission.allowedAccess()) {
            return StorageFluidOperationResult.failedExtraction(
                    mode(simulate), amount,
                    toOperationStatus(permission),
                    List.of(), List.of(), permission.diagnosticCode());
        }
        if (simulate) {
            StorageFluidSnapshotResult snapshot = snapshotFluids(player);
            if (!snapshot.successful()) {
                return StorageFluidOperationResult.failedExtraction(
                        mode(true), amount,
                        toOperationStatus(snapshot.status()),
                        List.of(), List.of(),
                        snapshot.diagnosticCode());
            }
            long available = snapshot.snapshotValue().orElseThrow()
                    .availableExact(key);
            return StorageFluidOperationResult.extracted(
                    mode(true),
                    amount,
                    StorageFluidChunks.split(key.toStack(1),
                            Math.min(StorageFluidChunks.MAX_AMOUNT_PER_CALL, Math.min(amount, available)))
            );
        }
        FluidStack template = key.toStack(1);
        List<FluidStack> extracted = new ArrayList<>();
        long remaining = Math.min(amount, StorageFluidChunks.MAX_AMOUNT_PER_CALL);
        try {
            while (remaining > 0L) {
                int chunk = (int) Math.min(Integer.MAX_VALUE, remaining);
                FluidStack got = driver.extractFluid(
                        template, chunk, false);
                if (got == null || got.isEmpty()) break;
                if (got.getAmount() > chunk || !key.equals(StorageFluidKey.fromStack(
                        reference.backendId(), got))) {
                    return StorageFluidOperationResult.failedExtraction(
                            mode(false), amount,
                            StorageOperationStatus.INVALID_RESPONSE,
                            extracted, List.of(got),
                            StorageDiagnosticCode.INVALID_NATIVE_RESPONSE);
                }
                extracted.add(got.copy());
                remaining -= got.getAmount();
                if (got.getAmount() < chunk) break;
            }
        } catch (RefinedStorageUnavailableException exception) {
            return StorageFluidOperationResult.failedExtraction(
                    mode(false), amount,
                    StorageOperationStatus.UNAVAILABLE,
                    extracted, List.of(),
                    StorageDiagnosticCode.NONE);
        } catch (RuntimeException | LinkageError exception) {
            return StorageFluidOperationResult.failedExtraction(
                    mode(false), amount,
                    StorageOperationStatus.FAILED,
                    extracted, List.of(),
                    StorageDiagnosticCode.NATIVE_OPERATION_FAILED_AFTER_MUTATION);
        }
        return StorageFluidOperationResult.extracted(
                mode(false), amount, extracted);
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
        StoragePermissionResult permission = checkPermissionInternal(
                player, StoragePermission.INSERT);
        if (!permission.allowedAccess()) {
            return StorageFluidOperationResult.failedInsert(
                    mode(simulate), stack,
                    toOperationStatus(permission),
                    permission.diagnosticCode());
        }
        StorageFluidOperationResult receipt;
        try {
            FluidStack remainder = driver.insertFluid(stack.copy(), simulate);
            if (remainder == null || remainder.getAmount() > stack.getAmount() || (!remainder.isEmpty()
                    && !StorageFluidKey.fromStack(
                    reference.backendId(), stack).equals(
                    StorageFluidKey.fromStack(
                            reference.backendId(), remainder)))) {
                return simulate ? StorageFluidOperationResult.failedInsert(mode(true), stack,
                        StorageOperationStatus.INVALID_RESPONSE, StorageDiagnosticCode.INVALID_NATIVE_RESPONSE)
                        : StorageFluidOperationResult.indeterminateInsert(stack, StorageDiagnosticCode.INVALID_NATIVE_RESPONSE);
            }
            receipt = StorageFluidOperationResult.inserted(mode(simulate), stack, remainder);
        } catch (RefinedStorageUnavailableException exception) {
            return StorageFluidOperationResult.failedInsert(
                    mode(simulate), stack,
                    StorageOperationStatus.UNAVAILABLE,
                    StorageDiagnosticCode.NONE);
        } catch (RuntimeException | LinkageError exception) {
            return simulate ? StorageFluidOperationResult.failedInsert(mode(true), stack,
                    StorageOperationStatus.FAILED, StorageDiagnosticCode.BACKEND_EXCEPTION)
                    : StorageFluidOperationResult.indeterminateInsert(stack,
                    StorageDiagnosticCode.NATIVE_OPERATION_FAILED_AFTER_MUTATION);
        }
        if (!simulate) {
            int amount = (int) receipt.transferredAmountExact().orElseThrow();
            if (amount > 0) {
                FluidStack accepted = stack.copy();
                accepted.setAmount(amount);
                try {
                    driver.recordFluidInsertion(player, accepted);
                } catch (RuntimeException | LinkageError exception) {
                    LOGGER.warn("[RSI] RS 流体已入库，但写入统计失败", exception);
                }
            }
        }
        return receipt;
    }

    private static StorageOperationResult failedPermissionExtraction(long amount,
                                                                    StoragePermissionResult permission,
                                                                    StorageOperationMode mode) {
        return StorageOperationResult.failedExtraction(mode, amount, toOperationStatus(permission),
                List.of(), List.of(), permission.diagnosticCode());
    }

    private static StorageOperationStatus toOperationStatus(StoragePermissionResult permission) {
        return switch (permission.status()) {
            case ALLOWED -> StorageOperationStatus.SUCCESS;
            case DENIED -> StorageOperationStatus.DENIED;
            case UNAVAILABLE -> StorageOperationStatus.UNAVAILABLE;
            case FAILED -> StorageOperationStatus.FAILED;
        };
    }

    private static StorageSnapshotStatus toSnapshotStatus(StoragePermissionResult permission) {
        return switch (permission.status()) {
            case ALLOWED -> StorageSnapshotStatus.SUCCESS;
            case DENIED -> StorageSnapshotStatus.DENIED;
            case UNAVAILABLE -> StorageSnapshotStatus.UNAVAILABLE;
            case FAILED -> StorageSnapshotStatus.FAILED;
        };
    }

    private static StorageOperationStatus toOperationStatus(StorageSnapshotStatus status) {
        return switch (status) {
            case SUCCESS -> StorageOperationStatus.SUCCESS;
            case DENIED -> StorageOperationStatus.DENIED;
            case UNAVAILABLE -> StorageOperationStatus.UNAVAILABLE;
            case INVALID_RESPONSE -> StorageOperationStatus.INVALID_RESPONSE;
            case FAILED -> StorageOperationStatus.FAILED;
        };
    }

    private static void validateAmount(long amount) {
        if (amount < 0) throw new IllegalArgumentException("amount must not be negative");
    }

    private static StorageOperationMode mode(boolean simulate) {
        return simulate ? StorageOperationMode.SIMULATE : StorageOperationMode.PERFORM;
    }
}
