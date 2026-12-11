package com.huanghuang.rsintegration.mods.malum;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.batch.ParallelBatchSizing;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.service.NativeItemOutput;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.reflection.probes.MalumReflection;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.IItemHandlerModifiable;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Batch delegate for Malum Spirit Crucible (SpiritFocusingRecipe).
 * Inventory layout: inventory (1 catalyst), spiritInventory (4 spirits).
 * 只从原生精魂坩埚的产出点收货。
 */
public final class MalumSpiritCrucibleBatchDelegate extends AbstractBatchDelegate {
    static final String CATALYST_ENTRY_ID = "malum:catalyst";
    static String spiritEntryId(int index) { return "malum:spirit:" + index; }

    private ServerPlayer player;
    private ServerLevel myLevel;
    private BlockPos myPos;
    private Object crucibleBE;
    private IItemHandler invCatalyst;
    private IItemHandler invSpirits;
    private Recipe<?> recipe;
    private ItemStack expectedOutput;
    private boolean craftStarted;
    private TaskOutputReception.Writer production;
    private NativeItemOutput outputMachine;
    private NativeItemOutput.Receiver outputReceiver;
    private long primaryReceived;
    private final List<InstalledInput> installedInputs = new ArrayList<>();
    private final List<ItemStack> uninstalledInputs = new ArrayList<>();
    private int bufferedOperations = 1;
    private ItemStack catalystStock = ItemStack.EMPTY;
    private final List<ItemStack> additionalCatalystStock = new ArrayList<>();
    private boolean catalystStockInitialized;
    @Nullable private CraftStorageEndpoint catalystReturnEndpoint;

