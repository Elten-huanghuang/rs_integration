package com.huanghuang.rsintegration.mods.malum;

import com.huanghuang.rsintegration.crafting.endpoint.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.util.SharedText;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.NativeItemOutput;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import java.lang.reflect.Method;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import java.util.Arrays;
import java.util.Optional;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.Item;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.reflection.probes.MalumReflection;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.batch.ParallelBatchSizing;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.PlayerUtils;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.items.IItemHandler;
import org.jetbrains.annotations.NotNull;
import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * Batch delegate for Malum Spirit Crucible (SpiritFocusingRecipe).
 *
 * Inventory layout (per SpiritCrucibleCoreBlockEntity):
 *   inventory           — 1 slot  (catalyst/tool, durability cost)
 *   spiritInventory     — 4 slots (spirit shards, consumed)
 *   augmentInventory    — 4 slots (augments)
 *   coreAugmentInventory— 1 slot  (core augment)
 *
 * 只从原生精魂坩埚的产出点收货。
 */
public final class MalumSpiritCrucibleBatchDelegate extends AbstractBatchDelegate {

    static final String CATALYST_ENTRY_ID = "malum:catalyst";
    static String spiritEntryId(int index) { return "malum:spirit:" + index; }

    private static Field iwcIngField;
    private static Field iwcCountField;

    private static synchronized void ensureIWCFields() {
        if (iwcIngField != null || MalumReflection.ingredientWithCountClass == null) return;
        try {
            iwcIngField = MalumReflection.ingredientWithCountClass.getDeclaredField("ingredient");
            iwcIngField.setAccessible(true);
            iwcCountField = MalumReflection.ingredientWithCountClass.getDeclaredField("count");
            iwcCountField.setAccessible(true);
        } catch (NoSuchFieldException e) {
            RSIntegrationMod.LOGGER.warn("[RSI-Crucible] IngredientWithCount fields not found", e);
        }
    }

    // ── Instance state ────────────────────────────────────────────
    private ServerPlayer player;
    private ServerLevel myLevel;
    private ResourceLocation myDim;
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
    @Nullable
    private CraftStorageEndpoint catalystReturnEndpoint;
    @Nullable

