package com.huanghuang.rsintegration.crafting.external;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationDiagnostic;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.api.recipe.MaterialRequirement;
import com.huanghuang.rsintegration.api.recipe.OutputDeclaration;
import com.huanghuang.rsintegration.api.recipe.OutputProbabilityMode;
import com.huanghuang.rsintegration.api.recipe.OutputSemantics;
import com.huanghuang.rsintegration.api.recipe.RecipeAvailability;
import com.huanghuang.rsintegration.api.recipe.RecipeAvailabilityContext;
import com.huanghuang.rsintegration.api.recipe.RecipeAvailabilityProvider;
import com.huanghuang.rsintegration.api.recipe.RecipeContext;
import com.huanghuang.rsintegration.api.recipe.RecipeExecutionKind;
import com.huanghuang.rsintegration.api.recipe.RecipeIntegration;
import com.huanghuang.rsintegration.api.recipe.RecipeProjectionThread;
import com.huanghuang.rsintegration.api.recipe.RecipeView;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;
import com.huanghuang.rsintegration.storage.StorageCapability;
import com.huanghuang.rsintegration.storage.StorageFluidKey;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.server.ServerLifecycleHooks;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * 将单个公共 RecipeIntegration 接入内部配方处理器链。
 *
 * <p>公共注册优先级直接成为内部 claim 优先级，因此第三方配方与官方
 * 处理器冲突时仍由 {@code ModRecipeHandlers.claimFor} 给出唯一 winner
 * 或显式歧义。</p>
 */
final class ExternalRecipeHandler implements ModRecipeHandler {
    private final RecipeIntegration<?> integration;
    private final ModType modType;
    private final int priority;
    private final boolean serverMain;
    private final ResourceLocation integrationId;
    private final Predicate<Recipe<?>> claimed;
    private final Map<ProjectionKey, ExternalRecipeProjection.Result> projections =
            new ConcurrentHashMap<>();

    ExternalRecipeHandler(
            RecipeIntegration<?> integration,
            ModType modType,
            int priority,
            Predicate<Recipe<?>> claimed
    ) {
        this.integration = Objects.requireNonNull(integration, "integration");
        this.modType = Objects.requireNonNull(modType, "modType");
        this.priority = priority;
        this.integrationId = integration.id();
        this.serverMain = integration.projectionThread() == RecipeProjectionThread.SERVER_MAIN;
        this.claimed = Objects.requireNonNull(claimed, "claimed");
    }

    @Override
    public ModType modType() {
        return modType;
    }

    @Override
    public boolean canHandle(Recipe<?> recipe) {
        return !PlanningThreadContext.isBackgroundPlanningThread()
                && (!serverMain || mayCallServerMain()) && claimed.test(recipe);
    }

    @Override
    public int claimPriority() {
        return priority;
    }

    @Override
    public boolean cacheByRecipeClass() {
        return false;
    }

    @Override
    public boolean preferHandlerIngredients() {
        return true;
    }

    @Override
    public boolean isAvailableForPlanning(
            Recipe<?> recipe,
            @Nullable ServerPlayer player
    ) {
        if (serverMain && !mayCallServerMain()) return false;
        ExternalRecipeProjection.Result projection = project(recipe);
        if (!projection.available()) return false;
        if (!requiresFrozenPlanningRoot(projection) && terminalMode(recipe) == null
                && !projection.view().fluids().isEmpty()) {
            if (player == null) return false;
            var endpoint = CraftStorageEndpoints.resolveDefault(player)
                    .orElse(null);
            if (endpoint == null
                    || !endpoint.session().supports(
                    StorageCapability.FLUID_STORAGE)) {
                return false;
            }
            var snapshotResult = endpoint.session().snapshotFluids(player);
            if (!snapshotResult.successful()) return false;
            var snapshot = snapshotResult.snapshotValue().orElseThrow();
            Map<StorageFluidKey, Long> reserved = new LinkedHashMap<>();
            for (var fluid : projection.view().fluids()) {
                StorageFluidKey key = ExternalFluidMatcher.find(
                        fluid, snapshot, reserved);
                if (key == null) return false;
                ExternalFluidMatcher.reserve(
                        reserved, key, fluid.amount());
            }
        }
        RecipeAvailabilityProvider provider =
                integration.availabilityProvider().orElse(null);
        if (provider == null) return true;
        if (player == null) return false;
        try {
            RecipeAvailability availability = provider.check(
                    new RecipeAvailabilityContext(
                            recipeContext(player.serverLevel().registryAccess(),
                                    projection.revision()),
                            recipe,
                            projection.view(),
                            player,
                            null,
                            null
                    )
            );
            return availability.planningAvailable();
        } catch (RuntimeException | LinkageError exception) {
            RsiCore.LOGGER.warn(
                    "[RSI-API] availability check failed for recipe {} via {}",
                    recipe.getId(), integration.id(), exception);
            return false;
        }
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        ExternalRecipeProjection.Result projection = project(recipe, access);
        return projection.available()
                ? ExternalRecipeProjection.primaryStack(projection.view())
                : ItemStack.EMPTY;
    }

