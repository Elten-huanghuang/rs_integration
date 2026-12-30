package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Objects;

/** 按完整 ID 保存来源主题位集，重抽后仍可在原主题解密时公开旧记录。 */
final class PhoebeProgress {
    private static final String KEY = "rs_integration:phoebe";
    private final CompoundTag data;

    PhoebeProgress(CompoundTag persisted) {
        data = child(persisted, KEY);
    }

    private static CompoundTag child(CompoundTag tag, String key) {
        if (!tag.contains(key, Tag.TAG_COMPOUND)) tag.put(key, new CompoundTag());
        return tag.getCompound(key);
    }

    CompoundTag biomes() { return child(data, "biomes"); }
    CompoundTag structures() { return child(data, "structures"); }
    void started(int witnesses) {
        if (!data.getBoolean("started")) data.putBoolean("started", true);
        int old = data.getInt("witnesses");
        if ((old | witnesses) != old) data.putInt("witnesses", old | witnesses);
    }

    void visibilityChanged() { data.putBoolean("changed", true); }
    boolean takeVisibilityChange() {
        if (!data.getBoolean("changed")) return false;
        data.remove("changed");
        return true;
    }

    boolean pending() { return data.getBoolean("started") && !data.getBoolean("gift"); }
    void gifted() { data.putBoolean("gift", true); }
    int unlocked() { return data.getInt("titles"); }
    int choice() { return data.contains("choice") ? data.getInt("choice") : PhoebeState.AUTO; }
    boolean preferred() { return data.getBoolean("preferred"); }
    void prefer(boolean value) { data.putBoolean("preferred", value); }
    void select(int choice) {
        data.putInt("choice", choice);
        prefer(choice != PhoebeState.HIDDEN);
    }

    int unlock(boolean obtained, boolean wearing, List<Integer> milestones, int allWitnesses) {
        int mask = unlocked();
        if (obtained || wearing) mask |= 1;
        if (wearing) mask |= 2;
        int b = biomes().size(), s = structures().size();
        for (int i = 0; i < milestones.size(); i++) {
            int count = i < 3 ? b : i < 6 ? s : Math.min(b, s);
            if (count >= milestones.get(i)) mask |= 1 << (i + 2);
        }
        if (data.getInt("witnesses") == allWitnesses) mask |= 1 << 10;
        int finalTitle = 1 << (PhoebeState.COUNT - 1);
        if ((mask & (finalTitle - 1)) == finalTitle - 1) mask |= finalTitle;
        if (unlocked() != mask) data.putInt("titles", mask);
        return mask;
    }

    static List<ResourceLocation> visible(CompoundTag targets, int revealed) {
        return targets.getAllKeys().stream().filter(id -> (targets.getInt(id) & revealed) != 0)
                .map(ResourceLocation::tryParse).filter(Objects::nonNull).sorted().toList();
    }
}