    // ── Preparation ───────────────────────────────────────────────

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!MalumReflection.isAvailable()) return fail(player, "rsi.malum_crucible.error.mod_missing");
        this.player = player;
        this.myPos = pos;

        ServerLevel level = resolveLevel(player, dim);
        if (level == null) return fail(player, "rsi.generic.error.dim_not_found");
        this.myLevel = level;
        this.machineDim = level.dimension().location();
        this.machineServer = player.server;
        if (pos == null) return fail(player, "rsi.generic.error.machine_not_found");

        // Spirit Crucible is a multi-block; scan a 2-block radius if a component block was bound.
        BlockEntity be = level.getBlockEntity(pos);
        if (!isCrucibleBE(be)) {
            BlockPos corePos = findCrucibleCore(level, pos);
            if (corePos != null) { this.myPos = corePos; be = level.getBlockEntity(corePos); }
        }
        if (!isCrucibleBE(be) || !(be instanceof NativeItemOutput)) {
            return fail(player, "rsi.malum_crucible.error.not_crucible");
        }
        this.crucibleBE = be;

        this.recipe = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (recipe == null) return fail(player, "rsi.generic.error.recipe_not_found", recipeId.toString());

        // Pre-compute the authoritative output from the concrete `output` field first.
        this.expectedOutput = findRecipeOutput(recipe);
        if (expectedOutput.isEmpty()) expectedOutput = ModRecipeHandlers.tryGetResultItem(recipe, level.registryAccess());

        this.invCatalyst = readHandler(be, "inventory");
        this.invSpirits = readHandler(be, "spiritInventory");
        if (invCatalyst == null || invSpirits == null) return fail(player, "rsi.malum_crucible.error.inventory_error");

        // Preserve any already-selected endpoint (e.g. BD) across resetState() until releaseReusableMaterials runs.
        resolveEndpointIfMissing(player, level, pos);
        this.catalystReturnEndpoint = storageEndpoint();

        if (readField(be, "recipe") != null) {
            CraftChatNotifier.sendWarn(player, "rsi.malum_crucible.warn.already_crafting");
            return false;
        }

        boolean hadStray = false;
        ItemStack existing = invCatalyst.getStackInSlot(0);
        if (!existing.isEmpty()) {
            IngredientSpec cat = readCatalystSpec(recipe);
            if (cat == null || !cat.ingredient().test(existing) || !hasReusableCatalystInput()) {
                returnCrucibleItem(existing);
                setSlot(invCatalyst, 0, ItemStack.EMPTY);
                hadStray = true;
            }
        }
        for (int i = 0; i < invSpirits.getSlots(); i++) {
            ItemStack spirit = invSpirits.getStackInSlot(i);
            if (!spirit.isEmpty()) {
                returnCrucibleItem(spirit);
                setSlot(invSpirits, i, ItemStack.EMPTY);
                hadStray = true;
            }
        }
        if (hadStray) {
            be.setChanged();
            RsiCore.LOGGER.debug("[RSI-Crucible] Recovered stray items from crucible at {}", pos);
        }
        this.craftStarted = false;
        return true;
    }

    // ── Execution Entry Points ────────────────────────────────────

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        resolveEndpointIfMissing(player, myLevel, myPos);
        return tryStartWithExtraction(player, null);
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player, ExtractionLedger sharedLedger) {
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        return tryStartWithExtraction(player, sharedLedger);
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                          ExtractionLedger sharedLedger) {
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        if (sharedLedger != null) setStorageEndpoint(sharedLedger.storageEndpoint());
        uninstalledInputs.addAll(materials.stream().map(ItemStack::copy).toList());

        BlockEntity be = validateCrucibleReady(player, false, true);
        if (be == null) return false;

        // Material lists remain [catalyst, spirit1, ...], while physical placement is spirits first, catalyst last.
        int matIdx = materials.isEmpty() ? 0 : 1;
        ItemStack catalystToPlace = ItemStack.EMPTY;
        if (!materials.isEmpty()) {
            if (!catalystStockInitialized) {
                catalystStock = materials.get(0).copy();
                catalystStockInitialized = true;
            }
            ItemStack existing = invCatalyst.getStackInSlot(0);
            if (!existing.isEmpty() && !keepsCatalystInSlot(recipeSlots(), existing)) {
                returnCrucibleItem(existing.copy());
                setSlot(invCatalyst, 0, ItemStack.EMPTY);
                existing = ItemStack.EMPTY;
            }
            if (existing.isEmpty()) {
                catalystToPlace = takeCatalystFromStock();
                if (catalystToPlace.isEmpty()) return false;
            }
        }

        List<ItemStack> spiritStacks = new ArrayList<>();
        while (matIdx < materials.size() && spiritStacks.size() < invSpirits.getSlots()) {
            spiritStacks.add(materials.get(matIdx++).copy());
        }
        if (!materials.isEmpty()) uninstalledInputs.remove(0);
        installInputs(spiritStacks, catalystToPlace);
        for (InstalledInput input : installedInputs) {
            if (input.handler() == invSpirits) uninstalledInputs.set(input.slot(), ItemStack.EMPTY);
        }
        if (!finishStart(be, player, null)) return false;
        RsiCore.LOGGER.debug("[RSI-Crucible] Craft started with materials for {} at {}", recipe.getId(), myPos);
        return true;
    }

    // ── Input-Buffer & MaterialPlan Contracts ─────────────────────

    @Override public int prepareFlatBatch(int remainingOperations) {
        return supportsInputBuffer() ? inputBufferPlan(remainingOperations).operations()
                : Math.max(0, Math.min(1, remainingOperations));
    }
    @Override public void prepareGraphBatch(int executions) { bufferedOperations = Math.max(1, executions); }
    @Override public int preferredParallelBatchSize(int totalOperations, int workerCount) {
        int cap = supportsInputBuffer() ? inputBufferPlan(Math.max(1, totalOperations)).operations() : 1;
        return ParallelBatchSizing.boundedEvenShare(totalOperations, workerCount, Math.max(1, cap));
    }
    @Override public boolean supportsReusableBatchAggregation() { return supportsInputBuffer() && hasReusableCatalystInput(); }
    @Override public int flatBatchOperationLimit(int configuredLimit) {
        return supportsInputBuffer()
                ? Math.max(Math.max(1, configuredLimit), malumCrucibleInputBufferLimit())
                : Math.max(1, configuredLimit);
    }
    @Override public boolean expandsFlatBatchOperationLimit() { return supportsInputBuffer(); }
    @Override public InputBufferPlan inputBufferPlan(int requestedOperations) { return inputBufferContract().plan(requestedOperations); }
    @Override public MaterialPlan materialPlan() { return materialPlanForSpecs(recipeSlots()); }

    @Override
    public boolean supportsInputBuffer() {
        if (!malumCrucibleInputBufferEnabled() || recipe == null || invCatalyst == null
                || invSpirits == null || expectedOutput == null || expectedOutput.isEmpty()) return false;
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.size() < 2
                || specs.get(0).role() != DemandRole.CATALYST
                || specs.size() - 1 > invSpirits.getSlots()) return false;
        for (int i = 1; i < specs.size(); i++) {
            if (specs.get(i).isEmpty() || ingredientPrototype(specs.get(i)).isEmpty()) return false;
        }
        return true;
    }

    @Override
    public InputBufferContract inputBufferContract() {
        if (!supportsInputBuffer()) return InputBufferContract.none();
        List<IngredientSpec> specs = recipeSlots();
        ItemStack catalyst = ingredientPrototype(specs.get(0));
        if (catalyst.isEmpty()) return InputBufferContract.none();
        List<InputBufferContract.InputSlot> inputs = new ArrayList<>(specs.size());
        inputs.add(new InputBufferContract.InputSlot(CATALYST_ENTRY_ID, 0, catalyst, specs.get(0).count(),
                Math.max(1, specs.get(0).count()), specs.get(0).consumption()));
        for (int i = 1; i < specs.size(); i++) {
            ItemStack spirit = ingredientPrototype(specs.get(i));
            inputs.add(new InputBufferContract.InputSlot(spiritEntryId(i - 1), i, spirit, specs.get(i).count(),
                    spiritCapacity(i - 1, spirit), specs.get(i).consumption()));
        }
        return new InputBufferContract(malumCrucibleInputBufferLimit(), inputs,
                List.of(primaryPort(expectedOutput, expectedOutput.getCount())));
    }

    @Override
    public boolean startBufferedOperation(@NotNull ServerPlayer player, @NotNull InputBufferPlan plan,
                                          @NotNull ExtractionLedger sharedLedger) {
        if (!supportsInputBuffer() || plan == null || !plan.enabled()) return false;
        List<IngredientSpec> specs = recipeSlots();
        if (plan.operations() <= 0 || plan.inputs().size() != specs.size()) return false;
        InputBufferPlan.InputSlot catalyst = inputById(plan, CATALYST_ENTRY_ID);
        if (catalyst == null || !catalyst.consumption().reusableWithinWorkerBatch()
                || catalyst.stack().getCount() != specs.get(0).count()) return false;
        List<ItemStack> spirits = new ArrayList<>(specs.size() - 1);
        for (int i = 1; i < specs.size(); i++) {
            InputBufferPlan.InputSlot input = inputById(plan, spiritEntryId(i - 1));
            int expected = Math.multiplyExact(specs.get(i).count(), plan.operations());
            if (input == null || input.consumption().reusableWithinWorkerBatch()
                    || input.perOperation() != specs.get(i).count()
                    || input.stack().getCount() != expected) return false;
            spirits.add(input.stack().copy());
        }
        InputBufferPlan expectedPlan = inputBufferPlan(plan.operations());
        if (!expectedPlan.enabled() || expectedPlan.operations() != plan.operations()) return false;

        BlockEntity be = validateCrucibleReady(player, false, false);
        if (be == null) return false;
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        this.bufferedOperations = plan.operations();
        this.craftStarted = false;

        ItemStack catalystToPlace = invCatalyst.getStackInSlot(0).isEmpty() ? catalyst.stack().copy() : ItemStack.EMPTY;
        installInputs(spirits, catalystToPlace);
        return finishStart(be, player, null);
    }

    @Override
    public OutputContract outputContract() {
        ItemStack expected = getExpectedOutput();
        return expected == null || expected.isEmpty() ? OutputContract.none()
                : new OutputContract(List.of(primaryPort(new ItemStack(expected.getItem()), expected.getCount())));
    }

    @Override
    public ExpectedProduction getExpectedProduction() {
        ItemStack expected = getExpectedOutput();
        if (expected == null || expected.isEmpty() || bufferedOperations <= 0) return null;
        long count = (long) expected.getCount() * bufferedOperations;
        return count > Integer.MAX_VALUE ? null : new ExpectedProduction(expected, (int) count);
    }

    static MaterialPlan materialPlanForSpecs(@Nullable List<IngredientSpec> specs) {
        if (specs == null || specs.isEmpty()) return MaterialPlan.none();
        List<MaterialPlan.Entry> entries = new ArrayList<>(specs.size());
        for (int i = 0; i < specs.size(); i++) {
            IngredientSpec spec = specs.get(i);
            if (spec == null || spec.isEmpty()) continue;
            entries.add(new MaterialPlan.Entry(i == 0 ? CATALYST_ENTRY_ID : spiritEntryId(i - 1),
                    spec, MaterialPlan.Allocation.GRAPH, i));
        }
        return new MaterialPlan(entries);
    }

    List<IngredientSpec> recipeSlots() {
        if (recipe == null) return null;
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        if (handler != null) {
            List<IngredientSpec> specs = handler.getIngredients(recipe);
            if (specs != null && !specs.isEmpty()) return specs;
        }
        List<IngredientSpec> result = new ArrayList<>();
        IngredientSpec cat = readCatalystSpec(recipe);
        if (cat != null) result.add(cat);
        if (readField(recipe, "spirits") instanceof List<?> spirits) {
            for (Object swc : spirits) {
                int count = readIntField(swc, "count", 1);
                if (call0(swc, "getItem") instanceof Item it && count > 0) {
                    result.add(new IngredientSpec(Ingredient.of(it), count));
                }
            }
        }
        return result.isEmpty() ? null : result;
    }

    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                BatchConcurrencyCapabilities.OutputOwnership.DELEGATE_RESULT,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.LOCAL_WORLD_ITEMS,
                BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
                List.of());
    }

    // ── Extraction & Activation ───────────────────────────────────

    private boolean tryStartWithExtraction(ServerPlayer player, @Nullable ExtractionLedger sharedLedger) {
        BlockEntity be = validateCrucibleReady(player, true, true);
        if (be == null) return false;

        boolean shared = usingSharedLedger && sharedLedger != null;
        ExtractionLedger localLedger = shared ? sharedLedger : materialAccess().newLedger();
        this.ledger = shared ? null : localLedger;
        this.usingSharedLedger = shared;
        try {
            // Reserve catalyst now, but place it only after every spirit so Malum does not lock in a wrong recipe.
            ItemStack catalystToPlace = ItemStack.EMPTY;
            if (invCatalyst.getStackInSlot(0).isEmpty()) {
                IngredientSpec cat = readCatalystSpec(recipe);
                if (cat != null) catalystToPlace = extractFromRS(player, cat.ingredient(), cat.count(), localLedger);
            }
            if (invCatalyst.getStackInSlot(0).isEmpty() && catalystToPlace.isEmpty()) {
                return fail(player, "rsi.malum_crucible.error.no_catalyst");
            }
            List<ItemStack> spiritStacks = reserveSpiritStacks(player, localLedger);
            if (spiritStacks == null) {
                clearUncommittedPlacements();
                return fail(player, "rsi.generic.error.missing_materials", recipe.getId().toString());
            }
            installInputs(spiritStacks, catalystToPlace);
            if (!finishStart(be, player, shared ? null : localLedger)) return false;
            RsiCore.LOGGER.debug("[RSI-Crucible] Craft started for {} at {}", recipe.getId(), myPos);
            return true;
        } finally {
            if (!shared) localLedger.close();
        }
    }

    @Nullable
    private BlockEntity validateCrucibleReady(ServerPlayer player, boolean notify, boolean refreshHandlers) {
        if (myLevel == null || crucibleBE == null || recipe == null) return null;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be != crucibleBE || !canReceiveOutput(be) || hasUnownedSpirits()) {
            if (notify) CraftChatNotifier.sendError(player, "rsi.malum_crucible.error.not_crucible");
            return null;
        }
        if (refreshHandlers) {
            this.crucibleBE = be;
            this.invCatalyst = readHandler(be, "inventory");
            this.invSpirits = readHandler(be, "spiritInventory");
            if (invCatalyst == null || invSpirits == null) {
                if (notify) CraftChatNotifier.sendError(player, "rsi.malum_crucible.error.inventory_error");
                return null;
            }
        }
        if (readField(be, "recipe") != null) {
            if (notify) CraftChatNotifier.sendWarn(player, "rsi.malum_crucible.warn.already_crafting");
            return null;
        }
        return be;
    }

    private boolean finishStart(BlockEntity be, ServerPlayer player, @Nullable ExtractionLedger localToCommit) {
        if (!activateExpectedRecipe(be, player)) { clearUncommittedPlacements(); return false; }
        if (localToCommit != null && !localToCommit.commitToEndpoint(storageEndpoint(), player)) {
            clearUncommittedPlacements();
            return fail(player, "rsi.async.error.commit_failed");
        }
        be.setChanged();
        armOutput((NativeItemOutput) be);
        this.craftStarted = true;
        return true;
    }

    @Nullable
    private List<ItemStack> reserveSpiritStacks(ServerPlayer player, ExtractionLedger ledger) {
        if (!(readField(recipe, "spirits") instanceof List<?> spirits) || spirits.isEmpty()) return List.of();
        if (spirits.size() > invSpirits.getSlots()) return null;
        List<ItemStack> reserved = new ArrayList<>(spirits.size());
        for (Object swc : spirits) {
            int count = readIntField(swc, "count", 1);
            if (!(call0(swc, "getItem") instanceof Item item) || count <= 0) return null;
            ItemStack extracted = extractFromRS(player, Ingredient.of(item), count, ledger);
            if (extracted.isEmpty() || extracted.getCount() < count) return null;
            reserved.add(extracted);
        }
        return reserved;
    }

    private boolean activateExpectedRecipe(BlockEntity be, ServerPlayer player) {
        if (refreshRecipeSelection(be, recipe)) {
            refreshAccelerators(be, myLevel, myPos);
            return true;
        }
        RsiCore.LOGGER.warn("[RSI-Crucible] Core rejected recipe {} after material placement at {}",
                recipe.getId(), myPos);
        Object active = unwrapOptional(readField(be, "recipe"));
        String desc = active instanceof Recipe<?> r ? r.getId().toString()
                : active == null ? "<none>" : active.getClass().getName();
        RsiCore.LOGGER.warn("[RSI-Crucible] Rejected state: activeRecipe={} catalyst={} spirits={}",
                desc, describeHandler(invCatalyst), describeHandler(invSpirits));
        return fail(player, "rsi.malum_crucible.error.recipe_rejected", recipe.getId().toString());
    }

    /** Malum resolves the active focusing recipe only when core.init() runs. */
    static boolean refreshRecipeSelection(Object crucible, Recipe<?> expected) {
        if (crucible == null || expected == null) return false;
        MethodHandle init = Reflect.methodHandle(crucible.getClass(), "init");
        MethodHandle recipeGet = Reflect.getterHandle(crucible.getClass(), "recipe");
        if (init == null || recipeGet == null) return false;
        try { init.invoke(crucible); } catch (Throwable t) { return false; }
        if (sameRecipe(unwrapOptional(Reflect.read(recipeGet, crucible)), expected)) return true;

        // Override ambiguous low-cost shadowing only after Malum's own predicates confirm the placed inputs.
        if (!matchesPlacedInputs(crucible, expected)) return false;
        Object selected = Optional.class.isAssignableFrom(recipeGet.type().returnType())
                ? Optional.of(expected) : expected;
        Reflect.write(Reflect.setterHandle(crucible.getClass(), "recipe"), crucible, selected);
        return sameRecipe(unwrapOptional(Reflect.read(recipeGet, crucible)), expected);
    }

    private static boolean matchesPlacedInputs(Object crucible, Recipe<?> expected) {
        IItemHandler catalyst = readHandler(crucible, "inventory");
        IItemHandler spirits = readHandler(crucible, "spiritInventory");
        if (catalyst == null || spirits == null || catalyst.getSlots() == 0) return false;
        MethodHandle inputMatch = Reflect.methodHandle(expected.getClass(), "doesInputMatch", ItemStack.class);
        MethodHandle spiritMatch = Reflect.methodHandle(expected.getClass(), "doSpiritsMatch", List.class);
        if (inputMatch == null || spiritMatch == null) return false;
        List<ItemStack> placedSpirits = new ArrayList<>();
        for (int slot = 0; slot < spirits.getSlots(); slot++) {
            ItemStack stack = spirits.getStackInSlot(slot);
            if (!stack.isEmpty()) placedSpirits.add(stack);
        }
        return Boolean.TRUE.equals(Reflect.callWithArgs(inputMatch, expected, catalyst.getStackInSlot(0)))
                && Boolean.TRUE.equals(Reflect.callWithArgs(spiritMatch, expected, placedSpirits));
    }

    /** Mirror Malum's manual crucible interaction after programmatic material placement. */
    static boolean refreshAccelerators(Object crucible, Object level, Object pos) {
        if (crucible == null || level == null || pos == null) return false;
        try {
            MethodHandle mh = Reflect.methodHandle(crucible.getClass(), "recalibrateAccelerators",
                    level.getClass(), pos.getClass());
            if (mh != null) { mh.invoke(crucible, level, pos); return true; }
            // Fallback for public default methods declared on ICatalyzerAccelerationTarget.
            for (Method m : crucible.getClass().getMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (m.getName().equals("recalibrateAccelerators") && p.length == 2
                        && p[0].isInstance(level) && p[1].isInstance(pos)) {
                    m.setAccessible(true);
                    m.invoke(crucible, level, pos);
                    return true;
                }
            }
        } catch (Throwable e) {
            RsiCore.LOGGER.debug("[RSI-Crucible] Accelerator recalibration failed at {}", pos, e);
        }
        return false;
    }

    // ── Observation & Native Output ───────────────────────────────

    @Override public void bindProduction(TaskOutputReception.Writer writer) { production = writer; }

    private boolean canReceiveOutput(@Nullable BlockEntity be) {
        return production != null && isCrucibleBE(be) && !be.isRemoved()
                && be instanceof NativeItemOutput hook && hook.rsi$getOutputReceiver() == null
                && getExpectedProduction() != null;
    }

    void armOutput(NativeItemOutput hook) {
        var writer = production;
        var expectedRecipe = recipe;
        var expected = getExpectedProduction();
        primaryReceived = 0;
        outputMachine = hook;
        outputReceiver = new NativeItemOutput.Receiver() {
            private boolean takeBonus;

            @Override
            public boolean receive(Object activeRecipe, ItemStack stack, boolean primary) {
                if (primary) takeBonus = false;
                if (!sameRecipe(activeRecipe, expectedRecipe)
                        || !ItemStack.isSameItem(stack, expected.item())
                        || (primary ? primaryReceived >= expected.count() : !takeBonus)
                        || !writer.tryHold(stack)) return false;
                if (primary) { primaryReceived += stack.getCount(); takeBonus = true; }
                return true;
            }
        };
        hook.rsi$setOutputReceiver(outputReceiver);
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        var expected = getExpectedProduction();
        return craftStarted && be == crucibleBE && expected != null && primaryReceived >= expected.count();
    }

    @Override
    protected CraftObservation observeMachineCraft(ServerLevel level, BlockEntity be) {
        if (be != crucibleBE) return failObservation("spirit crucible was replaced");
        if (isMachineCraftFinished(level, be)) return doneObservation();
        if (!sameRecipe(unwrapOptional(readField(be, "recipe")), recipe)) {
            return failObservation("spirit crucible stopped before producing the planned output");
        }
        return workingObservation(primaryReceived);
    }

    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.single(player -> ItemStack.EMPTY, outputContract());
    }
    @Override public AABB getOutputCaptureRegion() { return null; }

    @Override
    public void releasePreparationResources() {
        if (outputMachine != null) outputMachine.rsi$clearOutputReceiver(outputReceiver);
        outputMachine = null;
        outputReceiver = null;
    }

    // ── Cleanup, Recovery & Catalyst Transfer ─────────────────────

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        RsiCore.LOGGER.warn("[RSI-Crucible] Batch failed");
        recoverInputs(be == crucibleBE && !be.isRemoved(), player);
        resetState();
    }

    @Override protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        recoverInputs(false, player);
        resetState();
    }

    @Override protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        clearMissingMachineState(player);
    }

    @Override
    protected void resetState() {
        releasePreparationResources();
        super.resetState();
        craftStarted = false;
        primaryReceived = 0;
        bufferedOperations = 1;
        installedInputs.clear();
        uninstalledInputs.clear();
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        if (myLevel == null || myLevel.hasChunkAt(myPos) && myLevel.getBlockEntity(myPos) == crucibleBE) {
            clearSpiritSlots(player);
            if (!hasReusableCatalystInput()) releaseCatalystSlot(player);
        }
        resetState();
    }

    @Override
    public List<ItemStack> collectReusableMaterials(@NotNull ServerPlayer player) {
        if (!hasReusableCatalystInput() || invCatalyst == null) return List.of();
        List<ItemStack> recovered = new ArrayList<>();
        for (int i = 0; i < invCatalyst.getSlots(); i++) {
            ItemStack catalyst = invCatalyst.getStackInSlot(i);
            if (catalyst.isEmpty()) continue;
            ItemStack actual = catalyst.copy();
            setSlot(invCatalyst, i, ItemStack.EMPTY);
            if (invCatalyst.getStackInSlot(i).isEmpty()) recovered.add(actual);
        }
        drainCatalystStock(recovered);
        if (crucibleBE instanceof BlockEntity be) be.setChanged();
        return List.copyOf(recovered);
    }

    @Override public void releaseReusableMaterials(@NotNull ServerPlayer player) { releaseCatalystSlot(player); }

    @Override
    public boolean transferReusableMaterialsTo(@NotNull IBatchDelegate successor) {
        if (!(successor instanceof MalumSpiritCrucibleBatchDelegate next)
                || crucibleBE != next.crucibleBE || invCatalyst != next.invCatalyst
                || next.catalystStockInitialized || !next.catalystStock.isEmpty()
                || !next.additionalCatalystStock.isEmpty()) return false;
        next.catalystStock = catalystStock;
        next.catalystStockInitialized = catalystStockInitialized;
        next.catalystReturnEndpoint = catalystReturnEndpoint;
        next.additionalCatalystStock.addAll(additionalCatalystStock);
        additionalCatalystStock.clear();
        catalystStock = ItemStack.EMPTY;
        catalystStockInitialized = false;
        catalystReturnEndpoint = null;
        // 槽位的材料所有权也已移交，前驱不能再次收取同一枚催化剂。
        invCatalyst = null;
        return true;
    }

    @Override public boolean supportsMixedReusableStock(int inputSlot) {
        return inputSlot == 0 && hasReusableCatalystInput();
    }

    @Override
    public boolean acceptReusableStock(int inputSlot, List<ItemStack> stock, ExtractionLedger ledger) {
        if (!supportsMixedReusableStock(inputSlot) || catalystStockInitialized || stock.isEmpty()) return false;
        catalystStock = stock.get(0).copy();
        for (int i = 1; i < stock.size(); i++) additionalCatalystStock.add(stock.get(i).copy());
        catalystStockInitialized = true;
        catalystReturnEndpoint = ledger.storageEndpoint();
        return true;
    }

    private void releaseCatalystSlot(@Nullable ServerPlayer returnPlayer) {
        if (invCatalyst == null) return;
        boolean allReturned = true;
        for (int i = 0; i < invCatalyst.getSlots(); i++) {
            ItemStack catalyst = invCatalyst.getStackInSlot(i);
            if (catalyst.isEmpty()) continue;
            if (tryReturnCrucibleItem(catalyst.copy(), returnPlayer)) setSlot(invCatalyst, i, ItemStack.EMPTY);
            else allReturned = false;
        }
        if (!catalystStock.isEmpty()) {
            if (tryReturnCrucibleItem(catalystStock.copy(), returnPlayer)) catalystStock = ItemStack.EMPTY;
            else allReturned = false;
        }
        for (var it = additionalCatalystStock.iterator(); it.hasNext(); ) {
            if (tryReturnCrucibleItem(it.next().copy(), returnPlayer)) it.remove();
            else allReturned = false;
        }
        if (crucibleBE instanceof BlockEntity be) be.setChanged();
        if (allReturned) { catalystStockInitialized = false; catalystReturnEndpoint = null; }
    }

    private void drainCatalystStock(List<ItemStack> out) {
        if (!catalystStock.isEmpty()) { out.add(catalystStock.copy()); catalystStock = ItemStack.EMPTY; }
        for (ItemStack extra : additionalCatalystStock) out.add(extra.copy());
        additionalCatalystStock.clear();
    }

    private ItemStack takeCatalystFromStock() {
        if (catalystStock.isEmpty() && !additionalCatalystStock.isEmpty()) {
            catalystStock = additionalCatalystStock.remove(0);
        }
        return catalystStock.isEmpty() ? ItemStack.EMPTY : catalystStock.split(1);
    }

    private boolean hasReusableCatalystInput() { return hasReusableCatalystInput(recipeSlots()); }
    static boolean hasReusableCatalystInput(@Nullable List<IngredientSpec> specs) {
        return specs != null && !specs.isEmpty() && specs.get(0).consumption().reusableWithinWorkerBatch();
    }
    static boolean matchesCatalystInput(@Nullable List<IngredientSpec> specs, ItemStack stack) {
        return stack != null && !stack.isEmpty() && specs != null && !specs.isEmpty()
                && specs.get(0).ingredient().test(stack);
    }
    static boolean keepsCatalystInSlot(@Nullable List<IngredientSpec> specs, ItemStack existing) {
        return hasReusableCatalystInput(specs) && matchesCatalystInput(specs, existing);
    }

    @Override public BlockPos getMachinePos() { return myPos; }

    @Override
    public ItemStack getExpectedOutput() {
        if (expectedOutput != null && !expectedOutput.isEmpty()) return expectedOutput.copy();
        if (targetOutput != null && !targetOutput.isEmpty()) return targetOutput.copy();
        return recipe == null || myLevel == null ? null : findRecipeOutput(recipe);
    }

    // ── Slot & Inventory Helpers ──────────────────────────────────

    static void placePreparedInputs(IItemHandler spiritHandler, List<ItemStack> spiritStacks,
                                    IItemHandler catalystHandler, ItemStack catalystStack) {
        for (int slot = 0; slot < spiritStacks.size() && slot < spiritHandler.getSlots(); slot++) {
            ItemStack spirit = spiritStacks.get(slot);
            if (!spirit.isEmpty()) setSlot(spiritHandler, slot, spirit);
        }
        if (!catalystStack.isEmpty()) setSlot(catalystHandler, 0, catalystStack);
    }

    private void clearSpiritSlots(@Nullable ServerPlayer returnPlayer) {
        if (invSpirits != null) {
            for (int i = 0; i < invSpirits.getSlots(); i++) {
                ItemStack s = invSpirits.getStackInSlot(i);
                // 增产可能使预载批次提前达标，共享账本下也要返还尚未消耗的精魂；无法交付时保留槽位实物。
                if (!s.isEmpty() && (myLevel == null || ownsSpirit(i, s))
                        && tryReturnCrucibleItem(s.copy(), returnPlayer)) {
                    setSlot(invSpirits, i, ItemStack.EMPTY);
                }
            }
        }
        if (crucibleBE instanceof BlockEntity be) be.setChanged();
    }

    private record InstalledInput(IItemHandler handler, int slot, ItemStack stack) {}

    private boolean hasUnownedSpirits() {
        if (invSpirits == null) return true;
        for (int slot = 0; slot < invSpirits.getSlots(); slot++) {
            if (!invSpirits.getStackInSlot(slot).isEmpty()) return true;
        }
        return false;
    }

    private boolean ownsSpirit(int slot, ItemStack stack) {
        return installedInputs.stream().anyMatch(in ->
                in.handler() == invSpirits && in.slot() == slot && in.stack() == stack);
    }

    void installInputs(List<ItemStack> spirits, ItemStack catalyst) {
        placePreparedInputs(invSpirits, spirits, invCatalyst, catalyst);
        installedInputs.clear();
        for (int slot = 0; slot < spirits.size() && slot < invSpirits.getSlots(); slot++) {
            ItemStack actual = invSpirits.getStackInSlot(slot);
            if (!actual.isEmpty() && ItemStack.matches(actual, spirits.get(slot))) {
                installedInputs.add(new InstalledInput(invSpirits, slot, actual));
            }
        }
        ItemStack actualCatalyst = invCatalyst.getStackInSlot(0);
        if (!catalyst.isEmpty() && ItemStack.matches(actualCatalyst, catalyst)) {
            installedInputs.add(new InstalledInput(invCatalyst, 0, actualCatalyst));
        }
    }

    private void recoverInputs(boolean machinePresent, @Nullable ServerPlayer returnPlayer) {
        List<ItemStack> recovered = new ArrayList<>(uninstalledInputs);
        if (machinePresent) {
            for (InstalledInput input : installedInputs) {
                ItemStack actual = input.handler().getStackInSlot(input.slot());
                if (actual.isEmpty() || actual != input.stack()) continue;
                setSlot(input.handler(), input.slot(), ItemStack.EMPTY);
                if (input.handler().getStackInSlot(input.slot()).isEmpty()) recovered.add(actual);
            }
            ((BlockEntity) crucibleBE).setChanged();
        }
        drainCatalystStock(recovered);
        recordFailureRecoveredInputs(recovered);
        if (!usingSharedLedger) {
            ServerPlayer target = returnPlayer != null ? returnPlayer : player;
            for (ItemStack stack : recovered) tryReturnCrucibleItem(stack, target);
        }
    }

    /** Remove templates placed before commit without minting refunds. */
    private void clearUncommittedPlacements() {
        if (usingSharedLedger) return;
        clearHandler(invCatalyst);
        clearHandler(invSpirits);
        catalystStock = ItemStack.EMPTY;
        additionalCatalystStock.clear();
        catalystStockInitialized = false;
        if (crucibleBE instanceof BlockEntity be) be.setChanged();
    }

    private void returnCrucibleItem(ItemStack stack) { tryReturnCrucibleItem(stack, player); }

    private boolean tryReturnCrucibleItem(ItemStack stack, @Nullable ServerPlayer returnPlayer) {
        if (stack.isEmpty()) return true;
        CraftStorageEndpoint endpoint = storageEndpoint() != null ? storageEndpoint() : catalystReturnEndpoint;
        if (endpoint == null) endpoint = resolveEndpoint(returnPlayer, myLevel, myPos);
        if (endpoint != null && returnPlayer != null) {
            var writeback = CraftStorageEndpoint.insertInternal(endpoint, returnPlayer, stack, false);
            ItemStack leftover = writeback.remainder().orElse(ItemStack.EMPTY);
            if (writeback.remainder().isEmpty()) RsiCore.LOGGER.error("[RSI-Malum] 入库结果不确定，不重复返还：{}", stack);
            if (!leftover.isEmpty()) PlayerUtils.safeGiveToStorage(returnPlayer, leftover, null);
            return true;
        }
        if (returnPlayer != null) {
            PlayerUtils.safeGiveToStorage(returnPlayer, stack.copy(), null);
            return true;
        }
        return false;
    }

    private ItemStack extractFromRS(ServerPlayer player, Ingredient ingredient, int count, ExtractionLedger ledger) {
        CraftStorageEndpoint endpoint = storageEndpoint() != null
                ? storageEndpoint() : resolveEndpoint(player, myLevel, myPos);
        return endpoint == null ? ItemStack.EMPTY : ledger.reserveFromEndpoint(ingredient, count, endpoint, player);
    }

    // ── Plan Warnings ─────────────────────────────────────────────

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        if (!MalumReflection.isAvailable()) return warnings;
        List<?> spirits = readField(recipe, "spirits") instanceof List<?> list ? list : null;
        if (spirits != null && !spirits.isEmpty()) {
            List<String> names = new ArrayList<>(spirits.size());
            for (Object swc : spirits) {
                Object type = readField(swc, "type");
                if (type == null) continue;
                String name = type.toString();
                int colon = name.lastIndexOf(':');
                if (colon >= 0) name = name.substring(colon + 1).replace("_", " ");
                names.add(readIntField(swc, "count", 0) + "x " + name);
            }
            if (!names.isEmpty()) warnings.add(SharedText.SPIRIT_REQUIRED.text(String.join(", ", names)));
        }
        if (pos != null && MalumReflection.crucibleBEClass != null && spirits != null) {
            ServerLevel level = resolveLevel(player, dim);
            BlockEntity be = level == null ? null : level.getBlockEntity(pos);
            if (isCrucibleBE(be)) {
                IItemHandler spiritInv = readHandler(be, "spiritInventory");
                if (spiritInv != null && spirits.size() > spiritInv.getSlots()) {
                    warnings.add(Component.translatable("rsi.malum_crucible.warn.spirit_slots_insufficient",
                            spiritInv.getSlots(), spirits.size()));
                }
            }
        }
        return warnings;
    }

    // ── Compact Reflection & Utility Helpers ──────────────────────

    private void resolveEndpointIfMissing(ServerPlayer p, ServerLevel lvl, BlockPos pos) {
        if (storageEndpoint() == null) setStorageEndpoint(resolveEndpoint(p, lvl, pos));
    }

    @Nullable
    private static CraftStorageEndpoint resolveEndpoint(@Nullable ServerPlayer p, @Nullable ServerLevel lvl,
                                                        @Nullable BlockPos pos) {
        return p == null || lvl == null || pos == null ? null
                : CraftEndpointSelection.resolveEndpointForCraft(p, lvl.dimension(), pos).orElse(null);
    }

    private static boolean fail(ServerPlayer player, String key, Object... args) {
        CraftChatNotifier.sendError(player, key, args);
        return false;
    }

    private static OutputContract.Port primaryPort(ItemStack stack, int count) {
        return new OutputContract.Port("malum:primary", null, stack, count,
                OutputContract.Kind.PRIMARY, OutputContract.Source.WORLD);
    }

    @Nullable private static ServerLevel resolveLevel(ServerPlayer player, @Nullable ResourceLocation dim) {
        return dim != null ? player.getServer().getLevel(ResourceKey.create(Registries.DIMENSION, dim))
                : player.serverLevel();
    }

    private static boolean isCrucibleBE(@Nullable BlockEntity be) {
        return be != null && MalumReflection.crucibleBEClass != null
                && MalumReflection.crucibleBEClass.isInstance(be);
    }

    @Nullable
    private static BlockPos findCrucibleCore(Level level, BlockPos pos) {
        if (!MalumReflection.isAvailable()) return null;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    BlockPos scan = pos.offset(dx, dy, dz);
                    if (isCrucibleBE(level.getBlockEntity(scan))) return scan;
                }
            }
        }
        return null;
    }

    @Nullable
    private static IngredientSpec readCatalystSpec(@Nullable Recipe<?> recipe) {
        Object val = readField(recipe, "input");
        if (val == null) return null;
        if (MalumReflection.ingredientWithCountClass != null
                && MalumReflection.ingredientWithCountClass.isInstance(val)) {
            int count = readIntField(val, "count", 0);
            return readField(val, "ingredient") instanceof Ingredient ri && count > 0
                    ? new IngredientSpec(ri, count) : null;
        }
        return val instanceof Ingredient ri ? new IngredientSpec(ri, 1) : null;
    }

    private static ItemStack findRecipeOutput(@Nullable Recipe<?> recipe) {
        return readField(recipe, "output") instanceof ItemStack s && !s.isEmpty() ? s.copy() : ItemStack.EMPTY;
    }

    private static boolean sameRecipe(@Nullable Object active, Recipe<?> expected) {
        return active instanceof Recipe<?> r && (r == expected || r.getId().equals(expected.getId()));
    }

    @Nullable private static Object unwrapOptional(@Nullable Object value) {
        return value instanceof Optional<?> opt ? opt.orElse(null) : value;
    }

    @Nullable private static InputBufferPlan.InputSlot inputById(InputBufferPlan plan, String id) {
        for (InputBufferPlan.InputSlot in : plan.inputs()) if (id.equals(in.entryId())) return in;
        return null;
    }

    private static ItemStack ingredientPrototype(@Nullable IngredientSpec spec) {
        if (spec == null || spec.ingredient() == null) return ItemStack.EMPTY;
        for (ItemStack s : spec.ingredient().getItems()) if (s != null && !s.isEmpty()) return s.copy();
        return ItemStack.EMPTY;
    }

    private int spiritCapacity(int slot, ItemStack prototype) {
        if (prototype.isEmpty()) return 1;
        int limit = 64;
        try { limit = Math.max(1, invSpirits.getSlotLimit(slot)); } catch (RuntimeException ignored) {}
        return Math.max(1, Math.min(prototype.getMaxStackSize(), limit));
    }

    private static String describeHandler(@Nullable IItemHandler handler) {
        if (handler == null) return "<missing>";
        List<String> stacks = new ArrayList<>();
        for (int i = 0; i < handler.getSlots(); i++) {
            ItemStack s = handler.getStackInSlot(i);
            if (!s.isEmpty()) stacks.add(i + "=" + s.getItem() + "x" + s.getCount());
        }
        return stacks.isEmpty() ? "<empty>" : String.join(",", stacks);
    }

    private static boolean malumCrucibleInputBufferEnabled() {
        try { return RSIntegrationConfig.ENABLE_MALUM_CRUCIBLE_INPUT_BUFFER.get(); }
        catch (IllegalStateException | NullPointerException ignored) { return true; }
    }

    private static int malumCrucibleInputBufferLimit() {
        try { return RSIntegrationConfig.MALUM_CRUCIBLE_INPUT_BUFFER_LIMIT.get(); }
        catch (IllegalStateException | NullPointerException ignored) { return 64; }
    }

    @Nullable private static Object readField(@Nullable Object obj, String name) {
        return obj == null ? null : Reflect.read(Reflect.getterHandle(obj.getClass(), name), obj);
    }

    private static int readIntField(@Nullable Object obj, String name, int fallback) {
        return obj == null ? fallback : Reflect.readInt(Reflect.getterHandle(obj.getClass(), name), obj, fallback);
    }

    @Nullable private static Object call0(@Nullable Object obj, String name) {
        return obj == null ? null : Reflect.call(Reflect.methodHandle(obj.getClass(), name), obj);
    }

    @Nullable private static IItemHandler readHandler(@Nullable Object be, String fieldName) {
        return readField(be, fieldName) instanceof IItemHandler h ? h : null;
    }

    private static void setSlot(IItemHandler handler, int slot, ItemStack stack) {
        ItemStack copy = stack.copy();
        if (handler instanceof IItemHandlerModifiable mod) mod.setStackInSlot(slot, copy);
        else Reflect.callWithArgs(Reflect.methodHandle(handler.getClass(), "setStackInSlot",
                int.class, ItemStack.class), handler, slot, copy);
    }

    private static void clearHandler(@Nullable IItemHandler handler) {
        if (handler == null) return;
        for (int i = 0; i < handler.getSlots(); i++) setSlot(handler, i, ItemStack.EMPTY);
    }
}
