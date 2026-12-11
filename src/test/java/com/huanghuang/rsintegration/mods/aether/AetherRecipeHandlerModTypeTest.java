package com.huanghuang.rsintegration.mods.aether;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.core.NonNullList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class AetherRecipeHandlerModTypeTest extends BootstrapTest {
    @BeforeAll
    static void registerTypes() {
        AetherRSModule.INSTANCE.registerModType();
    }

    @Test
    void registeredRecipeTypesResolveToConcreteMachines() {
        assertMachineType("freezing", "aether_freezer");
        assertMachineType("incubation", "aether_incubator");
        assertMachineType("enchanting", "aether_altar");
        assertMachineType("repairing", "aether_altar");
    }

    @Test
    void unknownRecipeTypesKeepTheFamilyFallback() {
        assertNull(AetherRecipeHandler.machineTypeForRecipeType(new ResourceLocation("test", "freezing")));
        assertNull(AetherRecipeHandler.machineTypeForRecipeType(new ResourceLocation("aether", "unknown")));
        assertEquals("aether", new AetherRecipeHandler().modType(mock(Recipe.class)).id());
    }

    @Test
    void repairUsesAnExistingShieldAndDoesNotHideTheNewShieldRecipe() {
        var handler = new AetherRecipeHandler();
        var repair = new AltarRepairRecipe();
        assertFalse(handler.indexPrimaryOutput(repair));
        assertTrue(handler.usesFrozenTerminalPrefix(repair));

        var shield = ImmutableRecipeGraphProjector.material(new ItemStack(Items.SHIELD), false);
        var plank = ImmutableRecipeGraphProjector.material(new ItemStack(Items.OAK_PLANKS), false);
        var forge = new RecipeNode(new ResourceLocation("test", "new_shield"), shield, 1,
                List.of(new IngredientRef(List.of(plank), 1)));
        var graph = new ImmutableRecipeGraph(Map.of(shield, List.of(forge)));
        var ports = handler.freezeTerminalInputs(repair,
                List.of(new ScaledIngredientSpec(Ingredient.of(Items.SHIELD), 1, InputConsumption.consumed())), 1);
        assertNotNull(ports);
        assertFalse(PureRecipePlanner.resolve(graph, Map.of(plank, 1), ports, 16).feasible());
        assertTrue(PureRecipePlanner.resolve(graph, Map.of(shield, 1), ports, 16).feasible());
        var newlyForged = PureRecipePlanner.resolve(graph, Map.of(plank, 1),
                List.of(new IngredientRef(List.of(shield), 1)), 16);
        assertTrue(newlyForged.feasible());
        assertEquals(List.of(forge.recipeId()), newlyForged.steps().stream()
                .map(PureRecipePlanner.PlannedStep::recipeId).toList());
    }

    private static final class AltarRepairRecipe extends ShapelessRecipe {
        AltarRepairRecipe() {
            super(new ResourceLocation("test", "repair_shield"), "", CraftingBookCategory.MISC,
                    new ItemStack(Items.SHIELD), NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.SHIELD)));
        }
    }

    private static void assertMachineType(String recipeType, String expectedMachine) {
        ModType machine = AetherRecipeHandler.machineTypeForRecipeType(new ResourceLocation("aether", recipeType));
        assertEquals(expectedMachine, machine.id());
    }
}
