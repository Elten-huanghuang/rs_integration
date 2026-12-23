package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeModel;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PlanSharedShortageTest extends BootstrapTest {
    private static PlanStep.TraceInput from(ItemStack stack, int producer) {
        return new PlanStep.TraceInput(stack, 1, DemandRole.CONSUMED, producer);
    }

    @Test
    void stockChangesReachEveryConsumerOfTheSameTraceBatchAndRecoverWithoutReindexing() {
        var ore = new ItemStack(Items.IRON_ORE);
        var iron = new ItemStack(Items.IRON_INGOT);
        var bucket = new ItemStack(Items.BUCKET);
        var target = new ItemStack(Items.CHEST);
        var smelt = new PlanStep(ResourceLocation.parse("test:smelt"), iron, 2, List.of(ore));
        var assemble = new PlanStep(ResourceLocation.parse("test:bucket"), bucket, 1, List.of(iron))
                .withTraceInputs(List.of(from(iron, 0)));
        var finish = new PlanStep(ResourceLocation.parse("test:target"), target, 1, List.of(iron, bucket))
                .withTraceInputs(List.of(from(iron, 0), from(bucket, 1)));
        var key = IngredientKey.of(ore);
        var stock = new HashMap<IngredientKey, PlanResponse.Availability>();
        stock.put(key, new PlanResponse.Availability(2, 0));
        var plan = new PlanResponse(false, "target", target, List.of(smelt, assemble, finish), stock,
                List.of("iron_ore"), finish.recipeId().toString());
        var root = PlanTreeModel.from(plan).root;
        var producer = root.children.get(0);
        var input = producer.children.get(0);
        var consumer = root.children.get(1);
        var ref = consumer.children.get(0);
        assertTrue(ref.referenceOnly);
        producer.expanded = false;
        var model = new PlanMaterialTableModel(n -> "");
        model.update(plan, root);
        Object index = model.cachedIndexIdentity();
        var affected = Set.of(root, producer, consumer, input, ref);
        assertEquals(affected, PlanMaterialTableModel.collectMissingChain(root));
        assertEquals(3, model.craft().size());
        assertTrue(model.craft().stream().allMatch(PlanMaterialTableModel.Cell::missingChild));

        for (int available : new int[]{2, 1, 2}) {
            stock.put(key, new PlanResponse.Availability(2, available));
            input.available = available;
            input.missingCount = 2 - available;
            model.updateInventory(plan, root, Set.of(key));
            assertSame(index, model.cachedIndexIdentity());
            assertEquals(available < 2 ? affected : Set.of(), PlanMaterialTableModel.collectMissingChain(root));
            var cold = new PlanMaterialTableModel(n -> "");
            cold.update(plan, root);
            assertEquals(cold.craft(), model.craft());
        }
    }

    private static PlanTreeNode node(PlanStep step, Integer id, int depth) {
        return new PlanTreeNode(IngredientKey.of(step.output()), step.output(), 1, depth, step, id);
    }

    @Test
    void graphLinksFollowMergedIdsTransitivelyEvenWhenReferencesComeFirst() {
        var target = new ItemStack(Items.CHEST);
        var finish = new PlanStep(ResourceLocation.parse("test:target"), target, 1, List.of());
        var item = new ItemStack(Items.IRON_INGOT);
        var smelt = new PlanStep(ResourceLocation.parse("test:smelt"), item, 1, List.of());
        var root = node(finish, 0, 0);
        var supplier = node(smelt, 1, 1);
        supplier.producerNodeIds.add(12);
        supplier.prerequisiteBlocked = true;
        var relay = node(smelt, 2, 1);
        var ref = node(smelt, 12, 2);
        ref.referenceOnly = true;
        relay.children.add(ref);
        var end = node(smelt, 2, 1);
        end.referenceOnly = true;
        var unrelated = node(smelt, 3, 1);
        var unrelatedRef = node(smelt, 3, 1);
        unrelatedRef.referenceOnly = true;
        root.children.addAll(List.of(end, relay, unrelated, unrelatedRef, supplier));
        assertEquals(Set.of(root, end, relay, ref, supplier), PlanMaterialTableModel.collectMissingChain(root));
        supplier.prerequisiteBlocked = false;
        assertTrue(PlanMaterialTableModel.collectMissingChain(root).isEmpty());
    }

    @Test
    void equalButIndependentTraceStepsNeverLinkAndGraphChoicesRemainAvailable() {
        var item = new ItemStack(Items.IRON_INGOT);
        var id = ResourceLocation.parse("test:smelt");
        var step = new PlanStep(id, item, 1, List.of());
        var sameRecipe = new PlanStep(id, item, 1, List.of());
        assertEquals(step, sameRecipe);
        var root = node(step, null, 0);
        var other = node(sameRecipe, null, 1);
        var ref = node(sameRecipe, null, 1);
        ref.referenceOnly = true;
        var raw = new ItemStack(Items.IRON_ORE);
        var leaf = new PlanTreeNode(IngredientKey.of(raw), raw, 1, 1, null);
        leaf.missingCount = 1;
        root.children.addAll(List.of(leaf, other, ref));
        assertEquals(Set.of(root, leaf), PlanMaterialTableModel.collectMissingChain(root));
        root.recipeOptions = List.of(new PlanGraphView.RecipeOption(id, "generic"),
                new PlanGraphView.RecipeOption(ResourceLocation.parse("test:other"), "generic"));
        var model = new PlanMaterialTableModel(n -> "");
        var plan = new PlanResponse(false, "target", item, List.of(step),
                Map.of(leaf.key, new PlanResponse.Availability(1, 0)), List.of("iron_ore"), id.toString());
        model.update(plan, root);
        assertTrue(model.craft().get(0).hasAlt());
        assertTrue(model.missing().get(0).hasUpstreamAlt());
        assertSame(root, model.alternatives(leaf.key).get(0).node());
    }
}
