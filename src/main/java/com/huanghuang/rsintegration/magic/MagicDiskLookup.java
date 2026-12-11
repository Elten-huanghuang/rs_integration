package com.huanghuang.rsintegration.magic;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;

import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskCore;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskManager;
import net.minecraft.server.MinecraftServer;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** 已挂载归墟盘的只读查询与容量汇总叶工具，供 MagicDiskStore 与 MagicResourceReservations 共同使用。 */
public final class MagicDiskLookup {
    private MagicDiskLookup() {}

    static List<UnifiedDiskCore> mountedDisks(@Nullable UnifiedDiskManager manager) {
        if (manager == null) return List.of();
        List<UnifiedDiskCore> disks = new ArrayList<>();
        for (UnifiedDiskManager.Entry entry : manager.entries().values()) {
            if (entry.core != null && manager.mounts().mounted(entry.id)) {
                disks.add(entry.core);
            }
        }
        disks.sort(Comparator.comparing(disk -> disk.diskId));
        return disks;
    }

    static List<UnifiedDiskCore> mountedDisks(@Nullable MinecraftServer server) {
        return mountedDisks(UnifiedDiskManager.existing(server));
    }

    static long capacity(List<UnifiedDiskCore> disks, MagicResourceKind kind) {
        long capacity = 0L;
        for (UnifiedDiskCore disk : disks) {
            capacity = SaturatingLongMath.add(capacity, disk.magicCapacity(kind));
            if (capacity == Long.MAX_VALUE) return Long.MAX_VALUE;
        }
        return capacity;
    }
}
