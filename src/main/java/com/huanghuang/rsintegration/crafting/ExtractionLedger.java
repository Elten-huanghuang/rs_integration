package com.huanghuang.rsintegration.crafting;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;

import com.huanghuang.rsintegration.crafting.support.MaterialAvailabilityCache;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.storage.StorageDiagnosticCode;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;


import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.storage.StoredItem;
import com.huanghuang.rsintegration.util.ItemStackUtils;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;

import com.huanghuang.rsintegration.util.CraftLogContext;
import com.huanghuang.rsintegration.util.CuriosAccess;
import com.huanghuang.rsintegration.util.Diagnostics;
import com.huanghuang.rsintegration.util.LogSampler;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import com.huanghuang.rsintegration.crafting.recipe.CustomToolIngredientHooks;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageResolvers;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import com.huanghuang.rsintegration.storage.StorageSnapshotResult;
import net.minecraft.network.chat.Component;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import static com.huanghuang.rsintegration.crafting.support.CraftingText.describeIngredient;

public final class ExtractionLedger implements AutoCloseable {
    private static final org.apache.logging.log4j.Logger LOGGER =
            org.apache.logging.log4j.LogManager.getLogger("RS Integration");
    private static final LogSampler REFUND_LOGS = new LogSampler(60_000L);

    public enum State {
        IDLE, RESERVING, RESERVED, COMMITTING, COMMITTED, ROLLED_BACK
    }

    private final List<Entry> entries = new ArrayList<>();
    private final MaterialSourceSelection materialSources = MaterialSourceSelection.current();
    @Nullable private RSICraftingMaterialSources.Context extensionContext;
    @Nullable private RegisteredMaterialSources.Budget extensionBudget;
    @Nullable private RegisteredMaterialSources.ReservationHistory extensionHistory;
    private RegisteredMaterialSources.StockSnapshot extensionStock;
    public static final Component QUOTE_CHANGED = Component.translatable(RegisteredMaterialSources.QUOTE_CHANGED);
    @Nullable private Component reservationFailure;
    @Nullable private PlannedMaterialShortage plannedMaterialShortage;

    public interface BindingResolverHook {
        Optional<CraftStorageEndpoint> resolveBinding(ServerPlayer player,
                                                      @Nullable ResourceKey<Level> dim, @Nullable BlockPos pos);
        ItemStack tryExtractFromBindings(ServerPlayer player,
                                         @Nullable ResourceKey<Level> dim, @Nullable BlockPos pos,
                                         Ingredient ingredient, int count);
    }

    private static volatile BindingResolverHook bindingHook = new BindingResolverHook() {
        @Override public Optional<CraftStorageEndpoint> resolveBinding(
                ServerPlayer player, @Nullable ResourceKey<Level> dim, @Nullable BlockPos pos) {
            return Optional.empty();
        }
        @Override public ItemStack tryExtractFromBindings(
                ServerPlayer player, @Nullable ResourceKey<Level> dim, @Nullable BlockPos pos,
                Ingredient ingredient, int count) {
            return ItemStack.EMPTY;
        }
    };

    public static void registerBindingHook(BindingResolverHook hook) {
        if (hook != null) bindingHook = hook;
    }

    @Nullable public Component reservationFailure() { return reservationFailure; }
    @Nullable public PlannedMaterialShortage plannedMaterialShortage() { return plannedMaterialShortage; }

    public record PlannedMaterialShortage(MaterialKey material, long required, long network, long inventory) {
        public String describe() {
            return BuiltInRegistries.ITEM.getKey(material.item()) + "，需求=" + required
                    + "，网络可用=" + network + "，随身可用=" + inventory
                    + (material.tag() == null ? "" : "，NBT=" + material.tag());
        }
    }

    private List<ItemStack> selectedMainInventory(ServerPlayer player) {
        return materialSources.inventory() ? player.getInventory().items : List.of();
    }

    private List<ItemStack> selectedOffhand(ServerPlayer player) {
        return materialSources.inventory() ? player.getInventory().offhand : List.of();
    }

    private List<IItemHandler> selectedBackpackInventories(ServerPlayer player) {
        return materialSources.backpacks() ? findAllBackpackInventories(player) : List.of();
    }
    private final Map<Integer, Entry> entriesById = new HashMap<>();
    private final Map<StackKey, Long> pendingNet = new HashMap<>();
    private final Map<StackKey, Long> pendingInv = new HashMap<>();
    private final Map<ResonanceReservationKey, Long> pendingResonance = new HashMap<>();
    private final List<Ingredient> preferredResonanceIngredients = new ArrayList<>();
    private final List<UncertainMaterialTransfer> uncertainMaterialTransfers = new ArrayList<>();
    private final Set<Class<?>> unreadableBackpackTypes = ConcurrentHashMap.newKeySet();
    private State state = State.IDLE;
    @Nullable private final MaterialAccountView materialAccount;
    @Nullable private final Set<Item> acquisitionItemTypes;
    private boolean uncertainTransfers;
    @Nullable private StorageOperationStatus commitFailureStatus;
    private String commitFailureDetail = "";

    public ExtractionLedger(@Nullable MaterialAccountView account) {
        this(account, null);
    }

    private ExtractionLedger(@Nullable MaterialAccountView account,
                             @Nullable Set<Item> acquisitionItemTypes) {
        this.materialAccount = account;
        this.acquisitionItemTypes = acquisitionItemTypes;
    }

    /** 同源原生委托父单的真实公库余料只能交回原网络限定恢复入口。 */
    @Nullable private CraftStorageEndpoint ownedNetworkEndpoint;
    @Nullable private Consumer<ItemStack> ownedNetworkRefund;
    @Nullable private BiFunction<ServerPlayer, ItemStack, StorageOperationResult> ownedNetworkTake;

    /** 同一已证原网的真实领取/退款回调必须在任何预留开始前一并固定。 */
    public void setOwnedNetworkTransfers(BiFunction<ServerPlayer, ItemStack, StorageOperationResult> take,
                                         Consumer<ItemStack> refund) {
        if (state != State.IDLE || ownedNetworkTake != null) throw new IllegalStateException("原网转移入口必须在取料前固定");
        ownedNetworkEndpoint = Objects.requireNonNull(storageEndpoint, "storageEndpoint");
        ownedNetworkTake = Objects.requireNonNull(take, "take");
        ownedNetworkRefund = Objects.requireNonNull(refund, "refund");
    }

    public static ExtractionLedger external() { return new ExtractionLedger(null); }

    public boolean usesTaskAccount() { return materialAccount != null; }

    /** 准入账必须取得指定身份，不允许按机器原料回退。 */
    public static ExtractionLedger forAcquisition(Set<Item> itemTypes) {
        return new ExtractionLedger(null, Set.copyOf(itemTypes));
    }

    public void useRegisteredSources(ServerPlayer player, @Nullable CraftStorageEndpoint endpoint,
                              Set<Item> itemTypes, UUID taskId, @Nullable RSICraftingMaterialSources.Plan plan) {
        if (!RegisteredMaterialSources.hasEnabled(materialSources)) return;
        extensionContext = RegisteredMaterialSources.context(player, endpoint, materialSources, itemTypes,
                RSICraftingMaterialSources.Phase.TASK, plan, taskId);
    }
    public boolean hasUncertainTransfers() { return uncertainTransfers; }
    public List<UncertainMaterialTransfer> uncertainMaterialTransfers() {
        return uncertainMaterialTransfers.stream().map(UncertainMaterialTransfer::copy).toList();
    }
    public @Nullable StorageOperationStatus commitFailureStatus() { return commitFailureStatus; }
    public String commitFailureDetail() { return commitFailureDetail; }
    public List<ItemStack> committedFragments() {
        return entries.stream().flatMap(entry -> entry.extracted.stream()).map(ItemStack::copy).toList();
    }

    public static StorageOperationResult takeFromAccount(MaterialAccountView account, ServerPlayer player,
                                                             Ingredient ingredient,
                                                             @Nullable ItemStack exact, long amount,
                                                             boolean simulate) {
        if (!account.usable()) return StorageOperationResult.extracted(
                simulate ? StorageOperationMode.SIMULATE : StorageOperationMode.PERFORM, amount, List.of());
        List<ItemStack> selected = new ArrayList<>();
        long remaining = Math.max(0L, amount);
        for (var entry : account.available(player).entrySet()) {
            ItemStack stack = entry.getKey().toStack();
            if (!IngredientMatcher.test(ingredient, stack)
                    || exact != null && !MaterialMatcher.sameRuntimeFragment(exact, stack)) continue;
            long count = Math.min(remaining, entry.getValue());
            remaining -= count;
            while (count > 0) {
                int part = (int) Math.min(Integer.MAX_VALUE, count);
                selected.add(stack.copyWithCount(part));
                count -= part;
            }
            if (remaining == 0) break;
        }
        if (simulate) return StorageOperationResult.extracted(StorageOperationMode.SIMULATE, amount, selected);
        ExtractionLedger node = new ExtractionLedger(account);
        try {
            for (ItemStack stack : selected) {
                if (node.reserveAccount(Ingredient.of(stack), stack, stack.getCount(), player, null).isEmpty()) {
                    node.rollback(player);
                    return StorageOperationResult.extracted(StorageOperationMode.PERFORM, amount, List.of());
                }
            }
            if (!node.commitToEndpoint(null, player)) {
                node.rollback(player);
                return StorageOperationResult.extracted(StorageOperationMode.PERFORM, amount, List.of());
            }
            List<ItemStack> taken = node.committedFragments();
            node.settleAllCommitted();
            return StorageOperationResult.extracted(StorageOperationMode.PERFORM, amount, taken);
        } finally { node.close(); }
    }

    private ItemStack reserveAccount(Ingredient ingredient, @Nullable ItemStack exact,
                                     int count, ServerPlayer player, @Nullable CraftStorageEndpoint endpoint) {
        return reserveAccount(ingredient, exact, count, player, endpoint, false);
    }

    private ItemStack reserveAccount(Ingredient ingredient, @Nullable ItemStack exact, int count,
                                     ServerPlayer player, @Nullable CraftStorageEndpoint endpoint, boolean strict) {
        return reserveAccount(ingredient, exact, count, player, endpoint, strict, true);
    }

    /** 这条取料路径只领取外层调度已经分配给任务的材料。 */
    public ItemStack reserveAssigned(Ingredient ingredient, int count, ServerPlayer player,
                              @Nullable CraftStorageEndpoint endpoint) {
        requireState(State.IDLE, State.RESERVING);
        return reserveAccount(ingredient, null, count, player, endpoint, false, false);
    }

    private ItemStack reserveAccount(Ingredient ingredient, @Nullable ItemStack exact, int count,
                                     ServerPlayer player, @Nullable CraftStorageEndpoint endpoint,
                                     boolean strict, boolean allowAcquisition) {
        if (count <= 0 || ingredient.isEmpty()) return ItemStack.EMPTY;
        MaterialAccountView account = materialAccount;
        if (!canUseAccount(player, endpoint)) return ItemStack.EMPTY;
        Map<MaterialKey, Long> selected = selectAccountMaterials(account.heldMaterials(), ingredient, exact, count, strict);
        if (selected == null && allowAcquisition) {
            selected = selectAccountMaterials(account.available(player), ingredient, exact, count, strict);
        }
        if (selected == null) return ItemStack.EMPTY;
        if (allowAcquisition && !account.ensure(selected, preferredResonanceIngredients, player)) return ItemStack.EMPTY;
        if (state == State.IDLE) transition(State.RESERVING);
        ItemStack first = ItemStack.EMPTY;
        for (var selectedEntry : selected.entrySet()) {
            ItemStack stack = selectedEntry.getKey().toStack(Math.toIntExact(selectedEntry.getValue()));
            StorageOperationResult receipt = account.take(stack, stack.getCount());
            if (!receipt.complete()) throw new IllegalStateException("任务账户领取失败");
            Entry entry = new Entry(Source.TASK_ACCOUNT, ingredient, stack, stack.copy(),
                    null, null, null, true);
            entry.strictSlotIdentity = strict;
            entry.accountHeld = true;
            recordEntry(entry);
            if (first.isEmpty()) first = stack.copyWithCount(count);
        }
        return first;
    }

    private boolean canUseAccount(ServerPlayer player, @Nullable CraftStorageEndpoint requested) {
        CraftStorageEndpoint selected = requested != null ? requested : storageEndpoint;
        return materialAccount.belongsTo(player) && materialAccount.usable()
                && (selected == null || materialAccount.usesEndpoint(selected));
    }

    @Nullable
    private static Map<MaterialKey, Long> selectAccountMaterials(
            Map<StackKey, Long> available, Ingredient ingredient,
            @Nullable ItemStack exact, int count, boolean strict) {
        // 精确身份快路径：直接按 StackKey O(1) 命中账户余额，避免万级账户全表线性扫描。
        if (exact != null && !exact.isEmpty()) {
            StackKey exactKey = StackKey.of(exact, strict);
            Long exactAvail = available.get(exactKey);
            if (exactAvail != null && exactAvail >= count) {
                ItemStack stack = exactKey.toStack();
                if (IngredientMatcher.test(ingredient, stack) && matchesIdentity(exact, stack, strict)) {
                    Map<MaterialKey, Long> selected = new LinkedHashMap<>(2);
                    selected.put(MaterialKey.of(stack), (long) count);
                    return selected;
                }
            }
        }
        Map<MaterialKey, Long> selected = new LinkedHashMap<>();
        int remaining = count;
        for (var candidate : available.entrySet()) {
            ItemStack stack = candidate.getKey().toStack();
            if (!IngredientMatcher.test(ingredient, stack)
                    || exact != null && !matchesIdentity(exact, stack, strict)) continue;
            int take = (int) Math.min(remaining, candidate.getValue());
            if (take > 0) selected.put(MaterialKey.of(stack), (long) take);
            remaining -= take;
            if (remaining == 0) return selected;
        }
        return null;
    }

    private void releaseAccountReservation(Entry entry) {
        if (entry.source == Source.TASK_ACCOUNT && entry.accountHeld) {
            materialAccount.add(entry.preExtracted);
            entry.accountHeld = false;
        }
    }

    private void releaseUncommittedAccountReservations() {
        if (state != State.COMMITTED) entries.forEach(this::releaseAccountReservation);
    }

    @Nullable private UUID refundOwner;
    @Nullable private MinecraftServer refundServer;
    /** 仅退款使用提交时的身份；离线后仍由原端点检查写入权限。 */
    @Nullable private ServerPlayer refundActor;

    @Nullable
    private CraftLogContext logContext;

    private final Map<CraftStorageEndpoint, List<ItemStack>> endpointEntryCache = new HashMap<>();
    /** Backend-neutral endpoint used by migrated callers. */
    @Nullable
    private CraftStorageEndpoint storageEndpoint;
    @Nullable
    private CraftStorageEndpoint reservationSnapshotEndpoint;
    @Nullable
    private StorageSnapshotResult reservationSnapshotResult;
    private long reservationSnapshotTick = Long.MIN_VALUE;

    public void setStorageEndpoint(@Nullable CraftStorageEndpoint endpoint) {
        if (this.storageEndpoint == endpoint) return;
        this.storageEndpoint = endpoint;
        this.endpointEntryCache.clear();
        clearReservationSnapshot();
    }

