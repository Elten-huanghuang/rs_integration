package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;

/** 虚拟配方和锁定的标签输入都要使用实际选中的物品及其 NBT。 */
final class PlanRecipeLookup {
    private PlanRecipeLookup() {}

    static ItemStack displayedStack(PlanTreeNode node) {
        return node.lockedMaterial != null && !node.lockedMaterial.isEmpty()
                ? node.lockedMaterial : node.displayStack;
    }

    static boolean open(@Nullable PlanTreeNode node, boolean uses) {
        return node != null && (uses || !RecipeCandidateRules.isPatternLeaf(node)) && open(displayedStack(node), uses);
    }

    static boolean open(@Nullable ItemStack stack, boolean uses) {
        if (stack == null || stack.isEmpty()) return false;
        try {
            return RecipeBrowserBridge.showRecipesOrUses(stack.copy(), uses);
        } catch (LinkageError | RuntimeException failure) {
            RsiCore.LOGGER.debug("[RSI-Plan] Recipe browser lookup failed", failure);
            return false;
        }
    }
}
