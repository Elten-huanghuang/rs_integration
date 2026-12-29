package com.huanghuang.rsintegration.mods.create.common;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeHintHooks;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.recipe.viewer.RecipeMachineCategoryPolicy;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ModIds;
import com.simibubi.create.content.processing.burner.BlazeBurnerBlock;
import com.simibubi.create.content.processing.recipe.HeatCondition;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies Part A core hooks ({@link ModIds}, {@link RSIntegrationConfig},
 * {@link AltarBindingRegistry}, {@link RecipeMachineCategoryPolicy}) plus
 * {@link CreateKineticSupport} and {@link CreateMachineHints}.
 */
class CreateCoreHookTest extends BootstrapTest {

    @AfterEach
    void tearDown() {
        CreateMachineHints.clearForTesting();
    }

    @Test
    void modIdAndConfigSwitchAreWiredWithTrueDefault() {
        assertEquals("create", ModIds.CREATE);
        assertEquals("create", CreateModIds.MOD_ID);
        assertNotNull(RSIntegrationConfig.ENABLE_CREATE);
        assertTrue(RSIntegrationConfig.ENABLE_CREATE.getDefault());
    }

    @Test
    void altarBindingRegistryTreatsAllCreateModTypesAsFlatSubTypes() throws Exception {
        Method normalize = AltarBindingRegistry.class.getDeclaredMethod(
                "normalizeSubType", String.class, ModType.class);
        normalize.setAccessible(true);

        ModType createMillstone = ModType.register(
                CreateModIds.ID_MILLSTONE, new String[0],
                new String[]{CreateModIds.ID_MILLSTONE}, new String[]{CreateModIds.ID_MILLSTONE});
        ModType createMixer = ModType.register(
                CreateModIds.ID_MIXER, new String[0],
                new String[]{CreateModIds.ID_MIXER}, new String[]{CreateModIds.ID_MIXER});
        ModType createAssembly = ModType.register(
                CreateModIds.ID_SEQUENCED_ASSEMBLY, new String[0],
                new String[]{CreateModIds.ID_SEQUENCED_ASSEMBLY}, new String[]{CreateModIds.ID_SEQUENCED_ASSEMBLY});

        assertNull(normalize.invoke(null, "milling", createMillstone));
        assertNull(normalize.invoke(null, "mixing", createMixer));
        assertNull(normalize.invoke(null, "sequenced_assembly", createAssembly));
    }

    @Test
    void recipeMachineCategoryPolicyBlocksFanAndDisplayCategoriesWhilePreservingVanilla() {
        String smeltingClass = "net.minecraft.world.item.crafting.SmeltingRecipe";
        String smokingClass = "net.minecraft.world.item.crafting.SmokingRecipe";
        String blastingClass = "net.minecraft.world.item.crafting.BlastingRecipe";
        String shapedClass = "net.minecraft.world.item.crafting.ShapedRecipe";
        String splashingClass = "com.simibubi.create.content.kinetics.fan.processing.SplashingRecipe";
        String hauntingClass = "com.simibubi.create.content.kinetics.fan.processing.HauntingRecipe";

        // All 4 Create fan categories are blocked even when wrapping vanilla smelting/smoking/blasting recipes
        assertFalse(RecipeMachineCategoryPolicy.allowClassFallback(
                CreateModIds.JEI_FAN_WASHING_ID, splashingClass, null));
        assertFalse(RecipeMachineCategoryPolicy.allowClassFallback(
                CreateModIds.JEI_FAN_SMOKING_ID, smokingClass, null));
        assertFalse(RecipeMachineCategoryPolicy.allowClassFallback(
                CreateModIds.JEI_FAN_BLASTING_ID, smeltingClass, null));
        assertFalse(RecipeMachineCategoryPolicy.allowClassFallback(
                CreateModIds.JEI_FAN_BLASTING_ID, blastingClass, null));
        assertFalse(RecipeMachineCategoryPolicy.allowClassFallback(
                CreateModIds.JEI_FAN_HAUNTING_ID, hauntingClass, null));

        // Display-only categories are blocked
        assertFalse(RecipeMachineCategoryPolicy.allowClassFallback(
                CreateModIds.JEI_CONVERSION_ID, "com.simibubi.create.compat.jei.ConversionRecipe", null));
        assertFalse(RecipeMachineCategoryPolicy.allowClassFallback(
                CreateModIds.JEI_MYSTERY_CONVERSION_ID, "com.simibubi.create.compat.jei.ConversionRecipe", null));

        // Vanilla furnace / blast furnace / smoker / crafting (including crafting the encased fan block!) stay intact
        assertTrue(RecipeMachineCategoryPolicy.allowClassFallback(
                new ResourceLocation("minecraft", "smelting"), smeltingClass, null));
        assertTrue(RecipeMachineCategoryPolicy.allowClassFallback(
                new ResourceLocation("minecraft", "blasting"), blastingClass, null));
        assertTrue(RecipeMachineCategoryPolicy.allowClassFallback(
                new ResourceLocation("minecraft", "smoking"), smokingClass, null));
        assertTrue(RecipeMachineCategoryPolicy.allowClassFallback(
                new ResourceLocation("minecraft", "crafting"), shapedClass, null));

        // Non-fan Create categories stay intact
        for (String supported : CreateModIds.SUPPORTED_JEI_CATEGORY_UIDS) {
            assertTrue(RecipeMachineCategoryPolicy.allowClassFallback(
                    ResourceLocation.parse(supported),
                    "com.simibubi.create.content.processing.recipe.ProcessingRecipe",
                    null), supported);
        }
    }

