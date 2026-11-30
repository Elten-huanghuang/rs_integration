package com.huanghuang.rsintegration.crafting.progress;

import com.huanghuang.rsintegration.crafting.plan.PlanRenderEngine;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Shared selection and labels for compact craft-progress views. */
final class CraftProgressPresentation {

    private CraftProgressPresentation() {}

    static Selection currentNodes(CraftProgressSnapshot snapshot, int limit) {
        int bestRank = Integer.MAX_VALUE;
        for (CraftProgressSnapshot.NodeProgress node : snapshot.nodes()) {
            bestRank = Math.min(bestRank, rank(node));
        }
        if (bestRank == Integer.MAX_VALUE) return new Selection(List.of(), 0);

        List<CraftProgressSnapshot.NodeProgress> matching = new ArrayList<>();
        for (CraftProgressSnapshot.NodeProgress node : snapshot.nodes()) {
            if (rank(node) == bestRank) matching.add(node);
        }
        int shown = Math.min(Math.max(0, limit), matching.size());
        return new Selection(List.copyOf(matching.subList(0, shown)), matching.size() - shown);
    }

    private static int rank(CraftProgressSnapshot.NodeProgress node) {
        if (node.state() == CraftProgressSnapshot.NodeState.RUNNING) {
            return node.draining() ? 1 : 0;
        }
        if (node.state() == CraftProgressSnapshot.NodeState.FAILED) return 2;
        if (node.state() == CraftProgressSnapshot.NodeState.READY) return 3;
        if (node.state() == CraftProgressSnapshot.NodeState.BLOCKED) {
            return node.reason() == CraftProgressSnapshot.Reason.NONE ? 5 : 4;
        }
        return Integer.MAX_VALUE;
    }

    static Component outputName(CraftProgressSnapshot.NodeProgress node) {
        ItemStack output = node.displayOutput();
        ResourceLocation recipe = ResourceLocation.tryParse(node.recipeId());
        if (recipe != null && PlanRenderEngine.isDynamicBrewingRecipe(recipe)) {
            Component product = output.isEmpty()
                    ? Component.literal(recipe.getPath().substring("vanilla_brewing/".length()))
                    : output.getHoverName();
            return Component.translatable("rsi.plan.dynamic_brewing_recipe", product);
        }
        if (!output.isEmpty()) return output.getHoverName();
        return recipe == null
                ? Component.translatable("rsi.progress.step.unknown")
                : SharedText.RECIPE.text(
                PlanRenderEngine.formatRecipeName(recipe, output));
    }

    static Component state(CraftProgressSnapshot.NodeProgress node) {
        String state = node.draining() ? "draining"
                : node.state().name().toLowerCase(Locale.ROOT);
        if (node.totalOperations() > 1) {
            return Component.translatable("rsi.progress.step.state_operations",
                    Component.translatable("rsi.progress.step.state." + state),
                    node.completedOperations(), node.totalOperations());
        }
        return Component.translatable("rsi.progress.step.state." + state);
    }

    static Component machine(CraftProgressSnapshot.NodeProgress node) {
        Component type = node.modTypeId().isEmpty()
                ? Component.translatable("rsi.progress.step.machine_unknown")
                : Component.literal(PlanRenderEngine.formatModTypeLabel(node.modTypeId()));
        if (node.machineLabel().isBlank()) return type;
        return SharedText.DETAIL_PAIR.text(type, SharedText.machineLocation(node.machineLabel()));
    }

    static Component machineWithReason(CraftProgressSnapshot.NodeProgress node) {
        Component machine = machine(node);
        if (node.reason() == CraftProgressSnapshot.Reason.NONE) return machine;
        return SharedText.DETAIL_PAIR.text(machine,
                Component.translatable(node.reason().translationKey()));
    }

    record Selection(List<CraftProgressSnapshot.NodeProgress> nodes, int remaining) {}
}
