package com.huanghuang.rsintegration.crafting.external;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.ResourceMatchMode;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationDiagnostic;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationSeverity;
import com.huanghuang.rsintegration.api.recipe.ItemAlternative;
import com.huanghuang.rsintegration.api.recipe.ItemIngredientView;
import com.huanghuang.rsintegration.api.recipe.FluidRequirement;
import com.huanghuang.rsintegration.api.recipe.MaterialRequirement;
import com.huanghuang.rsintegration.api.recipe.OutputAmount;
import com.huanghuang.rsintegration.api.recipe.OutputDeclaration;
import com.huanghuang.rsintegration.api.recipe.OutputKind;
import com.huanghuang.rsintegration.api.recipe.OutputSemantics;
import com.huanghuang.rsintegration.api.recipe.RecipeContext;
import com.huanghuang.rsintegration.api.recipe.RecipeInspectionResult;
import com.huanghuang.rsintegration.api.recipe.RecipeIntegration;
import com.huanghuang.rsintegration.api.recipe.RecipeView;
import com.huanghuang.rsintegration.crafting.model.CanonicalNbt;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption.Kind;
import com.huanghuang.rsintegration.magic.MagicResourceCostCatalog;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.ResourceKind;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * 将公共 RecipeView 无损投影为内部单次操作输入/输出。
 *
 * <p>当前适配器只接受能完整落入内部物品模型的声明。超出物品槽位可表达
 * 范围的配方会返回带稳定诊断的拒绝结果，不能静默截断数量。</p>
 */
final class ExternalRecipeProjection {
    private ExternalRecipeProjection() {}

    record Result(
            @Nullable RecipeView view,
            List<IntegrationDiagnostic> diagnostics,
            long revision
    ) {
        Result {
            diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
        }

        boolean available() {
            return view != null;
        }

        static Result rejected(
                long revision,
                IntegrationDiagnosticCode code,
                ResourceLocation integrationId,
                String reason
        ) {
            return new Result(
                    null,
                    List.of(new IntegrationDiagnostic(
                            code,
                            IntegrationSeverity.ERROR,
                            integrationId,
                            Map.of("reason", reason)
                    )),
                    revision
            );
        }
    }

