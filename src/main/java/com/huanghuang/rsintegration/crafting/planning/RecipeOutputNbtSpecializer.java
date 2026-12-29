package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import net.minecraft.world.item.ItemStack;
import net.minecraft.nbt.CompoundTag;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 将确定的冻结输入或目标转成带有产物证据的配方候选。 */
public final class RecipeOutputNbtSpecializer {
    private static volatile Map<String, Rule> rules = Map.of();

    private RecipeOutputNbtSpecializer() {}

    @FunctionalInterface
    public interface FreezeOutput {
        @Nullable MaterialRef freeze(ItemStack declared, List<IngredientSpec> inputs);
    }

    /** 只接受值，禁止捕获世界、注册表或活物品。null 表示无法证明此变体。 */
    @FunctionalInterface
    public interface FrozenOutput {
        @Nullable RecipeNode bind(RecipeNode recipe, MaterialRef wanted, NbtMatchMode mode);
    }

    private record Rule(FreezeOutput freeze, FrozenOutput bind) {}

    public static synchronized void register(String type, FreezeOutput freeze, FrozenOutput bind) {
        var registered = new LinkedHashMap<>(rules);
        registered.putIfAbsent(type, new Rule(Objects.requireNonNull(freeze), CustomNbtMatcher.stateless(bind)));
        rules = Map.copyOf(registered);
    }

    @Nullable
    static MaterialRef freezeOutput(String type, MaterialRef output, ItemStack declared, List<IngredientSpec> inputs) {
        var rule = rules.get(type);
        if (rule == null) return output;
        PlanningThreadContext.requireMainThread("freeze recipe output");
        return rule.freeze().freeze(declared, inputs);
    }

    @Nullable
    public static CompoundTag copyTag(MaterialRef material) {
        var tag = PlanningLookupCache.readOnlyTag(material.nbt());
        return tag == null ? null : tag.copy();
    }

    static int stateInput(RecipeNode recipe) {
        return recipe.outputNbtCopy() == null ? -1 : recipe.outputNbtCopy().port();
    }

    static boolean canBind(RecipeNode recipe, NbtMatchMode mode) {
        return stateInput(recipe) >= 0 || mode.custom() && recipe.output().constrainedNbt()
                && rules.containsKey(recipe.modTypeId());
    }

    @Nullable
    static RecipeNode bindDemand(RecipeNode recipe, MaterialRef wanted, NbtMatchMode mode) {
        if (wanted.runtimeNbt() || wanted.constrainedNbt()
                || wanted.kind() != recipe.output().kind()
                || !wanted.itemId().equals(recipe.output().itemId())) return null;
        if (mode.custom() && recipe.output().constrainedNbt()) {
            var rule = rules.get(recipe.modTypeId());
            return rule == null ? null : rule.bind().bind(recipe, wanted, mode);
        }
        int port = stateInput(recipe);
        if (port < 0 || wanted.nbt().isEmpty() && mode != NbtMatchMode.EXACT) return null;
        IngredientRef base = recipe.inputs().get(port);
        var bases = new LinkedHashSet<MaterialRef>();
        for (MaterialRef choice : base.alternatives()) {
            var matching = new MaterialRef(choice.itemId(), wanted.nbt());
            if (wanted.nbt().equals(copiedNbt(recipe, matching))
                    && RecipeMaterialProjection.matchesIngredient(matching, base)) bases.add(matching);
            if (recipe.outputNbtCopy() != null && wanted.nbt().equals(recipe.outputNbtCopy().defaultNbt())) {
                var blank = new MaterialRef(choice.itemId(), "");
                if (RecipeMaterialProjection.matchesIngredient(blank, base)) bases.add(blank);
            }
        }
        return bases.isEmpty() ? null : bind(recipe, port, List.copyOf(bases), wanted);
    }

    @Nullable
    static RecipeNode bindStock(RecipeNode recipe, int port, MaterialRef actual) {
        if (actual.runtimeNbt() || actual.constrainedNbt()
                || !RecipeMaterialProjection.matchesIngredient(actual, recipe.inputs().get(port))) return null;
        return bind(recipe, port, List.of(actual), new MaterialRef(recipe.output().itemId(), copiedNbt(recipe, actual)));
    }

    private static String copiedNbt(RecipeNode recipe, MaterialRef input) {
        return recipe.outputNbtCopy() != null && input.nbt().isEmpty()
                ? recipe.outputNbtCopy().defaultNbt() : input.nbt();
    }

    private static RecipeNode bind(RecipeNode recipe, int port, List<MaterialRef> sources, MaterialRef output) {
        List<IngredientRef> inputs = new ArrayList<>(recipe.inputs());
        IngredientRef base = inputs.get(port);
        var specializedInput = new IngredientRef(sources, base.count(), NbtMatchMode.EXACT,
                base.role(), base.recursive(), base.slotBinding())
                .withRawTagIdentity(sources.equals(base.alternatives()) ? base.rawTagIdentity() : null);
        // 保留禁用/未命中时原有的冻结行为；只能在存在委托边时保留并重新核验边界。
        inputs.set(port, base.patternBoundary() == null ? specializedInput : base.withPredicate(specializedInput));
        var specialized = recipe.withOutputAndInputs(output, inputs);
        return recipe.outputNbtCopy() == null ? specialized : specialized.withBoundExecutionOutput();
    }
}
