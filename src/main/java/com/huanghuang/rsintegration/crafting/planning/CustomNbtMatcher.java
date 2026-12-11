package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.lang.reflect.Modifier;
import java.util.Objects;
import java.util.function.Predicate;

/** 在模组装配时注册；规划线程只读取从配方冻结下来的材料身份和 NBT。 */
public final class CustomNbtMatcher {
    private static volatile Map<NbtMatchMode, Rule> rules = Map.of();
    private static volatile Map<ResourceLocation, FrozenPredicate> equivalences = Map.of();

    private CustomNbtMatcher() {}

    @FunctionalInterface
    public interface FreezeRequirement {
        @Nullable CompoundTag freeze(Ingredient ingredient);
    }

    /** 实现必须是无状态纯函数。参数是 NBT 的副本，不含物品、世界或注册表引用。 */
    @FunctionalInterface
    public interface FrozenPredicate {
        boolean matches(@Nullable CompoundTag expected, @Nullable CompoundTag actual);
    }

    record Rule(NbtMatchMode mode, Predicate<Ingredient> claims, FreezeRequirement requirement,
                FrozenPredicate predicate) {}

    public static synchronized void register(NbtMatchMode mode, Predicate<Ingredient> claims,
                                             FreezeRequirement requirement, FrozenPredicate predicate) {
        if (!mode.custom()) throw new IllegalArgumentException("只能注册自定义 NBT 匹配模式");
        var updated = new LinkedHashMap<>(rules);
        updated.putIfAbsent(mode, new Rule(mode, Objects.requireNonNull(claims),
                Objects.requireNonNull(requirement), stateless(predicate)));
        rules = Collections.unmodifiableMap(updated);
    }

    public static synchronized void registerEquivalence(ResourceLocation item, FrozenPredicate predicate) {
        var updated = new LinkedHashMap<>(equivalences);
        updated.putIfAbsent(item, stateless(predicate));
        equivalences = Map.copyOf(updated);
    }

    static <T> T stateless(T function) {
        Objects.requireNonNull(function);
        for (var field : function.getClass().getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers())) {
                throw new IllegalArgumentException("冻结后的 NBT 规则不得捕获实例状态");
            }
        }
        return function;
    }

    @Nullable
    static Rule ruleFor(Ingredient ingredient) {
        PlanningThreadContext.requireMainThread("freeze custom ingredient");
        for (Rule rule : rules.values()) {
            if (rule.claims().test(ingredient)) return rule;
        }
        return null;
    }

    static boolean matches(NbtMatchMode mode, MaterialRef expected, MaterialRef actual) {
        Rule rule = rules.get(mode);
        return rule != null && matches(rule.predicate(), expected, actual);
    }

    static boolean equivalent(MaterialRef expected, MaterialRef actual) {
        if (equivalences.isEmpty() || expected.nbt().isEmpty() || actual.nbt().isEmpty()) return false;
        var predicate = equivalences.get(expected.itemId());
        return predicate != null && matches(predicate, expected, actual);
    }

    private static boolean matches(FrozenPredicate predicate, MaterialRef expected, MaterialRef actual) {
        var expectedTag = PlanningLookupCache.readOnlyTag(expected.nbt());
        var actualTag = PlanningLookupCache.readOnlyTag(actual.nbt());
        return predicate.matches(expectedTag == null ? null : expectedTag.copy(),
                actualTag == null ? null : actualTag.copy());
    }
}
