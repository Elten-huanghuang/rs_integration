package com.huanghuang.rsintegration.network.binding;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.mods.aetherworks.AetherworksRSModule;
import com.huanghuang.rsintegration.mods.aetherworks.AetherworksMetalFormerRecipeHandler;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.rekindled.embers.recipe.FluidIngredient;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.sirplop.aetherworks.recipe.IMetalFormerRecipe;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AetherworksMetalFormerRegistrationTest extends BootstrapTest {
    @BeforeAll
    static void register() { AetherworksRSModule.INSTANCE.registerModType(); }

    @Test
    void classAndJeiCategorySelectMetalFormerInsteadOfAnvil() {
        ModType type = ModType.byId(ModIds.ID_AETHERWORKS_METAL_FORMER);
        assertSame(type, ModType.findByRecipeClass("net.sirplop.aetherworks.recipe.MetalFormerRecipe"));
        assertEquals(type.id(), ModType.filterForJeiUid("aetherworks:metal_forming"));
        assertEquals(type.id(), ModType.filterForRecipeClass("net.sirplop.aetherworks.recipe.MetalFormerRecipe"));
        assertEquals(ModType.PureProjectionAudit.UNSUPPORTED, type.pureProjectionAudit());
    }

    @Test
    void forgeAnvilBlockMapsToTheAnvilDelegate() {
        assertSame(ModType.byId(ModIds.ID_AETHERWORKS_ANVIL),
                ModType.fromBlockKey("block.aetherworks.forge_anvil"));
    }

    @Test
    void nativeAndExplicitBindingsAllowAllRecipeFolders() {
        ModType type = ModType.byId(ModIds.ID_AETHERWORKS_METAL_FORMER);
        assertSame(type, ModType.fromBlockKey("block.aetherworks.forge_metal_former"));
        assertSame(type, ModType.fromBlockKey(type.id() + "||block.aetherworks.forge_metal_former"));
        assertNull(AltarBindingRegistry.normalizeSubType("metal_former", type));
        assertNull(AltarBindingRegistry.normalizeSubType("metal_forming", type));
        assertNull(AltarBindingRegistry.normalizeSubType("custom_recipes", type));
        var handler = new AetherworksMetalFormerRecipeHandler();
        assertTrue(handler.isCompatibleBinding(null, "block.aetherworks.forge_metal_former"));
        assertFalse(handler.isCompatibleBinding(null, "block.aetherworks.forge_anvil"));
        assertFalse(handler.isCompatibleBinding(null, "block.aetherworks.forge_tool_station"));
    }

    @Test
    void metalFormerAcceptsAnInterfaceRecipeOnlyWithADefinedOutput() {
        var recipe = mock(IMetalFormerRecipe.class);
        when(recipe.getDisplayInput()).thenReturn(Ingredient.of(Items.RAW_IRON));
        when(recipe.getDisplayInputFluid()).thenReturn(FluidIngredient.of(Fluids.WATER, 250));
        when(recipe.getResultItem()).thenReturn(new ItemStack(Items.IRON_INGOT), ItemStack.EMPTY);
        var handler = new AetherworksMetalFormerRecipeHandler();
        try (var fluids = mockStatic(FluidTokenItem.class, CALLS_REAL_METHODS)) {
            fluids.when(() -> FluidTokenItem.token(any(FluidStack.class)))
                    .thenReturn(new ItemStack(Items.WATER_BUCKET));
            assertTrue(handler.canHandle(recipe));
            assertTrue(handler.supportsIntermediateProjection(recipe));
            assertFalse(handler.supportsIntermediateProjection(recipe));
        }
    }
}
