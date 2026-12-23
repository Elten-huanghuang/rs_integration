package com.huanghuang.rsintegration.client.recipe;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.forge.ForgeTypes;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class RecipeBrowserJeiFluidLookupTest extends BootstrapTest {
    @Test
    void jeiUsesTheRealFluidForInputFocusAndNormalItemsForOutputFocus() {
        var runtime = mock(IJeiRuntime.class, RETURNS_DEEP_STUBS);
        var factory = runtime.getJeiHelpers().getFocusFactory();
        var browser = new RecipeBrowserJeiAdapter(() -> runtime);
        var water = new FluidStack(Fluids.WATER, 750);
        water.getOrCreateTag().putInt("variant", 7);
        ItemStack token = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), water);
        assertTrue(browser.showRecipesOrUses(token, true));
        var fluid = ArgumentCaptor.forClass(FluidStack.class);
        verify(factory).createFocus(eq(RecipeIngredientRole.INPUT), eq(ForgeTypes.FLUID_STACK), fluid.capture());
        assertTrue(water.isFluidEqual(fluid.getValue()));
        assertEquals(750, fluid.getValue().getAmount());
        ItemStack bucket = new ItemStack(Items.BUCKET);
        assertTrue(browser.showRecipesOrUses(bucket, false));
        verify(factory).createFocus(RecipeIngredientRole.OUTPUT, VanillaTypes.ITEM_STACK, bucket);
        assertFalse(browser.showRecipesOrUses(new ItemStack(InkFluidTestFixtures.tokenItem()), false));
    }
}
