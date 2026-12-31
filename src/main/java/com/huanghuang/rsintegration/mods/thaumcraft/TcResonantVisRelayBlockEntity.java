package com.huanghuang.rsintegration.mods.thaumcraft;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.feature.resonance.magic.ResonantVisBufferRegistry;
import com.huanghuang.rsintegration.feature.resonance.magic.ResonantVisStorage;
import com.huanghuang.rsintegration.feature.resonance.magic.ResonantVisStorageData;
import com.refinedmods.refinedstorage.api.network.INetwork;
import dev.tc4port.thaumcraft.api.aspect.AspectId;
import dev.tc4port.thaumcraft.api.aspect.BuiltinAspects;
import dev.tc4port.thaumcraft.api.aspect.VisAction;
import dev.tc4port.thaumcraft.api.aspect.VisCost;
import dev.tc4port.thaumcraft.api.node.VisCapabilities;
import dev.tc4port.thaumcraft.api.node.VisNetworkApi;
import dev.tc4port.thaumcraft.api.node.VisSource;
import dev.tc4port.thaumcraft.api.vis.VisAccess;
import dev.tc4port.thaumcraft.api.vis.VisChangeRequest;
import dev.tc4port.thaumcraft.api.vis.VisChangeResult;
import dev.tc4port.thaumcraft.api.vis.VisStorage;
import dev.tc4port.thaumcraft.api.vis.VisStorageCapabilities;
import dev.tc4port.thaumcraft.api.vis.VisStorageView;
import dev.tc4port.thaumcraft.api.wand.pipeline.WandVisStages;
import dev.tc4port.thaumcraft.block.entity.ArcaneWorktableBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.util.LazyOptional;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 神秘时代跨维度共振 Vis 中继方块实体。
 *
 * <p>将本地充能灵气节点/Vis 中继网络的六大初等要素 centivis 汇入绑定 RS 网络的瞬态缓冲，
 * 同时作为 {@link VisSource} 跨维度供给远端中继网络，并可直接向正下方奥术工作台法杖槽补能。</p>
 */
