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
        // 流体凭据只在本地配方与账本之间传递，不能按凭据件数向 RS 下单。
        if (FluidTokenItem.isToken(verifiedTarget)) return null;
        if (explicitOrdinary != null && explicitlyOrdinary(
                ImmutableRecipeGraphProjector.material(verifiedTarget, true))) return null;
        return probe(PatternTarget.of(verifiedTarget));
    }

    @Override
    @Nullable
    public PatternBoundary resolve(RecipeNode consumer, int port, IngredientRef input) {
        if (!authorized() || !input.recursive()) return null;
        // 只有普通消耗的单一物品可由原生样板接管。其他需求保留原有选材、
        // 流体生产、返还和外部供料路径，递归时仍逐口判断生产配方的物品原料。
        if (input.role() != DemandRole.CONSUMED || input.transition() != null || input.slotBinding() != null
                || input.alternatives().size() != 1 || input.mixedModes()) return null;
        var material = input.alternatives().get(0);
        if (!staticItem(material, input.nbtMatchMode()) || explicitlyOrdinary(material)) return null;
        // 选材锁只约束具有相同候选指纹的逻辑材料口，不能让同配方的其它材料绕过样板。
        if (lockedConsumers.contains(consumer.recipeId())) {
            var lock = lockedPorts.apply(consumer.recipeId()).get(port);
            // 动态输入布局可能与声明不同；无法和实际冻结输入交集的锁不能证明这条边应走普通配方。
            if (lock != null && ImmutableRecipeGraphProjector.narrowFrozenInput(input, lock) != null) return null;
        }
        // 无法还原原始标签时不猜测委托身份，仍由普通配方按原始条件匹配。
        return probe(exactTarget(input));
    }

    static boolean staticItem(MaterialRef material, NbtMatchMode mode) {
        return material.isItem() && !material.runtimeNbt() && !material.constrainedNbt()
                && (mode == NbtMatchMode.ANY || mode == NbtMatchMode.EXACT || mode == NbtMatchMode.STACK_IDENTITY);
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
    private PatternBoundary probe(@Nullable PatternTarget target) {
        // 仅实际发起的精确查询失败才是 LOOKUP_UNVERIFIED。
        if (target == null) return null;
        return switch (request.probe(target)) {
            case MISS -> null;
            case HIT -> unconstrained ? new PatternBoundary(target, false)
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
        if (item instanceof FluidTokenItem) return null;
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
