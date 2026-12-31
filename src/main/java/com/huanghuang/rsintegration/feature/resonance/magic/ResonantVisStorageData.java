package com.huanghuang.rsintegration.feature.resonance.magic;

import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.refinedmods.refinedstorage.api.network.INetwork;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.BlockEntity;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * 共振 Vis 中继的无状态绑定与客户端展示快照助手。
 *
 * <p>仅持久化 {@code RSBinding} 与客户端展示快照；瞬态 centivis 缓冲归属
 * 绑定网络上的 {@link ResonantVisBufferRegistry}，方块破坏不产生复制。</p>
 */
public final class ResonantVisStorageData {
    static final String BINDING = ResonantMagicStorageData.BINDING;
    private static final String DISPLAY_CAPACITY_PER_PRIMAL = "DisplayCapacityPerPrimal";
    private static final String DISPLAY_TOTAL_CENTIVIS = "DisplayTotalCentivis";
    private static final String DISPLAY_PRIMAL_SNAPSHOT = "DisplayPrimalSnapshot";
    private static final String DISPLAY_REACHABLE = "DisplayReachable";

    private final BlockEntity owner;
    @Nullable private CompoundTag binding;
    private int displayCapacityPerPrimal = ResonantVisBufferRegistry.capacityPerPrimal();
    private int displayTotalCentivis;
    private Map<ResourceLocation, Integer> displayPrimalSnapshot = Map.of();
    private boolean displayReachable;

    public ResonantVisStorageData(BlockEntity owner) {
        this.owner = Objects.requireNonNull(owner, "owner");
    }

    public boolean isBound() {
        return binding != null;
    }

    @Nullable
    public CompoundTag binding() {
        return binding == null ? null : binding.copy();
    }

    public void setBinding(@Nullable CompoundTag next) {
        binding = next == null ? null : next.copy();
        refreshDisplayState(true);
    }

    public void clearBinding() {
        binding = null;
        displayCapacityPerPrimal = ResonantVisBufferRegistry.capacityPerPrimal();
        displayTotalCentivis = 0;
        displayPrimalSnapshot = Map.of();
        displayReachable = false;
        owner.setChanged();
        syncToClient();
    }

    public boolean isBoundTo(@Nullable CompoundTag next) {
        return binding != null && next != null && binding.equals(next);
    }

    public boolean reachable() {
        if (owner.getLevel() == null || owner.getLevel().isClientSide) return displayReachable;
        return resolveNetwork() != null;
    }

    public int visBufferCapacityPerPrimal() {
        if (owner.getLevel() != null && !owner.getLevel().isClientSide) {
            return ResonantVisBufferRegistry.capacityPerPrimal();
        }
        return displayCapacityPerPrimal;
    }

    public int totalBufferedCentivis() {
        if (owner.getLevel() != null && !owner.getLevel().isClientSide && binding != null) {
            INetwork network = resolveNetwork();
            return network == null ? 0 : ResonantVisBufferRegistry.totalStored(network);
        }
        return displayTotalCentivis;
    }

    public Map<ResourceLocation, Integer> bufferedCentivisSnapshot() {
        if (owner.getLevel() != null && !owner.getLevel().isClientSide && binding != null) {
            INetwork network = resolveNetwork();
            return network == null ? Map.of() : ResonantVisBufferRegistry.snapshot(network);
        }
        return displayPrimalSnapshot;
    }

    public int storedCentivis(@Nullable ResourceLocation primalId) {
        if (primalId == null) return 0;
        if (owner.getLevel() == null || owner.getLevel().isClientSide || binding == null) {
            return displayPrimalSnapshot.getOrDefault(primalId, 0);
        }
        INetwork network = resolveNetwork();
        return network == null ? 0 : ResonantVisBufferRegistry.stored(network, primalId);
    }

    public int insertCentivis(@Nullable ResourceLocation primalId, int centivis, boolean simulate) {
        if (primalId == null || centivis <= 0
                || owner.getLevel() == null || owner.getLevel().isClientSide) {
            return 0;
        }
        INetwork network = resolveNetwork();
        if (network == null) return 0;
        int accepted = ResonantVisBufferRegistry.insert(network, primalId, centivis, simulate);
        if (!simulate && accepted > 0) {
            refreshDisplayState(false);
        }
        return accepted;
    }