    @Nullable
    private StorageSnapshot reservationSnapshot(CraftStorageEndpoint endpoint, ServerPlayer player) {
        return reservationSnapshotResult(endpoint, player).snapshot().orElse(null);
    }

    private StorageSnapshotResult reservationSnapshotResult(
            CraftStorageEndpoint endpoint, ServerPlayer player) {
        if (!materialSources.storageNetwork()) {
            return StorageSnapshotResult.success(new StorageSnapshot(
                    endpoint.session().reference().backendId(), List.of()));
        }
        long currentTick = player.server.getTickCount();
        if (reservationSnapshotResult != null && reservationSnapshotEndpoint == endpoint
                && reservationSnapshotTick == currentTick) {
            return reservationSnapshotResult;
        }
        StorageSnapshotResult loaded = acquisitionItemTypes == null ? endpoint.snapshot(player, null)
                : NetworkFluidStock.withNativeStock(endpoint, player, acquisitionItemTypes, endpoint.snapshot(player, acquisitionItemTypes));
        reservationSnapshotEndpoint = endpoint;
        reservationSnapshotResult = loaded;
        reservationSnapshotTick = currentTick;
        return loaded;
    }

    private void clearReservationSnapshot() {
        reservationSnapshotEndpoint = null;
        reservationSnapshotResult = null;
        reservationSnapshotTick = Long.MIN_VALUE;
    }

    public void preferResonanceFor(@Nonnull Ingredient ingredient) {
        requireState(State.IDLE, State.RESERVING);
        if (!ingredient.isEmpty()) preferredResonanceIngredients.add(ingredient);
    }

    public boolean hasPreferredResonanceReservations() {
        return !preferredResonanceIngredients.isEmpty();
    }

    /** 批量执行前的只读可用量探针，避免多个 int 来源相加时溢出。 */
    public BatchAvailability inspectBatchAvailability(@Nonnull ItemStack template,
                                                       @Nonnull ServerPlayer player) {
        requireState(State.IDLE, State.RESERVING);
        if (template.isEmpty()) return new BatchAvailability(0L, true, "empty ingredient");
        if (materialAccount != null) {
            if (!canUseAccount(player, null)) return new BatchAvailability(0L, false, "任务材料来源不符或不可用");
            long amount = materialAccount.available(player).getOrDefault(
                    StackKey.of(template, true), 0L);
            return new BatchAvailability(amount, materialAccount.usable(), "task account");
        }
        long available = countExactAvailableInInventoryLong(player, template);
        if (storageEndpoint != null) {
            StorageSnapshotResult snapshot = reservationSnapshotResult(storageEndpoint, player);
            if (!snapshot.successful()) {
                return new BatchAvailability(available, false,
                        snapshot.status() + "/" + snapshot.diagnosticCode());
            }
            StorageSnapshot loaded = snapshot.snapshot().orElseThrow();
            long stored = loaded.countExact(storageEndpoint.session().itemKey(template));
            long pending = pendingNet.getOrDefault(
                    StackKey.of(template, true), 0L);
            available = saturatedAdd(available, Math.max(0L, stored - pending));
        }
        return new BatchAvailability(available, true, "success");
    }

    public long countAvailableExactForBatch(@Nonnull ItemStack template,
                                            @Nonnull ServerPlayer player) {
        return inspectBatchAvailability(template, player).available();
    }

    /**
     * Returns the backend selected for this ledger. Delegates use this to keep
     * machine execution on the same storage session that performed planning
     * and reservation (including non-RS backends).
     */
    @Nullable
    public CraftStorageEndpoint storageEndpoint() {
        return storageEndpoint;
    }

    private CraftStorageEndpoint endpointFor(@Nullable CraftStorageEndpoint endpoint) {
        return endpoint != null ? endpoint : storageEndpoint;
    }

    /** Attach a correlation context for structured log output. */
    public void setLogContext(@Nullable CraftLogContext ctx) {
        this.logContext = ctx;
    }

    private String fmt(String message) {
        return logContext != null ? logContext.format(message) : message;
    }

    // ── state guards ─────────────────────────────────────────────

    private void requireState(State... allowed) {
        for (State s : allowed) {
            if (state == s) return;
        }
        throw RSICraftException.ledgerStateViolation(
                Arrays.toString(allowed), state.name());
    }

    private void transition(State to) {
        LOGGER.debug(fmt("Ledger {} → {}"), state, to);
        Diagnostics.record(Diagnostics.Category.LEDGER_RESERVE,
                state + "→" + to + " entries=" + entries.size());
        state = to;
    }

    private void recordEntry(Entry e) {
        ResourceLocation rl = BuiltInRegistries.ITEM.getKey(e.template.getItem());
        String itemId = rl != null ? rl.toString()
                : ItemStackUtils.registryId(e.template);
        Diagnostics.record(Diagnostics.Category.LEDGER_RESERVE,
                "reserve item=" + itemId + " count=" + e.count + " src=" + e.source);
        entries.add(e);
        entriesById.put(e.id, e);
    }

    private void forgetEntry(Entry entry) {
        entriesById.remove(entry.id);
        if (extensionHistory != null && entry.extensionShare != null) {
            extensionHistory.remove(entry.extensionShare.source(), entry.id);
        }
    }

    private void clearEntries() {
        entries.clear();
        entriesById.clear();
        extensionHistory = null;
    }

    // ── reservations ─────────────────────────────────────────────

    /** 按物品和 NBT 精确预留，并保留来源以便退款。 */
    @Nonnull
    public ItemStack reserveExactToEndpoint(
            @Nonnull ItemStack template, int count,
            @Nullable CraftStorageEndpoint endpoint, @Nonnull ServerPlayer player,
            @Nullable ResourceKey<Level> altarDim, @Nullable BlockPos altarPos) {
        requireState(State.IDLE, State.RESERVING);
        if (materialAccount != null) return reserveAccount(Ingredient.of(template), template, count, player, endpoint);
        if (count <= 0 || template.isEmpty()) return ItemStack.EMPTY;
        if (state == State.IDLE) transition(State.RESERVING);

        Ingredient ingredient = Ingredient.of(template.copyWithCount(1));
        CraftStorageEndpoint selected = endpoint != null ? endpoint : storageEndpoint;
        if (selected != null) {
            ItemStack stored = reserveExactFromEndpoint(template, count, selected, player);
            if (!stored.isEmpty()) return stored;
            if (reserveExactInventoryAvailability(player, template, count)) {
                ItemStack reserved = template.copyWithCount(count);
                recordEntry(new Entry(Source.PLAYER_INVENTORY, ingredient, reserved, null,
                        null, null, null, true));
                return reserved;
            }
            return ItemStack.EMPTY;
        }

        CraftStorageEndpoint binding = bindingHook.resolveBinding(
                player, altarDim, altarPos).orElse(null);
        if (binding != null) {
            ItemStack reserved = reserveExactFromEndpoint(template, count, binding, player);
            if (!reserved.isEmpty()) return reserved;
        }

        if (reserveExactInventoryAvailability(player, template, count)) {
            ItemStack reserved = template.copyWithCount(count);
            recordEntry(new Entry(Source.PLAYER_INVENTORY, ingredient, reserved, null,
                    null, null, null, true));
            return reserved;
        }
        return ItemStack.EMPTY;
    }

    public ItemStack reserve(Ingredient ingredient, int count,
                             @Nullable CraftStorageEndpoint endpoint, ServerPlayer player,
                             @Nullable ResourceKey<Level> altarDim, @Nullable BlockPos altarPos) {
        requireState(State.IDLE, State.RESERVING);
        if (materialAccount != null) return reserveAccount(ingredient, null, count, player, endpoint);
        if (count <= 0 || ingredient.isEmpty()) return ItemStack.EMPTY;
        if (state == State.IDLE) transition(State.RESERVING);

        CraftStorageEndpoint selected = endpoint != null ? endpoint : storageEndpoint;
        if (selected != null) {
            return reserveAcrossEndpointAndInventory(ingredient, count, selected, player);
        }

        CraftStorageEndpoint binding = bindingHook.resolveBinding(
                player, altarDim, altarPos).orElse(null);
        if (binding != null) {
            ItemStack matched = reserveAcrossEndpointAndInventory(
                    ingredient, count, binding, player);
            if (!matched.isEmpty()) return matched;
        }
        return reserveFromInventory(ingredient, count, player);
    }

    /** 先使用 endpoint 的可用部分，剩余数量再从玩家背包补足。 */
    private ItemStack reserveAcrossEndpointAndInventory(
            Ingredient ingredient, int count, CraftStorageEndpoint endpoint,
            ServerPlayer player) {
        if (hasPreferredResonanceReservations()) {
            ItemStack stored = reserveFromEndpoint(ingredient, count, endpoint, player);
            return stored.isEmpty() ? reserveFromInventory(ingredient, count, player) : stored;
        }

        int endpointCount = Math.min(count,
                countAvailableInEndpoint(endpoint, ingredient, player));
        if (endpointCount <= 0) {
            return reserveFromInventory(ingredient, count, player);
        }

        int mark = reservationMark();
        ItemStack fromEndpoint = reserveFromEndpoint(
                ingredient, endpointCount, endpoint, player);
        if (fromEndpoint.isEmpty() || fromEndpoint.getCount() != endpointCount) {
            cancelReservationsSince(mark);
            return reserveFromInventory(ingredient, count, player);
        }

        int remaining = count - endpointCount;
        if (remaining <= 0) return fromEndpoint;

        ItemStack fromInventory = reserveFromInventory(ingredient, remaining, player);
        if (fromInventory.isEmpty() || fromInventory.getCount() != remaining) {
            cancelReservationsSince(mark);
            return reserveFromInventory(ingredient, count, player);
        }
        if (!MaterialMatcher.equivalentRuntimeFragment(fromEndpoint, fromInventory)) {
            // 单个返回栈不能安全表示两种运行时变体，仅在该槽位能完全由背包满足时回退。
            cancelReservationsSince(mark);
            return reserveFromInventory(ingredient, count, player);
        }
        return fromEndpoint.copyWithCount(count);
    }

    private int countAvailableInEndpoint(
            CraftStorageEndpoint endpoint, Ingredient ingredient, ServerPlayer player) {
        StorageSnapshot snapshot = reservationSnapshot(endpoint, player);
        if (snapshot == null) return 0;
        Map<StackKey, Long> available = new LinkedHashMap<>();
        for (StoredItem stored : snapshot.match(ingredient).items()) {
            StackKey key =
                    StackKey.of(stored.stack(), true);
            available.merge(key, stored.amount(), ExtractionLedger::saturatedAdd);
        }
        long total = 0L;
        for (Map.Entry<StackKey, Long> entry : available.entrySet()) {
            long unreserved = Math.max(0L,
                    entry.getValue() - pendingNet.getOrDefault(entry.getKey(), 0L));
            total = saturatedAdd(total, unreserved);
            if (total >= Integer.MAX_VALUE) return Integer.MAX_VALUE;
        }
        return (int) total;
    }

    /** 按物品和 NBT 精确预留，同一份需求可以由所选存储后端和随身库存共同满足。 */
    @Nonnull
    public ItemStack reserveExactAcrossNetworkAndInventory(
            @Nonnull ItemStack template, int count,
            @Nullable CraftStorageEndpoint endpoint, @Nonnull ServerPlayer player) {
        return reserveAcrossNetworkAndInventory(template, count, endpoint, player, false);
    }

    /** 槽位绑定是图上的精确身份，运行时不得换用其他变体。 */
    public ItemStack reserveBoundSlotInput(ItemStack template, int count,
                                   @Nullable CraftStorageEndpoint endpoint, ServerPlayer player) {
        return reserveAcrossNetworkAndInventory(template, count, endpoint, player, true);
    }

    private ItemStack reserveAcrossNetworkAndInventory(ItemStack template, int count,
                                                      @Nullable CraftStorageEndpoint endpoint,
                                                      ServerPlayer player, boolean strict) {
        requireState(State.IDLE, State.RESERVING);
        if (materialAccount != null) return reserveAccount(Ingredient.of(template), template, count, player, endpoint, strict);
        if (count <= 0 || template.isEmpty()) return ItemStack.EMPTY;
        if (state == State.IDLE) transition(State.RESERVING);
        CraftStorageEndpoint selected = endpoint != null ? endpoint : storageEndpoint;
        if (selected != null) setStorageEndpoint(selected);
        var network = countExactAvailableInEndpoint(selected, template, player, strict);
        int endpointAvailable = (int) Math.min(Integer.MAX_VALUE, network.available());
        // 网络先取；已足量时，读取随身来源不会改变分配。
        int inventoryAvailable = endpointAvailable >= count ? 0 : (int) Math.min(Integer.MAX_VALUE,
                countExactAvailableInInventory(player, template, strict));
        if (!network.snapshotReadable() && inventoryAvailable < count) {
            recordNetworkReadFailure(network.detail());
            return ItemStack.EMPTY;
        }
        int[] allocation = allocateExactAcrossSources(count, endpointAvailable, inventoryAvailable);
        if (allocation.length == 0) return ItemStack.EMPTY;
        int networkCount = allocation[0];
        int inventoryCount = allocation[1];

        int mark = reservationMark();
        if (networkCount > 0
                && (selected == null
                || reserveExactFromEndpoint(template, networkCount, selected, player, strict).isEmpty())) {
            cancelReservationsSince(mark);
            return ItemStack.EMPTY;
        }
        if (inventoryCount > 0 && !reserveExactInventory(template, inventoryCount, player, strict)) {
            cancelReservationsSince(mark);
            return ItemStack.EMPTY;
        }
        return template.copyWithCount(count);
    }

    private boolean reserveExactInventory(ItemStack template, int count, ServerPlayer player, boolean strict) {
        if (!reserveExactInventoryAvailability(player, template, count, strict)) return false;
        if (state == State.IDLE) transition(State.RESERVING);
        Entry entry = new Entry(Source.PLAYER_INVENTORY, Ingredient.of(template.copyWithCount(1)),
                template.copyWithCount(count), null, null, null, null, true);
        entry.strictSlotIdentity = strict;
        recordEntry(entry);
        return true;
    }

    /** 只读核对精确库存，读取失败时不能判为缺料。 */
    public @Nullable PlannedMaterialShortage readPlannedShortage(ItemStack template, long total, ServerPlayer player) {
        var network = countExactAvailableInEndpoint(storageEndpoint, template, player);
        if (!network.snapshotReadable()) return null;
        long inventory = countExactAvailableInInventory(player, template);
        return saturatedAdd(network.available(), inventory) >= total ? null
                : new PlannedMaterialShortage(MaterialKey.of(template), total, network.available(), inventory);
    }

