package com.huanghuang.rsintegration.mods.jei;
import com.huanghuang.rsintegration.mods.jei.support.JeiRecipeButtonPlacement;
import com.huanghuang.rsintegration.mods.jei.support.LongTravailCrownRecipeIdResolver;

import com.huanghuang.rsintegration.client.recipe.FluidContainerRecipeCategory;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerRecipe;
import com.huanghuang.rsintegration.feature.craftingstation.CraftingStationMode;
import com.huanghuang.rsintegration.recipe.viewer.LongTravailCrownRecipes;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.api.network.grid.IGrid;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import java.util.List;
import java.util.Optional;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.forge.ForgeTypes;
import mezz.jei.api.ingredients.IIngredientHelper;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.ingredients.subtypes.UidContext;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.transfer.IRecipeTransferHandlerHelper;
import mezz.jei.api.recipe.vanilla.IJeiAnvilRecipe;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.core.NonNullList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class ModsJeiConsolidatedTest {
    @Nested
    class RecipeButtonPlacementTest {
        @Test
        void usesCurrentRecipeOriginBeforeCachedTransferBounds() {
            var recipe = new Rect2i(100, 120, 70, 30);
            var declared = new Rect2i(55, 9, 10, 12);
            var cached = new Rect2i(10, 20, 10, 12);
            var area = JeiRecipeButtonPlacement.resolveTransferArea(recipe, declared, cached);
            assertEquals(155, area.getX());
            assertEquals(129, area.getY());
            assertEquals(10, area.getWidth());
            assertEquals(12, area.getHeight());
            assertEquals(10, JeiRecipeButtonPlacement.resolveTransferArea(recipe, null, cached).getX());
            assertEquals(169, JeiRecipeButtonPlacement.resolveTransferArea(recipe, null, null).getX());
        }

        @Test
        void keepsTheWholeButtonPairOnScreenAndFallsBackAboveTheTransferButton() {
            assertArrayEquals(new int[]{76, 22}, JeiRecipeButtonPlacement.place(
                    new Rect2i(95, 10, 10, 10), 22, 10, 100, 80));
            assertArrayEquals(new int[]{76, 58}, JeiRecipeButtonPlacement.place(
                    new Rect2i(95, 70, 10, 10), 22, 10, 100, 80));
        }
    }

    @Nested
    class FluidContainerJeiRuntimeTest extends BootstrapTest {
        @Test
        void replacesTheCurrentSnapshotAndReleasesRemovedRecipes() {
            IRecipeManager manager = mock(IRecipeManager.class);
            IIngredientManager ingredients = mock(IIngredientManager.class);
            IIngredientHelper<ItemStack> items = mock();
            IIngredientHelper<FluidStack> fluids = mock();
            when(ingredients.getIngredientHelper(VanillaTypes.ITEM_STACK)).thenReturn(items);
            when(ingredients.getIngredientHelper(ForgeTypes.FLUID_STACK)).thenReturn(fluids);
            when(items.getUniqueId(any(ItemStack.class), eq(UidContext.Recipe)))
                    .thenAnswer(call -> call.<ItemStack>getArgument(0).getDescriptionId());
            when(fluids.getUniqueId(any(FluidStack.class), eq(UidContext.Recipe))).thenReturn("water");
            var runtime = new FluidContainerJeiRuntime(ingredients);
            runtime.start(manager);
            ITypedIngredient<ItemStack> glass = mock();
            when(glass.getItemStack()).thenReturn(Optional.of(new ItemStack(Items.GLASS_BOTTLE)));
            when(glass.getIngredient(ForgeTypes.FLUID_STACK)).thenReturn(Optional.empty());
            var old = recipe(Items.GLASS_BOTTLE);
            var current = recipe(Items.BUCKET);

            runtime.update(List.of(old));
            assertEquals(List.of(old), runtime.getRecipesForOutput(glass));
            runtime.update(List.of(current));
            assertEquals(List.of(current), runtime.getAllRecipes());
            assertTrue(runtime.getRecipesForOutput(glass).isEmpty());
            runtime.stop();
            assertTrue(runtime.getAllRecipes().isEmpty());
            verify(manager, times(3)).hideRecipeCategory(FluidContainerRecipeCategory.TYPE);
            verify(manager, times(2)).unhideRecipeCategory(FluidContainerRecipeCategory.TYPE);
            verifyNoMoreInteractions(manager);
        }

        private static FluidContainerRecipe recipe(Item empty) {
            FluidContainerRecipe recipe = mock(FluidContainerRecipe.class);
            when(recipe.emptyContainer()).thenReturn(new ItemStack(empty));
            when(recipe.filledContainer()).thenReturn(new ItemStack(Items.WATER_BUCKET));
            when(recipe.fluid()).thenReturn(new FluidStack(Fluids.WATER, 250));
            when(recipe.output()).thenReturn(new ItemStack(Items.PAPER));
            return recipe;
        }
    }

    @Nested
    class LongTravailCrownRecipeIdResolverTest extends BootstrapTest {

        @Test
        void followsTheFlowerCurrentlyShownByJei() {
            CraftingRecipe display = mock(CraftingRecipe.class);
            when(display.getId()).thenReturn(new ResourceLocation(
                    "the_long_travail", "jei/spring_game/1048575"));
            when(display.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY,
                    Ingredient.of(Items.WHEAT), Ingredient.of(Items.WHEAT),
                    Ingredient.of(Items.WHEAT), Ingredient.of(Items.STRING),
                    Ingredient.of(Items.POPPY, Items.DANDELION),
                    Ingredient.of(Items.STRING), Ingredient.of(Items.WHEAT),
                    Ingredient.EMPTY, Ingredient.of(Items.WHEAT)));

            IRecipeLayoutDrawable<?> layout = mock(IRecipeLayoutDrawable.class);
            IRecipeSlotsView slots = mock(IRecipeSlotsView.class);
            IRecipeSlotView flowerSlot = mock(IRecipeSlotView.class);
            when(layout.getRecipeSlotsView()).thenReturn(slots);
            when(slots.getSlotViews(RecipeIngredientRole.INPUT)).thenReturn(List.of(flowerSlot));

            when(flowerSlot.getDisplayedItemStack()).thenReturn(Optional.of(new ItemStack(Items.POPPY)));
            assertEquals(new ResourceLocation("the_long_travail", "spring_game/poppy"),
                    LongTravailCrownRecipeIdResolver.resolve(display, layout));

            when(flowerSlot.getDisplayedItemStack()).thenReturn(Optional.of(new ItemStack(Items.DANDELION)));
            assertEquals(new ResourceLocation("the_long_travail", "spring_game/dandelion"),
                    LongTravailCrownRecipeIdResolver.resolve(display, layout));

            when(flowerSlot.getDisplayedItemStack()).thenReturn(Optional.of(new ItemStack(Items.STRING)));
            assertNull(LongTravailCrownRecipeIdResolver.resolve(display, layout));
        }

        @Test
        void resolvesTheRenamedSpringCornerRecipes() {
            CraftingRecipe display = mock(CraftingRecipe.class);
            when(display.getId()).thenReturn(new ResourceLocation(
                    "the_long_travail", "jei/spring_corner/33554431"));
            when(display.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY,
                    Ingredient.of(Items.WHEAT), Ingredient.of(Items.WHEAT),
                    Ingredient.of(Items.WHEAT), Ingredient.of(Items.STRING),
                    Ingredient.of(Items.POPPY, Items.DANDELION),
                    Ingredient.of(Items.STRING), Ingredient.of(Items.WHEAT),
                    Ingredient.EMPTY, Ingredient.of(Items.WHEAT)));

            IRecipeLayoutDrawable<?> layout = mock(IRecipeLayoutDrawable.class);
            IRecipeSlotsView slots = mock(IRecipeSlotsView.class);
            IRecipeSlotView flowerSlot = mock(IRecipeSlotView.class);
            when(layout.getRecipeSlotsView()).thenReturn(slots);
            when(slots.getSlotViews(RecipeIngredientRole.INPUT)).thenReturn(List.of(flowerSlot));
            when(flowerSlot.getDisplayedItemStack()).thenReturn(Optional.of(new ItemStack(Items.DANDELION)));

            assertEquals(new ResourceLocation("the_long_travail", "spring_corner/dandelion"),
                    LongTravailCrownRecipeIdResolver.resolve(display, layout));
        }

        @Test
        void treeSwitchUsesTheNewCrownVariantNbt() {
            ItemStack previous = new ItemStack(Items.DIAMOND);
            previous.getOrCreateTag().putString("flower", "poppy");
            ItemStack selected = new ItemStack(Items.DIAMOND);
            selected.getOrCreateTag().putString("flower", "dandelion");

            ItemStack target = LongTravailCrownRecipes.targetForSelectedRecipe(
                    new ResourceLocation("the_long_travail", "spring_game/dandelion"),
                    selected, previous);

            assertEquals("dandelion", target.getTag().getString("flower"));
            selected.getOrCreateTag().putString("flower", "changed");
            assertEquals("dandelion", target.getTag().getString("flower"));
        }

        @Test
        void onlyOtherCrownRecipesMayCrossOutputNbtAtTheRoot() {
            ResourceLocation poppyId = new ResourceLocation(
                    "the_long_travail", "spring_game/poppy");
            ResourceLocation dandelionId = new ResourceLocation(
                    "the_long_travail", "spring_game/dandelion");
            ItemStack poppy = new ItemStack(Items.DIAMOND);
            poppy.getOrCreateTag().putString("flower", "poppy");
            ItemStack dandelion = new ItemStack(Items.DIAMOND);
            dandelion.getOrCreateTag().putString("flower", "dandelion");

            assertTrue(LongTravailCrownRecipes.isVariantAlternative(
                    poppyId, dandelionId, poppy, dandelion));
            assertFalse(LongTravailCrownRecipes.isVariantAlternative(
                    poppyId, poppyId, poppy, dandelion));
            assertFalse(LongTravailCrownRecipes.isVariantAlternative(
                    poppyId, new ResourceLocation("other", "spring_game/dandelion"),
                    poppy, dandelion));
            assertFalse(LongTravailCrownRecipes.isVariantAlternative(
                    poppyId, dandelionId, poppy, new ItemStack(Items.EMERALD)));
        }
    }

    @Nested
    class SmithingJeiTransferHandlerTest extends BootstrapTest {

        @Test
        void mapsNativeJeiAnvilRecipesToTheAnvilStation() {
            assertEquals(CraftingStationMode.ANVIL,
                    SmithingJeiTransferHandler.targetMode(mock(IJeiAnvilRecipe.class)));
        }

        @Test
        void keepsSmithingStonecutterAndUnrelatedRecipesDistinct() {
            assertEquals(CraftingStationMode.SMITHING,
                    SmithingJeiTransferHandler.targetMode(mock(SmithingRecipe.class)));
            assertEquals(CraftingStationMode.STONECUTTER,
                    SmithingJeiTransferHandler.targetMode(mock(StonecutterRecipe.class)));
            assertNull(SmithingJeiTransferHandler.targetMode(new Object()));
        }

        @ParameterizedTest
        @ValueSource(booleans = {false, true})
        void patternGridAlwaysDelegatesSpecialRecipesToNativeTransfer(boolean doTransfer) {
            GridContainerMenu menu = mock(GridContainerMenu.class);
            IGrid grid = mock(IGrid.class);
            when(menu.getGrid()).thenReturn(grid);
            when(grid.getGridType()).thenReturn(GridType.PATTERN);
            IRecipeSlotsView slots = mock(IRecipeSlotsView.class);
            Player player = mock(Player.class);
            IRecipeTransferHandlerHelper helper = mock(IRecipeTransferHandlerHelper.class);
            SmithingJeiTransferHandler handler = new SmithingJeiTransferHandler(helper);

            for (Object recipe : new Object[]{mock(SmithingRecipe.class),
                    mock(StonecutterRecipe.class), mock(IJeiAnvilRecipe.class)}) {
                clearInvocations(menu);

                assertNull(handler.transferRecipe(menu, recipe, slots, player, false, doTransfer));

                // 没有已初始化界面时，RS 原生处理器在此返回；仍必须走到这个入口。
                verify(menu).getScreenInfoProvider();
                verifyNoInteractions(slots, player, helper);
            }
        }
    }

}
