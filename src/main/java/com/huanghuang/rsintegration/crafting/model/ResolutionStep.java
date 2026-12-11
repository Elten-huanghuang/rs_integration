package com.huanghuang.rsintegration.crafting.model;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.magic.model.MagicResourceCost;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.List;

/** 规划、执行和图组装之间传递的合成步骤。 */
public record ResolutionStep(
        ResourceLocation recipeId,
        ModType modType,
        @Nullable ResourceLocation recipeTypeId,
        List<ResourceLocation> alternativeIds,
        List<String> alternativeModTypes,
        boolean inferMode,
        int executions,
        @Nullable ItemStack syntheticInput,
        @Nullable ItemStack syntheticOutput,
        @Nullable ProductionTarget productionTarget,
        List<MagicResourceCost> magicCosts
) {
    /** 执行时让大地之心在玩家背包完成转化，再交回同一实例。 */
    public static final ResourceLocation TAINT_EARTH_HEART_STEP =
            ResourceLocation.parse("rs_integration:internal/taint_earth_heart");
    public ResolutionStep {
        alternativeIds = List.copyOf(alternativeIds);
        alternativeModTypes = List.copyOf(alternativeModTypes);
        if (executions < 1) executions = 1;
        syntheticInput = syntheticInput == null ? null : syntheticInput.copyWithCount(1);
        syntheticOutput = syntheticOutput == null ? null : syntheticOutput.copyWithCount(1);
        magicCosts = MagicResourceCost.merge(magicCosts);
    }
    public ResolutionStep(ResourceLocation recipeId, ModType modType,
                          @Nullable ResourceLocation recipeTypeId,
                          List<ResourceLocation> alternativeIds,
                          List<String> alternativeModTypes,
                          boolean inferMode, int executions,
                          @Nullable ItemStack syntheticInput, @Nullable ItemStack syntheticOutput,
                          @Nullable ProductionTarget productionTarget) {
        this(recipeId, modType, recipeTypeId, alternativeIds, alternativeModTypes,
                inferMode, executions, syntheticInput, syntheticOutput, productionTarget, List.of());
    }
    public ResolutionStep(ResourceLocation recipeId, ModType modType,
                          @Nullable ResourceLocation recipeTypeId,
                          List<ResourceLocation> alternativeIds,
                          List<String> alternativeModTypes,
                          boolean inferMode, int executions,
                          @Nullable ItemStack syntheticInput, @Nullable ItemStack syntheticOutput) {
        this(recipeId, modType, recipeTypeId, alternativeIds, alternativeModTypes,
                inferMode, executions, syntheticInput, syntheticOutput, null);
    }
    public ResolutionStep(ResourceLocation recipeId, ModType modType,
                          @Nullable ResourceLocation recipeTypeId,
                          List<ResourceLocation> alternativeIds,
                          List<String> alternativeModTypes,
                          boolean inferMode, int executions) {
        this(recipeId, modType, recipeTypeId, alternativeIds, alternativeModTypes,
                inferMode, executions, null, null);
    }
    public ResolutionStep(ResourceLocation recipeId, ModType modType,
                          @Nullable ResourceLocation recipeTypeId,
                          List<ResourceLocation> alternativeIds,
                          List<String> alternativeModTypes,
                          boolean inferMode) {
        this(recipeId, modType, recipeTypeId, alternativeIds, alternativeModTypes, inferMode, 1, null, null);
    }
    public ResolutionStep(ResourceLocation recipeId, ModType modType,
                          @Nullable ResourceLocation recipeTypeId) {
        this(recipeId, modType, recipeTypeId, List.of(), List.of(), false, 1, null, null);
    }
    public ResolutionStep(ResourceLocation recipeId, ModType modType,
                          @Nullable ResourceLocation recipeTypeId,
                          boolean inferMode) {
        this(recipeId, modType, recipeTypeId, List.of(), List.of(), inferMode, 1, null, null);
    }
    public ResolutionStep(ResourceLocation recipeId, ModType modType,
                          @Nullable ResourceLocation recipeTypeId,
                          List<ResourceLocation> alternativeIds,
                          List<String> alternativeModTypes) {
        this(recipeId, modType, recipeTypeId, alternativeIds, alternativeModTypes, false, 1, null, null);
    }

    public ResolutionStep withExecutions(int updatedExecutions) {
        if (updatedExecutions == executions) return this;
        return new ResolutionStep(recipeId, modType, recipeTypeId,
                alternativeIds, alternativeModTypes, inferMode, updatedExecutions,
                syntheticInput, syntheticOutput, productionTarget, magicCosts);
    }
}