    /** 按已确认计划中的材料源和份额补足实物缺口。 */
    public boolean reservePlannedMaterial(ItemStack template, long total, Map<ResourceLocation, Long> sources,
                                   @Nullable RegisteredMaterialSources.StockSnapshot expectedQuote, ServerPlayer player) {
        var network = countExactAvailableInEndpoint(storageEndpoint, template, player);
        long inventory = network.snapshotReadable() && network.available() >= total ? 0L
                : countExactAvailableInInventory(player, template);
        // 网络状态未知时，只允许完全由随身库存供料且未报价的需求。
        if (!network.snapshotReadable() && (!sources.isEmpty() || inventory < total)) {
            recordNetworkReadFailure(network.detail());
            return false;
        }
        long nativeCount = Math.min(total, saturatedAdd(network.available(), inventory));
        long quoted = sources.values().stream().reduce(0L, Math::addExact);
        if (total - nativeCount != quoted) {
            if (!sources.isEmpty()) return quoteChanged();
            if (extensionContext != null && !RegisteredMaterialSources.capture(extensionContext).budget()
                    .take(StackKey.of(template, true), total - nativeCount).isEmpty()) {
                return quoteChanged();
            }
            plannedMaterialShortage = new PlannedMaterialShortage(MaterialKey.of(template), total,
                    network.available(), inventory);
            return false;
        }
        if (total > 0L && network.snapshotReadable() && network.available() >= total
                && sources.isEmpty() && storageEndpoint != null && materialAccount == null
                && !hasPreferredResonanceReservations() && !template.isEmpty()) {
            requireState(State.IDLE, State.RESERVING);
            if (state == State.IDLE) transition(State.RESERVING);
            StackKey pendingKey = StackKey.of(template, true);
            // 各片属于同一份材料需求，用同一个配料对象让提交复验核对总量。
            Ingredient ingredient = Ingredient.of(template.copyWithCount(1));
            // 已扣除当前预留量；这里没有实物操作或外部来源回调，提交前仍重新核对。
            for (long remaining = total; remaining > 0L; ) {
                int part = (int) Math.min(Integer.MAX_VALUE, remaining);
                recordExactNetworkReservation(template, part, storageEndpoint, false, pendingKey, ingredient);
                remaining -= part;
            }
            return true;
        }
        while (nativeCount > 0) {
            int part = (int) Math.min(Integer.MAX_VALUE, nativeCount);
            boolean reserved = network.snapshotReadable()
                    ? !reserveExactAcrossNetworkAndInventory(template, part, storageEndpoint, player).isEmpty()
                    : reserveExactInventory(template, part, player, false);
            if (!reserved) return false;
            nativeCount -= part;
        }
        if (sources.isEmpty()) return true;
        if (extensionContext == null) return quoteChanged();
        if (extensionBudget == null) {
            extensionStock = RegisteredMaterialSources.capture(extensionContext);
            extensionBudget = extensionStock.budget();
        }
        if (state == State.IDLE) transition(State.RESERVING);
        var key = StackKey.of(template, true);
        Ingredient ingredient = Ingredient.of(template);
        for (var source : sources.entrySet()) {
            var plannedShare = new RegisteredMaterialSources.Share(source.getKey(), key, source.getValue());
            if ((expectedQuote != null && !expectedQuote.isEmpty()
                    && !expectedQuote.hasSameTerms(extensionStock, plannedShare))
                    || !extensionBudget.retain(plannedShare)) return quoteChanged();
            long remaining = source.getValue();
            while (remaining > 0) {
                int part = (int) Math.min(remaining, Integer.MAX_VALUE);
                var share = new RegisteredMaterialSources.Share(source.getKey(), key, part);
                var previous = extensionHistory == null ? List.<RSICraftingMaterialSources.Allocation>of()
                        : extensionHistory.earlier(share.source());
                var requested = new RSICraftingMaterialSources.Allocation(template, part);
                var reservation = RegisteredMaterialSources.reserve(share.source(), extensionContext, requested, previous);
                if (reservation.isEmpty()) return quoteChanged();
                var entry = new Entry(Source.REGISTERED, ingredient, template.copyWithCount(part),
                        null, null, null, null, true);
                entry.extensionShare = share;
                entry.extensionReservation = reservation.get();
                recordEntry(entry);
                if (extensionHistory == null) extensionHistory = new RegisteredMaterialSources.ReservationHistory();
                extensionHistory.add(share.source(), entry.id, requested);
                remaining -= part;
            }
        }
        return true;
    }

    private boolean quoteChanged() {
        reservationFailure = QUOTE_CHANGED;
        return false;
    }

    private void recordNetworkReadFailure(String detail) {
        reservationFailure = Component.translatable("rsi.async.abort.material_network_read", detail);
    }

    private void releaseRegisteredReservations() {
        for (Entry entry : entries) releaseRegisteredReservation(entry);
    }

    private void releaseRegisteredReservation(Entry entry) {
        if (entry.extensionReservation == null) return;
        var reservation = entry.extensionReservation;
        entry.extensionReservation = null;
        try {
            reservation.release();
        } catch (RuntimeException | LinkageError failure) {
            LOGGER.warn("[RSI-Ledger] Could not release reservation for {}", entry.extensionShare.source(), failure);
        }
    }

    private ItemStack reserveExactFromEndpoint(@Nonnull ItemStack template, int count,
                                               @Nonnull CraftStorageEndpoint endpoint,
                                               @Nonnull ServerPlayer player) {
        return reserveExactFromEndpoint(template, count, endpoint, player, false);
    }

    private ItemStack reserveExactFromEndpoint(ItemStack template, int count,
                                               CraftStorageEndpoint endpoint, ServerPlayer player, boolean strict) {
        ItemStack resonance = reserveFromPreferredResonance(
                Ingredient.of(template.copyWithCount(1)), template, count, endpoint, player, strict);
        if (!resonance.isEmpty()) return resonance;
        var snapshot = reservationSnapshot(endpoint, player);
        StackKey pendingKey = StackKey.of(template, true);
        long available = snapshot == null ? 0L
                : snapshot.countExact(endpoint.session().itemKey(template));
        available -= pendingNet.getOrDefault(pendingKey, 0L);
        if (available < count) {
            return ItemStack.EMPTY;
        }
        return recordExactNetworkReservation(template, count, endpoint, strict, pendingKey,
                Ingredient.of(template.copyWithCount(1)));
    }

    private ItemStack recordExactNetworkReservation(ItemStack template, int count, CraftStorageEndpoint endpoint,
                                                    boolean strict, StackKey pendingKey, Ingredient ingredient) {
        ItemStack reserved = template.copyWithCount(count);
        pendingNet.merge(pendingKey, (long) count, ExtractionLedger::saturatedAdd);
        Entry entry = new Entry(Source.NETWORK, ingredient, reserved, null, null, null, endpoint, true);
        entry.strictSlotIdentity = strict;
        recordEntry(entry);
        return reserved;
    }

    static int[] allocateExactAcrossSources(int needed, int networkAvailable, int inventoryAvailable) {
        if (needed <= 0 || networkAvailable < 0 || inventoryAvailable < 0
                || (long) networkAvailable + inventoryAvailable < needed) {
            return new int[0];
        }
        int fromNetwork = Math.min(needed, networkAvailable);
        return new int[]{fromNetwork, needed - fromNetwork};
    }

    @Nonnull
    public ItemStack reserveFromInventory(@Nonnull Ingredient ingredient, int count, @Nonnull ServerPlayer player) {
        requireState(State.IDLE, State.RESERVING);
        if (materialAccount != null) return reserveAccount(ingredient, null, count, player, null);
        if (count <= 0 || ingredient.isEmpty()) return ItemStack.EMPTY;
        if (state == State.IDLE) transition(State.RESERVING);

        ItemStack matched = findAvailableInInventory(player, ingredient, count);
        if (matched.isEmpty()) return ItemStack.EMPTY;

        ItemStack template = matched.copyWithCount(count);
        recordEntry(new Entry(Source.PLAYER_INVENTORY, ingredient, template.copy(), null, null, null, null));
        return template;
    }

    /** 调用方必须先验证端点的提取权限。 */
    @Nonnull
    public ItemStack reserveFromEndpoint(@Nonnull Ingredient ingredient, int count,
                                         @Nonnull CraftStorageEndpoint endpoint,
                                         @Nonnull ServerPlayer player) {
        requireState(State.IDLE, State.RESERVING);
        if (materialAccount != null) return reserveAccount(ingredient, null, count, player, endpoint);
        if (count <= 0 || ingredient.isEmpty()) return ItemStack.EMPTY;
        if (state == State.IDLE) transition(State.RESERVING);
        setStorageEndpoint(endpoint);
        ItemStack resonance = reserveFromPreferredResonance(
                ingredient, ItemStack.EMPTY, count, endpoint, player);
        if (!resonance.isEmpty()) return resonance;
        // 装桶、装瓶由容器配方分开预留空容器和流体，成品只按真实库存预留。
        var snapshot = reservationSnapshot(endpoint, player);
        if (snapshot == null) return ItemStack.EMPTY;
        EndpointReservation reservation = reserveEndpointMatches(
                snapshot.match(ingredient).items(), count, pendingNet);
        if (reservation.template().isEmpty()) return ItemStack.EMPTY;
        // 保留原始匹配条件，提交时可从多个符合标签或谓词的变体中扣料。
        ItemStack reserved = reservation.template();
        Entry entry = new Entry(Source.NETWORK, ingredient, reserved.copy(), null, null,
                null, endpoint, CustomToolIngredientHooks.isSpecialToolIngredient(ingredient));
        entry.pendingNetworkAllocation.putAll(reservation.allocations());
        recordEntry(entry);
        return reserved;
    }

    static EndpointReservation reserveEndpointMatches(
            List<StoredItem> matches, int count,
            Map<StackKey, Long> pending) {
        if (count <= 0) return EndpointReservation.EMPTY;
        ItemStack template = ItemStack.EMPTY;
        Map<StackKey, Long> allocations = new LinkedHashMap<>();
        Map<StackKey, Long> seenAmounts = new HashMap<>();
        int remaining = count;
        for (var stored : matches) {
            if (remaining <= 0) break;
            ItemStack stack = stored.stack();
            StackKey key = StackKey.of(stack, true);
            // 后端中多个物品键可能对应同一个合成键；从累计库存中只扣一次已有预留。
            long available = seenAmounts.merge(key, stored.amount(), ExtractionLedger::saturatedAdd);
            long unreserved = Math.max(0L,
                    available - pending.getOrDefault(key, 0L)
                            - allocations.getOrDefault(key, 0L));
            int contribution = (int) Math.min(remaining, unreserved);
            if (contribution <= 0) continue;
            if (template.isEmpty()) template = stack;
            allocations.merge(key, (long) contribution, ExtractionLedger::saturatedAdd);
            remaining -= contribution;
            if (remaining == 0) break;
        }
        if (remaining > 0) return EndpointReservation.EMPTY;
        allocations.forEach((key, amount) ->
                pending.merge(key, amount, ExtractionLedger::saturatedAdd));
        return new EndpointReservation(template.copyWithCount(count), Map.copyOf(allocations));
    }

    record EndpointReservation(ItemStack template,
                               Map<StackKey, Long> allocations) {
        private static final EndpointReservation EMPTY =
                new EndpointReservation(ItemStack.EMPTY, Map.of());
    }

    private ItemStack reserveFromPreferredResonance(
            Ingredient requested, ItemStack exactTemplate, int count,
            CraftStorageEndpoint endpoint, ServerPlayer player) {
        return reserveFromPreferredResonance(requested, exactTemplate, count, endpoint, player, false);
    }

    private ItemStack reserveFromPreferredResonance(
            Ingredient requested, ItemStack exactTemplate, int count,
            CraftStorageEndpoint endpoint, ServerPlayer player, boolean strict) {
        if (!materialSources.storageNetwork()
                || preferredResonanceIngredients.isEmpty() || count <= 0) return ItemStack.EMPTY;
        for (ResonanceStorageView view : ResonanceStorageResolvers.resolveForEndpoint(endpoint, player)) {
            for (ResonanceStorageView.StoredStack stored : view.storedStacks()) {
                ItemStack stack = stored.stack();
                if (stack.isEmpty() || !IngredientMatcher.test(requested, stack)
                        || !matchesPreferredResonanceIngredient(stack)) continue;
                if (!exactTemplate.isEmpty()
                        && !matchesIdentity(exactTemplate, stack, strict)) continue;
                ResonanceReservationKey key = new ResonanceReservationKey(
                        view.backendId(), stored.slot(), StackKey.of(stack, true));
                long available = stack.getCount() - pendingResonance.getOrDefault(key, 0L);
                if (available < count) continue;
                ItemStack reserved = stack.copyWithCount(count);
                pendingResonance.merge(key, (long) count, ExtractionLedger::saturatedAdd);
                Entry entry = Entry.resonance(requested, reserved, view, stored.slot(), key);
                entry.strictSlotIdentity = strict;
                recordEntry(entry);
                return reserved;
            }
        }
        return ItemStack.EMPTY;
    }

    private boolean matchesPreferredResonanceIngredient(ItemStack stack) {
        for (Ingredient preferred : preferredResonanceIngredients) {
            if (IngredientMatcher.test(preferred, stack)) return true;
        }
        return false;
    }

    public int reserveUpToFromMainInventoryThenEndpoint(
            @Nonnull Ingredient ingredient, int limit, @Nonnull ServerPlayer player,
            @Nullable CraftStorageEndpoint endpoint) {
        return reserveUpToFromInventoryThenEndpoint(ingredient, limit, player, endpoint, false);
    }

    /** 每种实际匹配的变体独立预留，也可从已启用的背包中取料。 */
    public int reserveUpToFromInventoryThenEndpoint(
            @Nonnull Ingredient ingredient, int limit, @Nonnull ServerPlayer player,
            @Nullable CraftStorageEndpoint endpoint, boolean includeBackpacks) {
        requireState(State.IDLE, State.RESERVING);
        if (limit <= 0 || ingredient.isEmpty()) return 0;
        if (materialAccount != null) {
            if (!canUseAccount(player, endpoint)) return 0;
            long available = 0L;
            for (var entry : materialAccount.available(player).entrySet()) {
                if (IngredientMatcher.test(ingredient, entry.getKey().toStack())) {
                    available = saturatedAdd(available, entry.getValue());
                    if (available >= limit) break;
                }
            }
            int count = (int) Math.min(limit, available);
            return reserveAccount(ingredient, null, count, player, endpoint).getCount();
        }


        LinkedHashMap<StackKey, ItemStack> inventoryTemplates = new LinkedHashMap<>();
        LinkedHashMap<StackKey, Long> inventoryCounts = new LinkedHashMap<>();
        List<ItemStack> inventory = selectedMainInventory(player);
        if (includeBackpacks) {
            inventory = new ArrayList<>(inventory);
            for (IItemHandler backpack : selectedBackpackInventories(player)) {
                for (int slot = 0; slot < backpack.getSlots(); slot++) {
                    ItemStack stack = readBackpackSlot(backpack, slot);
                    if (!stack.isEmpty() && InventoryProtectionPolicy.mayUseFromBackpack(stack, ingredient)) {
                        inventory.add(stack);
                    }
                }
            }
        }
        collectMatchingAvailability(inventory, ingredient, pendingInv,
                inventoryTemplates, inventoryCounts);
        int inventoryAvailable = saturatedSum(inventoryCounts.values(), List.of());

        LinkedHashMap<StackKey, ItemStack> networkTemplates = new LinkedHashMap<>();
        LinkedHashMap<StackKey, Long> networkCounts = new LinkedHashMap<>();
        CraftStorageEndpoint selected = endpoint != null ? endpoint : storageEndpoint;
        if (selected != null && inventoryAvailable < limit) {
            List<ItemStack> stored = endpointEntries(selected, player);
            collectMatchingAvailability(stored, ingredient, pendingNet,
                    networkTemplates, networkCounts);
        }

        int networkAvailable = saturatedSum(networkCounts.values(), List.of());
        int[] allocation = allocateInventoryFirst(limit, inventoryAvailable, networkAvailable);
        int target = allocation[0] + allocation[1];
        if (target <= 0) return 0;
        if (state == State.IDLE) transition(State.RESERVING);

        int remaining = reserveCandidates(inventoryTemplates, inventoryCounts, pendingInv,
                ingredient, allocation[0], Source.PLAYER_INVENTORY, null);
        if (remaining != 0) {
            throw new IllegalStateException("inventory availability changed while reserving");
        }
        remaining = reserveCandidates(networkTemplates, networkCounts, pendingNet,
                ingredient, allocation[1], Source.NETWORK, selected);
        if (remaining != 0) {
            throw new IllegalStateException("network availability changed while reserving");
        }
        return target;
    }

