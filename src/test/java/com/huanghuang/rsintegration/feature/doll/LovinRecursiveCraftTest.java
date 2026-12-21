package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.execution.RecursiveCraftSucceededEvent;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.runtime.CraftProductionHistory;
import com.huanghuang.rsintegration.crafting.runtime.FlatCraftExecutor;
import com.huanghuang.rsintegration.mods.avaritia.CraftingTableBatchDelegate;
import com.huanghuang.rsintegration.mods.vanilla.CookingMachineFamily;
import com.huanghuang.rsintegration.mods.vanilla.VanillaMachineRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.huanghuang.rsintegration.util.CraftLogContext;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CookingBookCategory;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.SmokingRecipe;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;

/** 不装勇3也能跑。原版替身保持配方格位与数量，执行器、产出历史和奖励判定用真实实现。 */
class LovinRecursiveCraftTest extends BootstrapTest {
    @BeforeAll static void init() { RsiTestKit.initModConfigs(); }

    @Test void onlyNewlyCraftedIntermediatesQualifyEvenWhenEveryPieceIsConsumed() {
        var env = RsiTestKit.mockEnv();
        when(env.server().getTickCount()).thenReturn(1);
        var first = ResourceLocation.parse("crafttweaker:born_in_chaos_v1.excessflyswattericon.yuusha.1");
        var last = RsiTestKit.id("eight_ingredients");
        var grid = NonNullList.withSize(9, Ingredient.of(Items.GOLD_INGOT));
        for (int i : new int[]{0, 2, 6, 8}) grid.set(i, Ingredient.of(Items.IRON_INGOT));
        grid.set(4, Ingredient.of(Items.DIAMOND));
        ItemStack food = new ItemStack(Items.RABBIT_HIDE, 4);
        ShapedRecipe producer = new ShapedRecipe(first, "", CraftingBookCategory.MISC, 3, 3, grid, food);
        var ring = NonNullList.withSize(9, Ingredient.of(Items.RABBIT_HIDE));
        ring.set(4, Ingredient.of(Items.STICK));
        ItemStack output = new ItemStack(Items.LEATHER, 2);
        ShapedRecipe downstream = new ShapedRecipe(last, "", CraftingBookCategory.MISC, 3, 3, ring, output);
        doReturn(Optional.of(producer)).when(env.recipes()).byKey(first);
        doReturn(Optional.of(downstream)).when(env.recipes()).byKey(last);
        var foodKey = IntegrationResourceKey.item(food);
        for (boolean produce : new boolean[]{true, false}) {
            var inventory = new ArrayList<ItemStack>();
            inventory.add(new ItemStack(Items.STICK));
            var history = new CraftProductionHistory();
            var host = new FlatCraftExecutor.Host() {
                @Override public void onMissing(Ingredient ingredient, ResourceLocation stepId) {
                    fail("Missing ingredient for " + stepId);
                }
                @Override public void onCrafted(ItemStack stack, long amount) {
                    history.record(stack, amount);
                }
            };
            var ctx = new FlatCraftExecutor.Context(env.level(), CraftLogContext.create(env.playerId(), last),
                    last, output, host);
            if (produce) {
                inventory.add(new ItemStack(Items.IRON_INGOT, 8));
                inventory.add(new ItemStack(Items.GOLD_INGOT, 8));
                inventory.add(new ItemStack(Items.DIAMOND, 2));
                assertTrue(FlatCraftExecutor.execute(step(first, 2), env.player(), inventory, ctx));
            } else {
                inventory.add(new ItemStack(Items.RABBIT_HIDE, 8));
            }
            assertTrue(FlatCraftExecutor.execute(step(last, 1), env.player(), inventory, ctx));
            assertFalse(inventory.stream().anyMatch(s -> s.is(Items.RABBIT_HIDE)));
            var event = new RecursiveCraftSucceededEvent(env.player(), UUID.randomUUID(), history.snapshot());
            var finalKey = IntegrationResourceKey.item(output);
            assertEquals(produce ? Map.of(foodKey, 8L, finalKey, 2L) : Map.of(finalKey, 2L), event.producedItems());
            var progress = new LovinProgress(new CompoundTag());
            assertEquals(produce, LovinService.recordProducts(progress, event.producedItems(), foodKey.id()::equals));
            assertEquals(produce, progress.pending());
            assertFalse(LovinService.recordProducts(progress, event.producedItems(), foodKey.id()::equals));
        }
    }

    private static ResolutionStep step(ResourceLocation id, int count) {
        return new ResolutionStep(id, ModType.GENERIC, ResourceLocation.parse("minecraft:crafting"),
                List.of(), List.of(), false, count);
    }

    @Test void smokingRecipeBindsSmokerAndKeepsOneSharedInputSlot() {
        var recipe = new SmokingRecipe(ResourceLocation.parse("crockpot:smoking/yuusha_maggot_1"), "",
                CookingBookCategory.FOOD, Ingredient.of(Items.BEEF), new ItemStack(Items.COOKED_BEEF), 1F, 100);
        var handler = new VanillaMachineRecipeHandler();
        assertTrue(handler.canHandle(recipe));
        assertTrue(handler.supportsFixedBranchPlanning(recipe));
        assertEquals(Map.of(0, MachineSlotBinding.SHARED_BUFFER), handler.machineSlotBindings(recipe));
        assertTrue(CookingMachineFamily.fromRecipe(recipe).matches(Blocks.SMOKER));
        assertFalse(CookingMachineFamily.fromRecipe(recipe).matches(Blocks.FURNACE));
    }

    @Test void extremeLayoutKeepsAllFourBlankCornersAndFiveCoreSlots() {
        var rows = List.of(" ACFGFCA ", "AGEHBHEGA", "CEIDBDIEC", "FHDIJIDHF", "GBBJJJBBG",
                "FHDIJIDHF", "CEIDBDIEC", "AGEHBHEGA", " ACFGFCA ");
        var ingredients = String.join("", rows).chars().mapToObj(c -> switch (c) {
            case ' ' -> Ingredient.EMPTY;
            case 'J' -> Ingredient.of(Items.DIAMOND);
            default -> Ingredient.of(Items.RABBIT_HIDE);
        }).toList();
        var slots = CraftingTableBatchDelegate.fixedSlotLayout(ingredients);
        assertEquals(81, slots.size());
        assertEquals(77, slots.stream().filter(s -> !s.isEmpty()).count());
        for (int i : new int[]{0, 8, 72, 80}) assertTrue(slots.get(i).isEmpty());
        for (int i : new int[]{31, 39, 40, 41, 49}) assertTrue(slots.get(i).ingredient().test(new ItemStack(Items.DIAMOND)));
        assertEquals(4, CraftingTableBatchDelegate.machineTierFromBindingKey("avaritia:extreme_crafting_table"));
    }
}
