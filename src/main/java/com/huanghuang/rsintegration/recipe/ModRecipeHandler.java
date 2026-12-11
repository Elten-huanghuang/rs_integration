package com.huanghuang.rsintegration.recipe;
import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.recipe.OutputSemantics;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.model.FrozenTerminalPlan;
import java.util.ArrayList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;

/**
 * Per-mod recipe handler — encapsulates ingredient extraction, result retrieval,
 * and secondary output discovery for a specific mod's recipe patterns.
 *
 * <p>Replaces legacy reflection fallback and
 * {@code ModRecipeIndex} with a single extension point per mod.</p>
 */
public interface ModRecipeHandler {

    /**
     * claim 是配方语义的归属判定，不按注册顺序决定。
     * 数字越大越优先，层级从通用回退到具体机器族依次升高。
     */
    int CLAIM_PRIORITY_GENERIC = -1_000;
    int CLAIM_PRIORITY_VANILLA_FAMILY = -500;
    int CLAIM_PRIORITY_MOD_FAMILY = -100;
    int CLAIM_PRIORITY_SPECIALIZED = 0;

    @Nonnull
    ModType modType();

    /**
     * 该处理器为具体配方声明的执行机器类型。
     *
     * <p>一个处理器只服务一种机器时沿用 {@link #modType()}；当同一个处理器覆盖
     * 多种彼此独立的机器（例如 Ars Nouveau 的注魔台、附魔装置和抄写台）时必须
     * 按配方覆盖，否则绑定检查会拿错机器类型去找绑定，最终误报“没有可用的已绑定机器”。</p>
     */
    @Nonnull
    default ModType modType(@Nonnull Recipe<?> recipe) {
        return modType();
    }

    /** Quick check: does this handler claim responsibility for the given recipe? */
    boolean canHandle(@Nonnull Recipe<?> recipe);

    /** 数值越大越优先；同优先级且同时命中时视为配方 claim 冲突。 */
    default int claimPriority() {
        return CLAIM_PRIORITY_SPECIALIZED;
    }

    /** Whether {@link #canHandle} depends only on the recipe class. */
    default boolean cacheByRecipeClass() {
        return true;
    }

    /** Whether this handler's ingredient semantics override generic CraftTweaker probes. */
    default boolean preferHandlerIngredients() {
        return false;
    }

    /** Runtime requirements that are intentionally not consumed as ingredients. */
    default boolean isAvailableForPlanning(@Nonnull Recipe<?> recipe,
                                           @Nullable ServerPlayer player) {
        return true;
    }

    /**
     * Whether one concrete bound machine can execute this recipe. This is used
     * by both recursive candidate pruning and final machine enumeration, so a
     * recipe accepted during planning cannot later be routed to an incompatible
     * machine family or tier.
     */
    default boolean isCompatibleBinding(@Nonnull Recipe<?> recipe,
                                        @Nullable String blockKey) {
        return true;
    }

    /** Extract the primary result item for display/indexing purposes. */
    @Nonnull
    ItemStack getResultItem(@Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access);

    /** Extract ingredients with their required counts. Returns null if this handler cannot parse the recipe. */
    @Nullable
    List<IngredientSpec> getIngredients(Recipe<?> recipe);

    /**
     * 按已冻结的目标产物选择实际材料。
     *
     * <p>共享 {@code CustomRecipe}（例如 Quark 的台阶转方块）没有固定材料列表，
     * 必须由目标产物反查。默认返回 {@code null} 表示材料与目标无关；返回空列表
     * 表示该目标无法解析，执行侧必须失败而不是按空材料放行。</p>
     */
    @Nullable
    default List<IngredientSpec> getTargetIngredients(
            @Nonnull Recipe<?> recipe,
            @Nullable ItemStack targetOutput) {
        return null;
    }

    /**
     * 返回允许进入递归合成图的整批材料。运行时专用资源可以在这里移除，同时继续
     * 保留在 {@link #getIngredients(Recipe)} 中，供实际预留和机器执行使用。
     */
    @Nonnull
    default List<ScaledIngredientSpec> getRecursiveScaledIngredients(
            @Nonnull Recipe<?> recipe,
            @Nullable List<ScaledIngredientSpec> ingredients) {
        return ingredients == null ? List.of() : ingredients;
    }

    /** 根据已绑定机器的实际状态调整递归材料；默认保持配方声明。 */
    @Nonnull
    default List<IngredientSpec> getPlanningIngredients(
            @Nonnull Recipe<?> recipe,
            @Nullable ServerPlayer player,
            @Nonnull List<IngredientSpec> ingredients,
            boolean inferenceRequested) {
        return getPlanningIngredients(recipe, player, ingredients);
    }