    static int[] allocateInventoryFirst(int needed, int inventoryAvailable, int networkAvailable) {
        if (needed <= 0 || inventoryAvailable < 0 || networkAvailable < 0) return new int[]{0, 0};
        int inventory = Math.min(needed, inventoryAvailable);
        int network = Math.min(needed - inventory, networkAvailable);
        return new int[]{inventory, network};
    }

    private static int saturatedSum(Collection<? extends Number> first,
                                    Collection<? extends Number> second) {
        long total = 0L;
        for (Number value : first) {
            total = Math.min(Integer.MAX_VALUE, total + Math.max(0L, value.longValue()));
        }
        for (Number value : second) {
            total = Math.min(Integer.MAX_VALUE, total + Math.max(0L, value.longValue()));
        }
        return (int) total;
    }

    private static void collectMatchingAvailability(
            Collection<ItemStack> stacks, Ingredient ingredient,
            Map<StackKey, Long> pending,
            LinkedHashMap<StackKey, ItemStack> templates,
            LinkedHashMap<StackKey, Long> counts) {
        for (ItemStack stack : stacks) {
            if (stack.isEmpty() || !IngredientMatcher.test(ingredient, stack)) continue;
            StackKey key = StackKey.of(stack, true);
            templates.putIfAbsent(key, stack.copyWithCount(1));
            counts.merge(key, (long) stack.getCount(), ExtractionLedger::saturatedAdd);
        }
        counts.replaceAll((key, count) ->
                Math.max(0L, count - pending.getOrDefault(key, 0L)));
        counts.entrySet().removeIf(entry -> entry.getValue() <= 0);
    }

    private int reserveCandidates(
            LinkedHashMap<StackKey, ItemStack> templates,
            LinkedHashMap<StackKey, Long> counts,
            Map<StackKey, Long> pending, Ingredient ingredient,
            int needed, Source source, @Nullable CraftStorageEndpoint sourceEndpoint) {
        int remaining = needed;
        for (var candidate : counts.entrySet()) {
            if (remaining <= 0) break;
            int take = (int) Math.min(remaining, candidate.getValue());
            if (take <= 0) continue;
            ItemStack template = templates.get(candidate.getKey());
            pending.merge(candidate.getKey(), (long) take, ExtractionLedger::saturatedAdd);
            recordEntry(new Entry(source, ingredient, template.copyWithCount(take), null,
                    null, null, sourceEndpoint, true));
            remaining -= take;
        }
        return remaining;
    }

    // 提交分为预检、批量提取和确认三个阶段。
    /** 兼容旧调用签名的端点入口，实际提交仍走统一的端点实现。 */
    public boolean commit(@Nullable CraftStorageEndpoint endpoint,
                          @Nonnull ServerPlayer player) {
        return commitToEndpoint(endpoint, player);
    }

    public boolean commitToEndpoint(@Nullable CraftStorageEndpoint endpoint,
                                    @Nonnull ServerPlayer player) {
        return commitToEndpoint(endpoint, player, () -> true);
    }

    public boolean commitToEndpoint(@Nullable CraftStorageEndpoint endpoint, @Nonnull ServerPlayer player,
                             BooleanSupplier stillValid) {
        if (state == State.COMMITTED) return true;
        refundOwner = player.getUUID();
        refundServer = player.server;
        refundActor = player;
        // 空账本允许直接提交，不提取任何物品。
        if (state == State.IDLE && entries.isEmpty()) {
            transition(State.COMMITTED);
            return true;
        }
        requireState(State.RESERVING, State.RESERVED);

        if (entries.isEmpty()) {
            transition(State.COMMITTED);
            return true;
        }

        transition(State.COMMITTING);

        boolean ready;
        try {
            ready = preCheck(endpoint, player) && stillValid.getAsBoolean();
        } catch (RuntimeException | LinkageError failure) {
            LOGGER.warn("[RSI-Ledger] Material pre-check failed before extraction", failure);
            ready = false;
        }
        if (!ready) {
            commitFailureDetail = "材料提取前检查失败";
            LOGGER.warn(fmt("Ledger commit pre-check failed, rolling back"));
            releaseUncommittedAccountReservations();
            releaseRegisteredReservations();
            transition(State.ROLLED_BACK);
            return false;
        }

        // 第二阶段：批量提取。
        List<ExtractRecord> extracted = new ArrayList<>(entries.size());
        boolean extractionFailed = false;
        Entry extractingEntry = null;
        try {
            for (Entry entry : entries) {
                if (!stillValid.getAsBoolean()) {
                    extractionFailed = true;
                    break;
                }
                extractingEntry = entry;
                StorageOperationResult result = extractOne(entry, endpoint, player);
                boolean transferUnknown = result.transferredAmount().isEmpty()
                        || result.kind() != StorageOperationResult.Kind.EXTRACT
                        || result.mode() != StorageOperationMode.PERFORM;
                if (transferUnknown) {
                    uncertainTransfers = true;
                    long confirmed = result.kind() == StorageOperationResult.Kind.EXTRACT
                            && result.mode() == StorageOperationMode.PERFORM
                            ? result.extractedStacks().stream().mapToLong(ItemStack::getCount).sum() : 0L;
                    recordUncertainMaterial(entry.template, Math.max(0L, entry.count - confirmed));
                }
                extracted.add(new ExtractRecord(entry.id, entry.source, result,
                        entry.altarDim, entry.altarPos, entry.sourceEndpoint));
                extractingEntry = null;
                boolean wrongSlotIdentity = entry.strictSlotIdentity && result.kind() == StorageOperationResult.Kind.EXTRACT
                        && result.extractedStacks().stream()
                        .anyMatch(stack -> !matchesIdentity(entry.template, stack, true));
                if (result.kind() != StorageOperationResult.Kind.EXTRACT
                        || !result.complete() || result.mode() != StorageOperationMode.PERFORM
                        || result.transferredAmount().orElse(-1L) != entry.count || wrongSlotIdentity) {
                    commitFailureStatus = wrongSlotIdentity ? StorageOperationStatus.INVALID_RESPONSE : result.status();
                    if (entry.source == Source.REGISTERED && !transferUnknown) reservationFailure = QUOTE_CHANGED;
                    ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(entry.template.getItem());
                    commitFailureDetail = "材料提取失败：" + itemId + "，需要 " + entry.count
                            + "，状态 " + commitFailureStatus + "，来源 " + entry.source
                            + "，诊断 " + result.diagnosticCode();
                    LOGGER.warn(fmt("Ledger commit: extraction incomplete for entry {} "
                                    + "(item {}, source {}, need {}, status {}, diagnostic {})"),
                            entry.id, itemId, entry.source, entry.count,
                            commitFailureStatus, result.diagnosticCode());
                    extractionFailed = true;
                    break;
                }
            }
            if (!extractionFailed && !stillValid.getAsBoolean()) extractionFailed = true;
        } catch (RuntimeException | LinkageError e) {
            uncertainTransfers = true;
            if (extractingEntry != null) {
                recordUncertainMaterial(extractingEntry.template, extractingEntry.count);
            }
            commitFailureDetail = "材料提取异常：" + e.getClass().getSimpleName();
            LOGGER.warn("[RSI-Ledger] Commit exception during extraction", e);
            extractionFailed = true;
        } finally {
            releaseRegisteredReservations();
        }
        if (extractionFailed) {
            releaseUncommittedAccountReservations();
            transition(State.ROLLED_BACK);
            rollbackExtractedPhases(extracted, player);
            return false;
        }

        // 直接修改玩家背包后，同步给客户端。
        boolean extractedFromInv = entries.stream().anyMatch(e -> e.source == Source.PLAYER_INVENTORY);
        if (extractedFromInv) {
            player.getInventory().setChanged();
            PlayerUtils.broadcastInventoryChanges(player);
        }

        for (ExtractRecord record : extracted) {
            Entry entry = entriesById.get(record.entryId);
            if (entry == null) {
                rollbackExtractedPhases(extracted, player);
                transition(State.ROLLED_BACK);
                return false;
            }
            entry.confirmExtracted(record.result.extractedStacks());
            entry.accountHeld = false;
        }
        MaterialAvailabilityCache.invalidate(player.getUUID());
        pendingNet.clear();
        pendingInv.clear();
        pendingResonance.clear();
        endpointEntryCache.clear();
        clearReservationSnapshot();
        transition(State.COMMITTED);
        return true;
    }

    /** 实际提取前再核对预留总量，避免其他系统改动库存后还按旧数量扣料。 */
    private boolean preCheck(@Nullable CraftStorageEndpoint endpoint, ServerPlayer player) {
        if (ownedNetworkTake != null) {
            // 先审全批预留的真实来源；不能已取部分公库实物后才发现某条偷偷改用了其他来源。
            for (Entry entry : entries) {
                if (!isOwnedNetworkEntry(entry, endpoint)) return false;
            }
        }
        if (materialAccount != null) return canUseAccount(player, endpoint);
        for (Entry entry : entries) {
            if (entry.extensionReservation == null) continue;
            try {
                if (!entry.extensionReservation.validate()) return quoteChanged();
            } catch (RuntimeException | LinkageError failure) {
                LOGGER.warn("[RSI-Ledger] Could not validate reservation for {}", entry.extensionShare.source(), failure);
                return quoteChanged();
            }
        }
        CraftStorageEndpoint selected = endpoint != null ? endpoint : storageEndpoint;
        if (extensionBudget != null) {
            // 材料源回调可能在预留后改变实物库存，按精确物品变体重新检查一次。
            clearReservationSnapshot();
            Set<StackKey> checked = new HashSet<>();
            for (Entry entry : entries) {
                if (entry.extensionShare == null || !checked.add(entry.extensionShare.key())) continue;
                var network = countExactAvailableInEndpoint(selected, entry.template, player);
                if (!network.snapshotReadable()) {
                    recordNetworkReadFailure(network.detail());
                    return false;
                }
                if (network.available() > 0L || countExactAvailableInInventory(player, entry.template) > 0L) {
                    return quoteChanged();
                }
            }
        }
        if (selected != null) {
            // Group reservations by ingredient for accurate per-type checking.
            Map<Ingredient, Long> neededByIngredient = new HashMap<>();
            for (Entry e : entries) {
                if (e.source == Source.NETWORK) {
                    neededByIngredient.merge(e.originalIngredient, (long) e.count,
                            ExtractionLedger::saturatedAdd);
                }
            }
            if (!neededByIngredient.isEmpty()) {
                StorageSnapshotResult result;
                if (extensionBudget != null) {
                    result = reservationSnapshotResult(selected, player);
                } else {
                    // 已按精确类型限定的准入账无需为自定义匹配器再读取整个网络。
                    var types = IngredientMatcher.itemTypesForAll(neededByIngredient.keySet());
                    result = selected.snapshot(player, types == null ? acquisitionItemTypes : types);
                }
                if (!result.successful()) {
                    recordNetworkReadFailure(result.status() + "/" + result.diagnosticCode());
                    return false;
                }
                var snapshot = result.snapshot().orElseThrow();
                for (var ingEntry : neededByIngredient.entrySet()) {
                    StorageSnapshot.MatchResult match = snapshot.match(ingEntry.getKey());
                    if (!match.successful()) return false;
                    long available = 0L;
                    for (var item : match.items()) {
                        available = saturatedAdd(available, item.amount());
                        if (available >= ingEntry.getValue()) break;
                    }
                    if (available < ingEntry.getValue()) {
                        LOGGER.warn(
                                "[RSI-Ledger] Pre-check endpoint: insufficient {} in storage (need {}, have {})",
                                describeIngredient(ingEntry.getKey()),
                                ingEntry.getValue(), available);
                        return false;
                    }
                }
                return preCheckResonance();
            }
        }
        return preCheckResonance();
    }

    private boolean preCheckResonance() {
        for (Entry entry : entries) {
            if (entry.source != Source.RESONANCE_DISK) continue;
            if (entry.resonanceView == null) return false;
            ItemStack simulated = entry.resonanceView.extractExactView(
                    entry.resonanceSlot, entry.template, entry.count, true);
            if (simulated.getCount() != entry.count
                    || !matchesIdentity(entry.template, simulated, entry.strictSlotIdentity)) {
                LOGGER.warn(
                        "[RSI-Ledger] Resonance tool changed before commit: backend={} slot={} expected={}",
                        entry.resonanceView.backendId(), entry.resonanceSlot, entry.template);
                return false;
            }
        }
        // Player inventory entries are verified at extraction time
        // since inventory can change between reservation and commit.
        return true;
    }

    /** 回滚时把实际提取的实物退回原来源。 */
    private void rollbackExtractedPhases(List<ExtractRecord> extracted, ServerPlayer player) {
        for (ExtractRecord rec : extracted) {
            if (rec.result.kind() != StorageOperationResult.Kind.EXTRACT
                    || rec.result.mode() != StorageOperationMode.PERFORM) continue;
            List<ItemStack> fragments = new ArrayList<>(rec.result.extractedStacks());
            fragments.addAll(rec.result.recoveryStacks());
            for (ItemStack s : fragments) {
                try {
                    rollbackFragment(rec, s, player);
                } catch (RuntimeException | LinkageError failure) {
                    logUncertainRefund(rec.entryId, s, failure.getClass().getSimpleName());
                }
            }
        }
    }

