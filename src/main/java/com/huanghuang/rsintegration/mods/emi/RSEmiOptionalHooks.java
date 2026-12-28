package com.huanghuang.rsintegration.mods.emi;

import com.huanghuang.rsintegration.client.gui.style.CraftingPanelBounds;
import com.huanghuang.rsintegration.crafting.monitor.MonitorTaskList;
import com.huanghuang.rsintegration.crafting.ui.PlanScreenHost;
import com.huanghuang.rsintegration.feature.autoeat.client.AutoEatClientEvents;
import com.huanghuang.rsintegration.feature.sidepanel.client.SidePanelState;
import com.huanghuang.rsintegration.machine.client.MachineFavoritesClient;
import com.refinedmods.refinedstorage.RSContainerMenus;
import com.refinedmods.refinedstorage.screen.CraftingMonitorScreen;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import com.refinedmods.refinedstorage.screen.widget.sidebutton.SideButton;
import dev.emi.emi.api.EmiRegistry;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.renderer.Rect2i;

import java.util.ArrayList;
import java.util.List;

/** RS-only EMI hooks. This class must only be loaded when RS is present. */
public final class RSEmiOptionalHooks {
    private RSEmiOptionalHooks() {}

    public static void registerRefinedStorage(EmiRegistry registry) {
        registerGridExclusion(registry);
        registry.addGenericExclusionArea((screen, consumer) -> {
            for (var area : SidePanelState.exclusionAreas(screen)) consumer.accept(RSEmiPlugin.toBounds(area));
        });
        registerMonitorBounds(registry);
        registry.addRecipeHandler(RSContainerMenus.GRID.get(), new EmiCraftingStationTransferHandler());
        // JEMI 在插件注册末尾替换 extraHandlers，等全部插件注册完成再包装。
        registry.addDeferredRecipes(ignored -> EmiSidePanelTransferHandler.install());
    }

    public static void registerGridExclusion(EmiRegistry registry) {
        registry.addExclusionArea(GridScreen.class, (screen, consumer) -> {
            for (var area : MachineFavoritesClient.getJeiExtraAreas(screen)) {
                consumer.accept(RSEmiPlugin.toBounds(area));
            }
            for (var area : AutoEatClientEvents.getGuiExtraAreas(screen)) {
                consumer.accept(RSEmiPlugin.toBounds(area));
            }
        });
    }

    private static void registerMonitorBounds(EmiRegistry registry) {
        RSEmiPlugin.registerScreenBounds(registry, CraftingMonitorScreen.class, RSEmiOptionalHooks::monitorBounds);
    }

    private static Rect2i monitorBounds(CraftingMonitorScreen screen) {
        if (screen instanceof PlanScreenHost host && host.rsi$planPage() != null) {
            return host.rsi$planPage() instanceof CraftingPanelBounds panel
                    ? panel.panelBounds()
                    : new Rect2i(0, 0, screen.width, screen.height);
        }
        List<Rect2i> areas = new ArrayList<>();
        areas.add(new Rect2i(screen.getGuiLeft(), screen.getGuiTop(), screen.getXSize(), screen.getYSize()));
        for (var child : screen.children()) {
            if (child instanceof MonitorTaskList tasks) addVisible(areas, tasks);
        }
        for (SideButton button : screen.getSideButtons()) addVisible(areas, button);
        int left = areas.stream().mapToInt(Rect2i::getX).min().orElse(screen.getGuiLeft());
        int top = areas.stream().mapToInt(Rect2i::getY).min().orElse(screen.getGuiTop());
        int right = areas.stream().mapToInt(area -> area.getX() + area.getWidth()).max().orElse(left);
        int bottom = areas.stream().mapToInt(area -> area.getY() + area.getHeight()).max().orElse(top);
        return new Rect2i(left, top, right - left, bottom - top);
    }

    private static void addVisible(List<Rect2i> areas, AbstractWidget widget) {
        if (widget.visible && widget.getWidth() > 0 && widget.getHeight() > 0) {
            areas.add(new Rect2i(widget.getX(), widget.getY(), widget.getWidth(), widget.getHeight()));
        }
    }
}