public final class TcResonantVisRelayBlockEntity extends BlockEntity
        implements VisSource, ResonantVisStorage {
    private static final int DEFAULT_WORKTABLE_CHARGE_RATE = 10;
    private static final List<AspectId> PRIMALS = List.of(
            BuiltinAspects.AER,
            BuiltinAspects.TERRA,
            BuiltinAspects.IGNIS,
            BuiltinAspects.AQUA,
            BuiltinAspects.ORDO,
            BuiltinAspects.PERDITIO);

    private static final Object HARVEST_LOCK = new Object();
    private static final IdentityHashMap<Object, Integer> HARVESTING_NETWORKS = new IdentityHashMap<>();

    private final ResonantVisStorageData storage;
    private LazyOptional<VisSource> visSourceCap = LazyOptional.of(() -> this);
    private boolean registeredWithVisNetwork;
    private boolean harvesting;

    public TcResonantVisRelayBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
        this.storage = new ResonantVisStorageData(this);
    }

    // ---- ResonantVisStorage / ResonantNetworkBindable ----

    @Override public boolean isBound() { return storage.isBound(); }
    @Override @Nullable public CompoundTag binding() { return storage.binding(); }

    @Override
    public void setBinding(@Nullable CompoundTag next) {
        storage.setBinding(next);
        syncVisNetworkRegistration();
    }

    @Override
    public void clearBinding() {
        storage.clearBinding();
        unregisterFromVisNetwork();
    }

    @Override public boolean isBoundTo(@Nullable CompoundTag next) { return storage.isBoundTo(next); }
    @Override public boolean reachable() { return storage.reachable(); }
    @Override public int visBufferCapacityPerPrimal() { return storage.visBufferCapacityPerPrimal(); }
    @Override public int totalBufferedCentivis() { return storage.totalBufferedCentivis(); }
    @Override public Map<ResourceLocation, Integer> bufferedCentivisSnapshot() {
        return storage.bufferedCentivisSnapshot();
    }

    // ---- Lifecycle & Server Tick ----

    @Override
    public void onLoad() {
        super.onLoad();
        syncVisNetworkRegistration();
    }

    @Override
    public void setRemoved() {
        unregisterFromVisNetwork();
        super.setRemoved();
    }

    @Override
    public void onChunkUnloaded() {
        unregisterFromVisNetwork();
        super.onChunkUnloaded();
    }

    @Override
    public void serverTick() {
        storage.serverTick();
        if (!(level instanceof ServerLevel serverLevel) || isRemoved()) return;
        syncVisNetworkRegistration();
        INetwork network = storage.resolveNetwork();
        if (network == null) return;

        harvestFromLocalVisNetwork(serverLevel, network);
        rechargeWorktableBelow(serverLevel, network);
    }

    private void harvestFromLocalVisNetwork(ServerLevel serverLevel, INetwork network) {
        int capacity = ResonantVisBufferRegistry.capacityPerPrimal();
        harvesting = true;
        beginNetworkHarvest(network);
        try {
            for (AspectId primal : PRIMALS) {
                int stored = ResonantVisBufferRegistry.stored(network, primal.value());
                int room = capacity - stored;
                if (room <= 0) continue;
                int drained = VisNetworkApi.drain(
                        serverLevel, worldPosition, primal, room, VisAction.EXECUTE);
                if (drained > 0) {
                    ResonantVisBufferRegistry.insert(network, primal.value(), drained, false);
                }
            }
        } finally {
            endNetworkHarvest(network);
            harvesting = false;
        }
    }

    static void beginNetworkHarvest(@Nullable Object networkKey) {
        if (networkKey == null) return;
        synchronized (HARVEST_LOCK) {
            HARVESTING_NETWORKS.merge(networkKey, 1, Integer::sum);
        }
    }

    static void endNetworkHarvest(@Nullable Object networkKey) {
        if (networkKey == null) return;
        synchronized (HARVEST_LOCK) {
            Integer depth = HARVESTING_NETWORKS.get(networkKey);
            if (depth == null || depth <= 1) {
                HARVESTING_NETWORKS.remove(networkKey);
            } else {
                HARVESTING_NETWORKS.put(networkKey, depth - 1);
            }
        }
    }

    static boolean isNetworkHarvesting(@Nullable Object networkKey) {
        if (networkKey == null) return false;
        synchronized (HARVEST_LOCK) {
            return HARVESTING_NETWORKS.getOrDefault(networkKey, 0) > 0;
        }
    }

    private void rechargeWorktableBelow(ServerLevel serverLevel, INetwork network) {
        int rate = worktableChargeRate();
        if (rate <= 0) return;
        BlockPos belowPos = worldPosition.below();
        if (!serverLevel.isLoaded(belowPos)) return;
        if (!(serverLevel.getBlockEntity(belowPos) instanceof ArcaneWorktableBlockEntity worktable)) {
            return;
        }
        ItemStack wand = worktable.getItem(ArcaneWorktableBlockEntity.WAND_SLOT);
        if (wand.isEmpty()) return;
        VisStorage wandStorage = wand.getCapability(VisStorageCapabilities.ITEM).orElse(null);
        if (wandStorage == null) return;

        VisStorageView snapshot = wandStorage.snapshot();
        boolean mutated = false;
        for (AspectId aspect : List.copyOf(snapshot.capacityCentivis().keySet())) {
            int max = snapshot.capacityCentivis().getOrDefault(aspect, 0);
            int cur = snapshot.currentCentivis().getOrDefault(aspect, 0);
            int missing = max - cur;
            if (missing <= 0) continue;
            int want = Math.min(rate, missing);
            int available = ResonantVisBufferRegistry.extract(network, aspect.value(), want, true);
            if (available <= 0) continue;

            VisChangeResult result = wandStorage.change(
                    VisAccess.machine(serverLevel, worldPosition),
                    VisChangeRequest.insert(WandVisStages.ADD, VisCost.ofCentivis(aspect, available)),
                    VisAction.EXECUTE,
                    false,
                    false,
                    plan -> {
                        int settled = plan.settled(aspect);
                        return settled <= 0
                                || ResonantVisBufferRegistry.extract(
                                        network, aspect.value(), settled, false) == settled;
                    });
            if (result.mutated()) {
                mutated = true;
            }
        }
        if (mutated) {
            worktable.setChanged();
        }
    }

    private void syncVisNetworkRegistration() {
        if (!(level instanceof ServerLevel serverLevel)) return;
        boolean shouldRegister = !isRemoved() && isBound() && reachable()
                && serverLevel.isLoaded(worldPosition);
        if (shouldRegister && !registeredWithVisNetwork) {
            VisNetworkApi.registerSource(serverLevel, worldPosition);
            registeredWithVisNetwork = true;
        } else if (!shouldRegister && registeredWithVisNetwork) {
            VisNetworkApi.removeSource(serverLevel, worldPosition);
            registeredWithVisNetwork = false;
        }
    }

    private void unregisterFromVisNetwork() {
        if (registeredWithVisNetwork && level instanceof ServerLevel serverLevel) {
            VisNetworkApi.removeSource(serverLevel, worldPosition);
        }
        registeredWithVisNetwork = false;
    }

    // ---- VisSource ----

    @Override
    public boolean canSupplyVis() {
        if (isRemoved() || harvesting || !(level instanceof ServerLevel) || !isBound()) {
            return false;
        }
        INetwork network = storage.resolveNetwork();
        return network != null && !isNetworkHarvesting(network);
    }

    @Override
    public BlockPos networkEndpoint() {
        return worldPosition;
    }

    @Override
    public Object simulationIdentity() {
        INetwork network = storage.resolveNetwork();
        return network != null ? network : this;
    }

    @Override
    public int takeVis(AspectId aspect, int requested, VisAction action, int alreadySimulated) {
        if (!(level instanceof ServerLevel serverLevel)
                || serverLevel.getServer() == null
                || !serverLevel.getServer().isSameThread()) {
            return 0;
        }
        if (isRemoved() || harvesting || !isBound()) return 0;
        INetwork network = storage.resolveNetwork();
        if (network == null) return 0;
        boolean networkBusy = isNetworkHarvesting(network);
        return VisTransferContract.takeVis(
                true, harvesting || networkBusy, aspect, requested, action, alreadySimulated,
                (primalId, amount, simulate) ->
                        ResonantVisBufferRegistry.extract(network, primalId, amount, simulate));
    }

    // ---- Capabilities & Persistence ----

    @Nonnull
    @Override
    public <T> LazyOptional<T> getCapability(@Nonnull Capability<T> cap, @Nullable Direction side) {
        if (cap == VisCapabilities.SOURCE) return visSourceCap.cast();
        return super.getCapability(cap, side);
    }

    @Override
    public void invalidateCaps() {
        super.invalidateCaps();
        visSourceCap.invalidate();
    }

    @Override
    public void reviveCaps() {
        super.reviveCaps();
        visSourceCap = LazyOptional.of(() -> this);
    }

    @Override
    protected void saveAdditional(CompoundTag tag) {
        super.saveAdditional(tag);
        storage.save(tag);
    }

    @Override
    public void load(CompoundTag tag) {
        super.load(tag);
        storage.load(tag);
    }

    @Override
    public CompoundTag getUpdateTag() {
        return saveWithoutMetadata();
    }

    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    private static int worktableChargeRate() {
        if (RSIntegrationConfig.COMMON_SPEC != null
                && RSIntegrationConfig.COMMON_SPEC.isLoaded()
                && RSIntegrationConfig.THAUMCRAFT_VIS_RELAY_WORKTABLE_CHARGE_RATE != null) {
            return Math.max(0, RSIntegrationConfig.THAUMCRAFT_VIS_RELAY_WORKTABLE_CHARGE_RATE.get());
        }
        return DEFAULT_WORKTABLE_CHARGE_RATE;
    }

    @FunctionalInterface
    interface VisExtractor {
        int extract(ResourceLocation primalId, int amount, boolean simulate);
    }

    /** 无世界依赖的 VisSource 抽取与防重入契约（供单元测试直接验证）。 */
    static final class VisTransferContract {
        private VisTransferContract() {}

        static boolean canSupply(boolean boundAndReachable, boolean removed, boolean harvesting) {
            return boundAndReachable && !removed && !harvesting;
        }

        static int takeVis(boolean boundAndReachable, boolean harvesting,
                           @Nullable AspectId aspect, int requested,
                           @Nullable VisAction action, int alreadySimulated,
                           VisExtractor extractor) {
            if (!canSupply(boundAndReachable, false, harvesting)) return 0;
            if (aspect == null || action == null || requested <= 0 || alreadySimulated < 0) return 0;
            if (action == VisAction.SIMULATE) {
                int totalRequested = (int) Math.min(
                        Integer.MAX_VALUE, (long) requested + (long) alreadySimulated);
                int available = Math.max(0, extractor.extract(aspect.value(), totalRequested, true));
                int remaining = available - alreadySimulated;
                return remaining <= 0 ? 0 : Math.min(requested, remaining);
            }
            int taken = Math.max(0, extractor.extract(aspect.value(), requested, false));
            return Math.min(requested, taken);
        }
    }
}
