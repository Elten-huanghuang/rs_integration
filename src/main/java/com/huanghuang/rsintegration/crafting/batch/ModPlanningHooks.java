package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/** 规划、预检、燃料与特化机器适配的模组扩展点，消除 batch 层对 mods.* 的反向依赖。 */
public final class ModPlanningHooks {
    public interface CategoryRecipeProvider {
        boolean hasCategoryConstraints(@Nullable Recipe<?> recipe);
        boolean isReady();
        @Nullable List<IngredientSpec> captureFromEndpoint(
                Recipe<?> recipe, @Nullable ItemStack target,
                @Nullable CraftStorageEndpoint endpoint, ServerPlayer player,
                ServerLevel level, @Nullable BlockPos pos);
        @Nullable List<IngredientSpec> captureFromStock(
                Recipe<?> recipe, ItemStack target,
                Map<StackKey, Long> available, ServerLevel level);
    }

    public interface PreviewFuelHook {
        default void addPreviewFuel(@Nullable String modTypeId, Recipe<?> recipe,
                                    boolean draftWithoutGraph,
                                    Map<Item, Long> itemAvailable,
                                    Map<Item, Ingredient> itemSource,
                                    Map<StackKey, Long> available,
                                    Map<Item, Long> neededCounts,
                                    int repeatCount) {}

        @Nullable
        default Component checkFuelShortage(@Nullable String modTypeId, ServerPlayer player,
                                            ResourceLocation recipeId,
                                            @Nullable ResourceLocation dim, @Nullable BlockPos pos,
                                            Map<StackKey, Long> available, int repeatCount) {
            return null;
        }
    }

    public record AlchemyPlanView(
            @Nullable int[] code,
            @Nullable Component[] aspectNames,
            @Nullable Component[] inputNames,
            boolean canInfer,
            boolean codeFromCache
    ) {
        public static final AlchemyPlanView EMPTY = new AlchemyPlanView(null, null, null, false, false);
    }

    @FunctionalInterface
    public interface AlchemyPlanProvider {
        @Nullable AlchemyPlanView build(@Nullable ServerPlayer player, Recipe<?> recipe,
                                        @Nullable CraftStorageEndpoint endpoint,
                                        ResourceLocation recipeId,
                                        @Nullable String recipeModTypeId,
                                        boolean tabletBound);
    }

    public interface MachinePlanningHook {
        default List<ScaledIngredientSpec> adjustScaledMaterials(
                ServerPlayer player, Recipe<?> recipe,
                @Nullable ResourceLocation dim, @Nullable BlockPos pos,
                List<ScaledIngredientSpec> inputs) {
            return inputs;
        }

        @Nullable
        default MachineCandidateView firstReadyMachine(
                ServerPlayer player, Recipe<?> recipe, @Nullable CraftStorageEndpoint endpoint) {
            return null;
        }

        default CraftPlanGraph refreshInitialMaterials(
                CraftPlanGraph graph, boolean isDirectModType, ServerPlayer player,
                Supplier<CraftStorageEndpoint> endpoint) {
            return graph;
        }

        /** 返回 false 表示无法确定额外库存（例如目标区块未加载，应判 UNKNOWN）。 */
        default boolean collectExtraAvailability(
                ServerPlayer player, @Nullable ServerLevel machineLevel,
                BlockPos machinePos, Recipe<?> recipe, List<ItemStack> out) {
            return true;
        }
    }

    private static final List<CategoryRecipeProvider> CATEGORY_PROVIDERS = new CopyOnWriteArrayList<>();
    private static final List<PreviewFuelHook> FUEL_HOOKS = new CopyOnWriteArrayList<>();
    private static final List<AlchemyPlanProvider> ALCHEMY_PROVIDERS = new CopyOnWriteArrayList<>();
    private static final Map<String, MachinePlanningHook> MACHINE_HOOKS_BY_TYPE = new ConcurrentHashMap<>();
    private static final List<MachinePlanningHook> GLOBAL_MACHINE_HOOKS = new CopyOnWriteArrayList<>();

    private ModPlanningHooks() {}

    public static void registerCategoryProvider(CategoryRecipeProvider provider) {
        Objects.requireNonNull(provider, "provider");
        if (!CATEGORY_PROVIDERS.contains(provider)) CATEGORY_PROVIDERS.add(provider);
    }

    public static void registerFuelHook(PreviewFuelHook hook) {
        Objects.requireNonNull(hook, "hook");
        if (!FUEL_HOOKS.contains(hook)) FUEL_HOOKS.add(hook);
    }

    public static void registerAlchemyProvider(AlchemyPlanProvider provider) {
        Objects.requireNonNull(provider, "provider");
        if (!ALCHEMY_PROVIDERS.contains(provider)) ALCHEMY_PROVIDERS.add(provider);
    }

