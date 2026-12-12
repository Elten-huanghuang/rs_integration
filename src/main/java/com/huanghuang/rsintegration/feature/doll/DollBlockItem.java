package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;

import javax.annotation.Nullable;
import java.util.List;

/** 晃晃玩偶方块物品；安装 Curios 时可作为头部饰品佩戴在头顶。 */
public class DollBlockItem extends BlockItem {

    public static final String TOOLTIP_KEY = "item.rs_integration.huang_love_doll.tooltip";
    public static final String LORE_PREFIX = "item.rs_integration.huang_love_doll.lore.";
    public static final int LORE_LINE_COUNT = 10;

    public DollBlockItem(Block block, Properties properties) {
        super(block, properties);
    }

    @Override
    public void inventoryTick(ItemStack stack, Level level, Entity entity, int slot, boolean selected) {
        super.inventoryTick(stack, level, entity, slot, selected);
        if (entity instanceof ServerPlayer player) DollTitles.collect(player, stack);
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable(TOOLTIP_KEY)
                .withStyle(style -> style.withColor(0xFFF2C6)));
    }
}
