package com.huanghuang.rsintegration.mods.emi;

import com.huanghuang.rsintegration.feature.pattern.client.PatternRecipeButton;
import com.huanghuang.rsintegration.registry.ModType;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import com.huanghuang.rsintegration.crafting.availability.RecipeAvailabilityKey;

import javax.annotation.Nullable;

record EmiCraftButtonSpec(
        ResourceLocation recipeId,
        @Nullable ModType modType,
        Component tooltip,
        Runnable craftAction,
        @Nullable Runnable machineAction,
        @Nullable RecipeAvailabilityKey availabilityKey,
        @Nullable PatternRecipeButton pattern
) {}
