package com.huanghuang.rsintegration.mods.thaumcraft;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ModIds;
import dev.tc4port.thaumcraft.api.aspect.AspectId;
import dev.tc4port.thaumcraft.api.research.ResearchKey;
import dev.tc4port.thaumcraft.api.research.ResearchRequirement;
import dev.tc4port.thaumcraft.recipe.CrucibleRecipe;
import dev.tc4port.thaumcraft.recipe.InfusionRecipe;
import dev.tc4port.thaumcraft.recipe.ShapelessArcaneRecipe;
import dev.tc4port.thaumcraft.recipe.WandAssemblyRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for Thaumcraft 4R recipe filtering, retained/self-returning catalysts,
 * Vis centivis & Essentia math, research helpers, and Infusion pedestal geometry bounds.
 */
class TcCraftingLogicTest extends BootstrapTest {
    private static final AspectId AER = AspectId.of(new ResourceLocation("thaumcraft", "aer"));
    private static final AspectId IGNIS = AspectId.of(new ResourceLocation("thaumcraft", "ignis"));
    private static final AspectId ORDO = AspectId.of(new ResourceLocation("thaumcraft", "ordo"));
    private static final AspectId PRAECANTATIO = AspectId.of(new ResourceLocation("thaumcraft", "praecantatio"));

    @Test
    void filtersOutWandAssemblyAndDynamicInfusionsWhileAcceptingStaticInfusions() {
        WandAssemblyRecipe wandRecipe = new WandAssemblyRecipe(false);
        WandAssemblyRecipe sceptreRecipe = new WandAssemblyRecipe(true);
        assertFalse(TcRecipeHandler.isSupportedRecipe(wandRecipe));
        assertFalse(TcRecipeHandler.isSupportedRecipe(sceptreRecipe));
        assertFalse(TcRecipeHandler.INSTANCE.canHandle(wandRecipe));
        assertNull(TcRecipeHandler.machineTypeId(wandRecipe));

        InfusionRecipe staticInfusion = new InfusionRecipe(
                ResearchRequirement.none(),
                Ingredient.of(Items.IRON_INGOT),
                List.of(Ingredient.of(Items.GOLD_INGOT), Ingredient.of(Items.REDSTONE)),
                new ItemStack(Items.DIAMOND),
                Map.of(),
                3,
                Map.of(PRAECANTATIO, 16, IGNIS, 8));
        // TC4R marks ALL InfusionRecipe instances as special; handler MUST key off !result().isEmpty().
        assertTrue(staticInfusion.isSpecial());
        assertTrue(TcRecipeHandler.isSupportedRecipe(staticInfusion));
        assertTrue(TcRecipeHandler.INSTANCE.canHandle(staticInfusion));
        assertEquals(ModIds.THAUMCRAFT_INFUSION, TcRecipeHandler.machineTypeId(staticInfusion));
        assertEquals(Items.DIAMOND, TcRecipeHandler.INSTANCE.getResultItem(staticInfusion, RegistryAccess.EMPTY).getItem());

        InfusionRecipe dynamicTransform = new InfusionRecipe(
                ResearchRequirement.none(),
                Ingredient.of(Items.BOW),
                List.of(Ingredient.of(Items.NETHER_STAR)),
                new ResourceLocation("thaumicbases", "revolver_upgrade"),
                4,
                Map.of(ORDO, 12));
        assertTrue(dynamicTransform.result().isEmpty());
        assertFalse(TcRecipeHandler.isSupportedRecipe(dynamicTransform));
        assertFalse(TcRecipeHandler.INSTANCE.canHandle(dynamicTransform));

        InfusionRecipe dynamicInputPatch = new InfusionRecipe(
                ResearchRequirement.none(),
                Ingredient.of(Items.DIAMOND_CHESTPLATE),
                List.of(Ingredient.of(Items.AMETHYST_SHARD), Ingredient.of(Items.GOLD_INGOT)),
                ItemStack.EMPTY,
                Map.of("runic_hardening_increment", 1),
                2,
                Map.of(PRAECANTATIO, 8));
        assertTrue(dynamicInputPatch.result().isEmpty());
        assertFalse(TcRecipeHandler.isSupportedRecipe(dynamicInputPatch));
        assertFalse(TcRecipeHandler.INSTANCE.canHandle(dynamicInputPatch));
    }