    public int extractCentivis(@Nullable ResourceLocation primalId, int centivis, boolean simulate) {
        if (primalId == null || centivis <= 0
                || owner.getLevel() == null || owner.getLevel().isClientSide) {
            return 0;
        }
        INetwork network = resolveNetwork();
        if (network == null) return 0;
        int taken = ResonantVisBufferRegistry.extract(network, primalId, centivis, simulate);
        if (!simulate && taken > 0) {
            refreshDisplayState(false);
        }
        return taken;
    }

    public void serverTick() {
        if (owner.getLevel() == null || owner.getLevel().isClientSide
                || owner.getLevel().getGameTime() % 10 != 0) {
            return;
        }
        refreshDisplayState(false);
    }

    public void save(CompoundTag tag) {
        if (binding != null) tag.put(BINDING, binding.copy());
        tag.putInt(DISPLAY_CAPACITY_PER_PRIMAL, displayCapacityPerPrimal);
        tag.putInt(DISPLAY_TOTAL_CENTIVIS, displayTotalCentivis);
        tag.putBoolean(DISPLAY_REACHABLE, displayReachable);
        if (!displayPrimalSnapshot.isEmpty()) {
            CompoundTag primals = new CompoundTag();
            for (Map.Entry<ResourceLocation, Integer> entry : displayPrimalSnapshot.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                    primals.putInt(entry.getKey().toString(), entry.getValue());
                }
            }
            if (!primals.isEmpty()) {
                tag.put(DISPLAY_PRIMAL_SNAPSHOT, primals);
            }
        }
    }

    public void load(CompoundTag tag) {
        binding = tag.contains(BINDING, Tag.TAG_COMPOUND) ? tag.getCompound(BINDING).copy() : null;
        displayCapacityPerPrimal = tag.contains(DISPLAY_CAPACITY_PER_PRIMAL, Tag.TAG_INT)
                ? Math.max(1, tag.getInt(DISPLAY_CAPACITY_PER_PRIMAL))
                : ResonantVisBufferRegistry.capacityPerPrimal();
        displayTotalCentivis = Math.max(0, tag.getInt(DISPLAY_TOTAL_CENTIVIS));
        displayReachable = tag.getBoolean(DISPLAY_REACHABLE);
        if (tag.contains(DISPLAY_PRIMAL_SNAPSHOT, Tag.TAG_COMPOUND)) {
            CompoundTag primals = tag.getCompound(DISPLAY_PRIMAL_SNAPSHOT);
            TreeMap<ResourceLocation, Integer> loaded = new TreeMap<>();
            for (String key : primals.getAllKeys()) {
                ResourceLocation id = ResourceLocation.tryParse(key);
                int amount = primals.getInt(key);
                if (id != null && amount > 0) {
                    loaded.put(id, amount);
                }
            }
            displayPrimalSnapshot = loaded.isEmpty() ? Map.of() : Collections.unmodifiableMap(loaded);
        } else {
            displayPrimalSnapshot = Map.of();
        }
    }

    @Nullable
    public INetwork resolveNetwork() {
        if (owner.getLevel() == null || owner.getLevel().isClientSide || binding == null) return null;
        return RSIntegrationNetwork.resolveNetworkForBindingData(
                owner.getLevel().getServer(), binding);
    }

    private void refreshDisplayState(boolean forceSync) {
        INetwork network = resolveNetwork();
        boolean reachable = network != null;
        int capacity = ResonantVisBufferRegistry.capacityPerPrimal();
        Map<ResourceLocation, Integer> snapshot = reachable
                ? ResonantVisBufferRegistry.snapshot(network) : Map.of();
        int total = reachable ? ResonantVisBufferRegistry.totalStored(network) : 0;

        boolean changed = forceSync
                || displayReachable != reachable
                || displayCapacityPerPrimal != capacity
                || displayTotalCentivis != total
                || !displayPrimalSnapshot.equals(snapshot);
        if (!changed) return;

        displayReachable = reachable;
        displayCapacityPerPrimal = capacity;
        displayTotalCentivis = total;
        displayPrimalSnapshot = snapshot;
        owner.setChanged();
        syncToClient();
    }

    private void syncToClient() {
        if (owner.getLevel() != null && !owner.getLevel().isClientSide) {
            owner.getLevel().sendBlockUpdated(owner.getBlockPos(),
                    owner.getBlockState(), owner.getBlockState(), 3);
        }
    }
}
