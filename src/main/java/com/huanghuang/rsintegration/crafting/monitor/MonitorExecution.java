package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.crafting.graph.MaterialKey;
import com.huanghuang.rsintegration.crafting.progress.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import com.huanghuang.rsintegration.mods.ironsspellbooks.client.InkFluidRenderer;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.List;

public record MonitorExecution(ItemStack target, CraftProgressSnapshot snapshot, CraftMaterialView materials,
                               MonitorDiagnostics diagnostics) {
    public MonitorExecution(ItemStack target, CraftProgressSnapshot snapshot, CraftMaterialView materials) {
        this(target.copy(), snapshot, materials, MonitorDiagnostics.from(snapshot));
    }

    public Component title() {
        return target.isEmpty() ? Component.translatable("rsi.progress.target_unknown") : target.getHoverName();
    }

    public int materialIndex(ItemStack output) {
        if (output.isEmpty()) return -1;
        var key = MaterialKey.of(output);
        for (int i = 0; i < materials.rows().size(); i++) {
            if (key.equals(materials.rows().get(i).material())) return i;
        }
        return -1;
    }

    public MonitorTaskView taskView() {
        var output = snapshot.outputProgress();
        Component progress = output.known() ? Component.translatable("rsi.monitor.task_output",
                CompactQuantityFormat.format(output.completed()), CompactQuantityFormat.format(output.total()))
                : SharedText.CRAFT_STEPS.text(CompactQuantityFormat.format(snapshot.completedNodes()),
                        CompactQuantityFormat.format(snapshot.totalNodes()));
        float fraction = output.known() ? (float) ((double) output.completed() / output.total())
                : snapshot.totalNodes() > 0 ? (float) snapshot.completedNodes() / snapshot.totalNodes() : -1f;
        return new MonitorTaskView(snapshot.craftId(), title(), progress, diagnostics.kind(), fraction,
                (g, x, y) -> { if (!target.isEmpty()) InkFluidRenderer.render(g, target, x, y); },
                (font, g, x, y) -> g.renderComponentTooltip(font, tooltip(), x, y));
    }

    public List<Component> tooltip() {
        Component amount = snapshot.outputProgress().known()
                ? Component.translatable("rsi.monitor.produced", snapshot.outputProgress().completed(), snapshot.outputProgress().total())
                : Component.translatable("rsi.monitor.nodes", snapshot.completedNodes(), snapshot.totalNodes());
        return List.of(title(), Component.translatable("rsi.monitor.source"), amount,
                diagnostics.category(), diagnostics.label(), MonitorDiagnostics.timingLabel(snapshot));
    }
}
