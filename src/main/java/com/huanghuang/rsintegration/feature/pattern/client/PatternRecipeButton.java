package com.huanghuang.rsintegration.feature.pattern.client;

import com.huanghuang.rsintegration.client.recipe.screen.RecipeAvailabilityClient;
import com.huanghuang.rsintegration.crafting.availability.MaterialAvailability;
import com.huanghuang.rsintegration.crafting.availability.RecipeAvailabilityKey;
import com.huanghuang.rsintegration.crafting.batch.BatchCraftNetworkHandler;
import com.huanghuang.rsintegration.crafting.planning.PlanningRequestIds;
import com.huanghuang.rsintegration.crafting.service.GenericCraftPacket;
import com.huanghuang.rsintegration.crafting.ui.ClientPlanningPreferences;
import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternConfigRevision;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraftforge.fml.ModList;

import javax.annotation.Nullable;
import java.util.Map;

/** JEI 和 EMI 共用的无绑定机器入口。只预览服务端可独立解析产物的配方。 */
public record PatternRecipeButton(RecipeAvailabilityKey key) {
    @Nullable
    public static PatternRecipeButton candidate(Object recipe, ResourceLocation id) {
        if (!(recipe instanceof Recipe<?>) || recipe instanceof CraftingRecipe || recipe instanceof SmithingRecipe
                || !PatternConfigRevision.enabled() || !ModList.get().isLoaded(ModIds.REFINED_STORAGE)) return null;
        return new PatternRecipeButton(RecipeAvailabilityKey.pattern(id));
    }

    public Component tooltip() {
        return Component.translatable(MaterialAvailability.PATTERN.translationKey());
    }

    public boolean visible() {
        return PatternConfigRevision.enabled() && RecipeAvailabilityClient.get(key) == MaterialAvailability.PATTERN;
    }

    public void preview() {
        if (PlanBackgroundClient.openExisting(key.recipeId(), null, null)) return;
        long requestId = PlanningRequestIds.next();
        var packet = ClientPlanningPreferences.apply(new GenericCraftPacket(
                key.recipeId(), true, Map.of(), null, null, 1, false, null, null, requestId));
        PlanBackgroundClient.startPreview(requestId, key.recipeId(), null, null);
        BatchCraftNetworkHandler.CHANNEL.sendToServer(packet);
    }
}
