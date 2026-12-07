package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.crafting.recipe.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.mods.historystages.HistoryStagesCompat;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.DirectMaterialAllocator;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.availability.MaterialAvailability;
import com.huanghuang.rsintegration.crafting.availability.RecipeAvailabilityKey;
import com.huanghuang.rsintegration.mods.arsnouveau.ArsDynamicApparatusRecipe;
import com.huanghuang.rsintegration.mods.goety.GoetyDynamicRitualRecipe;
import com.huanghuang.rsintegration.mods.goety.GoetyMaterialAvailability;
import com.huanghuang.rsintegration.mods.farmersdelight.MinersDelightCopperPotSupport;
import com.huanghuang.rsintegration.mods.vanilla.SmithingRecipeHandler;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.mods.crockpot.CrockPotRecipeHandler;
import com.huanghuang.rsintegration.mods.goety.GoetyRecipeHandler;
import com.huanghuang.rsintegration.mods.wizardsreborn.WRRecipeHandler;
import com.huanghuang.rsintegration.network.machine.OpenBoundMachineGuiPacket;
import com.huanghuang.rsintegration.storage.StorageRestockSupport;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.util.ModIds;
import java.util.HashSet;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.item.Item;

/** Read-only item-material check using the same recipe catalog and allocation as crafting. */
public final class RecipeAvailabilityChecker {
    private RecipeAvailabilityChecker() {}

    public static MaterialAvailability check(ServerPlayer player, RecipeAvailabilityKey key) {
        Recipe<?> recipe = CraftRecipeResolver.resolve(player.serverLevel(), key.recipeId());
        if (recipe == null) return MaterialAvailability.UNKNOWN;
        if (HistoryStagesCompat.isRecipeLocked(recipe, player)) return MaterialAvailability.UNKNOWN;
        ModType type = CraftMachineBindingSupport.resolveExecutionModType(player, recipe, key.dimension(), key.machinePos());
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
            specs = MinersDelightCopperPotSupport.adaptIngredientSpecs(specs, recipe, player.serverLevel().registryAccess());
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
            // Availability checks only need variants whose item type can satisfy
            // one of this recipe's ingredients. Unknown custom predicates keep
            // the complete-snapshot fallback so compatibility is not weakened.
            Set<Item> itemTypes = itemTypes(specs);
            var snapshot = itemTypes == null
                    ? endpoint.snapshot(player)
                    : endpoint.snapshot(player, itemTypes);
            if (!snapshot.successful()) return MaterialAvailability.UNKNOWN;
            snapshot.snapshot().orElseThrow().items().forEach(item ->
                    add(available, item.stack(), item.amount()));
        }
        if (GoetyRecipeHandler.isRitualRecipe(recipe)) {
            if (machineLevel == null) return MaterialAvailability.UNKNOWN;
            List<ItemStack> pedestals = GoetyMaterialAvailability.pedestalItems(machineLevel, key.machinePos(), recipe);
            if (pedestals == null) return MaterialAvailability.UNKNOWN;
            pedestals.forEach(stack -> add(available, stack, stack.getCount()));
            player.getInventory().offhand.forEach(stack -> add(available, stack, stack.getCount()));
        }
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
    static List<IngredientSpec> ingredients(Recipe<?> recipe, ItemStack base, ItemStack output) {
        if (CrockPotRecipeHandler.hasCategoryConstraints(recipe)
                || OpenBoundMachineGuiPacket.isFaApplyModifier(recipe)) return null;
        List<IngredientSpec> specs;
        if (ArsDynamicApparatusRecipe.isSupported(recipe)) {
            if (ArsDynamicApparatusRecipe.validatedOutput(recipe, output).isEmpty()) return null;
            specs = ArsDynamicApparatusRecipe.buildMaterials(recipe, output);
        } else if (GoetyDynamicRitualRecipe.isSupported(recipe)) {
            if (GoetyDynamicRitualRecipe.validatedOutput(recipe, output).isEmpty()) return null;
            specs = GoetyDynamicRitualRecipe.buildMaterials(recipe, output);
        } else {
            specs = recipe instanceof CraftingRecipe crafting
                    ? RecipeIngredients.extractCraftingIngredientSpecs(crafting)
                    : RecipeIngredients.extractIngredientSpecs(recipe);
        }
        if (specs == null) return null;
        if (recipe instanceof SmithingTransformRecipe smithing) {
            if (!base.isEmpty() && !smithing.isBaseIngredient(base)) return null;
            specs = SmithingRecipeHandler.requireExactBase(smithing, specs, base);
        }
        if (recipe.getClass().getName().endsWith("ArcaneIteratorRecipe") && !output.isEmpty()) {
            int level = WRRecipeHandler.inferTargetLevel(recipe, output);
            if (level >= 2) {
                ItemStack previous = WRRecipeHandler.buildEnchantedBookOutput(recipe, level - 1);
                if (previous.isEmpty() || specs.isEmpty()) return null;
                specs = new ArrayList<>(specs);
                IngredientSpec center = specs.get(0);
                specs.set(0, new IngredientSpec(
                        StrictNBTIngredient.of(previous), center.count(), center.consumption()));
            }
        }
        return specs;
    }
}
