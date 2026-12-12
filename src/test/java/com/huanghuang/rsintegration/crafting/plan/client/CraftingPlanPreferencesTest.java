package com.huanghuang.rsintegration.crafting.plan.client;

import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.client.recipe.screen.JeiCraftingPlanContext;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.tree.JeiSubtreeBuilder;
import com.huanghuang.rsintegration.crafting.ui.ClientPlanningPreferences;
import com.huanghuang.rsintegration.crafting.ui.CraftingPlanPreferences;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.fml.ModList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class CraftingPlanPreferencesTest extends BootstrapTest {

    @TempDir
    Path directory;

    @Test
    void backpackChoiceSurvivesReopeningAndTemporaryPreparationMode() {
        RsiTestKit.initModConfigs();
        Path file = directory.resolve("crafting_plan.json");
        var plan = new PlanResponse(false, "", new ItemStack(Items.PISTON), List.of(),
                Map.of(), List.of(), "minecraft:piston");
        var game = mock(Minecraft.class);
        RsiTestKit.setField(game, "font", mock(Font.class));
        var mods = mock(ModList.class);
        when(mods.isLoaded("refinedstorage")).thenReturn(true);
        try (var games = mockStatic(Minecraft.class); var lists = mockStatic(ModList.class);
             var paths = mockStatic(ClientPlanningPreferences.class); var jei = mockStatic(JeiSubtreeBuilder.class)) {
            games.when(Minecraft::getInstance).thenReturn(game);
            lists.when(ModList::get).thenReturn(mods);
            paths.when(ClientPlanningPreferences::preferencesPath).thenReturn(directory.resolve("startup.json"));
            CraftingPlanScreen.registerNavigation();
            paths.when(ClientPlanningPreferences::preferencesPath).thenReturn(file);
            var first = new CraftingPlanScreen(plan, 1);
            assertFalse(first.buildOrderControls().destToPlayer());
            first.buildOrderControls().toggleDest().run();
            assertEquals(OutputDestination.PLAYER_INVENTORY, CraftingPlanPreferences.loadOutputDestination(file));
            JeiCraftingPlanContext.INSTANCE.clear();

            var next = new CraftingPlanScreen(plan, 2);
            assertTrue(next.buildOrderControls().destToPlayer());
            next.buildOrderControls().toggleMode().run();
            assertFalse(next.buildOrderControls().destToPlayer());
            next.buildOrderControls().toggleDest().run();
            assertEquals(OutputDestination.PLAYER_INVENTORY, CraftingPlanPreferences.loadOutputDestination(file));
            assertTrue(new CraftingPlanScreen(plan, 3).buildOrderControls().destToPlayer());
            next.buildOrderControls().toggleMode().run();
            assertTrue(next.buildOrderControls().destToPlayer());
            next.buildOrderControls().toggleDest().run();
            assertFalse(new CraftingPlanScreen(plan, 4).buildOrderControls().destToPlayer());
        } finally {
            JeiCraftingPlanContext.INSTANCE.clear();
        }
    }

    @Test
    void changingDestinationPreservesUnavailableModIngredients() throws Exception {
        Path file = directory.resolve("crafting_plan.json");
        Files.writeString(file, """
                {"ingredientChoices":{"slot":{"item":"missing_mod:part","nbt":"{tier:2}"}}}
                """);
        var before = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        assertTrue(CraftingPlanPreferences.saveOutputDestination(file, OutputDestination.PLAYER_INVENTORY));
        var after = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        assertEquals(before.get("ingredientChoices"), after.get("ingredientChoices"));
        assertEquals(OutputDestination.PLAYER_INVENTORY, CraftingPlanPreferences.loadOutputDestination(file));
    }

    @Test
    void unrelatedInvalidRecipeSectionCannotResetBackpackOnReload() throws Exception {
        Path file = directory.resolve("crafting_plan.json");
        Files.writeString(file, """
                {"outputDestination":"PLAYER_INVENTORY","recipeChoices":[],"excludedRecipes":["minecraft:stick"]}
                """);
        assertEquals(OutputDestination.PLAYER_INVENTORY, CraftingPlanPreferences.loadOutputDestination(file));
        assertTrue(CraftingPlanPreferences.saveMaterialSources(file, MaterialSourceSelection.ALL));
        var reopened = CraftingPlanPreferences.load(file);
        assertEquals(OutputDestination.PLAYER_INVENTORY, reopened.outputDestination());
        assertEquals(Set.of("minecraft:stick"), reopened.excludedRecipes());
    }

    @Test
    void materialSourcesDefaultToAllAndSurviveOtherPreferenceChanges() throws Exception {
        Path file = directory.resolve("sources.json");
        assertEquals(MaterialSourceSelection.ALL, CraftingPlanPreferences.load(file).materialSources());
        Files.writeString(file, "{\"outputDestination\":\"PLAYER_INVENTORY\"}");
        assertEquals(MaterialSourceSelection.ALL, CraftingPlanPreferences.load(file).materialSources());
        for (int mask = 0; mask < 8; mask++) {
            MaterialSourceSelection sources = MaterialSourceSelection.fromMask(mask);
            assertTrue(CraftingPlanPreferences.saveMaterialSources(file, sources));
            assertTrue(CraftingPlanPreferences.saveOutputDestination(file, OutputDestination.RS_NETWORK));
            assertTrue(CraftingPlanPreferences.saveRecipeChoice(file, "minecraft:stone", "minecraft:stone"));
            assertTrue(CraftingPlanPreferences.saveIngredientChoice(file, "test", new ItemStack(Items.STONE)));
            assertTrue(CraftingPlanPreferences.setExcluded(file, "minecraft:stone", true));
            var loaded = CraftingPlanPreferences.load(file);
            assertEquals(sources, loaded.materialSources());
            assertEquals(sources, loaded.toPlanningPreferences().materialSources());
            assertFalse(loaded.recipeChoices().isEmpty());
        }
    }

    @Test
    void missingPreferenceDefaultsToRsNetwork() {
        assertEquals(OutputDestination.RS_NETWORK,
                CraftingPlanPreferences.loadOutputDestination(
                        directory.resolve("missing.json")));
    }

    @Test
    void malformedOrUnknownPreferenceDefaultsToRsNetwork() throws Exception {
        Path path = directory.resolve("crafting_plan.json");
        Files.writeString(path, "{not-json", StandardCharsets.UTF_8);
        assertEquals(OutputDestination.RS_NETWORK,
                CraftingPlanPreferences.loadOutputDestination(path));

        Files.writeString(path, "{\"outputDestination\":\"UNKNOWN\"}",
                StandardCharsets.UTF_8);
        assertEquals(OutputDestination.RS_NETWORK,
                CraftingPlanPreferences.loadOutputDestination(path));
    }

    @Test
    void preservesRecipeChoicesAndExclusionsWhenSavingOutputDestination() {
        Path file = directory.resolve("crafting_plan.json");
        assertTrue(CraftingPlanPreferences.save(file,
                new CraftingPlanPreferences.Snapshot(OutputDestination.RS_NETWORK,
                        Map.of("minecraft:oak_planks",
                                new RecipeChoice.Normal(new ResourceLocation(
                                        "minecraft", "oak_planks"))),
                        Map.of(),
                        Set.of("minecraft:oak_planks"))));

        assertTrue(CraftingPlanPreferences.saveOutputDestination(
                file, OutputDestination.PLAYER_INVENTORY));
        CraftingPlanPreferences.Snapshot loaded = CraftingPlanPreferences.load(file);

        assertEquals(OutputDestination.PLAYER_INVENTORY, loaded.outputDestination());
        assertEquals(new RecipeChoice.Normal(new ResourceLocation(
                        "minecraft", "oak_planks")),
                loaded.recipeChoices().get("minecraft:oak_planks"));
        assertTrue(loaded.excludedRecipes().contains("minecraft:oak_planks"));
    }

    @Test
    void canSetAndClearAResourceRecipeChoice() {
        Path file = directory.resolve("crafting_plan.json");
        String key = "rs_integration:stack/test";

        assertTrue(CraftingPlanPreferences.saveRecipeChoice(
                file, key, RecipeChoice.NoRecipe.INSTANCE));
        assertEquals(RecipeChoice.NoRecipe.INSTANCE,
                CraftingPlanPreferences.load(file).recipeChoices().get(key));

        assertTrue(CraftingPlanPreferences.saveRecipeChoice(file, key, (RecipeChoice) null));
        assertFalse(CraftingPlanPreferences.load(file).recipeChoices().containsKey(key));
    }

    @Test
    void ingredientChoicePreservesNbtAndCanBeCleared() {
        Path file = directory.resolve("crafting_plan.json");
        String key = "minecraft:oak_planks#slot";
        ItemStack chosen = new ItemStack(Items.OAK_LOG);
        chosen.getOrCreateTag().putString("variant", "fine");

        assertTrue(CraftingPlanPreferences.saveIngredientChoice(file, key, chosen));
        ItemStack loaded = CraftingPlanPreferences.load(file)
                .ingredientChoices().get(key);
        assertTrue(ItemStack.isSameItemSameTags(chosen, loaded));

        assertTrue(CraftingPlanPreferences.saveIngredientChoice(file, key, null));
        assertFalse(CraftingPlanPreferences.load(file).ingredientChoices().containsKey(key));
    }

    @Test
    void oldFileWithOnlyOutputDestinationLoadsWithEmptyMaps() throws Exception {
        Path file = directory.resolve("crafting_plan.json");
        Files.writeString(file, """
                {
                  "outputDestination": "PLAYER_INVENTORY"
                }
                """);

        CraftingPlanPreferences.Snapshot loaded = CraftingPlanPreferences.load(file);

        assertEquals(OutputDestination.PLAYER_INVENTORY, loaded.outputDestination());
        assertTrue(loaded.recipeChoices().isEmpty());
        assertTrue(loaded.excludedRecipes().isEmpty());
    }

    @Test
    void legacyConfigPreferenceMigratesToGameDirectory() throws Exception {
        Path legacy = directory.resolve("config/rs_integration/crafting_plan.json");
        Path current = directory.resolve("rs_integration/crafting_plan.json");
        Files.createDirectories(legacy.getParent());
        Files.writeString(legacy, """
                {
                  "outputDestination": "PLAYER_INVENTORY"
                }
                """, StandardCharsets.UTF_8);

        assertTrue(ClientPlanningPreferences.migrateLegacy(legacy, current));
        assertFalse(Files.exists(legacy));
        assertEquals(OutputDestination.PLAYER_INVENTORY,
                CraftingPlanPreferences.load(current).outputDestination());
    }
}