    @Test
    void bindingCompatibilityMatchesEachMachineFamilyIncludingCrucibleAndThaumatorium() {
        ShapelessArcaneRecipe arcane = new ShapelessArcaneRecipe(
                ResearchRequirement.none(),
                List.of(Ingredient.of(Items.GOLD_NUGGET)),
                new ItemStack(Items.GOLD_INGOT),
                Map.of(ORDO, 5),
                List.of());
        CrucibleRecipe crucible = new CrucibleRecipe(
                ResearchRequirement.none(),
                Ingredient.of(Items.IRON_INGOT),
                new ItemStack(Items.GOLD_INGOT),
                Map.of(PRAECANTATIO, 4));
        InfusionRecipe infusion = new InfusionRecipe(
                ResearchRequirement.none(),
                Ingredient.of(Items.IRON_INGOT),
                List.of(Ingredient.of(Items.REDSTONE)),
                new ItemStack(Items.DIAMOND),
                Map.of(),
                2,
                Map.of(IGNIS, 8));

        assertTrue(TcRecipeHandler.isCompatibleBindingKey(arcane, "thaumcraft_arcane||block.thaumcraft.arcane_worktable"));
        assertFalse(TcRecipeHandler.isCompatibleBindingKey(arcane, "thaumcraft_crucible||block.thaumcraft.crucible"));

        assertTrue(TcRecipeHandler.isCompatibleBindingKey(crucible, "thaumcraft_crucible||block.thaumcraft.crucible"));
        assertTrue(TcRecipeHandler.isCompatibleBindingKey(crucible, "thaumcraft_crucible||block.thaumcraft.thaumatorium"));
        assertFalse(TcRecipeHandler.isCompatibleBindingKey(crucible, "thaumcraft_infusion||block.thaumcraft.runic_matrix"));

        assertTrue(TcRecipeHandler.isCompatibleBindingKey(infusion, "thaumcraft_infusion||block.thaumcraft.runic_matrix"));
        assertFalse(TcRecipeHandler.isCompatibleBindingKey(infusion, "thaumcraft_arcane||block.thaumcraft.arcane_worktable"));
    }

