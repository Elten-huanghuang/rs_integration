package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.plan.client.RecipeCandidatePickerModel.Bounds;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.NonNullList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RecipeCandidateComparisonTest extends BootstrapTest {
    private static final ResourceLocation CURRENT = new ResourceLocation("test", "selected");
    private static final ResourceLocation OTHER = new ResourceLocation("test", "alternative");

    @Test
    void compactAndWideToolsStayInsideScaledViewportAndLeaveRoomForTyping() {
        for (int width : new int[]{124, 136, 140, 168, 212, 213, 224, 240, 280}) {
            for (int height : new int[]{47, 65, 66, 100, 219, 420}) {
                for (boolean stock : List.of(true, false)) {
                    var bounds = new Bounds(37, 19, width, height, 30, 1);
                    var tools = RecipeCandidateLayout.embedded(bounds, stock, 2);
                    assertTrue(tools.clearButton().x() - tools.search().x() >= 25);
                    assertEquals(stock, !tools.stock().isEmpty());
                    assertTrue(tools.cardsTop() < bounds.y() + height - 15);
                    int previousEnd = bounds.x();
                    for (var rect : List.of(tools.search(), tools.single(), tools.batch(), tools.stock())) {
                        if (rect.isEmpty()) continue;
                        assertTrue(rect.x() >= previousEnd);
                        assertTrue(rect.right() <= bounds.x() + width);
                        assertTrue(rect.y() >= bounds.y() && rect.bottom() <= tools.cardsTop());
                        previousEnd = rect.right();
                    }
                }
            }
        }
        for (int width : new int[]{124, 239, 240, 270, 360}) {
            var card = RecipeCandidateLayout.card(new Bounds(37, 19, width, 300, 30, 1), 4, 110);
            assertEquals(37 + 5, card.x());
            assertEquals(37 + width - 9, card.right());
        }
    }

    @Test
    void sharedOutputCountsAllProducerEdgesOnceWithoutChargingStockOrRepeatingCatalysts() {
        var material = new ItemStack(Items.IRON_INGOT);
        var key = IngredientKey.of(material);
        var root = new PlanTreeNode(key, material, 1, 0, null);
        var step = new PlanStep(CURRENT, material.copyWithCount(4), 4,
                List.of(new ItemStack(Items.IRON_NUGGET, 3), new ItemStack(Items.COAL)),
                List.of(OTHER), null, 1, true, 0, 0, List.of(),
                List.of(DemandRole.CONSUMED, DemandRole.CATALYST));
        var producer = new PlanTreeNode(key, material, 4, 1, step, 7);
        var reference = new PlanTreeNode(key, material, 12, 1, step, 7);
        reference.referenceOnly = true;
        root.children.addAll(List.of(producer, reference, new PlanTreeNode(key, material, 9, 1, null)));
        long demand = RecipeCandidateBatch.demand(root, producer);
        assertEquals(16, demand);
        var actual = RecipeCandidateBatch.current(producer, demand);
        assertFalse(actual.estimate());
        assertEquals(4, actual.batches());
        assertEquals(16, actual.output());
        assertEquals(0, actual.surplus());
        assertEquals(12, actual.inputs().get(0).quantity());
        assertEquals(1, actual.inputs().get(1).quantity());
        assertEquals(DemandRole.CATALYST, actual.inputs().get(1).role());

        var output = material.copyWithCount(9);
        var recipe = new ShapelessRecipe(OTHER, "", CraftingBookCategory.MISC, output,
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.IRON_BLOCK)));
        var estimate = RecipeCandidateBatch.estimate(producer, demand, recipe, output);
        assertNotNull(estimate);
        assertTrue(estimate.estimate());
        assertEquals(2, estimate.batches());
        assertEquals(18, estimate.output());
        assertEquals(2, estimate.surplus());
        assertEquals(2, estimate.inputs().get(0).quantity());
    }

    @Test
    void rootSwitchKeepsRepeatCountAndUnrelatedOutputCannotProduceAnEstimate() {
        var material = new ItemStack(Items.STICK, 4);
        var step = new PlanStep(CURRENT, material, 7, List.of());
        var root = new PlanTreeNode(IngredientKey.of(material), material, 28, 0, step);
        var output = material.copyWithCount(2);
        var recipe = new ShapelessRecipe(OTHER, "", CraftingBookCategory.MISC, output,
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.OAK_PLANKS), Ingredient.of(Items.OAK_PLANKS)));
        var estimate = RecipeCandidateBatch.estimate(root, root.amount, recipe, output);
        assertNotNull(estimate);
        assertEquals(7, estimate.batches());
        assertEquals(14, estimate.output());
        assertEquals(0, estimate.surplus());
        assertEquals(1, estimate.inputs().size());
        assertEquals(14, estimate.inputs().get(0).quantity());
        assertNull(RecipeCandidateBatch.estimate(root, root.amount, recipe, new ItemStack(Items.PAPER)));
    }
}
