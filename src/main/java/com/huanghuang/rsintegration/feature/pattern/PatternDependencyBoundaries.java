package com.huanghuang.rsintegration.feature.pattern;

import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;

import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;

import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.CanonicalNbt;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.RecipeDependencyCapture;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RawTagIdentity;
import com.huanghuang.rsintegration.crafting.planning.model.PatternBoundary;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** 同次主线程请求的消费边判定。仅冻结值边界，原生查询对象绝不进入后台图。 */
public final class PatternDependencyBoundaries implements RecipeDependencyCapture.BoundaryResolver {
    private static final PatternBoundary UNKNOWN = new PatternBoundary(null, true);
    private final PatternRequest request;
    private final Map<ResourceLocation, ResourceLocation> forced;
    private final PlanningPreferences preferences;
    private final Set<ResourceLocation> lockedConsumers;
    private final Function<ResourceLocation, Map<Integer, IngredientRef>> lockedPorts;
    private final boolean unconstrained;
    private final Map<MaterialRef, Boolean> explicitOrdinary;
    // 同一个冻结材料描述无需为每个消费者再次解析、复制 NBT。
    private final Map<TargetKey, PatternTarget> targets = new HashMap<>();
    @Nullable private TargetKey lastKey;
    @Nullable private PatternTarget lastTarget;

    private record TargetKey(MaterialRef material, RawTagIdentity identity) {}

    public PatternDependencyBoundaries(PatternRequest request, Map<ResourceLocation, ResourceLocation> forced,
                                      PlanningPreferences preferences, Map<String, ItemStack> locks,
                                      Function<ResourceLocation, Map<Integer, IngredientRef>> lockedPorts) {
        this.request = request;
        this.forced = Map.copyOf(forced);
        this.preferences = preferences;
        this.lockedPorts = lockedPorts;
        this.lockedConsumers = locks.isEmpty() ? Set.of() : new HashSet<>();
        // 显式本次修改仍需保护；历史偏好不等于当前全部消费边受约束。
        // 后续基于原生实际产出与配方证据判断历史偏好是否涉及委托子树。
        this.unconstrained = locks.isEmpty() && forced.isEmpty();
        this.explicitOrdinary = forced.isEmpty() && preferences.recipeChoices().isEmpty()
                ? null : new HashMap<>();
        for (String key : locks.keySet()) {
            int separator = key.indexOf('#');
            if (separator > 0) {
                ResourceLocation consumer = ResourceLocation.tryParse(key.substring(0, separator));
                if (consumer != null) lockedConsumers.add(consumer);
            }
        }
    }

    @Override public void beginSlice() { request.beginSlice(); }
    @Override public void endSlice() { request.endSlice(); }

    @Nullable
    public PatternBoundary rootBoundary(ItemStack verifiedTarget) {
        if (!authorized() || verifiedTarget == null || verifiedTarget.isEmpty()) return null;
        // 流体标记不是原生物品生产目标；当前原生桥未提供流体根请求契约。
        if (verifiedTarget.getItem() instanceof FluidTokenItem) return UNKNOWN;
        if (explicitOrdinary != null && explicitlyOrdinary(
                ImmutableRecipeGraphProjector.material(verifiedTarget, true))) return null;
        return probe(PatternTarget.of(verifiedTarget), unconstrained);
    }

