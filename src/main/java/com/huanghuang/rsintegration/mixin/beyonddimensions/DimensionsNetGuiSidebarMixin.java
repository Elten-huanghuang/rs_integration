package com.huanghuang.rsintegration.mixin.beyonddimensions;

import com.huanghuang.rsintegration.crafting.ui.PlanTooltips;
import com.huanghuang.rsintegration.crafting.progress.client.ExecutionMonitorClient;
import com.huanghuang.rsintegration.feature.autoeat.client.AutoEatClientEvents;
import com.huanghuang.rsintegration.client.gui.style.CraftingUiStyle;
import com.wintercogs.beyonddimensions.client.gui.widget.LeftButtonSidebar;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.wintercogs.beyonddimensions.client.gui.DimensionsNetGUI", remap = false)
public abstract class DimensionsNetGuiSidebarMixin extends Screen {
    protected DimensionsNetGuiSidebarMixin(Component title) { super(title); }

    @Shadow(remap = false)
    protected LeftButtonSidebar leftButtonSidebar;

    @Inject(method = {"init", "m_7856_"}, at = @At("TAIL"), remap = false, require = 0)
    private void rsi$installSidebarControls(CallbackInfo ci) {
        if (leftButtonSidebar == null) return;
        AutoEatClientEvents.installControlsAfterNativeInit(this);
        // 原生侧栏下面已有机器中心、共振和自动进食；监控器放在首行外侧。
        var monitor = new CraftingUiStyle.ActionButton(Math.max(0, leftButtonSidebar.getX() - 18),
                leftButtonSidebar.getY(), 16, 16, Component.literal("\u2261"),
                false, button -> ExecutionMonitorClient.openBeyondDimensionsTerminal(this));
        monitor.setTooltip(PlanTooltips.toWidgetTooltip(PlanTooltips.action(
                "rsi.monitor.open_crafting_monitor", "rsi.control_center.nav.monitor.body")));
        addRenderableWidget(monitor);
    }
}
