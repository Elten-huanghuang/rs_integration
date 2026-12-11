package com.huanghuang.rsintegration.crafting;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningApplicationService;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.mods.embers.EreAlchemyRSModule;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.NonNullList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.CraftingRecipe;
import static org.mockito.ArgumentMatchers.any;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class TypedSelfAmplificationTest extends BootstrapTest {

    @BeforeAll
    static void loadConfig() {
        CommentedConfig config = CommentedConfig.inMemory();
        RSIntegrationConfig.SERVER_SPEC.correct(config);
        RSIntegrationConfig.SERVER_SPEC.setConfig(config);
        FMLJavaModLoadingContext context = mock(FMLJavaModLoadingContext.class);
        when(context.getModEventBus()).thenReturn(mock(IEventBus.class));
        try (MockedStatic<FMLJavaModLoadingContext> loading =
                     mockStatic(FMLJavaModLoadingContext.class)) {
            loading.when(FMLJavaModLoadingContext::get).thenReturn(context);
            RSIntegrationMod.modBus().getClass();
        }
        EreAlchemyRSModule.INSTANCE.registerModType();
    }

    @Test
    void immediateBusinessPreparationUsesOnlyTheFrozenWorkbenchPrefix() {
        var recipe = craftingRecipe("immediate_entry", Items.IRON_INGOT, 1, Items.IRON_NUGGET);
        var level = mock(ServerLevel.class);
        var output = new ItemStack(Items.IRON_INGOT);
        var node = ImmutableRecipeGraphProjector.projectCraftingRecipe(recipe, output,
                List.of(new IngredientSpec(Ingredient.of(Items.IRON_NUGGET), 1)));
        assertNotNull(node);
        var graph = new ImmutableRecipeGraph(Map.of(node.output(), List.of(node)));
        try (var projector = mockStatic(ImmutableRecipeGraphProjector.class, CALLS_REAL_METHODS)) {
            projector.when(() -> ImmutableRecipeGraphProjector.capture(level)).thenReturn(graph);
            var missing = new ArrayList<String>();
            var stock = Map.of(new StackKey(Items.IRON_NUGGET, null), 2L);
            var prefix = CraftPlanningApplicationService.planImmediateMaterials(
                    List.of(output.copyWithCount(2)), stock, level, missing);
            assertTrue(missing.isEmpty());
            assertTrue(prefix.nodes().stream().allMatch(nodeInPrefix -> ModType.GENERIC.id().equals(nodeInPrefix.modTypeId())));
            assertEquals(2, prefix.nodes().stream().mapToInt(CraftNode::executions).sum());
            assertTrue(CraftPlanningApplicationService.planImmediateMaterials(
                    List.of(output.copyWithCount(3)), stock, level, missing).nodes().isEmpty());
            assertFalse(missing.isEmpty());
        }
    }

    @Test
    void businessAndDebugEntriesReadFrozenCandidatesAndShortageChain() {
        var recipe = craftingRecipe("entry_compass", Items.COMPASS, 1, Items.IRON_INGOT);
        var indexEntries = Map.of(Items.COMPASS, List.of(new RecipeCatalogEntry(recipe, ModType.GENERIC, ResourceLocation.parse("minecraft:crafting"), false)));
        var level = mock(ServerLevel.class);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        var manager = mock(RecipeManager.class);
        when(level.getRecipeManager()).thenReturn(manager);
        var recipeId = recipe.getId();
        doReturn(Optional.of(recipe)).when(manager).byKey(recipeId);
        var player = mock(ServerPlayer.class);
        when(player.serverLevel()).thenReturn(level);
        var target = Ingredient.of(Items.COMPASS);
        var specs = List.of(new IngredientSpec(target, 1));
        var stock = Map.of(new StackKey(Items.IRON_INGOT, null), 1L);
        var node = ImmutableRecipeGraphProjector.projectCraftingRecipe(recipe,
                new ItemStack(Items.COMPASS), List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1)));
        try (var index = mockStatic(RecipeIndex.class);
             var projector = mockStatic(ImmutableRecipeGraphProjector.class, CALLS_REAL_METHODS)) {
            index.when(() -> RecipeIndex.get(level)).thenReturn(indexEntries);
            projector.when(() -> ImmutableRecipeGraphProjector.capture(level))
                    .thenReturn(new ImmutableRecipeGraph(Map.of(node.output(), List.of(node))));
            var missing = new ArrayList<String>();
            var graph = CraftPlanningApplicationService.planMaterials(
                    specs, stock, level, player, null, missing, 10_000);
            assertTrue(missing.isEmpty());
            assertEquals(List.of(recipe.getId()), graph.nodes().stream().map(CraftNode::recipeId).toList());

            CraftPlanningApplicationService.planMaterials(
                    specs, Map.of(), level, player, null, missing, 10_000);
            assertFalse(missing.isEmpty());

            var trace = CraftPlanningApplicationService.traceCandidates(target, level, player);
            assertEquals(1, trace.size());
            assertEquals(recipe.getId(), trace.get(0).recipeId());
            assertFalse(trace.get(0).skipped(), trace.get(0).reason());
            var debugMissing = new ArrayList<String>();
            var steps = CraftPlanningApplicationService.traceMaterialSteps(target, stock, player, null, debugMissing);
            assertTrue(debugMissing.isEmpty());
            assertEquals(List.of(recipe.getId()), steps.stream().map(step -> step.recipeId()).toList());
        }
    }

    private static CraftingRecipe craftingRecipe(String id, Item output,
                                                  int count, Item... inputs) {
        CraftingRecipe recipe = mock(CraftingRecipe.class);
        when(recipe.getId()).thenReturn(new ResourceLocation("test", id));
        NonNullList<Ingredient> ingredients = NonNullList.create();
        for (var input : inputs) ingredients.add(Ingredient.of(input));
        when(recipe.getIngredients()).thenReturn(ingredients);
        when(recipe.getRemainingItems(any())).thenReturn(NonNullList.create());
        when(recipe.getResultItem(any())).thenReturn(new ItemStack(output, count));
        return recipe;
    }
}
