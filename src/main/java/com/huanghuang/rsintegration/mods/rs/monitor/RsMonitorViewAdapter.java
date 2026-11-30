package com.huanghuang.rsintegration.mods.rs.monitor;

import com.huanghuang.rsintegration.crafting.monitor.*;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import com.huanghuang.rsintegration.mixin.refinedstorage.MonitorAmountsAccessor;
import com.huanghuang.rsintegration.mixin.refinedstorage.MonitorErrorAccessor;
import com.huanghuang.rsintegration.mixin.refinedstorage.MonitorFluidAccessor;
import com.huanghuang.rsintegration.mixin.refinedstorage.MonitorItemAccessor;
import com.huanghuang.rsintegration.mixin.refinedstorage.MonitorTaskAccessor;
import com.huanghuang.rsintegration.mods.ironsspellbooks.client.InkFluidRenderer;
import com.huanghuang.rsintegration.util.SharedText;
import com.refinedmods.refinedstorage.api.autocrafting.craftingmonitor.ICraftingMonitorElement;
import com.refinedmods.refinedstorage.api.network.grid.IGridTab;
import com.refinedmods.refinedstorage.api.render.IElementDrawers;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class RsMonitorViewAdapter {
    private RsMonitorViewAdapter() {}

    public static UUID id(IGridTab task) {
        return task instanceof RsiMonitorTask rsi ? rsi.craftId() : ((MonitorTaskAccessor) task).rsi$id();
    }

    public static MonitorTaskView task(IGridTab task, IElementDrawers drawers) {
        if (task instanceof RsiMonitorTask rsi) return rsi.execution().taskView();
        var nativeTask = (MonitorTaskAccessor) task;
        var item = nativeTask.rsi$requested().getItem();
        var fluid = nativeTask.rsi$requested().getFluid();
        boolean liquid = fluid != null && !fluid.isEmpty();
        var title = item != null && !item.isEmpty() ? item.getHoverName() : liquid ? fluid.getDisplayName() : Component.empty();
        int percent = Math.max(0, Math.min(100, nativeTask.rsi$completionPercentage()));
        var progress = Component.literal("\u00d7" + CompactQuantityFormat.format(nativeTask.rsi$quantity())
                + (liquid ? " mB" : "") + " \u00b7 " + percent + "%");
        return new MonitorTaskView(nativeTask.rsi$id(), title, progress, null, percent / 100f,
                (g, x, y) -> task.drawIcon(g, x, y, drawers.getItemDrawer(), drawers.getFluidDrawer()), task::drawTooltip);
    }

    private record NativeMaterial(ICraftingMonitorElement original, ICraftingMonitorElement base, ItemStack item, FluidStack fluid) {
        NativeMaterial(ICraftingMonitorElement original) {
            this(original, original instanceof MonitorErrorAccessor error ? error.rsi$base() : original);
        }
        private NativeMaterial(ICraftingMonitorElement original, ICraftingMonitorElement base) {
            this(original, base, base instanceof MonitorItemAccessor item ? item.rsi$stack() : ItemStack.EMPTY,
                    base instanceof MonitorFluidAccessor fluid ? fluid.rsi$stack() : FluidStack.EMPTY);
        }
    }

    public static MonitorMaterialCell cell(ICraftingMonitorElement element, IElementDrawers drawers) {
        if (element instanceof RsiMonitorElement material) return material.cell();
        var nativeMaterial = new NativeMaterial(element);
        var style = MonitorGridStyle.nativeElement(element);
        if (nativeMaterial.base() instanceof MonitorAmountsAccessor amount
                && (!nativeMaterial.item().isEmpty() || !nativeMaterial.fluid().isEmpty())) {
            var lines = new ArrayList<Component>();
            if (amount.rsi$missing() > 0) lines.add(SharedText.MISSING_MATERIAL.text(CompactQuantityFormat.format(amount.rsi$missing())));
            if (amount.rsi$processing() > 0) lines.add(MonitorMaterialCell.amount("processing", amount.rsi$processing()));
            if (amount.rsi$crafting() > 0) lines.add(MonitorMaterialCell.amount("crafting", amount.rsi$crafting()));
            if (amount.rsi$scheduled() > 0) lines.add(MonitorMaterialCell.amount("scheduled", amount.rsi$scheduled()));
            if (amount.rsi$stored() > 0) lines.add(MonitorMaterialCell.amount("available", amount.rsi$stored()));
            Component itemName = !nativeMaterial.item().isEmpty()
                    ? nativeMaterial.item().getHoverName()
                    : nativeMaterial.fluid().getDisplayName();
            return new MonitorMaterialCell.TextCell(style, itemName, (g, x, y) -> {
                if (!nativeMaterial.item().isEmpty()) InkFluidRenderer.render(g, nativeMaterial.item(), x, y);
                else drawers.getFluidDrawer().draw(g, x, y, nativeMaterial.fluid());
            }, lines, element.getTooltip());
        }
        return new MonitorMaterialCell() {
            @Override public MonitorCellStyle style() { return style; }
            @Override public List<Component> tooltip() { return element.getTooltip(); }
            @Override public void draw(GuiGraphics g, int x, int y, int width, int height) {
                element.draw(g, x, y, drawers);
            }
        };
    }

    public static List<MonitorStepEntry> steps(List<ICraftingMonitorElement> elements) {
        var entries = new ArrayList<MonitorStepEntry>();
        for (int index = 0; index < elements.size(); index++) {
            var original = elements.get(index);
            var material = new NativeMaterial(original);
            var item = material.item();
            var fluid = material.fluid();
            var tooltip = original.getTooltip();
            Component title = !item.isEmpty() ? item.getHoverName() : !fluid.isEmpty() ? fluid.getDisplayName()
                    : tooltip.isEmpty() ? Component.literal(original.getId().toString()) : tooltip.get(0);
            String resource = !item.isEmpty() ? String.valueOf(ForgeRegistries.ITEMS.getKey(item.getItem()))
                    : !fluid.isEmpty() ? String.valueOf(ForgeRegistries.FLUIDS.getKey(fluid.getFluid())) : original.getId().toString();
            boolean error = original instanceof MonitorErrorAccessor;
            Component state = Component.translatable("rsi.monitor.native_details");
            Component counts = Component.empty();
            int rank = error ? 0 : 3;
            boolean active = true;
            if (material.base() instanceof MonitorAmountsAccessor amount) {
                long running = Math.max(0L, amount.rsi$processing()) + Math.max(0L, amount.rsi$crafting());
                long pending = Math.max(0L, amount.rsi$scheduled());
                long missing = Math.max(0L, amount.rsi$missing());
                active = error || running > 0 || pending > 0 || missing > 0;
                rank = error || missing > 0 ? 0 : running > 0 ? 1 : active ? 3 : 4;
                state = Component.translatable(error || missing > 0 ? "rsi.monitor.native_blocked"
                        : running > 0 ? "rsi.monitor.native_running" : active ? "rsi.monitor.native_pending" : "rsi.monitor.native_stored");
                String unit = fluid.isEmpty() ? "" : " mB";
                counts = Component.translatable("rsi.monitor.native_counts", Math.max(0, amount.rsi$processing()) + unit,
                        Math.max(0, amount.rsi$crafting()) + unit, pending + unit);
                if (!active) counts = Component.translatable("rsi.monitor.native_stored_count", Math.max(0, amount.rsi$stored()) + unit);
            }
            entries.add(new MonitorStepEntry(resource + ":" + original.baseElementHashCode(), index,
                    item, fluid, title, state, counts, Component.empty(), List.copyOf(tooltip), title.getString() + " " + resource,
                    rank, active, -1));
        }
        return List.copyOf(entries);
    }
}
