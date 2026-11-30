package com.huanghuang.rsintegration.mods.rs.monitor;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.progress.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.monitor.MonitorCellStyle;
import com.huanghuang.rsintegration.crafting.monitor.MonitorMaterialCell;
import com.huanghuang.rsintegration.crafting.monitor.MonitorVisualStyle;
import com.refinedmods.refinedstorage.api.autocrafting.craftingmonitor.ICraftingMonitorElement;
import com.refinedmods.refinedstorage.api.render.IElementDrawers;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import java.util.List;

/** 一种具体材料占一格；数量来自任务账本，不用加工次数代替材料数量。 */
public final class RsiMonitorElement implements ICraftingMonitorElement {
    private static final ResourceLocation ID = new ResourceLocation(RSIntegrationMod.MOD_ID, "monitor_material");
    private final CraftMaterialView.Row row;
    private final MonitorMaterialCell cell;

    private RsiMonitorElement(CraftMaterialView.Row row, boolean complete) {
        this.row = row;
        cell = MonitorMaterialCell.from(row, complete);
    }

    public MonitorCellStyle style() { return MonitorMaterialCell.style(row); }
    public MonitorMaterialCell cell() { return cell; }

    public static List<ICraftingMonitorElement> elements(CraftMaterialView view) {
        return view.rows().stream().<ICraftingMonitorElement>map(row -> new RsiMonitorElement(row, view.complete())).toList();
    }

    @Override public void draw(GuiGraphics graphics, int x, int y, IElementDrawers drawers) {
        MonitorVisualStyle.cell(graphics, x, y, 73, 29, cell.color(), false);
        cell.draw(graphics, x, y, 73, 29);
    }
    @Override public ResourceLocation getBaseId() { return ID; }
    @Override public ResourceLocation getId() { return ID; }
    @Override public List<Component> getTooltip() { return cell.tooltip(); }
    @Override public boolean merge(ICraftingMonitorElement other) { return false; }
    @Override public int baseElementHashCode() { return row.material().hashCode(); }
    @Override public int elementHashCode() { return row.hashCode(); }
    @Override public void write(FriendlyByteBuf buf) {
        throw new UnsupportedOperationException("RSI monitor elements use material packets");
    }
}
