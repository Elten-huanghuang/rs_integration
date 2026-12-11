package com.huanghuang.rsintegration.recipe.viewer;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage.BindingEntry;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class RecipeViewerConsolidatedTest {
    @Nested
    class RecipeCraftTooltipTest extends BootstrapTest {
        @Test
        void usesNativeTranslationKeyOfTheBoundMachine() {
            assertMachineName("worktable", "eidolon_worktable||block.eidolon.worktable", "block.eidolon.worktable");
            assertMachineName("crucible", "eidolon_ritual||block.eidolon.crucible", "block.eidolon.crucible");
            assertMachineName("ritual", "eidolon_ritual||block.eidolon.brazier", "block.eidolon.brazier");
            assertMachineName("block.minecraft.furnace", "block.minecraft.furnace", "block.minecraft.furnace");
        }

        @Test
        void usesAStandaloneActionForRecipesWithoutAMachine() {
            assertEquals("gui.rs_integration.jei.remote_craft",
                    translationOf(RecipeCraftTooltip.resolve("unregistered", null, null)).getKey());
            assertEquals("gui.rs_integration.jei.fluid_container_craft",
                    translationOf(RecipeCraftTooltip.resolve("fluid_container", ModType.FLUID_CONTAINER, null)).getKey());
            assertEquals("gui.rs_integration.jei.rs_auto_craft",
                    translationOf(RecipeCraftTooltip.resolve("generic", ModType.GENERIC, null)).getKey());
        }

        private static void assertMachineName(String filter, String blockKey, String expectedNameKey) {
            BindingEntry binding = new BindingEntry(Level.OVERWORLD.location(), BlockPos.ZERO, blockKey, null, null);
            TranslatableContents tooltip = translationOf(RecipeCraftTooltip.resolve(filter, null, binding));
            assertEquals("gui.rs_integration.jei.remote_craft_via", tooltip.getKey());
            assertEquals(1, tooltip.getArgs().length);
            Component name = assertInstanceOf(Component.class, tooltip.getArgs()[0]);
            assertEquals(expectedNameKey, translationOf(name).getKey());
        }

        private static TranslatableContents translationOf(Component component) {
            return assertInstanceOf(TranslatableContents.class, component.getContents());
        }
    }

    @Nested
    class RecipeMachineCategoryPolicyTest {

        private static final String COOKING_POT_RECIPE =
                "vectorwing.farmersdelight.common.crafting.CookingPotRecipe";

        @Test
        void farmersDelightCategoryMayUseCookingPotClassFallback() {
            assertTrue(RecipeMachineCategoryPolicy.allowClassFallback(
                    new ResourceLocation("farmersdelight", "cooking"),
                    COOKING_POT_RECIPE, null));
        }

        @Test
        void minersDelightCategoryCannotBorrowFarmersDelightBinding() {
            assertFalse(RecipeMachineCategoryPolicy.allowClassFallback(
                    new ResourceLocation("miners_delight", "cooking"),
                    COOKING_POT_RECIPE, null));
        }

        @Test
        void explicitMachineCategoryMappingTakesPriority() {
            assertTrue(RecipeMachineCategoryPolicy.allowClassFallback(
                    new ResourceLocation("example", "cooking"),
                    COOKING_POT_RECIPE, "example_cooking_pot"));
        }

        @Test
        void unrelatedRecipeClassesKeepExistingFallbacks() {
            assertTrue(RecipeMachineCategoryPolicy.allowClassFallback(
                    new ResourceLocation("example", "machine"),
                    "example.recipe.CustomRecipe", null));
        }
    }

    @Nested
    class WishingFountainRecipeIdResolverTest {
        @Test
        void recoversNativeRecipeIdFromWrapperTranslationKey() {
            assertEquals(new ResourceLocation("wishing_fountain", "end_city"),
                    WishingFountainRecipeIdResolver.resolveLangKey(
                            "jei.wishing_fountain.altar_craft.end_city.result"));
        }

        @Test
        void supportsDatapackNamespaces() {
            assertEquals(new ResourceLocation("example", "custom_wish"),
                    WishingFountainRecipeIdResolver.resolveLangKey(
                            "jei.example.altar_craft.custom_wish.result"));
        }

        @Test
        void rejectsUnrelatedTranslationKeys() {
            assertNull(WishingFountainRecipeIdResolver.resolveLangKey(
                    "jei.wishing_fountain.recipe.end_city.result"));
        }
    }

}
