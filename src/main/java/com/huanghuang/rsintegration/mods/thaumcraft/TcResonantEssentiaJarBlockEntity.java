package com.huanghuang.rsintegration.mods.thaumcraft;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.feature.resonance.magic.ResonantEssentiaStorage;
import com.huanghuang.rsintegration.feature.resonance.magic.ResonantEssentiaStorageData;
import com.refinedmods.refinedstorage.api.network.INetwork;
import dev.tc4port.thaumcraft.api.ThaumcraftApiHelper;
import dev.tc4port.thaumcraft.api.aspect.AspectAmounts;
import dev.tc4port.thaumcraft.api.aspect.AspectContainerView;
import dev.tc4port.thaumcraft.api.aspect.AspectId;
import dev.tc4port.thaumcraft.api.essentia.EssentiaApi;
import dev.tc4port.thaumcraft.api.essentia.EssentiaCapabilities;
import dev.tc4port.thaumcraft.api.essentia.EssentiaSource;
import dev.tc4port.thaumcraft.api.essentia.EssentiaStorageView;
import dev.tc4port.thaumcraft.api.essentia.EssentiaTransferMode;
import dev.tc4port.thaumcraft.api.essentia.EssentiaTransport;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.util.LazyOptional;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 神秘时代共振要素罐方块实体。
 *
 * <p>无状态绑定到 RS 网络归墟盘，仅持久化绑定信息、可选过滤标签与客户端展示快照。
 * 原生实现 {@link EssentiaSource}、{@link EssentiaTransport}、{@link AspectContainerView}
 * 并通过 {@link EssentiaCapabilities#STORAGE} 暴露 {@link EssentiaStorageView}，
 * 支持无标签（多要素蓄罐）与贴标签（单要素锁吸罐）双模式。</p>
 */
public final class TcResonantEssentiaJarBlockEntity extends BlockEntity
        implements EssentiaSource, EssentiaTransport, AspectContainerView, ResonantEssentiaStorage {
    public static final int UNFILTERED_SUCTION = 32;
    public static final int UNFILTERED_MIN_SUCTION = 24;
    public static final int FILTERED_SUCTION = 64;
    public static final int FILTERED_MIN_SUCTION = 32;
    private static final int ACTIVE_INTAKE_INTERVAL_TICKS = 5;

    private final ResonantEssentiaStorageData storage;
    private final EssentiaStorageView storageView = new StorageViewAdapter();
    private LazyOptional<EssentiaSource> sourceCap = LazyOptional.of(() -> this);
    private LazyOptional<EssentiaTransport> transportCap = LazyOptional.of(() -> this);
    private LazyOptional<EssentiaStorageView> storageCap = LazyOptional.of(() -> storageView);
    private boolean pulling;

    public TcResonantEssentiaJarBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
        this.storage = new ResonantEssentiaStorageData(this);
    }

    // ---- ResonantEssentiaStorage / ResonantNetworkBindable ----

    @Override public boolean isBound() { return storage.isBound(); }
    @Override @Nullable public CompoundTag binding() { return storage.binding(); }
    @Override public void setBinding(@Nullable CompoundTag next) { storage.setBinding(next); }
    @Override public void clearBinding() { storage.clearBinding(); }
    @Override public boolean isBoundTo(@Nullable CompoundTag next) { return storage.isBoundTo(next); }
    @Override public boolean reachable() { return storage.reachable(); }
    @Override public long essentiaCapacity() { return storage.essentiaCapacity(); }
    @Override public long totalStoredEssentia() { return storage.totalStoredEssentia(); }
    @Override public int storedAspectCount() { return storage.storedAspectCount(); }
    @Override @Nullable public ResourceLocation filterAspect() { return storage.filterAspect(); }
    @Override public long storedAmount(ResourceLocation aspectId) { return storage.storedAmount(aspectId); }
    @Override public Map<ResourceLocation, Long> storedAspectsSnapshot() { return storage.storedAspectsSnapshot(); }

    @Override
    public long insertEssentia(ResourceLocation aspectId, long amount, boolean simulate) {
        return storage.insertEssentia(aspectId, amount, simulate);
    }

    @Override
    public long extractEssentia(ResourceLocation aspectId, long amount, boolean simulate) {
        return storage.extractEssentia(aspectId, amount, simulate);
    }

    @Nullable
    public AspectId filterAspectId() {
        ResourceLocation id = storage.filterAspect();
        return id == null ? null : AspectId.of(id);
    }

    public void setFilterAspect(@Nullable AspectId aspect) {
        storage.setFilterAspect(aspect == null ? null : aspect.value());
    }

    @Nullable
    INetwork resolvedNetwork() {
        return storage.resolveNetwork();
    }

    @Override
    public void serverTick() {
        storage.serverTick();
        if (!(level instanceof ServerLevel serverLevel) || isRemoved() || pulling) return;
        if (!isActiveIntakeEnabled()) return;
        long gameTime = serverLevel.getGameTime();
        if (gameTime % ACTIVE_INTAKE_INTERVAL_TICKS != 0L) return;
        tryActiveIntake(serverLevel, gameTime);
    }

    private void tryActiveIntake(ServerLevel serverLevel, long gameTime) {
        INetwork selfNetwork = resolvedNetwork();
        if (selfNetwork == null) return;
        int mySuction = suctionAmount(null);
        if (mySuction <= 0) return;

        AspectId filter = filterAspectId();
        Direction[] dirs = Direction.values();
        int offset = (int) Math.floorMod(gameTime / ACTIVE_INTAKE_INTERVAL_TICKS, dirs.length);
        for (int i = 0; i < dirs.length; i++) {
            Direction dir = dirs[(offset + i) % dirs.length];
            BlockPos adjPos = worldPosition.relative(dir);
            if (!serverLevel.isLoaded(adjPos)) continue;
            Direction opp = dir.getOpposite();
            EssentiaTransport neighbor = ThaumcraftApiHelper.getConnectableTransport(serverLevel, adjPos, opp);
            if (neighbor == null || neighbor == this || !neighbor.canOutputTo(opp)) continue;
            if (neighbor instanceof TcResonantEssentiaJarBlockEntity other
                    && isSameBoundNetwork(selfNetwork, other.resolvedNetwork())) {
                continue;
            }
            if (neighbor.suctionAmount(opp) >= mySuction || mySuction < neighbor.minimumSuction()) continue;

            AspectId candidate = selectPullAspect(neighbor, opp, filter);
            if (candidate == null) continue;
            if (insertEssentia(candidate.value(), 1L, true) < 1L) continue;

            pulling = true;
            try {
                int taken = EssentiaApi.take(
                        serverLevel, neighbor, candidate, 1, opp, EssentiaTransferMode.EXECUTE);
                if (taken > 0) {
                    insertEssentia(candidate.value(), taken, false);
                    return;
                }
            } finally {
                pulling = false;
            }
        }
    }

    static boolean isSameBoundNetwork(@Nullable Object selfNetwork, @Nullable Object otherNetwork) {
        return selfNetwork != null && selfNetwork == otherNetwork;
    }

    @Nullable
    private static AspectId selectPullAspect(EssentiaTransport neighbor, Direction side,
                                             @Nullable AspectId filter) {
        if (filter != null) {
            return neighbor.availableEssentia(filter, side) > 0 ? filter : null;
        }
        AspectId direct = neighbor.essentiaType(side);
        if (direct != null && neighbor.availableEssentia(direct, side) > 0) {
            return direct;
        }
        AspectId extractable = neighbor.extractableAspect(side);
        if (extractable != null && neighbor.availableEssentia(extractable, side) > 0) {
            return extractable;
        }
        return null;
    }

    // ---- EssentiaSource ----

    @Override
    public int extractEssentia(AspectId aspect, int amount, EssentiaTransferMode mode) {
        return takeEssentia(aspect, amount, null, mode);
    }

    // ---- EssentiaTransport ----

    @Override
    public boolean isConnectable(Direction face) {
        return true;
    }

    @Override
    public boolean canInputFrom(Direction face) {
        return isActive();
    }

    @Override
    public boolean canOutputTo(Direction face) {
        return isActive();
    }

    @Override
    @Nullable
    public AspectId suctionType(Direction face) {
        return HybridTransportContract.suctionType(isActive(), hasSpace(), filterAspectId());
    }

    @Override
    public int suctionAmount(Direction face) {
        return HybridTransportContract.suctionAmount(isActive(), hasSpace(), filterAspectId());
    }

    @Override
    public int minimumSuction() {
        return HybridTransportContract.minimumSuction(isActive(), filterAspectId());
    }

    @Override
    public boolean renderExtendedTube() {
        return true;
    }

    @Override
    @Nullable
    public AspectId essentiaType(Direction face) {
        AspectId filter = filterAspectId();
        long filteredStored = filter == null ? 0L : storedAmount(filter.value());
        return HybridTransportContract.essentiaType(isActive(), filter, filteredStored);
    }

    @Override
    public int essentiaAmount(Direction face) {
        AspectId filter = filterAspectId();
        long filteredStored = filter == null ? 0L : storedAmount(filter.value());
        return HybridTransportContract.essentiaAmount(
                isActive(), filter, filteredStored, totalStoredEssentia());
    }

    @Override
    @Nullable
    public AspectId extractableAspect(Direction face) {
        return HybridTransportContract.extractableAspect(
                isActive(), filterAspectId(), storedAspectsSnapshot());
    }

    @Override
    public int availableEssentia(AspectId aspect, Direction face) {
        if (!isActive() || aspect == null) return 0;
        return HybridTransportContract.availableEssentia(
                true, filterAspectId(), aspect, storedAmount(aspect.value()));
    }

    @Override
    public int addEssentia(AspectId aspect, int amount, Direction face, EssentiaTransferMode mode) {
        if (!isActive() || aspect == null || amount <= 0 || mode == null) return 0;
        AspectId filter = filterAspectId();
        if (filter != null && !filter.equals(aspect)) return 0;
        long accepted = insertEssentia(aspect.value(), amount, !mode.executes());
        return (int) Math.min(amount, Math.max(0L, accepted));
    }

    @Override
    public int takeEssentia(AspectId aspect, int amount, Direction face, EssentiaTransferMode mode) {
        if (!isActive() || aspect == null || amount <= 0 || mode == null) return 0;
        AspectId filter = filterAspectId();
        if (filter != null && !filter.equals(aspect)) return 0;
        long taken = extractEssentia(aspect.value(), amount, !mode.executes());
        return (int) Math.min(amount, Math.max(0L, taken));
    }

    // ---- AspectContainerView ----

    @Override
    public AspectAmounts visibleAspects() {
        if (!isActive()) return AspectAmounts.EMPTY;
        AspectId filter = filterAspectId();
        if (filter != null) {
            int amt = SaturatingLongMath.clampToInt(storedAmount(filter.value()));
            return amt > 0 ? AspectAmounts.of(filter, amt) : AspectAmounts.EMPTY;
        }
        Map<ResourceLocation, Long> snapshot = storedAspectsSnapshot();
        if (snapshot.isEmpty()) return AspectAmounts.EMPTY;
        Map<AspectId, Integer> amounts = new LinkedHashMap<>();
        for (Map.Entry<ResourceLocation, Long> entry : snapshot.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0L) {
                amounts.put(AspectId.of(entry.getKey()), SaturatingLongMath.clampToInt(entry.getValue()));
            }
        }
        return amounts.isEmpty() ? AspectAmounts.EMPTY : new AspectAmounts(amounts);
    }

    @Override
    public List<AspectId> visibleAspectOrder() {
        AspectAmounts visible = visibleAspects();
        return visible.amounts().isEmpty() ? List.of() : new ArrayList<>(visible.amounts().keySet());
    }

    @Override
    public Set<AspectId> visibleAspectFilters() {
        AspectId filter = filterAspectId();
        return filter == null ? Set.of() : Set.of(filter);
    }

    // ---- Capabilities & Persistence ----

    @Nonnull
    @Override
    public <T> LazyOptional<T> getCapability(@Nonnull Capability<T> cap, @Nullable Direction side) {
        if (cap == EssentiaCapabilities.SOURCE) return sourceCap.cast();
        if (cap == EssentiaCapabilities.TRANSPORT) return transportCap.cast();
        if (cap == EssentiaCapabilities.STORAGE) return storageCap.cast();
        return super.getCapability(cap, side);
    }

    @Override
    public void invalidateCaps() {
        super.invalidateCaps();
        sourceCap.invalidate();
        transportCap.invalidate();
        storageCap.invalidate();
    }

    @Override
    public void reviveCaps() {
        super.reviveCaps();
        sourceCap = LazyOptional.of(() -> this);
        transportCap = LazyOptional.of(() -> this);
        storageCap = LazyOptional.of(() -> storageView);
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

    private boolean isActive() {
        return isBound() && reachable();
    }

    private boolean hasSpace() {
        if (!isActive()) return false;
        long cap = essentiaCapacity();
        return cap > 0L && totalStoredEssentia() < cap;
    }

    private static boolean isActiveIntakeEnabled() {
        if (RSIntegrationConfig.COMMON_SPEC != null
                && RSIntegrationConfig.COMMON_SPEC.isLoaded()
                && RSIntegrationConfig.THAUMCRAFT_ESSENTIA_JAR_ACTIVE_INTAKE != null) {
            return RSIntegrationConfig.THAUMCRAFT_ESSENTIA_JAR_ACTIVE_INTAKE.get();
        }
        return true;
    }

    /**
     * 通过独立视图适配器暴露 {@link EssentiaStorageView}，避免其 {@code int essentiaCapacity()}
     * 与 {@link ResonantEssentiaStorage#essentiaCapacity()} 的 {@code long} 返回类型冲突。
     */
    private final class StorageViewAdapter implements EssentiaStorageView {
        @Override
        public AspectAmounts visibleAspects() {
            return TcResonantEssentiaJarBlockEntity.this.visibleAspects();
        }

        @Override
        public List<AspectId> visibleAspectOrder() {
            return TcResonantEssentiaJarBlockEntity.this.visibleAspectOrder();
        }

        @Override
        public Set<AspectId> visibleAspectFilters() {
            return TcResonantEssentiaJarBlockEntity.this.visibleAspectFilters();
        }

        @Override
        public AspectAmounts essentiaContents(Direction side) {
            return TcResonantEssentiaJarBlockEntity.this.visibleAspects();
        }

        @Override
        public int essentiaCapacity() {
            return SaturatingLongMath.clampToInt(TcResonantEssentiaJarBlockEntity.this.essentiaCapacity());
        }

        @Override
        public boolean sharedEssentiaCapacity() {
            return true;
        }

        @Override
        @Nullable
        public AspectId essentiaFilter() {
            return TcResonantEssentiaJarBlockEntity.this.filterAspectId();
        }
    }

    /** 无世界依赖的混合双模式传输纯契约计算（便于单元测试直接验证）。 */
    static final class HybridTransportContract {
        private HybridTransportContract() {}

        @Nullable
        static AspectId suctionType(boolean active, boolean hasSpace, @Nullable AspectId filter) {
            if (!active || !hasSpace) return null;
            return filter;
        }

        static int suctionAmount(boolean active, boolean hasSpace, @Nullable AspectId filter) {
            if (!active || !hasSpace) return 0;
            return filter != null ? FILTERED_SUCTION : UNFILTERED_SUCTION;
        }

        static int minimumSuction(boolean active, @Nullable AspectId filter) {
            if (!active) return 0;
            return filter != null ? FILTERED_MIN_SUCTION : UNFILTERED_MIN_SUCTION;
        }

        @Nullable
        static AspectId essentiaType(boolean active, @Nullable AspectId filter, long filteredStored) {
            if (!active || filter == null) return null;
            return filteredStored > 0L ? filter : null;
        }

        static int essentiaAmount(boolean active, @Nullable AspectId filter,
                                  long filteredStored, long totalStored) {
            if (!active) return 0;
            long value = filter != null ? filteredStored : totalStored;
            return SaturatingLongMath.clampToInt(Math.max(0L, value));
        }

        @Nullable
        static AspectId extractableAspect(boolean active, @Nullable AspectId filter,
                                          Map<ResourceLocation, Long> snapshot) {
            if (!active || snapshot == null || snapshot.isEmpty()) return null;
            if (filter != null) {
                return snapshot.getOrDefault(filter.value(), 0L) > 0L ? filter : null;
            }
            for (Map.Entry<ResourceLocation, Long> entry : snapshot.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0L) {
                    return AspectId.of(entry.getKey());
                }
            }
            return null;
        }

        static int availableEssentia(boolean active, @Nullable AspectId filter,
                                     @Nullable AspectId queried, long storedAmount) {
            if (!active || queried == null || storedAmount <= 0L) return 0;
            if (filter != null && !filter.equals(queried)) return 0;
            return SaturatingLongMath.clampToInt(storedAmount);
        }
    }
}
