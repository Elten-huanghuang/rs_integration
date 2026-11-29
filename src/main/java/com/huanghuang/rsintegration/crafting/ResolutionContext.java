package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.util.PerformanceMonitor;
import com.huanghuang.rsintegration.crafting.CompatibilityProfile.Phase;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;

import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.graph.AllocationId;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.consumption.DurabilityMath;
import com.huanghuang.rsintegration.crafting.graph.InputPortId;
import com.huanghuang.rsintegration.crafting.graph.MaterialAllocation;
import com.huanghuang.rsintegration.crafting.graph.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.mods.goety.GoetySoulTotemCrafting;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.UnresolvedDemand;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.util.Diagnostics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.nbt.TagParser;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.*;
import java.util.function.Supplier;

/**
 * Resolution context — holds the unified recipe index, available item counts,
 * resolution steps, and undo/rollback state during recursive crafting resolution.
 *
 * <p>Extracted from {@link CraftingResolver} as part of Phase 3 refactoring.</p>
 */
final class ResolutionContext {
    HybridBranchPlanning hybrid;
    @Nullable PreviewMaterialProfile materialProfile;

    void materialStage(PreviewMaterialProfile.Stage stage) {
        if (materialProfile != null) materialProfile.stage(stage);
    }

    private static final int MAX_DIAGNOSTIC_LINES = 4096;

    static final long MAX_RESOLVE_NANOS =
            RSIntegrationConfig.DEFAULT_CRAFTING_RESOLVE_TIMEOUT_MS * 1_000_000L;

    /** Resolve deadline from config (ms → ns), falling back to the configured default
     *  if the config spec is not yet loaded (should not happen at runtime). */
    static long resolveDeadlineNanos() {
        try {
            return System.nanoTime()
                    + RSIntegrationConfig.CRAFTING_RESOLVE_TIMEOUT_MS.get() * 1_000_000L;
        } catch (Exception e) {
            return System.nanoTime() + MAX_RESOLVE_NANOS;
        }
    }

    final Level level;
    final Map<Item, List<RecipeIndex.Entry>> index;
    Set<ResourceLocation> excludedRecipes = Set.of();
    final Map<Item, List<RecipeIndex.ReusableCatalystRoute>> reusableCatalystRoutes;
    final Map<CraftingResolver.StackKey, Long> counts;
    final List<CraftingResolver.ResolutionStep> steps;
    final RecipeCycleGuard recipeCycles;
    final Deque<Set<Item>> activeConversionFamilies = new ArrayDeque<>();
    final Deque<List<ScaledIngredientSpec>> pendingInputs = new ArrayDeque<>();
    long deadlineNanos;
    final boolean abortOnTimeout;
    private boolean timeoutReached;
    int ensureCalls;
    boolean ensureLimitReached;
    int depthGuardHits;
    int deepestGuardDepth;
    int depthGuardLimit;
    int stepGuardHits;
    int largestGuardStepCount;
    int stepGuardLimit;
    final Deque<UndoEntry> undoStack = new ArrayDeque<>();
    final Deque<Integer> undoCheckpoints = new ArrayDeque<>();
    private final Deque<Integer> extensionCheckpoints = new ArrayDeque<>();
    private RegisteredMaterialSources.StockSnapshot extensionStock = RegisteredMaterialSources.StockSnapshot.EMPTY;
    private RegisteredMaterialSources.Budget extensionBudget;
    private final Map<Item, List<CraftingResolver.StackKey>> extensionVariants = new HashMap<>();
    final Deque<SupplyUndoEntry> supplyUndoStack = new ArrayDeque<>();
    final Deque<Integer> supplyUndoCheckpoints = new ArrayDeque<>();
    final Deque<Integer> stepCheckpoints = new ArrayDeque<>();
    final List<CraftNode> graphNodes = new ArrayList<>();
    final List<MaterialAllocation> graphAllocations = new ArrayList<>();
    final List<UnresolvedDemand> graphUnresolved = new ArrayList<>();
    final Deque<Integer> graphNodeCheckpoints = new ArrayDeque<>();
    final Deque<Integer> graphAllocationCheckpoints = new ArrayDeque<>();
    final Deque<Integer> graphUnresolvedCheckpoints = new ArrayDeque<>();
    final Deque<Integer> supplyCheckpoints = new ArrayDeque<>();
    final Deque<Integer> nodeIdCheckpoints = new ArrayDeque<>();
    final Deque<Long> allocationIdCheckpoints = new ArrayDeque<>();
    final List<SupplyLot> supplies = new ArrayList<>();
    final Map<MaterialKey, List<SupplyLot>> suppliesByMaterial = new HashMap<>();
    int nextNodeId;
    long nextAllocationId;
    @Nullable final Map<ResourceLocation, ResourceLocation> preferredRecipes;
    @Nullable final Map<ResourceLocation, ResourceLocation> forcedRecipes;
    private final boolean preferredRecipesUseTags;
    private final boolean forcedRecipesUseTags;
    private Map<String, ItemStack> materialLocks = Map.of();
    private PlanningPreferences preferences = PlanningPreferences.empty();
    final Set<ResourceLocation> activeForcedRecipes = new HashSet<>();
    @Nullable final ServerPlayer player;
    @Nullable final CraftStorageEndpoint storageEndpoint;
    final boolean bestEffort;
    boolean genericCandidatesOnly = !RSIntegrationConfig.enabled(
            RSIntegrationConfig.COMMON_SPEC, RSIntegrationConfig.ENABLE_MULTIBLOCK_AUTO_CRAFTING);
    // 严格搜索会回滚失败路线上的供料边，保留实际的材料匹配条件供重试使用。
    @Nullable Set<Ingredient> failedIngredients;
    boolean strictCandidatePass;
    boolean bestEffortFallbackPass;
    @Nullable final List<String> missingOut;
    @Nullable final List<String> diagLog;
    int droppedDiagnosticLines;

    // Inverted index: Item → pre-cached stacks, built once from initial inventory.
    // Eliminates the O(N) scan of all 546+ inventory types inside countMatching.
    private final Map<Item, List<CachedStack>> inventoryIndex = new HashMap<>();
    private final Map<CraftingResolver.StackKey, CachedStack> stacksByKey = new HashMap<>();
    // 同一请求会多次经过共享配方；只缓存不依赖搜索中模拟库存的配方数据。
    private final Map<RecipeIndex.Entry, List<IngredientSpec>> declaredRecursiveInputs = new HashMap<>();
    private final Map<RecipeIndex.Entry, FixedScoreDemands> scoreGroups = new IdentityHashMap<>();
    boolean reuseScoreGroups = true;
    boolean skipTrivialSort = true;
    boolean reuseCandidatePools = true;
    boolean reuseScoreClaims = true;
    @Nullable CompatibilityProfile profile;
    private final Map<Recipe<?>, List<RecipeOutputSpec>> declaredRecipeOutputs = new IdentityHashMap<>();
    final Map<RecipeIndex.Entry, Set<CraftingResolver.StackKey>> candidateCycleInputs = new HashMap<>();
    @Nullable private Map<RecipeIndex.Entry, String> candidateRouteChecks;
    @Nullable private Map<Item, CandidateEngine.CandidatePool> candidatePools;
    private final Map<Recipe<?>, ItemStack> sliceDeclaredResults = new IdentityHashMap<>();
    private final Map<Recipe<?>, ModRecipeHandlers.Claim> sliceScoreClaims = new IdentityHashMap<>();
    long longestCallbackNanos;
    private long nextInventoryOrder;

