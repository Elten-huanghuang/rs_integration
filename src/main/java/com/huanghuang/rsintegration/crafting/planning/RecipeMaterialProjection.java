package com.huanghuang.rsintegration.crafting.planning;

import com.google.gson.JsonElement;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.CanonicalNbt;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RawTagIdentity;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.crafting.PartialNBTIngredient;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.Set;

/** 纯材料投影与配料匹配原语，位于规划图投影器下方，供转换/特化/闭包共同依赖。 */
public final class RecipeMaterialProjection {
    private RecipeMaterialProjection() {}

    static boolean partialNbtMatches(String expectedSnbt, String actualSnbt) {
        return PlanningLookupCache.matchesNbt(expectedSnbt, actualSnbt, true);
    }

    /** 精确匹配同时兼容原版和 CraftTweaker 未损坏耐久工具的两种标记形式。 */
    static boolean exactNbtMatches(String expectedSnbt, String actualSnbt) {
        return PlanningLookupCache.matchesNbt(expectedSnbt, actualSnbt, false);
    }

    static boolean matchesIngredient(MaterialRef actual, IngredientRef ingredient) {
        if (ingredient.transition() instanceof FrozenInputTransition ft && !ft.accepts(actual)) return false;
        Boolean cached = PlanningLookupCache.lookupIngredientMatch(actual, ingredient);
        if (cached != null) return cached;
        boolean result = matchesIngredientUncached(actual, ingredient);
        PlanningLookupCache.recordIngredientMatch(actual, ingredient, result);
        return result;
    }

    private static boolean matchesIngredientUncached(MaterialRef actual, IngredientRef ingredient) {
        for (int i = 0; i < ingredient.alternatives().size(); i++) {
            if (matchesAlternative(actual, ingredient.alternatives().get(i), ingredient.modeAt(i))) return true;
        }
        return false;
    }

    /** 单个替代项的相同匹配语义，供可暂停探测逐项计费。 */
    static boolean matchesAlternative(MaterialRef actual, MaterialRef expected, NbtMatchMode mode) {
        if (actual.kind() != expected.kind()
                || !actual.resourceId().equals(expected.resourceId())) return false;
        if (mode == NbtMatchMode.ANY) return true;
        if (mode == NbtMatchMode.STACK_IDENTITY) {
            return !actual.runtimeNbt() && !actual.constrainedNbt() && actual.equals(expected);
        }
        if (actual.runtimeNbt()) return false;
        if (mode.custom()) return CustomNbtMatcher.matches(mode, expected, actual);
        // 继承数值的下限不能冒充实际输出的完整 NBT。
        if (actual.constrainedNbt()) return false;
        if (mode == NbtMatchMode.EXACT
                ? exactNbtMatches(expected.nbt(), actual.nbt())
                : partialNbtMatches(expected.nbt(), actual.nbt())) return true;
        if (CustomNbtMatcher.equivalent(expected, actual)) return true;
        // Purity 只补偿普通 NBT 精确比较无法表达的元数据差异，必须放在
        // 普通比较之后，避免为完全相同的药水重复构建和解析状态。
        if (mode == NbtMatchMode.EXACT
                && matchesPotionPuritySemantics(expected, actual)) return true;

        return false;
    }

    private static boolean matchesPotionPuritySemantics(MaterialRef expected, MaterialRef actual) {
        if (!expected.isItem() || !actual.isItem()
                || expected.runtimeNbt() || actual.runtimeNbt()
                || !isVanillaPotionId(expected.itemId())
                || !expected.itemId().equals(actual.itemId())) return false;
        return IngredientMatcher.matchesPotionPurityBridge(
                PlanningLookupCache.readOnlyTag(expected.nbt()),
                PlanningLookupCache.readOnlyTag(actual.nbt()));
    }

    static boolean isVanillaPotionId(ResourceLocation itemId) {
        return "minecraft".equals(itemId.getNamespace())
                && ("potion".equals(itemId.getPath())
                || "splash_potion".equals(itemId.getPath())
                || "lingering_potion".equals(itemId.getPath()));
    }

    @Nullable
    static IngredientRef projectIngredient(IngredientSpec spec) {
        return simpleIngredient(spec.ingredient(), spec.count(), spec.role());
    }

    @Nullable
    static IngredientRef projectIngredient(ScaledIngredientSpec spec) {
        return simpleIngredient(spec.ingredient(), spec.count(), spec.role());
    }

    @Nullable
    private static IngredientRef simpleIngredient(Ingredient ingredient, long count, DemandRole role) {
        return switch (role) {
            case CONSUMED, CONTAINER_RETURNING, CATALYST -> projectIngredient(ingredient, count, role);
            default -> null;
        };
    }

