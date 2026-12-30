package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.feature.curios.client.CuriosHover;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;
import top.theillusivec4.curios.api.client.CuriosRendererRegistry;
import top.theillusivec4.curios.common.inventory.CurioSlot;

/** 仅在 Curios 已加载时通过反射触发的客户端饰品渲染器注册类。 */
@OnlyIn(Dist.CLIENT)
public final class DollCuriosClient {

    private DollCuriosClient() {}

    public static void register() {
        CuriosRendererRegistry.register(RsiItems.HUANG_LOVE_DOLL.get(), DollCurioRenderer::new);
        CuriosRendererRegistry.register(RsiItems.PHOEBE_DOLL.get(), DollCurioRenderer::new);
        CuriosRendererRegistry.register(RsiItems.KK_DOLL.get(), DollCurioRenderer::new);
        CuriosRendererRegistry.register(RsiItems.LOVIN_DOLL.get(), DollCurioRenderer::new);
        CuriosRendererRegistry.register(RsiItems.GOOSE_DOLL.get(), GooseCurioRenderer::new);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGHEST, CuriosHover::onRenderTick);
        MinecraftForge.EVENT_BUS.addListener(DollCuriosClient::onRightClick);
    }

    private static void onRightClick(ScreenEvent.MouseButtonPressed.Pre event) {
        if (event.getButton() != 1 || !(event.getScreen() instanceof AbstractContainerScreen<?> screen)
                || !screen.getMenu().getCarried().isEmpty()) return;
        CurioSlot slot = CuriosHover.current(screen);
        if (slot == null || slot.isCosmetic() || !"head".equals(slot.getIdentifier())) return;
        if (slot.getItem().is(RsiItems.HUANG_LOVE_DOLL.get())) {
            event.setCanceled(true);
            DollTitleClient.openScreen();
        } else if (slot.getItem().is(RsiItems.LOVIN_DOLL.get()) && LovinClient.active()) {
            event.setCanceled(true);
            LovinTitleScreen.open();
        } else if (slot.getItem().is(RsiItems.PHOEBE_DOLL.get()) && PhoebeClient.wearing()) {
            event.setCanceled(true);
            PhoebeTitleScreen.open();
        } else if (slot.getItem().is(RsiItems.GOOSE_DOLL.get())
                && GooseClient.state().active() && GooseClient.state().wearing()) {
            event.setCanceled(true);
            GooseTitleScreen.open();
        }
    }
}