    long profileStart() { return profile == null ? 0L : System.nanoTime(); }

    void profileEnd(Phase phase, long start) {
        if (profile != null) profile.finish(phase, start);
    }

    Collection<CandidateEngine.IngredientDemand> scoreDemands(RecipeIndex.Entry entry, List<IngredientSpec> specs) {
        if (!reuseScoreGroups || entry.recipe() instanceof CraftingRecipe) return CandidateEngine.specDemands(specs).values();
        var prior = scoreGroups.get(entry);
        if (prior != null && prior.matches(specs)) {
            if (profile != null) profile.groupHits++;
            return prior.demands();
        }
        var groups = CandidateEngine.specDemands(specs).values();
        var fixed = FixedScoreDemands.capture(specs, groups);
        if (fixed != null) scoreGroups.put(entry, fixed);
        else if (prior != null) scoreGroups.remove(entry);
        return groups;
    }

    void beginCandidateSlice() {
        if (candidateRouteChecks == null) candidateRouteChecks = new HashMap<>();
        else candidateRouteChecks.clear();
        sliceDeclaredResults.clear();
        sliceScoreClaims.clear();
    }

    @Nullable List<IngredientSpec> contextualScoreInputs(Recipe<?> recipe, @Nullable List<IngredientSpec> declared) {
        if (candidateRouteChecks == null || !reuseScoreClaims) {
            return CraftPacketUtils.applyPlanningIngredientContext(recipe, player, declared);
        }
        if (declared == null) return null;
        // 同一切片只复用处理器分发；上下文输入仍逐次读取，例如已安装的印模。
        var claim = sliceScoreClaims.get(recipe);
        if (claim == null) {
            claim = ModRecipeHandlers.claimFor(recipe);
            sliceScoreClaims.put(recipe, claim);
        } else if (profile != null) {
            profile.scoreClaimHits++;
        }
        var handler = claim.winner();
        return handler == null ? declared : handler.getPlanningIngredients(recipe, player, declared);
    }

    @Nullable Map<Item, CandidateEngine.CandidatePool> candidatePools() {
        if (candidateRouteChecks == null || !reuseCandidatePools) return null;
        if (candidatePools == null) candidatePools = new HashMap<>();
        return candidatePools;
    }

    ItemStack candidateDeclaredResult(Recipe<?> recipe) {
        // 非网格配方的主产物已有声明缓存；只复用切片内的读取，需求适配仍由调用者完成。
        if (candidateRouteChecks == null || recipe instanceof CraftingRecipe) {
            return ModRecipeHandlers.tryGetResultItem(recipe, level.registryAccess());
        }
        return sliceDeclaredResults.computeIfAbsent(recipe, key ->
                ModRecipeHandlers.tryGetResultItem(key, level.registryAccess()).copy()).copy();
    }

    String candidateRouteCheck(RecipeIndex.Entry entry, Supplier<String> probe) {
        return candidateRouteChecks == null ? probe.get() : candidateRouteChecks.computeIfAbsent(entry, ignored -> probe.get());
    }

    <T> T readRecipe(Recipe<?> recipe, Supplier<T> read) {
        if (candidateRouteChecks == null) return read.get();
        long start = System.nanoTime();
        try {
            return read.get();
        } catch (CraftingPlanningTimeoutException | CraftingPlanningLimitException | PlanningCallbackException guard) {
            throw guard;
        } catch (RuntimeException | LinkageError unavailable) {
            throw new PlanningCallbackException(recipe.getId(), unavailable);
        } finally {
            long elapsed = System.nanoTime() - start;
            longestCallbackNanos = Math.max(longestCallbackNanos, elapsed);
            PerformanceMonitor.recordPlanningLatency(PerformanceMonitor.PlanningLatencyPhase.DYNAMIC_ROUTE, elapsed);
        }
    }

    @Nullable List<IngredientSpec> declaredRecursiveInputs(RecipeIndex.Entry entry) {
        return declaredRecursiveInputs.computeIfAbsent(entry,
                candidate -> readRecipe(candidate.recipe(), () ->
                        CraftPacketUtils.extractSingleOperationRecursiveIngredientSpecs(candidate.recipe())));
    }

    List<RecipeOutputSpec> declaredRecipeOutputs(Recipe<?> recipe) {
        return declaredRecipeOutputs.computeIfAbsent(recipe, candidate -> {
            var handler = ModRecipeHandlers.claimFor(candidate).winner();
            return handler == null ? List.of() : readRecipe(candidate,
                    () -> List.copyOf(handler.getDeclaredOutputs(candidate, level.registryAccess())));
        });
    }

    private final Map<ResourceLocation, Integer> previewCandidateAttempts = new HashMap<>();
    int previewRootSlot = -1;
    int timeoutRootSlot = -1;

    void recordPreviewCandidate(RecipeIndex.Entry entry) {
        if (candidateRouteChecks != null) previewCandidateAttempts.merge(entry.recipeTypeId(), 1, Integer::sum);
    }

