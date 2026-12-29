package com.huanghuang.rsintegration.client.storage;

import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RenderTooltipEvent;

import javax.annotation.Nullable;
import java.util.List;

/** 保留 Goose 专属提示组件注册及美术参数。 */
@OnlyIn(Dist.CLIENT)
public final class GooseTooltipPanel extends DollTooltipPanel {
    GooseTooltipPanel(List<Component> paragraphs, int maxWidth, int maxHeight) {
        super(Skin.GOOSE, paragraphs, maxWidth, maxHeight);
    }

    static void gather(RenderTooltipEvent.GatherComponents event) {
        gather(event, Skin.GOOSE, GooseTooltipPanel::new);
    }

    @Nullable
    static GooseTooltipPanel find(List<ClientTooltipComponent> components) {
        return find(components, GooseTooltipPanel.class);
    }

    static void reserveFrameSpace(RenderTooltipEvent.Pre event) {
        reserveFrameSpace(event, GooseTooltipPanel.class);
    }
}