    @Test
    void kineticSupportEnforcesSpeedHeatAndSafeCRecipesDefaults() {
        // Non-mixer machines accept any non-zero RPM unless overstressed
        assertTrue(CreateKineticSupport.isSpeedSufficient(1.0F, false, false));
        assertTrue(CreateKineticSupport.isSpeedSufficient(-16.0F, false, false));
        assertFalse(CreateKineticSupport.isSpeedSufficient(0.0F, false, false));
        assertFalse(CreateKineticSupport.isSpeedSufficient(64.0F, true, false));

        // Mixer requires medium speed (>= 30 RPM by default)
        assertFalse(CreateKineticSupport.isSpeedSufficient(29.9F, false, true));
        assertTrue(CreateKineticSupport.isSpeedSufficient(30.0F, false, true));
        assertTrue(CreateKineticSupport.isSpeedSufficient(-64.0F, false, true));
        assertFalse(CreateKineticSupport.isSpeedSufficient(64.0F, true, true));

        // Heat rules: HEATED >= FADING (NOT SMOULDERING), SUPERHEATED == SEETHING
        assertTrue(CreateKineticSupport.satisfiesHeat(HeatCondition.NONE, BlazeBurnerBlock.HeatLevel.NONE));
        assertFalse(CreateKineticSupport.satisfiesHeat(HeatCondition.HEATED, BlazeBurnerBlock.HeatLevel.NONE));
        assertFalse(CreateKineticSupport.satisfiesHeat(HeatCondition.HEATED, BlazeBurnerBlock.HeatLevel.SMOULDERING));
        assertTrue(CreateKineticSupport.satisfiesHeat(HeatCondition.HEATED, BlazeBurnerBlock.HeatLevel.FADING));
        assertTrue(CreateKineticSupport.satisfiesHeat(HeatCondition.HEATED, BlazeBurnerBlock.HeatLevel.KINDLED));
        assertTrue(CreateKineticSupport.satisfiesHeat(HeatCondition.HEATED, BlazeBurnerBlock.HeatLevel.SEETHING));
        assertFalse(CreateKineticSupport.satisfiesHeat(HeatCondition.SUPERHEATED, BlazeBurnerBlock.HeatLevel.FADING));
        assertFalse(CreateKineticSupport.satisfiesHeat(HeatCondition.SUPERHEATED, BlazeBurnerBlock.HeatLevel.KINDLED));
        assertTrue(CreateKineticSupport.satisfiesHeat(HeatCondition.SUPERHEATED, BlazeBurnerBlock.HeatLevel.SEETHING));

        // CRecipes defaults when Create server config is unloaded
        assertFalse(CreateKineticSupport.bulkPressing());
        assertFalse(CreateKineticSupport.bulkCutting());
        assertTrue(CreateKineticSupport.allowBrewingInMixer());
        assertTrue(CreateKineticSupport.allowShapelessInMixer());
        assertTrue(CreateKineticSupport.allowShapedSquareInPress());
        assertTrue(CreateKineticSupport.allowRegularCraftingInCrafter());
        assertEquals(9, CreateKineticSupport.maxFireworkIngredientsInCrafter());
        assertTrue(CreateKineticSupport.allowStonecuttingOnSaw());
        assertTrue(CreateKineticSupport.allowCastingBySpout());
        assertTrue(CreateKineticSupport.displayLogStrippingRecipes());
    }

    @Test
    void createMachineHintsIntegratesDynamicallyWithPlanTreeHintHooks() {
        ModType millstone = ModType.register(
                CreateModIds.ID_MILLSTONE, new String[0],
                new String[]{CreateModIds.ID_MILLSTONE}, new String[]{CreateModIds.ID_MILLSTONE});
        ModType mixer = ModType.register(
                CreateModIds.ID_MIXER, new String[0],
                new String[]{CreateModIds.ID_MIXER}, new String[]{CreateModIds.ID_MIXER});

        CreateMachineHints.registerHints(CreateModIds.ID_MILLSTONE, "rsi.create.hint.kinetic");
        CreateMachineHints.registerHints(CreateModIds.ID_MIXER,
                List.of("rsi.create.hint.medium_speed", "rsi.create.hint.basin_heat"));

        assertEquals(List.of("rsi.create.hint.kinetic"), CreateMachineHints.tooltipKeys(millstone));
        assertEquals(List.of("rsi.create.hint.medium_speed", "rsi.create.hint.basin_heat"),
                CreateMachineHints.tooltipKeys(mixer));
        assertTrue(PlanTreeHintHooks.tooltipKeys(millstone).contains("rsi.create.hint.kinetic"));
        assertTrue(PlanTreeHintHooks.tooltipKeys(mixer).contains("rsi.create.hint.basin_heat"));
    }
}
