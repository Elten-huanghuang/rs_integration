package com.huanghuang.rsintegration.crafting.plan;

import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionTargetIds;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class PreviewInventoryTestFixtures {
    public static final StorageReference REFERENCE = new StorageReference(new StorageBackendId("test"), "preview");

    private PreviewInventoryTestFixtures() {}

    public static PlanGraphView.EdgeView initial(ItemStack stack, long count) {
        return new PlanGraphView.EdgeView(0, 0, PlanGraphView.SourceView.fromInitial(), stack, count);
    }

    public static PlanResponse plan(List<PlanGraphView.EdgeView> edges, List<PlanGraphView.UnresolvedView> unresolved,
                             Map<IngredientKey, Long> stock) {
        Map<IngredientKey, PlanResponse.Availability> rows = new LinkedHashMap<>();
        for (var edge : edges) {
            IngredientKey key = IngredientKey.of(edge.material());
            rows.put(key, new PlanResponse.Availability(edge.quantity(), stock.getOrDefault(key, 0L), 0));
        }
        for (var missing : unresolved) {
            IngredientKey key = IngredientKey.of(missing.display());
            rows.put(key, new PlanResponse.Availability(missing.quantity(), stock.getOrDefault(key, 0L), missing.quantity()));
        }
        var graph = new PlanGraphView(1, List.of(), edges, List.of(), unresolved, List.of());
        return new PlanResponse(unresolved.isEmpty(), "target", new ItemStack(Items.DIAMOND), List.of(), rows,
                List.of(), "test:preview", null, "minecraft:overworld", 0, 0, 0, List.of(), 1,
                null, null, null, 0L, false, false, false, null, Set.of(), Map.of(), null,
                graph, false, List.of(), Map.of(), REFERENCE, List.of());
    }

    public static PlanResponse questWithEnoughVariants() {
        var display = new ItemStack(Items.OAK_PLANKS);
        var variant = new ItemStack(Items.BIRCH_PLANKS);
        var root = new PlanGraphView.RootView(display, 2, 0, List.of(
                new PlanGraphView.RootEdgeView(PlanGraphView.SourceView.fromInitial(), display, 1),
                new PlanGraphView.RootEdgeView(PlanGraphView.SourceView.fromInitial(), variant, 1)));
        var graph = new PlanGraphView(1, List.of(), List.of(), List.of(root), List.of(), List.of());
        var material = IngredientKey.of(display);
        return new PlanResponse(true, "quest", display, List.of(),
                Map.of(material, new PlanResponse.Availability(2, 2)), List.of(),
                QuestSubmissionTargetIds.of(0x1234L).toString(), "ftb_quest_submission", null,
                0, 0, 0, List.of(), 1, null, null, null, 0L, false, false, false,
                null, Set.of(), Map.of(), null, graph);
    }
}