    public static void registerMachineHook(String modTypeId, MachinePlanningHook hook) {
        Objects.requireNonNull(modTypeId, "modTypeId");
        Objects.requireNonNull(hook, "hook");
        MACHINE_HOOKS_BY_TYPE.put(modTypeId, hook);
        if (!GLOBAL_MACHINE_HOOKS.contains(hook)) GLOBAL_MACHINE_HOOKS.add(hook);
    }

    @Nullable
    public static CategoryRecipeProvider categoryProviderFor(@Nullable Recipe<?> recipe) {
        if (recipe == null) return null;
        for (int i = 0, n = CATEGORY_PROVIDERS.size(); i < n; i++) {
            CategoryRecipeProvider provider = CATEGORY_PROVIDERS.get(i);
            if (provider.hasCategoryConstraints(recipe)) return provider;
        }
        return null;
    }

    public static boolean hasCategoryConstraints(@Nullable Recipe<?> recipe) {
        return categoryProviderFor(recipe) != null;
    }

    public static void addPreviewFuel(@Nullable String modTypeId, Recipe<?> recipe,
                                      boolean draftWithoutGraph,
                                      Map<Item, Long> itemAvailable,
                                      Map<Item, Ingredient> itemSource,
                                      Map<StackKey, Long> available,
                                      Map<Item, Long> neededCounts,
                                      int repeatCount) {
        for (int i = 0, n = FUEL_HOOKS.size(); i < n; i++) {
            FUEL_HOOKS.get(i).addPreviewFuel(modTypeId, recipe, draftWithoutGraph,
                    itemAvailable, itemSource, available, neededCounts, repeatCount);
        }
    }

    @Nullable
    public static Component checkFuelShortage(@Nullable String modTypeId, ServerPlayer player,
                                              ResourceLocation recipeId,
                                              @Nullable ResourceLocation dim, @Nullable BlockPos pos,
                                              Map<StackKey, Long> available, int repeatCount) {
        for (int i = 0, n = FUEL_HOOKS.size(); i < n; i++) {
            Component warning = FUEL_HOOKS.get(i).checkFuelShortage(
                    modTypeId, player, recipeId, dim, pos, available, repeatCount);
            if (warning != null) return warning;
        }
        return null;
    }

    public static AlchemyPlanView buildAlchemyPlan(@Nullable ServerPlayer player, Recipe<?> recipe,
                                                   @Nullable CraftStorageEndpoint endpoint,
                                                   ResourceLocation recipeId,
                                                   @Nullable String recipeModTypeId,
                                                   boolean tabletBound) {
        for (int i = 0, n = ALCHEMY_PROVIDERS.size(); i < n; i++) {
            AlchemyPlanView view = ALCHEMY_PROVIDERS.get(i).build(
                    player, recipe, endpoint, recipeId, recipeModTypeId, tabletBound);
            if (view != null) return view;
        }
        return AlchemyPlanView.EMPTY;
    }

    public static List<ScaledIngredientSpec> adjustScaledMaterials(
            @Nullable String modTypeId, ServerPlayer player, Recipe<?> recipe,
            @Nullable ResourceLocation dim, @Nullable BlockPos pos,
            List<ScaledIngredientSpec> inputs) {
        if (modTypeId == null) return inputs;
        MachinePlanningHook hook = MACHINE_HOOKS_BY_TYPE.get(modTypeId);
        return hook == null ? inputs : hook.adjustScaledMaterials(player, recipe, dim, pos, inputs);
    }

    @Nullable
    public static MachineCandidateView firstReadyMachine(
            @Nullable String modTypeId, ServerPlayer player, Recipe<?> recipe,
            @Nullable CraftStorageEndpoint endpoint) {
        if (modTypeId == null) return null;
        MachinePlanningHook hook = MACHINE_HOOKS_BY_TYPE.get(modTypeId);
        return hook == null ? null : hook.firstReadyMachine(player, recipe, endpoint);
    }

    public static CraftPlanGraph refreshInitialMaterials(
            CraftPlanGraph graph, @Nullable String modTypeId, ServerPlayer player,
            Supplier<CraftStorageEndpoint> endpoint) {
        CraftPlanGraph current = graph;
        for (int i = 0, n = GLOBAL_MACHINE_HOOKS.size(); i < n; i++) {
            MachinePlanningHook hook = GLOBAL_MACHINE_HOOKS.get(i);
            boolean direct = modTypeId != null && MACHINE_HOOKS_BY_TYPE.get(modTypeId) == hook;
            current = hook.refreshInitialMaterials(current, direct, player, endpoint);
        }
        return current;
    }

    public static boolean collectExtraAvailability(
            ServerPlayer player, @Nullable ServerLevel machineLevel,
            BlockPos machinePos, Recipe<?> recipe, List<ItemStack> out) {
        for (int i = 0, n = GLOBAL_MACHINE_HOOKS.size(); i < n; i++) {
            if (!GLOBAL_MACHINE_HOOKS.get(i).collectExtraAvailability(player, machineLevel, machinePos, recipe, out)) {
                return false;
            }
        }
        return true;
    }
}
