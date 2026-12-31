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
 * 共振要素罐的无状态绑定、过滤与展示快照助手。
 *
 * <p>所有源质权威数据均保存在绑定 RS 网络的归墟盘中；本对象只持久化
 * {@code RSBinding}、可选标签过滤 {@code FilterAspect} 和客户端展示快照，
 * 破坏或移动方块绝不复制源质。</p>
 */
public final class ResonantEssentiaStorageData {
    static final String BINDING = ResonantMagicStorageData.BINDING;
    static final String FILTER_ASPECT = "FilterAspect";
    private static final String DISPLAY_CAPACITY = "DisplayCapacity";
    private static final String DISPLAY_TOTAL = "DisplayTotal";
    private static final String DISPLAY_ASPECT_COUNT = "DisplayAspectCount";
    private static final String DISPLAY_FILTER_AMOUNT = "DisplayFilterAmount";
    private static final String DISPLAY_REACHABLE = "DisplayReachable";
    private static final String DISPLAY_ASPECTS = "DisplayAspects";

    private final BlockEntity owner;
    @Nullable private CompoundTag binding;
    @Nullable private ResourceLocation filterAspect;
    private long displayCapacity;
    private long displayTotal;
    private int displayAspectCount;
    private long displayFilterAmount;
    private boolean displayReachable;
    private Map<ResourceLocation, Long> displayAspects = Map.of();

