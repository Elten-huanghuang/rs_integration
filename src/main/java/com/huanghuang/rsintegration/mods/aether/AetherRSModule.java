package com.huanghuang.rsintegration.mods.aether;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.Map;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class AetherRSModule implements IModIntegration {
    public static final AetherRSModule INSTANCE = new AetherRSModule();
    private AetherRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_AETHER; }
    @Override public String modId() { return "aether"; }

    @Override
    public void registerModType() {
        String rp = "com.aetherteam.aether.recipe.recipes.item.";
        typeJei("aether_freezer", s(rp + "FreezingRecipe", rp + "Freezable"), s("freezer"),
                AetherFurnaceBatchDelegate::new,
                pairs("aether:freezing", "aether_freezer"),
                pairs(rp + "FreezingRecipe", "aether_freezer", rp + "Freezable", "aether_freezer"));
        typeJei("aether_incubator", s(rp + "Incubation"), s("incubator"),
                AetherFurnaceBatchDelegate::new,
                pairs("aether:incubation", "aether_incubator"),
                pairs(rp + "Incubation", "aether_incubator"));
        typeJei("aether_altar", s(rp + "Enchanting", rp + "Repairing"), s("altar"),
                AetherFurnaceBatchDelegate::new,
                pairs("aether:enchanting", "aether_altar", "aether:repairing", "aether_altar"),
                pairs(rp + "Enchanting", "aether_altar", rp + "Repairing", "aether_altar"));
        typeJei("aether", s(rp), s("freezer", "incubator", "altar"), s(),
                AetherFurnaceBatchDelegate::new,
                pairs("aether:freezing", "aether_freezer", "aether:incubation", "aether_incubator",
                        "aether:enchanting", "aether_altar", "aether:repairing", "aether_altar"),
                pairs("com.aetherteam.aether.", "aether"));
    }

    @Override
    public void registerBindingTargets() {
        var flag = RSIntegrationConfig.ENABLE_AETHER;
        bind("aether", "aether_freezer", flag, "com.aetherteam.aether.block.utility.FreezerBlock", true);
        bind("aether", "aether_incubator", flag, "com.aetherteam.aether.block.utility.IncubatorBlock", true);
        bind("aether", "aether_altar", flag, "com.aetherteam.aether.block.utility.AltarBlock", true);
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerAdvisory(AetherFurnaceBatchDelegate::getPlanWarnings,
                ModIds.AETHER, "aether_freezer", "aether_incubator", "aether_altar");
        registerHandler(new AetherRecipeHandler());
    }

    @Override
    public void initCommon() {
        ModPlanningHooks.registerFuelHook(new ModPlanningHooks.PreviewFuelHook() {
            @Override
            public void addPreviewFuel(String modTypeId, Recipe<?> recipe, boolean draftWithoutGraph,
                                       Map<Item, Long> itemAvailable, Map<Item, Ingredient> itemSource,
                                       Map<StackKey, Long> available, Map<Item, Long> neededCounts, int repeatCount) {
                AetherFurnaceBatchDelegate.addFuelIfNeeded(
                        modTypeId, recipe, itemAvailable, itemSource, neededCounts, repeatCount);
            }
        });
    }
}
