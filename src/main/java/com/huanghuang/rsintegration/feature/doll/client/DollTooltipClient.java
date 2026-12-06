package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.feature.doll.DollBlockItem;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.List;

/** 晃晃玩偶客户端 Tooltip 故事展开逻辑（沿用无限盘的按住 Shift 展开风格）。 */
@OnlyIn(Dist.CLIENT)
public final class DollTooltipClient {

    private static final int TITLE_COLOR = 0xFFE07D;
    private static final int BODY_COLOR = 0xF5EFE0;
    private static final int HINT_COLOR = 0xD6C38E;

    private DollTooltipClient() {}

    @SubscribeEvent
    public static void onItemTooltip(ItemTooltipEvent event) {
        if (event.getItemStack().getItem() != ModItems.HUANG_LOVE_DOLL.get()) {
            return;
        }
        appendStory(event.getToolTip(), Screen.hasShiftDown());
    }

    static void appendStory(List<Component> tooltip, boolean expanded) {
        String lore = DollBlockItem.LORE_PREFIX;
        if (!expanded) {
            tooltip.add(Component.translatable(lore + "expand")
                    .withStyle(style -> style.withColor(HINT_COLOR)));
            return;
        }

        tooltip.add(Component.empty());
        tooltip.add(Component.translatable(lore + "title")
                .withStyle(style -> style.withColor(TITLE_COLOR).withBold(true)));
        for (int line = 1; line <= DollBlockItem.LORE_LINE_COUNT; line++) {
            tooltip.add(Component.translatable(lore + line)
                    .withStyle(style -> style.withColor(BODY_COLOR)));
        }
    }
}
