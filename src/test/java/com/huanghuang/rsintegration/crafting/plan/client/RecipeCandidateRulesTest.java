package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeCandidateRulesTest extends BootstrapTest {

    @Test
    void nativeLeafNeverBecomesAnOrdinaryRecipeChoiceOrJeiRecipe() {
        ItemStack stack = new ItemStack(Items.IRON_INGOT);
        var step = new PlanStep(PatternLeaf.NODE_KIND, stack, 1, List.of());
        var node = new PlanTreeNode(IngredientKey.of(stack), stack, 1, 1, step);
        assertTrue(RecipeCandidateRules.isPatternLeaf(node));
        assertTrue(RecipeCandidateRules.optionsFor(node).isEmpty());
        assertFalse(RecipeCandidateRules.canSelect(node, PatternLeaf.NODE_KIND));
        assertFalse(RecipeCandidateRules.canSelect(node, null));
        assertFalse(RecipeCandidateRules.canChooseStockOnly(node, 0));
        assertFalse(RecipeCandidateRules.canExclude(node, 0));
        assertFalse(PlanRecipeLookup.open(node, false));
        assertFalse(ClientRecipeExclusions.isStableRecipeId(PatternLeaf.NODE_KIND));
        var ordinary = new ResourceLocation("minecraft", "iron_ingot_from_smelting_iron_ore");
        var ordinaryNode = new PlanTreeNode(IngredientKey.of(stack), stack, 1, 1,
                new PlanStep(ordinary, stack, 1, List.of()));
        assertTrue(RecipeCandidateRules.canSelect(ordinaryNode, ordinary));
    }

    @Test
    void rootNodeCanNeverBeExcluded() {
        assertFalse(RecipeCandidateRules.canExclude(0, 2));
        assertFalse(RecipeCandidateRules.canExclude(0, 9));
    }

    @Test
    void intermediateNodeCanBeDisabledWithZeroOrMultipleCandidates() {
        assertTrue(RecipeCandidateRules.canExclude(1, 0));
        assertTrue(RecipeCandidateRules.canExclude(1, 1));
        assertTrue(RecipeCandidateRules.canExclude(1, 2));
    }

    @Test
    void stockOnlyDisableSupportsEveryNonRootCandidateCount() {
        assertFalse(RecipeCandidateRules.canChooseStockOnly(0, 2));
        assertFalse(RecipeCandidateRules.canChooseStockOnly(0, 0));
        assertTrue(RecipeCandidateRules.canChooseStockOnly(1, 1));
        assertTrue(RecipeCandidateRules.canChooseStockOnly(1, 0));
        assertTrue(RecipeCandidateRules.canChooseStockOnly(1, 2));
    }

    @Test
    void forgetBelongsToNodeTabOnly() {
        assertTrue(RecipeCandidateRules.showsForget(false));
        assertFalse(RecipeCandidateRules.showsForget(true));
    }

    @Test
    void bookmarkAllBelongsToDiagnosticsOnly() {
        assertFalse(RecipeCandidateRules.showsBookmarkAll(false));
        assertTrue(RecipeCandidateRules.showsBookmarkAll(true));
    }

    @Test
    void jeiIdentityHashBookmarkIdsAreNeverStableRecipePreferences() {
        assertFalse(ClientRecipeExclusions.isStableRecipeId(
                new ResourceLocation("minecraft", "rsi_bookmark/crafting/123")));
        assertTrue(ClientRecipeExclusions.isStableRecipeId(
                new ResourceLocation("minecraft", "crystal_matrix_ingot")));
    }
}
