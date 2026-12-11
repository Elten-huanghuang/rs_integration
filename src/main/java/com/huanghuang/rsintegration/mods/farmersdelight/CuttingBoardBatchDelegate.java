package com.huanghuang.rsintegration.mods.farmersdelight;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.ParallelBatchSizing;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import com.huanghuang.rsintegration.feature.resonance.bridge.ResonanceCraftingSource;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.reflection.probes.FarmersDelightReflection;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.items.ItemStackHandler;
import net.minecraftforge.items.wrapper.RecipeWrapper;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Recursive execution for Farmer's Delight cutting-board recipes.
 *
 * <p>Recipe execution runs against a temporary one-slot inventory while using
 * the bound board as the machine anchor. The two FD 1.20.1 releases expose
 * different {@code rollResults} signatures, so that call is probed dynamically.</p>
 */
public final class CuttingBoardBatchDelegate extends AbstractBatchDelegate {
    private static final int MAX_INSTANT_BATCH = 64;
    private static final String RECIPE_CLASS = "vectorwing.farmersdelight.common.crafting.CuttingBoardRecipe";

    private ServerPlayer player;
    private ServerLevel myLevel;
    private ResourceKey<Level> myDim;
    private BlockPos myPos;
    private Recipe<?> recipe;
    private int preparedExecutions = 1;
    private boolean craftDone;
    private final List<ItemStack> pendingResults = new ArrayList<>();
    private final List<ItemStack> reusableTools = new ArrayList<>();
    private boolean toolStockInitialized;
    @Nullable
    private ResonanceStorageView resonanceToolView;
    private int resonanceToolSlot = -1;
    @Nullable
    private CraftStorageEndpoint toolReturnEndpoint;
    @Nullable
    private String startFailureDetail;

    public record ToolPlanCheck(List<Component> warnings, boolean blocksExecution) {
        public ToolPlanCheck { warnings = List.copyOf(warnings); }
    }

    private record ToolSelection(ItemStack stack, boolean resonance) {}

