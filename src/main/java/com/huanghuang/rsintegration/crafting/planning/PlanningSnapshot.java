package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.crafting.planning.model.FrozenTerminalPlan;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** 主线程冻结的纯规划输入，不持有世界或执行账户。 */
public record PlanningSnapshot(
        UUID playerId,
        long requestGeneration,
        long recipeRevision,
        ResourceLocation recipeId,
        Map<StackKey, Long> availableItems,
        Map<ResourceLocation, ResourceLocation> forcedRecipes,
        ImmutableRecipeGraph recipeGraph,
        String networkFingerprint,
        String bindingFingerprint,
        Set<ResourceLocation> bindingBlockedOutputIds,
        boolean mainThreadOnly,
        PlanningPreferences preferences,
        @Nullable BindingAnchor bindingAnchor,
        @Nullable StockSnapshot capturedExtensionStock,
        boolean networkStockReadable,
        boolean extensionPlanning,
        @Nullable FrozenTerminalPlan frozenTerminal,
        Map<ImmutableRecipeGraph.MaterialRef, String> blockedMachines,
        PatternStamp patternStamp) {

    private static final int MAX_EXTENSION_PROBE_WORK = 4096;

    public PlanningSnapshot(UUID playerId, long requestGeneration, long recipeRevision,
                            ResourceLocation recipeId, Map<StackKey, Long> availableItems,
                            Map<ResourceLocation, ResourceLocation> forcedRecipes,
                            ImmutableRecipeGraph recipeGraph, String networkFingerprint,
                            String bindingFingerprint, Set<ResourceLocation> bindingBlockedOutputIds,
                            boolean mainThreadOnly, PlanningPreferences preferences,
                            @Nullable BindingAnchor bindingAnchor, @Nullable StockSnapshot capturedExtensionStock,
                            boolean networkStockReadable, boolean extensionPlanning,
                            @Nullable FrozenTerminalPlan frozenTerminal,
                            Map<ImmutableRecipeGraph.MaterialRef, String> blockedMachines) {
        this(playerId, requestGeneration, recipeRevision, recipeId, availableItems, forcedRecipes, recipeGraph,
                networkFingerprint, bindingFingerprint, bindingBlockedOutputIds, mainThreadOnly, preferences,
                bindingAnchor, capturedExtensionStock, networkStockReadable, extensionPlanning,
                frozenTerminal, blockedMachines, PatternStamp.DISABLED);
    }

    public PlanningSnapshot withPatternStamp(PatternStamp stamp) {
        if (patternStamp.equals(stamp)) return this;
        return new PlanningSnapshot(playerId, requestGeneration, recipeRevision, recipeId, availableItems,
                forcedRecipes, recipeGraph, networkFingerprint, bindingFingerprint, bindingBlockedOutputIds,
                mainThreadOnly, preferences, bindingAnchor, capturedExtensionStock, networkStockReadable,
                extensionPlanning, frozenTerminal, blockedMachines, stamp);
    }

    public PlanningSnapshot(UUID playerId, long requestGeneration, long recipeRevision,
                            ResourceLocation recipeId, Map<StackKey, Long> availableItems,
                            Map<ResourceLocation, ResourceLocation> forcedRecipes,
                            ImmutableRecipeGraph recipeGraph, String networkFingerprint,
                            String bindingFingerprint, Set<ResourceLocation> bindingBlockedOutputIds,
                            boolean mainThreadOnly, PlanningPreferences preferences, @Nullable BindingAnchor bindingAnchor) {
        this(playerId, requestGeneration, recipeRevision, recipeId, availableItems, forcedRecipes, recipeGraph,
                networkFingerprint, bindingFingerprint, bindingBlockedOutputIds, mainThreadOnly, preferences,
                bindingAnchor, null, true, false, null, Map.of());
    }

    public PlanningSnapshot(UUID playerId, long requestGeneration, long recipeRevision,
                            ResourceLocation recipeId, Map<StackKey, Long> availableItems,
                            Map<ResourceLocation, ResourceLocation> forcedRecipes,
                            ImmutableRecipeGraph recipeGraph, String networkFingerprint,
                            String bindingFingerprint, Set<ResourceLocation> bindingBlockedOutputIds,
                            boolean mainThreadOnly, PlanningPreferences preferences) {
        this(playerId, requestGeneration, recipeRevision, recipeId, availableItems, forcedRecipes,
                recipeGraph, networkFingerprint, bindingFingerprint, bindingBlockedOutputIds,
                mainThreadOnly, preferences, null);
    }

    public PlanningSnapshot(UUID playerId, long requestGeneration, long recipeRevision,
                            ResourceLocation recipeId, Map<StackKey, Long> availableItems,
                            Map<ResourceLocation, ResourceLocation> forcedRecipes,
                            ImmutableRecipeGraph recipeGraph, String networkFingerprint,
                            String bindingFingerprint, boolean mainThreadOnly) {
        this(playerId, requestGeneration, recipeRevision, recipeId, availableItems,
                forcedRecipes, recipeGraph,
                networkFingerprint, bindingFingerprint,
                Set.of(), mainThreadOnly, PlanningPreferences.empty());
    }

    public PlanningSnapshot(UUID playerId, long requestGeneration, long recipeRevision,
                            ResourceLocation recipeId, Map<StackKey, Long> availableItems,
                            Map<ResourceLocation, ResourceLocation> forcedRecipes,
                            ImmutableRecipeGraph recipeGraph, String networkFingerprint,
                            String bindingFingerprint, Set<ResourceLocation> bindingBlockedOutputIds,
                            boolean mainThreadOnly) {
        this(playerId, requestGeneration, recipeRevision, recipeId, availableItems,
                forcedRecipes, recipeGraph, networkFingerprint, bindingFingerprint,
                bindingBlockedOutputIds, mainThreadOnly, PlanningPreferences.empty());
    }

    public PlanningSnapshot {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(recipeId, "recipeId");
        availableItems = Map.copyOf(availableItems);
        forcedRecipes = Map.copyOf(forcedRecipes);
        recipeGraph = recipeGraph == null ? new ImmutableRecipeGraph(Map.of()) : recipeGraph;
        networkFingerprint = Objects.requireNonNullElse(networkFingerprint, "");
        bindingFingerprint = Objects.requireNonNullElse(bindingFingerprint, "");
        bindingBlockedOutputIds = bindingBlockedOutputIds == null
                ? Set.of() : Set.copyOf(bindingBlockedOutputIds);
        preferences = preferences == null ? PlanningPreferences.empty() : preferences;
        blockedMachines = Map.copyOf(blockedMachines);
        patternStamp = Objects.requireNonNull(patternStamp, "patternStamp");
    }

    public PlanningSnapshot withRecipeGraph(ImmutableRecipeGraph graph, Set<ResourceLocation> blockedOutputs,
                                            boolean mainThreadOnly,
                                            Map<ImmutableRecipeGraph.MaterialRef, String> blockedMachines) {
        return new PlanningSnapshot(playerId, requestGeneration, recipeRevision, recipeId,
                availableItems, forcedRecipes, graph, networkFingerprint, bindingFingerprint,
                blockedOutputs, mainThreadOnly, preferences, bindingAnchor, capturedExtensionStock, networkStockReadable,
                extensionPlanning, frozenTerminal, blockedMachines, patternStamp);
    }

    public PlanningSnapshot withBlockedMachines(Map<ImmutableRecipeGraph.MaterialRef, String> machines) {
        return machines.isEmpty() && blockedMachines.isEmpty() ? this
                : withRecipeGraph(recipeGraph, bindingBlockedOutputIds, mainThreadOnly, machines);
    }

    public PlanningSnapshot withBindingAnchor(ResourceKey<Level> dimension, @Nullable BlockPos position) {
        return new PlanningSnapshot(playerId, requestGeneration, recipeRevision, recipeId, availableItems,
                forcedRecipes, recipeGraph, networkFingerprint, bindingFingerprint, bindingBlockedOutputIds,
                mainThreadOnly, preferences,
                new BindingAnchor(dimension, position == null ? null : position.immutable()),
                capturedExtensionStock, networkStockReadable, extensionPlanning, frozenTerminal, blockedMachines, patternStamp);
    }

    public PlanningSnapshot withNetworkStockReadable(boolean readable) {
        if (networkStockReadable == readable) return this;
        return new PlanningSnapshot(playerId, requestGeneration, recipeRevision, recipeId, availableItems,
                forcedRecipes, recipeGraph, networkFingerprint, bindingFingerprint, bindingBlockedOutputIds,
                mainThreadOnly, preferences, bindingAnchor, capturedExtensionStock, readable,
                extensionPlanning, frozenTerminal, blockedMachines, patternStamp);
    }

    public PlanningSnapshot withExtensionStock(@Nullable StockSnapshot stock) {
        return withExtensionStock(stock, false);
    }

    public PlanningSnapshot withExtensionStock(@Nullable StockSnapshot stock, boolean useInPlanning) {
        if (capturedExtensionStock == stock && extensionPlanning == useInPlanning) return this;
        return new PlanningSnapshot(playerId, requestGeneration, recipeRevision, recipeId, availableItems,
                forcedRecipes, recipeGraph, networkFingerprint, bindingFingerprint, bindingBlockedOutputIds,
                mainThreadOnly, preferences, bindingAnchor, stock, networkStockReadable,
                useInPlanning, frozenTerminal, blockedMachines, patternStamp);
    }

    public PlanningSnapshot withFrozenTerminal(@Nullable FrozenTerminalPlan terminal) {
        if (terminal == frozenTerminal) return this;
        return new PlanningSnapshot(playerId, requestGeneration, recipeRevision, recipeId, availableItems,
                forcedRecipes, recipeGraph, networkFingerprint, bindingFingerprint, bindingBlockedOutputIds,
                mainThreadOnly, preferences, bindingAnchor, capturedExtensionStock, networkStockReadable,
                extensionPlanning, terminal, blockedMachines, patternStamp);
    }

    public Map<StackKey, Long> searchAvailability() {
        return frozenTerminal == null ? availableItems : frozenTerminal.availableAfterFuel(availableItems);
    }

    public StockSnapshot extensionStock() {
        return capturedExtensionStock == null ? StockSnapshot.EMPTY : capturedExtensionStock;
    }

    StockSnapshot planningSourceStock() {
        return extensionPlanning ? extensionStock() : StockSnapshot.EMPTY;
    }


    /** 只有在根配料和已裁剪的依赖都能排除报价时，才可以跳过外部来源。 */
    public boolean mayUseExtensionStock(List<ScaledIngredientSpec> roots,
                                        Set<ResourceLocation> unprojectedOutputs) {
        var stock = extensionStock();
        if (stock.isEmpty() || roots.isEmpty()) return false;
        int work = MAX_EXTENSION_PROBE_WORK;
        Set<ResourceLocation> rootItems = new HashSet<>();
        for (ScaledIngredientSpec root : roots) {
            if (--work < 0) return true;
            if (root == null || root.isEmpty()) continue;
            var ingredient = root.ingredient();
            if (!IngredientMatcher.hasCompleteItemList(ingredient)) return true;
            var alternatives = ingredient.getItems();
            work -= alternatives.length;
            if (work < 0) return true;
            Set<Item> checked = new HashSet<>();
            for (var alternative : alternatives) {
                if (alternative.isEmpty() || !checked.add(alternative.getItem())) continue;
                var item = alternative.getItem();
                rootItems.add(BuiltInRegistries.ITEM.getKey(item));
                for (StackKey key : stock.variants(item)) {
                    work -= alternatives.length;
                    if (work < 0 || IngredientMatcher.test(ingredient, key)) return true;
                }
            }
        }
        if (rootItems.isEmpty()) return false;

        var target = recipeGraph.recipesById().get(recipeId);
        if (mainThreadOnly || target == null || rootItems.stream().anyMatch(unprojectedOutputs::contains)) {
            return true;
        }
        // 运行时根配料可能与投影不同。裁剪图只覆盖投影根配料的生产链。
        for (var input : target.inputs()) {
            if (--work < 0) return true;
            for (var alternative : input.alternatives()) {
                if (--work < 0) return true;
                if (alternative.isItem()) rootItems.remove(alternative.itemId());
            }
        }
        if (!rootItems.isEmpty()) return true;

        for (var candidates : recipeGraph.recipesByOutput().values()) {
            if (--work < 0) return true;
            for (var candidate : candidates) {
                if (--work < 0) return true;
                if (candidate.recipeId().equals(recipeId) || preferences.excludes(candidate.recipeId())) continue;
                for (var input : candidate.inputs()) {
                    if (--work < 0) return true;
                    for (var alternative : input.alternatives()) {
                        if (--work < 0) return true;
                        // 这里只确定报价是否相关；实际匹配、份额和限制交给求解器。
                        if (alternative.isItem() && (!stock.variants(
                                BuiltInRegistries.ITEM.get(alternative.itemId())).isEmpty()
                                || unprojectedOutputs.contains(alternative.itemId()))) return true;
                    }
                }
            }
        }
        return false;
    }

    /** 自动模式没有指定机器，不把玩家脚下方块当成某台机器。 */
    public record BindingAnchor(ResourceKey<Level> dimension, @Nullable BlockPos position) {}
}
