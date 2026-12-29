package com.huanghuang.rsintegration.storage.rs;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

import java.util.HashMap;
import java.util.Map;

/** v6 只有资源计数表是无序多重集。配方节点、槽位、物品自带列表仍按原顺序核对。 */
final class NativePatternCheckpoint {
    private NativePatternCheckpoint() {}

    static boolean matches(CompoundTag saved, CompoundTag live) {
        if (saved.equals(live)) return true;
        CompoundTag a = saved.copy();
        CompoundTag b = live.copy();
        if (!tables(a, b, "ToExtractInitial", "ToExtractInitialFluids")
                || !tables(a.getCompound("InternalStorage"), b.getCompound("InternalStorage"), "Items")
                || !tables(a.getCompound("InternalFluidStorage"), b.getCompound("InternalFluidStorage"), "Fluids")) return false;
        ListTag left = a.getList("Crafts", Tag.TAG_COMPOUND);
        ListTag right = b.getList("Crafts", Tag.TAG_COMPOUND);
        if (left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) {
            if (!tables(left.getCompound(i), right.getCompound(i), "ItemsReceived", "FluidsReceived",
                    "SingleItemSetToRequire", "SingleFluidSetToRequire")) return false;
        }
        return a.equals(b);
    }

    private static boolean tables(CompoundTag a, CompoundTag b, String... keys) {
        for (String key : keys) {
            if (!(a.get(key) instanceof ListTag left) || !(b.get(key) instanceof ListTag right)
                    || left.equals(right)) continue;
            if (left.size() != right.size() || left.getElementType() != Tag.TAG_COMPOUND
                    || right.getElementType() != Tag.TAG_COMPOUND) return false;
            Map<Tag, Integer> counts = new HashMap<>();
            for (Tag row : left) counts.merge(row, 1, Integer::sum);
            for (Tag row : right) {
                Integer n = counts.get(row);
                if (n == null) return false;
                if (n == 1) counts.remove(row);
                else counts.put(row, n - 1);
            }
            a.remove(key);
            b.remove(key);
        }
        return true;
    }
}
