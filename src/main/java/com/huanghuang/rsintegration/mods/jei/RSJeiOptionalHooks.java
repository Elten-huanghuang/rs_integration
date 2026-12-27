package com.huanghuang.rsintegration.mods.jei;

import com.huanghuang.rsintegration.machine.client.MachineFavoritesClient;
import com.huanghuang.rsintegration.feature.autoeat.client.AutoEatClientEvents;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import com.huanghuang.rsintegration.feature.sidepanel.client.SidePanelState;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import com.refinedmods.refinedstorage.screen.CraftingMonitorScreen;
import mezz.jei.api.gui.handlers.IGuiContainerHandler;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import net.minecraft.client.renderer.Rect2i;
import java.util.ArrayList;
import java.util.List;

/** RS-only JEI hooks. This class must only be loaded when RS is present. */
public final class RSJeiOptionalHooks {
    private RSJeiOptionalHooks() {}

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static void registerGridGuiHandler(IGuiHandlerRegistration registration) {
        registration.addGenericGuiContainerHandler(AbstractContainerScreen.class, new IGuiContainerHandler<AbstractContainerScreen<?>>() {
            @Override public List<Rect2i> getGuiExtraAreas(AbstractContainerScreen<?> screen) {
                return SidePanelState.exclusionAreas(screen);
            }
        });
        registration.addGuiScreenHandler(CraftingMonitorScreen.class, new MonitorJeiGuiHandler());
        registration.addGuiScreenHandler(GridScreen.class, RSJeiOptionalHooks::gridProperties);
        registration.addGuiContainerHandler(GridScreen.class,
                new IGuiContainerHandler<GridScreen>() {
                    @Override
                    public List<Rect2i> getGuiExtraAreas(GridScreen screen) {
                        List<Rect2i> areas = new ArrayList<>();
                        areas.addAll(MachineFavoritesClient.getJeiExtraAreas(screen));
                        areas.addAll(AutoEatClientEvents.getGuiExtraAreas(screen));
                        return List.copyOf(areas);
                    }
                });
    }

    /** JEI 的搜索框、页码和翻页按钮按主窗口边界排布，只有物品避让区域还不够。 */
    static CraftingGuiProperties gridProperties(GridScreen screen) {
        int left = screen.getGuiLeft(), top = screen.getGuiTop();
        int right = left + screen.getXSize(), bottom = top + screen.getYSize();
        if (right <= left || bottom <= top) return null;
        var hub = MachineFavoritesClient.hubBounds(screen);
        if (!hub.isEmpty()) {
            left = Math.min(left, hub.x());
            top = Math.min(top, hub.y());
            right = Math.max(right, hub.right());
            bottom = Math.max(bottom, hub.bottom());
        }
        return CraftingGuiProperties.of(screen, new Rect2i(left, top, right - left, bottom - top));
    }
}