    public ResonantEssentiaStorageData(BlockEntity owner) {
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
        displayCapacity = 0L;
        displayTotal = 0L;
        displayAspectCount = 0;
        displayFilterAmount = 0L;
        displayReachable = false;
        displayAspects = Map.of();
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

    @Nullable
    public ResourceLocation filterAspect() {
        return filterAspect;
    }

    public void setFilterAspect(@Nullable ResourceLocation next) {
        if (Objects.equals(filterAspect, next)) return;
        filterAspect = next;
        refreshDisplayState(true);
    }

    public long essentiaCapacity() {
        if (owner.getLevel() != null && !owner.getLevel().isClientSide && binding != null) {
            INetwork network = resolveNetwork();
            return network == null ? 0L : ResonantEssentiaRouter.capacity(network);
        }
        return displayCapacity;
    }

    public long totalStoredEssentia() {
        if (owner.getLevel() != null && !owner.getLevel().isClientSide && binding != null) {
            INetwork network = resolveNetwork();
            return network == null ? 0L : ResonantEssentiaRouter.totalStored(network);
        }
        return displayTotal;
    }

    public int storedAspectCount() {
        if (owner.getLevel() != null && !owner.getLevel().isClientSide && binding != null) {
            INetwork network = resolveNetwork();
            return network == null ? 0 : ResonantEssentiaRouter.snapshot(network).size();
        }
        return displayAspectCount;
    }

    public long storedAmount(@Nullable ResourceLocation aspectId) {
        if (aspectId == null) return 0L;
        if (owner.getLevel() == null || owner.getLevel().isClientSide || binding == null) {
            if (aspectId.equals(filterAspect)) return displayFilterAmount;
            return displayAspects.getOrDefault(aspectId, 0L);
        }
        INetwork network = resolveNetwork();
        return network == null ? 0L : ResonantEssentiaRouter.stored(network, aspectId);
    }

    public Map<ResourceLocation, Long> storedAspectsSnapshot() {
        if (owner.getLevel() == null || owner.getLevel().isClientSide || binding == null) {
            return displayAspects;
        }
        INetwork network = resolveNetwork();
        return network == null ? Map.of() : ResonantEssentiaRouter.snapshot(network);
    }

    public long insertEssentia(@Nullable ResourceLocation aspectId, long amount, boolean simulate) {
        if (aspectId == null || amount <= 0L
                || owner.getLevel() == null || owner.getLevel().isClientSide) {
            return 0L;
        }
        if (filterAspect != null && !filterAspect.equals(aspectId)) return 0L;
        INetwork network = resolveNetwork();
        if (network == null) return 0L;
        long accepted = ResonantEssentiaRouter.insert(network, aspectId, amount, simulate);
        if (!simulate && accepted > 0L) {
            refreshDisplayState(false);
        }
        return accepted;
    }

    public long extractEssentia(@Nullable ResourceLocation aspectId, long amount, boolean simulate) {
        if (aspectId == null || amount <= 0L
                || owner.getLevel() == null || owner.getLevel().isClientSide) {
            return 0L;
        }
        if (filterAspect != null && !filterAspect.equals(aspectId)) return 0L;
        INetwork network = resolveNetwork();
        if (network == null) return 0L;
        long taken = ResonantEssentiaRouter.extract(network, aspectId, amount, simulate);
        if (!simulate && taken > 0L) {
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
        if (filterAspect != null) tag.putString(FILTER_ASPECT, filterAspect.toString());
        tag.putLong(DISPLAY_CAPACITY, displayCapacity);
        tag.putLong(DISPLAY_TOTAL, displayTotal);
        tag.putInt(DISPLAY_ASPECT_COUNT, displayAspectCount);
        tag.putLong(DISPLAY_FILTER_AMOUNT, displayFilterAmount);
        tag.putBoolean(DISPLAY_REACHABLE, displayReachable);
        if (!displayAspects.isEmpty()) {
            CompoundTag aspectsTag = new CompoundTag();
            for (Map.Entry<ResourceLocation, Long> entry : displayAspects.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0L) {
                    aspectsTag.putLong(entry.getKey().toString(), entry.getValue());
                }
            }
            if (!aspectsTag.isEmpty()) {
                tag.put(DISPLAY_ASPECTS, aspectsTag);
            }
        }
    }

    public void load(CompoundTag tag) {
        binding = tag.contains(BINDING, Tag.TAG_COMPOUND) ? tag.getCompound(BINDING).copy() : null;
        filterAspect = tag.contains(FILTER_ASPECT, Tag.TAG_STRING)
                ? ResourceLocation.tryParse(tag.getString(FILTER_ASPECT)) : null;
        displayCapacity = Math.max(0L, number(tag, DISPLAY_CAPACITY, 0L));
        displayTotal = Math.max(0L, number(tag, DISPLAY_TOTAL, 0L));
        displayAspectCount = Math.max(0, tag.getInt(DISPLAY_ASPECT_COUNT));
        displayFilterAmount = Math.max(0L, number(tag, DISPLAY_FILTER_AMOUNT, 0L));
        displayReachable = tag.getBoolean(DISPLAY_REACHABLE);
        if (tag.contains(DISPLAY_ASPECTS, Tag.TAG_COMPOUND)) {
            CompoundTag aspectsTag = tag.getCompound(DISPLAY_ASPECTS);
            TreeMap<ResourceLocation, Long> loaded = new TreeMap<>();
            for (String key : aspectsTag.getAllKeys()) {
                ResourceLocation id = ResourceLocation.tryParse(key);
                long amount = number(aspectsTag, key, 0L);
                if (id != null && amount > 0L) {
                    loaded.put(id, amount);
                }
            }
            displayAspects = loaded.isEmpty() ? Map.of() : Collections.unmodifiableMap(loaded);
        } else {
            displayAspects = Map.of();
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
        long capacity = reachable ? ResonantEssentiaRouter.capacity(network) : 0L;
        Map<ResourceLocation, Long> snapshot = reachable
                ? ResonantEssentiaRouter.snapshot(network) : Map.of();
        long total = reachable ? ResonantEssentiaRouter.totalStored(network) : 0L;
        int aspectCount = snapshot.size();
        long filterAmount = filterAspect != null ? snapshot.getOrDefault(filterAspect, 0L) : 0L;

        boolean changed = forceSync
                || displayReachable != reachable
                || displayCapacity != capacity
                || displayTotal != total
                || displayAspectCount != aspectCount
                || displayFilterAmount != filterAmount
                || !displayAspects.equals(snapshot);
        if (!changed) return;

        displayReachable = reachable;
        displayCapacity = capacity;
        displayTotal = total;
        displayAspectCount = aspectCount;
        displayFilterAmount = filterAmount;
        displayAspects = snapshot;
        owner.setChanged();
        syncToClient();
    }

    private static long number(CompoundTag tag, String key, long fallback) {
        if (tag.contains(key, Tag.TAG_LONG)) return tag.getLong(key);
        if (tag.contains(key, Tag.TAG_INT)) return tag.getInt(key);
        return fallback;
    }

    private void syncToClient() {
        if (owner.getLevel() != null && !owner.getLevel().isClientSide) {
            owner.getLevel().sendBlockUpdated(owner.getBlockPos(),
                    owner.getBlockState(), owner.getBlockState(), 3);
        }
    }
}
