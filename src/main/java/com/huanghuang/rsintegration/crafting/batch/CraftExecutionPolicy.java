package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.crafting.planning.SelfAmplifyingRecipePolicy;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;

import javax.annotation.Nullable;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** 配方执行方式和物理绑定需求判断，不访问库存、缓存或网络状态。 */
public final class CraftExecutionPolicy {
    private static volatile Predicate<Recipe<?>> faApplyModifierMatcher = recipe -> false;

    private CraftExecutionPolicy() {}

    /** 由 Forbidden & Arcanus 集成模块注册锻造词条配方判定，避免核心层硬编码模组类名。 */
    public static void registerFaApplyModifierMatcher(@Nullable Predicate<Recipe<?>> matcher) {
        faApplyModifierMatcher = matcher == null ? recipe -> false : matcher;
    }

    public static boolean allowsMachineDependencies() {
        return RSIntegrationConfig.enabled(RSIntegrationConfig.COMMON_SPEC, RSIntegrationConfig.ENABLE_MULTIBLOCK_AUTO_CRAFTING);
    }

    public static boolean requiresMachineDependencies(CraftPlanGraph graph, @Nullable ResourceLocation target) {
        var intermediates = graph.allocations().stream().map(allocation -> allocation.source())
                .filter(MaterialSource.ProducerOutput.class::isInstance).map(MaterialSource.ProducerOutput.class::cast)
                .map(output -> output.outputPort().nodeId()).collect(Collectors.toSet());
        return graph.nodes().stream().anyMatch(node -> !ModType.GENERIC.id().equals(node.modTypeId())
                && (!node.recipeId().equals(target) || intermediates.contains(node.id())));
    }

    public static boolean isPhysicalMachineRecipe(Recipe<?> recipe, @Nullable ModType modType) {
        return modType != null
                && modType != ModType.GENERIC
                && !modType.isVirtual()
                && modType != ModType.byId("smithing");
    }

    public static boolean hasBoundMachineSlots(Recipe<?> recipe) {
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        return handler != null && !handler.machineSlotBindings(recipe).isEmpty();
    }

    public static boolean usesPhysicalMachineInputSlots(Recipe<?> recipe) {
        ModType type = ModType.classifyRecipe(recipe);
        if (recipe instanceof CraftingRecipe && type == ModType.CUSTOM_GUI) return false;
        return isPhysicalMachineRecipe(recipe, type) && recipe.getType() != null;
    }

    public static boolean requiresTypedTerminalExecution(Recipe<?> recipe,
                                                  @Nullable ModType modType) {
        return modType != null
                && (modType.isVirtual() || isPhysicalMachineRecipe(recipe, modType));
    }

    public static boolean requiresBoundMachine(@Nullable ModType modType) {
        return modType != null && modType != ModType.GENERIC && !modType.isVirtual();
    }

    public static boolean requiresBoundMachine(Recipe<?> recipe, @Nullable ModType modType) {
        // 配置为 CUSTOM_GUI 的普通 CraftingRecipe 仍按逻辑配方执行；
        // 只有真实机器配方需要使用绑定上下文。
        if (recipe instanceof CraftingRecipe && modType == ModType.CUSTOM_GUI) return false;
        if (recipe instanceof CraftingRecipe && !isPhysicalMachineRecipe(recipe, modType)) {
            return false;
        }
        // 模组级兜底类型没有可绑定的方块（如 Farmer's Delight 的通用兜底），
        // 这类配方按网格合成执行，不能因为查不到绑定目标就判定为不可规划。
        if (recipe instanceof CraftingRecipe
                && !BindingEventHandler.hasBindableTarget(modType)) {
            return false;
        }
        return isSmithingRecipe(recipe) || requiresBoundMachine(modType);
    }

    public static boolean isFaApplyModifier(Recipe<?> recipe) {
        return recipe != null && faApplyModifierMatcher.test(recipe);
    }

    public static boolean isSmithingRecipe(Recipe<?> recipe) {
        return recipe instanceof SmithingTransformRecipe || recipe instanceof SmithingTrimRecipe;
    }

    public static boolean isSelfAmplifyingRecipe(Recipe<?> recipe, RegistryAccess access) {
        ItemStack output = ModRecipeHandlers.tryGetUncachedResultItem(recipe, access);
        if (output.isEmpty()) return false;
        List<IngredientSpec> specs = recipe instanceof CraftingRecipe crafting
                ? RecipeIngredients.extractCraftingIngredientSpecs(crafting)
                : RecipeIngredients.extractIngredientSpecs(recipe);
        return specs != null && SelfAmplifyingRecipePolicy.isSelfAmplifying(specs, output);
    }

    static boolean canUseDirectCraftingReservation(Recipe<?> recipe,
                                                   RegistryAccess registryAccess) {
        return !isSelfAmplifyingRecipe(recipe, registryAccess);
    }

    public static int probabilityAttemptLimit(ResolutionStep step) {
        int multiplier = 16;
        int maximum = 4096;
        try {
            multiplier = RSIntegrationConfig.CRAFTING_PROBABILISTIC_ATTEMPT_MULTIPLIER.get();
            maximum = RSIntegrationConfig.CRAFTING_PROBABILISTIC_MAX_ATTEMPTS.get();
        } catch (RuntimeException ignored) {
        }
        return Math.max(1, (int) Math.min(maximum,
                (long) Math.max(1, step.executions()) * Math.max(1, multiplier)));
    }

}