    @Test
    void retainedSlotsAndSelfReturningContainersBecomeReusableCatalysts() {
        // Index 0 is explicitly retained via retainedIngredientIndices -> CATALYST (reusable across N batches).
        ShapelessArcaneRecipe retainedRecipe = new ShapelessArcaneRecipe(
                ResearchRequirement.none(),
                List.of(Ingredient.of(Items.ENDER_PEARL), Ingredient.of(Items.GOLD_INGOT)),
                new ItemStack(Items.ENDER_EYE),
                Map.of(AER, 3),
                List.of(0));

        List<IngredientSpec> specs = TcRecipeHandler.extractArcaneIngredients(retainedRecipe);
        assertNotNull(specs);
        assertEquals(2, specs.size());
        assertEquals(DemandRole.CATALYST, specs.get(0).role());
        assertTrue(specs.get(0).consumption().reusableWithinWorkerBatch());
        assertEquals(1L, specs.get(0).consumption().requiredPhysicalAmount(16, 1, 1));

        assertEquals(DemandRole.CONSUMED, specs.get(1).role());
        assertFalse(specs.get(1).consumption().reusableWithinWorkerBatch());
        assertEquals(16L, specs.get(1).consumption().requiredPhysicalAmount(16, 1, 1));

        // Non-self-returning container (milk bucket -> empty bucket) remains CONSUMED.
        assertFalse(TcRecipeHandler.isSelfReturningContainer(Ingredient.of(Items.MILK_BUCKET)));
        assertFalse(TcRecipeHandler.isSelfReturningContainer(Ingredient.of(Items.IRON_INGOT)));

        // Self-returning lossless tool (like thaumicbases:mortar) is detected as reusable CATALYST.
        ItemStack losslessTool = mock(ItemStack.class);
        ItemStack losslessRemainder = mock(ItemStack.class);
        when(losslessTool.isEmpty()).thenReturn(false);
        when(losslessTool.getItem()).thenReturn(Items.BOWL);
        when(losslessTool.is(Items.BOWL)).thenReturn(true);
        when(losslessTool.hasCraftingRemainingItem()).thenReturn(true);
        when(losslessTool.getCraftingRemainingItem()).thenReturn(losslessRemainder);
        when(losslessTool.isDamageableItem()).thenReturn(false);
        when(losslessRemainder.isEmpty()).thenReturn(false);
        when(losslessRemainder.getItem()).thenReturn(Items.BOWL);

        Ingredient losslessIngredient = mock(Ingredient.class);
        when(losslessIngredient.isEmpty()).thenReturn(false);
        when(losslessIngredient.getItems()).thenReturn(new ItemStack[]{losslessTool});
        assertTrue(TcRecipeHandler.isSelfReturningContainer(losslessIngredient));

        ShapelessArcaneRecipe mortarRecipe = new ShapelessArcaneRecipe(
                ResearchRequirement.none(),
                List.of(losslessIngredient, Ingredient.of(Items.BLAZE_ROD)),
                new ItemStack(Items.BLAZE_POWDER, 4),
                Map.of(IGNIS, 2),
                List.of());
        List<IngredientSpec> mortarSpecs = TcRecipeHandler.extractArcaneIngredients(mortarRecipe);
        assertNotNull(mortarSpecs);
        assertEquals(InputConsumption.Kind.CATALYST, mortarSpecs.get(0).consumption().kind());
        assertEquals(InputConsumption.Kind.CONSUMED, mortarSpecs.get(1).consumption().kind());

        // Damageable self-returning tool whose remainder increases damage must NOT bypass durability as CATALYST.
        ItemStack damagingTool = mock(ItemStack.class);
        ItemStack damagedRemainder = mock(ItemStack.class);
        when(damagingTool.isEmpty()).thenReturn(false);
        when(damagingTool.getItem()).thenReturn(Items.SHEARS);
        when(damagingTool.is(Items.SHEARS)).thenReturn(true);
        when(damagingTool.hasCraftingRemainingItem()).thenReturn(true);
        when(damagingTool.getCraftingRemainingItem()).thenReturn(damagedRemainder);
        when(damagingTool.isDamageableItem()).thenReturn(true);
        when(damagingTool.getDamageValue()).thenReturn(0);
        when(damagedRemainder.isEmpty()).thenReturn(false);
        when(damagedRemainder.getItem()).thenReturn(Items.SHEARS);
        when(damagedRemainder.getDamageValue()).thenReturn(1);

        Ingredient damagingIngredient = mock(Ingredient.class);
        when(damagingIngredient.isEmpty()).thenReturn(false);
        when(damagingIngredient.getItems()).thenReturn(new ItemStack[]{damagingTool});
        assertFalse(TcRecipeHandler.isSelfReturningContainer(damagingIngredient));

        ShapelessArcaneRecipe damagingToolRecipe = new ShapelessArcaneRecipe(
                ResearchRequirement.none(),
                List.of(damagingIngredient, Ingredient.of(Items.GOLD_INGOT)),
                new ItemStack(Items.GOLD_NUGGET, 9),
                Map.of(ORDO, 1),
                List.of());
        List<IngredientSpec> damagingSpecs = TcRecipeHandler.extractArcaneIngredients(damagingToolRecipe);
        assertNotNull(damagingSpecs);
        assertEquals(InputConsumption.Kind.CONSUMED, damagingSpecs.get(0).consumption().kind());
    }

