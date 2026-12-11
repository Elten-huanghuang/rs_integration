package com.huanghuang.rsintegration.mods.ironsspellbooks;

import io.redspace.ironsspellbooks.api.spells.AbstractSpell;
import io.redspace.ironsspellbooks.api.spells.ISpellContainer;
import io.redspace.ironsspellbooks.registries.ItemRegistry;
import net.minecraft.world.item.ItemStack;

/** 铁魔法卷轴构造叶节点，使 IronSpellBooksRecipe 不直接链接可选模组 API 类。 */
final class IronSpellScrollHelper {
    private IronSpellScrollHelper() {}

    static ItemStack scrollFor(AbstractSpell spell, int level) {
        if (level <= 0) return ItemStack.EMPTY;
        ItemStack stack = new ItemStack(ItemRegistry.SCROLL.get());
        ISpellContainer.createScrollContainer(spell, level, stack);
        return stack;
    }
}