    private void rollbackFragment(ExtractRecord rec, ItemStack s, ServerPlayer player) {
        if (s.isEmpty()) return;
        if (rec.source == Source.TASK_ACCOUNT) {
            Entry entry = entriesById.get(rec.entryId);
            if (entry != null) releaseAccountReservation(entry);
            return;
        }
        if (ownedNetworkRefund != null) {
            ownedNetworkRefund.accept(s);
            return;
        }
        CraftStorageEndpoint destination = rec.sourceEndpoint != null
                ? rec.sourceEndpoint : storageEndpoint;
        if (rec.source == Source.REGISTERED) {
            refundLeftoverToPlayerOrStorage(s, player, destination);
            return;
        }
        if (FluidTokenItem.isToken(s)) {
            ItemStack leftover = destination == null ? s : refundRemainder(
                    CraftStorageEndpoint.insertInternal(destination, player, s, false), rec.entryId, s);
            if (!leftover.isEmpty()) {
                CraftFluidRecovery.retainToEndpoint(
                        player.server, player.getUUID(), player, leftover, destination);
            }
            return;
        }
        switch (rec.source) {
            case ALTAR_BINDING, NETWORK -> {
                ItemStack leftover = destination == null ? s : refundRemainder(
                        CraftStorageEndpoint.insertInternal(destination, player, s, false), rec.entryId, s);
                if (!leftover.isEmpty()) {
                    PlayerUtils.safeGiveToStorage(player, leftover, destination);
                }
            }
            case RESONANCE_DISK -> {
                Entry entry = entriesById.get(rec.entryId);
                if (entry == null || entry.resonanceView == null) {
                    PlayerUtils.safeGiveToStorage(player, s, destination);
                    return;
                }
                ItemStack remainder = entry.resonanceView.insertView(
                        entry.resonanceSlot, s, s.getCount(), false);
                entry.resonanceView.markDirty(player);
                if (!remainder.isEmpty()) {
                    PlayerUtils.safeGiveToStorage(player, remainder, destination);
                }
            }
            case PLAYER_INVENTORY -> PlayerUtils.safeGiveToStorage(player, s, destination);
            case TASK_ACCOUNT, REGISTERED -> throw new IllegalStateException("退款已由来源专用路径处理");
        }
    }

    private ItemStack refundRemainder(StorageOperationResult result, int entryId, ItemStack stack) {
        if (result == null || result.kind() != StorageOperationResult.Kind.INSERT
                || result.mode() != StorageOperationMode.PERFORM
                || result.requestedAmount() != stack.getCount() || result.transferredAmount().isEmpty()) {
            logUncertainRefund(entryId, stack, "退款回执无法确认实际转移");
            return ItemStack.EMPTY;
        }
        var remainder = result.remainder();
        if (remainder.isEmpty()) {
            logUncertainRefund(entryId, stack, result.status().name());
        } else {
            ItemStack left = remainder.orElseThrow();
            long transferred = result.transferredAmount().orElseThrow();
            if (transferred < 0L || transferred > stack.getCount()
                    || transferred + left.getCount() != stack.getCount()
                    || (!left.isEmpty() && !MaterialMatcher.equivalentRuntimeFragment(stack, left))) {
                logUncertainRefund(entryId, stack, "退款回执身份或数量不符");
                return ItemStack.EMPTY;
            }
        }
        return remainder.orElse(ItemStack.EMPTY);
    }

    private void logUncertainRefund(int entryId, ItemStack stack, String reason) {
        uncertainTransfers = true;
        recordUncertainMaterial(stack, stack.getCount());
        // Unknown transfer amounts must not be retried: storage may have
        // accepted the item before reporting an exception.
        if (REFUND_LOGS.allow(reason)) {
            LOGGER.error("[RSI-Ledger] Refund outcome unknown; not retried: entry={} item={} count={} reason={}",
                    entryId, ItemStackUtils.registryId(stack),
                    stack.getCount(), reason);
        }
    }

    private void recordUncertainMaterial(ItemStack stack, long amount) {
        if (stack == null || stack.isEmpty() || amount <= 0L) return;
        uncertainMaterialTransfers.add(new UncertainMaterialTransfer(stack, amount));
    }

    public record UncertainMaterialTransfer(ItemStack stack, long amount) {
        public UncertainMaterialTransfer {
            stack = stack == null ? ItemStack.EMPTY : stack.copy();
        }

        @Override public ItemStack stack() { return stack.copy(); }

        private UncertainMaterialTransfer copy() {
            return new UncertainMaterialTransfer(stack, amount);
        }
    }

    /** Lightweight record for extracted items during commit rollback. */
    private record ExtractRecord(int entryId, Source source, StorageOperationResult result,
                                 @Nullable ResourceKey<Level> altarDim,
                                 @Nullable BlockPos altarPos,
                                 @Nullable CraftStorageEndpoint sourceEndpoint) {}

    /** 未提交时释放预留；已提交时退回账本仍持有的实物。 */
    public void rollback(@Nullable ServerPlayer player) {
        if (state == State.IDLE || state == State.ROLLED_BACK) return;
        if (state == State.COMMITTED) {
            refundCommitted(null, player);
            return;
        }
        requireState(State.RESERVING, State.RESERVED, State.COMMITTING);
        releaseReservations(player);
        transition(State.ROLLED_BACK);
    }

    private void releaseReservations(@Nullable ServerPlayer player) {
        releaseUncommittedAccountReservations();
        releaseRegisteredReservations();
        // 这里仅释放预留占位，已提取的实物由提交失败或退款路径处理。
        pendingNet.clear();
        pendingInv.clear();
        pendingResonance.clear();
        endpointEntryCache.clear();
        clearReservationSnapshot();
    }

    public int size() { return entries.size(); }
    public boolean isCommitted() { return state == State.COMMITTED; }
    public State state() { return state; }

    /** Opaque ownership token for entries reserved by one craft operation. */
    public record ReservationToken(List<Integer> entryIds) {
        public ReservationToken {
            entryIds = List.copyOf(entryIds);
        }
    }

    /** Stable return target for a reusable item reserved from a resonance disk. */
    public record ResonanceReturnTarget(ResonanceStorageView view, int slot) {}

    /** Resolve the original resonance slot for a reusable item before settlement. */
    @Nullable
    public ResonanceReturnTarget resonanceReturnTarget(
            @Nonnull ItemStack reservedItem, @Nonnull Ingredient matcher) {
        if (reservedItem.isEmpty() || matcher.isEmpty()) return null;
        if (materialAccount != null) {
            MaterialAccountView.ResonanceSlot found = materialAccount.findResonanceSlot(reservedItem, matcher);
            return found == null ? null : new ResonanceReturnTarget(found.view(), found.slot());
        }
        for (Entry entry : entries) {
            if (entry.source != Source.RESONANCE_DISK
                    || entry.resonanceView == null
                    || entry.count != 1
                    || !ItemStack.isSameItem(entry.template, reservedItem)
                    || !matcher.test(entry.template)) continue;
            return new ResonanceReturnTarget(entry.resonanceView, entry.resonanceSlot);
        }
        return null;
    }

    /** Mark the current end of the reservation list before reserving one operation. */
    public int reservationMark() {
        requireState(State.IDLE, State.RESERVING);
        return entries.size();
    }

    /** Capture exact entry identities added since {@link #reservationMark()}. */
    public ReservationToken tokenSince(int mark) {
        if (mark < 0 || mark > entries.size()) {
            throw new IllegalArgumentException("invalid reservation mark: " + mark);
        }
        List<Integer> ids = new ArrayList<>(entries.size() - mark);
        for (int i = mark; i < entries.size(); i++) ids.add(entries.get(i).id);
        return new ReservationToken(ids);
    }

    /**
     * Settle a successfully completed operation. Settled entries are removed from
     * the committed ledger so a later group abort refunds only unfinished work.
     */
    public void settleCommitted(ReservationToken token) {
        requireState(State.COMMITTED);
        List<Entry> owned = requireOwnedEntries(token);
        entries.removeAll(owned);
        for (Entry entry : owned) forgetEntry(entry);
    }

    public List<ItemStack> committedStacks(ReservationToken token) {
        requireState(State.COMMITTED);
        return requireOwnedEntries(token).stream().flatMap(entry -> entry.extracted.stream())
                .map(ItemStack::copy).toList();
    }

    /** Refund only the committed entries owned by operations that never dispatched. */
    public void refundCommittedToEndpoint(ReservationToken token,
                                          @Nullable CraftStorageEndpoint endpoint,
                                          @Nullable ServerPlayer player) {
        requireState(State.COMMITTED);
        List<Entry> owned = requireOwnedEntries(token);
        for (Entry entry : owned) refundEntry(entry, endpoint, player);
        entries.removeAll(owned);
        for (Entry entry : owned) forgetEntry(entry);
    }

    /** 仅返还紧凑批量计划中已确认未派发的数量，保留在途操作的提交记录。 */
    public void refundCommittedMaterials(List<ItemStack> materials,
                                        @Nullable CraftStorageEndpoint endpoint,
                                        @Nullable ServerPlayer player) {
        requireState(State.COMMITTED);
        List<ItemStack> committed = entries.stream().flatMap(entry -> entry.extracted.stream()).toList();
        List<ItemStack> selected = matchRecoveredRefunds(committed, materials);
        List<Entry> owners = new ArrayList<>(committed.size());
        List<ItemStack> retained = new ArrayList<>(committed.size());
        int index = 0;
        for (Entry entry : entries) {
            for (ItemStack fragment : entry.extracted) {
                owners.add(entry);
                retained.add(fragment.copyWithCount(fragment.getCount() - selected.get(index++).getCount()));
            }
        }
        // 先注销退款数量；外部插入抛异常时沿用原退款路径的审计，不能重放插入。
        replaceCommittedRefunds(retained);
        for (int i = 0; i < selected.size(); i++) {
            ItemStack fragment = selected.get(i);
            if (fragment.isEmpty()) continue;
            Entry owner = owners.get(i);
            try {
                refundFragment(owner, fragment.copy(), endpoint, player);
            } catch (RuntimeException failure) {
                logUncertainRefund(owner.id, fragment, failure.getClass().getSimpleName());
            }
        }
    }

    private List<Entry> requireOwnedEntries(ReservationToken token) {
        if (token == null || token.entryIds().isEmpty()) return List.of();
        List<Entry> owned = new ArrayList<>(token.entryIds().size());
        for (Integer id : token.entryIds()) {
            Entry entry = entriesById.get(id);
            if (entry == null) {
                throw new IllegalStateException("reservation token already settled or unknown: " + id);
            }
            owned.add(entry);
        }
        return owned;
    }

    /** Mark every remaining committed fragment as irreversibly consumed. */
    public void settleAllCommitted() {
        requireState(State.COMMITTED);
        clearEntries();
    }

    public void reset() {
        ownedNetworkEndpoint = null;
        ownedNetworkTake = null;
        ownedNetworkRefund = null;
        releaseUncommittedAccountReservations();
        releaseRegisteredReservations();
        extensionBudget = null;
        extensionStock = null;
        reservationFailure = null;
        plannedMaterialShortage = null;
        clearEntries();
        pendingNet.clear();
        pendingInv.clear();
        pendingResonance.clear();
        preferredResonanceIngredients.clear();
        endpointEntryCache.clear();
        clearReservationSnapshot();
        refundOwner = null;
        refundServer = null;
        refundActor = null;
        commitFailureStatus = null;
        commitFailureDetail = "";
        state = State.IDLE;
    }

    /** 正常缺料时取消尚未提交的预留，只释放占位，不退款。 */
    public void cancelUncommittedReservations() {
        requireState(State.IDLE, State.RESERVING, State.RESERVED);
        releaseReservationsOnClose();
    }

    /** 关闭时兜底释放意外遗留的预留，并保留警告便于追查。 */
    @Override
    public void close() {
        if (state == State.COMMITTED || state == State.ROLLED_BACK) return;
        if (state != State.IDLE || !entries.isEmpty()) {
            LOGGER.warn(fmt("Ledger auto-rollback via close() — {} entries abandoned"), entries.size());
        }
        releaseReservationsOnClose();
    }

    private void releaseReservationsOnClose() {
        releaseUncommittedAccountReservations();
        releaseRegisteredReservations();
        clearEntries();
        pendingNet.clear();
        pendingInv.clear();
        pendingResonance.clear();
        preferredResonanceIngredients.clear();
        endpointEntryCache.clear();
        clearReservationSnapshot();
        state = State.ROLLED_BACK;
    }

    private enum Source { NETWORK, PLAYER_INVENTORY, ALTAR_BINDING, RESONANCE_DISK, TASK_ACCOUNT, REGISTERED }

    public record BatchAvailability(long available, boolean snapshotReadable,
                                    String detail) {
        public BatchAvailability {
            available = Math.max(0L, available);
            detail = detail == null ? "" : detail;
        }
    }

    private record ResonanceReservationKey(
            String backendId, int slot, StackKey stackKey) {}

    private static final AtomicInteger entryIdSeq = new AtomicInteger();

    private static final class Entry {
        final int id;
        final Source source;
        final Ingredient originalIngredient;
        final ItemStack template;
        final int count;
        final boolean exactIdentity;
        @Nullable final ItemStack preExtracted;
        @Nullable final ResourceKey<Level> altarDim;
        @Nullable final BlockPos altarPos;
        @Nullable final CraftStorageEndpoint sourceEndpoint;
        @Nullable final ResonanceStorageView resonanceView;
        final int resonanceSlot;
        @Nullable final ResonanceReservationKey resonanceKey;
        final Map<StackKey, Long> pendingNetworkAllocation = new HashMap<>();
        List<ItemStack> extracted = List.of();
        boolean accountHeld;
        boolean strictSlotIdentity;
        @Nullable RegisteredMaterialSources.Share extensionShare;
        @Nullable RSICraftingMaterialSources.Reservation extensionReservation;

        Entry(Source source, Ingredient originalIngredient, ItemStack template, @Nullable ItemStack preExtracted,
              @Nullable ResourceKey<Level> altarDim, @Nullable BlockPos altarPos,
              @Nullable CraftStorageEndpoint sourceEndpoint) {
            this(source, originalIngredient, template, preExtracted, altarDim, altarPos, sourceEndpoint, false);
        }

        Entry(Source source, Ingredient originalIngredient, ItemStack template, @Nullable ItemStack preExtracted,
              @Nullable ResourceKey<Level> altarDim, @Nullable BlockPos altarPos,
              @Nullable CraftStorageEndpoint sourceEndpoint, boolean exactIdentity) {
            this(source, originalIngredient, template, preExtracted, altarDim, altarPos,
                    sourceEndpoint, exactIdentity, null, -1, null);
        }

        private Entry(Source source, Ingredient originalIngredient, ItemStack template,
                      @Nullable ItemStack preExtracted,
                      @Nullable ResourceKey<Level> altarDim, @Nullable BlockPos altarPos,
                      @Nullable CraftStorageEndpoint sourceEndpoint, boolean exactIdentity,
                      @Nullable ResonanceStorageView resonanceView, int resonanceSlot,
                      @Nullable ResonanceReservationKey resonanceKey) {
            this.id = entryIdSeq.incrementAndGet();
            this.source = source;
            this.originalIngredient = originalIngredient;
            this.template = template;
            this.count = template.getCount();
            this.exactIdentity = exactIdentity;
            this.preExtracted = preExtracted;
            this.altarDim = altarDim;
            this.altarPos = altarPos;
            this.sourceEndpoint = sourceEndpoint;
            this.resonanceView = resonanceView;
            this.resonanceSlot = resonanceSlot;
            this.resonanceKey = resonanceKey;
        }

        static Entry resonance(Ingredient ingredient, ItemStack template,
                               ResonanceStorageView view, int slot,
                               ResonanceReservationKey key) {
            return new Entry(Source.RESONANCE_DISK, ingredient, template,
                    null, null, null, null, true, view, slot, key);
        }

        void confirmExtracted(List<ItemStack> stacks) {
            // Callers hand over copies owned by the operation result or refund matcher.
            this.extracted = List.copyOf(stacks);
        }
    }