    @Nullable
    static IngredientRef projectIngredient(Ingredient ingredient, long count, DemandRole role) {
        if (ingredient instanceof CompoundIngredient compound) {
            Map<MaterialRef, Set<NbtMatchMode>> branches = new LinkedHashMap<>();
            RawTagIdentity identity = null;
            boolean first = true;
            for (Ingredient child : compound.getChildren()) {
                IngredientRef projected = projectIngredient(child, count, role);
                if (projected == null) return null;
                if (first) identity = projected.rawTagIdentity();
                else if (identity != projected.rawTagIdentity()) identity = null;
                first = false;
                for (int i = 0; i < projected.alternatives().size(); i++) {
                    branches.computeIfAbsent(projected.alternatives().get(i),
                            ignored -> EnumSet.noneOf(NbtMatchMode.class)).add(projected.modeAt(i));
                }
            }
            if (branches.isEmpty()) return null;
            List<MaterialRef> alternatives = new ArrayList<>();
            List<NbtMatchMode> modes = new ArrayList<>();
            branches.forEach((material, branchModes) -> {
                for (NbtMatchMode mode : branchModes) {
                    alternatives.add(material);
                    modes.add(mode);
                }
            });
            return new IngredientRef(alternatives, count, modes.get(0), role, true, null, modes)
                    .withRawTagIdentity(alternatives.size() == 1 ? identity : null);
        }
        var custom = CustomNbtMatcher.ruleFor(ingredient);
        if (custom != null) {
            CompoundTag requirement = custom.requirement().freeze(ingredient);
            if (requirement == null) return null;
            Set<MaterialRef> alternatives = new LinkedHashSet<>();
            String nbt = requirement.toString();
            for (ItemStack candidate : ingredient.getItems()) {
                if (!candidate.isEmpty()) alternatives.add(new MaterialRef(
                        BuiltInRegistries.ITEM.getKey(candidate.getItem()), nbt));
            }
            return alternatives.isEmpty() ? null : new IngredientRef(List.copyOf(alternatives),
                    count, custom.mode(), role);
        }
        boolean strictNbt = IngredientMatcher.requiresNbt(ingredient);
        NbtMatchMode matchMode = vanillaNbtMatchMode(ingredient);
        Set<MaterialRef> alternatives = new LinkedHashSet<>();
        ItemStack prototype = null;
        boolean unique = true;
        for (ItemStack candidate : ingredient.getItems()) {
            if (candidate.isEmpty()) continue;
            alternatives.add(material(candidate, strictNbt));
            if (prototype == null) prototype = candidate;
            else if (prototype.getItem() != candidate.getItem()
                    || !Objects.equals(prototype.getTag(), candidate.getTag())) unique = false;
        }
        if (alternatives.isEmpty()) return null;
        RawTagIdentity identity = null;
        // 仅保存最小身份标记，避免为全局目录持有另一个 ItemStack/NBT 副本。
        // 多选、部分匹配及未实际保留的标签不构成具体原生目标。
        if (unique && prototype != null && prototype.areCapsCompatible((CapabilityDispatcher) null)
                && alternatives.size() == 1
                && (matchMode == NbtMatchMode.EXACT || matchMode == NbtMatchMode.ANY)
                && alternatives.iterator().next().isItem()) {
            CompoundTag tag = prototype.getTag();
            if (tag == null) identity = RawTagIdentity.ABSENT;
            else if (tag.isEmpty()) identity = RawTagIdentity.EMPTY;
            else if (strictNbt) identity = RawTagIdentity.PRESENT;
        }
        return new IngredientRef(List.copyOf(alternatives), count, matchMode, role, true, null,
                List.of(), null, identity, null);
    }

    private static boolean isPartialNbtIngredient(Ingredient ingredient) {
        if (ingredient instanceof PartialNBTIngredient) return true;
        for (Class<?> type = ingredient.getClass(); type != null; type = type.getSuperclass()) {
            if (isPartialNbtIngredientClass(type.getName())) return true;
        }
        try {
            return containsPartialTagType(ingredient.toJson());
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    static NbtMatchMode nbtMatchMode(Ingredient ingredient) {
        var custom = CustomNbtMatcher.ruleFor(ingredient);
        if (custom != null && custom.requirement().freeze(ingredient) != null) return custom.mode();
        return vanillaNbtMatchMode(ingredient);
    }

    private static NbtMatchMode vanillaNbtMatchMode(Ingredient ingredient) {
        if (!IngredientMatcher.requiresNbt(ingredient)) return NbtMatchMode.ANY;
        return isPartialNbtIngredient(ingredient) ? NbtMatchMode.PARTIAL : NbtMatchMode.EXACT;
    }

    static boolean containsPartialTagType(JsonElement json) {
        if (json == null || json.isJsonNull()) return false;
        if (json.isJsonPrimitive()) {
            return json.getAsJsonPrimitive().isString()
                    && "crafttweaker:partial_tag".equals(json.getAsString());
        }
        if (json.isJsonArray()) {
            for (JsonElement child : json.getAsJsonArray()) {
                if (containsPartialTagType(child)) return true;
            }
            return false;
        }
        for (Map.Entry<String, JsonElement> entry : json.getAsJsonObject().entrySet()) {
            if (containsPartialTagType(entry.getValue())) return true;
        }
        return false;
    }

    static boolean isPartialNbtIngredientClass(String className) {
        return "com.blamejared.crafttweaker.api.ingredient.type.IngredientPartialTag"
                .equals(className);
    }

    static MaterialRef material(ItemStack stack, boolean includeNbt) {
        var fluid = FluidTokenItem.resource(stack);
        if (fluid != null) {
            return MaterialRef.fluid(fluid.id(), includeNbt ? CanonicalNbt.exactSnbt(fluid.identity()) : "");
        }
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (id == null) throw new IllegalArgumentException("Unregistered item in planning snapshot");
        String nbt = includeNbt ? CanonicalNbt.exactSnbt(stack.getTag()) : null;
        return new MaterialRef(id, nbt == null ? "" : nbt);
    }
}
