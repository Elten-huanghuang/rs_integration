package com.huanghuang.rsintegration.mods.untileternity;

import com.carrot123.until_eternity.recipe.EndCraftingIngredient;
import com.carrot123.until_eternity.recipe.EndCraftingRecipe;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext.ReservedMaterial;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

class EndCraftingBatchDelegateTest extends BootstrapTest {
    @Test
    void drawnBowLayoutPreservesTrailingEmptyCellsInChainDispatch() throws ReflectiveOperationException {
        // 使用问题配方的实际形状，以原版物品代替未注册的第三方物品。
        String pattern = "  Z  " + " ABA " + "ZPDPZ" + " AEA " + "  Z  ";
        Map<Character, Item> items = Map.of('A', Items.AMETHYST_SHARD, 'B', Items.BOW, 'D', Items.DIAMOND,
                'E', Items.NETHERITE_INGOT, 'P', Items.PURPUR_BLOCK, 'Z', Items.EMERALD);
        List<EndCraftingIngredient> ingredients = pattern.chars()
                .mapToObj(c -> c == ' ' ? EndCraftingIngredient.EMPTY
                        : new EndCraftingIngredient(Ingredient.of(items.get((char) c)), null)).toList();
        ItemStack expected = new ItemStack(Items.PRISMARINE_CRYSTALS);
        var recipe = new EndCraftingRecipe(ResourceLocation.parse("until_eternity:end/crystal_of_drawn_bow"),
                5, 5, ingredients, expected);
        var delegate = spy(new EndCraftingBatchDelegate());
        var player = mock(ServerPlayer.class);
        var level = mock(ServerLevel.class);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        doReturn(true).when(delegate).validateExecutionContext(player);
        set(delegate, "level", level);
        set(delegate, "recipe", recipe);
        set(delegate, "specs", new EndCraftingRecipeHandler().getIngredients(recipe));
        var plan = delegate.materialPlan();
        List<ReservedMaterial> reserved = plan.entries().stream().map(entry -> {
            ItemStack material = new ItemStack(items.get(pattern.charAt(entry.inputSlot())));
            if (material.is(Items.BOW)) material.getOrCreateTag().putString("source", "previous_step");
            return new ReservedMaterial(entry.id(), material);
        }).toList();
        var context = OperationStartContext.chainReserved(player, mock(ExtractionLedger.class), plan, reserved, null);
        assertEquals(23, context.inputSlots().size());
        assertTrue(context.inputSlots(25).get(24).isEmpty());

        assertTrue(delegate.start(context), delegate::lastStartFailureDetail);
        var result = delegate.outputSource().collectFinal(player).stacks();
        assertEquals(1, result.size());
        assertTrue(ItemStack.matches(expected, result.get(0)));
        assertTrue(delegate.outputSource().collectFinal(player).stacks().isEmpty());
    }

    private static void set(EndCraftingBatchDelegate delegate, String name, Object value)
            throws ReflectiveOperationException {
        var field = EndCraftingBatchDelegate.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(delegate, value);
    }
}