    @Override
    @Nullable
    public PatternBoundary resolve(RecipeNode consumer, int port, IngredientRef input) {
        if (!authorized() || !input.recursive()) return null;
        // 选材锁只约束具有相同候选指纹的逻辑材料口，不能让同配方的其它材料绕过样板。
        if (lockedConsumers.contains(consumer.recipeId())) {
            var lock = lockedPorts.apply(consumer.recipeId()).get(port);
            // 动态输入布局可能与声明不同；无法和实际冻结输入交集的锁不能证明这条边应走普通配方。
            if (lock != null && ImmutableRecipeGraphProjector.narrowFrozenInput(input, lock) != null) return null;
        }
        if (input.alternatives().size() != 1 || input.mixedModes()) {
            // 只有所有候选均明确选择普通/禁止递归，才可保证不绕过玩家的样板优先规则。
            // 只检查已冻结的候选，不枚举或猜测原生样板；全现货仍由普通供料规则判断。
            if (explicitOrdinary != null && input.alternatives().stream().allMatch(this::explicitlyOrdinary)) return null;
            return UNKNOWN;
        }
        var material = input.alternatives().get(0);
        if (explicitlyOrdinary(material)) return null;
        if (!material.isItem() || material.runtimeNbt() || material.constrainedNbt()) return UNKNOWN;
        var mode = input.nbtMatchMode();
        if (mode != NbtMatchMode.ANY && mode != NbtMatchMode.EXACT && mode != NbtMatchMode.STACK_IDENTITY) return UNKNOWN;
        var target = exactTarget(input);
        // 非空样板目录上无法确定具体目标，不等同于样板未命中；现货不足时须明确拒绝。
        if (target == null && mode == NbtMatchMode.ANY) return UNKNOWN;
        if (target == null && mode == NbtMatchMode.STACK_IDENTITY
                && material.nbt().isEmpty() && input.rawTagIdentity() == null) {
            // STACK_IDENTITY 已冻结为实际栈，唯一丢失的信息是 null/空 CompoundTag 的区别。
            // 双未命中才证明这两个可能的精确身份都没有样板；绝不凭命中猜原始身份。
            var absent = request.probe(exactTarget(material, RawTagIdentity.ABSENT));
            var empty = request.probe(exactTarget(material, RawTagIdentity.EMPTY));
            return absent == PatternRequest.Decision.MISS && empty == PatternRequest.Decision.MISS
                    ? null : UNKNOWN;
        }
        // 活跃选材/强制路线及特殊消费契约仍不授予未经验证的执行资格；
        // 历史偏好仅在完整原生任务证据取得后检查真正相关的产出或配方。
        boolean supported = input.role() == DemandRole.CONSUMED && input.transition() == null
                && input.slotBinding() == null && unconstrained;
        return target == null ? UNKNOWN : probe(target, supported);
    }

    private boolean authorized() {
        return request.stamp().mode() == PatternStamp.Mode.AUTHORIZED || request.stamp().mode() == PatternStamp.Mode.INDETERMINATE;
    }

    private boolean explicitlyOrdinary(MaterialRef material) {
        // 偏好键含 NBT 摘要，不能在空强制表中仍为每个消费端口重新计算。
        // 非空偏好在整个请求中不变，缓存仅限按目标判断的部分；消费端锁仍独立处理。
        return explicitOrdinary != null && explicitOrdinary.computeIfAbsent(material, key ->
                !forced.isEmpty() && (forced.containsKey(key.itemId()) || forced.containsKey(PlanningPreferences.preferenceKey(key)))
                        || preferences.choiceFor(key) != null);
    }

    @Nullable
    private PatternBoundary probe(@Nullable PatternTarget target, boolean supported) {
        if (target == null) return UNKNOWN;
        return switch (request.probe(target)) {
            case MISS -> null;
            case HIT -> supported ? new PatternBoundary(target, false)
                    : new PatternBoundary(target, true, PatternBoundary.Reason.ACTIVE_CONSTRAINT);
            case UNKNOWN -> new PatternBoundary(target, true, PatternBoundary.Reason.LOOKUP_UNVERIFIED);
        };
    }

    @Nullable
    private PatternTarget exactTarget(IngredientRef input) {
        var material = input.alternatives().get(0);
        var identity = input.rawTagIdentity();
        if (identity == null && material.nbt().isEmpty()) return null;
        if (identity == null && input.nbtMatchMode() == NbtMatchMode.ANY) return null;
        return exactTarget(material, identity);
    }

    @Nullable
    private PatternTarget exactTarget(MaterialRef material, @Nullable RawTagIdentity identity) {
        // 相邻端口常引用同一份材料。只复用冻结身份，消费约束和权限仍由各自的入口判定。
        if (lastKey != null && lastKey.identity() == identity && lastKey.material().equals(material)) {
            return lastTarget;
        }
        var key = new TargetKey(material, identity);
        var target = targets.computeIfAbsent(key, PatternDependencyBoundaries::freezeTarget);
        lastKey = key;
        lastTarget = target;
        return target;
    }

    @Nullable
    private static PatternTarget freezeTarget(TargetKey key) {
        var material = key.material();
        var identity = key.identity();
        var item = BuiltInRegistries.ITEM.get(material.itemId());
        CompoundTag tag;
        if (identity == RawTagIdentity.ABSENT) tag = null;
        else if (identity == RawTagIdentity.EMPTY) tag = new CompoundTag();
        else {
            // fromKnownTag 在取所有权时复制一次，查询栈在实际点查时再构造并校验能力。
            tag = CanonicalNbt.readOnlyTag(material.nbt());
            if (tag == null || tag.isEmpty()) return null;
        }
        return PatternTarget.fromKnownTag(item, tag);
    }
}