    /** 是否属于需要玩家手动确认单次执行的特殊仪式。 */
    default boolean isManualConfirmationRecipe(@Nonnull Recipe<?> recipe) {
        return false;
    }

    /** 是否禁止走跳过图规划的直出捷径（例如切割板依赖工具校验）。 */
    default boolean blocksDirectTerminalShortcut(@Nonnull Recipe<?> recipe) {
        return false;
    }

    default List<IngredientSpec> getPlanningIngredients(
            @Nonnull Recipe<?> recipe, @Nullable ServerPlayer player,
            @Nullable List<IngredientSpec> ingredients) {
        return ingredients == null ? List.of() : ingredients;
    }

    /** 回调只能在服务端线程进行；选中的配方必须使用目录中的冻结节点参与求解。 */
    default boolean requiresFrozenPlanningRoot(@Nonnull Recipe<?> recipe) {
        return false;
    }

    default boolean requiresFrozenPlanningRoot(Recipe<?> recipe, @Nullable ItemStack selected) {
        return requiresFrozenPlanningRoot(recipe);
    }

    /** 有独立端口声明的终端可保留不会递归生产、但仍需实物的配料。 */
    default List<ScaledIngredientSpec> getScaledTerminalIngredients(Recipe<?> recipe,
            List<ScaledIngredientSpec> ingredients) {
        return getRecursiveScaledIngredients(recipe, ingredients);
    }

    /** 冻结终端真实端口；返回 null 时使用常规物品配料投影。 */
    @Nullable
    default List<IngredientRef> freezeTerminalInputs(Recipe<?> recipe,
            List<ScaledIngredientSpec> lockedItems, int operations) {
        return null;
    }

    /** 选中的配方由执行侧复核；应用层只冻结并规划它的材料前缀。 */
    default boolean usesFrozenTerminalPrefix(@Nonnull Recipe<?> recipe) {
        return false;
    }

    /** 对按实际机器状态拆批的终端，在主线程冻结炉次和实物端口。 */
    @Nullable
    default FrozenTerminalPlan freezeTerminal(Recipe<?> recipe, ServerPlayer player,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position, int operations,
            List<ScaledIngredientSpec> inputs, Map<StackKey, Long> available) {
        return null;
    }

    /** 终端一次物理启动能处理的份数；默认不拆分终端节点。 */
    default int terminalBatchLimit(Recipe<?> recipe) { return Integer.MAX_VALUE; }

    /**
     * Total quantity required for one input when planning a multi-execution order.
     * Most inputs use their demand role directly; machine handlers may override
     * this when one physical cycle covers several logical executions.
     */
    default int requiredIngredientCount(@Nonnull Recipe<?> recipe,
                                        @Nonnull IngredientSpec spec,
                                        int inputIndex, int executions) {
        return RecipeConsumption.requiredCount(spec, executions);
    }

    default long requiredIngredientCountLong(@Nonnull Recipe<?> recipe,
                                             @Nonnull IngredientSpec spec,
                                             int inputIndex, long executions) {
        if (executions <= Integer.MAX_VALUE) {
            return requiredIngredientCount(recipe, spec, inputIndex, (int) executions);
        }
        return RecipeConsumption.requiredCount(spec, executions);
    }

    /** Secondary/byproduct outputs. Default empty — most mods don't have them. */
    @Nonnull
    default boolean isStaticVanillaHandler() { return false; }

    default boolean hasCustomSecondaryOutputs(@Nonnull Recipe<?> recipe) { return false; }

    default List<ItemStack> getSecondaryOutputs(@Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        return List.of();
    }

    /**
     * 声明单次操作的完整输出合同。默认实现把主产物和副产物投影为确定输出，
     * 新处理器可以覆盖该方法保留概率、数量范围和动态身份。
     */
    @Nonnull
    default List<RecipeOutputSpec> getDeclaredOutputs(
            @Nonnull Recipe<?> recipe,
            @Nonnull RegistryAccess access
    ) {
        List<RecipeOutputSpec> outputs = new ArrayList<>();
        ItemStack primary = getResultItem(recipe, access);
        if (!primary.isEmpty()) {
            boolean runtimeNbt = hasRuntimeDependentPrimaryNbt(recipe);
            Integer nbtSource = runtimeNbt ? getPrimaryOutputNbtSourceInput(recipe) : null;
            boolean unknownIdentity = runtimeNbt && nbtSource == null;
            int count = primary.getCount();
            outputs.add(RecipeOutputSpec.item(
                    MaterialKey.of(unknownIdentity ? new ItemStack(primary.getItem()) : primary),
                    count, count, count, OutputKind.PRIMARY,
                    OutputProbability.guaranteed(), unknownIdentity, nbtSource
            ));
        }
        for (ItemStack secondary : getSecondaryOutputs(recipe, access)) {
            if (secondary == null || secondary.isEmpty()) continue;
            outputs.add(RecipeOutputSpec.item(
                    MaterialKey.of(secondary),
                    secondary.getCount(),
                    OutputKind.SECONDARY
            ));
        }
        return List.copyOf(outputs);
    }

