package com.huanghuang.rsintegration.feature.doll;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.crafting.recipe.ops.CraftingGridOperations;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LovinGateTest extends BootstrapTest {
    @Test void needsEnabledYuushaAndTheSameRegisteredSpecialtyInTheTag() {
        assertFalse(LovinGate.allowed(false, true, 8191, 8191));
        assertFalse(LovinGate.allowed(true, false, 8191, 8191));
        assertFalse(LovinGate.allowed(true, true, 8191, 0));
        assertFalse(LovinGate.allowed(true, true, 8191, 1));
        assertFalse(LovinGate.allowed(true, true, 3, 5));
        for (int bit = 1; bit < 13; bit++) {
            assertTrue(LovinGate.allowed(true, true, 1 << bit, 1 << bit));
        }
    }

    @Test void optionalFoodBranchesDoNotLowerAwakeningThreshold() {
        int partial = LovinGate.mask(Set.of(LovinFood.IDS.get(2), LovinFood.IDS.get(12))::contains);
        assertEquals(0x1004, partial);
        assertFalse(new LovinCondition(0, false, false).hasFood(partial));
        assertTrue(new LovinCondition(12, false, false).hasFood(partial));
        assertFalse(new LovinCondition(-2, false, false).hasFood(0x1000));
        assertTrue(new LovinCondition(-2, false, false).hasFood(4));
        assertFalse(new LovinCondition(-3, false, false).hasFood(4));
        assertTrue(new LovinCondition(-3, false, false).hasFood(partial));
        assertFalse(new LovinCondition(-4, false, false).hasFood(0x1ffe));
        assertTrue(new LovinCondition(-4, false, false).hasFood(0x1fff));
    }

    @Test void defaultTagOnlyContainsOptionalExternalItemsAndRecipeIsConditional() throws IOException {
        var values = data("tags/items/maggots").getAsJsonArray("values");
        assertEquals(13, values.size());
        for (int i = 0; i < values.size(); i++) {
            var entry = values.get(i).getAsJsonObject();
            assertFalse(entry.get("required").getAsBoolean());
            assertEquals(LovinFood.IDS.get(i).toString(), entry.get("id").getAsString());
        }
        var recipe = data("recipes/lovin_doll");
        assertEquals("rs_integration:lovin_doll", recipe.get("type").getAsString());
        var conditions = recipe.getAsJsonArray("conditions");
        assertEquals("yuusha", conditions.get(0).getAsJsonObject().get("modid").getAsString());
        var serializer = new LovinCondition.Serializer();
        assertEquals(serializer.getID().toString(), conditions.get(1).getAsJsonObject().get("type").getAsString());
        assertEquals(new LovinCondition(-1, false, false), serializer.read(conditions.get(1).getAsJsonObject()));
    }

    @Test void mixedRingConsumesOriginalAndCachedRecipeStopsOnDisable() {
        var id = ResourceLocation.fromNamespaceAndPath("rs_integration", "lovin_doll");
        var recipe = new LovinCopyRecipe(id, Items.TOTEM_OF_UNDYING, false);
        var remote = new LovinCopyRecipe(id, Items.TOTEM_OF_UNDYING, true);
        var grid = mock(CraftingContainer.class);
        when(grid.getWidth()).thenReturn(3);
        when(grid.getHeight()).thenReturn(3);
        var original = new ItemStack(Items.TOTEM_OF_UNDYING).setHoverName(Component.literal("Mini"));
        var first = new ItemStack(Items.APPLE);
        var second = new ItemStack(Items.BREAD);
        for (int i = 0; i < 9; i++) when(grid.getItem(i)).thenReturn(i == 4 ? original : i % 2 == 0 ? first : second);
        try (var gate = mockStatic(LovinGate.class)) {
            gate.when(() -> LovinGate.tagged(first)).thenReturn(true);
            gate.when(() -> LovinGate.tagged(second)).thenReturn(true);
            gate.when(LovinGate::active).thenReturn(true);
            assertTrue(recipe.matches(grid, null));
            assertFalse(remote.matches(grid, null));
            assertEquals(2, remote.getResultItem(RegistryAccess.EMPTY).getCount());
            assertTrue(remote.assemble(grid, RegistryAccess.EMPTY).isEmpty());
            var copy = recipe.assemble(grid, RegistryAccess.EMPTY);
            assertEquals(2, copy.getCount());
            assertFalse(copy.hasTag());
            gate.when(LovinGate::active).thenReturn(false);
            gate.when(LovinGate::clientActive).thenReturn(true);
            assertTrue(remote.matches(grid, null));
            assertFalse(recipe.matches(grid, null));
            assertTrue(recipe.assemble(grid, RegistryAccess.EMPTY).isEmpty());
            assertTrue(recipe.getResultItem(RegistryAccess.EMPTY).isEmpty());
            gate.when(LovinGate::active).thenReturn(true);
            when(grid.getItem(4)).thenReturn(first);
            assertFalse(recipe.matches(grid, null));
            when(grid.getItem(4)).thenReturn(original);
            gate.when(() -> LovinGate.tagged(second)).thenReturn(false);
            assertFalse(recipe.matches(grid, null));
            assertTrue(recipe.assemble(grid, RegistryAccess.EMPTY).isEmpty());
        }
    }

    @Test void recursiveWorkbenchAlsoRejectsDisabledCachedCopy() {
        var recipe = new LovinCopyRecipe(ResourceLocation.fromNamespaceAndPath("rs_integration", "lovin_doll"),
                Items.STICK, false);
        var level = mock(Level.class);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        ItemStack[] ingredients = new ItemStack[9];
        for (int i = 0; i < 9; i++) ingredients[i] = new ItemStack(i == 4 ? Items.STICK : Items.APPLE);
        try (var gate = mockStatic(LovinGate.class)) {
            gate.when(LovinGate::active).thenReturn(true);
            gate.when(() -> LovinGate.tagged(any(ItemStack.class)))
                    .thenAnswer(call -> call.getArgument(0, ItemStack.class).is(Items.APPLE));
            assertEquals(2, CraftingGridOperations.assembleMatchingCraftingOutput(recipe, ingredients, level).getCount());
            gate.when(LovinGate::active).thenReturn(false);
            assertTrue(CraftingGridOperations.assembleMatchingCraftingOutput(recipe, ingredients, level).isEmpty());
        }
    }

    private static JsonObject data(String path) throws IOException {
        try (var stream = LovinGateTest.class.getResourceAsStream("/data/rs_integration/" + path + ".json")) {
            assertNotNull(stream);
            return JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
}
