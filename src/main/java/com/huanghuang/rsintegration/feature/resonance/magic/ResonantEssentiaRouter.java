package com.huanghuang.rsintegration.feature.resonance.magic;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskCore;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskManager;
import com.refinedmods.refinedstorage.api.network.INetwork;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 神秘时代源质在 RS 网络归墟盘上的读写路由器。
 *
 * <p>严格按目标 {@link INetwork} 实际挂载的归墟盘隔离路由，
 * 顺序按盘 UUID 稳定排列；未挂载归墟盘的网络容量为 0，绝不静默丢弃源质。</p>
 */
public final class ResonantEssentiaRouter {
    private static final long DEFAULT_DISK_CAPACITY = 65_536L;

    private ResonantEssentiaRouter() {}

    public static Map<ResourceLocation, Long> snapshot(@Nullable INetwork network) {
        List<UnifiedDiskCore> disks = networkDisks(network);
        if (disks.isEmpty()) return Map.of();
        TreeMap<ResourceLocation, Long> merged = new TreeMap<>();
        for (UnifiedDiskCore disk : disks) {
            for (Map.Entry<ResourceLocation, Long> entry : disk.essentiaSnapshot().entrySet()) {
                merged.merge(entry.getKey(), entry.getValue(), SaturatingLongMath::add);
            }
        }
        return merged.isEmpty() ? Map.of() : Collections.unmodifiableMap(merged);
    }

    public static long stored(@Nullable INetwork network, @Nullable ResourceLocation aspectId) {
        if (aspectId == null) return 0L;
        long total = 0L;
        for (UnifiedDiskCore disk : networkDisks(network)) {
            total = SaturatingLongMath.add(total, disk.essentiaAmount(aspectId));
            if (total == Long.MAX_VALUE) return Long.MAX_VALUE;
        }
        return total;
    }

    public static long totalStored(@Nullable INetwork network) {
        long total = 0L;
        for (UnifiedDiskCore disk : networkDisks(network)) {
            total = SaturatingLongMath.add(total, disk.totalEssentia());
            if (total == Long.MAX_VALUE) return Long.MAX_VALUE;
        }
        return total;
    }

    public static long capacity(@Nullable INetwork network) {
        List<UnifiedDiskCore> disks = networkDisks(network);
        if (disks.isEmpty()) return 0L;
        long perDisk = perDiskCapacity();
        long total = 0L;
        for (int i = 0; i < disks.size(); i++) {
            total = SaturatingLongMath.add(total, perDisk);
            if (total == Long.MAX_VALUE) return Long.MAX_VALUE;
        }
        return total;
    }

    public static long insert(@Nullable INetwork network, @Nullable ResourceLocation aspectId,
                              long amount, boolean simulate) {
        if (aspectId == null || amount <= 0L) return 0L;
        List<UnifiedDiskCore> disks = networkDisks(network);
        if (disks.isEmpty()) return 0L;
        long perDisk = perDiskCapacity();
        long moved = 0L;
        for (UnifiedDiskCore disk : disks) {
            if (moved >= amount) break;
            long accepted = disk.insertEssentia(aspectId, amount - moved, perDisk, simulate);
            moved += accepted;
        }
        return moved;
    }

    public static long extract(@Nullable INetwork network, @Nullable ResourceLocation aspectId,
                               long amount, boolean simulate) {
        if (aspectId == null || amount <= 0L) return 0L;
        List<UnifiedDiskCore> disks = networkDisks(network);
        if (disks.isEmpty()) return 0L;
        long moved = 0L;
        for (UnifiedDiskCore disk : disks) {
            if (moved >= amount) break;
            long taken = disk.extractEssentia(aspectId, amount - moved, simulate);
            moved += taken;
        }
        return moved;
    }

    private static List<UnifiedDiskCore> networkDisks(@Nullable INetwork network) {
        if (network == null || !(network.getLevel() instanceof ServerLevel level)) return List.of();
        UnifiedDiskManager manager = UnifiedDiskManager.existing(level.getServer());
        return manager == null ? List.of() : manager.mounts().disksForNetwork(network);
    }

    private static long perDiskCapacity() {
        if (RSIntegrationConfig.COMMON_SPEC != null
                && RSIntegrationConfig.COMMON_SPEC.isLoaded()
                && RSIntegrationConfig.THAUMCRAFT_ESSENTIA_JAR_CAPACITY != null) {
            return Math.max(64L, RSIntegrationConfig.THAUMCRAFT_ESSENTIA_JAR_CAPACITY.get());
        }
        return DEFAULT_DISK_CAPACITY;
    }
}
