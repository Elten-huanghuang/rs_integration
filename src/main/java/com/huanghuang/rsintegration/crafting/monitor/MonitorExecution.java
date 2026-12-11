package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import com.huanghuang.rsintegration.crafting.fluid.client.FluidTokenRenderer;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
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
                (g, x, y) -> { if (!target.isEmpty()) FluidTokenRenderer.render(g, target, x, y); },
                (font, g, x, y) -> g.renderComponentTooltip(font, tooltip(), x, y), null);
    }

    public List<Component> tooltip() {
        ChatFormatting statusColor = switch (diagnostics.kind()) {
            case ATTENTION -> ChatFormatting.RED;
            case QUEUED, DEPENDENCIES -> ChatFormatting.GOLD;
            case SUCCEEDED -> ChatFormatting.GREEN;
            case CANCELLED -> ChatFormatting.GRAY;
            default -> ChatFormatting.AQUA;
        };
        Component amount = snapshot.outputProgress().known()
                ? Component.translatable("rsi.monitor.produced", snapshot.outputProgress().completed(), snapshot.outputProgress().total())
                : Component.translatable("rsi.monitor.nodes", snapshot.completedNodes(), snapshot.totalNodes());
        var lines = new ArrayList<Component>(6);
        lines.add(title().copy().withStyle(statusColor));
        lines.add(Component.translatable("rsi.monitor.source").withStyle(ChatFormatting.GRAY));
        lines.add(amount.copy().withStyle(ChatFormatting.WHITE));
        Component cat = diagnostics.category();
        Component lbl = diagnostics.label();
        lines.add(Component.translatable("rsi.monitor.diagnosis.title", cat).withStyle(statusColor));
        if (!lbl.getString().equals(cat.getString())) {
            lines.add(lbl.copy().withStyle(ChatFormatting.GRAY));
        }
        lines.add(MonitorDiagnostics.timingLabel(snapshot).copy().withStyle(ChatFormatting.GRAY));
        return List.copyOf(lines);
    }
}