    private boolean isOwnedNetworkEntry(Entry entry, @Nullable CraftStorageEndpoint endpoint) {
        CraftStorageEndpoint source = entry.sourceEndpoint != null ? entry.sourceEndpoint
                : endpoint != null ? endpoint : storageEndpoint;
        return entry.source == Source.NETWORK && entry.exactIdentity
                && ownedNetworkEndpoint != null && source == ownedNetworkEndpoint
                && storageEndpoint == ownedNetworkEndpoint;
    }

    private StorageOperationResult extractOne(Entry entry,
                                              @Nullable CraftStorageEndpoint endpoint,
                                              ServerPlayer player) {
        if (ownedNetworkTake != null) {
            if (!isOwnedNetworkEntry(entry, endpoint)) {
                return StorageOperationResult.extracted(StorageOperationMode.PERFORM, entry.count, List.of());
            }
            // 原有账本仍负责提取回执、部分领取的真实退款和未知证据；不走普通匹配/回退路径。
            return ownedNetworkTake.apply(player, entry.template.copy());
        }
        if (entry.source == Source.TASK_ACCOUNT) {
            return StorageOperationResult.extracted(StorageOperationMode.PERFORM, entry.count,
                    List.of(entry.preExtracted));
        }
        if (entry.source == Source.REGISTERED) return extractRegistered(entry);
        CraftStorageEndpoint sourceEndpoint = entry.sourceEndpoint != null
                ? entry.sourceEndpoint : endpoint != null ? endpoint : storageEndpoint;
        if (entry.source == Source.NETWORK && sourceEndpoint != null) {
            StorageOperationResult result = entry.exactIdentity
                    ? NetworkFluidStock.extractNetwork(sourceEndpoint, player, entry.template, entry.count)
                    : sourceEndpoint.extractMatching(
                            player, entry.originalIngredient, entry.count, false);
            if (entry.exactIdentity && !entry.strictSlotIdentity && acquisitionItemTypes == null
                    && !(entry.originalIngredient instanceof IngredientMatcher.AuthoritativePredicate)
                    && result.status() == StorageOperationStatus.NOT_FOUND) {
                // 机器输入只要求“能放进机器”，显示输入的 NBT 可能在规划后漂移。
                // 精确身份失败时先按配方原料匹配，仍失败再按物品类型兜底；机器
                // 启动后会自行校验配方，失败则原样回收，无需在账本层特判物品。
                StorageOperationResult relaxed = sourceEndpoint.extractMatching(
                        player, entry.originalIngredient, entry.count, false);
                if (relaxed.status() == StorageOperationStatus.SUCCESS
                        && relaxed.complete()) {
                    LOGGER.warn(
                            "[RSI-Ledger] Exact material {} missing; used recipe ingredient fallback",
                            describeIngredient(entry.originalIngredient));
                    return relaxed;
                }
                if (!entry.template.isEmpty()) {
                    StorageOperationResult itemOnly = sourceEndpoint.extractMatching(
                            player, Ingredient.of(entry.template.getItem()),
                            entry.count, false);
                    if (itemOnly.status() == StorageOperationStatus.SUCCESS
                            && itemOnly.complete()) {
                        LOGGER.warn(
                                "[RSI-Ledger] Exact material {} missing; used item-type fallback",
                                entry.template.getItem());
                        return itemOnly;
                    }
                }
            }
            return result;
        }
        if (entry.source == Source.PLAYER_INVENTORY && entry.strictSlotIdentity) {
            return extractBoundSlotFromInventory(entry, player);
        }
        ItemStack stack = extractLegacyOne(entry, player);
        return StorageOperationResult.extracted(StorageOperationMode.PERFORM, entry.count,
                stack.isEmpty() ? List.of() : List.of(stack));
    }

    private StorageOperationResult extractBoundSlotFromInventory(Entry entry, ServerPlayer player) {
        List<ItemStack> extracted = new ArrayList<>();
        int remaining = entry.count;
        for (ItemStack stack : selectedMainInventory(player)) {
            if (!matchesIdentity(entry.template, stack, true)) continue;
            ItemStack part = stack.split(Math.min(remaining, stack.getCount()));
            extracted.add(part);
            remaining -= part.getCount();
            if (remaining == 0) break;
        }
        for (IItemHandler backpack : selectedBackpackInventories(player)) {
            if (remaining == 0) break;
            for (int slot = 0; slot < backpack.getSlots() && remaining > 0; slot++) {
                ItemStack stored = readBackpackSlot(backpack, slot);
                if (!matchesIdentity(entry.template, stored, true)
                        || !InventoryProtectionPolicy.mayUseFromBackpack(stored, entry.originalIngredient)) continue;
                ItemStack taken = backpack.extractItem(slot, Math.min(remaining, stored.getCount()), false);
                if (taken.isEmpty()) continue;
                if (taken.getCount() > remaining || !matchesIdentity(entry.template, taken, true)) {
                    // 单独保留异常实物交给退款，不能并入已扣取的正确变体。
                    return StorageOperationResult.failedExtraction(StorageOperationMode.PERFORM, entry.count,
                            StorageOperationStatus.INVALID_RESPONSE, extracted, List.of(taken),
                            StorageDiagnosticCode.INVALID_NATIVE_RESPONSE);
                }
                extracted.add(taken);
                remaining -= taken.getCount();
            }
        }
        return StorageOperationResult.extracted(StorageOperationMode.PERFORM, entry.count, extracted);
    }

    private static boolean matchesIdentity(ItemStack expected, ItemStack actual, boolean strict) {
        if (!strict) return MaterialMatcher.sameRuntimeFragment(expected, actual);
        return !actual.isEmpty() && StackKey.of(expected, true).equals(StackKey.of(actual, true));
    }

    private ItemStack extractLegacyOne(Entry entry, ServerPlayer player) {
        return switch (entry.source) {
            case ALTAR_BINDING -> {
                if (entry.preExtracted != null) yield entry.preExtracted.copy();
                if (entry.exactIdentity && entry.sourceEndpoint != null) {
                    yield entry.sourceEndpoint.extractExact(
                            player, entry.template, entry.count, false)
                            .extractedStacks().stream().findFirst().orElse(ItemStack.EMPTY);
                }
                // Use original Ingredient to avoid errors from aggregated extraction
                yield bindingHook.tryExtractFromBindings(player,
                        entry.altarDim, entry.altarPos,
                        entry.originalIngredient, entry.count);
            }
            case NETWORK, TASK_ACCOUNT, REGISTERED -> ItemStack.EMPTY;
            case RESONANCE_DISK -> {
                if (entry.resonanceView == null) yield ItemStack.EMPTY;
                ItemStack extracted = entry.resonanceView.extractExactView(
                        entry.resonanceSlot, entry.template, entry.count, false);
                if (!extracted.isEmpty()) entry.resonanceView.markDirty(player);
                yield extracted;
            }
            case PLAYER_INVENTORY -> {
                ItemStack extracted = extractFromSlots(entry, selectedMainInventory(player));
                if (extracted.getCount() < entry.count) {
                    ItemStack bp = extractFromBackpackSlots(entry, player,
                            entry.count - extracted.getCount());
                    if (!bp.isEmpty()) {
                        if (extracted.isEmpty()) extracted = bp;
                        else extracted.grow(bp.getCount());
                    }
                }
                yield extracted;
            }
        };
    }

    private static StorageOperationResult extractRegistered(Entry entry) {
        var extraction = Objects.requireNonNull(entry.extensionReservation.commit());
        List<ItemStack> confirmed = new ArrayList<>();
        List<ItemStack> recovery = new ArrayList<>();
        int remaining = entry.count;
        for (ItemStack stack : extraction.items()) {
            if (stack.isEmpty()) continue;
            if (!entry.extensionShare.key().equals(StackKey.of(stack, true))
                    || stack.getCount() > remaining) {
                recovery.add(stack);
                continue;
            }
            confirmed.add(stack);
            remaining -= stack.getCount();
        }
        if (extraction.uncertain()) {
            return StorageOperationResult.indeterminateExtraction(entry.count, confirmed, recovery,
                    StorageDiagnosticCode.NATIVE_OPERATION_FAILED_AFTER_MUTATION);
        }
        if (!recovery.isEmpty()) {
            return StorageOperationResult.failedExtraction(StorageOperationMode.PERFORM, entry.count,
                    StorageOperationStatus.INVALID_RESPONSE, confirmed, recovery, StorageDiagnosticCode.INVALID_NATIVE_RESPONSE);
        }
        return StorageOperationResult.extracted(StorageOperationMode.PERFORM, entry.count, confirmed);
    }

    private static ItemStack extractFromSlots(Entry entry, List<ItemStack> slots) {
        ItemStack extracted = ItemStack.EMPTY;
        int needed = entry.count;
        for (ItemStack stack : slots) {
            if (IngredientMatcher.test(entry.originalIngredient, stack)
                    && MaterialMatcher.sameRuntimeFragment(entry.template, stack)
                    && stack.getCount() > 0) {
                int take = Math.min(needed, stack.getCount());
                ItemStack part = stack.split(take);
                if (extracted.isEmpty()) {
                    extracted = part;
                } else {
                    extracted.grow(part.getCount());
                }
                needed -= take;
                if (needed <= 0) break;
            }
        }
        return extracted;
    }

    private static ItemStack extractFromSlots(Entry entry, List<ItemStack> slots, int limit) {
        ItemStack extracted = ItemStack.EMPTY;
        int remaining = Math.min(limit, entry.count);
        for (ItemStack stack : slots) {
            if (IngredientMatcher.test(entry.originalIngredient, stack)
                    && MaterialMatcher.sameRuntimeFragment(entry.template, stack)
                    && stack.getCount() > 0) {
                int take = Math.min(remaining, stack.getCount());
                ItemStack part = stack.split(take);
                if (extracted.isEmpty()) {
                    extracted = part;
                } else {
                    extracted.grow(part.getCount());
                }
                remaining -= take;
                if (remaining <= 0) break;
            }
        }
        return extracted;
    }

    private BatchAvailability countExactAvailableInEndpoint(@Nullable CraftStorageEndpoint selected,
                                                           ItemStack template, ServerPlayer player) {
        return countExactAvailableInEndpoint(selected, template, player, false);
    }

    private BatchAvailability countExactAvailableInEndpoint(@Nullable CraftStorageEndpoint selected,
                                                             ItemStack template, ServerPlayer player, boolean strict) {
        if (selected == null || !materialSources.storageNetwork()) return new BatchAvailability(0, true, "");
        String detail;
        try {
            StorageSnapshotResult result = reservationSnapshotResult(selected, player);
            if (result.successful()) {
                long stored = result.snapshot().orElseThrow().countExact(selected.session().itemKey(template));
                long pending = pendingNet.getOrDefault(StackKey.of(template, true), 0L);
                long available = saturatedAdd(Math.max(0L, stored - pending),
                        countExactAvailableInPreferredResonance(template, selected, player, strict));
                return new BatchAvailability(available, true, "");
            }
            detail = result.status() + "/" + result.diagnosticCode();
        } catch (RuntimeException | LinkageError failure) {
            LOGGER.warn("[RSI-Ledger] Error counting exact network stack", failure);
            detail = failure.getClass().getSimpleName();
        }
        return new BatchAvailability(0, false, detail);
    }

    private int countExactAvailableInPreferredResonance(
            ItemStack template, CraftStorageEndpoint endpoint, ServerPlayer player, boolean strict) {
        if (!materialSources.storageNetwork()) return 0;
        if (template.isEmpty() || !matchesPreferredResonanceIngredient(template)) return 0;
        long available = 0L;
        for (ResonanceStorageView view : ResonanceStorageResolvers.resolveForEndpoint(endpoint, player)) {
            for (ResonanceStorageView.StoredStack stored : view.storedStacks()) {
                ItemStack stack = stored.stack();
                if (stack.isEmpty() || !matchesIdentity(template, stack, strict)) continue;
                ResonanceReservationKey key = new ResonanceReservationKey(
                        view.backendId(), stored.slot(), StackKey.of(stack, true));
                available += Math.max(0,
                        stack.getCount() - pendingResonance.getOrDefault(key, 0L));
                if (available >= Integer.MAX_VALUE) return Integer.MAX_VALUE;
            }
        }
        return (int) available;
    }

    private long countExactAvailableInInventory(ServerPlayer player, ItemStack template) {
        return countExactAvailableInInventory(player, template, false);
    }

    private long countExactAvailableInInventory(ServerPlayer player, ItemStack template, boolean strict) {
        StackKey key = StackKey.of(template, true);
        long available = 0;
        for (ItemStack stack : selectedMainInventory(player)) {
            if (matchesIdentity(template, stack, strict)) available += stack.getCount();
        }
        for (IItemHandler backpack : selectedBackpackInventories(player)) {
            for (int slot = 0; slot < backpack.getSlots(); slot++) {
                ItemStack stored = readBackpackSlot(backpack, slot);
                if (matchesIdentity(template, stored, strict)) available += stored.getCount();
            }
        }
        return Math.max(0L, available - pendingInv.getOrDefault(key, 0L));
    }

    private long countExactAvailableInInventoryLong(ServerPlayer player, ItemStack template) {
        StackKey key = StackKey.of(template, true);
        long available = 0L;
        for (ItemStack stack : selectedMainInventory(player)) {
            if (!stack.isEmpty() && MaterialMatcher.sameRuntimeFragment(template, stack)) {
                available = saturatedAdd(available, stack.getCount());
            }
        }
        for (ItemStack stack : selectedOffhand(player)) {
            if (!stack.isEmpty() && MaterialMatcher.sameRuntimeFragment(template, stack)) {
                available = saturatedAdd(available, stack.getCount());
            }
        }
        for (IItemHandler backpack : selectedBackpackInventories(player)) {
            for (int slot = 0; slot < backpack.getSlots(); slot++) {
                ItemStack stored = readBackpackSlot(backpack, slot);
                if (MaterialMatcher.sameRuntimeFragment(template, stored)) {
                    available = saturatedAdd(available, stored.getCount());
                }
            }
        }
        return Math.max(0L, available - pendingInv.getOrDefault(key, 0L));
    }

    private boolean reserveExactInventoryAvailability(ServerPlayer player, ItemStack template, int needed) {
        return reserveExactInventoryAvailability(player, template, needed, false);
    }

    private boolean reserveExactInventoryAvailability(ServerPlayer player, ItemStack template, int needed,
                                                       boolean strict) {
        StackKey key = StackKey.of(template, true);
        long available = countExactAvailableInInventory(player, template, strict);
        if (available < needed) return false;
        pendingInv.merge(key, (long) needed, ExtractionLedger::saturatedAdd);
        return true;
    }

    /** Diagnostic snapshot used when a graph reservation cannot be fulfilled. */
    String describeExactAvailability(ItemStack template, ServerPlayer player) {
        if (template == null || template.isEmpty() || player == null) return "unreadable";
        try {
            var network = countExactAvailableInEndpoint(storageEndpoint, template, player);
            if (!network.snapshotReadable()) return network.detail();
            long inventory = countExactAvailableInInventory(player, template);
            StackKey key = StackKey.of(template, true);
            return "network=" + network.available() + ", inventory=" + inventory
                    + ", pendingNetwork=" + pendingNet.getOrDefault(key, 0L)
                    + ", pendingInventory=" + pendingInv.getOrDefault(key, 0L);
        } catch (RuntimeException e) {
            return "unreadable:" + e.getClass().getSimpleName();
        }
    }

