package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeLayout;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeModel;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlanNodeSelectionTest extends BootstrapTest {
    @Test
    void revealHighlightAndCollapseFollowOnlyTheSelectedOccurrence() {
        var root = node(Items.CRAFTING_TABLE, null);
        var first = node(Items.OAK_PLANKS, null);
        var second = node(Items.OAK_PLANKS, null);
        var log = node(Items.OAK_LOG, null);
        first.children.add(node(Items.OAK_LOG, null));
        second.children.add(log);
        root.children.addAll(List.of(first, second));
        var navigation = new PlanTreeNavigation(root, new PlanTreeLayout());

        navigation.setAllExpanded(false);
        assertTrue(root.expanded);
        assertEquals(Set.of(root, second, log), navigation.highlight(second));
        navigation.reveal(log);
        assertTrue(second.expanded);
        assertFalse(first.expanded);
        assertFalse(navigation.allExpanded());
        assertTrue(navigation.highlight(null).isEmpty());

        navigation.toggleNode(first);
        assertTrue(navigation.allExpanded());
        navigation.toggleNode(second);
        assertTrue(first.expanded);
        assertFalse(second.expanded);

        var folds = new HashSet<PlanTreeModel.CollapseKey>();
        PlanTreeModel.collectCollapsedNodes(root, folds);
        navigation.setAllExpanded(true);
        PlanTreeModel.applyCollapsedNodes(root, folds);
        assertTrue(first.expanded);
        assertFalse(second.expanded);
    }

    @Test
    void changingVariantFollowsTheIngredientRatherThanAnUnrelatedSameItem() {
        PlanTreeNode before = node(Items.CRAFTING_TABLE, null);
        PlanTreeNode oak = node(Items.OAK_PLANKS, "table#planks");
        before.children.add(oak);
        PlanNodeSelection selection = PlanNodeSelection.capture(before, oak)
                .withMaterial(IngredientKey.of(new ItemStack(Items.BIRCH_PLANKS)));

        PlanTreeNode after = node(Items.CRAFTING_TABLE, null);
        PlanTreeNode unrelated = node(Items.BIRCH_PLANKS, "chest#planks");
        PlanTreeNode birch = node(Items.BIRCH_PLANKS, "table#planks");
        after.children.add(unrelated);
        after.children.add(birch);
        assertSame(birch, selection.resolve(after));
    }

    @Test
    void automaticMaterialChoiceStillFollowsTheOriginalRequirement() {
        PlanTreeNode before = node(Items.CRAFTING_TABLE, null);
        PlanTreeNode oak = node(Items.OAK_PLANKS, "table#planks");
        before.children.add(oak);
        PlanNodeSelection selection = PlanNodeSelection.capture(before, oak);
        PlanTreeNode after = node(Items.CRAFTING_TABLE, null);
        PlanTreeNode birch = node(Items.BIRCH_PLANKS, "table#planks");
        after.children.add(birch);
        assertSame(birch, selection.resolve(after));
    }

    @Test
    void repeatedSameKeyNodesKeepTheirOccurrenceAfterRebuild() {
        PlanTreeNode before = node(Items.CRAFTING_TABLE, null);
        before.children.add(node(Items.OAK_PLANKS, null));
        before.children.add(node(Items.OAK_PLANKS, null));
        PlanNodeSelection selection = PlanNodeSelection.capture(before, before.children.get(1));
        PlanTreeNode after = node(Items.CRAFTING_TABLE, null);
        after.children.add(node(Items.OAK_PLANKS, null));
        after.children.add(node(Items.OAK_PLANKS, null));
        assertSame(after.children.get(1), selection.resolve(after));
    }

    @Test
    void removedRequirementFallsBackToTargetInsteadOfAnotherRecipesMaterial() {
        PlanTreeNode before = node(Items.CRAFTING_TABLE, null);
        PlanTreeNode oak = node(Items.OAK_PLANKS, "table#planks");
        before.children.add(oak);
        PlanNodeSelection selection = PlanNodeSelection.capture(before, oak);
        PlanTreeNode after = node(Items.CRAFTING_TABLE, null);
        after.children.add(node(Items.OAK_PLANKS, "other#planks"));
        assertSame(after, selection.resolve(after));
    }

    @Test
    void producerSelectionPrefersActiveProducerStepOverStockLeafOrReferenceCopy() {
        ItemStack ingot = new ItemStack(Items.IRON_INGOT);
        PlanStep oldStep = new PlanStep(new ResourceLocation("test", "old_route"), ingot, 1, List.of());
        PlanStep newStep = new PlanStep(new ResourceLocation("test", "new_route"), ingot, 1, List.of());

        PlanTreeNode before = node(Items.CRAFTING_TABLE, null);
        PlanTreeNode producerBefore = new PlanTreeNode(IngredientKey.of(ingot), ingot, 1, 1, oldStep);
        before.children.add(producerBefore);
        PlanNodeSelection selection = PlanNodeSelection.capture(before, producerBefore);

        PlanTreeNode after = node(Items.CRAFTING_TABLE, null);
        PlanTreeNode stockLeaf = node(Items.IRON_INGOT, null);
        PlanTreeNode referenceCopy = new PlanTreeNode(IngredientKey.of(ingot), ingot, 1, 1, newStep);
        referenceCopy.referenceOnly = true;
        PlanTreeNode producerAfter = new PlanTreeNode(IngredientKey.of(ingot), ingot, 1, 1, newStep);
        after.children.add(stockLeaf);
        after.children.add(referenceCopy);
        after.children.add(producerAfter);

        assertSame(producerAfter, selection.resolve(after, true));
    }

    private static PlanTreeNode node(Item item, String materialKey) {
        ItemStack stack = new ItemStack(item);
        PlanTreeNode node = new PlanTreeNode(IngredientKey.of(stack), stack, 1, 1, null);
        node.materialLockKey = materialKey;
        return node;
    }
}
