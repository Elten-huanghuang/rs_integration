package com.huanghuang.rsintegration.mods.goety;

import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/** 诡厄遗物 0.6.2 的黄金牌位掩码，供双端查询使用。 */
public final class GoldenCardResonance {
    private GoldenCardResonance() {}

    public static int activeMask(List<ResonanceStorageView> views) {
        int mask = 0;
        for (ResonanceStorageView view : views) {
            for (ResonanceStorageView.StoredStack stored : view.storedStacks()) {
                if (stored.slot() >= 27 && stored.slot() < 36) mask |= cardBit(stored.stack());
            }
        }
        return mask;
    }

    static int cardBit(ItemStack stack) {
        if (stack.isEmpty()) return 0;
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (id == null || !id.getNamespace().equals("goeticlegacy")) return 0;
        int base = switch (id.getPath()) {
            case "golden_card_reality" -> 0;
            case "golden_card_dream" -> 2;
            case "golden_card_eternity" -> 4;
            default -> -1;
        };
        if (base < 0) return 0;
        boolean reversed = stack.hasTag() && stack.getTag().getBoolean("GoeticCardReversed");
        return 1 << (base + (reversed ? 1 : 0));
    }
}
