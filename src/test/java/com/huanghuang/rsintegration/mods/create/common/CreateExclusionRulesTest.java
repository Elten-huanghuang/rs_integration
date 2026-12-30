package com.huanghuang.rsintegration.mods.create.common;

import com.huanghuang.rsintegration.mods.create.basin.CreateBasinRecipes;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.simibubi.create.compat.jei.ConversionRecipe;
import com.simibubi.create.content.kinetics.fan.processing.HauntingRecipe;
import com.simibubi.create.content.kinetics.fan.processing.SplashingRecipe;
import com.simibubi.create.content.kinetics.millstone.MillingRecipe;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CookingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies recipe-level and category-level exclusions (fan processing, display-only,
 * log-stripping fake recipes, manual-only) without globally banning shared outputs.
 */
class CreateExclusionRulesTest extends BootstrapTest {

    @Test
    void allFourFanCategoriesAndTwoDisplayOnlyCategoriesAreExcluded() {
        for (String fanUid : new String[]{
                CreateModIds.JEI_FAN_WASHING,
                CreateModIds.JEI_FAN_SMOKING,
                CreateModIds.JEI_FAN_BLASTING,
                CreateModIds.JEI_FAN_HAUNTING}) {
            assertTrue(CreateExclusionRules.isExcludedFanCategory(fanUid), fanUid);
            assertTrue(CreateExclusionRules.isExcludedJeiCategory(fanUid), fanUid);
            assertFalse(CreateExclusionRules.isDisplayOnlyCategory(fanUid), fanUid);
        }

        for (String displayUid : new String[]{
                CreateModIds.JEI_CONVERSION,
                CreateModIds.JEI_MYSTERY_CONVERSION}) {
            assertTrue(CreateExclusionRules.isDisplayOnlyCategory(displayUid), displayUid);
            assertTrue(CreateExclusionRules.isExcludedJeiCategory(displayUid), displayUid);
            assertFalse(CreateExclusionRules.isExcludedFanCategory(displayUid), displayUid);
        }

        // All 18 non-fan supported Create categories are NOT excluded
        assertEquals(18, CreateModIds.SUPPORTED_JEI_CATEGORY_UIDS.size());
        for (String supported : CreateModIds.SUPPORTED_JEI_CATEGORY_UIDS) {
            assertFalse(CreateExclusionRules.isExcludedJeiCategory(supported), supported);
        }

        // Vanilla furnace/smoker/blast furnace/crafting categories are NOT excluded
        for (String vanilla : new String[]{
                "minecraft:smelting", "minecraft:blasting", "minecraft:smoking", "minecraft:crafting"}) {
            assertFalse(CreateExclusionRules.isExcludedJeiCategory(vanilla), vanilla);
        }
    }

    @Test
    void fanRecipesDisplayRecipesFakeLogStrippingAndManualOnlyAreExcluded() {
        SplashingRecipe splashing = mock(SplashingRecipe.class);
        when(splashing.getId()).thenReturn(new ResourceLocation("create", "splashing/gravel"));
        assertTrue(CreateExclusionRules.isExcludedFanRecipe(splashing));
        assertTrue(CreateExclusionRules.isExcludedRecipe(splashing));

        HauntingRecipe haunting = mock(HauntingRecipe.class);
        when(haunting.getId()).thenReturn(new ResourceLocation("create", "haunting/soul_sand"));
        assertTrue(CreateExclusionRules.isExcludedFanRecipe(haunting));
        assertTrue(CreateExclusionRules.isExcludedRecipe(haunting));

        ConversionRecipe conversion = mock(ConversionRecipe.class);
        when(conversion.getId()).thenReturn(new ResourceLocation("create", "conversion/blaze_burner"));
        assertTrue(CreateExclusionRules.isDisplayOnlyRecipe(conversion));
        assertTrue(CreateExclusionRules.isExcludedRecipe(conversion));

        MillingRecipe fakeLogStrip = mock(MillingRecipe.class);
        when(fakeLogStrip.getId()).thenReturn(new ResourceLocation("minecraft", "stripped_oak_log_via_vanilla_stripping"));
        assertTrue(CreateExclusionRules.isLogStrippingFakeRecipe(fakeLogStrip));
        assertTrue(CreateExclusionRules.isDisplayOnlyRecipe(fakeLogStrip));
        assertTrue(CreateExclusionRules.isExcludedRecipe(fakeLogStrip));

        MillingRecipe manualOnly = mock(MillingRecipe.class);
        when(manualOnly.getId()).thenReturn(new ResourceLocation("create", "milling/secret_manual_only"));
        assertTrue(CreateExclusionRules.isIgnoredInAutomation(manualOnly));
        assertTrue(CreateExclusionRules.isExcludedRecipe(manualOnly));
    }

    @Test
    void globalExclusionsLeaveUnrelatedRecipeRegistriesUntouched() {
        Recipe<?> external = mock(Recipe.class);
        when(external.getId()).thenReturn(new ResourceLocation("example", "alchemy/test"));
        assertFalse(CreateExclusionRules.isGloballyExcludedRecipe(external));
        assertFalse(CreateBasinRecipes.isStandaloneBasinBaseRecipe(external));
        verify(external, never()).getType();
    }

    @Test
    void nonFanRecipesSharingFanOutputsAreNeverExcluded() {
        // Iron nugget & charcoal can also be produced via fan washing/smoking,
        // but vanilla smelting and Create milling producing them MUST remain allowed.
        SmeltingRecipe vanillaIronNugget = new SmeltingRecipe(
                new ResourceLocation("minecraft", "iron_nugget_from_smelting"),
                "",
                CookingBookCategory.MISC,
                Ingredient.of(Items.IRON_PICKAXE),
                new ItemStack(Items.IRON_NUGGET),
                0.1F,
                200);
        assertFalse(CreateExclusionRules.isExcludedFanRecipe(vanillaIronNugget));
        assertFalse(CreateExclusionRules.isExcludedRecipe(vanillaIronNugget));

        MillingRecipe normalMilling = mock(MillingRecipe.class);
        when(normalMilling.getId()).thenReturn(new ResourceLocation("create", "milling/gravel"));
        assertFalse(CreateExclusionRules.isExcludedRecipe(normalMilling));
    }
}
