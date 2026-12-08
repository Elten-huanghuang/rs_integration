package com.huanghuang.rsintegration.mods.farmandcharm.client;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.client.recipe.RecipeTargetPicker;
import com.huanghuang.rsintegration.crafting.batch.BatchCraftNetworkHandler;
import com.huanghuang.rsintegration.crafting.batch.GenericCraftPacket;
import com.huanghuang.rsintegration.crafting.plan.client.ClientPlanningPreferences;
import com.huanghuang.rsintegration.crafting.plan.client.PlanningProgressTracker;
import com.huanghuang.rsintegration.crafting.planning.PlanningRequestIds;
import com.huanghuang.rsintegration.crafting.progress.CraftClientChat;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Recipe;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** 从农家与风情的原生配方书进入 RSI 计划。 */
public final class NativeRecipeBookCrafting {
    private static final String COOKING_POT_RECIPE_CLASS =
            "net.satisfy.farm_and_charm.recipe.CookingPotRecipe";
    private static final String ROASTER_RECIPE_CLASS =
            "net.satisfy.farm_and_charm.recipe.RoasterRecipe";
    private static final Set<String> SUPPORTED_RECIPE_CLASSES = Set.of(
            COOKING_POT_RECIPE_CLASS, ROASTER_RECIPE_CLASS);

    private NativeRecipeBookCrafting() {}

    public static boolean isSupportedRecipe(Recipe<?> recipe) {
        return recipe != null && isSupportedRecipeClass(recipe.getClass().getName());
    }

    static boolean isSupportedRecipeClass(String className) {
        return className != null && SUPPORTED_RECIPE_CLASSES.contains(className);
    }

    /** 与 JEI 和 EMI 共用动态目标判定。 */
    public static void request(Recipe<?> recipe) {
        if (!isSupportedRecipe(recipe)) return;
        ResourceLocation recipeId = recipe.getId();
        if (recipeId == null) return;

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) return;
        var selectable = RecipeTargetPicker.selectableRecipe(recipe, recipeId, minecraft.level.getRecipeManager());
        if (selectable != null) {
            RecipeTargetPicker.preview(selectable, recipeId, null, null, List::of).run();
            return;
        }

        long requestId = PlanningRequestIds.next();
        GenericCraftPacket packet = ClientPlanningPreferences.apply(
                new GenericCraftPacket(
                        recipeId, true, Map.of(), null, null, 1, false,
                        null, null, requestId));
        PlanningProgressTracker.start(requestId, packet.recipeId());
        BatchCraftNetworkHandler.CHANNEL.sendToServer(
                packet);
        RSIntegrationMod.LOGGER.debug(
                "[RSI-LetsDo] Native recipe-book craft requested: recipe={}", packet.recipeId());
    }

    public static void tellSelectionRequired() {
        CraftClientChat.sendWarn("gui.rs_integration.native_recipe_book_craft.select_recipe");
    }
}
