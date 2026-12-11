package com.huanghuang.rsintegration.mods.wizardsreborn;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanValidator;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Nested;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;

class WRRecipeProjectionTest extends BootstrapTest {
    private final WRRecipeHandler handler = new WRRecipeHandler();

    @Nested
    class Crystallizer {
        @Test
        void fixedOutputCanSupplyAParentRecipeAndCountsRepeatedInputs() {
            var crystallizer = new WissenCrystallizerRecipe(new ItemStack(Items.AMETHYST_SHARD), false, false);
            assertTrue(handler.supportsBackgroundPlanning(crystallizer));
            var crystal = ImmutableRecipeGraphProjector.projectRecipe(crystallizer.getId(),
                    handler.getResultItem(crystallizer, RegistryAccess.EMPTY), handler.getIngredients(crystallizer),
                    "wizards_reborn", new ResourceLocation("wizards_reborn", "wissen_crystallizer"));
            assertNotNull(crystal);
            var result = material(Items.EMERALD);
            var target = new RecipeNode(new ResourceLocation("test", "uses_crystal"), result, 1,
                    List.of(new IngredientRef(List.of(crystal.output()), 1)));
            var graph = new ImmutableRecipeGraph(Map.of(crystal.output(), List.of(crystal), result, List.of(target)));
            var roots = List.of(new IngredientRef(List.of(result), 1));
            var enough = Map.of(material(Items.ROTTEN_FLESH), 1, material(Items.CHERRY_SAPLING), 4);
            var plan = PureRecipePlanner.resolve(graph, enough, roots, 32);
            assertTrue(plan.feasible(), plan.toString());
            assertEquals(List.of(crystal.recipeId(), target.recipeId()),
                    plan.steps().stream().map(PureRecipePlanner.PlannedStep::recipeId).toList());
            assertFalse(PureRecipePlanner.resolve(graph,
                    Map.of(material(Items.ROTTEN_FLESH), 1, material(Items.CHERRY_SAPLING), 3), roots, 32).feasible());
        }

        @Test
        void recipesThatDependOnInputNbtRemainOutsideTheStaticGraph() {
            var output = new ItemStack(Items.AMETHYST_SHARD);
            assertFalse(handler.supportsBackgroundPlanning(new WissenCrystallizerRecipe(output, true, false)));
            assertFalse(handler.supportsBackgroundPlanning(new WissenCrystallizerRecipe(output, false, true)));
            assertFalse(handler.supportsBackgroundPlanning(new WissenCrystallizerRecipe(ItemStack.EMPTY, false, false)));
        }
    }

    @Test
    void staticIteratorOutputCanBeExpandedAsAnIntermediate() {
        ArcaneIteratorRecipe recipe = new ArcaneIteratorRecipe(
                new ItemStack(Items.DIAMOND), false, false);

        assertTrue(handler.supportsBackgroundPlanning(recipe));
        assertEquals(Items.DIAMOND, handler.getResultItem(recipe, RegistryAccess.EMPTY).getItem());
    }

    @Test
    void intermediateCoreExpandsItsGlassAndRepeatedCopyDependencies() {
        ArcaneIteratorRecipe core = new ArcaneIteratorRecipe(
                new ItemStack(Items.DIAMOND), false, false);
        assertTrue(handler.supportsBackgroundPlanning(core));
        RecipeNode coreNode = ImmutableRecipeGraphProjector.projectRecipe(
                core.getId(), handler.getResultItem(core, RegistryAccess.EMPTY),
                handler.getIngredients(core), "wizards_reborn",
                new ResourceLocation("wizards_reborn", "arcane_iterator"), true);
        MaterialRef calx = material(Items.CLAY_BALL);
        MaterialRef fuel = material(Items.COAL);
        MaterialRef glass = material(Items.GLASS);
        MaterialRef lens = material(Items.DIAMOND);
        MaterialRef target = material(Items.EMERALD);
        RecipeNode copy = new RecipeNode(new ResourceLocation("test", "copy_calx"), calx, 2,
                List.of(new IngredientRef(List.of(calx), 1),
                        new IngredientRef(List.of(fuel), 1)));
        RecipeNode glassNode = new RecipeNode(new ResourceLocation("test", "alchemy_glass"),
                glass, 1, List.of(new IngredientRef(List.of(calx), 4)));
        RecipeNode targetNode = new RecipeNode(new ResourceLocation("test", "uses_core"),
                target, 1, List.of(new IngredientRef(List.of(lens), 1)));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                calx, List.of(copy), glass, List.of(glassNode),
                lens, List.of(coreNode), target, List.of(targetNode)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(calx, 1, fuel, 4),
                List.of(new IngredientRef(List.of(target), 1)), 32);