    @Test
    void arcaneCleanupPreservesReusableCatalystForTransferAndFinalCollection() {
        BlockPos pos = new BlockPos(10, 64, -5);
        TcArcaneWorktableBatchDelegate first = new TcArcaneWorktableBatchDelegate();
        first.seedReusableForTest(pos, List.of(new ItemStack(Items.ENDER_PEARL)));

        // OperationLifecycle#finish() calls cleanup() before transfer/collect; catalyst must remain intact.
        first.cleanup(null);
        assertEquals(1, first.heldReusableSnapshotForTest().size());

        // Transfer to an empty successor at the same worktable succeeds and drains predecessor.
        TcArcaneWorktableBatchDelegate second = new TcArcaneWorktableBatchDelegate();
        second.seedReusableForTest(pos, List.of());
        assertTrue(first.transferReusableMaterialsTo(second));
        assertTrue(first.heldReusableSnapshotForTest().isEmpty());
        assertEquals(1, second.heldReusableSnapshotForTest().size());

        // Transfer into a successor that already holds a catalyst must be rejected to prevent silent overwrite/loss.
        TcArcaneWorktableBatchDelegate occupied = new TcArcaneWorktableBatchDelegate();
        occupied.seedReusableForTest(pos, List.of(new ItemStack(Items.DIAMOND)));
        assertFalse(second.transferReusableMaterialsTo(occupied));
        assertEquals(1, second.heldReusableSnapshotForTest().size());

        // Final collection drains held catalysts exactly once.
        List<ItemStack> collected = second.collectReusableMaterials(null);
        assertEquals(1, collected.size());
        assertEquals(Items.ENDER_PEARL, collected.get(0).getItem());
        assertTrue(second.collectReusableMaterials(null).isEmpty());
    }

    @Test
    void infusionIngredientsPlaceCentralFirstFollowedByPedestalComponents() {
        InfusionRecipe infusion = new InfusionRecipe(
                ResearchRequirement.none(),
                Ingredient.of(Items.IRON_SWORD),
                List.of(Ingredient.of(Items.GOLD_INGOT), Ingredient.of(Items.DIAMOND), Ingredient.of(Items.QUARTZ)),
                new ItemStack(Items.DIAMOND_SWORD),
                Map.of(),
                5,
                Map.of(IGNIS, 12));

        List<IngredientSpec> specs = TcRecipeHandler.extractInfusionIngredients(infusion);
        assertNotNull(specs);
        assertEquals(4, specs.size());
        assertTrue(specs.get(0).ingredient().test(new ItemStack(Items.IRON_SWORD)));
        assertTrue(specs.get(1).ingredient().test(new ItemStack(Items.GOLD_INGOT)));
        assertTrue(specs.get(2).ingredient().test(new ItemStack(Items.DIAMOND)));
        assertTrue(specs.get(3).ingredient().test(new ItemStack(Items.QUARTZ)));
    }