    // ── IBatchDelegate ────────────────────────────────────────────

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!MalumReflection.isAvailable()) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.malum_crucible.error.mod_missing"));
            return false;
        }

        this.player = player;
        this.myDim = dim;
        this.myPos = pos;

        // Resolve level
        ServerLevel level;
        if (dim != null) {
            ResourceKey<Level> key =
                    ResourceKey.create(
                            Registries.DIMENSION, dim);
            level = player.getServer().getLevel(key);
        } else {
            level = player.serverLevel();
        }
        if (level == null) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.generic.error.dim_not_found"));
            return false;
        }
        this.myLevel = level;
        this.machineDim = level.dimension().location();
        this.machineServer = player.server;

        // Validate block entity — Spirit Crucible is a multi-block; the player
        // may have clicked on a component block rather than the core.  Scan a
        // 2-block radius for the core BE.
        if (pos == null) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.generic.error.machine_not_found"));
            return false;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || !MalumReflection.crucibleBEClass.isInstance(be)) {
            // Scan for core BE — the bound position may be a component block
            BlockPos corePos = findCrucibleCore(level, pos);
            if (corePos != null) {
                this.myPos = corePos;
                be = level.getBlockEntity(corePos);
            }
        }
        if (be == null || !MalumReflection.crucibleBEClass.isInstance(be) || !(be instanceof NativeItemOutput)) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.malum_crucible.error.not_crucible"));
            return false;
        }
        this.crucibleBE = be;

        // Resolve recipe
        this.recipe = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (recipe == null) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.generic.error.recipe_not_found", recipeId.toString()));
            return false;
        }

        // Pre-compute the authoritative output. Malum's focusing recipe keeps
        // it in a concrete `output` field; read that first so an inherited
        // display/result method cannot arm capture for the wrong stack.
        this.expectedOutput = findRecipeOutput(recipe);
        if (expectedOutput.isEmpty()) {
            this.expectedOutput = ModRecipeHandlers.tryGetResultItem(recipe, level.registryAccess());
        }

        // Read inventories
        this.invCatalyst = readHandler(be, "inventory");
        this.invSpirits = readHandler(be, "spiritInventory");
        if (invCatalyst == null || invSpirits == null) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.malum_crucible.error.inventory_error"));
            return false;
        }

        // Resolve the selected backend early for stray item recovery.  A BD
        // endpoint must remain authoritative and must never be replaced by an
        // RS lookup during preparation.
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(
                    player, level.dimension(), pos).orElse(null));
        }
        // cleanup resets AbstractBatchDelegate before the surrounding
        // parallel group releases its worker-reusable catalyst. Preserve the
        // exact backend route until releaseReusableMaterials runs, otherwise a
        // later order can leave the catalyst outside its originating storage.
        this.catalystReturnEndpoint = storageEndpoint();

        // Check crucible is idle (no active recipe)
        Object currentRecipe = Reflect.getField(be, "recipe").orElse(null);
        if (currentRecipe != null) {
            CraftChatNotifier.sendWarn(player, Component.translatable(
                    "rsi.malum_crucible.warn.already_crafting"));
            return false;
        }

        boolean hadStray = false;

        // ── Catalyst slot: auto-recover stray items ──
        ItemStack existing = invCatalyst.getStackInSlot(0);
        if (!existing.isEmpty()) {
            Field inputField = Reflect.findField(recipe.getClass(), "input").orElse(null);
            boolean matches = false;
            if (inputField != null) {
                inputField.setAccessible(true);
                try {
                    Object val = inputField.get(recipe);
                    if (val != null) {
                        Ingredient ri = null;
                        if (MalumReflection.ingredientWithCountClass != null && MalumReflection.ingredientWithCountClass.isInstance(val)) {
                            Object ing = iwcIngField.get(val);
                            if (ing instanceof Ingredient r) ri = r;
                        } else if (val instanceof Ingredient r) {
                            ri = r;
                        }
                        if (ri != null && ri.test(existing) && hasReusableCatalystInput()) {
                            matches = true;
                        }
                    }
                } catch (Exception e) {
                    RSIntegrationMod.LOGGER.warn("[RSI-Malum] IngredientWithCount parse failed", e);
                }
            }
            if (!matches) {
                returnCrucibleItem(existing);
                setSlot(invCatalyst, 0, ItemStack.EMPTY);
                hadStray = true;
            }
        }

        // ── Spirit slots: auto-recover any leftover spirits ──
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
            RSIntegrationMod.LOGGER.debug("[RSI-Crucible] Recovered stray items from crucible at {}", pos);
        }

        this.craftStarted = false;
        return true;
    }

    // ── startSingleOperation ──────────────────────────────────────

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        if (storageEndpoint() == null && storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myLevel.dimension(), myPos).orElse(null));
        }
        return tryStartWithExtraction(player, false, null);
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player, ExtractionLedger sharedLedger) {
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        return tryStartWithExtraction(player, false, sharedLedger);
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                         ExtractionLedger sharedLedger) {
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        if (sharedLedger != null) setStorageEndpoint(sharedLedger.storageEndpoint());
        return startPreparedOperationImpl(player, materials);
    }

    @Override
    public int prepareFlatBatch(int remainingOperations) {
        if (!supportsInputBuffer()) return Math.max(0, Math.min(1, remainingOperations));
        return inputBufferPlan(remainingOperations).operations();
    }

    @Override
    public void prepareGraphBatch(int executions) {
        // ParallelCraftGroup uses the legacy material entry point after
        // aggregating several operations, so keep its output count contract.
        bufferedOperations = Math.max(1, executions);
    }

    @Override
    public int preferredParallelBatchSize(int totalOperations, int workerCount) {
        int capacity = supportsInputBuffer()
                ? inputBufferPlan(Math.max(1, totalOperations)).operations() : 1;
        return ParallelBatchSizing.boundedEvenShare(totalOperations, workerCount,
                Math.max(1, capacity));
    }

    @Override
    public boolean supportsReusableBatchAggregation() {
        return supportsInputBuffer() && hasReusableCatalystInput();
    }

    @Override
    public int flatBatchOperationLimit(int configuredLimit) {
        return supportsInputBuffer()
                ? Math.max(Math.max(1, configuredLimit), malumCrucibleInputBufferLimit())
                : Math.max(1, configuredLimit);
    }

    @Override
    public boolean expandsFlatBatchOperationLimit() {
        return supportsInputBuffer();
    }

    @Override
    public boolean supportsInputBuffer() {
        if (!malumCrucibleInputBufferEnabled() || recipe == null || invCatalyst == null
                || invSpirits == null || expectedOutput == null || expectedOutput.isEmpty()) {
            return false;
        }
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
        List<InputBufferContract.InputSlot> inputs = new ArrayList<>(specs.size());
        ItemStack catalyst = ingredientPrototype(specs.get(0));
        if (catalyst.isEmpty()) return InputBufferContract.none();
        inputs.add(new InputBufferContract.InputSlot(
                CATALYST_ENTRY_ID, 0, catalyst, specs.get(0).count(),
                Math.max(1, specs.get(0).count()), specs.get(0).consumption()));
        for (int i = 1; i < specs.size(); i++) {
            ItemStack spirit = ingredientPrototype(specs.get(i));
            int capacity = spiritCapacity(i - 1, spirit);
            inputs.add(new InputBufferContract.InputSlot(
                    spiritEntryId(i - 1), i, spirit, specs.get(i).count(), capacity,
                    specs.get(i).consumption()));
        }
        return new InputBufferContract(malumCrucibleInputBufferLimit(), inputs,
                List.of(new OutputContract.Port(
                        "malum:primary", null, expectedOutput, expectedOutput.getCount(),
                        OutputContract.Kind.PRIMARY, OutputContract.Source.WORLD)));
    }

    @Override
    public InputBufferPlan inputBufferPlan(int requestedOperations) {
        return inputBufferContract().plan(requestedOperations);
    }

    @Override
    public boolean startBufferedOperation(@NotNull ServerPlayer player,
                                           @NotNull InputBufferPlan plan,
                                           @NotNull ExtractionLedger sharedLedger) {
        if (!supportsInputBuffer() || plan == null || !plan.enabled()) return false;
        List<IngredientSpec> specs = recipeSlots();
        if (plan.operations() <= 0 || plan.inputs().size() != specs.size()) return false;
        InputBufferPlan.InputSlot catalyst = plan.inputs().stream()
                .filter(input -> CATALYST_ENTRY_ID.equals(input.entryId())).findFirst().orElse(null);
        if (catalyst == null || !catalyst.consumption().reusableWithinWorkerBatch()
                || catalyst.stack().getCount() != specs.get(0).count()) return false;
        List<ItemStack> spirits = new ArrayList<>(specs.size() - 1);
        for (int i = 1; i < specs.size(); i++) {
            String entryId = spiritEntryId(i - 1);
            InputBufferPlan.InputSlot input = plan.inputs().stream()
                    .filter(candidate -> entryId.equals(candidate.entryId()))
                    .findFirst().orElse(null);
            int expected = Math.multiplyExact(specs.get(i).count(), plan.operations());
            if (input == null || input.consumption().reusableWithinWorkerBatch()
                    || input.perOperation() != specs.get(i).count()
                    || input.stack().getCount() != expected) return false;
            spirits.add(input.stack().copy());
        }
        InputBufferPlan expectedPlan = inputBufferPlan(plan.operations());
        if (!expectedPlan.enabled() || expectedPlan.operations() != plan.operations()) return false;

        BlockEntity be = myLevel == null ? null : myLevel.getBlockEntity(myPos);
        if (!canReceiveOutput(be) || be != crucibleBE || hasUnownedSpirits()
                || Reflect.getField(be, "recipe").orElse(null) != null) return false;
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        this.bufferedOperations = plan.operations();
        this.craftStarted = false;

        ItemStack existing = invCatalyst.getStackInSlot(0);
        ItemStack catalystToPlace = existing.isEmpty() ? catalyst.stack().copy() : ItemStack.EMPTY;
        installInputs(spirits, catalystToPlace);
        if (!activateExpectedRecipe(be, player)) {
            clearUncommittedPlacements();
            return false;
        }
        be.setChanged();
        armOutput((NativeItemOutput) be);
        this.craftStarted = true;
        return true;
    }

    @Override
    public OutputContract outputContract() {
        ItemStack expected = getExpectedOutput();
        if (expected == null || expected.isEmpty()) return OutputContract.none();
        return new OutputContract(List.of(new OutputContract.Port(
                "malum:primary", null, new ItemStack(expected.getItem()), expected.getCount(),
                OutputContract.Kind.PRIMARY, OutputContract.Source.WORLD)));
    }

    @Override
    public ExpectedProduction getExpectedProduction() {
        ItemStack expected = getExpectedOutput();
        if (expected == null || expected.isEmpty() || bufferedOperations <= 0) return null;
        long count = (long) expected.getCount() * bufferedOperations;
        if (count > Integer.MAX_VALUE) return null;
        return new ExpectedProduction(expected, (int) count);
    }

    @Override
    public MaterialPlan materialPlan() {
        return materialPlanForSpecs(recipeSlots());
    }

    static MaterialPlan materialPlanForSpecs(@Nullable List<IngredientSpec> specs) {
        if (specs == null || specs.isEmpty()) return MaterialPlan.none();
        List<MaterialPlan.Entry> entries = new ArrayList<>(specs.size());
        for (int i = 0; i < specs.size(); i++) {
            IngredientSpec spec = specs.get(i);
            if (spec == null || spec.isEmpty()) continue;
            boolean primarySlot = i == 0;
            entries.add(new MaterialPlan.Entry(
                    primarySlot ? CATALYST_ENTRY_ID : spiritEntryId(i - 1),
                    spec, MaterialPlan.Allocation.GRAPH, i));
        }
        return new MaterialPlan(entries);
    }

    private static ItemStack ingredientPrototype(IngredientSpec spec) {
        if (spec == null || spec.ingredient() == null) return ItemStack.EMPTY;
        return Arrays.stream(spec.ingredient().getItems())
                .filter(stack -> stack != null && !stack.isEmpty())
                .findFirst().map(ItemStack::copy).orElse(ItemStack.EMPTY);
    }

    private int spiritCapacity(int slot, ItemStack prototype) {
        if (prototype.isEmpty()) return 1;
        int handlerLimit = 64;
        try {
            handlerLimit = Math.max(1, invSpirits.getSlotLimit(slot));
        } catch (RuntimeException ignored) {
        }
        return Math.max(1, Math.min(prototype.getMaxStackSize(), handlerLimit));
    }

    private static boolean malumCrucibleInputBufferEnabled() {
        try {
            return RSIntegrationConfig.ENABLE_MALUM_CRUCIBLE_INPUT_BUFFER.get();
        } catch (IllegalStateException | NullPointerException ignored) {
            return true;
        }
    }

    private static int malumCrucibleInputBufferLimit() {
        try {
            return RSIntegrationConfig.MALUM_CRUCIBLE_INPUT_BUFFER_LIMIT.get();
        } catch (IllegalStateException | NullPointerException ignored) {
            return 64;
        }
    }

    List<IngredientSpec> recipeSlots() {
        if (recipe == null) return null;
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        if (handler != null) {
            List<IngredientSpec> specs = handler.getIngredients(recipe);
            if (specs != null && !specs.isEmpty()) return specs;
        }
        ensureIWCFields();
        List<IngredientSpec> result = new ArrayList<>();

        // 1. Catalyst (input) — handle both IngredientWithCount (older Malum)
        //    and plain Ingredient (SpiritFocusingRecipe in malum 1.6.6+).
        Field inputField = Reflect.findField(recipe.getClass(), "input").orElse(null);
        if (inputField != null) {
            inputField.setAccessible(true);
            try {
                Object val = inputField.get(recipe);
                if (val != null) {
                    if (MalumReflection.ingredientWithCountClass != null && MalumReflection.ingredientWithCountClass.isInstance(val)) {
                        Object ing = iwcIngField.get(val);
                        int count = iwcCountField.getInt(val);
                        if (ing instanceof Ingredient ri && count > 0) {
                            result.add(new IngredientSpec(ri, count));
                        }
                    } else if (val instanceof Ingredient ri) {
                        result.add(new IngredientSpec(ri, 1));
                    }
                }
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.debug("[RSI-Crucible] getRequiredMaterials input probe failed", e);
            }
        }

        // 2. Spirits
        Reflect.findField(recipe.getClass(), "spirits").ifPresent(f -> {
            try {
                List<?> spirits = (List<?>) f.get(recipe);
                if (spirits != null) {
                    for (Object swc : spirits) {
                        int count = Reflect.getIntField(swc, "count").orElse(1);
                        Object itemObj = Reflect.invoke(swc, "getItem").orElse(null);
                        if (itemObj instanceof Item it && count > 0) {
                            result.add(new IngredientSpec(
                                    Ingredient.of(it), count));
                        }
                    }
                }
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.debug("[RSI-Crucible] getRequiredMaterials spirits probe failed", e);
            }
        });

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

    // ── Internal: extraction + placement ─────────────────────────

    private boolean tryStartWithExtraction(ServerPlayer player, boolean usingPreReserved,
                                           @Nullable ExtractionLedger sharedLedger) {
        if (myLevel == null || crucibleBE == null || recipe == null) return false;

        // Re-validate BE still exists and is idle
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be != crucibleBE || !canReceiveOutput(be) || hasUnownedSpirits()) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.malum_crucible.error.not_crucible"));
            return false;
        }
        this.crucibleBE = be;
        this.invCatalyst = readHandler(be, "inventory");
        this.invSpirits = readHandler(be, "spiritInventory");
        if (invCatalyst == null || invSpirits == null) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.malum_crucible.error.inventory_error"));
            return false;
        }

        // Check still idle
        Object currentRecipe = Reflect.getField(be, "recipe").orElse(null);
        if (currentRecipe != null) {
            CraftChatNotifier.sendWarn(player, Component.translatable(
                    "rsi.malum_crucible.warn.already_crafting"));
            return false;
        }

        ExtractionLedger localLedger = usingSharedLedger ? sharedLedger : materialAccess().newLedger();
        boolean ownsLedger = !usingSharedLedger || sharedLedger == null;
        try {
        if (!usingSharedLedger || sharedLedger == null) {
            this.ledger = localLedger;
            this.usingSharedLedger = false;
        } else {
            this.ledger = null;
            this.usingSharedLedger = true;
        }

        // Reserve the catalyst now, but place it only after every spirit. Malum
        // resolves the recipe when the center slot changes, so writing it first
        // can lock in a recipe that matches only the first spirit stack.
        ItemStack catalystToPlace = ItemStack.EMPTY;
        if (invCatalyst.getStackInSlot(0).isEmpty()) {
            Field inputField = Reflect.findField(recipe.getClass(), "input").orElse(null);
            if (inputField != null) {
                inputField.setAccessible(true);
                try {
                    Object val = inputField.get(recipe);
                    if (val != null) {
                        if (MalumReflection.ingredientWithCountClass != null && MalumReflection.ingredientWithCountClass.isInstance(val)) {
                            // IngredientWithCount path (older Malum recipes)
                            Object ing = iwcIngField.get(val);
                            int count = iwcCountField.getInt(val);
                            if (ing instanceof Ingredient ri && count > 0) {
                                ItemStack extracted = extractFromRS(player, ri, count,
                                        localLedger, usingSharedLedger);
                                if (!extracted.isEmpty()) {
                                    catalystToPlace = extracted;
                                }
                            }
                        } else if (val instanceof Ingredient ri) {
                            // Plain Ingredient path (SpiritFocusingRecipe)
                            ItemStack extracted = extractFromRS(player, ri, 1,
                                    localLedger, usingSharedLedger);
                            if (!extracted.isEmpty()) {
                                catalystToPlace = extracted;
                            }
                        }
                    }
                } catch (Exception e) {
                    RSIntegrationMod.LOGGER.debug("[RSI-Crucible] catalyst extract failed", e);
                }
            }
        }

        if (invCatalyst.getStackInSlot(0).isEmpty() && catalystToPlace.isEmpty()) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.malum_crucible.error.no_catalyst"));
            return false;
        }

        List<ItemStack> spiritStacks = reserveSpiritStacks(player, localLedger, usingSharedLedger);
        if (spiritStacks == null) {
            clearUncommittedPlacements();
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.generic.error.missing_materials", recipe.getId().toString()));
            return false;
        }
        installInputs(spiritStacks, catalystToPlace);

        if (!activateExpectedRecipe(be, player)) {
            clearUncommittedPlacements();
            return false;
        }

        // ── Commit ──
        if (!usingSharedLedger) {
            if (!localLedger.commitToEndpoint(storageEndpoint(), player)) {
                clearUncommittedPlacements();
                CraftChatNotifier.sendError(player, "rsi.async.error.commit_failed");
                return false;
            }
        }

        be.setChanged();
        armOutput((NativeItemOutput) be);
        this.craftStarted = true;
        RSIntegrationMod.LOGGER.debug("[RSI-Crucible] Craft started for {} at {}", recipe.getId(), myPos);
        return true;
        } finally {
            if (ownsLedger) {
                localLedger.close();
            }
        }
    }

    @Nullable
    private List<ItemStack> reserveSpiritStacks(ServerPlayer player, ExtractionLedger ledger,
                                                boolean useShared) {
        Field field = Reflect.findField(recipe.getClass(), "spirits").orElse(null);
        if (field == null) return List.of();
        try {
            field.setAccessible(true);
            List<?> spirits = (List<?>) field.get(recipe);
            if (spirits == null || spirits.isEmpty()) return List.of();
            if (spirits.size() > invSpirits.getSlots()) return null;
            List<ItemStack> reserved = new ArrayList<>(spirits.size());
            for (Object swc : spirits) {
                int count = Reflect.getIntField(swc, "count").orElse(1);
                Object itemObj = Reflect.invoke(swc, "getItem").orElse(null);
                if (!(itemObj instanceof Item item) || count <= 0) {
                    return null;
                }
                ItemStack extracted = extractFromRS(player,
                        Ingredient.of(item), count,
                        ledger, useShared);
                if (extracted.isEmpty() || extracted.getCount() < count) return null;
                reserved.add(extracted);
            }
            return reserved;
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.debug("[RSI-Crucible] spirits extract failed", e);
            return null;
        }
    }

    private boolean startPreparedOperationImpl(ServerPlayer player, List<ItemStack> materials) {
        uninstalledInputs.addAll(materials.stream().map(ItemStack::copy).toList());
        if (myLevel == null || crucibleBE == null || recipe == null) return false;

        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be != crucibleBE || !canReceiveOutput(be) || hasUnownedSpirits()) return false;
        this.crucibleBE = be;
        this.invCatalyst = readHandler(be, "inventory");
        this.invSpirits = readHandler(be, "spiritInventory");
        if (invCatalyst == null || invSpirits == null) return false;
        if (Reflect.getField(be, "recipe").orElse(null) != null) return false;

        // Material lists remain [catalyst, spirit1, spirit2, ...], while the
        // physical placement order is spirits first and catalyst last.
        int matIdx = materials.isEmpty() ? 0 : 1;
        ItemStack catalystToPlace = ItemStack.EMPTY;

        if (!materials.isEmpty()) {
            if (!catalystStockInitialized) {
                catalystStock = materials.get(0).copy();
                catalystStockInitialized = true;
            }
            ItemStack existing = invCatalyst.getStackInSlot(0);
            if (!existing.isEmpty()
                    && !keepsCatalystInSlot(recipeSlots(), existing)) {
                returnCrucibleItem(existing.copy());
                setSlot(invCatalyst, 0, ItemStack.EMPTY);
                existing = ItemStack.EMPTY;
            }
            if (!existing.isEmpty()) {
                // A reusable catalyst can remain in place between operations.
            } else {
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

        if (!activateExpectedRecipe(be, player)) return false;

        be.setChanged();
        armOutput((NativeItemOutput) be);
        this.craftStarted = true;
        RSIntegrationMod.LOGGER.debug("[RSI-Crucible] Craft started with materials for {} at {}",
                recipe.getId(), myPos);
        return true;
    }

    private boolean activateExpectedRecipe(BlockEntity be, ServerPlayer player) {
        if (refreshRecipeSelection(be, recipe)) {
            refreshAccelerators(be, myLevel, myPos);
            return true;
        }
        RSIntegrationMod.LOGGER.warn(
                "[RSI-Crucible] Core rejected recipe {} after material placement at {}",
                recipe.getId(), myPos);
        logRejectedState(be);
        CraftChatNotifier.sendError(player, Component.translatable(
                "rsi.malum_crucible.error.recipe_rejected", recipe.getId().toString()));
        return false;
    }

    /** Malum resolves the active focusing recipe only when core.init() runs. */
    static boolean refreshRecipeSelection(Object crucible, Recipe<?> expected) {
        if (crucible == null || expected == null) return false;
        try {
            Method init = findNoArgMethod(crucible.getClass(), "init");
            if (init == null) return false;
            init.setAccessible(true);
            init.invoke(crucible);

            Field recipeField = findField(crucible.getClass(), "recipe");
            if (recipeField == null) return false;
            recipeField.setAccessible(true);
            Object active = unwrapOptional(recipeField.get(crucible));
            if (sameRecipe(active, expected)) return true;

            // Malum selects the first recipe whose spirit counts are <= the
            // inserted stacks. Modpacks can therefore have a low-cost recipe
            // shadow a higher-cost recipe with the same catalyst and spirit
            // types. Only override that ambiguous choice after Malum's own
            // target-recipe predicates confirm the placed inputs.
            if (!matchesPlacedInputs(crucible, expected)) return false;
            Object selected = Optional.class.isAssignableFrom(recipeField.getType())
                    ? Optional.of(expected) : expected;
            recipeField.set(crucible, selected);
            return sameRecipe(unwrapOptional(recipeField.get(crucible)), expected);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    private static boolean matchesPlacedInputs(Object crucible, Recipe<?> expected)
            throws ReflectiveOperationException {
        IItemHandler catalyst = readHandlerDirect(crucible, "inventory");
        IItemHandler spirits = readHandlerDirect(crucible, "spiritInventory");
        if (catalyst == null || spirits == null || catalyst.getSlots() == 0) return false;

        Method inputMatch = findCompatibleMethod(
                expected.getClass(), "doesInputMatch", ItemStack.class);
        Method spiritMatch = findCompatibleMethod(
                expected.getClass(), "doSpiritsMatch", List.class);
        if (inputMatch == null || spiritMatch == null) return false;

        List<ItemStack> placedSpirits = new ArrayList<>();
        for (int slot = 0; slot < spirits.getSlots(); slot++) {
            ItemStack stack = spirits.getStackInSlot(slot);
            if (!stack.isEmpty()) placedSpirits.add(stack);
        }
        inputMatch.setAccessible(true);
        spiritMatch.setAccessible(true);
        return Boolean.TRUE.equals(inputMatch.invoke(expected, catalyst.getStackInSlot(0)))
                && Boolean.TRUE.equals(spiritMatch.invoke(expected, placedSpirits));
    }

    @Nullable
    private static IItemHandler readHandlerDirect(Object owner, String name)
            throws IllegalAccessException {
        Field field = findField(owner.getClass(), name);
        if (field == null) return null;
        field.setAccessible(true);
        Object value = field.get(owner);
        return value instanceof IItemHandler handler ? handler : null;
    }

    private static boolean sameRecipe(@Nullable Object active, Recipe<?> expected) {
        return active instanceof Recipe<?> activeRecipe
                && (activeRecipe == expected || activeRecipe.getId().equals(expected.getId()));
    }

    @Nullable
    private static Object unwrapOptional(@Nullable Object value) {
        return value instanceof Optional<?> optional ? optional.orElse(null) : value;
    }

    @Nullable
    private static Field findField(Class<?> type, String name) {
        for (Class<?> current = type; current != null && current != Object.class;
             current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // Continue through compatibility subclasses.
            }
        }
        return null;
    }

    @Nullable
    private static Method findCompatibleMethod(
            Class<?> type, String name, Class<?> argumentType) {
        for (Class<?> current = type; current != null && current != Object.class;
             current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (method.getName().equals(name) && method.getParameterCount() == 1
                        && method.getParameterTypes()[0].isAssignableFrom(argumentType)) {
                    return method;
                }
            }
        }
        return null;
    }

    private static Method findNoArgMethod(Class<?> type, String name) {
        for (Class<?> current = type; current != null && current != Object.class;
             current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (method.getName().equals(name) && method.getParameterCount() == 0) return method;
            }
        }
        return null;
    }

    private void logRejectedState(BlockEntity be) {
        Object active = Reflect.getField(be, "recipe").orElse(null);
        String activeDescription;
        if (active instanceof Optional<?> optional) active = optional.orElse(null);
        if (active instanceof Recipe<?> activeRecipe) {
            activeDescription = activeRecipe.getId().toString();
        } else {
            activeDescription = active == null ? "<none>" : active.getClass().getName();
        }
        RSIntegrationMod.LOGGER.warn(
                "[RSI-Crucible] Rejected state: activeRecipe={} catalyst={} spirits={}",
                activeDescription, describeHandler(invCatalyst), describeHandler(invSpirits));
    }

    private static String describeHandler(@Nullable IItemHandler handler) {
        if (handler == null) return "<missing>";
        List<String> stacks = new ArrayList<>();
        for (int i = 0; i < handler.getSlots(); i++) {
            ItemStack stack = handler.getStackInSlot(i);
            if (!stack.isEmpty()) stacks.add(i + "=" + stack.getItem() + "x" + stack.getCount());
        }
        return stacks.isEmpty() ? "<empty>" : String.join(",", stacks);
    }

    /** Mirror Malum's manual crucible interaction after programmatic material placement. */
    static boolean refreshAccelerators(Object crucible, Object level, Object pos) {
        if (crucible == null || level == null || pos == null) return false;
        try {
            Method recalibrate = null;
            // getMethods() includes public default methods declared by Malum's
            // ICatalyzerAccelerationTarget interface.
            for (Method method : crucible.getClass().getMethods()) {
                Class<?>[] parameters = method.getParameterTypes();
                if (method.getName().equals("recalibrateAccelerators")
                        && parameters.length == 2
                        && parameters[0].isInstance(level)
                        && parameters[1].isInstance(pos)) {
                    recalibrate = method;
                    break;
                }
            }
            for (Class<?> current = crucible.getClass();
                 current != null && current != Object.class && recalibrate == null;
                 current = current.getSuperclass()) {
                for (Method method : current.getDeclaredMethods()) {
                    Class<?>[] parameters = method.getParameterTypes();
                    if (method.getName().equals("recalibrateAccelerators")
                            && parameters.length == 2
                            && parameters[0].isInstance(level)
                            && parameters[1].isInstance(pos)) {
                        recalibrate = method;
                        break;
                    }
                }
            }
            if (recalibrate == null) return false;
            recalibrate.setAccessible(true);
            recalibrate.invoke(crucible, level, pos);
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            RSIntegrationMod.LOGGER.debug(
                    "[RSI-Crucible] Accelerator recalibration failed at {}", pos, e);
            return false;
        }
    }

    @Override
    public void bindProduction(TaskOutputReception.Writer writer) {
        production = writer;
    }

    private boolean canReceiveOutput(@Nullable BlockEntity be) {
        return production != null && be != null && !be.isRemoved()
                && MalumReflection.crucibleBEClass.isInstance(be)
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
                if (primary) {
                    primaryReceived += stack.getCount();
                    takeBonus = true;
                }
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
        if (!sameRecipe(Reflect.getField(be, "recipe").orElse(null), recipe)) {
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

    // ── cleanup ───────────────────────────────────────────────────

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        RSIntegrationMod.LOGGER.warn("[RSI-Crucible] Batch failed");
        recoverInputs(be == crucibleBE && !be.isRemoved(), player);
        resetState();
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        recoverInputs(false, player);
        resetState();
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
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
        if (!catalystStock.isEmpty()) {
            recovered.add(catalystStock.copy());
            catalystStock = ItemStack.EMPTY;
        }
        for (ItemStack extra : additionalCatalystStock) recovered.add(extra.copy());
        additionalCatalystStock.clear();
        if (crucibleBE instanceof BlockEntity be) be.setChanged();
        return List.copyOf(recovered);
    }

    @Override
    public void releaseReusableMaterials(@NotNull ServerPlayer player) {
        releaseCatalystSlot(player);
    }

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

    @Override
    public boolean supportsMixedReusableStock(int inputSlot) { return inputSlot == 0 && hasReusableCatalystInput(); }

    @Override
    public boolean acceptReusableStock(int inputSlot, List<ItemStack> stock, ExtractionLedger ledger) {
        if (!supportsMixedReusableStock(inputSlot) || catalystStockInitialized || stock.isEmpty()) return false;
        catalystStock = stock.get(0).copy();
        for (int index = 1; index < stock.size(); index++) additionalCatalystStock.add(stock.get(index).copy());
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
            if (tryReturnCrucibleItem(catalyst.copy(), returnPlayer)) {
                setSlot(invCatalyst, i, ItemStack.EMPTY);
            } else {
                allReturned = false;
            }
        }
        if (!catalystStock.isEmpty()) {
            if (tryReturnCrucibleItem(catalystStock.copy(), returnPlayer)) {
                catalystStock = ItemStack.EMPTY;
            } else {
                allReturned = false;
            }
        }
        var extraIterator = additionalCatalystStock.iterator();
        while (extraIterator.hasNext()) {
            if (tryReturnCrucibleItem(extraIterator.next().copy(), returnPlayer)) extraIterator.remove();
            else allReturned = false;
        }
        if (crucibleBE instanceof BlockEntity be) be.setChanged();
        if (allReturned) {
            catalystStockInitialized = false;
            catalystReturnEndpoint = null;
        }
    }

    private ItemStack takeCatalystFromStock() {
        if (catalystStock.isEmpty() && !additionalCatalystStock.isEmpty()) {
            catalystStock = additionalCatalystStock.remove(0);
        }
        if (catalystStock.isEmpty()) return ItemStack.EMPTY;
        return catalystStock.split(1);
    }

    private boolean hasReusableCatalystInput() {
        return hasReusableCatalystInput(recipeSlots());
    }

    static boolean hasReusableCatalystInput(@Nullable List<IngredientSpec> specs) {
        return specs != null && !specs.isEmpty()
                && specs.get(0).consumption().reusableWithinWorkerBatch();
    }

    private boolean matchesCatalystInput(ItemStack stack) {
        return matchesCatalystInput(recipeSlots(), stack);
    }

    static boolean matchesCatalystInput(@Nullable List<IngredientSpec> specs,
                                        ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        return specs != null && !specs.isEmpty()
                && specs.get(0).ingredient().test(stack);
    }

    static boolean keepsCatalystInSlot(
            @Nullable List<IngredientSpec> specs, ItemStack existing) {
        return hasReusableCatalystInput(specs)
                && matchesCatalystInput(specs, existing);
    }

    @Override
    public BlockPos getMachinePos() {
        return myPos;
    }

    @Override
    public ItemStack getExpectedOutput() {
        // 配方声明用于数量校验，实物由坩埚直接交给任务。
        if (expectedOutput != null && !expectedOutput.isEmpty()) return expectedOutput.copy();
        if (targetOutput != null && !targetOutput.isEmpty()) return targetOutput.copy();
        return recipe == null || myLevel == null ? null : findRecipeOutput(recipe);
    }

    private static ItemStack findRecipeOutput(@Nullable Recipe<?> recipe) {
        if (recipe == null) return ItemStack.EMPTY;
        Field field = findField(recipe.getClass(), "output");
        if (field == null) return ItemStack.EMPTY;
        try {
            field.setAccessible(true);
            Object value = field.get(recipe);
            return value instanceof ItemStack stack && !stack.isEmpty()
                    ? stack.copy() : ItemStack.EMPTY;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return ItemStack.EMPTY;
        }
    }

    // ── helpers ───────────────────────────────────────────────────

    private static IItemHandler readHandler(Object be, String fieldName) {
        return Reflect.getField(be, fieldName)
                .filter(IItemHandler.class::isInstance)
                .map(IItemHandler.class::cast)
                .orElse(null);
    }

    private static void setSlot(IItemHandler handler, int slot, ItemStack stack) {
        try {
            handler.getClass().getMethod("setStackInSlot", int.class, ItemStack.class)
                    .invoke(handler, slot, stack.copy());
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.debug("[RSI-Crucible] setSlot failed", e);
        }
    }

    static void placePreparedInputs(IItemHandler spiritHandler,
                                    List<ItemStack> spiritStacks,
                                    IItemHandler catalystHandler,
                                    ItemStack catalystStack) {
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
                // 增产可能使预载批次提前达标，共享账本下也要返还尚未消耗的精魂。
                // 无法交付时保留槽位实物，避免离线清理直接丢失材料。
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
        return installedInputs.stream().anyMatch(input ->
                input.handler() == invSpirits && input.slot() == slot && input.stack() == stack);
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
        final List<ItemStack> recovered = new ArrayList<>(uninstalledInputs);
        if (machinePresent) {
            for (InstalledInput input : installedInputs) {
                ItemStack actual = input.handler().getStackInSlot(input.slot());
                if (actual.isEmpty() || actual != input.stack()) continue;
                setSlot(input.handler(), input.slot(), ItemStack.EMPTY);
                if (input.handler().getStackInSlot(input.slot()).isEmpty()) recovered.add(actual);
            }
            ((BlockEntity) crucibleBE).setChanged();
        }
        if (!catalystStock.isEmpty()) {
            recovered.add(catalystStock.copy());
            catalystStock = ItemStack.EMPTY;
        }
        for (ItemStack extra : additionalCatalystStock) recovered.add(extra.copy());
        additionalCatalystStock.clear();
        if (usingSharedLedger) {
            recordFailureRecoveredInputs(recovered);
        } else {
            recordFailureRecoveredInputs(recovered);
            for (ItemStack stack : recovered) tryReturnCrucibleItem(stack, returnPlayer != null ? returnPlayer : player);
        }
    }

    /** Remove templates placed before commit without minting refunds. */
    private void clearUncommittedPlacements() {
        // Shared-ledger callers have already committed the physical extraction
        // before invoking startPreparedOperation. Leave slots intact so the
        // terminal cleanup can recover and audit the exact stacks.
        if (usingSharedLedger) return;
        if (invCatalyst != null) {
            for (int i = 0; i < invCatalyst.getSlots(); i++) {
                setSlot(invCatalyst, i, ItemStack.EMPTY);
            }
        }
        if (invSpirits != null) {
            for (int i = 0; i < invSpirits.getSlots(); i++) {
                setSlot(invSpirits, i, ItemStack.EMPTY);
            }
        }
        catalystStock = ItemStack.EMPTY;
        additionalCatalystStock.clear();
        catalystStockInitialized = false;
        if (crucibleBE instanceof BlockEntity be) be.setChanged();
    }

    private void returnCrucibleItem(ItemStack stack) {
        tryReturnCrucibleItem(stack, player);
    }

    private boolean tryReturnCrucibleItem(ItemStack stack,
                                          @Nullable ServerPlayer returnPlayer) {
        if (stack.isEmpty()) return true;
        CraftStorageEndpoint endpoint = storageEndpoint();
        if (endpoint == null) endpoint = catalystReturnEndpoint;
        if (endpoint == null && returnPlayer != null) {
            endpoint = CraftEndpointSelection.resolveEndpointForCraft(
                    returnPlayer, myLevel.dimension(), myPos).orElse(null);
        }
        if (endpoint != null && returnPlayer != null) {
            var writeback = CraftStorageEndpoint.insertInternal(endpoint, returnPlayer, stack, false);
            ItemStack leftover = writeback.remainder().orElse(ItemStack.EMPTY);
            if (writeback.remainder().isEmpty()) {
                RSIntegrationMod.LOGGER.error("[RSI-Malum] 入库结果不确定，不重复返还：{}", stack);
            }
            if (!leftover.isEmpty()) {
                PlayerUtils.safeGiveToStorage(returnPlayer, leftover, null);
            }
            return true;
        } else if (returnPlayer != null) {
            PlayerUtils.safeGiveToStorage(returnPlayer, stack.copy(), null);
            return true;
        }
        return false;
    }

    private ItemStack extractFromRS(ServerPlayer player, Ingredient ingredient,
                                    int count, ExtractionLedger ledger, boolean useShared) {
        CraftStorageEndpoint endpoint = storageEndpoint();
        if (endpoint == null) {
            endpoint = CraftEndpointSelection.resolveEndpointForCraft(
                    player, myLevel.dimension(), myPos).orElse(null);
        }
        return endpoint == null ? ItemStack.EMPTY
                : ledger.reserveFromEndpoint(ingredient, count, endpoint, player);
    }

    // ── plan warnings ─────────────────────────────────────────────

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                               @Nullable ResourceLocation dim,
                                               @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        if (!MalumReflection.isAvailable()) return warnings;

        // Spirit requirements
        List<?> spirits = null;
        try {
            Field f = recipe.getClass().getDeclaredField("spirits");
            f.setAccessible(true);
            spirits = (List<?>) f.get(recipe);
        } catch (Exception e) { /* no spirit field */ }
        if (spirits != null && !spirits.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (Object swc : spirits) {
                try {
                    Object type = Reflect.getField(swc, "type").orElse(null);
                    if (type != null) {
                        String name = type.toString();
                        // Extract spirit name from identifier
                        if (name.contains(":")) {
                            String[] parts = name.split(":");
                            name = parts[parts.length - 1].replace("_", " ");
                        }
                        int count = Reflect.getIntField(swc, "count").orElse(0);
                        names.add(count + "x " + name);
                    }
                } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI-Crucible] spirit probe failed", e); }
            }
            if (!names.isEmpty()) {
                warnings.add(SharedText.SPIRIT_REQUIRED.text(String.join(", ", names)));
            }
        }

        // Check spirit slot count if crucible is bound
        if (pos != null && MalumReflection.crucibleBEClass != null) {
            ServerLevel level = null;
            if (dim != null) {
                ResourceKey<Level> key =
                        ResourceKey.create(
                                Registries.DIMENSION, dim);
                level = player.getServer().getLevel(key);
            } else {
                level = player.serverLevel();
            }
            if (level != null) {
                BlockEntity be = level.getBlockEntity(pos);
                if (be != null && MalumReflection.crucibleBEClass.isInstance(be)) {
                    IItemHandler spiritInv = readHandler(be, "spiritInventory");
                    if (spiritInv != null && spirits != null && spirits.size() > spiritInv.getSlots()) {
                        warnings.add(Component.translatable(
                                "rsi.malum_crucible.warn.spirit_slots_insufficient",
                                spiritInv.getSlots(), spirits.size()));
                    }
                }
            }
        }

        return warnings;
    }

    /**
     * Scan up to 2 blocks away for a SpiritCrucibleCoreBlockEntity.
     * The Spirit Crucible is a Lodestone multi-block; the player may
     * have shift+clicked a component block instead of the core.
     */
    private static BlockPos findCrucibleCore(Level level, BlockPos pos) {
        if (!MalumReflection.isAvailable()) return null;
        int r = 2;
        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    BlockPos scan = pos.offset(dx, dy, dz);
                    BlockEntity be = level.getBlockEntity(scan);
                    if (be != null && MalumReflection.crucibleBEClass.isInstance(be)) return scan;
                }
            }
        }
        return null;
    }
}