    private ItemStack findAvailableInEndpoint(CraftStorageEndpoint endpoint, Ingredient ingredient,
                                              int needed, @Nullable ServerPlayer player) {
        try {
            List<ItemStack> stacks = endpointEntries(endpoint, player);
            if (stacks.isEmpty()) return ItemStack.EMPTY;
            if (CustomToolIngredientHooks.isSpecialToolIngredient(ingredient)) {
                stacks = new ArrayList<>(stacks);
                stacks.sort(Comparator.comparingInt(CustomToolIngredientHooks::priorityScore).reversed());
            }

            // Single-stack fast path: one stack has enough → track pendingNet here
            for (ItemStack stored : stacks) {
                if (!IngredientMatcher.test(ingredient, stored)) continue;
                long available = stored.getCount()
                        - pendingNet.getOrDefault(StackKey.of(stored, true), 0L);
                if (available <= 0) continue;
                if (available >= needed) {
                    ItemStack template = stored.copy();
                    template.setCount(1);
                    pendingNet.merge(StackKey.of(stored, true),
                            (long) needed, ExtractionLedger::saturatedAdd);
                    return template;
                }
            }

            // Multi-stack aggregation: distribute pendingNet across all
            // contributing stacks so subsequent reservations see accurate counts
            ItemStack pass1Template = ItemStack.EMPTY;
            long pass1Total = 0L;
            ItemStack pass2Template = ItemStack.EMPTY;
            long pass2Total = 0L;

            for (ItemStack stored : stacks) {
                if (!IngredientMatcher.test(ingredient, stored)) continue;
                long available = stored.getCount()
                        - pendingNet.getOrDefault(StackKey.of(stored, true), 0L);
                if (available <= 0) continue;

                if (!stored.hasTag()) {
                    pass1Total += available;
                    if (pass1Template.isEmpty()) {
                        pass1Template = stored.copy();
                        pass1Template.setCount(1);
                    }
                } else {
                    pass2Total += available;
                    if (pass2Template.isEmpty()) {
                        pass2Template = stored.copy();
                        pass2Template.setCount(1);
                    }
                }
            }

            // Prefer untagged stacks; only skip tagged ones when pass1 alone
            // is sufficient.  Otherwise we MUST draw from both pools or the
            // pendingNet reservation won't cover the full needed count,
            // cascading into false negatives for subsequent specs.
            boolean pass1Sufficient = pass1Total >= needed;
            ItemStack chosen = ItemStack.EMPTY;
            if (pass1Sufficient && !pass1Template.isEmpty()) {
                chosen = pass1Template;
            } else if (pass1Total + pass2Total >= needed) {
                if (!pass1Template.isEmpty()) chosen = pass1Template;
                else if (!pass2Template.isEmpty()) chosen = pass2Template;
            }
            if (chosen.isEmpty()) return ItemStack.EMPTY;

            // Distribute pendingNet proportionally across all contributing stacks
            int remaining = needed;
            for (ItemStack stored : stacks) {
                if (remaining <= 0) break;
                if (!IngredientMatcher.test(ingredient, stored)) continue;
                long available = stored.getCount()
                        - pendingNet.getOrDefault(StackKey.of(stored, true), 0L);
                if (available <= 0) continue;
                if (pass1Sufficient && stored.hasTag()) continue;
                int contrib = (int) Math.min(remaining, available);
                pendingNet.merge(StackKey.of(stored, true),
                        (long) contrib, ExtractionLedger::saturatedAdd);
                remaining -= contrib;
            }
            return chosen;
        } catch (Exception e) {
            LOGGER.warn("[RSI-Ledger] Error scanning network storage", e);
        }
        return ItemStack.EMPTY;
    }

    private ItemStack findAvailableInInventory(ServerPlayer player, Ingredient ingredient, int needed) {
        if (CustomToolIngredientHooks.isSpecialToolIngredient(ingredient)) {
            ItemStack best = ItemStack.EMPTY;
            for (ItemStack stack : selectedMainInventory(player)) {
                if (!IngredientMatcher.test(ingredient, stack)) continue;
                long available = stack.getCount()
                        - pendingInv.getOrDefault(StackKey.of(stack, true), 0L);
                if (available >= needed && (best.isEmpty()
                        || CustomToolIngredientHooks.priorityScore(stack)
                        > CustomToolIngredientHooks.priorityScore(best))) {
                    best = stack;
                }
            }
            for (IItemHandler backpack : selectedBackpackInventories(player)) {
                for (int slot = 0; slot < backpack.getSlots(); slot++) {
                    ItemStack stack = readBackpackSlot(backpack, slot);
                    if (!IngredientMatcher.test(ingredient, stack)
                            || !InventoryProtectionPolicy.mayUseFromBackpack(stack, ingredient)) continue;
                    long available = stack.getCount()
                            - pendingInv.getOrDefault(StackKey.of(stack, true), 0L);
                    if (available >= needed && (best.isEmpty()
                            || CustomToolIngredientHooks.priorityScore(stack)
                            > CustomToolIngredientHooks.priorityScore(best))) {
                        best = stack;
                    }
                }
            }
            if (best.isEmpty()) return ItemStack.EMPTY;
            StackKey key = StackKey.of(best, true);
            pendingInv.merge(key, (long) needed, ExtractionLedger::saturatedAdd);
            return best.copyWithCount(1);
        }
        // Single-stack fast path: one stack has enough → track pendingInv here
        for (ItemStack stack : selectedMainInventory(player)) {
            if (!IngredientMatcher.test(ingredient, stack)) continue;
            long available = stack.getCount()
                    - pendingInv.getOrDefault(StackKey.of(stack, true), 0L);
            if (available <= 0) continue;

            if (!stack.hasTag() && available >= needed) {
                ItemStack template = stack.copy();
                template.setCount(1);
                pendingInv.merge(StackKey.of(stack, true), (long) needed, ExtractionLedger::saturatedAdd);
                return template;
            }
        }

        // Fast path for backpack contents
        for (IItemHandler bp : selectedBackpackInventories(player)) {
            for (int s = 0; s < bp.getSlots(); s++) {
                ItemStack stack = readBackpackSlot(bp, s);
                if (stack.isEmpty() || !IngredientMatcher.test(ingredient, stack)) continue;
                if (!InventoryProtectionPolicy.mayUseFromBackpack(stack, ingredient)) continue;
                long available = stack.getCount()
                        - pendingInv.getOrDefault(StackKey.of(stack, true), 0L);
                if (available <= 0) continue;
                if (!stack.hasTag() && available >= needed) {
                    ItemStack template = stack.copy();
                    template.setCount(1);
                    pendingInv.merge(StackKey.of(stack, true), (long) needed, ExtractionLedger::saturatedAdd);
                    return template;
                }
            }
        }

        ItemStack pass1Template = ItemStack.EMPTY;
        long pass1Total = 0L;
        ItemStack pass2Template = ItemStack.EMPTY;
        long pass2Total = 0L;

        for (ItemStack stack : selectedMainInventory(player)) {
            if (!IngredientMatcher.test(ingredient, stack)) continue;
            long available = stack.getCount()
                    - pendingInv.getOrDefault(StackKey.of(stack, true), 0L);
            if (available <= 0) continue;

            if (!stack.hasTag()) {
                pass1Total += available;
                if (pass1Template.isEmpty()) {
                    pass1Template = stack.copy();
                    pass1Template.setCount(1);
                }
            } else {
                pass2Total += available;
                if (pass2Template.isEmpty()) {
                    pass2Template = stack.copy();
                    pass2Template.setCount(1);
                }
            }
        }

        // Aggregate backpack contents into availability
        for (IItemHandler bp : selectedBackpackInventories(player)) {
            for (int s = 0; s < bp.getSlots(); s++) {
                ItemStack stack = readBackpackSlot(bp, s);
                if (stack.isEmpty() || !IngredientMatcher.test(ingredient, stack)) continue;
                if (!InventoryProtectionPolicy.mayUseFromBackpack(stack, ingredient)) continue;
                long available = stack.getCount()
                        - pendingInv.getOrDefault(StackKey.of(stack, true), 0L);
                if (available <= 0) continue;
                if (!stack.hasTag()) {
                    pass1Total += available;
                    if (pass1Template.isEmpty()) {
                        pass1Template = stack.copy();
                        pass1Template.setCount(1);
                    }
                } else {
                    pass2Total += available;
                    if (pass2Template.isEmpty()) {
                        pass2Template = stack.copy();
                        pass2Template.setCount(1);
                    }
                }
            }
        }

        boolean pass1Sufficient = pass1Total >= needed;
        ItemStack chosen = ItemStack.EMPTY;
        if (pass1Sufficient && !pass1Template.isEmpty()) {
            chosen = pass1Template;
        } else if (pass1Total + pass2Total >= needed) {
            if (!pass1Template.isEmpty()) chosen = pass1Template;
            else if (!pass2Template.isEmpty()) chosen = pass2Template;
        }
        if (chosen.isEmpty()) return ItemStack.EMPTY;

        // Distribute pendingInv across all contributing stacks (main inventory)
        long remaining = needed;
        for (ItemStack stack : selectedMainInventory(player)) {
            if (remaining <= 0) break;
            if (!IngredientMatcher.test(ingredient, stack)) continue;
            long available = stack.getCount()
                    - pendingInv.getOrDefault(StackKey.of(stack, true), 0L);
            if (available <= 0) continue;
            if (pass1Sufficient && stack.hasTag()) continue;
            int contrib = (int) Math.min(remaining, available);
            pendingInv.merge(StackKey.of(stack, true), (long) contrib, ExtractionLedger::saturatedAdd);
            remaining -= contrib;
        }
        // Distribute remaining across backpack contents
        for (IItemHandler bp : selectedBackpackInventories(player)) {
            if (remaining <= 0) break;
            for (int s = 0; s < bp.getSlots(); s++) {
                if (remaining <= 0) break;
                ItemStack stack = readBackpackSlot(bp, s);
                if (stack.isEmpty() || !IngredientMatcher.test(ingredient, stack)) continue;
                if (!InventoryProtectionPolicy.mayUseFromBackpack(stack, ingredient)) continue;
                long available = stack.getCount()
                        - pendingInv.getOrDefault(StackKey.of(stack, true), 0L);
                if (available <= 0) continue;
                if (pass1Sufficient && stack.hasTag()) continue;
                int contrib = (int) Math.min(remaining, available);
                pendingInv.merge(StackKey.of(stack, true), (long) contrib, ExtractionLedger::saturatedAdd);
                remaining -= contrib;
            }
        }
        return chosen;
    }

    // ── Backpack inventory scanning ──────────────────────────────

    private static IItemHandler getBackpackInventory(ItemStack stack) {
        if (stack.isEmpty()) return null;
        if (!ModList.get().isLoaded(ModIds.SOPHISTICATED_BACKPACKS)) return null;
        try {
            var opt = stack.getCapability(
                    net.p3pp3rf1y.sophisticatedbackpacks.api.CapabilityBackpackWrapper.getCapabilityInstance())
                    .resolve();
            if (opt.isPresent()) {
                return opt.get().getInventoryForUpgradeProcessing();
            }
        } catch (Exception e) {
            LOGGER.debug("[RSI-Ledger] Backpack inventory lookup failed", e);
        }
        return null;
    }

    /** Collect consumable backpack inventories from the main inventory and Curios. */
    static List<IItemHandler> findAllBackpackInventories(ServerPlayer player) {
        List<IItemHandler> result = new ArrayList<>();
        if (ModList.get() == null
                || !ModList.get().isLoaded(ModIds.SOPHISTICATED_BACKPACKS)) return result;

        // Main inventory
        for (ItemStack stack : player.getInventory().items) {
            IItemHandler h = getBackpackInventory(stack);
            if (h != null) result.add(h);
        }
        // Curio slots (reflective — Curios is optional)
        scanCurioSlotsForBackpacks(player, result);

        return result;
    }

    private static void scanCurioSlotsForBackpacks(ServerPlayer player, List<IItemHandler> sink) {
        if (!CuriosAccess.isPresent()) return;
        CuriosAccess.forEachNonEmptyStack(player, stack -> {
            IItemHandler bh = getBackpackInventory(stack);
            if (bh != null) sink.add(bh);
        });
    }

    /** Extract up to {@code limit} items from backpack internals for the given entry. */
    private ItemStack extractFromBackpackSlots(Entry entry, ServerPlayer player, int limit) {
        ItemStack collected = ItemStack.EMPTY;
        int remaining = Math.min(limit, entry.count);
        for (IItemHandler bp : selectedBackpackInventories(player)) {
            for (int s = 0; s < bp.getSlots() && remaining > 0; s++) {
                ItemStack inSlot = readBackpackSlot(bp, s);
                if (inSlot.isEmpty() || !IngredientMatcher.test(entry.originalIngredient, inSlot)
                        || !InventoryProtectionPolicy.mayUseFromBackpack(inSlot, entry.originalIngredient)
                        || !MaterialMatcher.sameRuntimeFragment(entry.template, inSlot)) continue;
                int take = Math.min(remaining, inSlot.getCount());
                ItemStack taken = bp.extractItem(s, take, false);
                if (!taken.isEmpty()) {
                    if (collected.isEmpty()) collected = taken;
                    else collected.grow(taken.getCount());
                    remaining -= taken.getCount();
                }
            }
            if (remaining <= 0) break;
        }
        return collected;
    }

    /**
     * 第三方背包处理器可能违反 IItemHandler 约定并直接抛出运行时异常。
     * 同一库存类型只记录一次失败，后续按空库存处理，避免中断整个合成。
     */
    ItemStack readBackpackSlot(IItemHandler backpack, int slot) {
        Class<?> backpackType = backpack.getClass();
        if (unreadableBackpackTypes.contains(backpackType)) return ItemStack.EMPTY;
        try {
            ItemStack stack = backpack.getStackInSlot(slot);
            return stack == null ? ItemStack.EMPTY : stack;
        } catch (RuntimeException exception) {
            if (unreadableBackpackTypes.add(backpackType)) {
                LOGGER.debug("[RSI-Ledger] 跳过读取失败的背包库存类型 {}，slot={}",
                        backpackType.getName(), slot, exception);
            }
            return ItemStack.EMPTY;
        }
    }

    /** Returns a read-only snapshot of ledger entries for debug commands. */
    public List<String> describeEntries() {
        List<String> out = new ArrayList<>();
        for (Entry e : entries) {
            ResourceLocation rl = BuiltInRegistries.ITEM.getKey(e.template.getItem());
            String itemName = rl != null ? rl.toString()
                    : ItemStackUtils.registryId(e.template);
            out.add(String.format("#%d %s: %s x%d (source=%s)",
                    e.id, e.source, itemName, e.count,
                    switch (e.source) {
                        case NETWORK -> "network";
                        case TASK_ACCOUNT -> "task_account";
                        case PLAYER_INVENTORY -> "inventory";
                        case ALTAR_BINDING -> "altar_binding";
                        case RESONANCE_DISK -> "resonance_disk";
                        case REGISTERED -> e.extensionShare.source().toString();
                    }));
        }
        return out;
    }

    /** 兼容旧调用签名的端点退款入口。 */
    public void refundCommitted(@Nullable CraftStorageEndpoint endpoint,
                                @Nullable ServerPlayer player) {
        refundCommittedToEndpoint(endpoint, player);
    }

