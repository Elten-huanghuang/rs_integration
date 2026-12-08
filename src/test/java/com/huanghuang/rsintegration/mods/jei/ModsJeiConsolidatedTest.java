package com.huanghuang.rsintegration.mods.jei;

import com.huanghuang.rsintegration.client.recipe.FluidContainerRecipeCategory;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerRecipe;
import com.huanghuang.rsintegration.feature.craftingstation.CraftingStationMode;
import com.huanghuang.rsintegration.recipe.viewer.LongTravailCrownRecipes;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.api.network.grid.IGrid;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.transfer.IRecipeTransferHandlerHelper;
import mezz.jei.api.recipe.vanilla.IJeiAnvilRecipe;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.core.NonNullList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.clearInvocations;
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
    class FluidContainerJeiRuntimeTest {
        @Test
        void registersInBatchesAndRestoresExistingIdsAfterReload() {
            IRecipeManager manager = mock(IRecipeManager.class);
            var runtime = new FluidContainerJeiRuntime(manager);
            long revision = FluidContainerJeiRuntime.completedRevision();
            var type = FluidContainerRecipeCategory.TYPE;
            List<FluidContainerRecipe> initial = new ArrayList<>();
            for (int i = 0; i < 33; i++) initial.add(recipe("test_" + i));

            runtime.update(null);
            verifyNoMoreInteractions(manager);
            runtime.update(initial);
            verify(manager).addRecipes(type, initial.subList(0, 32));
            assertEquals(revision, FluidContainerJeiRuntime.completedRevision());
            verifyNoMoreInteractions(manager);
            runtime.update(initial);
            verify(manager).addRecipes(type, initial.subList(32, 33));
            runtime.update(initial);
            verifyNoMoreInteractions(manager);
            assertEquals(revision + 1, FluidContainerJeiRuntime.completedRevision());

            runtime.update(null);
            verify(manager).hideRecipes(type, initial);
            var newRecipe = recipe("new");
            runtime.update(List.of(recipe("test_32"), newRecipe));
            verify(manager).addRecipes(type, List.of(newRecipe));
            verify(manager).unhideRecipes(type, List.of(initial.get(32)));
            assertEquals(revision + 2, FluidContainerJeiRuntime.completedRevision());
            verifyNoMoreInteractions(manager);
        }

        private static FluidContainerRecipe recipe(String id) {
            FluidContainerRecipe recipe = mock(FluidContainerRecipe.class);
            when(recipe.getId()).thenReturn(new ResourceLocation("rs_integration", "fluid_container/" + id));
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