        assertTrue(result.feasible(), result.toString());
        assertTrue(result.steps().stream().anyMatch(step -> step.recipeId().equals(core.getId())));
        assertTrue(result.steps().stream().anyMatch(step -> step.recipeId().equals(glassNode.recipeId())));
        assertEquals(4, result.steps().stream()
                .filter(step -> step.recipeId().equals(copy.recipeId()))
                .mapToLong(PureRecipePlanner.PlannedStep::batches).sum());
        CraftPlanGraph execution = PurePlanGraphAdapter.toOutputGraph(result, Map.of(
                new StackKey(Items.CLAY_BALL, null), 1L,
                new StackKey(Items.COAL, null), 4L));
        CraftPlanValidator.validate(execution);
        assertTrue(execution.unresolvedDemands().isEmpty());
        assertTrue(execution.rootDemands().stream()
                .allMatch(root -> root.unresolvedQuantity() == 0));
        assertTrue(execution.nodes().stream().anyMatch(node ->
                node.recipeId().equals(core.getId()) && node.modTypeId().equals("wizards_reborn")));
    }

    @Test
    void runtimeEnchantmentAndRitualOutputsRemainOutsideTheStaticGraph() {
        assertFalse(handler.supportsBackgroundPlanning(
                new ArcaneIteratorRecipe(new ItemStack(Items.ENCHANTED_BOOK), true, false)));
        assertFalse(handler.supportsBackgroundPlanning(
                new ArcaneIteratorRecipe(new ItemStack(Items.ENCHANTED_BOOK), false, true)));
        assertFalse(handler.supportsBackgroundPlanning(
                new ArcaneIteratorRecipe(ItemStack.EMPTY, false, false)));
        assertFalse(handler.supportsBackgroundPlanning(new ShapelessRecipe(
                new ResourceLocation("wizards_reborn", "crystal_ritual/test"), "",
                CraftingBookCategory.MISC, new ItemStack(Items.DIAMOND),
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.IRON_INGOT)))));
    }

    @Test
    void plannedIteratorBindsEveryLevelAndOnlyConsumesTheRequiredPredecessor() {
        var recipe = new ArcaneIteratorRecipe(new ItemStack(Items.ENCHANTED_BOOK), true, false);
        var one = WRRecipeHandler.buildEnchantedBookOutput(recipe, 1);
        var two = WRRecipeHandler.buildEnchantedBookOutput(recipe, 2);
        var three = WRRecipeHandler.buildEnchantedBookOutput(recipe, 3);
        var frozen = WRIteratorTarget.freeze(recipe, three, true);
        assertEquals(2, frozen.candidates().size());
        assertTrue(frozen.terminalInputs().get(0).ingredient().test(two));
        assertFalse(frozen.terminalInputs().get(0).ingredient().test(one));
        assertFalse(WRIteratorTarget.center(recipe, 3).test(new ItemStack(Items.BOOK)));
        assertNull(WRIteratorTarget.freeze(recipe,
                new ItemStack(Items.ENCHANTED_BOOK), true));

        var root = ImmutableRecipeGraphProjector.projectRecipe(recipe, three, frozen.terminalInputs(),
                "wizards_reborn", recipe.getId()).withBoundExecutionOutput();
        var graph = ImmutableRecipeGraphProjector.captureDynamicTarget(
                new ImmutableRecipeGraph(Map.of()), root, frozen.candidates());
        var blank = ImmutableRecipeGraphProjector.material(new ItemStack(Items.BOOK), false);
        var exactTwo = ImmutableRecipeGraphProjector.material(two, true);
        var exactThree = ImmutableRecipeGraphProjector.material(three, true);
        var glass = material(Items.GLASS);
        var clay = material(Items.CLAY_BALL);
        var demand = List.of(new IngredientRef(List.of(exactThree), 1));
        var fromBlank = PureRecipePlanner.resolve(graph, Map.of(blank, 1, glass, 3, clay, 3), demand, 32);
        assertTrue(fromBlank.feasible(), fromBlank.toString());
        assertEquals(3, fromBlank.steps().size());
        var replay = PurePlanGraphAdapter.toOutputGraph(fromBlank, Map.of(
                new StackKey(Items.BOOK, null), 1L,
                new StackKey(Items.GLASS, null), 3L,
                new StackKey(Items.CLAY_BALL, null), 3L));
        CraftPlanValidator.validate(replay);
        assertEquals(List.of(one, two, three).stream().map(ItemStack::getTag).toList(),
                replay.topologicalOrder().stream().map(replay.nodesById()::get)
                        .map(node -> node.syntheticOutput().getTag()).toList());

        var fromTwo = PureRecipePlanner.resolve(graph, Map.of(exactTwo, 1, glass, 1, clay, 1), demand, 32);
        assertTrue(fromTwo.feasible(), fromTwo.toString());
        assertEquals(1, fromTwo.steps().size());
        assertFalse(PureRecipePlanner.resolve(graph, Map.of(blank, 1, glass, 2, clay, 2), demand, 32)
                .feasible());
    }

    public static final class ArcaneIteratorRecipe extends ShapelessRecipe {
        private final ItemStack output;
        private final boolean enchantment;
        private final boolean arcaneEnchantment;

        ArcaneIteratorRecipe(ItemStack output, boolean enchantment, boolean arcaneEnchantment) {
            super(new ResourceLocation("wizards_reborn", "arcane_iterator/arcanum_lens"), "",
                    CraftingBookCategory.MISC, output,
                    NonNullList.of(Ingredient.EMPTY,
                            Ingredient.of(Items.GLASS), Ingredient.of(Items.CLAY_BALL)));
            this.output = output;
            this.enchantment = enchantment;
            this.arcaneEnchantment = arcaneEnchantment;
        }

        public Enchantment getEnchantment() { return Enchantments.BLOCK_EFFICIENCY; }

        public boolean hasEnchantment() {
            return enchantment;
        }

        public boolean hasArcaneEnchantment() {
            return arcaneEnchantment;
        }
    }

    public static final class WissenCrystallizerRecipe extends ShapelessRecipe {
        private final boolean nbtCrystal;
        private final boolean saveNbt;

        WissenCrystallizerRecipe(ItemStack output, boolean nbtCrystal, boolean saveNbt) {
            super(new ResourceLocation("wizards_reborn", "wissen_crystallizer/test"), "",
                    CraftingBookCategory.MISC, output,
                    NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.ROTTEN_FLESH),
                            Ingredient.of(Items.CHERRY_SAPLING), Ingredient.of(Items.CHERRY_SAPLING),
                            Ingredient.of(Items.CHERRY_SAPLING), Ingredient.of(Items.CHERRY_SAPLING)));
            this.nbtCrystal = nbtCrystal;
            this.saveNbt = saveNbt;
        }

        public boolean getIsNBTCrystal() { return nbtCrystal; }
        public boolean getIsSaveNBT() { return saveNbt; }
    }

    private static MaterialRef material(Item item) {
        return new MaterialRef(BuiltInRegistries.ITEM.getKey(item), "");
    }
}