    public void refundCommittedToEndpoint(@Nullable CraftStorageEndpoint endpoint,
                                          @Nullable ServerPlayer player) {
        if (state != State.COMMITTED) return;
        for (Entry e : entries) refundEntry(e, endpoint, player);
        transition(State.ROLLED_BACK);
    }

    private static long saturatedAdd(long left, long right) {
        return Long.MAX_VALUE - left < right ? Long.MAX_VALUE : left + right;
    }

    private void refundEntry(Entry e, @Nullable CraftStorageEndpoint endpoint,
                             @Nullable ServerPlayer player) {
        if (e.extracted.isEmpty()) {
            LOGGER.error("[RSI-Ledger] Committed entry {} has no recorded extracted fragment", e.id);
            return;
        }
        List<ItemStack> fragments = e.extracted;
        e.extracted = List.of();
        for (ItemStack fragment : fragments) {
            try {
                refundFragment(e, fragment.copy(), endpoint, player);
            } catch (RuntimeException | LinkageError failure) {
                logUncertainRefund(e.id, fragment, failure.getClass().getSimpleName());
            }
        }
    }

    private void refundFragment(Entry e, ItemStack refund, @Nullable CraftStorageEndpoint endpoint,
                                @Nullable ServerPlayer player) {
        if (e.source == Source.TASK_ACCOUNT) {
            materialAccount.add(refund);
            return;
        }
        if (ownedNetworkRefund != null) {
            ownedNetworkRefund.accept(refund);
            return;
        }
        CraftStorageEndpoint destination = e.sourceEndpoint != null
                ? e.sourceEndpoint : endpoint != null ? endpoint : storageEndpoint;
        if (e.source == Source.REGISTERED) {
            refundLeftoverToPlayerOrStorage(refund, player, destination);
            return;
        }
        if (FluidTokenItem.isToken(refund)) {
            ItemStack leftover = refund;
            if (destination != null) {
                StorageOperationResult result = player != null
                        ? NetworkFluidStock.refundNetwork(destination, player, refund)
                        : CraftStorageEndpoint.insertInternal(destination, refund, false);
                leftover = refundRemainder(result, e.id, refund);
            }
            refundLeftoverToPlayerOrStorage(leftover, player, destination);
            return;
        }
        switch (e.source) {
            case NETWORK, ALTAR_BINDING -> {
                ServerPlayer actor = player != null ? player : refundActor;
                if (destination != null && actor != null) {
                    var result = CraftStorageEndpoint.insertInternal(destination, actor, refund, false);
                    ItemStack leftover = refundRemainder(result, e.id, refund);
                    if (!leftover.isEmpty()) {
                        LOGGER.warn("[RSI-Ledger] Endpoint refund had leftover for {} x{}",
                                ItemStackUtils.registryId(leftover), leftover.getCount());
                        refundLeftoverToPlayerOrStorage(leftover, player, destination);
                    }
                    return;
                }
                refundLeftoverToPlayerOrStorage(refund, player, destination);
            }
            case RESONANCE_DISK -> {
                if (e.resonanceView == null || player == null) {
                    refundLeftoverToPlayerOrStorage(refund, player, destination);
                    return;
                }
                ItemStack leftover = e.resonanceView.insertView(
                        e.resonanceSlot, refund, refund.getCount(), false);
                e.resonanceView.markDirty(player);
                if (!leftover.isEmpty()) {
                    refundLeftoverToPlayerOrStorage(leftover, player, destination);
                }
            }
            case PLAYER_INVENTORY -> refundLeftoverToPlayerOrStorage(
                    refund, player, destination);
            case TASK_ACCOUNT, REGISTERED -> throw new IllegalStateException("退款已由来源专用路径处理");
        }
    }

    /**
     * Give {@code stack} back to the player if online; otherwise (offline abort,
     * player == null) fall back to inserting into the network. If the network is
     * full or missing, DROP the item as a physical ItemEntity at the network's
     * controller position so the material is never silently destroyed.
     */
    private void refundLeftoverToPlayerOrStorage(ItemStack stack, @Nullable ServerPlayer player,
                                                 @Nullable CraftStorageEndpoint endpoint) {
        if (stack.isEmpty()) return;
        if (FluidTokenItem.isToken(stack)) {
            MinecraftServer server = player != null ? player.server : refundServer;
            UUID owner = player != null ? player.getUUID() : refundOwner;
            if (server == null || owner == null) {
                throw new IllegalStateException("流体退款缺少玩家或服务器上下文");
            }
            CraftFluidRecovery.retainToEndpoint(server, owner, player, stack, endpoint);
            return;
        }
        if (player != null) {
            PlayerUtils.safeGiveToStorage(player, stack, endpoint);
            return;
        }

        ItemStack leftover = stack;
        if (endpoint != null) {
            leftover = CraftStorageEndpoint.insertInternal(endpoint, stack, false)
                    .remainder().orElse(ItemStack.EMPTY);
            if (leftover.isEmpty()) return;
        }

        MinecraftServer recoveryServer = refundServer;
        UUID recoveryOwner = refundOwner;
        if (recoveryServer != null && recoveryOwner != null) {
            try {
                CraftItemRecovery.get(recoveryServer).retain(recoveryOwner, leftover);
                LOGGER.warn("[RSI-Ledger] Player offline; retained {} x{} for later claim",
                        ItemStackUtils.registryId(leftover), leftover.getCount());
                return;
            } catch (RuntimeException failure) {
                LOGGER.error("[RSI-Ledger] Could not persist offline item refund; "
                        + "falling back to a world drop", failure);
            }
        }

        // Player offline AND (network full or absent) — never discard. Drop a
        // physical ItemEntity at the network controller so nothing is lost.
        if (endpoint != null) {
            var location = endpoint.location().orElse(null);
            if (location != null) {
                Level level = location.level(
                        refundServer).orElse(null);
                BlockPos pos = location.position();
                if (level instanceof ServerLevel serverLevel) {
                ItemEntity drop = new ItemEntity(serverLevel,
                        pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5, leftover.copy());
                drop.setDeltaMovement(0, 0.2, 0);
                serverLevel.addFreshEntity(drop);
                LOGGER.warn("[RSI-Ledger] Player offline & storage full — dropped refund at {} {}: {} x{}",
                        level.dimension().location(), pos,
                        ItemStackUtils.registryId(leftover), leftover.getCount());
                return;
                }
            }
        }

        LOGGER.error("[RSI-Ledger] CRITICAL: could not refund/drop item (no storage location) — LOST: {} x{}",
                ItemStackUtils.registryId(leftover), leftover.getCount());
    }

    public String describePending() {
        StringBuilder sb = new StringBuilder();
        for (var e : pendingNet.entrySet()) {
            if (e.getValue() > 0) {
                ResourceLocation rl =
                        BuiltInRegistries.ITEM.getKey(e.getKey().item());
                if (rl != null) sb.append("net:").append(rl).append("=").append(e.getValue()).append(" ");
            }
        }
        for (var e : pendingInv.entrySet()) {
            if (e.getValue() > 0) {
                ResourceLocation rl =
                        BuiltInRegistries.ITEM.getKey(e.getKey().item());
                if (rl != null) sb.append("inv:").append(rl).append("=").append(e.getValue()).append(" ");
            }
        }
        return sb.toString();
    }

    /**
     * Remove and undo the most recently added reservation entry.
     * Used when an availability check passes but the item should not
     * actually be extracted (e.g. catalyst items that survive crafting).
     */
    public void cancelLastReservation() {
        if (entries.isEmpty()) return;
        Entry last = entries.remove(entries.size() - 1);
        forgetEntry(last);
        decrementPending(last);
    }

    /** Undo every uncommitted reservation created after the supplied mark. */
    public void cancelReservationsSince(int mark) {
        requireState(State.IDLE, State.RESERVING);
        if (mark < 0 || mark > entries.size()) {
            throw new IllegalArgumentException("reservation mark out of range: " + mark);
        }
        while (entries.size() > mark) cancelLastReservation();
    }

    public void releaseReservations(List<ItemStack> stacks) {
        removeMatchingEntries(stacks, true);
    }

    /**
     * Remove committed entries that have already been returned independently.
     * Used by partial parallel start failure so a later group abort cannot refund
     * the same material slice twice.
     */
    public void releaseCommittedEntries(List<ItemStack> stacks) {
        requireState(State.COMMITTED);
        List<ItemStack> committed = entries.stream().flatMap(entry -> entry.extracted.stream()).toList();
        List<ItemStack> reversed = new ArrayList<>(committed);
        Collections.reverse(reversed);
        List<ItemStack> released = new ArrayList<>(matchRecoveredRefunds(reversed, stacks));
        Collections.reverse(released);
        List<ItemStack> retained = new ArrayList<>(committed.size());
        for (int i = 0; i < committed.size(); i++) {
            retained.add(committed.get(i).copyWithCount(
                    committed.get(i).getCount() - released.get(i).getCount()));
        }
        replaceCommittedRefunds(retained);
    }

    /**
     * Keep only quantities that failure cleanup physically recovered. Missing
     * or consumed fragments are settled instead of recreated during refund.
     */
    public void retainCommittedRefunds(List<ItemStack> recovered) {
        requireState(State.COMMITTED);
        List<ItemStack> committed = entries.stream()
                .flatMap(entry -> entry.extracted.stream())
                .toList();
        List<ItemStack> refundable = matchRecoveredRefunds(committed, recovered);
        replaceCommittedRefunds(refundable);
    }

    private void replaceCommittedRefunds(List<ItemStack> refundable) {
        List<Entry> removed = new ArrayList<>();
        int offset = 0;
        for (Entry entry : entries) {
            int end = offset + entry.extracted.size();
            entry.confirmExtracted(refundable.subList(offset, end).stream()
                    .filter(stack -> !stack.isEmpty()).toList());
            offset = end;
            if (entry.extracted.isEmpty()) {
                removed.add(entry);
            }
        }
        entries.removeAll(removed);
        for (Entry entry : removed) {
            forgetEntry(entry);
        }
    }

    static List<ItemStack> matchRecoveredRefunds(List<ItemStack> committed,
                                                 List<ItemStack> recovered) {
        List<ItemStack> pool = new ArrayList<>();
        if (recovered != null) {
            for (ItemStack stack : recovered) {
                if (stack != null && !stack.isEmpty()) pool.add(stack.copy());
            }
        }
        List<ItemStack> refundable = new ArrayList<>(committed.size());
        int firstLive = 0;
        for (ItemStack expected : committed) {
            int remaining = expected == null ? 0 : expected.getCount();
            int matched = 0;
            // 回收池只扣不增；已耗尽的前缀不可能再匹配，但保留尚未耗尽的匹配顺序。
            while (firstLive < pool.size() && pool.get(firstLive).isEmpty()) firstLive++;
            for (int i = firstLive; remaining > 0 && i < pool.size(); i++) {
                ItemStack stack = pool.get(i);
                if (stack.isEmpty() || !MaterialMatcher.sameRuntimeFragment(expected, stack)) continue;
                int take = Math.min(remaining, stack.getCount());
                stack.shrink(take);
                remaining -= take;
                matched += take;
            }
            refundable.add(expected == null || matched <= 0
                    ? ItemStack.EMPTY : expected.copyWithCount(matched));
        }
        return List.copyOf(refundable);
    }

    private void removeMatchingEntries(List<ItemStack> stacks, boolean updatePending) {
        // Collect entry ids to remove upfront so we match by identity, not by
        // (item, count) which can collide across entries.
        Set<Integer> idsToRemove = new HashSet<>();
        for (ItemStack stack : stacks) {
            if (stack.isEmpty()) continue;
            // Find the matching entry by (template item, count) and record its id.
            // Search in reverse so we match the most recently added entry first.
            for (int i = entries.size() - 1; i >= 0; i--) {
                Entry e = entries.get(i);
                if (!idsToRemove.contains(e.id)
                        && MaterialMatcher.sameRuntimeFragment(e.template, stack)
                        && e.count == stack.getCount()) {
                    if (updatePending) decrementPending(e);
                    idsToRemove.add(e.id);
                    break;
                }
            }
        }
        // 单遍紧凑移除，避免逆序 entries.remove(i) 的 O(E^2) 数组搬移。
        if (!idsToRemove.isEmpty()) {
            int write = 0;
            for (int read = 0, n = entries.size(); read < n; read++) {
                Entry current = entries.get(read);
                if (idsToRemove.contains(current.id)) {
                    forgetEntry(current);
                } else {
                    if (write != read) entries.set(write, current);
                    write++;
                }
            }
            if (write < entries.size()) {
                entries.subList(write, entries.size()).clear();
            }
        }
    }

    private List<ItemStack> endpointEntries(@Nullable CraftStorageEndpoint endpoint,
                                            @Nullable ServerPlayer player) {
        if (!materialSources.storageNetwork()) return List.of();
        CraftStorageEndpoint selected = endpoint != null ? endpoint : storageEndpoint;
        List<ItemStack> cached = endpointEntryCache.get(selected);
        if (cached != null) return cached;

        List<ItemStack> loaded;
        if (selected != null && player != null) {
            // 按计划获取时已知全部候选类型，同批实物预留和扩展份额核对共用这次读取。
            var stock = acquisitionItemTypes == null ? selected.snapshot(player) : reservationSnapshotResult(selected, player);
            loaded = stock.snapshot()
                    .map(snapshot -> {
                        var items = snapshot.items();
                        List<ItemStack> list = new ArrayList<>(items.size());
                        for (int i = 0, n = items.size(); i < n; i++) {
                            var item = items.get(i);
                            ItemStack stack = item.stack();
                            stack.setCount((int) Math.min(Integer.MAX_VALUE, item.amount()));
                            list.add(stack);
                        }
                        return List.copyOf(list);
                    })
                    .orElseGet(List::of);
        } else {
            loaded = List.of();
        }
        endpointEntryCache.put(selected, loaded);
        return loaded;
    }

    private void decrementPending(Entry entry) {
        if (entry.source == Source.REGISTERED) { releaseRegisteredReservation(entry); return; }
        if (entry.source == Source.TASK_ACCOUNT) { releaseAccountReservation(entry); return; }
        if (entry.source == Source.RESONANCE_DISK && entry.resonanceKey != null) {
            pendingResonance.computeIfPresent(entry.resonanceKey, (ignored, reserved) -> {
                long remaining = reserved - entry.count;
                return remaining <= 0 ? null : remaining;
            });
            return;
        }
        if (entry.source == Source.NETWORK && !entry.pendingNetworkAllocation.isEmpty()) {
            for (var allocation : entry.pendingNetworkAllocation.entrySet()) {
                pendingNet.computeIfPresent(allocation.getKey(), (ignored, reserved) -> {
                    long remaining = reserved - allocation.getValue();
                    return remaining <= 0 ? null : remaining;
                });
            }
            return;
        }
        StackKey key = StackKey.of(entry.template, true);
        Map<StackKey, Long> pending =
                entry.source == Source.PLAYER_INVENTORY ? pendingInv : pendingNet;
        pending.computeIfPresent(key, (ignored, reserved) -> {
            long remaining = reserved - entry.count;
            return remaining <= 0 ? null : remaining;
        });
    }
}
