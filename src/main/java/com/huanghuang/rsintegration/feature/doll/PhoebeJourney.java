package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.List;

/** 苦旅的存档适配边界。只读取识别出的字段，不依赖其类、文件名或版本。 */
public final class PhoebeJourney {
    static final String MOD = "the_long_travail";
    private static final ResourceLocation DIARY = ResourceLocation.fromNamespaceAndPath(MOD, MOD);
    private static final List<String> ASPECTS = List.of(
            "flourishing", "abyss", "far_reach", "deep_valley", "underworld", "boundless");
    static final int ALL = (1 << ASPECTS.size()) - 1;

    private PhoebeJourney() {}

    public static boolean loaded() {
        return ModList.get() != null && ModList.get().isLoaded(MOD);
    }

    static boolean diary(ItemStack stack) {
        return !stack.isEmpty() && DIARY.equals(ForgeRegistries.ITEMS.getKey(stack.getItem()));
    }

    static int revealed(CompoundTag persisted) {
        return persisted.getCompound(MOD).getInt("revealed_aspects") & ALL;
    }

    static boolean merge(CompoundTag journal, PhoebeProgress progress) {
        if (journal == null || !journal.getBoolean("Initialized") || !journal.hasUUID("JourneyId")
                || !journal.contains("Requirements", Tag.TAG_COMPOUND)) return false;
        CompoundTag requirements = journal.getCompound("Requirements");
        boolean known = false;
        for (int i = 0; i < ASPECTS.size(); i++) {
            if (!requirements.contains(ASPECTS.get(i), Tag.TAG_COMPOUND)) continue;
            CompoundTag theme = requirements.getCompound(ASPECTS.get(i));
            if (!theme.contains("Biomes", Tag.TAG_LIST) || !theme.contains("Structures", Tag.TAG_LIST)) continue;
            known = true;
            collect(theme, "CompletedBiomes", progress.biomes(), 1 << i, progress);
            collect(theme, "CompletedStructures", progress.structures(), 1 << i, progress);
        }
        if (!known) return false;
        int witnesses = (journal.getInt("Witnesses") | journal.getInt("ForcedWitnesses"))
                & ~journal.getInt("ForcedMalices") & ALL;
        progress.started(witnesses);
        return true;
    }

    private static void collect(CompoundTag theme, String key, CompoundTag targets, int bit, PhoebeProgress progress) {
        for (Tag entry : theme.getList(key, Tag.TAG_STRING)) {
            String id = entry.getAsString();
            int old = targets.getInt(id);
            if ((old & bit) != 0) continue;
            ResourceLocation parsed = ResourceLocation.tryParse(id);
            if (parsed != null && !parsed.getPath().isEmpty() && parsed.toString().equals(id)) {
                targets.putInt(id, old | bit);
                progress.visibilityChanged();
            }
        }
    }
}