    static Result inspect(
            RecipeIntegration<?> integration,
            Recipe<?> recipe,
            RegistryAccess registries
    ) {
        Objects.requireNonNull(integration, "integration");
        Objects.requireNonNull(recipe, "recipe");
        Objects.requireNonNull(registries, "registries");
        long revision = CraftPlanningRevision.current();
        try {
            RecipeInspectionResult result = inspectTyped(
                    integration, recipe, registries, revision);
            if (result.view() == null) {
                return new Result(null, result.diagnostics(), revision);
            }
            List<IntegrationDiagnostic> validation =
                    validateForProjection(result.view(), integration.id());
            return validation.isEmpty()
                    ? new Result(result.view(), result.diagnostics(), revision)
                    : new Result(null, validation, revision);
        } catch (RuntimeException | LinkageError exception) {
            return Result.rejected(
                    revision,
                    IntegrationDiagnosticCode.RECIPE_INSPECTION_FAILED,
                    integration.id(),
                    exception.getClass().getName()
            );
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static RecipeInspectionResult inspectTyped(
            RecipeIntegration<?> integration,
            Recipe<?> recipe,
            RegistryAccess registries,
            long revision
    ) {
        RecipeIntegration typed = integration;
        return typed.inspect(
                new RecipeContext(integration.id(), registries, revision),
                recipe
        );
    }

    static List<IngredientSpec> ingredients(RecipeView view) {
        return view.materials().stream().map(ExternalRecipeProjection::ingredientSpec).toList();
    }

    static MaterialPlan materialPlan(RecipeView view) {
        List<MaterialPlan.Entry> result = new ArrayList<>();
        for (MaterialRequirement requirement : view.materials()) {
            // 公共端口按组编号，不同组可以同号。内部行只保存逻辑投入，机器路由由公共 ID 查找。
            result.add(new MaterialPlan.Entry(requirement.entryId().toString(), ingredientSpec(requirement),
                    MaterialPlan.Allocation.GRAPH, result.size()));
        }
        return new MaterialPlan(result);
    }

    private static IngredientSpec ingredientSpec(MaterialRequirement requirement) {
        return new IngredientSpec(ingredient(requirement.ingredient()),
                toIntAmount(requirement.amount(), "material " + requirement.entryId()), consumption(requirement.consumption()));
    }

    static List<ItemStack> exactSecondaryOutputs(RecipeView view) {
        OutputDeclaration primary = primaryOutput(view);
        List<ItemStack> outputs = new ArrayList<>();
        for (OutputDeclaration output : view.outputs()) {
            if (output == primary || !isGuaranteedItem(output)) continue;
            outputs.add(toStack(output.resource(), output.guaranteedMinimum()));
        }
        return List.copyOf(outputs);
    }

    @Nullable
    static OutputDeclaration primaryOutput(RecipeView view) {
        return view.outputs().stream()
                .filter(output -> output.outputKind()
                        == OutputKind.PRIMARY)
                .findFirst()
                .orElse(null);
    }

    static ItemStack primaryStack(RecipeView view) {
        OutputDeclaration primary = primaryOutput(view);
        return primary == null || !isItem(primary.resource())
                ? ItemStack.EMPTY
                : toStack(primary.resource(), nominalAmount(primary));
    }

    /** 概率结果可能声明零下限；显示和目标基数使用有效的单次名义数量。 */
    static long nominalAmount(OutputDeclaration output) {
        return output.amount().min() > 0L ? output.amount().min() : output.amount().max();
    }

    static boolean deterministicPrimary(RecipeView view) {
        return OutputSemantics.hasDeterministicPrimary(view.outputs());
    }

    static boolean runtimeDependentPrimary(RecipeView view) {
        OutputDeclaration primary = primaryOutput(view);
        return primary != null && primary.dynamicIdentity();
    }

    static List<RecipeNode> pureRecipeNodes(
            Recipe<?> recipe,
            RecipeView view,
            String modTypeId,
            boolean allowLegacyDynamicTarget
    ) {
        if (!view.flags().recursivePlanning()) return List.of();
        List<IngredientRef> inputs = pureInputs(view);
        boolean hasFluidOutputs = view.outputs().stream()
                .anyMatch(output -> output.resource().kind()
                        == IntegrationResourceKey.ResourceKind.FLUID);
        List<RecipeNode> nodes = new ArrayList<>();
        // 目标索引与同次产物分开：未开放为目标的确定副产物仍可供后续需求使用。
        Map<MaterialRef, Long> guaranteed = new LinkedHashMap<>();
        for (OutputDeclaration output : view.outputs()) {
            if (output.supportsDeterministicProjection() && !output.dynamicIdentity()
                    && output.outputKind() != OutputKind.CATALYST_RETURN
                    && output.outputKind() != OutputKind.DURABILITY_RETURN) {
                guaranteed.merge(pureMaterial(output.resource(), false),
                        output.guaranteedMinimum(), Math::addExact);
            }
        }
        List<OutputDeclaration> orderedOutputs = view.outputs().stream()
                .sorted(Comparator
                        .comparing((OutputDeclaration output) ->
                                output.outputKind() != OutputKind.PRIMARY)
                        .thenComparing(output -> output.portId().toString()))
                .toList();
        for (OutputDeclaration output : orderedOutputs) {
            if ((output.outputKind() != OutputKind.PRIMARY
                    && !output.targetProducing())
                    || !output.supportsDeterministicProjection()) {
                continue;
            }
            MaterialRef selected = pureMaterial(output.resource(), output.dynamicIdentity());
            if (nodes.stream().anyMatch(node -> node.output().equals(selected))) continue;
            Map<MaterialRef, Long> outputs = new LinkedHashMap<>(guaranteed);
            // 动态身份只沿用已有的显式目标绑定规则，不作为其他目标的附赠库存。
            outputs.putIfAbsent(selected, output.guaranteedMinimum());
            nodes.add(new RecipeNode(
                    recipe.getId(),
                    selected,
                    outputs.get(selected),
                    inputs,
                    modTypeId,
                    recipe.getType() == null
                            ? new ResourceLocation("minecraft", "crafting")
                            : ForgeRegistries.RECIPE_TYPES.getKey(recipe.getType()),
                    MagicResourceCostCatalog.costsFor(recipe),
                    hasFluidOutputs,
                    allowLegacyDynamicTarget && output.dynamicIdentity(),
                    outputs
            ));
        }
        return List.copyOf(nodes);
    }

    private static List<IngredientRef> pureInputs(RecipeView view) {
        List<IngredientRef> inputs = new ArrayList<>(
                view.materials().size() + view.fluids().size());
        for (MaterialRequirement requirement : view.materials()) {
            List<MaterialRef> alternatives = requirement.ingredient()
                    .alternatives().stream()
                    .map(ItemAlternative::resource)
                    .map(resource -> pureMaterial(resource, false))
                    .toList();
            inputs.add(new IngredientRef(
                    alternatives,
                    requirement.amount(),
                    nbtMatchMode(requirement.ingredient().matchMode()),
                    consumption(requirement.consumption()).demandRole(),
                    view.flags().recursivePlanning() && requirement.recursive()
            ));
        }
        for (FluidRequirement requirement : view.fluids()) {
            List<MaterialRef> alternatives = requirement.fluid()
                    .alternatives().stream()
                    .map(resource -> pureMaterial(resource, false))
                    .toList();
            inputs.add(new IngredientRef(
                    alternatives,
                    requirement.amount(),
                    nbtMatchMode(requirement.fluid().matchMode()),
                    consumption(requirement.consumption()).demandRole(),
                    view.flags().recursivePlanning() && requirement.recursive()
            ).withSlotBinding(MachineSlotBinding.SINGLE_OPERATION));
        }
        return List.copyOf(inputs);
    }

    static List<IngredientRef> terminalInputs(RecipeView view,
            List<ScaledIngredientSpec> lockedItems, int operations) {
        var inputs = new ArrayList<>(pureInputs(view));
        if (lockedItems.size() != view.materials().size()) {
            throw new IllegalArgumentException("冻结终端的物品端口与配料不一致");
        }
        for (int slot = 0; slot < lockedItems.size(); slot++) {
            var spec = lockedItems.get(slot);
            var declared = inputs.get(slot);
            // 原始精确/部分 NBT 已由公共声明冻结；缩窄后的原版配料另行取交集。
            var predicate = ImmutableRecipeGraphProjector.projectMaterialPredicate(spec.ingredient());
            if (predicate != null) {
                declared = ImmutableRecipeGraphProjector.narrowFrozenInput(declared, predicate);
                if (declared == null) throw new IllegalArgumentException("材料锁与冻结端口冲突");
            }
            inputs.set(slot, declared.withCount(spec.count()));
        }
        for (int slot = 0; slot < view.fluids().size(); slot++) {
            var port = view.fluids().get(slot);
            int index = lockedItems.size() + slot;
            var input = inputs.get(index);
            inputs.set(index, input.withCount(Math.multiplyExact(port.amount(), (long) operations)));
        }
        return List.copyOf(inputs);
    }

    static MaterialRef pureMaterial(
            IntegrationResourceKey resource,
            boolean runtimeIdentity
    ) {
        String identity = runtimeIdentity
                ? "" : CanonicalNbt.exactSnbt(resource.identity());
        return switch (resource.kind()) {
            case ITEM -> new MaterialRef(
                    resource.id(),
                    identity,
                    runtimeIdentity
            );
            case FLUID -> new MaterialRef(
                    ResourceKind.FLUID,
                    resource.id(),
                    identity,
                    runtimeIdentity,
                    false
            );
        };
    }

    private static NbtMatchMode nbtMatchMode(ResourceMatchMode mode) {
        return switch (mode) {
            case ANY_IDENTITY -> NbtMatchMode.ANY;
            case EXACT_IDENTITY -> NbtMatchMode.EXACT;
            case PARTIAL_IDENTITY -> NbtMatchMode.PARTIAL;
        };
    }

    static com.huanghuang.rsintegration.crafting.graph.OutputKind kind(
            OutputDeclaration output
    ) {
        return com.huanghuang.rsintegration.crafting.graph.OutputKind.valueOf(
                output.outputKind().name());
    }

    static com.huanghuang.rsintegration.crafting.graph.OutputProbability probability(
            OutputDeclaration output
    ) {
        var probability = output.probability();
        return switch (probability.mode()) {
            case GUARANTEED ->
                    com.huanghuang.rsintegration.crafting.graph
                            .OutputProbability.guaranteed();
            case PROBABILISTIC ->
                    com.huanghuang.rsintegration.crafting.graph
                            .OutputProbability.probabilistic(
                            probability.chance(),
                            probability.maxAttempts(),
                            probability.rollGroup()
                    );
            case DYNAMIC ->
                    com.huanghuang.rsintegration.crafting.graph
                            .OutputProbability.dynamic(
                            probability.chance(),
                            probability.maxAttempts(),
                            probability.rollGroup()
                    );
        };
    }

    static Ingredient ingredient(ItemIngredientView view) {
        List<ItemStack> templates = view.alternatives().stream()
                .map(ItemAlternative::resource)
                .map(resource -> toStack(
                        resource,
                        view.matchMode() == ResourceMatchMode.ANY_IDENTITY
                                ? 0L : 1L))
                .toList();
        if (view.matchMode() == ResourceMatchMode.ANY_IDENTITY) {
            return Ingredient.of(templates.stream());
        }
        Map<String, ItemStack> unique = new LinkedHashMap<>();
        for (ItemAlternative alternative : view.alternatives()) {
            ItemStack template = toStack(alternative.resource(), 1L);
            unique.putIfAbsent(template.getItem().toString()
                    + "|" + template.getTag(), template);
        }
        if (view.matchMode() == ResourceMatchMode.EXACT_IDENTITY) {
            return exactIngredient(unique.values().stream());
        }
        return partialIngredient(unique.values().stream());
    }

    static ItemStack toStack(IntegrationResourceKey resource, long count) {
        if (!isItem(resource)) {
            throw new IllegalArgumentException("resource is not an item");
        }
        Item item = BuiltInRegistries.ITEM.get(resource.id());
        if (item == Items.AIR) {
            throw new IllegalArgumentException(
                    "unknown item: " + resource.id());
        }
        int stackCount = count <= 0L
                ? 1
                : (int) Math.min(Integer.MAX_VALUE, count);
        ItemStack stack = new ItemStack(item, stackCount);
        CompoundTag identity = resource.identity();
        if (!identity.isEmpty()) stack.setTag(identity);
        return stack;
    }

    private static Ingredient partialIngredient(Stream<ItemStack> templates) {
        List<ItemStack> copies = templates
                .map(stack -> stack.copyWithCount(1))
                .toList();
        return new Ingredient(copies.stream().map(Ingredient.ItemValue::new)) {
            @Override
            public boolean test(@Nullable ItemStack candidate) {
                if (candidate == null || candidate.isEmpty()) return false;
                for (ItemStack template : copies) {
                    if (candidate.is(template.getItem())
                            && contains(candidate.getTag(), template.getTag())) {
                        return true;
                    }
                }
                return false;
            }

            @Override
            public boolean isSimple() {
                return false;
            }
        };
    }

    private static Ingredient exactIngredient(Stream<ItemStack> templates) {
        List<ItemStack> copies = templates
                .map(stack -> stack.copyWithCount(1))
                .toList();
        return new Ingredient(copies.stream().map(Ingredient.ItemValue::new)) {
            @Override
            public boolean test(@Nullable ItemStack candidate) {
                if (candidate == null || candidate.isEmpty()) return false;
                return copies.stream().anyMatch(
                        template -> ItemStack.isSameItemSameTags(candidate, template));
            }

            @Override
            public boolean isSimple() {
                return false;
            }
        };
    }

    private static boolean contains(
            @Nullable CompoundTag actual,
            @Nullable CompoundTag required
    ) {
        if (required == null || required.isEmpty()) return true;
        if (actual == null) return false;
        for (String key : required.getAllKeys()) {
            Tag expected = required.get(key);
            Tag found = actual.get(key);
            if (expected == null || found == null) return false;
            if (expected instanceof CompoundTag expectedCompound) {
                if (!(found instanceof CompoundTag foundCompound)
                        || !contains(foundCompound, expectedCompound)) {
                    return false;
                }
            } else if (expected instanceof ListTag expectedList) {
                if (!(found instanceof ListTag foundList)
                        || !listContains(foundList, expectedList)) {
                    return false;
                }
            } else if (!expected.equals(found)) {
                return false;
            }
        }
        return true;
    }

    static boolean compoundContains(
            @Nullable CompoundTag actual,
            @Nullable CompoundTag required
    ) {
        return contains(actual, required);
    }

    private static boolean listContains(ListTag actual, ListTag required) {
        if (actual.size() != required.size()) return false;
        for (int index = 0; index < required.size(); index++) {
            Tag expected = required.get(index);
            Tag found = actual.get(index);
            if (expected instanceof CompoundTag expectedCompound) {
                if (!(found instanceof CompoundTag foundCompound)
                        || !contains(foundCompound, expectedCompound)) {
                    return false;
                }
            } else if (!expected.equals(found)) {
                return false;
            }
        }
        return true;
    }

    private static InputConsumption consumption(
            com.huanghuang.rsintegration.api.recipe.InputConsumption consumption
    ) {
        ResourceLocation linked = consumption.linkedOutputPortId();
        Kind kind = switch (consumption.kind()) {
            case CONSUMED -> Kind.CONSUMED;
            // 标准 I/O 按配方声明逐次投料，无法把炉内剩余燃烧时间
            // 当成可再次插入的物品；因此外部 API 燃料按操作次数实体化，
            // 避免规划只预留 2 份煤而执行需要 11 次插入的双重语义。
            case FUEL -> Kind.CONSUMED;
            case CATALYST -> Kind.CATALYST;
            case TRANSFORMED -> Kind.TRANSFORMED;
            case CONTAINER_RETURNED -> Kind.CONTAINER_RETURNED;
            case DURABILITY -> Kind.DURABILITY;
        };
        long units = switch (kind) {
            case DURABILITY -> consumption.damagePerUse();
            case FUEL -> consumption.fuelBurnTicksPerOperation();
            default -> 0L;
        };
        return new InputConsumption(kind, units, linked);
    }

    private static List<IntegrationDiagnostic> validateForProjection(
            RecipeView view,
            ResourceLocation integrationId
    ) {
        List<IntegrationDiagnostic> diagnostics = new ArrayList<>();
        for (MaterialRequirement material : view.materials()) {
            try {
                toIntAmount(material.amount(), "material " + material.entryId());
                ingredient(material.ingredient());
            } catch (IllegalArgumentException exception) {
                diagnostics.add(diagnostic(
                        IntegrationDiagnosticCode.MATERIAL_DECLARATION_INVALID,
                        integrationId,
                        exception.getMessage()
                ));
            }
        }
        for (FluidRequirement fluid : view.fluids()) {
            try {
                if (fluid.amount() <= 0L) {
                    throw new IllegalArgumentException(
                            "fluid amount must be positive");
                }
                for (IntegrationResourceKey alternative
                        : fluid.fluid().alternatives()) {
                    if (alternative.kind()
                            != IntegrationResourceKey.ResourceKind.FLUID) {
                        throw new IllegalArgumentException(
                                "fluid alternative has non-fluid kind");
                    }
                }
            } catch (IllegalArgumentException exception) {
                diagnostics.add(diagnostic(
                        IntegrationDiagnosticCode.MATERIAL_DECLARATION_INVALID,
                        integrationId,
                        exception.getMessage()
                ));
            }
        }
        for (OutputDeclaration output : view.outputs()) {
            if (output.amount().max() <= 0L) {
                diagnostics.add(diagnostic(
                        IntegrationDiagnosticCode.OUTPUT_DECLARATION_INVALID,
                        integrationId,
                        "output_quantity:" + output.portId()
                ));
            } else if (isItem(output.resource())
                    && output.amount().max() > Integer.MAX_VALUE) {
                diagnostics.add(diagnostic(
                        IntegrationDiagnosticCode.QUANTITY_OVERFLOW,
                        integrationId,
                        "output_quantity:" + output.portId()
                ));
            }
        }
        return diagnostics;
    }

    private static boolean isGuaranteedItem(OutputDeclaration output) {
        OutputAmount amount = output.amount();
        return isItem(output.resource())
                && output.guaranteedMinimum() > 0L
                && amount.max() <= Integer.MAX_VALUE
                && !output.dynamicIdentity();
    }

    private static boolean isItem(IntegrationResourceKey resource) {
        return resource.kind() == IntegrationResourceKey.ResourceKind.ITEM;
    }

    private static int toIntAmount(long amount, String label) {
        if (amount < 1L || amount > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    label + " amount is outside int slot range: " + amount);
        }
        return (int) amount;
    }

    private static IntegrationDiagnostic diagnostic(
            IntegrationDiagnosticCode code,
            ResourceLocation integrationId,
            String reason
    ) {
        return new IntegrationDiagnostic(
                code,
                IntegrationSeverity.ERROR,
                integrationId,
                Map.of("reason", reason == null ? "invalid" : reason)
        );
    }
}