    @Override
    public boolean validateAndInit(@NotNull ServerPlayer player, @NotNull ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, @NotNull BlockPos pos) {
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (level == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.dim_not_found"));
            return false;
        }
        Recipe<?> found = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (found == null || !RECIPE_CLASS.equals(found.getClass().getName())) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.generic.error.recipe_not_found", recipeId.toString()));
            return false;
        }
        this.player = player;
        this.myLevel = level;
        this.myDim = level.dimension();
        this.myPos = pos.immutable();
        this.recipe = found;
        this.preparedExecutions = 1;
        this.craftDone = false;
        this.startFailureDetail = null;
        this.pendingResults.clear();
        clearToolState();
        return true;
    }

    @Override
    public void prepareGraphBatch(int executions) { this.preparedExecutions = Math.max(1, executions); }

    @Override
    public int prepareFlatBatch(int remainingOperations) {
        int limit = supportsRepeatedRolls() ? Math.min(MAX_INSTANT_BATCH, selectedToolOperationCapacity()) : 1;
        this.preparedExecutions = Math.min(limit, Math.max(0, remainingOperations));
        return preparedExecutions;
    }

    @Override
    public int flatBatchOperationLimit(int configuredLimit) {
        return supportsRepeatedRolls()
                ? Math.max(Math.max(1, configuredLimit), MAX_INSTANT_BATCH)
                : Math.max(1, configuredLimit);
    }

    @Override
    public boolean expandsFlatBatchOperationLimit() { return supportsRepeatedRolls(); }

    @Override
    public int preferredParallelBatchSize(int totalOperations, int workerCount) {
        if (!supportsRepeatedRolls()) return 1;
        return ParallelBatchSizing.boundedEvenShare(
                totalOperations, workerCount, Math.min(MAX_INSTANT_BATCH, selectedToolOperationCapacity()));
    }

    @Override
    public boolean supportsReusableBatchAggregation() { return supportsRepeatedRolls(); }

    private boolean supportsRepeatedRolls() { return recipe != null && supportsRepeatedRolls(recipe.getClass()); }

    static boolean supportsRepeatedRolls(Class<?> recipeClass) {
        return recipeClass != null
                && Reflect.methodHandle(recipeClass, "rollResults", RandomSource.class, int.class, RecipeWrapper.class) != null;
    }

    @Override
    public MaterialPlan materialPlan() { return MaterialPlan.graphSlots(recipeSlots()); }

    List<IngredientSpec> recipeSlots() {
        if (recipe == null || !RECIPE_CLASS.equals(recipe.getClass().getName())) return null;
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        return handler == null ? null : handler.getIngredients(recipe);
    }

    @Override
    public void configureMaterialReservation(@NotNull ExtractionLedger ledger, @NotNull ServerPlayer player) {
        List<IngredientSpec> specs = recipeSlots();
        if (specs != null && specs.size() == 2) ledger.preferResonanceFor(specs.get(1).ingredient());
    }

    @Nullable
    @Override
    public Component materialReservationFailureMessage(@NotNull ServerPlayer player) {
        return selectTool(materialAccess(), player, recipe, storageEndpoint()) == null
                ? Component.translatable("rsi.farmersdelight.cutting_board.tool_missing") : null;
    }

    @Override
    public boolean startSingleOperation(@NotNull ServerPlayer player) {
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.size() != 2) return false;
        List<ItemStack> materials = new ArrayList<>();
        try (ExtractionLedger local = materialAccess().newLedger()) {
            if (storageEndpoint() == null) {
                setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
            }
            if (storageEndpoint() == null && !hasStorageAccess()) return false;
            local.setStorageEndpoint(storageEndpoint());
            configureMaterialReservation(local, player);
            for (IngredientSpec spec : specs) {
                ItemStack stack = MaterialAccess.ensureMaterialAvailable(
                        player, myDim, myPos, spec.ingredient(), spec.count(), local);
                if (stack.isEmpty()) return false;
                materials.add(stack.copyWithCount(spec.count()));
            }
            if (!local.commitToEndpoint(storageEndpoint(), player)) return false;
            usingSharedLedger = false;
            if (!startPreparedOperation(player, materials, local)) {
                for (ItemStack stack : materials) {
                    if (!stack.isEmpty()) insertIntoStorage(player, stack, false);
                }
                return false;
            }
            return true;
        }
    }

    @Override
    public boolean startPreparedOperation(@NotNull ServerPlayer player, @NotNull List<ItemStack> materials,
                                         @NotNull ExtractionLedger sharedLedger) {
        this.startFailureDetail = null;
        if (recipe == null) return rejectStart("cutting board: recipe not resolved before start", materials);
        if (materials.size() != 2) {
            return rejectStart("cutting board: expected 2 reserved materials, got " + materials.size(), materials);
        }
        this.player = player;
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        if (sharedLedger.storageEndpoint() != null) setStorageEndpoint(sharedLedger.storageEndpoint());
        pendingResults.clear();
        if (!toolStockInitialized) {
            resonanceToolView = null;
            resonanceToolSlot = -1;
            toolReturnEndpoint = sharedLedger.storageEndpoint();
        }
        craftDone = false;

        BlockEntity board = myLevel.getBlockEntity(myPos);
        if (!isBoard(board)) {
            return rejectStart("cutting board: block entity at " + myPos
                    + " is not a FarmersDelight cutting board ("
                    + (board == null ? "no block entity" : board.getClass().getName()) + ")", materials);
        }
        if (!isBoardEmpty(board)) {
            RsiCore.LOGGER.info(
                    "[RSI-CuttingBoard] Board at {} already holds an item; staged execution ignores it (recipe={})",
                    myPos, recipe.getId());
        }

        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.size() != 2) {
            return rejectStart("cutting board: recipe does not expose an input and a tool slot", materials);
        }
        ItemStack inputMat = materials.get(0);
        ItemStack toolMat = materials.get(1);
        int executions = Math.max(1, preparedExecutions);
        if (inputMat == null || inputMat.isEmpty() || toolMat == null || toolMat.isEmpty()
                || inputMat.getCount() != executions || toolMat.getCount() <= 0) {
            return rejectStart("cutting board: reserved materials do not match the planned batch (planned="
                    + preparedExecutions + ", input=" + (inputMat == null ? 0 : inputMat.getCount())
                    + ", tool=" + (toolMat == null ? 0 : toolMat.getCount()) + ")", materials);
        }
        if (!specs.get(0).ingredient().test(inputMat)) {
            return rejectStart("cutting board: reserved input " + inputMat.getItem()
                    + " does not satisfy the recipe input", materials);
        }
        if (!specs.get(1).ingredient().test(toolMat)) {
            return rejectStart("cutting board: reserved tool " + toolMat.getItem()
                    + " does not satisfy the recipe tool", materials);
        }

        List<ItemStack> toolStock = new ArrayList<>();
        if (toolStockInitialized) {
            reusableTools.stream().filter(stack -> !stack.isEmpty()).map(ItemStack::copy).forEach(toolStock::add);
        } else if (!toolMat.isEmpty()) {
            toolStock.add(toolMat.copy());
        }
        if (toolStock.isEmpty()) {
            return rejectStart("cutting board: no usable tool units were reserved", materials);
        }
        ItemStack toolTemplate = toolStock.get(0).copyWithCount(1);
        if (!specs.get(1).ingredient().test(toolTemplate)) {
            return rejectStart("cutting board: carried tool does not satisfy the recipe tool", materials);
        }
        if (!toolStockInitialized) bindResonanceTarget(sharedLedger, specs.get(1).ingredient(), List.of(toolTemplate));

        long availableUses = toolStock.stream().mapToLong(stack ->
                (long) CuttingBoardToolSemantics.remainingDurability(stack) * stack.getCount()).sum();
        if (availableUses < executions) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.farmersdelight.cutting_board.tool_durability_insufficient",
                    toolTemplate.getHoverName(), availableUses, executions));
            return rejectStart("cutting board: tool durability " + availableUses
                    + " is below the " + executions + " planned operation(s)", materials);
        }

        try {
            Method rollMethod = findRollResultsMethod(recipe.getClass());
            List<ItemStack> stagedResults = new ArrayList<>();
            ItemStackHandler inputInventory = new ItemStackHandler(1);
            Component toolName = toolTemplate.getHoverName().copy();
            boolean toolBroke = false;
            ItemStack tool = takeNextTool(toolStock);
            for (int operation = 0; operation < executions; operation++) {
                if (tool.isEmpty()) {
                    tool = takeNextTool(toolStock);
                    if (tool.isEmpty()) {
                        return rejectStart("cutting board: tool was used up after " + operation
                                + " of " + executions + " operation(s)", materials);
                    }
                }
                inputInventory.setStackInSlot(0, inputMat.copyWithCount(1));
                int fortune = EnchantmentHelper.getItemEnchantmentLevel(Enchantments.BLOCK_FORTUNE, tool);
                stagedResults.addAll(rollResults(recipe, rollMethod, myLevel.getRandom(), fortune, inputInventory));
                CuttingBoardToolSemantics.damageOnce(tool, myLevel.getRandom(), player);
                toolBroke |= tool.isEmpty();
            }
            reusableTools.clear();
            if (!tool.isEmpty()) reusableTools.add(tool.copy());
            toolStock.stream().filter(stack -> !stack.isEmpty()).map(ItemStack::copy).forEach(reusableTools::add);
            toolStockInitialized = true;
            pendingResults.addAll(stagedResults);
            craftDone = true;
            if (toolBroke) {
                CraftChatNotifier.sendWarn(player, Component.translatable(
                        "rsi.farmersdelight.cutting_board.tool_broke", toolName));
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException exception) {
            RsiCore.LOGGER.error("[RSI-CuttingBoard] Failed to execute {}", recipe.getId(), exception);
            return rejectStart("cutting board: rollResults failed ("
                    + exception.getClass().getSimpleName() + ")", materials);
        }
    }

    @Nullable
    @Override
    public String lastStartFailureDetail() { return startFailureDetail; }

    private boolean rejectStart(@NotNull String detail, @NotNull List<ItemStack> materials) {
        this.startFailureDetail = detail;
        RsiCore.LOGGER.warn(
                "[RSI-CuttingBoard] start rejected at {} recipe={} planned={} materials={} detail={}",
                myPos, recipe == null ? "unknown" : recipe.getId(), preparedExecutions,
                describeMaterials(materials), detail);
        return false;
    }

    private static String describeMaterials(@NotNull List<ItemStack> materials) {
        StringBuilder text = new StringBuilder("[");
        for (int i = 0; i < materials.size(); i++) {
            if (i > 0) text.append(", ");
            ItemStack stack = materials.get(i);
            if (stack == null || stack.isEmpty()) text.append("empty");
            else text.append(stack.getCount()).append('x').append(stack.getItem());
        }
        return text.append(']').toString();
    }

    @Override
    protected boolean isMachineCraftFinished(@NotNull ServerLevel level, @NotNull BlockEntity be) { return craftDone; }

    @Override
    public OperationOutputSource outputSource() {
        return player -> OperationOutputSource.Handoff.physical(takeResults(player), outputContract());
    }

    private List<ItemStack> takeResults(@NotNull ServerPlayer player) {
        List<ItemStack> results = new ArrayList<>(pendingResults);
        pendingResults.clear();
        if (hasPlannedDurabilityReturn() && craftDone) {
            results.addAll(reusableTools);
            reusableTools.clear();
            toolStockInitialized = false;
        }
        return List.copyOf(results);
    }

    @Override
    public void releaseReusableMaterials(@NotNull ServerPlayer player) {
        boolean resonanceAvailable = resonanceToolView != null && resonanceToolSlot >= 0;
        for (ItemStack stored : List.copyOf(reusableTools)) {
            ItemStack leftover = stored.copy();
            if (resonanceAvailable) {
                leftover = resonanceToolView.insertView(resonanceToolSlot, leftover, leftover.getCount(), false);
                resonanceToolView.markDirty(player);
                resonanceAvailable = false;
            }
            CraftStorageEndpoint endpoint = toolReturnEndpoint;
            if (!leftover.isEmpty() && endpoint != null) {
                leftover = CraftStorageEndpoint.insertInternal(endpoint, player, leftover, false)
                        .remainder().orElse(ItemStack.EMPTY);
            }
            if (!leftover.isEmpty()) PlayerUtils.safeGiveToStorage(player, leftover, endpoint);
        }
        clearToolState();
    }

    @Override
    public boolean transferReusableMaterialsTo(@NotNull IBatchDelegate successor) {
        if (!toolStockInitialized) return true;
        if (!(successor instanceof CuttingBoardBatchDelegate next)
                || myLevel != next.myLevel || !myPos.equals(next.myPos)
                || next.toolStockInitialized || !next.reusableTools.isEmpty()) return false;
        next.reusableTools.addAll(reusableTools);
        next.toolStockInitialized = true;
        next.resonanceToolView = resonanceToolView;
        next.resonanceToolSlot = resonanceToolSlot;
        next.toolReturnEndpoint = toolReturnEndpoint;
        clearToolState();
        return true;
    }

    @Override
    public boolean supportsMixedReusableStock(int inputSlot) { return inputSlot == 1; }

    @Override
    public boolean acceptReusableStock(int inputSlot, List<ItemStack> stock, ExtractionLedger ledger) {
        if (inputSlot != 1 || toolStockInitialized || !reusableTools.isEmpty()) return false;
        for (ItemStack tool : stock) reusableTools.add(tool.copy());
        toolStockInitialized = true;
        toolReturnEndpoint = ledger.storageEndpoint();
        List<IngredientSpec> specs = recipeSlots();
        if (specs != null && specs.size() > inputSlot) {
            bindResonanceTarget(ledger, specs.get(inputSlot).ingredient(), stock);
        }
        return true;
    }

    private void bindResonanceTarget(ExtractionLedger ledger, Ingredient ingredient, List<ItemStack> candidates) {
        for (ItemStack tool : candidates) {
            var target = ledger.resonanceReturnTarget(tool, ingredient);
            if (target != null) {
                resonanceToolView = target.view();
                resonanceToolSlot = target.slot();
                return;
            }
        }
    }

    private void clearToolState() {
        reusableTools.clear();
        toolStockInitialized = false;
        resonanceToolView = null;
        resonanceToolSlot = -1;
        toolReturnEndpoint = null;
    }

    @Override
    public boolean canCollectResultWithoutWorldCapture() { return true; }

    @Override
    protected boolean isFailureRefundSafe() { return true; }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        pendingResults.clear();
        clearToolState();
        craftDone = false;
        resetState();
    }

    @Override
    public void cleanup(@Nullable ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        pendingResults.clear();
        craftDone = false;
        resetState();
    }

    @Override
    public BlockPos getMachinePos() { return myPos; }

    public static ToolPlanCheck getPlanCheck(ServerPlayer player, Recipe<?> recipe,
                                             @Nullable CraftStorageEndpoint endpoint) {
        return getPlanCheck(player, recipe, endpoint, List.of());
    }

    public static ToolPlanCheck getPlanCheck(ServerPlayer player, Recipe<?> recipe,
                                             @Nullable CraftStorageEndpoint endpoint,
                                             List<PlanStep> plannedSteps) {
        ToolSelection selection = selectTool(MaterialAccess.EXTERNAL, player, recipe, endpoint);
        if (selection == null) {
            return missingToolCheck(FarmersDelightRecipeHandler.getCuttingBoardToolIngredient(recipe), plannedSteps);
        }
        ItemStack tool = selection.stack();
        Component source = Component.translatable(selection.resonance()
                ? "rsi.farmersdelight.cutting_board.source_resonance"
                : "rsi.farmersdelight.cutting_board.source_storage");
        Component durability = tool.isDamageableItem()
                ? Component.literal(CuttingBoardToolSemantics.remainingDurability(tool) + "/" + tool.getMaxDamage())
                : Component.translatable("rsi.farmersdelight.cutting_board.unbreakable");
        int unbreaking = EnchantmentHelper.getItemEnchantmentLevel(Enchantments.UNBREAKING, tool);
        return new ToolPlanCheck(List.of(
                Component.translatable("rsi.farmersdelight.cutting_board.tool_selected",
                        tool.getHoverName(), source, durability, unbreaking),
                Component.translatable("rsi.farmersdelight.cutting_board.tool_warning")), false);
    }

    static ToolPlanCheck missingToolCheck(@Nullable Ingredient toolIngredient, List<PlanStep> plannedSteps) {
        ItemStack plannedTool = plannedTool(toolIngredient, plannedSteps);
        if (plannedTool != null) {
            return new ToolPlanCheck(List.of(Component.translatable(
                    "rsi.farmersdelight.cutting_board.tool_planned", plannedTool.getHoverName())), false);
        }
        return new ToolPlanCheck(List.of(Component.translatable("rsi.farmersdelight.cutting_board.tool_missing")), true);
    }

    @Nullable
    private static ItemStack plannedTool(@Nullable Ingredient toolIngredient, List<PlanStep> plannedSteps) {
        if (toolIngredient == null || toolIngredient.isEmpty() || plannedSteps == null) return null;
        for (PlanStep step : plannedSteps) {
            if (step != null && !step.output().isEmpty()
                    && IngredientMatcher.test(toolIngredient, step.output())
                    && CuttingBoardToolSemantics.remainingDurability(step.output()) > 0) {
                return step.output().copyWithCount(1);
            }
        }
        return null;
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                   @Nullable ResourceLocation dim, @Nullable BlockPos pos,
                                                   @Nullable CraftStorageEndpoint endpoint) {
        return getPlanCheck(player, recipe, endpoint).warnings();
    }

    @Nullable
    private static ToolSelection selectTool(MaterialAccess access, ServerPlayer player, Recipe<?> recipe,
                                            @Nullable CraftStorageEndpoint endpoint) {
        var toolIngredient = FarmersDelightRecipeHandler.getCuttingBoardToolIngredient(recipe);
        if (toolIngredient == null || endpoint == null) return null;
        for (ResonanceStorageView view : ResonanceCraftingSource.viewsFor(endpoint, player)) {
            for (ResonanceStorageView.StoredStack stored : view.storedStacks()) {
                ItemStack stack = stored.stack();
                if (!stack.isEmpty() && IngredientMatcher.test(toolIngredient, stack)
                        && CuttingBoardToolSemantics.remainingDurability(stack) > 0) {
                    return new ToolSelection(stack.copyWithCount(1), true);
                }
            }
        }
        var snapshot = access.snapshot(player, endpoint).snapshot().orElse(null);
        if (snapshot == null) return null;
        for (var stored : snapshot.match(toolIngredient).items()) {
            ItemStack stack = stored.stack();
            if (!stack.isEmpty() && CuttingBoardToolSemantics.remainingDurability(stack) > 0) {
                return new ToolSelection(stack.copyWithCount(1), false);
            }
        }
        return null;
    }

    private int selectedToolOperationCapacity() {
        if (toolStockInitialized) {
            return Math.max(1, Math.min(MAX_INSTANT_BATCH, reusableTools.stream()
                    .mapToInt(CuttingBoardToolSemantics::remainingDurability).max().orElse(0)));
        }
        if (player == null || recipe == null) return 1;
        ToolSelection selection = selectTool(materialAccess(), player, recipe, storageEndpoint());
        if (selection == null) return 1;
        return Math.max(1, Math.min(MAX_INSTANT_BATCH, CuttingBoardToolSemantics.remainingDurability(selection.stack())));
    }

    private static ItemStack takeNextTool(List<ItemStack> stock) {
        for (ItemStack stack : stock) {
            if (!stack.isEmpty()) return stack.split(1);
        }
        return ItemStack.EMPTY;
    }

    private static boolean isBoard(BlockEntity be) {
        return be != null && FarmersDelightReflection.cuttingBoardBEClass != null
                && FarmersDelightReflection.cuttingBoardBEClass.isInstance(be);
    }

    private static boolean isBoardEmpty(BlockEntity be) {
        return Boolean.TRUE.equals(Reflect.call(Reflect.methodHandle(be.getClass(), "isEmpty"), be));
    }

    private static Method findRollResultsMethod(Class<?> recipeClass) throws NoSuchMethodException {
        Method m = Reflect.findMethod(recipeClass, "rollResults",
                new Class<?>[]{RandomSource.class, int.class, RecipeWrapper.class});
        if (m == null) m = Reflect.findMethod(recipeClass, "rollResults", new Class<?>[]{RandomSource.class, int.class});
        if (m == null) throw new NoSuchMethodException(recipeClass.getName() + ".rollResults");
        return m;
    }

    private static List<ItemStack> rollResults(Recipe<?> recipe, Method method, RandomSource random, int fortune,
                                               ItemStackHandler inventory) throws ReflectiveOperationException {
        Object value = method.getParameterCount() == 3
                ? method.invoke(recipe, random, fortune, new RecipeWrapper(inventory))
                : method.invoke(recipe, random, fortune);
        if (!(value instanceof List<?> list)) return List.of();
        List<ItemStack> result = new ArrayList<>();
        for (Object entry : list) if (entry instanceof ItemStack stack && !stack.isEmpty()) result.add(stack.copy());
        return result;
    }
}
