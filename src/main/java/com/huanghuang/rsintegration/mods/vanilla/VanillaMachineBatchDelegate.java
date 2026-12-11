package com.huanghuang.rsintegration.mods.vanilla;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.service.MachineSlotOwnershipPolicy;
import com.huanghuang.rsintegration.crafting.service.ReceivingMachineDelegate;
import com.huanghuang.rsintegration.crafting.support.CraftingText;
import com.huanghuang.rsintegration.mixin.minecraft.accessor.AbstractFurnaceAccessor;
import com.huanghuang.rsintegration.recipe.CampfireRecipeSupport;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.registries.ForgeRegistries;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class VanillaMachineBatchDelegate extends ReceivingMachineDelegate {

    /** 切石机、锻造台这类没有处理时间的虚拟机器，一次派发最多完成的操作数。 */
    private static final int VIRTUAL_INSTANT_BATCH = 64;
    private static final MethodHandle LIT_TIME = Reflect.getterHandle(
            AbstractFurnaceBlockEntity.class, "litTime", "f_58316_");

    private enum MachineKind { FURNACE, CAMPFIRE, VIRTUAL }

    private ServerPlayer player;
    private ServerLevel myLevel;
    private ResourceKey<Level> myDim;
    private BlockPos myPos;
    private Recipe<?> recipe;
    private ItemStack pendingResult;
    private boolean craftDone;
    @Nullable private String startFailureDetail;
    private boolean rejectedBeforeInput;

    private AbstractFurnaceBlockEntity furnaceBE;
    private MachineKind kind;
    private boolean furnaceInventoryLease;
    private ItemStack baselineFurnaceFuel = ItemStack.EMPTY;
    private ItemStack suppliedFurnaceInput = ItemStack.EMPTY;
    private int suppliedFurnaceInputCount;
    private ItemStack suppliedFurnaceFuel = ItemStack.EMPTY;
    private int suppliedFurnaceFuelCount;
    /** 预留前选出的批量，不用于判断完成。 */
    private int plannedFurnaceOperations = 1;
    private int activeFurnaceOperations = 1;
    private int receptionIdleTicks;
    private long lastReceptionIdleTick = Long.MIN_VALUE;

    /** 当前虚拟批次已经预留并提交的逻辑操作数。 */
    private int activeVirtualOperations = 1;
    /** 当前虚拟批次的整批产物；每个栈不超过物品最大堆叠。 */
    private final List<ItemStack> pendingVirtualResults = new ArrayList<>();

    private CampfireBlockEntity campfireBE;
    private CampfireCookingOperation campfireOperation;

    // ── Output reception ──────────────────────────────────────────

    @Override
    public boolean acceptsFixedOutput() {
        if (kind == MachineKind.CAMPFIRE) return campfireBE instanceof CampfireCookingOperation.Access;
        if (kind != MachineKind.FURNACE || !(furnaceBE instanceof AbstractFurnaceAccessor)
                || recipe == null || myLevel == null
                || BrickFurnaceCompat.isBrickFurnace(furnaceBE)) return false;
        Class<?> type = recipe.getClass();
        return (type == SmeltingRecipe.class || type == BlastingRecipe.class
                || type == SmokingRecipe.class) && !computeResult().isEmpty();
    }

    @Override
    protected boolean supportsNetworkOutputReception() {
        return kind == MachineKind.FURNACE && acceptsFixedOutput();
    }

    private void prepareFurnaceOutputBatch() {
        if (!acceptsFixedOutput()) return;
        receptionIdleTicks = 0;
        lastReceptionIdleTick = Long.MIN_VALUE;
        ItemStack result = computeResult();
        long amount = (long) result.getCount() * activeFurnaceOperations;
        prepareOutputBatch(List.of(new TaskOutputReception.Demand("vanilla:primary",
                TaskOutputReception.resource(result), amount, amount)));
    }

    private void activateFurnaceOutput() {
        if (production == null) return;
        production.activate();
        if (outputBatch() != null && furnaceBE instanceof FurnaceOutputHook hook) {
            hook.rsi$setAfterCooking(this::collectFurnaceOutput);
        }
    }

    private void transferAvailable(ServerLevel playerLevel) {
        if (outputBatch() == null || outputBatch().closed()) return;
        if (isSameLoadedFurnace(resolveMachineLevel(playerLevel))) collectFurnaceOutput();
    }

    private boolean receivedAndPhysicallyIdle(AbstractFurnaceBlockEntity current) {
        boolean idle = current == furnaceBE && current.getItem(0).isEmpty()
                && current instanceof AbstractFurnaceAccessor timer
                && timer.rsi$getCookingProgress() <= 0;
        long tick = myLevel.getGameTime();
        if (!idle) receptionIdleTicks = 0;
        else if (tick != lastReceptionIdleTick) receptionIdleTicks = Math.min(2, receptionIdleTicks + 1);
        lastReceptionIdleTick = tick;
        return outputBatch() != null && outputBatch().complete() && receptionIdleTicks >= 2;
    }

    // ── Validation & init ─────────────────────────────────────────

    @Override
    public boolean acceptsMachineWithoutBlockEntity(ServerLevel level, BlockPos pos) {
        ResourceLocation blockId = ForgeRegistries.BLOCKS.getKey(level.getBlockState(pos).getBlock());
        if (blockId == null) return false;
        String path = blockId.getPath();
        return path.contains("stonecutter") || path.contains("smithing_table") || path.contains("campfire");
    }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        this.player = player;
        this.myPos = pos;
        this.startFailureDetail = null;
        this.rejectedBeforeInput = false;
        resetFurnaceOwnership();
        this.furnaceBE = null;
        this.plannedFurnaceOperations = 1;
        this.activeFurnaceOperations = 1;
        clearVirtualOutput();

        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (level == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.dim_not_found"));
            return false;
        }
        if (!level.hasChunkAt(pos)) return false;

        this.myLevel = level;
        this.myDim = level.dimension();

        Recipe<?> found = level.getRecipeManager().byKey(recipeId).orElse(null);
        // CraftTweaker wraps vanilla recipes with IDs like crafttweaker:minecraft.<path>
        if (found == null && "crafttweaker".equals(recipeId.getNamespace())) {
            String path = recipeId.getPath();
            int dot = path.indexOf('.');
            if (dot > 0) {
                found = level.getRecipeManager().byKey(
                        new ResourceLocation(path.substring(0, dot), path.substring(dot + 1))).orElse(null);
            }
        }
        if (found == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
            return false;
        }
        this.recipe = found;

        BlockEntity be = level.getBlockEntity(pos);
        if (be == null) {
            var block = level.getBlockState(pos).getBlock();
            String blockId = String.valueOf(ForgeRegistries.BLOCKS.getKey(block));
            if (blockId.contains("smithing_table") || blockId.contains("campfire") || blockId.contains("stonecutter")
                    || (recipe instanceof AbstractCookingRecipe && CookingMachineFamily.fromRecipe(recipe).matches(block))) {
                this.kind = MachineKind.VIRTUAL;
                return true;
            }
            return false;
        }
        if (be instanceof AbstractFurnaceBlockEntity fbe) {
            if (!(recipe instanceof AbstractCookingRecipe)) {
                this.kind = MachineKind.VIRTUAL;
                return true;
            }
            CookingMachineFamily expectedFamily = CookingMachineFamily.fromRecipe(recipe);
            CookingMachineFamily actualFamily = CookingMachineFamily.fromBlock(level.getBlockState(pos).getBlock());
            if (expectedFamily == CookingMachineFamily.UNKNOWN || expectedFamily != actualFamily) {
                RsiCore.LOGGER.debug("[RSI-Vanilla] Cooking family mismatch: recipe={} expected={} actual={} at {}",
                        recipe.getId(), expectedFamily, actualFamily, myPos);
                return false;
            }
            BrickFurnaceCompat.Eligibility brickEligibility = BrickFurnaceCompat.canExecute(be, recipe);
            if (!brickEligibility.allowed()) {
                RsiCore.LOGGER.debug("[RSI-BrickFurnace] Rejected recipe {} at {}: {}",
                        recipe.getId(), myPos, brickEligibility.detail());
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.brickfurnace.error.recipe_rejected", brickEligibility.detail()));
                return false;
            }
            if (!fbe.getItem(0).isEmpty()) return false;
            this.furnaceBE = fbe;
            this.kind = MachineKind.FURNACE;
            return true;
        }
        if (be instanceof CampfireBlockEntity campfire) {
            if (!(recipe instanceof CampfireCookingRecipe)) {
                this.kind = MachineKind.VIRTUAL;
                return true;
            }
            if (!(campfire instanceof CampfireCookingOperation.Access)) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.vanilla.error.campfire_unavailable"));
                return false;
            }
            if (CampfireCookingOperation.freeSlot(campfire) < 0) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.vanilla.error.campfire_full"));
                return false;
            }
            this.campfireBE = campfire;
            this.kind = MachineKind.CAMPFIRE;
            return true;
        }
        this.kind = MachineKind.VIRTUAL;
        return true;
    }

    // ── Start entry points ────────────────────────────────────────

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        this.ledger = materialAccess().newLedger();
        this.usingSharedLedger = false;
        return beginSingleOperation(player);
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player, ExtractionLedger sharedLedger) {
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        return beginSingleOperation(player);
    }

    private boolean beginSingleOperation(ServerPlayer player) {
        this.player = player;
        ensureStorageEndpoint(player);
        if (!usingSharedLedger) this.ledger.setStorageEndpoint(storageEndpoint());
        this.craftDone = false;
        if (kind == MachineKind.FURNACE) return tryStartFurnace(player);
        if (kind == MachineKind.CAMPFIRE) return tryStartCampfire(player);
        return tryStartVirtual(player);
    }

    @Override
    public boolean startBufferedOperation(@NotNull ServerPlayer player,
                                          @NotNull InputBufferPlan plan,
                                          @NotNull ExtractionLedger sharedLedger) {
        if (!supportsInputBuffer() || plan == null || !plan.enabled()
                || plan.inputs().size() != 1 || plan.inputs().get(0).slot() != 0) return false;
        InputBufferPlan.InputSlot input = plan.inputs().get(0);
        if (input.stack().isEmpty() || input.perOperation() != 1
                || input.stack().getCount() != plan.operations()) return false;
        InputBufferPlan expected = inputBufferPlan(plan.operations());
        if (!expected.enabled() || expected.operations() != plan.operations()) return false;
        this.plannedFurnaceOperations = plan.operations();
        this.activeFurnaceOperations = plan.operations();
        initSharedStart(player, sharedLedger);
        boolean started = tryStartFurnaceWithMaterials(List.of(input.stack()));
        if (started) {
            ExpectedProduction expectedProduction = getExpectedProduction();
            RsiCore.LOGGER.info("[RSI-Vanilla] buffered furnace start recipe={} pos={} operations={} input={} expectedOutput={}",
                    recipe == null ? "<null>" : recipe.getId(), myPos,
                    activeFurnaceOperations, input.stack().getCount(),
                    expectedProduction == null ? 0 : expectedProduction.count());
        }
        return started;
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player,
                                          List<ItemStack> materials,
                                          ExtractionLedger sharedLedger) {
        rejectedBeforeInput = false;
        initSharedStart(player, sharedLedger);
        int injectedOperations = Math.max(1, furnaceOperationsFromMaterials(materials));
        this.plannedFurnaceOperations = injectedOperations;
        this.activeFurnaceOperations = injectedOperations;
        RsiCore.LOGGER.info("[RSI-Vanilla] furnace legacy start recipe={} operations={} input={}",
                recipe == null ? "<null>" : recipe.getId(), activeFurnaceOperations,
                materials.isEmpty() ? 0 : materials.get(0).getCount());

        if (kind == MachineKind.FURNACE) return tryStartFurnaceWithMaterials(materials);
        if (kind == MachineKind.CAMPFIRE) return tryStartCampfireWithMaterials(materials);

        this.activeVirtualOperations = injectedOperations;
        ItemStack singleResult = assembleVirtualResult(materials, activeVirtualOperations);
        if (singleResult.isEmpty()) {
            rejectedBeforeInput = true;
            return false;
        }
        this.pendingResult = singleResult.copy();
        stageVirtualResults(singleResult, activeVirtualOperations);
        this.craftDone = true;
        return true;
    }

    // ── Planning & input buffer contract ──────────────────────────

    @Override public MaterialPlan materialPlan() { return MaterialPlan.graphSlots(recipeSlots()); }

    List<IngredientSpec> recipeSlots() {
        List<IngredientSpec> specs = RecipeIngredients.extractIngredientSpecs(recipe);
        return recipe instanceof SmithingTransformRecipe smithing
                ? SmithingRecipeHandler.requireDemandedOutputTag(smithing, specs, targetOutput) : specs;
    }

    @Override public BatchConcurrencyCapabilities concurrencyCapabilities() { return BatchConcurrencyCapabilities.machineSlot(); }

    @Override
    public int prepareFlatBatch(int remainingOperations) {
        if (kind == MachineKind.VIRTUAL) {
            if (remainingOperations <= 0) return 0;
            activeVirtualOperations = Math.min(VIRTUAL_INSTANT_BATCH, remainingOperations);
            return activeVirtualOperations;
        }
        if (!supportsInputBuffer()) {
            plannedFurnaceOperations = 1;
            return remainingOperations > 0 ? 1 : 0;
        }
        int batch = inputBufferContract().plan(remainingOperations).operations();
        plannedFurnaceOperations = Math.max(1, batch);
        return batch;
    }

    @Override
    public void prepareGraphBatch(int executions) {
        if (kind == MachineKind.VIRTUAL) {
            activeVirtualOperations = Math.min(VIRTUAL_INSTANT_BATCH, Math.max(1, executions));
        } else {
            plannedFurnaceOperations = Math.max(1, executions);
        }
    }

    @Override
    public int preferredParallelBatchSize(int totalOperations, int workerCount) {
        if (kind != MachineKind.VIRTUAL && !supportsInputBuffer()) return 1;
        int limit = kind == MachineKind.VIRTUAL ? VIRTUAL_INSTANT_BATCH : inputBufferOperationLimit();
        int workers = Math.max(1, workerCount);
        return Math.min(limit, Math.max(1, (totalOperations + workers - 1) / workers));
    }

    @Override
    public int flatBatchOperationLimit(int configuredLimit) {
        int base = Math.max(1, configuredLimit);
        if (kind == MachineKind.VIRTUAL) return Math.max(base, VIRTUAL_INSTANT_BATCH);
        return supportsInputBuffer() ? Math.max(base, inputBufferOperationLimit()) : base;
    }

    @Override public boolean expandsFlatBatchOperationLimit() { return kind == MachineKind.VIRTUAL || supportsInputBuffer(); }

    @Override
    public boolean supportsInputBuffer() {
        if (kind != MachineKind.FURNACE || furnaceBE == null || recipe == null || myLevel == null) return false;
        ResourceLocation blockId = ForgeRegistries.BLOCKS.getKey(myLevel.getBlockState(myPos).getBlock());
        boolean brickFurnace = BrickFurnaceCompat.isBrickFurnace(furnaceBE);
        if (!supportsFurnaceBufferTarget(blockId, brickFurnace)) return false;
        return brickFurnace
                ? configOr(RSIntegrationConfig.ENABLE_BRICK_FURNACE_INPUT_BUFFER, true)
                    && BrickFurnaceCompat.canExecute(furnaceBE, recipe).allowed()
                : configOr(RSIntegrationConfig.ENABLE_VANILLA_FURNACE_INPUT_BUFFER, true);
    }

    static boolean supportsFurnaceBufferTarget(ResourceLocation blockId, boolean brickFurnace) {
        return blockId != null && (brickFurnace ? "brickfurnace" : "minecraft").equals(blockId.getNamespace());
    }

    @Override
    public InputBufferContract inputBufferContract() {
        if (!supportsInputBuffer()) return InputBufferContract.none();
        List<Ingredient> ingredients = recipe.getIngredients();
        ItemStack result = computeResult();
        if (ingredients.isEmpty() || ingredients.get(0).isEmpty() || result.isEmpty()) return InputBufferContract.none();
        ItemStack prototype = Arrays.stream(ingredients.get(0).getItems())
                .filter(stack -> stack != null && !stack.isEmpty())
                .findFirst().map(ItemStack::copy).orElse(ItemStack.EMPTY);
        if (prototype.isEmpty()) return InputBufferContract.none();
        return new InputBufferContract(inputBufferOperationLimit(),
                List.of(new InputBufferContract.InputSlot("slot:0", 0, prototype, 1,
                        furnaceInputCapacity(ingredients.get(0)), InputConsumption.consumed())),
                outputContract().ports());
    }

    @Override public InputBufferPlan inputBufferPlan(int requestedOperations) { return inputBufferContract().plan(requestedOperations); }

    private int inputBufferOperationLimit() {
        if (recipe == null || furnaceBE == null) return 1;
        List<Ingredient> ingredients = recipe.getIngredients();
        ItemStack result = computeResult();
        if (ingredients.isEmpty() || result.isEmpty()) return 1;
        int inputCapacity = furnaceInputCapacity(ingredients.get(0));
        int outputCapacity = result.getCount() <= 0 ? 1
                : Math.min(result.getMaxStackSize(), furnaceBE.getMaxStackSize()) / result.getCount();
        int limit = BrickFurnaceCompat.isBrickFurnace(furnaceBE)
                ? configOr(RSIntegrationConfig.BRICK_FURNACE_INPUT_BUFFER_LIMIT, 64)
                : configOr(RSIntegrationConfig.VANILLA_FURNACE_INPUT_BUFFER_LIMIT, 64);
        return safeFurnaceBufferOperations(Integer.MAX_VALUE, limit, inputCapacity, outputCapacity, 1);
    }

    static int furnaceOperationsFromMaterials(List<ItemStack> materials) {
        if (materials == null || materials.isEmpty()) return 1;
        ItemStack input = materials.get(0);
        return input == null || input.isEmpty() ? 1 : Math.max(1, input.getCount());
    }

    private int furnaceInputCapacity(Ingredient ingredient) {
        int machineLimit = furnaceBE == null ? 64 : furnaceBE.getMaxStackSize();
        return Arrays.stream(ingredient.getItems())
                .filter(stack -> stack != null && !stack.isEmpty())
                .mapToInt(stack -> Math.min(stack.getMaxStackSize(), machineLimit))
                .min().orElse(1);
    }

    static int safeFurnaceBufferOperations(int requested, int configuredLimit,
                                           int inputCapacity, int outputOperationCapacity,
                                           int operationsPerCycle) {
        if (requested <= 0 || configuredLimit <= 0 || inputCapacity <= 0
                || outputOperationCapacity <= 0 || operationsPerCycle <= 0) return 0;
        return Math.min(requested, Math.min(configuredLimit, Math.min(inputCapacity, outputOperationCapacity)));
    }

    private static <T> T configOr(ForgeConfigSpec.ConfigValue<T> value, T fallback) {
        try {
            return value.get();
        } catch (IllegalStateException | NullPointerException ignored) {
            return fallback;
        }
    }

    /** 把单次产物按批次数量摊成整批产物；每个栈不超过物品最大堆叠。 */
    private void stageVirtualResults(ItemStack singleResult, int operations) {
        pendingVirtualResults.clear();
        pendingVirtualResults.addAll(splitBatchStacks(singleResult, operations));
    }

    /** 把整批产物按最大堆叠拆成若干栈，供虚拟机器一次交付。 */
    static List<ItemStack> splitBatchStacks(ItemStack singleResult, int operations) {
        List<ItemStack> stacks = new ArrayList<>();
        if (singleResult == null || singleResult.isEmpty() || operations <= 0) return stacks;
        long total = (long) singleResult.getCount() * operations;
        int stackLimit = Math.max(1, singleResult.getMaxStackSize());
        while (total > 0) {
            int amount = (int) Math.min(stackLimit, total);
            stacks.add(singleResult.copyWithCount(amount));
            total -= amount;
        }
        return stacks;
    }

    // ── FURNACE path ──────────────────────────────────────────────

    private boolean tryStartFurnace(ServerPlayer player) {
        List<Ingredient> ingredients = recipe.getIngredients();
        if (ingredients.isEmpty()) return false;
        Ingredient input = ingredients.get(0);
        ItemStack inputTemplate = ItemStack.EMPTY;
        if (!input.isEmpty()) {
            inputTemplate = reserveSingleInput(player, input);
            if (inputTemplate.isEmpty()) return false;
        }
        if (!acquireFurnaceInventory() || !commitPrivateLedger(player, true)) return false;
        prepareFurnaceOutputBatch();
        return placeAndStartFurnace(inputTemplate, !usingSharedLedger);
    }

    private boolean tryStartFurnaceWithMaterials(List<ItemStack> materials) {
        rejectedBeforeInput = false;
        if (materials.isEmpty()) return false;
        if (!acquireFurnaceInventory()) return rejectBeforeFurnaceInput();
        prepareFurnaceOutputBatch();
        if (!furnaceInputAvailable()) {
            resetFurnaceOwnership();
            return rejectBeforeFurnaceInput();
        }
        return placeAndStartFurnace(materials.get(0), false);
    }

    private boolean placeAndStartFurnace(ItemStack input, boolean refundInputOnFuelFailure) {
        if (!input.isEmpty()) {
            furnaceBE.setItem(0, input.copy());
            recordFurnaceInput(input);
            BrickFurnaceCompat.invalidateRecipeCache(furnaceBE);
        }
        if (!ensureFuel(player, activeFurnaceOperations)) {
            removeOwnedFurnaceInput(refundInputOnFuelFailure);
            refundLeftoverFuel();
            resetFurnaceOwnership();
            CraftChatNotifier.sendError(player, Component.translatable("rsi.vanilla.error.no_fuel"));
            return false;
        }
        activateFurnaceOutput();
        syncFurnaceBlock(furnaceBE);
        markCraftStarted();
        return true;
    }

    private boolean rejectBeforeFurnaceInput() {
        startFailureDetail = "发料前炉输入槽已被占用或机器已更换";
        rejectedBeforeInput = true;
        return false;
    }

    @Override public boolean rejectedStartLeavesInputsUntouched() { return rejectedBeforeInput; }

    @Nullable @Override public String lastStartFailureDetail() { return startFailureDetail; }

    private boolean ensureFuel(ServerPlayer player, int operations) {
        boolean ready = tryEnsureFuel(player, operations);
        startFailureDetail = ready ? null
                : "熔炉燃料检查或补充失败（操作数=" + operations + "，配方=" + recipe.getId()
                + "）；请检查燃料库存、燃料槽及存储网络访问。";
        return ready;
    }

    private boolean tryEnsureFuel(ServerPlayer player, int operations) {
        int cookingTime = recipe instanceof AbstractCookingRecipe acr
                ? BrickFurnaceCompat.effectiveCookTicks(furnaceBE, acr) : 200;
        long requestedCook = (long) cookingTime * Math.max(1, operations);
        int remainingCook = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, requestedCook - readLitTime(furnaceBE)));
        if (remainingCook == 0) return true;

        ItemStack existing = furnaceBE.getItem(1);
        if (!existing.isEmpty()) {
            int singleBurn = BrickFurnaceCompat.effectiveBurnTicks(furnaceBE, existing, fuelRecipeType());
            if (singleBurn <= 0) return false;
            int needed = VanillaFurnaceFuelPolicy.requiredAmount(remainingCook, singleBurn);
            if (needed > Math.min(existing.getMaxStackSize(), furnaceBE.getMaxStackSize())) return false;
            if (existing.getCount() >= needed) return true;
            if (!hasStorageAccess()) return false;
            ItemStack extra = extractExactFuel(existing, needed - existing.getCount());
            if (extra.isEmpty()) return false;
            ItemStack merged = existing.copy();
            merged.grow(extra.getCount());
            furnaceBE.setItem(1, merged);
            recordFurnaceFuel(extra);
            return true;
        }

        var endpoint = storageEndpoint();
        if (endpoint == null) return false;
        var snapshot = materialAccess().snapshot(player, endpoint).snapshot().orElse(null);
        if (snapshot == null) return false;
        List<ItemStack> candidates = new ArrayList<>();
        for (var entry : snapshot.items()) {
            ItemStack candidate = entry.stack();
            candidate.setCount((int) Math.min(entry.amount(),
                    Math.min(candidate.getMaxStackSize(), furnaceBE.getMaxStackSize())));
            candidates.add(candidate);
        }
        VanillaFurnaceFuelPolicy.Selection selection = VanillaFurnaceFuelPolicy.select(
                candidates, RSIntegrationConfig.VANILLA_FURNACE_FUEL_PRIORITY.get(),
                remainingCook,
                stack -> BrickFurnaceCompat.effectiveBurnTicks(furnaceBE, stack, fuelRecipeType()));
        return selection != null && !selection.partial() && supplyFuel(player, selection.fuel(), selection.amount());
    }

    private static int readLitTime(@Nullable AbstractFurnaceBlockEntity furnace) {
        return furnace == null ? 0 : Math.max(0, Reflect.readInt(LIT_TIME, furnace, 0));
    }

    private boolean refillFuelWhileWorking(AbstractFurnaceBlockEntity current) {
        if (player == null || current == null || current.getItem(0).isEmpty() || readLitTime(current) > 0) return true;
        boolean ready = ensureFuel(player, Math.max(1, current.getItem(0).getCount()));
        if (ready) syncFurnaceBlock(current);
        else warnOnce("fuel-empty", "[RSI-Vanilla] Furnace fuel exhausted while inputs remain at {}", myPos);
        return ready;
    }

    private RecipeType<?> fuelRecipeType() {
        return switch (CookingMachineFamily.fromRecipe(recipe)) {
            case BLAST_FURNACE -> RecipeType.BLASTING;
            case SMOKER -> RecipeType.SMOKING;
            default -> RecipeType.SMELTING;
        };
    }

    private boolean supplyFuel(ServerPlayer player, ItemStack fuelType, int amount) {
        ItemStack extracted = extractExactFuel(fuelType, amount);
        if (extracted.isEmpty()) return false;
        furnaceBE.setItem(1, extracted.copy());
        recordFurnaceFuel(extracted);
        player.displayClientMessage(Component.translatable("rsi.vanilla.info.fuel_supplied", extracted.getCount()), true);
        return true;
    }

    private ItemStack extractExactFuel(ItemStack fuelType, int amount) {
        ItemStack extracted = extractExactFromStorage(player, fuelType.copyWithCount(1), amount, false);
        if (extracted.getCount() == amount) return extracted;
        if (!extracted.isEmpty()) refundMaterial(player, extracted);
        return ItemStack.EMPTY;
    }

    private void refundLeftoverFuel() {
        if (furnaceBE == null || !furnaceInventoryLease) return;
        ItemStack fuel = furnaceBE.getItem(1);
        if (fuel.isEmpty() || BrickFurnaceCompat.effectiveBurnTicks(furnaceBE, fuel, fuelRecipeType()) <= 0) return;
        int refundable = MachineSlotOwnershipPolicy.removableAddedCount(
                baselineFurnaceFuel, suppliedFurnaceFuel, suppliedFurnaceFuelCount, fuel);
        if (refundable <= 0) return;
        ItemStack refund = takeFromFurnaceSlot(1, refundable);
        furnaceBE.setChanged();
        returnPhysicalItem(player, refund);
        suppliedFurnaceFuelCount = Math.max(0, suppliedFurnaceFuelCount - refundable);
    }

    private boolean acquireFurnaceInventory() {
        if (furnaceInventoryLease || !furnaceInputAvailable()) return false;
        ItemStack priorOutput = furnaceBE.getItem(2).copy();
        if (!priorOutput.isEmpty()) {
            furnaceBE.setItem(2, ItemStack.EMPTY);
            furnaceBE.setChanged();
            returnPhysicalItem(player, priorOutput);
        }
        if (!furnaceInputAvailable() || !furnaceBE.getItem(2).isEmpty()) return false;
        baselineFurnaceFuel = furnaceBE.getItem(1).copy();
        suppliedFurnaceInput = ItemStack.EMPTY;
        suppliedFurnaceInputCount = 0;
        suppliedFurnaceFuel = ItemStack.EMPTY;
        suppliedFurnaceFuelCount = 0;
        furnaceInventoryLease = true;
        return true;
    }

    private boolean isSameLoadedFurnace(@Nullable ServerLevel level) {
        return furnaceBE != null && !furnaceBE.isRemoved() && level != null && myPos != null
                && level.hasChunkAt(myPos) && level.getBlockEntity(myPos) == furnaceBE;
    }

    private boolean furnaceInputAvailable() {
        return isSameLoadedFurnace(myLevel) && furnaceBE.getItem(0).isEmpty();
    }

    private void recordFurnaceInput(ItemStack input) {
        if (!furnaceInventoryLease || input.isEmpty()) return;
        suppliedFurnaceInput = input.copyWithCount(1);
        suppliedFurnaceInputCount += input.getCount();
    }

    private void recordFurnaceFuel(ItemStack fuel) {
        if (!furnaceInventoryLease || fuel.isEmpty()) return;
        if (!suppliedFurnaceFuel.isEmpty() && !ItemStack.isSameItemSameTags(suppliedFurnaceFuel, fuel)) {
            throw new IllegalStateException("Furnace fuel ownership type changed");
        }
        suppliedFurnaceFuel = fuel.copyWithCount(1);
        suppliedFurnaceFuelCount += fuel.getCount();
    }

    private ItemStack removeOwnedFurnaceInput(boolean refund) {
        if (furnaceBE == null || !furnaceInventoryLease) return ItemStack.EMPTY;
        int removable = MachineSlotOwnershipPolicy.removableAddedCount(
                ItemStack.EMPTY, suppliedFurnaceInput, suppliedFurnaceInputCount, furnaceBE.getItem(0));
        if (removable <= 0) return ItemStack.EMPTY;
        ItemStack removed = takeFromFurnaceSlot(0, removable);
        suppliedFurnaceInputCount = Math.max(0, suppliedFurnaceInputCount - removable);
        if (refund) returnPhysicalItem(player, removed);
        return removed;
    }

    private ItemStack takeFromFurnaceSlot(int slot, int count) {
        ItemStack current = furnaceBE.getItem(slot);
        ItemStack removed = current.copyWithCount(count);
        int left = current.getCount() - count;
        furnaceBE.setItem(slot, left > 0 ? current.copyWithCount(left) : ItemStack.EMPTY);
        return removed;
    }

    private void resetFurnaceOwnership() {
        if (furnaceInventoryLease && furnaceBE instanceof FurnaceOutputHook hook) hook.rsi$setAfterCooking(null);
        furnaceInventoryLease = false;
        baselineFurnaceFuel = ItemStack.EMPTY;
        suppliedFurnaceInput = ItemStack.EMPTY;
        suppliedFurnaceInputCount = 0;
        suppliedFurnaceFuel = ItemStack.EMPTY;
        suppliedFurnaceFuelCount = 0;
    }

    private boolean matchesFurnaceOutput(ItemStack output) {
        ExpectedProduction expected = getExpectedProduction();
        return expected != null && (outputBatch() == null
                ? IBatchDelegate.matchesProducedItem(output, expected.item())
                : !output.isEmpty() && ItemStack.isSameItemSameTags(output, expected.item()));
    }

    // ── VIRTUAL & CAMPFIRE paths ──────────────────────────────────

    private boolean tryStartVirtual(ServerPlayer player) {
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.isEmpty()) return false;
        this.pendingResult = computeResult();
        if (this.pendingResult.isEmpty()) return false;
        this.activeVirtualOperations = 1;
        pendingVirtualResults.clear();

        List<ItemStack> extracted = new ArrayList<>();
        for (IngredientSpec spec : specs) {
            if (spec.isEmpty()) continue;
            ItemStack stack = MaterialAccess.ensureMaterialAvailable(
                    player, myDim, myPos, spec.ingredient(), spec.count(), activeLedger());
            if (stack.isEmpty()) {
                if (!usingSharedLedger) ledger.rollback(player);
                return false;
            }
            extracted.add(stack);
        }
        if (recipe instanceof SmithingRecipe) {
            this.pendingResult = assembleVirtualResult(extracted, 1);
            if (this.pendingResult.isEmpty()) {
                if (!usingSharedLedger) ledger.rollback(player);
                return false;
            }
        }
        if (!commitPrivateLedger(player, false)) return false;
        stageVirtualResults(pendingResult, 1);
        this.craftDone = true;
        return true;
    }

    private ItemStack computeResult() {
        try {
            if (recipe instanceof SmithingTrimRecipe) {
                return targetOutput == null ? ItemStack.EMPTY : targetOutput.copyWithCount(1);
            }
            if (recipe instanceof CampfireCookingRecipe) {
                return CampfireRecipeSupport.resolveOutput(recipe, myLevel.registryAccess());
            }
            return recipe.getResultItem(myLevel.registryAccess()).copy();
        } catch (Exception e) {
            RsiCore.LOGGER.error("[RSI-Vanilla] computeResult failed for {}", recipe.getId(), e);
            return ItemStack.EMPTY;
        }
    }

    private ItemStack assembleVirtualResult(List<ItemStack> materials, int operations) {
        if (recipe instanceof SmithingTransformRecipe smithing) {
            return SmithingRecipeHandler.assembleTransform(smithing, materials, myLevel.registryAccess());
        }
        if (recipe instanceof SmithingTrimRecipe trim) {
            return SmithingRecipeHandler.assembleSelectedTrim(
                    trim, materials, myLevel.registryAccess(), targetOutput, operations);
        }
        return computeResult();
    }

    private boolean tryStartCampfire(ServerPlayer player) {
        List<Ingredient> ingredients = recipe.getIngredients();
        if (ingredients.isEmpty() || ingredients.get(0).isEmpty() || production == null
                || myLevel.getBlockEntity(myPos) != campfireBE
                || CampfireCookingOperation.freeSlot(campfireBE) < 0) return false;
        ItemStack material = reserveSingleInput(player, ingredients.get(0));
        if (material.isEmpty() || !commitPrivateLedger(player, true)) return false;
        if (tryStartCampfireWithMaterials(List.of(material))) return true;
        if (!usingSharedLedger && ledger != null && ledger.isCommitted()) {
            ledger.refundCommittedToEndpoint(storageEndpoint(), player);
        }
        return false;
    }

    private boolean tryStartCampfireWithMaterials(List<ItemStack> materials) {
        rejectedBeforeInput = true;
        if (materials.size() != 1 || !(recipe instanceof CampfireCookingRecipe cooking)
                || myLevel.getBlockEntity(myPos) != campfireBE) return false;
        campfireOperation = CampfireCookingOperation.start(campfireBE, materials.get(0), cooking.getCookingTime(), production);
        if (campfireOperation == null) return false;
        rejectedBeforeInput = false;
        campfireOperation.updateCampfire(myLevel);
        forceMachineChunk(myLevel, myPos, true);
        return true;
    }

    // ── Polling / collection ──────────────────────────────────────

    @Override
    public void advance(ServerLevel playerLevel) {
        if (kind != MachineKind.FURNACE || !isSameLoadedFurnace(resolveMachineLevel(playerLevel))) return;
        ItemStack output = furnaceBE.getItem(2);
        if (output.isEmpty() || output.getCount() < output.getMaxStackSize()) refillFuelWhileWorking(furnaceBE);
    }

    @Override
    public String describeExecutionState() {
        if (kind != MachineKind.FURNACE || furnaceBE == null || furnaceBE.isRemoved()) return super.describeExecutionState();
        var batch = outputBatch();
        String receipt = batch == null ? "legacy"
                : batch.received("vanilla:primary") + " received, " + batch.remaining("vanilla:primary") + " missing";
        int cookTicks = furnaceBE instanceof AbstractFurnaceAccessor timer ? timer.rsi$getCookingProgress() : -1;
        return "input=" + furnaceBE.getItem(0) + " fuel=" + furnaceBE.getItem(1) + " output=" + furnaceBE.getItem(2)
                + " burnTicks=" + readLitTime(furnaceBE) + " cookTicks=" + cookTicks + " receipt=" + receipt;
    }

    @NotNull
    @Override
    protected CraftObservation observeMachineCraft(@NotNull ServerLevel level, @NotNull BlockEntity be) {
        if (kind == MachineKind.CAMPFIRE) {
            if (campfireOperation == null) return failObservation("campfire cooking not started");
            if (campfireOperation.completed()) return doneObservation();
            if (!campfireOperation.ownsInput(be)) return failObservation("campfire input removed or replaced");
            observedCycle = campfireOperation.progress();
            return workingObservation(observedCycle.completedTicks());
        }
        if (outputBatch() != null && (be != furnaceBE || !(be instanceof AbstractFurnaceBlockEntity))) {
            return failObservation("furnace block entity replaced");
        }
        if (kind == MachineKind.FURNACE && be instanceof AbstractFurnaceBlockEntity current) {
            if (current instanceof AbstractFurnaceAccessor timer && !current.getItem(0).isEmpty()) {
                observedCycle = MachineCycleProgress.of(timer.rsi$getCookingProgress(), timer.rsi$getCookingTotalTime());
            }
            ItemStack output = current.getItem(2);
            if (!output.isEmpty() && !matchesFurnaceOutput(output)) {
                return failObservation("furnace output slot contains another item");
            }
            if (outputBatch() != null) {
                return receivedAndPhysicallyIdle(current) ? doneObservation() : workingObservation();
            }
            if (!output.isEmpty()) {
                ExpectedProduction expected = getExpectedProduction();
                boolean full = expected != null && output.getCount() >= expected.count();
                return full || current.getItem(0).isEmpty() ? doneObservation() : workingObservation();
            }
        }
        if (kind == MachineKind.FURNACE && BrickFurnaceCompat.isBrickFurnace(be)) {
            BrickFurnaceCompat.Eligibility eligibility = BrickFurnaceCompat.canExecute(be, recipe);
            if (!eligibility.allowed()) return failObservation(eligibility.detail());
            if (matchesFurnaceOutput(furnaceBE.getItem(2))) return doneObservation();
            AbstractCookingRecipe actual = BrickFurnaceCompat.resolvedRecipe(be);
            if (actual == null) return failObservation("Brick Furnace did not accept the input recipe");
            if (!actual.getId().equals(recipe.getId())) {
                return failObservation("Brick Furnace resolved a different recipe: " + actual.getId());
            }
            if (phase == CraftPhase.WAITING_FOR_START) return workingObservation();
            return isMachineCraftFinished(level, be) ? doneObservation() : workingObservation();
        }
        return super.observeMachineCraft(level, be);
    }

    @Override
    protected CraftObservation observeMissingMachineCraft(ServerLevel level, BlockPos pos) {
        return kind == MachineKind.VIRTUAL
                ? (craftDone ? doneObservation() : workingObservation())
                : super.observeMissingMachineCraft(level, pos);
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        if (outputBatch() != null) return observeMachineCraft(level, be).phase() == CraftPhase.DONE;
        if (kind == MachineKind.VIRTUAL) return craftDone;
        if (furnaceBE == null) return true;
        ItemStack result = furnaceBE.getItem(2);
        ExpectedProduction expected = getExpectedProduction();
        if (expected != null && matchesFurnaceOutput(result) && result.getCount() >= expected.count()) return true;
        return activeFurnaceOperations <= 1 && furnaceBE.getItem(0).isEmpty();
    }

    @Override
    public OperationOutputSource outputSource() {
        return OperationOutputSource.incremental(this::transferAvailable,
                p -> OperationOutputSource.Handoff.physical(takeResults(p), outputContract()));
    }

    /** 唯一的炉输出提取入口；统一收货启用后，实际取出物只进入私有持有。 */
    private ItemStack collectFurnaceOutput() {
        if (furnaceBE == null || (outputBatch() != null && outputBatch().closed())) return ItemStack.EMPTY;
        ItemStack visible = furnaceBE.getItem(2);
        if (!matchesFurnaceOutput(visible)) return ItemStack.EMPTY;
        ExpectedProduction expected = getExpectedProduction();
        int amount = outputBatch() != null || expected == null
                ? visible.getCount() : Math.min(visible.getCount(), expected.count());
        ItemStack result = takeFromFurnaceSlot(2, amount);
        furnaceBE.setChanged();
        List<ItemStack> legacyResults = new ArrayList<>(1);
        receiveDirectOutput(result, legacyResults);
        return legacyResults.isEmpty() ? ItemStack.EMPTY : legacyResults.get(0);
    }

    private List<ItemStack> takeResults(ServerPlayer player) {
        if (kind == MachineKind.VIRTUAL) {
            List<ItemStack> results = pendingVirtualResults.isEmpty() ? List.of() : List.copyOf(pendingVirtualResults);
            pendingVirtualResults.clear();
            pendingResult = ItemStack.EMPTY;
            craftDone = false;
            return results;
        }
        if (kind == MachineKind.CAMPFIRE) return List.of();
        ItemStack result = collectFurnaceOutput();
        if (production != null) production.finishBatch();
        return result.isEmpty() ? List.of() : List.of(result);
    }

    // ── Lifecycle ─────────────────────────────────────────────────

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        List<ItemStack> recoveredInputs = new ArrayList<>();
        if (kind == MachineKind.FURNACE && furnaceBE != null) {
            ItemStack recovered = removeOwnedFurnaceInput(!usingSharedLedger);
            if (!recovered.isEmpty()) recoveredInputs.add(recovered);
            refundLeftoverFuel();
            resetFurnaceOwnership();
            furnaceBE.setChanged();
        }
        if (campfireOperation != null) {
            ItemStack recovered = campfireOperation.cancel(be);
            campfireOperation = null;
            if (!recovered.isEmpty()) {
                recoveredInputs.add(recovered);
                if (!usingSharedLedger) returnPhysicalItem(this.player, recovered.copy());
            }
        }
        if (kind != MachineKind.VIRTUAL) recordFailureRecoveredInputs(recoveredInputs);
        if (ledger != null && !ledger.isCommitted()) ledger.rollback(player);
        clearVirtualOutput();
        resetState();
    }

    @Override protected boolean isFailureRefundSafe() { return kind == MachineKind.VIRTUAL; }

    @Override
    public boolean failureConsumesInputs(CraftObservation observation) {
        return observation != null && observation.phase() == CraftPhase.FAILED
                && observation.detail() != null
                && !observation.detail().contains("output slot contains another item");
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        releaseCampfireOperation();
        resetFurnaceOwnership();
        clearVirtualOutput();
        resetState();
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        releaseCampfireOperation();
        resetFurnaceOwnership();
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        if (production != null) production.finishBatch();
        releaseCampfireOperation();
        releaseMachineChunk();
        if (kind == MachineKind.FURNACE) {
            refundLeftoverFuel();
            resetFurnaceOwnership();
        }
        clearVirtualOutput();
        resetState();
    }

    @Override public BlockPos getMachinePos() { return myPos; }

    @Nullable
    @Override
    public ExpectedProduction getExpectedProduction() {
        if (kind != MachineKind.VIRTUAL && kind != MachineKind.FURNACE) return null;
        ItemStack single = computeResult();
        if (single.isEmpty()) return null;
        int ops = Math.max(1, kind == MachineKind.VIRTUAL ? activeVirtualOperations : activeFurnaceOperations);
        return new ExpectedProduction(single, (int) Math.min(Integer.MAX_VALUE, (long) single.getCount() * ops));
    }

    @Override
    public OutputContract outputContract() {
        ItemStack result = computeResult();
        if (result.isEmpty() || kind == null) return OutputContract.none();
        return switch (kind) {
            case FURNACE -> vanillaPrimaryOutputContract(result, OutputContract.Source.SLOT, 2);
            case CAMPFIRE -> CampfireCookingOperation.outputContract(result);
            case VIRTUAL -> vanillaPrimaryOutputContract(result, OutputContract.Source.VIRTUAL, null);
        };
    }

    static OutputContract vanillaPrimaryOutputContract(ItemStack result,
                                                       OutputContract.Source source,
                                                       @Nullable Integer physicalPort) {
        if (result == null || result.isEmpty()) return OutputContract.none();
        return new OutputContract(List.of(new OutputContract.Port(
                "vanilla:primary", physicalPort, result, result.getCount(),
                OutputContract.Kind.PRIMARY, source)));
    }

    @Nullable @Override public AABB getOutputCaptureRegion() { return null; }

    // ── Shared helpers ────────────────────────────────────────────

    private void initSharedStart(ServerPlayer player, ExtractionLedger sharedLedger) {
        this.player = player;
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        ensureStorageEndpoint(player);
        this.craftDone = false;
    }

    private void ensureStorageEndpoint(ServerPlayer player) {
        resolveStorageEndpointIfMissing(() -> CraftEndpointSelection
                .resolveEndpointForCraft(player, myDim, myPos)
                .orElseGet(() -> CraftStorageEndpoints.resolveDefault(player).orElse(null)));
    }

    private ExtractionLedger activeLedger() {
        return usingSharedLedger ? sharedLedger : ledger;
    }

    private ItemStack reserveSingleInput(ServerPlayer player, Ingredient input) {
        ItemStack stack = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, input, 1, activeLedger());
        if (stack.isEmpty()) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.generic.error.missing_materials", CraftingText.describeIngredient(input)));
        }
        return stack;
    }

    private boolean commitPrivateLedger(ServerPlayer player, boolean notifyFailure) {
        if (usingSharedLedger || ledger == null || ledger.isCommitted()) return true;
        if (ledger.commitToEndpoint(storageEndpoint(), player)) return true;
        if (notifyFailure) CraftChatNotifier.sendError(player, "rsi.async.error.commit_failed");
        return false;
    }

    private void syncFurnaceBlock(AbstractFurnaceBlockEntity current) {
        current.setChanged();
        if (myLevel != null && myPos != null) {
            var state = myLevel.getBlockState(myPos);
            myLevel.sendBlockUpdated(myPos, state, state, 3);
        }
    }

    private void clearVirtualOutput() {
        pendingResult = ItemStack.EMPTY;
        pendingVirtualResults.clear();
        activeVirtualOperations = 1;
        craftDone = false;
    }

    private void releaseCampfireOperation() {
        if (campfireOperation == null) return;
        campfireOperation.release();
        campfireOperation = null;
    }
}
