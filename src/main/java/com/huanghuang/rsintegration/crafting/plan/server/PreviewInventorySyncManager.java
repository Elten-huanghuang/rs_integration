package com.huanghuang.rsintegration.crafting.plan.server;

import net.minecraftforge.network.NetworkEvent;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.PlanInventoryUpdatePacket;
import com.huanghuang.rsintegration.crafting.plan.PlanInventoryWatchPacket;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PreviewInventoryModel;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.planning.PlanCache.PublishedPlan;
import com.huanghuang.rsintegration.crafting.planning.PlanningStateValidator;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.storage.StorageFluidKey;
import com.huanghuang.rsintegration.storage.StorageItemChangeListener;
import com.huanghuang.rsintegration.storage.StorageItemSubscription;
import com.huanghuang.rsintegration.storage.StoragePermission;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.BiFunction;

/** 服务端线程持有的预览订阅。网络事件只记脏项，tick 末统一更新提示，不调用求解器。 */
public final class PreviewInventorySyncManager {
    private static final Map<SessionKey, Session> SESSIONS = new LinkedHashMap<>();
    private static final Map<UUID, Long> LAST_WATCH_IDS = new HashMap<>();

    private record SessionKey(UUID playerId, long requestId) {}

    private PreviewInventorySyncManager() {}

    public static boolean enabled() {
        var setting = RSIntegrationConfig.CRAFTING_PREVIEW_LIVE_INVENTORY;
        return RSIntegrationConfig.SERVER_SPEC.isLoaded() ? setting.get() : setting.getDefault();
    }