    @Nullable
    @Override
    public IntegrationResourceKey getPrimaryOutputResource(
            Recipe<?> recipe,
            RegistryAccess access
    ) {
        ExternalRecipeProjection.Result projection = project(recipe, access);
        if (!projection.available()) return null;
        OutputDeclaration primary =
                ExternalRecipeProjection.primaryOutput(projection.view());
        return primary == null ? null : primary.resource();
    }

    @Override
    public long getPrimaryOutputUnits(
            Recipe<?> recipe,
            RegistryAccess access
    ) {
        ExternalRecipeProjection.Result projection = project(recipe, access);
        if (!projection.available()) return 0L;
        OutputDeclaration primary =
                ExternalRecipeProjection.primaryOutput(projection.view());
        return primary == null ? 0L : ExternalRecipeProjection.nominalAmount(primary);
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        ExternalRecipeProjection.Result projection = project(recipe);
        if (!projection.available()) return null;
        try {
            return ExternalRecipeProjection.ingredients(projection.view());
        } catch (IllegalArgumentException exception) {
            logProjectionFailure(recipe, exception);
            return null;
        }
    }

    @Override
    public List<ScaledIngredientSpec> getRecursiveScaledIngredients(
            Recipe<?> recipe,
            @Nullable List<ScaledIngredientSpec> ingredients
    ) {
        if (ingredients == null || ingredients.isEmpty()) return List.of();
        ExternalRecipeProjection.Result projection = project(recipe);
        if (!projection.available()
                || !projection.view().flags().recursivePlanning()) {
            return List.of();
        }
        List<ScaledIngredientSpec> result = new ArrayList<>();
        List<MaterialRequirement> requirements = projection.view().materials();
        for (int index = 0;
             index < Math.min(ingredients.size(), requirements.size());
             index++) {
            if (!requirements.get(index).recursive()) continue;
            ScaledIngredientSpec spec = ingredients.get(index);
            result.add(spec);
        }
        return List.copyOf(result);
    }

    @Override
    public List<ItemStack> getSecondaryOutputs(
            Recipe<?> recipe,
            RegistryAccess access
    ) {
        ExternalRecipeProjection.Result projection = project(recipe, access);
        if (!projection.available()) return List.of();
        try {
            return ExternalRecipeProjection.exactSecondaryOutputs(projection.view());
        } catch (IllegalArgumentException exception) {
            logProjectionFailure(recipe, exception);
            return List.of();
        }
    }

    @Override
    public List<? extends OutputSemantics> getOutputSemantics(Recipe<?> recipe) {
        ExternalRecipeProjection.Result projection = project(recipe);
        return projection.available() ? projection.view().outputs() : List.of();
    }

    @Override
    public boolean hasRuntimeDependentPrimaryNbt(Recipe<?> recipe) {
        ExternalRecipeProjection.Result projection = project(recipe);
        return projection.available()
                && ExternalRecipeProjection.runtimeDependentPrimary(projection.view());
    }

    @Nullable
    @Override
    public TerminalMode terminalMode(Recipe<?> recipe) {
        if (!serverMain) return null;
        var frozen = project(recipe);
        if (!frozen.available()) return null;
        var primary = ExternalRecipeProjection.primaryOutput(frozen.view());
        if (primary == null || primary.resource().kind() != IntegrationResourceKey.ResourceKind.ITEM
                || requiresFrozenPlanningRoot(frozen)) return null;
        return primary.targetProducing() && !primary.dynamicIdentity() && !primary.supportsDeterministicProjection()
                ? TerminalMode.ACTUAL_OUTPUT : TerminalMode.ATTEMPTS;
    }

    @Override
    public List<ScaledIngredientSpec> getScaledTerminalIngredients(Recipe<?> recipe,
            List<ScaledIngredientSpec> ingredients) {
        return serverMain ? List.copyOf(ingredients) : getRecursiveScaledIngredients(recipe, ingredients);
    }

    @Nullable
    @Override
    public List<IngredientRef> freezeTerminalInputs(Recipe<?> recipe,
            List<ScaledIngredientSpec> lockedItems, int operations) {
        if (!serverMain) return null;
        var frozen = project(recipe);
        if (!frozen.available()) throw new IllegalArgumentException("当前配方代际没有冻结声明");
        return ExternalRecipeProjection.terminalInputs(frozen.view(), lockedItems, operations);
    }