    /**
     * 资源感知处理器可一次性提交完整的不可变配方节点。
     *
     * <p>返回 null 表示沿用旧物品投影；返回空列表表示该处理器负责资源投影，
     * 但当前配方没有可递归的确定性输出。</p>
     */
    @Nullable
    default List<RecipeNode> projectImmutableRecipes(@Nonnull Recipe<?> recipe) {
        return null;
    }

    /** 资源感知处理器可声明无显式 target 时的权威根资源。 */
    @Nullable
    default MaterialRef preferredImmutableOutput(@Nonnull Recipe<?> recipe) {
        return null;
    }

    /** 配方是否声明了必须由流体存储接收的标准输出。 */
    default boolean hasFluidOutputs(@Nonnull Recipe<?> recipe) {
        return false;
    }

    /** 是否由处理器提供完整声明输出，而不是仅依赖主产物/副产物兼容投影。 */
    default boolean hasStructuredOutputContract(@Nonnull Recipe<?> recipe) {
        return false;
    }

    /** 结构化处理器只声明输出合同，确定性、随机性及目标补做统一从这里推导。 */
    @Nonnull
    default List<? extends OutputSemantics> getOutputSemantics(@Nonnull Recipe<?> recipe) {
        return getDeclaredOutputs(recipe, RegistryAccess.EMPTY);
    }

    /** 显式保证该族可按固定耗料与唯一产物重放。分支采集器仍须核验槽位与余料。 */
    default boolean supportsFixedBranchPlanning(Recipe<?> recipe) { return false; }

    /** 按非空配方输入的顺序声明真实槽位；未声明的机器保留现有兼容路由。 */
    default Map<Integer, MachineSlotBinding> machineSlotBindings(Recipe<?> recipe) { return Map.of(); }

    /** 单次执行能否保证产出 {@link #getResultItem} 返回的物品。 */
    default boolean hasDeterministicPrimaryOutput(@Nonnull Recipe<?> recipe) {
        return !hasStructuredOutputContract(recipe)
                || OutputSemantics.hasDeterministicPrimary(getOutputSemantics(recipe));
    }

    /**
     * 该配方是否存在随机（概率）产物。
     *
     * <p>结构化合同按每个输出的必出下限与最大数量推导，不把随机副产物等同于
     * 主产物不可递归。尚未声明结构化合同的旧处理器仍需显式覆盖本方法。</p>
     */
    default boolean hasRandomizedOutputs(@Nonnull Recipe<?> recipe) {
        return hasStructuredOutputContract(recipe)
                && OutputSemantics.hasRandomizedOutputs(getOutputSemantics(recipe));
    }

    /**
     * 通用判定：配方是否具备「可以进纯图」的确定性语义。
     *
     * <p>结构化合同只要求主产物存在正数必出下限；概率副产物不会进入确定供料。
     * 旧合同保留「主产物必出且无随机产物」的保守规则。机器类型仍可通过
     * {@code ModType.allowDeterministicProjection} 声明按配方逐个判断，
     * 这样概率配方被排除、确定性配方照常参与递归规划。</p>
     */
    default boolean supportsDeterministicProjection(@Nonnull Recipe<?> recipe) {
        return hasDeterministicPrimaryOutput(recipe)
                && (hasStructuredOutputContract(recipe) || !hasRandomizedOutputs(recipe));
    }

    /** 主产物在递归与消费者语义中的真实资源身份。 */
    @Nullable
    default IntegrationResourceKey getPrimaryOutputResource(
            @Nonnull Recipe<?> recipe,
            @Nonnull RegistryAccess access
    ) {
        ItemStack result = getResultItem(recipe, access);
        return result.isEmpty()
                ? null
                : IntegrationResourceKey.item(result);
    }

    /** 一次物理操作声明的主产物单位数，流体使用 mB。 */
    default long getPrimaryOutputUnits(
            @Nonnull Recipe<?> recipe,
            @Nonnull RegistryAccess access
    ) {
        ItemStack result = getResultItem(recipe, access);
        return result.isEmpty() ? 0L : result.getCount();
    }

    /** 显式声明允许按实际产物补做；手动仪式等非确定行为不能自动加入。 */
    default boolean supportsTargetedProduction(@Nonnull Recipe<?> recipe) {
        return hasStructuredOutputContract(recipe)
                && OutputSemantics.supportsTargetedProduction(getOutputSemantics(recipe));
    }

