package com.huanghuang.rsintegration.crafting.service;
import com.huanghuang.rsintegration.crafting.batch.CraftExecutionPolicy;
import com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks;
import com.huanghuang.rsintegration.crafting.batch.VanillaSmithingSupport;

import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternExecutionGate;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.support.RecipeStageGate;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.recipe.ops.DirectMaterialAllocator;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.availability.MaterialAvailability;
import com.huanghuang.rsintegration.crafting.availability.RecipeAvailabilityKey;
import com.huanghuang.rsintegration.crafting.recipe.RecipeAliasHooks;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.storage.service.StorageRestockSupport;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.util.ModIds;
import java.util.HashSet;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.item.Item;
import java.util.ArrayList;

/** 只读检查，复用合成目录与材料分配规则。 */
public final class RecipeAvailabilityChecker {
    private RecipeAvailabilityChecker() {}

    public static MaterialAvailability check(ServerPlayer player, RecipeAvailabilityKey key) {
        if (key.patternOnly() && !PatternExecutionGate.enabled(player)) return MaterialAvailability.UNKNOWN;
        Recipe<?> recipe = CraftRecipeResolver.resolve(player.serverLevel(), key.recipeId());
        if (recipe == null) return MaterialAvailability.UNKNOWN;
        if (RecipeStageGate.isRecipeLocked(recipe, player)) return MaterialAvailability.UNKNOWN;
        ModType type = CraftMachineBindingSupport.resolveExecutionModType(player, recipe, key.dimension(), key.machinePos());
        if (key.patternOnly()) {
            // 和不带坐标的计划入口使用同一网络。只查服务端确定的产物，不读库存或计算原生任务。
            if (DynamicTargetRecipeProvider.find(recipe) != null || recipe instanceof CraftingRecipe) {
                return MaterialAvailability.UNKNOWN;
            }
            var output = CraftMachineBindingSupport.routeRecipeOutput(type,
                    ModRecipeHandlers.tryGetResultItem(recipe, player.serverLevel().registryAccess()));
            if (output.isEmpty() || output.getItem() instanceof FluidTokenItem) return MaterialAvailability.UNKNOWN;
            var endpoint = CraftPlanStorageService.resolveEndpoint(player, null, null, type);
            if (endpoint == null || !CraftStorageEndpoints.isRefinedStorage(endpoint)) return MaterialAvailability.UNKNOWN;
            var patterns = PatternRequest.open(player, endpoint.session());
            return patterns.probe(PatternTarget.of(output)) == PatternRequest.Decision.HIT
                    ? MaterialAvailability.PATTERN : MaterialAvailability.UNKNOWN;
        }
        var dimension = ResourceKey.create(Registries.DIMENSION, key.dimension());
        var machineLevel = player.server.getLevel(dimension);
        if (CraftExecutionPolicy.requiresBoundMachine(recipe, type)
                && (machineLevel == null || !machineLevel.hasChunkAt(key.machinePos())
                    || !AltarBindingRegistry.isBound(dimension, key.machinePos(), player))) {
            return MaterialAvailability.UNKNOWN;
        }
        List<IngredientSpec> specs = ingredients(recipe, key.baseStack(), key.outputStack());
        if (specs != null && type != null
                && ModIds.ID_MD_COPPER_POT.equals(type.id())) {
            specs = RecipeAliasHooks.adaptIngredientSpecs(specs, recipe, player.serverLevel().registryAccess());
        }
        if (specs == null || specs.stream().noneMatch(spec -> spec != null && !spec.isEmpty())) {
            return MaterialAvailability.UNKNOWN;
        }
        CraftStorageEndpoint endpoint = StorageRestockSupport.resolve(player).orElse(null);
        if (endpoint == null || CraftStorageEndpoints.isRefinedStorage(endpoint)) {
            CraftStorageEndpoint resolved = CraftPlanStorageService.resolveEndpoint(
                    player, key.dimension(), key.machinePos(), type);
            if (resolved != null) endpoint = resolved;
        }
        Map<StackKey, Long> available = new HashMap<>(
                MaterialSources.toLongCounts(MaterialSources.countInventory(player)));
        if (endpoint != null) {
            if (!StorageRestockSupport.canExtract(endpoint, player)) return MaterialAvailability.UNKNOWN;
            // 只取能匹配配方输入的物品变体；遇到未知自定义谓词时仍使用完整库存快照。
            Set<Item> itemTypes = itemTypes(specs);
            var snapshot = itemTypes == null
                    ? endpoint.snapshot(player)
                    : endpoint.snapshot(player, itemTypes);
            if (!snapshot.successful()) return MaterialAvailability.UNKNOWN;
            snapshot.snapshot().orElseThrow().items().forEach(item ->
                    add(available, item.stack(), item.amount()));
        }
        List<ItemStack> extraItems = new ArrayList<>();
        if (!ModPlanningHooks.collectExtraAvailability(player, machineLevel, key.machinePos(), recipe, extraItems)) {
            return MaterialAvailability.UNKNOWN;
        }
        extraItems.forEach(stack -> add(available, stack, stack.getCount()));
        return evaluate(specs, available);
    }

    public static MaterialAvailability evaluate(@Nullable List<IngredientSpec> specs,
                                                Map<StackKey, ? extends Number> supplied) {
        if (specs == null || specs.isEmpty() || specs.stream().anyMatch(spec -> spec == null || spec.count() < 0)
                || specs.stream().noneMatch(spec -> !spec.isEmpty())) return MaterialAvailability.UNKNOWN;
        Map<StackKey, Long> available = new HashMap<>();
        supplied.forEach((key, count) -> {
            if (key != null && count != null && count.longValue() > 0L) {
                available.put(key, count.longValue());
            }
        });
        return DirectMaterialAllocator.allocate(specs, available).feasible()
                ? MaterialAvailability.READY : MaterialAvailability.MISSING;
    }

    private static void add(Map<StackKey, Long> items, ItemStack stack, long count) {
        if (stack.isEmpty() || count <= 0) return;
        var material = MaterialKey.of(stack);
        items.merge(new StackKey(material.item(), material.tag()), count,
                MaterialSources::saturatedAdd);
    }

    @Nullable
    private static Set<Item> itemTypes(List<IngredientSpec> specs) {
        HashSet<Item> types = new HashSet<>();
        for (IngredientSpec spec : specs) {
            if (spec == null || spec.isEmpty()) continue;
            Set<Item> candidates = IngredientMatcher.itemTypesForMatching(spec.ingredient());
            if (candidates == null) return null;
            types.addAll(candidates);
        }
        return Set.copyOf(types);
    }

    @Nullable
    public static List<IngredientSpec> ingredients(Recipe<?> recipe, ItemStack base, ItemStack output) {
        if (ModPlanningHooks.hasCategoryConstraints(recipe)
                || CraftExecutionPolicy.isFaApplyModifier(recipe)) return null;
        var provider = DynamicTargetRecipeProvider.find(recipe);
        if (provider != null) {
            var target = provider.freeze(recipe, output);
            return target == null ? null : target.terminalInputs();
        }
        List<IngredientSpec> specs = recipe instanceof CraftingRecipe crafting
                ? RecipeIngredients.extractCraftingIngredientSpecs(crafting)
                : RecipeIngredients.extractIngredientSpecs(recipe);
        if (specs == null) return null;
        if (recipe instanceof SmithingTransformRecipe smithing) {
            if (!base.isEmpty() && !smithing.isBaseIngredient(base)) return null;
            specs = VanillaSmithingSupport.requireExactBase(smithing, specs, base);
        }
        return specs;
    }
}