    @Override
    public List<RecipeOutputSpec> getDeclaredOutputs(
            Recipe<?> recipe,
            RegistryAccess access
    ) {
        ExternalRecipeProjection.Result projection = project(recipe, access);
        if (!projection.available()) return List.of();
        Map<ResourceLocation, Integer> inputIndexes = new LinkedHashMap<>();
        for (int index = 0;
             index < projection.view().materials().size();
             index++) {
            inputIndexes.put(
                    projection.view().materials().get(index).entryId(), index);
        }
        List<RecipeOutputSpec> outputs = new ArrayList<>();
        for (OutputDeclaration output : projection.view().outputs()) {
            int minimum = (int) Math.min(
                    Integer.MAX_VALUE, output.amount().min());
            int maximum = (int) Math.min(
                    Integer.MAX_VALUE, output.amount().max());
            boolean probabilistic =
                    output.probability().mode()
                            != OutputProbabilityMode.GUARANTEED;
            int expected = probabilistic ? 0 : minimum;
            Integer sourceInput = output.sourceInputEntryId() == null
                    ? null
                    : inputIndexes.get(output.sourceInputEntryId());
            RecipeOutputSpec spec;
            if (output.resource().kind()
                    == IntegrationResourceKey.ResourceKind.ITEM) {
                spec = RecipeOutputSpec.item(
                        MaterialKey.of(ExternalRecipeProjection.toStack(
                                output.resource(), Math.max(1, maximum))),
                        expected,
                        probabilistic ? 0 : minimum,
                        maximum,
                        ExternalRecipeProjection.kind(output),
                        ExternalRecipeProjection.probability(output),
                        output.dynamicIdentity(),
                        sourceInput
                );
            } else {
                spec = RecipeOutputSpec.fluid(
                        output.resource(),
                        expected,
                        probabilistic ? 0 : minimum,
                        maximum,
                        ExternalRecipeProjection.kind(output),
                        ExternalRecipeProjection.probability(output),
                        output.dynamicIdentity(),
                        sourceInput
                );
            }
            outputs.add(spec.withTargetProducing(output.targetProducing()));
        }
        return List.copyOf(outputs);
    }

    @Override
    public boolean hasStructuredOutputContract(Recipe<?> recipe) {
        return true;
    }

    @Override
    public boolean supportsBackgroundPlanning(Recipe<?> recipe) {
        return !serverMain || requiresFrozenPlanningRoot(recipe);
    }

    @Override
    public boolean requiresFrozenPlanningRoot(Recipe<?> recipe) {
        if (!serverMain) return false;
        return requiresFrozenPlanningRoot(project(recipe));
    }

    @Override
    public boolean requiresFrozenPlanningRoot(Recipe<?> recipe, @Nullable ItemStack selected) {
        if (!serverMain) return false;
        var frozen = project(recipe);
        if (selected == null || selected.isEmpty() || !frozen.available()) {
            return requiresFrozenPlanningRoot(frozen);
        }
        var view = frozen.view();
        if (!supportsFrozenRootInputs(view)) return false;
        var resource = IntegrationResourceKey.item(selected);
        return requiresFrozenPlanningRoot(frozen) || view.outputs().stream().anyMatch(output -> output.targetProducing()
                && output.supportsDeterministicProjection() && !output.dynamicIdentity()
                && output.resource().equals(resource));
    }

    private boolean requiresFrozenPlanningRoot(ExternalRecipeProjection.Result frozen) {
        if (!serverMain) return false;
        if (!frozen.available()) return true; // 等待当前代际的冻结结果，不能改走同步求解。
        var view = frozen.view();
        var primary = ExternalRecipeProjection.primaryOutput(view);
        // 已冻结的非递归材料仍是实际输入；求解器只允许从现有供给满足该端口。
        return supportsFrozenRootInputs(view)
                && primary != null && primary.supportsDeterministicProjection() && !primary.dynamicIdentity();
    }

    private static boolean supportsFrozenRootInputs(RecipeView view) {
        return view.flags().recursivePlanning() && (!view.materials().isEmpty() || !view.fluids().isEmpty())
                && view.outputs().stream().allMatch(output ->
                        output.resource().kind() == IntegrationResourceKey.ResourceKind.ITEM);
    }

    @Override
    public boolean indexPrimaryOutput(Recipe<?> recipe) {
        ExternalRecipeProjection.Result projection = project(recipe);
        if (!projection.available()) return false;
        return ExternalRecipeProjection.primaryOutput(projection.view()) != null;
    }

    @Nullable
    RecipeView recipeView(Recipe<?> recipe) {
        ExternalRecipeProjection.Result projection = project(recipe);
        return projection.available() ? projection.view() : null;
    }

