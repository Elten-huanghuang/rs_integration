package com.huanghuang.rsintegration.mods.quark;

import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.List;

/** 用 JEI/EMI 当前展示的方块反查台阶，冻结终端材料和产物。 */
final class SlabToBlockDynamicTarget {
    private SlabToBlockDynamicTarget() {}

    static void register() {
        DynamicTargetRecipeProvider.register(
                SlabToBlockSupport::hasSlabToBlockSerializer,
                SlabToBlockDynamicTarget::freeze);
    }

    @Nullable
    static DynamicTargetRecipeProvider.Target freeze(
            Recipe<?> recipe, @Nullable ItemStack output,
            @Nullable ServerLevel level, @Nullable ItemStack base) {
        if (output == null || output.isEmpty()) return null;
        Item slab = SlabToBlockSupport.slabFor(level, output);
        ItemStack canonical = new ItemStack(output.getItem());
        if (slab == null || !ItemStack.isSameItemSameTags(canonical, output)) return null;
        return new DynamicTargetRecipeProvider.Target(
                canonical,
                SlabToBlockSupport.ingredients(slab),
                List.of());
    }
}
