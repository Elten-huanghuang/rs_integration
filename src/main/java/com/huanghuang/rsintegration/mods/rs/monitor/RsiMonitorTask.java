package com.huanghuang.rsintegration.mods.rs.monitor;

import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.monitor.MonitorExecution;
import com.refinedmods.refinedstorage.api.render.IElementDrawer;
import com.refinedmods.refinedstorage.apiimpl.API;
import com.refinedmods.refinedstorage.screen.CraftingMonitorScreen;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.util.UUID;

/** 兼容原生标签内部的 Task 强转；执行仍由 RSI 管理。 */
public final class RsiMonitorTask extends CraftingMonitorScreen.Task {
    private final ItemStack target;
    private final CraftProgressSnapshot snapshot;
    private final CraftMaterialView materials;
    private final MonitorExecution execution;

    public RsiMonitorTask(ItemStack target, CraftProgressSnapshot snapshot) {
        this(target, snapshot, CraftMaterialView.EMPTY);
    }

    public RsiMonitorTask(ItemStack target, CraftProgressSnapshot snapshot, CraftMaterialView materials) {
        // 原生 int 数量只作为图标占位，实际数量由下面的 long 提示和元素显示。
        super(snapshot.craftId(), API.instance().createCraftingRequestInfo(target, 1), 1, 0L, 0,
                RsiMonitorElement.elements(materials));
        this.target = target.copy();
        this.snapshot = snapshot;
        this.materials = materials;
        this.execution = new MonitorExecution(this.target, snapshot, materials);
    }

    public UUID craftId() { return snapshot.craftId(); }
    public CraftProgressSnapshot snapshot() { return snapshot; }
    public CraftMaterialView materials() { return materials; }
    public MonitorExecution execution() { return execution; }

    @Override public void drawIcon(GuiGraphics graphics, int x, int y,
                                   IElementDrawer<ItemStack> items, IElementDrawer<FluidStack> fluids) {
        FluidTokenRenderer.render(graphics, target, x, y);
    }

    @Override public void drawTooltip(Font font, GuiGraphics graphics, int x, int y) {
        graphics.renderComponentTooltip(font, execution.tooltip(), x, y);
    }
}
