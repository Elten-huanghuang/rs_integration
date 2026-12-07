package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.RecipeNode;
import net.minecraft.world.item.ItemStack;
import net.minecraft.nbt.CompoundTag;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
        return "smithing".equals(recipe.modTypeId()) && recipe.inputs().size() == 3 ? 1 : -1;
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
        List<MaterialRef> bases = base.alternatives().stream()
                .map(material -> new MaterialRef(material.itemId(), wanted.nbt()))
                .filter(material -> ImmutableRecipeGraphProjector.matchesIngredient(material, base)).toList();
        return bases.isEmpty() ? null : bind(recipe, port, bases, wanted);
    }

    @Nullable
    static RecipeNode bindStock(RecipeNode recipe, int port, MaterialRef actual) {
        if (actual.runtimeNbt() || actual.constrainedNbt()
                || !ImmutableRecipeGraphProjector.matchesIngredient(actual, recipe.inputs().get(port))) return null;
        return bind(recipe, port, List.of(actual), new MaterialRef(recipe.output().itemId(), actual.nbt()));
    }

    private static RecipeNode bind(RecipeNode recipe, int port, List<MaterialRef> sources, MaterialRef output) {
        List<IngredientRef> inputs = new ArrayList<>(recipe.inputs());
        IngredientRef base = inputs.get(port);
        inputs.set(port, new IngredientRef(sources, base.count(), NbtMatchMode.EXACT,
                base.role(), base.recursive(), base.slotBinding()));
        return recipe.withOutputAndInputs(output, inputs);
    }
}