    @Test
    void visCentivisMathAggregationAndAffordableBatchCapsAreExact() {
        Map<AspectId, Long> scaled = TcPlanWarnings.wholeVisToCentivis(Map.of(AER, 5, IGNIS, 2), 3L);
        assertEquals(1500L, scaled.get(AER));
        assertEquals(600L, scaled.get(IGNIS));
        // Long batch count saturation without narrowing overflow.
        Map<AspectId, Long> saturated = TcPlanWarnings.wholeVisToCentivis(Map.of(AER, 10), Long.MAX_VALUE);
        assertEquals(Long.MAX_VALUE, saturated.get(AER));

        Map<AspectId, Long> total = new LinkedHashMap<>();
        TcPlanWarnings.accumulateScaledCentivis(total, Map.of(AER, 250, ORDO, 100), 4L);
        TcPlanWarnings.accumulateScaledCentivis(total, Map.of(AER, 50), 2L);
        assertEquals(1100L, total.get(AER));
        assertEquals(400L, total.get(ORDO));

        Map<AspectId, Integer> aspectTotal = new LinkedHashMap<>();
        TcPlanWarnings.accumulateScaledAspects(aspectTotal, Map.of(IGNIS, 8), 5L);
        assertEquals(40, aspectTotal.get(IGNIS));
        TcPlanWarnings.accumulateScaledAspects(aspectTotal, Map.of(IGNIS, 8), Long.MAX_VALUE);
        assertEquals(Integer.MAX_VALUE, aspectTotal.get(IGNIS));

        Map<AspectId, Long> missing = TcPlanWarnings.computeMissingCentivis(
                Map.of(AER, 850, ORDO, 500), total);
        assertEquals(Map.of(AER, 250L), missing);
        assertEquals("2.50", TcResearchHelper.formatCentivisAsVis(250L));
        assertEquals("5", TcResearchHelper.formatCentivisAsVis(500L));

        // Wand holds 1200 Aer cv & 500 Ignis cv; recipe costs 250 Aer cv & 100 Ignis cv -> max 4 batches.
        assertEquals(4, TcArcaneWorktableBatchDelegate.computeAffordableBatchLimit(
                Map.of(AER, 1200, IGNIS, 500),
                Map.of(AER, 250, IGNIS, 100),
                64));
        // Zero-cost recipe gets full cap.
        assertEquals(64, TcArcaneWorktableBatchDelegate.computeAffordableBatchLimit(
                Map.of(), Map.of(), 64));

        // Essentia batch limit calculation for Crucible/Thaumatorium.
        assertEquals(3, TcCrucibleBatchDelegate.computeEssentiaBatchLimit(
                Map.of(PRAECANTATIO, 35L, IGNIS, 12L),
                Map.of(PRAECANTATIO, 8, IGNIS, 4),
                64));
    }

    @Test
    void researchRequirementExtractionAndInstabilityAdvisoryLogic() {
        ResearchKey key = ResearchKey.of("thaumcraft", "NITOR");
        CrucibleRecipe gated = new CrucibleRecipe(
                ResearchRequirement.required(key),
                Ingredient.of(Items.GLOWSTONE_DUST),
                new ItemStack(Items.TORCH),
                Map.of(IGNIS, 3));
        assertEquals(key, TcResearchHelper.requiredKey(gated).orElseThrow());
        assertFalse(TcResearchHelper.isComplete(null, key));
        assertTrue(TcResearchHelper.isComplete(null, ResearchRequirement.none()));
        assertFalse(TcResearchHelper.isComplete(null, null, null, key));

        Component name = TcResearchHelper.displayName(key);
        assertNotNull(name);
        assertFalse(name.getString().isBlank());

        // Stabilized altar (negative symmetry) cancels recipe instability down to 0.
        assertEquals(0, TcPlanWarnings.effectiveInfusionInstability(-10, 6));
        assertEquals(4, TcPlanWarnings.effectiveInfusionInstability(-2, 6));
        assertEquals(9, TcPlanWarnings.effectiveInfusionInstability(3, 6));
    }

    @Test
    void infusionPedestalBoundsMatchMatrixScanVolume() {
        // Central column (0, *, 0) is always excluded from surrounding pedestals.
        assertFalse(TcInfusionPedestalLayout.isWithinSurroundingBounds(0, -2, 0));
        assertFalse(TcInfusionPedestalLayout.isWithinSurroundingBounds(0, -5, 0));

        // Corners inside [-8..+8, -10..-1, -8..+8].
        assertTrue(TcInfusionPedestalLayout.isWithinSurroundingBounds(8, -1, 8));
        assertTrue(TcInfusionPedestalLayout.isWithinSurroundingBounds(-8, -10, -8));
        assertTrue(TcInfusionPedestalLayout.isWithinSurroundingBounds(3, -2, 0));

        // Out of bounds horizontally or vertically.
        assertFalse(TcInfusionPedestalLayout.isWithinSurroundingBounds(9, -2, 0));
        assertFalse(TcInfusionPedestalLayout.isWithinSurroundingBounds(0, -2, -9));
        assertFalse(TcInfusionPedestalLayout.isWithinSurroundingBounds(2, 0, 2));
        assertFalse(TcInfusionPedestalLayout.isWithinSurroundingBounds(2, -11, 2));
    }
}