    @Nullable
    RecipeView recipeView(
            Recipe<?> recipe,
            RegistryAccess registries
    ) {
        ExternalRecipeProjection.Result projection =
                project(recipe, registries);
        return projection.available() ? projection.view() : null;
    }

    List<RecipeNode> pureRecipeNodes(Recipe<?> recipe) {
        ExternalRecipeProjection.Result projection = project(recipe);
        return projection.available()
                ? ExternalRecipeProjection.pureRecipeNodes(
                        recipe,
                        projection.view(),
                        modType.id(),
                        // 主线程冻结的声明无法证明实际 NBT，不能拿下游所需的 NBT 补写产物。
                        !serverMain
                )
                : List.of();
    }

    @Override
    public List<RecipeNode> projectImmutableRecipes(Recipe<?> recipe) {
        var nodes = pureRecipeNodes(recipe);
        // 终端动作的未知主产物不能入目录；同次独立必出副产物仍可提供保证供给。
        return !serverMain || terminalMode(recipe) == null ? nodes : nodes.stream()
                .filter(node -> !node.output().runtimeNbt()).toList();
    }

    @Override
    public MaterialRef preferredImmutableOutput(Recipe<?> recipe) {
        ExternalRecipeProjection.Result projection = project(recipe);
        if (!projection.available()) return null;
        OutputDeclaration primary =
                ExternalRecipeProjection.primaryOutput(projection.view());
        return primary == null
                ? null
                : ExternalRecipeProjection.pureMaterial(
                        primary.resource(),
                        primary.dynamicIdentity()
                );
    }

    @Override
    public boolean hasFluidOutputs(Recipe<?> recipe) {
        ExternalRecipeProjection.Result projection = project(recipe);
        return projection.available()
                && projection.view().outputs().stream().anyMatch(output ->
                output.resource().kind()
                        == IntegrationResourceKey.ResourceKind.FLUID);
    }

    RecipeExecutionKind executionKind() {
        return integration.executionKind();
    }

    ResourceLocation integrationId() {
        return integration.id();
    }

    private ExternalRecipeProjection.Result project(Recipe<?> recipe) {
        return project(recipe, null);
    }

    private ExternalRecipeProjection.Result project(
            Recipe<?> recipe,
            @Nullable RegistryAccess registries
    ) {
        long revision = CraftPlanningRevision.current();
        ProjectionKey key = new ProjectionKey(
                recipe.getId() == null
                        ? recipe.getClass().getName()
                        : recipe.getId().toString(),
                recipe.getClass(),
                revision
        );
        ExternalRecipeProjection.Result result = projections.get(key);
        if (result != null && CraftPlanningRevision.isCurrent(revision)) return result;
        if (serverMain && !mayCallServerMain()) return deferred(revision);
        if (registries == null) {
            var server = ServerLifecycleHooks.getCurrentServer();
            registries = server == null ? RegistryAccess.EMPTY : server.registryAccess();
        }
        ExternalRecipeProjection.Result created =
                ExternalRecipeProjection.inspect(integration, recipe, registries);
        if (created.revision() != revision || !CraftPlanningRevision.isCurrent(revision)) return deferred(revision);
        projections.keySet().removeIf(candidate ->
                candidate.recipeId().equals(key.recipeId())
                        && candidate.revision() < revision);
        projections.putIfAbsent(key, created);
        if (!created.available()) {
            RsiCore.LOGGER.warn(
                    "[RSI-API] recipe {} was claimed by {} but could not be projected: {}",
                    recipe.getId(), integration.id(),
                    created.diagnostics().stream()
                            .map(IntegrationDiagnostic::code)
                            .toList());
        }
        if (CraftPlanningRevision.isCurrent(revision)) return projections.getOrDefault(key, created);
        projections.remove(key, created);
        return deferred(revision);
    }

    private static boolean mayCallServerMain() {
        var server = ServerLifecycleHooks.getCurrentServer();
        return !PlanningThreadContext.isBackgroundPlanningThread() && server != null && server.isSameThread();
    }

    private ExternalRecipeProjection.Result deferred(long revision) {
        return ExternalRecipeProjection.Result.rejected(revision,
                IntegrationDiagnosticCode.RECIPE_INSPECTION_FAILED, integrationId,
                "配方尚未在当前代际的服务端线程完成采集");
    }

    private RecipeContext recipeContext(RegistryAccess registries, long revision) {
        return new RecipeContext(integration.id(), registries, revision);
    }

    private void logProjectionFailure(
            Recipe<?> recipe,
            IllegalArgumentException exception
    ) {
        RsiCore.LOGGER.warn(
                "[RSI-API] recipe {} projection from {} failed: {}",
                recipe.getId(), integration.id(), exception.getMessage());
    }

    private record ProjectionKey(
            String recipeId,
            Class<?> recipeClass,
            long revision
    ) {}
}