    /** 按玩家和请求保留已发送的结果；仅当前打开的窗口挂原生监听器。 */
    public static void offer(ServerPlayer player, PlanResponse plan, long requestId, long generation,
                             MaterialSourceSelection materialSources) {
        if (!enabled()) return;
        int tick = player.getServer().getTickCount();
        if (offer(player.getUUID(), new PublishedPlan(plan, generation, materialSources), requestId, tick) == null) return;
        prune(tick,
                RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_PREVIEW_INVENTORY_PENDING_TICKS),
                RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_PLAN_CACHE_MAX_ENTRIES),
                RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_PLAN_CACHE_MAX_NODES));
    }

    static Session offer(UUID playerId, PublishedPlan published, long requestId, int tick) {
        if (!published.plan().supportsLiveInventory()) return null;
        SessionKey key = new SessionKey(playerId, requestId);
        Session existing = SESSIONS.get(key);
        if (existing != null) return existing;
        try {
            Session next = new Session(published.plan(), requestId, tick, published.generation(), published.materialSources());
            SESSIONS.put(key, next);
            return next;
        } catch (IllegalArgumentException unsupported) {
            // 旧/特殊图若无法给出完整初始材料表，继续使用原预览，不能猜测材料分配。
            RsiCore.LOGGER.debug("[RSI-preview] Inventory projection unavailable", unsupported);
            return null;
        }
    }

    public static void handleWatchPacket(PlanInventoryWatchPacket packet, Supplier<NetworkEvent.Context> supplier) {
        var context = supplier.get();
        context.enqueueWork(() -> {
            var player = context.getSender();
            if (player != null) watch(player, packet);
        });
        context.setPacketHandled(true);
    }

    private static volatile BiFunction<UUID, Long, PublishedPlan> retainedPlanLookup = (u, id) -> null;

    public static void installRetainedPlanLookup(BiFunction<UUID, Long, PublishedPlan> lookup) {
        if (lookup != null) retainedPlanLookup = lookup;
    }

    public static void watch(ServerPlayer player, PlanInventoryWatchPacket packet) {
        if (!enabled()) return;
        watch(player.getUUID(), packet, player.getServer().getTickCount(),
                update -> NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), update),
                () -> retainedPlanLookup.apply(player.getUUID(), packet.requestId()));
    }

    static void watch(UUID playerId, PlanInventoryWatchPacket packet, int tick,
                      Consumer<PlanInventoryUpdatePacket> sender) {
        watch(playerId, packet, tick, sender, () -> null);
    }

    static void watch(UUID playerId, PlanInventoryWatchPacket packet, int tick,
                      Consumer<PlanInventoryUpdatePacket> sender, Supplier<PublishedPlan> retainedPlan) {
        Session state = SESSIONS.get(new SessionKey(playerId, packet.requestId()));
        if (packet.open()) {
            if (packet.watchId() <= LAST_WATCH_IDS.getOrDefault(playerId, 0L)) return;
            LAST_WATCH_IDS.put(playerId, packet.watchId());
            for (var entry : SESSIONS.entrySet()) {
                Session other = entry.getValue();
                if (entry.getKey().playerId().equals(playerId) && other != state && other.watchId != 0L) {
                    other.close();
                    other.lastUsedTick = tick;
                }
            }
            if (state == null) {
                // 闲置订阅清理不等于计划失效；从服务端保留的结果恢复并重新对账，不调用求解器。
                PublishedPlan plan = retainedPlan.get();
                if (plan != null) state = offer(playerId, plan, packet.requestId(), tick);
            }
            if (state == null) {
                sender.accept(new PlanInventoryUpdatePacket(packet.requestId(), packet.watchId(), 1L, true,
                        PreviewInventoryModel.Status.EXPIRED, 0, 1, List.of()));
                return;
            }
        }
        if (state != null) state.watch(packet, tick);
    }

    /** 沿用预览保留期和缓存容量；打开中的订阅不因其他后台结果被淘汰。 */
    static void prune(int tick, int pendingTicks, int maxEntries, long maxNodes) {
        SESSIONS.entrySet().removeIf(entry -> {
            Session state = entry.getValue();
            if (state.watchId != 0L || tick - state.lastUsedTick < pendingTicks) return false;
            state.close();
            return true;
        });
        long weight = SESSIONS.values().stream().mapToLong(Session::weight).sum();
        if (SESSIONS.size() <= maxEntries && weight <= maxNodes) return;
        for (var entry : SESSIONS.entrySet().stream()
                .filter(value -> value.getValue().watchId == 0L)
                .sorted(Comparator.comparingInt(value -> value.getValue().lastUsedTick)).toList()) {
            if (SESSIONS.size() <= maxEntries && weight <= maxNodes) break;
            Session removed = SESSIONS.remove(entry.getKey());
            if (removed != null) { weight -= removed.weight(); removed.close(); }
        }
    }

    static void removePlayer(UUID playerId) {
        SESSIONS.entrySet().removeIf(entry -> {
            if (!entry.getKey().playerId().equals(playerId)) return false;
            entry.getValue().close();
            return true;
        });
        LAST_WATCH_IDS.remove(playerId);
    }

    public static void discardPreview(UUID playerId, long requestId) {
        Session removed = SESSIONS.remove(new SessionKey(playerId, requestId));
        if (removed != null) removed.close();
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || SESSIONS.isEmpty()) return;
        int tick = event.getServer().getTickCount();
        int poll = RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_PREVIEW_INVENTORY_POLL_TICKS);
        int pending = RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_PREVIEW_INVENTORY_PENDING_TICKS);
        prune(tick, pending,
                RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_PLAN_CACHE_MAX_ENTRIES),
                RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_PLAN_CACHE_MAX_NODES));
        for (var entry : List.copyOf(SESSIONS.entrySet())) {
            Session state = entry.getValue();
            ServerPlayer player = event.getServer().getPlayerList().getPlayer(entry.getKey().playerId());
            if (player == null || !enabled() || (state.watchId == 0 && tick - state.lastUsedTick >= pending)) {
                state.close();
                SESSIONS.remove(entry.getKey(), state);
                continue;
            }
            if (state.watchId == 0) continue;
            try {
                state.tick(player, tick, poll, packet -> NetworkHandler.CHANNEL.send(
                        PacketDistributor.PLAYER.with(() -> player), packet));
            } catch (RuntimeException | LinkageError failure) {
                state.unavailable();
                state.send(PreviewInventoryModel.Status.UNAVAILABLE, packet -> NetworkHandler.CHANNEL.send(
                        PacketDistributor.PLAYER.with(() -> player), packet));
                RsiCore.LOGGER.debug("[RSI-preview] Inventory update failed", failure);
            }
        }
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        removePlayer(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        SESSIONS.values().forEach(Session::close);
        SESSIONS.clear();
        LAST_WATCH_IDS.clear();
    }

    static final class Session {
        final PlanResponse plan;
        final long requestId;
        final long previewGeneration;
        final long revision = CraftPlanningRevision.current();
        final PreviewInventoryModel model;
        final MaterialSourceSelection materialSources;
        final boolean watchesContainers;
        final boolean unresolvedDemands;
        final Map<IngredientKey, Long> stored = new HashMap<>();
        final Map<IngredientKey, Long> local = new HashMap<>();
        final Map<IngredientKey, Long> derived = new HashMap<>();
        final Map<IngredientKey, Long> external = new HashMap<>();
        final List<RegisteredMaterialSources.Share> plannedExternal = new ArrayList<>();
        final Map<StackKey, Long> allocatedInputs;
        RegisteredMaterialSources.StockSnapshot extensionStock = RegisteredMaterialSources.StockSnapshot.EMPTY;
        boolean extensionStockCaptured;
        boolean extensionPlanChanged;
        final Map<IngredientKey, Long> pending = new LinkedHashMap<>();
        final Map<StorageFluidKey, IngredientKey> fluidKeys = new HashMap<>();
        final Set<IngredientKey> dirty = new LinkedHashSet<>();
        StorageItemSubscription subscription;
        CraftStorageEndpoint endpoint;
        StorageReference boundReference;
        long watchId;
        long lastWatchId;
        long sequence;
        long bindingGeneration;
        int lastUsedTick;
        int lastPollTick;
        int lastInventoryTimesChanged = Integer.MIN_VALUE;
        boolean full;
        boolean invalidated;
        boolean available;
        boolean derivedDirty;
        PreviewInventoryModel.Status lastStatus;

        Session(PlanResponse plan, long requestId, int tick) {
            this(plan, requestId, tick, 0L, MaterialSourceSelection.ALL);
        }

        Session(PlanResponse plan, long requestId, int tick, long previewGeneration, MaterialSourceSelection materialSources) {
            this.previewGeneration = previewGeneration;
            this.materialSources = materialSources;
            this.plan = plan;
            this.requestId = requestId;
            this.model = new PreviewInventoryModel(plan);
            this.allocatedInputs = PlanningStateValidator.requiredInitialSupply(plan.graph());
            this.unresolvedDemands = plan.graph().hasUnresolvedDemands();
            plan.graph().visitExtensionAllocations((id, stack, count) ->
                    plannedExternal.add(new RegisteredMaterialSources.Share(id, StackKey.of(stack, true), count)));
            this.watchesContainers = model.itemTypes().contains(Items.WATER_BUCKET)
                    || model.itemTypes().contains(Items.LAVA_BUCKET);
            this.lastUsedTick = tick;
        }

        long weight() { return Math.max(1L, (long) plan.graph().nodes().size() + model.keys().size()); }

        void watch(PlanInventoryWatchPacket packet, int tick) {
            if (packet.requestId() != requestId) return;
            if (!packet.open()) {
                if (packet.watchId() == watchId) {
                    close();
                    lastUsedTick = tick;
                }
                return;
            }
            if (packet.watchId() <= lastWatchId) return;
            close();
            watchId = packet.watchId();
            lastWatchId = packet.watchId();
            sequence = 0;
            full = true;
            invalidated = true;
            lastUsedTick = tick;
        }

        void tick(ServerPlayer player, int tick, int pollTicks, Consumer<PlanInventoryUpdatePacket> sender) {
            if (!CraftPlanningRevision.isCurrent(revision)) {
                unavailable();
                send(PreviewInventoryModel.Status.EXPIRED, sender);
                return;
            }
            boolean poll = tick - lastPollTick >= pollTicks;
            var inv = player.getInventory();
            boolean invChanged = inv == null ? !pending.isEmpty() : inv.getTimesChanged() != lastInventoryTimesChanged;
            boolean verifyView = subscription instanceof StorageItemSubscription.GuardedView
                    && (!pending.isEmpty() || (!full && (derivedDirty || invChanged)));
            if (invalidated || poll || verifyView) {
                if (invalidated || poll) lastPollTick = tick;
                CraftStorageEndpoint resolved = resolve(player);
                if (materialSources.storageNetwork() && resolved == null
                        && (plan.storageReference() != null || boundReference != null)) {
                    unavailable();
                } else if (resolved != null && (!resolved.isAvailable()
                        || !resolved.session().hasPermission(player, StoragePermission.VIEW))) {
                    unavailable();
                } else {
                    StorageReference reference = resolved == null ? null : resolved.session().reference();
                    if (invalidated || !available || !Objects.equals(boundReference, reference)
                            || (subscription != null && !subscription.isValid())) bind(player, resolved);
                    else if (subscription == null && resolved != null) snapshot(player, resolved);
                }
                // 后端可能在取初始快照时原地重载。保留失效标记，下个 tick 再绑定。
                if (invalidated && subscription instanceof StorageItemSubscription.GuardedView) return;
                invalidated = false;
            }
            if (!available) {
                send(PreviewInventoryModel.Status.UNAVAILABLE, sender);
                return;
            }
            if (poll || full || derivedDirty || invChanged) {
                if (inv != null) lastInventoryTimesChanged = inv.getTimesChanged();
                // 背包没有统一原生通知；仅在对账间隔或背包自身变动时读取，避免无关网络增量重复扫背包与 Curios。
                Map<IngredientKey, Long> fresh = new HashMap<>();
                try (MaterialSourceSelection.Scope ignored = materialSources.enter()) {
                    MaterialSources.countInventoryForTypes(player, model.itemTypes()).forEach((key, amount) -> {
                        IngredientKey material = IngredientKey.of(key.toStack());
                        if (model.tracks(material)) fresh.merge(material, amount, SaturatingLongMath::add);
                    });
                }
                replace(local, fresh);
            }
            for (var change : pending.entrySet()) {
                stored.put(change.getKey(), change.getValue());
                dirty.add(change.getKey());
            }
            pending.clear();
            if (poll || full || derivedDirty) updateDerived(player);
            if (poll || full || !dirty.isEmpty()) {
                refreshExtensionStock(player, poll || full);
                updateExternal();
            }
            for (IngredientKey key : dirty) {
                model.update(key, SaturatingLongMath.add(physicalAmount(key), external.getOrDefault(key, 0L)));
            }
            dirty.clear();
            PreviewInventoryModel.Status status = model.status();
            if (extensionPlanChanged) status = PreviewInventoryModel.Status.QUOTE_CHANGED;
            if (status == PreviewInventoryModel.Status.READY && derived.entrySet().stream().anyMatch(entry ->
                    entry.getValue() > 0 && SaturatingLongMath.add(local.getOrDefault(entry.getKey(), 0L),
                            stored.getOrDefault(entry.getKey(), 0L)) < model.requiredAmount(entry.getKey()))) {
                // 空桶和流体还可能被同一计划的其他槽位消耗，派生数量不是独立库存。
                status = PreviewInventoryModel.Status.REPLAN;
            }
            if (!invalidated || !(subscription instanceof StorageItemSubscription.GuardedView)) send(status, sender);
        }

        private long physicalAmount(IngredientKey key) {
            return SaturatingLongMath.add(local.getOrDefault(key, 0L),
                    SaturatingLongMath.add(stored.getOrDefault(key, 0L), derived.getOrDefault(key, 0L)));
        }

        private void refreshExtensionStock(ServerPlayer player, boolean periodic) {
            boolean needed = !plannedExternal.isEmpty() || unresolvedDemands || model.keys().stream()
                    .anyMatch(key -> physicalAmount(key) < model.requiredAmount(key));
            if (!needed) {
                extensionStock = RegisteredMaterialSources.StockSnapshot.EMPTY;
                extensionStockCaptured = false;
            } else if (periodic || !extensionStockCaptured) {
                // 原生库存事件可能早于下次轮询发现缺口，此时就应开始询价。
                ResourceLocation recipe = ResourceLocation.tryParse(plan.recipeId());
                extensionStock = RegisteredMaterialSources.capture(player, endpoint, materialSources,
                        model.itemTypes(), RSICraftingMaterialSources.Phase.PLAN,
                        recipe == null ? null : new RSICraftingMaterialSources.Plan(recipe, previewGeneration), null);
                extensionStockCaptured = true;
            }
        }

        private void updateExternal() {
            if (extensionStock.isEmpty() && external.isEmpty()) {
                extensionPlanChanged = !plannedExternal.isEmpty();
                return;
            }
            Map<StackKey, Long> physical = new HashMap<>();
            allocatedInputs.keySet().forEach(key -> physical.put(key, physicalAmount(IngredientKey.of(key.toStack()))));
            var budget = extensionStock.budget();
            List<RegisteredMaterialSources.Share> shares = plannedExternal;
            if (!extensionStock.matchesAllocation(allocatedInputs, physical, plannedExternal)) {
                shares = new ArrayList<>();
                for (var input : allocatedInputs.entrySet()) {
                    long shortfall = input.getValue() - physical.get(input.getKey());
                    if (shortfall > 0) shares.addAll(budget.take(input.getKey(), shortfall));
                }
            }
            extensionPlanChanged = shares != plannedExternal
                    && !summedShares(shares).equals(summedShares(plannedExternal));
            Map<IngredientKey, Long> fresh = new HashMap<>();
            for (var share : shares) {
                fresh.merge(IngredientKey.of(share.key().toStack()), share.count(), SaturatingLongMath::add);
            }
            if (unresolvedDemands) {
                // 仅用于展示的缺料也可能与已确认的输入共用额度。
                if (shares == plannedExternal) plannedExternal.forEach(budget::retain);
                for (IngredientKey key : model.keys()) {
                    long have = SaturatingLongMath.add(physicalAmount(key), fresh.getOrDefault(key, 0L));
                    long gap = model.requiredAmount(key) - have;
                    if (gap <= 0L) continue;
                    var exact = StackKey.of(key.stack(1), true);
                    for (var offer : budget.take(exact, gap)) {
                        fresh.merge(key, offer.count(), SaturatingLongMath::add);
                    }
                }
            }
            replace(external, fresh);
        }

        private static Map<ShareKey, Long> summedShares(List<RegisteredMaterialSources.Share> shares) {
            Map<ShareKey, Long> sums = new HashMap<>();
            for (var share : shares) sums.merge(new ShareKey(share.source(), share.key()), share.count(), SaturatingLongMath::add);
            return sums;
        }

        private record ShareKey(ResourceLocation source, StackKey material) {}

        private CraftStorageEndpoint resolve(ServerPlayer player) {
            if (!materialSources.storageNetwork()) return null;
            if (plan.storageReference() != null) return CraftStorageEndpoints.resolve(plan.storageReference(), player).orElse(null);
            ResourceLocation dimension = ResourceLocation.tryParse(Objects.requireNonNullElse(plan.executionDim(), ""));
            return CraftEndpointSelection.resolveEndpointForCraft(player,
                    dimension == null ? player.level().dimension() : ResourceKey.create(Registries.DIMENSION, dimension),
                    new BlockPos(plan.executionPosX(), plan.executionPosY(), plan.executionPosZ())).orElse(null);
        }

        void bind(ServerPlayer player, CraftStorageEndpoint resolved) {
            detach();
            invalidated = false;
            endpoint = resolved;
            boundReference = resolved == null ? null : resolved.session().reference();
            stored.clear();
            pending.clear();
            fluidKeys.clear();
            dirty.addAll(model.keys());
            if (resolved != null) {
                for (IngredientKey key : model.keys()) {
                    FluidStack fluid = FluidTokenItem.fluid(key.stack(1));
                    if (!fluid.isEmpty()) fluidKeys.put(StorageFluidKey.fromStack(boundReference.backendId(), fluid), key);
                }
                long generation = bindingGeneration;
                StorageItemChangeListener listener = new StorageItemChangeListener.ReadOnlyView() {
                    @Override public void onChanged(ItemStack stack, long amount) {
                        if (generation != bindingGeneration || watchId == 0 || stack.isEmpty()) return;
                        if (model.itemTypes().contains(stack.getItem())) {
                            IngredientKey key = IngredientKey.of(stack);
                            if (model.tracks(key)) pending.put(key, Math.max(0L, amount));
                        }
                        if (watchesContainers && stack.is(Items.BUCKET)) derivedDirty = true;
                    }

                    @Override public void onFluidChanged(FluidStack stack, long amount) {
                        if (generation != bindingGeneration || watchId == 0 || stack.isEmpty()) return;
                        if (!fluidKeys.isEmpty()) {
                            IngredientKey key = fluidKeys.get(StorageFluidKey.fromStack(boundReference.backendId(), stack));
                            if (key != null) pending.put(key, Math.max(0L, amount));
                        }
                        if (watchesContainers && (stack.getFluid() == Fluids.WATER || stack.getFluid() == Fluids.LAVA)) derivedDirty = true;
                    }

                    @Override public void onInvalidated() {
                        // RS 正在遍历监听器集合，必须等 tick 边界再解绑。
                        if (generation == bindingGeneration) invalidated = true;
                    }
                };
                try {
                    subscription = resolved.session().subscribeItemChanges(listener).orElse(null);
                } catch (RuntimeException | LinkageError failure) {
                    subscription = null;
                    RsiCore.LOGGER.debug("[RSI-preview] Falling back to inventory polling", failure);
                }
                snapshot(player, resolved);
            } else available = true;
            full = true;
            derivedDirty = true;
        }

        void snapshot(ServerPlayer player, CraftStorageEndpoint source) {
            var result = source.snapshot(player, model.itemTypes());
            if (!result.successful()) {
                unavailable();
                return;
            }
            Map<IngredientKey, Long> fresh = new HashMap<>();
            result.snapshot().orElseThrow().items().forEach(item -> {
                IngredientKey key = IngredientKey.of(item.stack());
                if (model.tracks(key)) fresh.merge(key, item.amount(), SaturatingLongMath::add);
            });
            if (subscription instanceof StorageItemSubscription.GuardedView
                    && (invalidated || !pending.isEmpty() || !subscription.isValid())) {
                // 快照与同期变化不是原子交付，不能用旧快照清掉较新的通知。
                invalidated = true;
                return;
            }
            replace(stored, fresh);
            pending.clear();
            available = true;
        }

        private void updateDerived(ServerPlayer player) {
            Map<IngredientKey, Long> fresh = new HashMap<>();
            if (endpoint != null) {
                for (var item : List.of(Items.WATER_BUCKET, Items.LAVA_BUCKET)) {
                    IngredientKey key = IngredientKey.of(new ItemStack(item));
                    if (model.tracks(key)) fresh.put(key, Math.max(0L,
                            endpoint.session().countDerivedContainer(player, key.stack(1))));
                }
            }
            replace(derived, fresh);
            derivedDirty = false;
        }

        private void replace(Map<IngredientKey, Long> previous, Map<IngredientKey, Long> fresh) {
            previous.forEach((key, amount) -> {
                if (!amount.equals(fresh.getOrDefault(key, 0L))) dirty.add(key);
            });
            fresh.forEach((key, amount) -> {
                if (!amount.equals(previous.getOrDefault(key, 0L))) dirty.add(key);
            });
            previous.clear();
            previous.putAll(fresh);
        }

        void send(PreviewInventoryModel.Status status, Consumer<PlanInventoryUpdatePacket> sender) {
            var entries = available ? PlanInventoryUpdatePacket.entries(model.drain(full)) : List.<PlanInventoryUpdatePacket.Entry>of();
            if (!full && entries.isEmpty() && status == lastStatus) return;
            for (var packet : PlanInventoryUpdatePacket.split(requestId, watchId, ++sequence, full, status, entries)) sender.accept(packet);
            full = false;
            lastStatus = status;
        }

        void unavailable() {
            detach();
            available = false;
            pending.clear();
        }

        private void detach() {
            bindingGeneration++;
            StorageItemSubscription old = subscription;
            subscription = null;
            if (old != null) old.close();
        }

        void close() {
            watchId = 0;
            detach();
            available = false;
            pending.clear();
        }
    }
}