    /** 玩家直接点选的非确定性终端；这些配方不能作为递归保证供给。 */
    enum TerminalMode { ATTEMPTS, ACTUAL_OUTPUT, SIDE_EFFECT }

    @Nullable
    default TerminalMode terminalMode(Recipe<?> recipe) {
        return null;
    }

    /** 指定目标是否需要实际产量门槛，包括概率副产物。 */
    default boolean requiresTargetedProduction(@Nonnull Recipe<?> recipe, @Nonnull ItemStack output) {
        if (hasStructuredOutputContract(recipe)) {
            return !output.isEmpty() && requiresTargetedProduction(
                    recipe, IntegrationResourceKey.item(output));
        }
        return supportsTargetedProduction(recipe) && !hasDeterministicPrimaryOutput(recipe);
    }

    /** 指定资源目标是否需要按真实产量重试，包括纯流体目标。 */
    default boolean requiresTargetedProduction(
            @Nonnull Recipe<?> recipe,
            @Nonnull IntegrationResourceKey output
    ) {
        if (hasStructuredOutputContract(recipe)) {
            return OutputSemantics.requiresTargetedProduction(getOutputSemantics(recipe), output);
        }
        if (output.kind() == IntegrationResourceKey.ResourceKind.FLUID) {
            return supportsTargetedProduction(recipe)
                    && !hasDeterministicPrimaryOutput(recipe);
        }
        var item = BuiltInRegistries.ITEM.get(output.id());
        if (item == Items.AIR) return false;
        ItemStack stack = new ItemStack(item);
        var identity = output.identity();
        if (!identity.isEmpty()) {
            stack.setTag(identity);
        }
        return requiresTargetedProduction(recipe, stack);
    }

    /** Whether the primary output copies or otherwise derives NBT from runtime inputs. */
    default boolean hasRuntimeDependentPrimaryNbt(@Nonnull Recipe<?> recipe) {
        return false;
    }

    /**
     * 主产物直接继承哪个输入槽的 NBT；输入无 NBT 时保留配方声明的 NBT。
     * 只为遵循此规则的配方声明，其他动态 NBT 不能据此推断为确定身份。
     */
    @Nullable
    default Integer getPrimaryOutputNbtSourceInput(@Nonnull Recipe<?> recipe) {
        return null;
    }

    /**
     * Whether this recipe exposes a complete value-only input/output contract.
     * Such recipes may be projected once during catalog construction and
     * planned off-thread; machine interaction still remains on the server thread.
     * Runtime-derived NBT is represented explicitly in the graph and can only
     * satisfy item-only demands. It does not make the item or its count random.
     */
    default boolean supportsBackgroundPlanning(@Nonnull Recipe<?> recipe) {
        if (!hasDeterministicPrimaryOutput(recipe)) {
            return false;
        }
        List<IngredientSpec> ingredients = getIngredients(recipe);
        List<ScaledIngredientSpec> specs = getRecursiveScaledIngredients(recipe,
                ingredients == null ? List.of() : ingredients.stream()
                        .map(spec -> ScaledIngredientSpec.of(spec, spec.count()))
                        .toList());
        return !specs.isEmpty();
    }

    /**
     * Allows a value-only recipe into the recursive dependency graph even when
     * its mod type is excluded from full pure projection.
     */
    default boolean supportsIntermediateProjection(@Nonnull Recipe<?> recipe) {
        return false;
    }

    /**
     * 显式声明即时配方的安全批量语义。
     *
     * <p>默认逐次执行。直接账本结算要求处理器已完整描述成本、产物、
     * 副产物和材料角色；需要真实装配副作用的配方应使用有限模拟批。</p>
     */
    @Nonnull
    default InstantRecipePolicy instantRecipePolicy(@Nonnull Recipe<?> recipe) {
        return InstantRecipePolicy.none();
    }

    /**
     * Whether the JEI stack clicked by the player selects a concrete output
     * variant that cannot be recovered from the recipe's declared result alone.
     */
    default boolean useClickedPrimaryOutput(@Nonnull Recipe<?> recipe,
                                            @Nonnull ItemStack declared,
                                            @Nonnull ItemStack clicked) {
        return declared.hasTag() && clicked.hasTag();
    }

    /**
     * Whether the primary result should be exposed as a recursive item producer.
     * Some recipes use a JEI-only placeholder for an entity/fluid/world action;
     * those recipes may still be previewable, but the placeholder must not enter
     * the item recipe index.
     */
    default boolean indexPrimaryOutput(@Nonnull Recipe<?> recipe) {
        return true;
    }
}
