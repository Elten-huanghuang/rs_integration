package com.huanghuang.rsintegration.recipe;

import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.batch.HandlerVirtualExchangeBatchDelegate;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.mods.malum.MalumRecipeHandler;
import com.huanghuang.rsintegration.mods.touhoulittlemaid.TlmAltarRecipeHandler;
import com.huanghuang.rsintegration.recipe.CampfireRecipeSupport;
import com.huanghuang.rsintegration.recipe.InstantRecipePolicy;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CampfireCookingRecipe;
import net.minecraft.world.item.crafting.CookingBookCategory;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class RecipeConsolidatedTest {
    @Nested
    class CampfireRecipeSupportTest extends BootstrapTest {

        @Test
        void resolvesDeclaredCampfireOutputForEveryMachineExecutor() {
            CampfireCookingRecipe recipe = new CampfireCookingRecipe(
                    new ResourceLocation("test", "cooked_food"), "",
                    CookingBookCategory.FOOD, Ingredient.of(Items.BEEF),
                    new ItemStack(Items.COOKED_BEEF), 0.35F, 600);

            ItemStack output = CampfireRecipeSupport.resolveOutput(recipe, RegistryAccess.EMPTY);

            assertTrue(ItemStack.isSameItemSameTags(new ItemStack(Items.COOKED_BEEF), output));
        }
    }

    @Nested
    class GenericRecipeHandlerTest extends BootstrapTest {
        @Test
        void preservesCraftingRemainderSemantics() {
            ShapelessRecipe recipe = new ShapelessRecipe(
                    new ResourceLocation("test", "generic_handler_remainder"), "",
                    CraftingBookCategory.MISC, new ItemStack(Items.CLAY_BALL),
                    NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.WATER_BUCKET)));

            IngredientSpec spec = new GenericRecipeHandler().getIngredients(recipe).stream()
                    .filter(candidate -> !candidate.isEmpty()).findFirst().orElseThrow();

            assertEquals(DemandRole.CONTAINER_RETURNING, spec.role());
            assertEquals(65, RecipeConsumption.requiredCount(spec, 65));
        }
    }

    @Nested
    class InstantRecipePolicyTest extends BootstrapTest {

        @Test
        void noneKeepsTheExistingSingleOperationPath() {
            InstantRecipePolicy policy = InstantRecipePolicy.none();

            assertFalse(policy.enabled());
            assertEquals(1, policy.limit(1000));
        }

        @Test
        void directLedgerTransactionUsesTheWholeRemainingStepByDefault() {
            InstantRecipePolicy policy = InstantRecipePolicy.ledgerTransactionPolicy();

            assertTrue(policy.enabled());
            assertTrue(policy.ledgerTransaction());
            assertEquals(1000, policy.limit(1000));
        }

        @Test
        void simulatedAssemblyKeepsItsExplicitMemoryBound() {
            InstantRecipePolicy policy = InstantRecipePolicy.simulatedAssembly(64);

            assertTrue(policy.simulatedAssembly());
            assertEquals(64, policy.limit(1000));
            assertEquals(17, policy.limit(17));
        }

        @Test
        void fluidContainerUsesTheSharedHandlerExchangeRoute() {
            assertInstanceOf(HandlerVirtualExchangeBatchDelegate.class,
                    ModType.FLUID_CONTAINER.createDelegate());
        }
    }

    @Nested
    class RuntimeDependentNbtRecipeHandlerTest extends BootstrapTest {

        @Test
        void malumRecognizesOnlyRecipesThatCopyNbtFromInput() {
            MalumRecipeHandler handler = new MalumRecipeHandler();

            assertTrue(handler.hasRuntimeDependentPrimaryNbt(new MalumLikeRecipe(true)));
            assertFalse(handler.hasRuntimeDependentPrimaryNbt(new MalumLikeRecipe(false)));
            assertEquals(0, handler.getPrimaryOutputNbtSourceInput(new MalumLikeRecipe(true)));
            assertNull(handler.getPrimaryOutputNbtSourceInput(new MalumLikeRecipe(false)));
        }

        @Test
        void malumHandlerIsPreferredForMachineRecipesThatImplementCraftingRecipe() {
            assertTrue(new MalumRecipeHandler().preferHandlerIngredients());
        }

        @Test
        void maidAltarRecognizesOnlyNonEmptyCopyInputs() {
            TlmAltarRecipeHandler handler = new TlmAltarRecipeHandler();

            assertTrue(handler.hasRuntimeDependentPrimaryNbt(
                    new TlmLikeRecipe(Ingredient.of(Items.IRON_SWORD))));
            assertFalse(handler.hasRuntimeDependentPrimaryNbt(
                    new TlmLikeRecipe(Ingredient.EMPTY)));
        }

        private static class BaseRecipe extends ShapelessRecipe {
            BaseRecipe(String path) {
                super(new ResourceLocation("test", path), "", CraftingBookCategory.MISC,
                        new ItemStack(Items.DIAMOND),
                        NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.IRON_INGOT)));
            }
        }

        private static final class MalumLikeRecipe extends BaseRecipe {
            @SuppressWarnings("unused")
            private final boolean useNbtFromInput;

            MalumLikeRecipe(boolean useNbtFromInput) {
                super("malum_like");
                this.useNbtFromInput = useNbtFromInput;
            }
        }

        private static final class TlmLikeRecipe extends BaseRecipe {
            @SuppressWarnings("unused")
            private final Ingredient copyInput;

            TlmLikeRecipe(Ingredient copyInput) {
                super("tlm_like");
                this.copyInput = copyInput;
            }
        }
    }

}