    List<String> busiestPreviewTypes() {
        return previewCandidateAttempts.entrySet().stream()
                .sorted(Map.Entry.<ResourceLocation, Integer>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(6).map(entry -> entry.getKey() + ":" + entry.getValue()).toList();
    }

    ResolutionContext(Level level,
                      Map<Item, List<RecipeIndex.Entry>> index,
                      List<ItemStack> available,
                      @Nullable Map<ResourceLocation, ResourceLocation> preferredRecipes) {
        this(level, index, available, preferredRecipes, null, null, null);
    }

    ResolutionContext genericCandidatesOnly() {
        this.genericCandidatesOnly = true;
        return this;
    }

    ResolutionContext(Level level,
                      Map<Item, List<RecipeIndex.Entry>> index,
                      List<ItemStack> available,
                      @Nullable Map<ResourceLocation, ResourceLocation> preferredRecipes,
                      @Nullable Map<ResourceLocation, ResourceLocation> forcedRecipes) {
        this(level, index, available, preferredRecipes, forcedRecipes, null, null);
    }

    ResolutionContext(Level level,
                      Map<Item, List<RecipeIndex.Entry>> index,
                      List<ItemStack> available,
                      @Nullable Map<ResourceLocation, ResourceLocation> preferredRecipes,
                      @Nullable ServerPlayer player,
                      @Nullable CraftStorageEndpoint storageEndpoint) {
        this(level, index, available, preferredRecipes, null, player, storageEndpoint);
    }

    ResolutionContext(Level level,
                      Map<Item, List<RecipeIndex.Entry>> index,
                      List<ItemStack> available,
                      @Nullable Map<ResourceLocation, ResourceLocation> preferredRecipes,
                      @Nullable Map<ResourceLocation, ResourceLocation> forcedRecipes,
                      @Nullable ServerPlayer player,
                      @Nullable CraftStorageEndpoint storageEndpoint) {
        this.level = level;
        this.index = index;
        this.reusableCatalystRoutes = level == null
                ? Map.of() : RecipeIndex.reusableCatalystRoutes(level);
        this.counts = new LinkedHashMap<>();
        this.steps = new ArrayList<>();
        this.recipeCycles = new RecipeCycleGuard();
        this.preferredRecipes = immutableOrNull(preferredRecipes);
        this.forcedRecipes = immutableOrNull(forcedRecipes);
        this.preferredRecipesUseTags = hasStackPreferenceKey(this.preferredRecipes);
        this.forcedRecipesUseTags = hasStackPreferenceKey(this.forcedRecipes);
        this.player = player;
        this.storageEndpoint = storageEndpoint;
        this.deadlineNanos = resolveDeadlineNanos();
        this.abortOnTimeout = false;
        this.bestEffort = false;
        this.missingOut = null;
        this.diagLog = diagnosticsRequested() ? new ArrayList<>() : null;

        for (ItemStack stack : available) addInitial(stack);
        buildInventoryIndex();
    }

    ResolutionContext(Level level,
                      Map<Item, List<RecipeIndex.Entry>> index,
                      Map<CraftingResolver.StackKey, ? extends Number> keyedCounts,
                      @Nullable Map<ResourceLocation, ResourceLocation> preferredRecipes,
                      boolean bestEffort,
                      @Nullable List<String> missingOut) {
        this(level, index, keyedCounts, preferredRecipes, null, null, null,
                bestEffort, missingOut);
    }

    ResolutionContext(Level level,
                      Map<Item, List<RecipeIndex.Entry>> index,
                      Map<CraftingResolver.StackKey, ? extends Number> keyedCounts,
                      @Nullable Map<ResourceLocation, ResourceLocation> preferredRecipes,
                      boolean bestEffort,
                      @Nullable List<String> missingOut,
                      long deadlineNanos,
                      boolean abortOnTimeout) {
        this(level, index, keyedCounts, preferredRecipes, null, null, null,
                bestEffort, missingOut, deadlineNanos, abortOnTimeout);
    }

    ResolutionContext(Level level,
                      Map<Item, List<RecipeIndex.Entry>> index,
                      Map<CraftingResolver.StackKey, ? extends Number> keyedCounts,
                      @Nullable Map<ResourceLocation, ResourceLocation> preferredRecipes,
                      @Nullable ServerPlayer player,
                      @Nullable CraftStorageEndpoint storageEndpoint,
                      boolean bestEffort,
                      @Nullable List<String> missingOut) {
        this(level, index, keyedCounts, preferredRecipes, null, player, storageEndpoint,
                bestEffort, missingOut, resolveDeadlineNanos(), false);
    }

    ResolutionContext(Level level,
                      Map<Item, List<RecipeIndex.Entry>> index,
                      Map<CraftingResolver.StackKey, ? extends Number> keyedCounts,
                      @Nullable Map<ResourceLocation, ResourceLocation> preferredRecipes,
                      @Nullable Map<ResourceLocation, ResourceLocation> forcedRecipes,
                      @Nullable ServerPlayer player,
                      @Nullable CraftStorageEndpoint storageEndpoint,
                      boolean bestEffort,
                      @Nullable List<String> missingOut) {
        this(level, index, keyedCounts, preferredRecipes, forcedRecipes, player, storageEndpoint,
                bestEffort, missingOut, resolveDeadlineNanos(), false);
    }

    ResolutionContext(Level level,
                      Map<Item, List<RecipeIndex.Entry>> index,
                      Map<CraftingResolver.StackKey, ? extends Number> keyedCounts,
                      @Nullable Map<ResourceLocation, ResourceLocation> preferredRecipes,
                      @Nullable Map<ResourceLocation, ResourceLocation> forcedRecipes,
                      @Nullable ServerPlayer player,
                      @Nullable CraftStorageEndpoint storageEndpoint,
                      boolean bestEffort,
                      @Nullable List<String> missingOut,
                      long deadlineNanos,
                      boolean abortOnTimeout) {
        this.level = level;
        this.index = index;
        this.reusableCatalystRoutes = level == null
                ? Map.of() : RecipeIndex.reusableCatalystRoutes(level);
        this.counts = new LinkedHashMap<>();
        this.steps = new ArrayList<>();
        this.recipeCycles = new RecipeCycleGuard();
        this.preferredRecipes = immutableOrNull(preferredRecipes);
        this.forcedRecipes = immutableOrNull(forcedRecipes);
        this.preferredRecipesUseTags = hasStackPreferenceKey(this.preferredRecipes);
        this.forcedRecipesUseTags = hasStackPreferenceKey(this.forcedRecipes);
        this.player = player;
        this.storageEndpoint = storageEndpoint;
        this.deadlineNanos = deadlineNanos;
        this.abortOnTimeout = abortOnTimeout;
        this.bestEffort = bestEffort;
        this.missingOut = missingOut;
        this.diagLog = diagnosticsRequested() ? new ArrayList<>() : null;
        for (Map.Entry<CraftingResolver.StackKey, ? extends Number> entry : keyedCounts.entrySet()) {
            long amount = entry.getValue() == null ? 0L : entry.getValue().longValue();
            if (amount > 0L) {
                counts.put(entry.getKey(), amount);
                MaterialKey material = MaterialKey.of(entry.getKey().toStack());
                addSupply(newSupply(material, new MaterialSource.InitialPool(material), amount));
            }
        }
        buildInventoryIndex();
    }

    @Nullable
    private static Map<ResourceLocation, ResourceLocation> immutableOrNull(
            @Nullable Map<ResourceLocation, ResourceLocation> values) {
        return values == null || values.isEmpty() ? null : Map.copyOf(values);
    }

    private static boolean hasStackPreferenceKey(@Nullable Map<ResourceLocation, ResourceLocation> recipes) {
        return recipes != null && recipes.keySet().stream().anyMatch(CraftingResolver::isStackPreferenceKey);
    }

    ResolutionContext withMaterialLocks(@Nullable Map<String, ItemStack> locks) {
        materialLocks = MaterialLocks.immutableCopy(locks);
        return this;
    }

    ResolutionContext withPreferences(@Nullable PlanningPreferences values) {
        preferences = values == null ? PlanningPreferences.empty() : values;
        excludedRecipes = preferences.excludedRecipes();
        return this;
    }

    Ingredient lockedIngredient(ResourceLocation recipeId, Ingredient ingredient) {
        Ingredient hardLocked = MaterialLocks.narrow(recipeId, ingredient, materialLocks);
        if (hardLocked != ingredient) return hardLocked;
        return preferredIngredient(recipeId, ingredient);
    }

    List<IngredientSpec> lockedSpecs(ResourceLocation recipeId, List<IngredientSpec> specs) {
        if (specs == null || specs.isEmpty()) return specs;
        List<IngredientSpec> hardLocked =
                MaterialLocks.narrowSpecs(recipeId, specs, materialLocks);
        List<IngredientSpec> preferred = new ArrayList<>(hardLocked.size());
        for (IngredientSpec spec : hardLocked) {
            if (spec == null || spec.isEmpty()) {
                preferred.add(spec);
            } else {
                preferred.add(new IngredientSpec(
                        preferredIngredient(recipeId, spec.ingredient()),
                        spec.count(), spec.consumption()));
            }
        }
        return List.copyOf(preferred);
    }

    private Ingredient preferredIngredient(ResourceLocation recipeId, Ingredient ingredient) {
        if (preferences.ingredientChoices().isEmpty() || ingredient == null || ingredient.isEmpty()) return ingredient;
        ItemStack requested = preferences.ingredientChoice(
                MaterialLocks.key(recipeId, ingredient));
        if (requested == null) return ingredient;
        ItemStack canonical = MaterialLocks.canonicalCandidate(ingredient, requested);
        return canonical == null ? ingredient
                : CraftingResolver.ingredientOf(canonical,
                IngredientMatcher.requiresNbt(ingredient));
    }

    boolean isNoRecipe(Ingredient ingredient) {
        if (preferences.recipeChoices().isEmpty() || ingredient == null || ingredient.isEmpty()) return false;
        boolean found = false;
        for (ItemStack option : ingredient.getItems()) {
            if (option.isEmpty()) continue;
            found = true;
            if (!preferences.isNoRecipe(option)) return false;
        }
        return found;
    }

    boolean isNoRecipe(ItemStack item) {
        return item != null && !item.isEmpty() && preferences.isNoRecipe(item);
    }

    @Nullable
    ResourceLocation preferredRecipeFor(ItemStack output) {
        if (output == null || output.isEmpty()) return null;
        ResourceLocation stored = preferences.preferredRecipe(output);
        if (stored != null) return stored;
        return recipeForStack(output, preferredRecipes, preferredRecipesUseTags);
    }

    @Nullable
    ResourceLocation forcedRecipeFor(Ingredient ingredient) {
        if (forcedRecipes == null || ingredient == null || ingredient.isEmpty()) return null;
        for (ItemStack option : ingredient.getItems()) {
            if (option == null || option.isEmpty()) continue;
            ResourceLocation forced = recipeForStack(option, forcedRecipes, forcedRecipesUseTags);
            if (forced != null) return forced;
        }
        return null;
    }

    @Nullable
    ResourceLocation forcedRecipeForTool(ItemStack tool) {
        return forcedRecipes == null ? null : recipeForStack(tool, forcedRecipes, forcedRecipesUseTags);
    }

    @Nullable
    private static ResourceLocation recipeForStack(ItemStack stack,
                                                    @Nullable Map<ResourceLocation, ResourceLocation> recipes,
                                                    boolean usesTags) {
        if (recipes == null) return null;
        // 只有偏好表包含精确变体时才序列化 NBT 并计算哈希。
        if (usesTags && stack.hasTag()) {
            ResourceLocation exactKey = CraftingResolver.preferenceKey(stack);
            ResourceLocation exact = exactKey == null ? null : recipes.get(exactKey);
            if (exact != null) return exact;
        }
        ResourceLocation itemKey = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return itemKey == null ? null : recipes.get(itemKey);
    }

    boolean activateForcedRecipe(ResourceLocation recipeId) {
        return activeForcedRecipes.add(recipeId);
    }

    void deactivateForcedRecipe(ResourceLocation recipeId) {
        activeForcedRecipes.remove(recipeId);
    }

    boolean isForcedRecipeActive(ResourceLocation recipeId) {
        return activeForcedRecipes.contains(recipeId);
    }

    /** 只合并后续已知的同一物品需求，不把标签中的可选物误当成必需材料。 */
    long pendingConsumption(ItemStack output) {
        long total = 0L;
        for (List<ScaledIngredientSpec> inputs : pendingInputs) {
            for (ScaledIngredientSpec input : inputs) {
                if (input.isEmpty() || input.role() == DemandRole.CATALYST
                        || input.consumption().kind() == InputConsumption.Kind.DURABILITY) {
                    continue;
                }
                ItemStack[] options = input.ingredient().getItems();
                if (options.length == 0) continue;
                boolean same = true;
                for (ItemStack option : options) {
                    if (!ItemStack.isSameItemSameTags(option, output)) {
                        same = false;
                        break;
                    }
                }
                if (same) total = MaterialSources.saturatedAdd(total, input.count());
            }
        }
        return total;
    }

    boolean diagnosticsEnabled() {
        return diagLog != null;
    }

    /**
     * 诊断开关或调试日志任一开启都记录解析轨迹。
     *
     * <p>只认 {@link Diagnostics} 时，玩家遇到的「计划树里的配方执行时消失」在日志里
     * 完全没有候选被滤掉的痕迹；调试日志已经打开的场景应当同时拿到这份轨迹。</p>
     */
    private static boolean diagnosticsRequested() {
        return Diagnostics.isEnabled() || RSIntegrationMod.isDebugLoggingEnabled();
    }

    int missingCount() {
        return missingOut == null ? 0 : missingOut.size();
    }

    void addMissing(String missing) {
        if (missingOut != null && missing != null && !missingOut.contains(missing)) {
            missingOut.add(missing);
        }
    }

    /** 取某个检查点之后新增的缺料记录，供聚合诊断使用。 */
    List<String> missingSince(int checkpoint) {
        if (missingOut == null || checkpoint < 0 || checkpoint >= missingOut.size()) return List.of();
        return List.copyOf(missingOut.subList(checkpoint, missingOut.size()));
    }

    /** 回滚探测候选时产生的缺料记录，避免失败备选污染最终结果。 */
    void truncateMissing(int checkpoint) {
        if (missingOut == null || checkpoint < 0 || checkpoint >= missingOut.size()) return;
        missingOut.subList(checkpoint, missingOut.size()).clear();
    }

    void diag(String msg) {
        if (diagLog == null) return;
        if (diagLog.size() < MAX_DIAGNOSTIC_LINES) {
            diagLog.add(msg);
        } else {
            droppedDiagnosticLines++;
        }
    }

    void dumpDiagnostics() {
        if (diagLog == null || diagLog.isEmpty()) return;
        RSIntegrationMod.LOGGER.info("[RSI-Diag] resolver trace lines={} dropped={}",
                diagLog.size(), droppedDiagnosticLines);
        for (String line : diagLog) {
            RSIntegrationMod.LOGGER.info("[RSI-Diag] {}", line);
        }
        diagLog.clear();
        droppedDiagnosticLines = 0;
    }

    void pushConversionFamily(Set<Item> family) {
        if (family != null && !family.isEmpty()) activeConversionFamilies.addLast(family);
    }

    void popConversionFamily(Set<Item> family) {
        if (family != null && !family.isEmpty()) activeConversionFamilies.removeLastOccurrence(family);
    }

    boolean shouldSkipActiveConversion(CraftingRecipe recipe,
                                       ItemStack output) {
        for (Set<Item> family : activeConversionFamilies) {
            if (NonProductiveTagConversionGuard.shouldSkipForFamily(family, recipe, output)) return true;
        }
        return false;
    }

    void recordDepthGuard(int depth, int maxDepth) {
        depthGuardHits++;
        deepestGuardDepth = Math.max(deepestGuardDepth, depth);
        depthGuardLimit = maxDepth;
    }

    void recordStepGuard(int steps, int maxSteps) {
        stepGuardHits++;
        largestGuardStepCount = Math.max(largestGuardStepCount, steps);
        stepGuardLimit = maxSteps;
    }

    void logGuardSummary() {
        if (depthGuardHits == 0 && stepGuardHits == 0) return;
        RSIntegrationMod.debug("[RSI-Step] resolution guards depthHits={} deepestDepth={}/{} "
                        + "stepHits={} largestStepCount={}/{}",
                depthGuardHits, deepestGuardDepth, depthGuardLimit,
                stepGuardHits, largestGuardStepCount, stepGuardLimit);
    }

    boolean timedOut() {
        boolean expired = deadlineNanos != Long.MAX_VALUE && System.nanoTime() - deadlineNanos >= 0L;
        if (expired && !timeoutReached) {
            timeoutReached = true;
            timeoutRootSlot = previewRootSlot;
        }
        if (expired && abortOnTimeout) throw new CraftingPlanningTimeoutException();
        return expired;
    }

    boolean timeoutReached() {
        return timeoutReached;
    }

    void requireKnownPreviewBudget() {
        if (timeoutReached) throw new CraftingPlanningTimeoutException();
        if (depthGuardHits > 0) throw new CraftingPlanningLimitException(
                "depth=" + deepestGuardDepth + " limit=" + depthGuardLimit);
        if (stepGuardHits > 0) throw new CraftingPlanningLimitException(
                "steps=" + largestGuardStepCount + " limit=" + stepGuardLimit);
        if (ensureLimitReached) throw new CraftingPlanningLimitException("ensureCalls=" + ensureCalls);
    }

    static long deadlineAfterMillis(int timeoutMs) {
        long started = System.nanoTime();
        long budget = Math.max(1L, timeoutMs) * 1_000_000L;
        long deadline = started + budget;
        return deadline < started ? Long.MAX_VALUE : deadline;
    }

    void beginUndo() {
        undoCheckpoints.push(undoStack.size());
        if (extensionBudget != null) extensionCheckpoints.push(extensionBudget.mark());
        supplyUndoCheckpoints.push(supplyUndoStack.size());
        stepCheckpoints.push(steps.size());
        graphNodeCheckpoints.push(graphNodes.size());
        graphAllocationCheckpoints.push(graphAllocations.size());
        graphUnresolvedCheckpoints.push(graphUnresolved.size());
        supplyCheckpoints.push(supplies.size());
        nodeIdCheckpoints.push(nextNodeId);
        allocationIdCheckpoints.push(nextAllocationId);
    }

    void commitUndo() {
        undoCheckpoints.pop();
        if (extensionBudget != null) extensionCheckpoints.pop();
        supplyUndoCheckpoints.pop();
        stepCheckpoints.pop();
        graphNodeCheckpoints.pop();
        graphAllocationCheckpoints.pop();
        graphUnresolvedCheckpoints.pop();
        supplyCheckpoints.pop();
        nodeIdCheckpoints.pop();
        allocationIdCheckpoints.pop();
        if (undoCheckpoints.isEmpty()) {
            undoStack.clear();
            supplyUndoStack.clear();
        }
    }

    void rollback() {
        int ucp = undoCheckpoints.pop();
        if (extensionBudget != null) extensionBudget.rollback(extensionCheckpoints.pop());
        int supplyUndoCp = supplyUndoCheckpoints.pop();
        int scp = stepCheckpoints.pop();
        int ncp = graphNodeCheckpoints.pop();
        int acp = graphAllocationCheckpoints.pop();
        int unresolvedCp = graphUnresolvedCheckpoints.pop();
        int supplyCount = supplyCheckpoints.pop();
        nextNodeId = nodeIdCheckpoints.pop();
        nextAllocationId = allocationIdCheckpoints.pop();
        while (undoStack.size() > ucp) {
            UndoEntry e = undoStack.pop();
            if (e.oldValue == null) counts.remove(e.key);
            else {
                if (!counts.containsKey(e.key)) indexStack(e.key);
                counts.put(e.key, e.oldValue);
            }
        }
        while (steps.size() > scp) steps.remove(steps.size() - 1);
        while (graphNodes.size() > ncp) graphNodes.remove(graphNodes.size() - 1);
        while (graphAllocations.size() > acp) graphAllocations.remove(graphAllocations.size() - 1);
        while (graphUnresolved.size() > unresolvedCp) graphUnresolved.remove(graphUnresolved.size() - 1);
        while (supplyUndoStack.size() > supplyUndoCp) {
            SupplyUndoEntry entry = supplyUndoStack.pop();
            entry.supply.remaining = entry.oldRemaining;
        }
        while (supplies.size() > supplyCount) removeLastSupply();
        if (undoCheckpoints.isEmpty()) {
            undoStack.clear();
            supplyUndoStack.clear();
        }
    }

    void add(ItemStack stack) {
        if (stack.isEmpty() || stack.getCount() <= 0) return;
        addCount(stack);
    }

    private void addInitial(ItemStack stack) {
        if (stack.isEmpty() || stack.getCount() <= 0) return;
        addCount(stack);
        MaterialKey material = MaterialKey.of(stack);
        addSupply(newSupply(material, new MaterialSource.InitialPool(material), stack.getCount()));
    }

    void addProduced(ItemStack stack, MaterialSource.ProducerOutput source) {
        addProduced(stack, stack.getCount(), source);
    }

    /** 只调整尚未分配、且没有旧事务会恢复的初始库存。中间产物或已结算供料须重新取快照。 */
    boolean reduceUnusedInitial(CraftingResolver.StackKey key, long previous, long current) {
        if (current < 0 || current >= previous || counts.getOrDefault(key, 0L) != previous) return false;
        var lots = suppliesByMaterial.get(new MaterialKey(key.item(), key.tag()));
        if (lots == null || lots.size() != 1) return false;
        var lot = lots.get(0);
        if (!(lot.source instanceof MaterialSource.InitialPool) || lot.remaining != previous
                || undoStack.stream().anyMatch(entry -> entry.key.equals(key))) return false;
        lot.remaining = current;
        if (current == 0) counts.remove(key);
        else counts.put(key, current);
        return true;
    }

    void addProduced(ItemStack stack, long amount, MaterialSource.ProducerOutput source) {
        if (stack.isEmpty() || amount <= 0L) return;
        addCount(CraftingResolver.StackKey.of(stack, true), amount);
        addSupply(newSupply(MaterialKey.of(stack), source, amount));
    }

    private SupplyLot newSupply(MaterialKey material, MaterialSource source, long count) {
        return new SupplyLot(material, source, count);
    }

    private void addSupply(SupplyLot supply) {
        supplies.add(supply);
        suppliesByMaterial.computeIfAbsent(supply.material, ignored -> new ArrayList<>())
                .add(supply);
    }

    private void removeLastSupply() {
        SupplyLot supply = supplies.remove(supplies.size() - 1);
        List<SupplyLot> materialSupplies = suppliesByMaterial.get(supply.material);
        if (materialSupplies == null) return;
        materialSupplies.remove(supply);
        if (materialSupplies.isEmpty()) suppliesByMaterial.remove(supply.material);
    }

    private void addCount(ItemStack stack) {
        addCount(CraftingResolver.StackKey.of(stack, true), stack.getCount());
    }

    private void addCount(CraftingResolver.StackKey key, long amount) {
        if (amount <= 0L) return;
        if (!undoCheckpoints.isEmpty()) undoStack.push(new UndoEntry(key, counts.get(key)));
        Long prev = counts.get(key);
        counts.merge(key, amount, MaterialSources::saturatedAdd);
        if (prev == null) indexStack(key);
    }

    void add(Item item, int count) {
        if (count <= 0) return;
        ItemStack stack = new ItemStack(item);
        addCount(CraftingResolver.StackKey.of(stack, true), count);
    }

    NodeId allocateNodeId() {
        return new NodeId(nextNodeId++);
    }

    void addGraphNode(CraftNode node) {
        graphNodes.add(node);
    }

    void addAllocation(InputPortId consumer, SupplySlice slice) {
        graphAllocations.add(new MaterialAllocation(new AllocationId(nextAllocationId++), consumer,
                slice.source(), slice.material(), slice.quantity()));
    }

    void addUnresolved(InputPortId consumer, Ingredient ingredient, long quantity) {
        ItemStack[] display = ingredient.getItems();
        ItemStack hint = display.length == 0 ? ItemStack.EMPTY : display[0];
        graphUnresolved.add(new UnresolvedDemand(consumer, ingredient, quantity, hint));
    }

    private void indexStack(CraftingResolver.StackKey key) {
        CachedStack existing = stacksByKey.get(key);
        if (existing != null) {
            existing.inventoryOrder = nextInventoryOrder++;
            return;
        }
        CachedStack cachedStack = new CachedStack(key);
        cachedStack.inventoryOrder = nextInventoryOrder++;
        stacksByKey.put(key, cachedStack);
        List<CachedStack> stacks = inventoryIndex.computeIfAbsent(key.item(), k -> new ArrayList<>());
        // A key removed during a speculative branch remains cached in this index.
        // Re-adding it after rollback must not append a duplicate candidate, or
        // countMatching would count the same physical stack more than once.
        stacks.add(cachedStack);
    }

    long countMatching(Ingredient ingredient) {
        if (ingredient.isEmpty()) return 0;
        long total = 0L;
        if (ingredient.getClass() == Ingredient.class && extensionBudget == null) {
            var options = ingredient.getItems();
            if (options.length == 1 && !options[0].isEmpty() && !options[0].hasTag()) {
                // 原版无 NBT 约束的单物品谓词已由物品桶匹配，数量仍从当前账本读取。
                for (CachedStack cached : inventoryIndex.getOrDefault(options[0].getItem(), List.of())) {
                    total = MaterialSources.saturatedAdd(total, counts.getOrDefault(cached.key, 0L));
                }
                return total;
            }
        }
        Set<Item> types = IngredientMatcher.itemTypesForMatching(ingredient);
        if (types == null) {
            for (var entry : counts.entrySet()) {
                long count = entry.getValue();
                if (count > 0 && matches(ingredient, entry.getKey())) {
                    total = MaterialSources.saturatedAdd(total, count);
                }
            }
        } else {
            // 物品桶仅缩小范围；数量读取当前模拟库存，NBT 仍用原谓词核验。
            for (Item item : types) {
                for (CachedStack cached : inventoryIndex.getOrDefault(item, List.of())) {
                    long count = counts.getOrDefault(cached.key, 0L);
                    if (count > 0 && IngredientMatcher.test(ingredient, cached.stack)) {
                        total = MaterialSources.saturatedAdd(total, count);
                    }
                }
            }
        }
        if (extensionBudget != null && total < Long.MAX_VALUE) {
            int mark = extensionBudget.mark();
            try {
                total += takeExtension(ingredient, Long.MAX_VALUE - total, null);
            } finally {
                extensionBudget.rollback(mark);
            }
        }
        return total;
    }

    void setExtensionStock(RegisteredMaterialSources.StockSnapshot stock) {
        if (stock.isEmpty()) return;
        extensionStock = stock;
        extensionBudget = stock.budget();
        for (var key : stock.variants()) {
            extensionVariants.computeIfAbsent(key.item(), ignored -> new ArrayList<>()).add(key);
        }
    }

    private Iterable<CraftingResolver.StackKey> extensionKeys(Ingredient ingredient) {
        var types = IngredientMatcher.itemTypesForMatching(ingredient);
        if (types == null) return extensionStock.variants();
        return () -> types.stream().flatMap(item -> extensionVariants.getOrDefault(item, List.of()).stream())
                .iterator();
    }

    private long takeExtension(Ingredient ingredient, long needed, @Nullable List<SupplySlice> slices) {
        long remaining = needed;
        for (CraftingResolver.StackKey key : extensionKeys(ingredient)) {
            if (remaining == 0) break;
            if (!matches(ingredient, key)) continue;
            remaining -= takeExtension(key, remaining, slices);
        }
        return needed - remaining;
    }

    private long takeExtension(CraftingResolver.StackKey key, long needed, @Nullable List<SupplySlice> slices) {
        long taken = 0;
        for (var share : extensionBudget.take(key, needed)) {
            taken += share.count();
            if (slices != null) {
                var material = new MaterialKey(key.item(), key.tag());
                slices.add(new SupplySlice(new MaterialSource.InitialPool(material, share.source()), material, share.count()));
            }
        }
        return taken;
    }

    /** 计数与消费共用候选范围；只索引物品身份，数量和真实谓词每次重验。 */
    private Iterable<CraftingResolver.StackKey> candidateKeys(Ingredient ingredient) {
        Set<Item> items = IngredientMatcher.itemTypesForMatching(ingredient);
        if (items == null) return counts.keySet();
        // 物品集合和 indexStack 已分别去重；不把回滚后数量为零的旧变体交给消费排序。
        return () -> items.stream()
                .flatMap(item -> inventoryIndex.getOrDefault(item, List.of()).stream())
                .map(cached -> cached.key)
                .filter(key -> counts.getOrDefault(key, 0L) > 0L)
                .iterator();
    }

    /**
     * 按候选物品的实际 Damage NBT 计算耐久输入需要的物理件数。
     *
     * <p>规划不能只查看 Ingredient 中未磨损的模板，否则一把快损坏的工具
     * 会被错误地当成能完成整批操作。已有物品按剩余耐久优先使用，不足部分
     * 再按新造模板的满耐久容量计算。</p>
     */
    long requiredDurabilityItems(IngredientSpec spec, long operations) {
        if (spec == null || spec.isEmpty()
                || spec.consumption().kind()
                != InputConsumption.Kind.DURABILITY) {
            return CraftPacketUtils.requiredCount(spec, operations);
        }
        long safeOperations = Math.max(1L, operations);
        long damagePerUse = Math.max(1L, spec.consumption().unitsPerOperation());
        record DurabilityCandidate(long count, long usesPerItem) {}
        List<DurabilityCandidate> candidates = new ArrayList<>();
        for (Map.Entry<CraftingResolver.StackKey, Long> entry : counts.entrySet()) {
            long count = entry.getValue() == null ? 0L : entry.getValue();
            if (count <= 0L || !matches(spec.ingredient(), entry.getKey())) continue;
            CachedStack cached = stacksByKey.get(entry.getKey());
            ItemStack stack = cached == null ? entry.getKey().toStack() : cached.stack;
            if (stack.isEmpty()) continue;
            // 原生执行会跳过不可损坏工具的磨损，已有工具应能覆盖整批操作。
            if (!stack.isDamageableItem()) return 1L;
            long remaining = Math.max(0L,
                    (long) stack.getMaxDamage() - stack.getDamageValue());
            long usesPerItem = ceilDiv(remaining, damagePerUse);
            if (usesPerItem > 0L) {
                candidates.add(new DurabilityCandidate(count, usesPerItem));
            }
        }
        candidates.sort((left, right) ->
                Long.compare(right.usesPerItem(), left.usesPerItem()));

        long remainingUses = safeOperations;
        long itemCount = 0L;
        for (DurabilityCandidate candidate : candidates) {
            if (remainingUses <= 0L) break;
            long neededItems = ceilDiv(remainingUses, candidate.usesPerItem());
            long usedItems = Math.min(candidate.count(), neededItems);
            long coveredUses = multiplySaturated(usedItems, candidate.usesPerItem());
            remainingUses = Math.max(0L, remainingUses - coveredUses);
            itemCount = saturatingAdd(itemCount, usedItems);
        }
        if (remainingUses > 0L) {
            long freshUses = Math.max(1L, ceilDiv(
                    CraftPacketUtils.capacityPerItemForPlanning(spec), damagePerUse));
            itemCount = saturatingAdd(itemCount, ceilDiv(remainingUses, freshUses));
        }
        return Math.min(safeOperations, itemCount);
    }

    record DurabilitySupply(List<SupplySlice> slices, long remainingUses) {}

    /** 按真正分配的工具剩余耐久扣减需求，多个工具可以接力完成这一槽。 */
    DurabilitySupply takeDurabilityTools(Ingredient ingredient, long uses, long damagePerUse) {
        if (forcedRecipeFor(ingredient) != null) return new DurabilitySupply(List.of(), uses);
        record Tool(CraftingResolver.StackKey key, long capacity) {}
        List<Tool> tools = new ArrayList<>();
        for (var key : sortedMatchingKeys(ingredient)) {
            if (!matches(ingredient, key)) continue;
            long capacity = toolUses(stacksByKey.get(key).stack, damagePerUse);
            if (capacity > 0) tools.add(new Tool(key, capacity));
        }
        tools.sort(Comparator.comparingLong(Tool::capacity).reversed());
        long usable = Math.max(0L, countMatching(ingredient)
                - RSIntegrationConfig.getProtectedReserve(ingredient));
        List<SupplySlice> slices = new ArrayList<>();
        for (Tool tool : tools) {
            if (uses == 0 || usable == 0) break;
            long count = Math.min(usable, Math.min(counts.getOrDefault(tool.key(), 0L),
                    ceilDiv(uses, tool.capacity())));
            long took = consumeSupplyLots(stacksByKey.get(tool.key()).material, count, slices, false);
            if (took == 0) continue;
            decrement(tool.key(), took);
            usable -= took;
            uses = Math.max(0L, uses - multiplySaturated(took, tool.capacity()));
        }
        if (extensionBudget != null && uses > 0 && usable > 0) {
            List<Tool> external = new ArrayList<>();
            for (var key : extensionKeys(ingredient)) {
                if (!matches(ingredient, key)) continue;
                long capacity = toolUses(key.toStack(), damagePerUse);
                if (capacity > 0) external.add(new Tool(key, capacity));
            }
            external.sort(Comparator.comparingLong(Tool::capacity).reversed());
            for (Tool tool : external) {
                if (uses == 0 || usable == 0) break;
                long took = takeExtension(tool.key(), Math.min(usable, ceilDiv(uses, tool.capacity())), slices);
                usable -= took;
                uses = Math.max(0L, uses - multiplySaturated(took, tool.capacity()));
            }
        }
        return new DurabilitySupply(List.copyOf(slices), uses);
    }

    static long toolUses(ItemStack stack, long damagePerUse) {
        if (stack.isEmpty()) return 0L;
        if (!stack.isDamageableItem()) return Long.MAX_VALUE;
        return DurabilityMath.usesForRemainingDurability(
                (long) stack.getMaxDamage() - stack.getDamageValue(), damagePerUse);
    }

    private static long saturatingAdd(long left, long right) {
        return right > Long.MAX_VALUE - left ? Long.MAX_VALUE : left + right;
    }

    private static long multiplySaturated(long left, long right) {
        if (left <= 0L || right <= 0L) return 0L;
        return left > Long.MAX_VALUE / right ? Long.MAX_VALUE : left * right;
    }

    private static long ceilDiv(long value, long divisor) {
        if (value <= 0L) return 0L;
        long safeDivisor = Math.max(1L, divisor);
        return value / safeDivisor + (value % safeDivisor == 0L ? 0L : 1L);
    }

    SupplyConsumption consumeMatchingDetailed(Ingredient ingredient, long needed) {
        return consumeMatchingDetailed(ingredient, needed, false);
    }

    SupplyConsumption consumeProducedMatchingDetailed(Ingredient ingredient, long needed) {
        return consumeMatchingDetailed(ingredient, needed, true);
    }

    private SupplyConsumption consumeMatchingDetailed(
            Ingredient ingredient, long needed, boolean producedOnly) {
        long remaining = needed;
        List<SupplySlice> slices = new ArrayList<>();
        List<CraftingResolver.StackKey> sortedKeys = sortedMatchingKeys(ingredient);
        long start = profileStart();
        for (CraftingResolver.StackKey key : sortedKeys) {
            if (remaining <= 0) break;
            long available = counts.getOrDefault(key, 0L);
            if (available <= 0 || !matches(ingredient, key)) continue;
            long requested = Math.min(available, remaining);
            CachedStack cached = stacksByKey.get(key);
            MaterialKey material = cached != null
                    ? cached.material : MaterialKey.of(key.toStack());
            long supplied = consumeSupplyLots(material, requested, slices, producedOnly);
            if (supplied <= 0) continue;
            decrement(key, supplied);
            remaining -= supplied;
            addRemainder(key, supplied);
            if (!producedOnly && supplied != requested) break;
        }
        if (!producedOnly && extensionBudget != null && remaining > 0) {
            int first = slices.size();
            remaining -= takeExtension(ingredient, remaining, slices);
            for (int index = first; index < slices.size(); index++) {
                var slice = slices.get(index);
                addRemainder(CraftingResolver.StackKey.of(slice.material().toStack(1), true), slice.quantity());
            }
        }
        var result = new SupplyConsumption(List.copyOf(slices), needed, needed - remaining);
        profileEnd(Phase.TAKE, start);
        return result;
    }

    boolean consumeMatching(Ingredient ingredient, long needed) {
        long remaining = needed;
        var keys = sortedMatchingKeys(ingredient);
        long start = profileStart();
        for (CraftingResolver.StackKey key : keys) {
            if (remaining <= 0) break;
            long available = counts.getOrDefault(key, 0L);
            if (available <= 0 || !matches(ingredient, key)) continue;
            long take = Math.min(available, remaining);
            decrement(key, take);
            remaining -= take;
            addRemainder(key, take);
        }
        profileEnd(Phase.TAKE, start);
        return remaining <= 0;
    }

    private List<CraftingResolver.StackKey> sortedMatchingKeys(Ingredient ingredient) {
        long start = profileStart();
        List<CraftingResolver.StackKey> sortedKeys = new ArrayList<>();
        candidateKeys(ingredient).forEach(sortedKeys::add);
        profileEnd(Phase.COLLECT, start);
        if (skipTrivialSort && sortedKeys.size() <= 1) {
            if (profile != null) profile.skippedSorts++;
            return sortedKeys;
        }
        start = profileStart();
        if (GoetySoulTotemCrafting.isSoulTotemIngredient(ingredient)) {
            sortedKeys.sort(Comparator
                    .comparingInt((CraftingResolver.StackKey key) ->
                            GoetySoulTotemCrafting.storedSouls(key.toStack()))
                    .reversed()
                    .thenComparing(key -> key.tag() == null ? "" : key.tag()));
        } else if (SpellScrollSelection.acceptsAnyScroll(ingredient)) {
            sortedKeys.sort(Comparator
                    .comparingInt((CraftingResolver.StackKey key) ->
                            SpellScrollSelection.rarity(key.toStack()))
                    .thenComparingInt(key ->
                            SpellScrollSelection.level(key.toStack()))
                    .thenComparing(key -> SpellScrollSelection.spellId(key.toStack()))
                    .thenComparing(key -> key.tag() == null ? "" : key.tag()));
        } else {
            MaterialVariantPreferences.Snapshot preferences =
                    MaterialVariantPreferences.snapshot();
            // 原全表路径以 counts 的当前插入顺序打破同优先级 NBT 的平局；
            // 原普通物品索引路径则保留族内初始顺序。只记录顺序，不再扫描全表。
            boolean currentInsertionOrder = ingredient.getClass() != Ingredient.class
                    || Arrays.stream(ingredient.getItems())
                            .noneMatch(template -> !template.isEmpty() && !template.hasTag());
            sortedKeys.sort(Comparator
                    .comparingInt((CraftingResolver.StackKey key) ->
                            preferences.rank(key.item()))
                    .thenComparing((CraftingResolver.StackKey k) -> k.tag() != null)
                    .thenComparing(k -> {
                        var rl = ForgeRegistries.ITEMS.getKey(k.item());
                        return rl != null ? rl.toString() : "";
                    })
                    .thenComparingLong(key -> currentInsertionOrder
                            ? stacksByKey.get(key).inventoryOrder : 0L));
        }
        profileEnd(Phase.SORT, start);
        return sortedKeys;
    }

    private boolean matches(Ingredient ingredient, CraftingResolver.StackKey key) {
        CachedStack cached = stacksByKey.get(key);
        return cached != null
                ? IngredientMatcher.test(ingredient, IngredientMatcher.hasCompleteItemList(ingredient)
                        ? cached.stack : cached.stack.copy())
                : IngredientMatcher.test(ingredient, key);
    }

    private long consumeSupplyLots(MaterialKey material, long needed, List<SupplySlice> slices,
                                   boolean producedOnly) {
        long remaining = needed;
        List<SupplyLot> matchingSupplies = suppliesByMaterial.get(material);
        if (matchingSupplies == null) return 0;
        for (SupplyLot supply : matchingSupplies) {
            if (remaining <= 0) break;
            if (supply.remaining <= 0) continue;
            if (producedOnly && !(supply.source instanceof MaterialSource.ProducerOutput)) continue;
            long take = Math.min(supply.remaining, remaining);
            if (!supplyUndoCheckpoints.isEmpty()) {
                supplyUndoStack.push(new SupplyUndoEntry(supply, supply.remaining));
            }
            supply.consume(take);
            slices.add(new SupplySlice(supply.source, supply.material, take));
            remaining -= take;
        }
        return needed - remaining;
    }

    private void addRemainder(CraftingResolver.StackKey key, long count) {
        try {
            CachedStack cached = stacksByKey.get(key);
            ItemStack source = cached != null ? cached.stack : key.toStack();
            ItemStack remainder = source.getCraftingRemainingItem();
            if (!remainder.isEmpty()) {
                addCount(CraftingResolver.StackKey.of(remainder, true), count);
            }
        } catch (Exception ignored) {
            // Defensive against broken remainder implementations.
        }
    }

    private void decrement(CraftingResolver.StackKey key, long amount) {
        if (!undoCheckpoints.isEmpty()) undoStack.push(new UndoEntry(key, counts.get(key)));
        long current = counts.getOrDefault(key, 0L);
        long newCount = current - amount;
        if (newCount <= 0) counts.remove(key);
        else counts.put(key, newCount);
    }

    // ── inverted index ──────────────────────────────────────────

    /** Populate the Item→CachedStack index from {@link #counts}. Called once per context. */
    private void buildInventoryIndex() {
        inventoryIndex.clear();
        stacksByKey.clear();
        for (var entry : counts.entrySet()) {
            indexStack(entry.getKey());
        }
    }

    // ── inner types ──────────────────────────────────────────────

    record SupplySlice(MaterialSource source, MaterialKey material, long quantity) {
        SupplySlice {
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(material, "material");
            if (quantity <= 0) throw new IllegalArgumentException("supply quantity must be positive");
        }
    }

    record SupplyConsumption(List<SupplySlice> slices, long requested, long supplied) {
        SupplyConsumption {
            slices = List.copyOf(slices);
            if (requested < 0 || supplied < 0 || supplied > requested) {
                throw new IllegalArgumentException("invalid supply consumption");
            }
        }

        boolean complete() {
            return supplied == requested;
        }
    }

    private static final class SupplyLot {
        final MaterialKey material;
        final MaterialSource source;
        long remaining;

        SupplyLot(MaterialKey material, MaterialSource source, long remaining) {
            this.material = Objects.requireNonNull(material, "material");
            this.source = Objects.requireNonNull(source, "source");
            if (remaining <= 0) throw new IllegalArgumentException("supply amount must be positive");
            this.remaining = remaining;
        }

        void consume(long amount) {
            if (amount <= 0 || amount > remaining) {
                throw new IllegalArgumentException("invalid supply consumption: " + amount);
            }
            remaining -= amount;
        }
    }

    private static final class SupplyUndoEntry {
        final SupplyLot supply;
        final long oldRemaining;

        SupplyUndoEntry(SupplyLot supply, long oldRemaining) {
            this.supply = supply;
            this.oldRemaining = oldRemaining;
        }
    }

    /** Pre-created ItemStack to avoid allocating 200K+ ItemStack instances
     *  during candidate scoring.  The ItemStack is created once at index
     *  build time and reused for every ingredient.test() call. */
    private static class CachedStack {
        final CraftingResolver.StackKey key;
        final ItemStack stack;
        final MaterialKey material;
        long inventoryOrder;

        CachedStack(CraftingResolver.StackKey key) {
            this.key = key;
            this.stack = new ItemStack(key.item());
            if (key.tag() != null) {
                try {
                    this.stack.setTag(TagParser.parseTag(key.tag()));
                } catch (Exception e) { /* defensive — invalid NBT falls back to tag-less stack */ }
            }
            this.material = MaterialKey.of(this.stack);
        }
    }

    private static final class UndoEntry {
        final CraftingResolver.StackKey key;
        @Nullable final Long oldValue;
        UndoEntry(CraftingResolver.StackKey key, Long oldValue) {
            this.key = key;
            this.oldValue = oldValue;
        }
    }
}
