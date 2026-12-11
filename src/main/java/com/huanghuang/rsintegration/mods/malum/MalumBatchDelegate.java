package com.huanghuang.rsintegration.mods.malum;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.batch.ParallelBatchSizing;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.reflection.probes.MalumReflection;
import com.huanghuang.rsintegration.util.LogSampler;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.items.ItemHandlerHelper;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Batch delegate for Malum Spirit Altar (SpiritInfusion recipe). */
public final class MalumBatchDelegate extends AbstractBatchDelegate {

    static final String CENTER_ENTRY_ID = "malum:altar:center";
    private static final int EXTRA_SLOT_BASE = 1;
    private static final int SPIRIT_SLOT_BASE = 16;
    private static final LogSampler PREPARATION_LOGS = new LogSampler(2_000L);
    static String extraEntryId(int index) { return "malum:altar:pedestal:" + index; }
    static String spiritEntryId(int index) { return "malum:altar:spirit:" + index; }

    private ServerPlayer player;
    private ServerLevel myLevel;
    private ResourceKey<Level> myDim;
    private BlockPos myPos;
    private Object altar;
    private Object invMain;
    private Object invExtras;
    private Object invSpirit;
    private Recipe<?> recipe;
    private List<Integer> filledPedestalIndices;
    private List<?> pedestals;
    private MalumAltarPedestals.Lease pedestalLease;
    private boolean craftStarted;
    private boolean craftWasSeenActive;
    private int bufferedOperations = 1;
    private String validationFailureDetail = "Malum altar validation did not accept the operation";

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!MalumReflection.isAvailable()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.batch.error.mod_missing", "Malum"));
            return false;
        }
        this.altar = null; this.invMain = null; this.invExtras = null; this.invSpirit = null;
        this.recipe = null; this.filledPedestalIndices = null; this.pedestals = null;
        this.craftStarted = false; this.craftWasSeenActive = false; this.bufferedOperations = 1;
        this.validationFailureDetail = "Malum altar validation did not accept the operation";

        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (level == null) { CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.dim_not_found")); return false; }
        this.myDim = level.dimension();
        this.myLevel = level;
        this.myPos = pos;
        this.player = player;
        if (!level.isLoaded(pos)) { CraftChatNotifier.sendError(player, Component.translatable("rsi.error.chunk_unloaded")); return false; }

        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || !MalumReflection.spiritAltarBEClass.isInstance(be)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.malum.error.altar_not_found"));
            return false;
        }
        this.altar = be;

        Recipe<?> found = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (found == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
            return false;
        }
        this.recipe = found;

        Boolean crafting = (Boolean) readField(altar, "isCrafting");
        if (crafting == null || crafting) {
            validationFailureDetail = crafting == null ? "Malum altar crafting state is unreadable" : "Malum altar is still crafting";
            logPreparationRejection(recipeId, "crafting");
            return false;
        }
        this.invMain = readField(altar, "inventory");
        this.invExtras = readField(altar, "extrasInventory");
        this.invSpirit = readField(altar, "spiritInventory");
        if (invMain == null || invExtras == null || invSpirit == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.malum.error.inventory_error"));
            return false;
        }
        Boolean mainEmpty = (Boolean) call0(invMain, "isEmpty");
        if (!Boolean.TRUE.equals(mainEmpty)) {
            validationFailureDetail = mainEmpty == null ? "无法读取祭坛主槽状态" : "祭坛主槽已有物品，请先清空";
            logPreparationRejection(recipeId, "occupied");
            return false;
        }

        // Recover stray spirits
        int spiritSlots = invSlots(invSpirit);
        for (int i = 0; i < spiritSlots; i++) {
            ItemStack s = invGet(invSpirit, i);
            if (!s.isEmpty()) { returnItem(s); invSet(invSpirit, i, ItemStack.EMPTY); }
        }

        this.pedestals = capturePedestals(myLevel, myPos);
        if (pedestals == null) {
            validationFailureDetail = "无法读取祭坛周围底座状态";
            return false;
        }
        int emptyPeds = countEmptyPedestalSlots(myLevel, pedestals);
        int needed = requiredPedestalSlots((List<?>) readField(recipe, "extraItems"));
        if (emptyPeds < needed) {
            validationFailureDetail = "祭坛空间过小：需要 " + needed + " 个空底座，实际只有 " + emptyPeds + " 个；请清理周围的符文木物品台，或扩大祭坛位置";
            logPreparationRejection(recipeId, "pedestals");
            return false;
        }
        return true;
    }

    private void logPreparationRejection(ResourceLocation recipeId, String check) {
        if (PREPARATION_LOGS.allow(myDim.location() + ":" + myPos.asLong() + ":" + check)) {
            RsiCore.LOGGER.info("[RSI-Batch-Malum] Preparation rejected: recipe={} pos={} reason={}",
                    recipeId, myPos, validationFailureDetail);
        }
    }

    @Override
    public PreparationResult prepare(@Nonnull ServerPlayer player, @Nonnull ResourceLocation recipeId,
                                     @Nullable ResourceLocation dim, @Nonnull BlockPos pos) {
        return validateAndInit(player, recipeId, dim, pos)
                ? PreparationResult.ready() : PreparationResult.retry(validationFailureDetail);
    }

    // ── Input-buffer & MaterialPlan contracts ───────────────────

    List<IngredientSpec> recipeSlots() { return recipe == null ? null : RecipeIngredients.extractIngredientSpecs(recipe); }

    @Override public int prepareFlatBatch(int remaining) {
        return supportsInputBuffer() ? inputBufferPlan(remaining).operations() : Math.max(0, Math.min(1, remaining));
    }
    @Override public void prepareGraphBatch(int executions) { bufferedOperations = Math.max(1, executions); }
    @Override public int preferredParallelBatchSize(int total, int workers) {
        int cap = supportsInputBuffer() ? inputBufferPlan(Math.max(1, total)).operations() : 1;
        return ParallelBatchSizing.boundedEvenShare(total, workers, Math.max(1, cap));
    }
    @Override public int flatBatchOperationLimit(int configured) {
        return supportsInputBuffer() ? Math.max(Math.max(1, configured), malumBufferLimit()) : Math.max(1, configured);
    }
    @Override public boolean expandsFlatBatchOperationLimit() { return supportsInputBuffer(); }
    @Override public InputBufferPlan inputBufferPlan(int requested) { return inputBufferContract().plan(requested); }

    @Override
    public boolean supportsInputBuffer() {
        if (!malumBufferEnabled() || recipe == null || invMain == null || invSpirit == null || pedestals == null) return false;
        List<IngredientSpec> specs = recipeSlots();
        int extraCount = recipeListSize("extraItems"), spiritCount = recipeListSize("spirits");
        if (specs == null || specs.size() != 1 + extraCount + spiritCount) return false;
        ItemStack expected = getExpectedOutput();
        if (expected == null || expected.isEmpty() || countEmptyPedestalSlots(myLevel, pedestals) < extraCount) return false;
        for (IngredientSpec spec : specs) {
            if (spec == null || spec.isEmpty() || spec.role() != DemandRole.CONSUMED || ingredientPrototype(spec).isEmpty()) return false;
        }
        return true;
    }

    @Override
    public InputBufferContract inputBufferContract() {
        if (!supportsInputBuffer()) return InputBufferContract.none();
        List<IngredientSpec> specs = recipeSlots();
        int extraCount = recipeListSize("extraItems"), spiritCount = recipeListSize("spirits");
        List<InputBufferContract.InputSlot> inputs = new ArrayList<>(specs.size());
        ItemStack center = ingredientPrototype(specs.get(0));
        inputs.add(new InputBufferContract.InputSlot(CENTER_ENTRY_ID, 0, center, specs.get(0).count(),
                handlerSlotCapacity(invMain, 0, center), specs.get(0).consumption()));
        for (int i = 0; i < extraCount; i++) {
            IngredientSpec sp = specs.get(1 + i);
            ItemStack proto = ingredientPrototype(sp);
            inputs.add(new InputBufferContract.InputSlot(extraEntryId(i), EXTRA_SLOT_BASE + i, proto, sp.count(),
                    pedestalCapacity(i, proto), sp.consumption()));
        }
        for (int i = 0; i < spiritCount; i++) {
            IngredientSpec sp = specs.get(1 + extraCount + i);
            ItemStack proto = ingredientPrototype(sp);
            inputs.add(new InputBufferContract.InputSlot(spiritEntryId(i), SPIRIT_SLOT_BASE + i, proto, sp.count(),
                    handlerSlotCapacity(invSpirit, i, proto), sp.consumption()));
        }
        ItemStack expected = getExpectedOutput();
        return new InputBufferContract(malumBufferLimit(), inputs, List.of(new OutputContract.Port(
                "malum:altar:primary", null, expected, expected.getCount(), OutputContract.Kind.PRIMARY, OutputContract.Source.WORLD)));
    }

    @Override
    public boolean startBufferedOperation(@Nonnull ServerPlayer player, @Nonnull InputBufferPlan plan,
                                          @Nonnull ExtractionLedger sharedLedger) {
        if (!supportsInputBuffer() || plan == null || !plan.enabled()) return false;
        List<IngredientSpec> specs = recipeSlots();
        int extraCount = recipeListSize("extraItems"), spiritCount = recipeListSize("spirits");
        if (plan.inputs().size() != specs.size()) return false;

        List<ItemStack> ordered = new ArrayList<>(specs.size());
        InputBufferPlan.InputSlot center = inputById(plan, CENTER_ENTRY_ID);
        if (!validBufferedInput(center, specs.get(0), plan.operations())) return false;
        ordered.add(center.stack().copy());
        for (int i = 0; i < extraCount; i++) {
            InputBufferPlan.InputSlot in = inputById(plan, extraEntryId(i));
            if (!validBufferedInput(in, specs.get(1 + i), plan.operations())) return false;
            ordered.add(in.stack().copy());
        }
        for (int i = 0; i < spiritCount; i++) {
            InputBufferPlan.InputSlot in = inputById(plan, spiritEntryId(i));
            if (!validBufferedInput(in, specs.get(1 + extraCount + i), plan.operations())) return false;
            ordered.add(in.stack().copy());
        }
        InputBufferPlan exp = inputBufferPlan(plan.operations());
        if (!exp.enabled() || exp.operations() != plan.operations()) return false;

        bufferedOperations = plan.operations();
        boolean started = startPreparedOperation(player, ordered, sharedLedger);
        if (!started) bufferedOperations = 1;
        return started;
    }

    @Override public MaterialPlan materialPlan() {
        return materialPlanForSpecs(recipeSlots(), recipeListSize("extraItems"), recipeListSize("spirits"));
    }

    static MaterialPlan materialPlanForSpecs(@Nullable List<IngredientSpec> specs, int extraCount, int spiritCount) {
        if (specs == null || specs.isEmpty() || specs.size() != 1 + Math.max(0, extraCount) + Math.max(0, spiritCount)) {
            return MaterialPlan.none();
        }
        List<MaterialPlan.Entry> entries = new ArrayList<>(specs.size());
        entries.add(new MaterialPlan.Entry(CENTER_ENTRY_ID, specs.get(0), MaterialPlan.Allocation.GRAPH, 0));
        for (int i = 0; i < extraCount; i++) {
            entries.add(new MaterialPlan.Entry(extraEntryId(i), specs.get(1 + i), MaterialPlan.Allocation.GRAPH, EXTRA_SLOT_BASE + i));
        }
        for (int i = 0; i < spiritCount; i++) {
            entries.add(new MaterialPlan.Entry(spiritEntryId(i), specs.get(1 + extraCount + i), MaterialPlan.Allocation.GRAPH, SPIRIT_SLOT_BASE + i));
        }
        return new MaterialPlan(entries);
    }

    @Nullable
    static List<ItemStack> normalizePlacementMaterials(@Nullable List<IngredientSpec> specs, int extraCount,
                                                       int spiritCount, int operations, List<ItemStack> materials) {
        int expected = 1 + Math.max(0, extraCount) + Math.max(0, spiritCount);
        if (specs == null || specs.size() != expected || operations <= 0) return null;
        List<ItemStack> remaining = new ArrayList<>();
        for (ItemStack s : materials) if (s != null && !s.isEmpty()) remaining.add(s.copy());
        List<ItemStack> normalized = new ArrayList<>(expected);
        for (IngredientSpec spec : specs) {
            if (spec == null || spec.isEmpty()) return null;
            long reqLong = (long) spec.count() * operations;
            if (reqLong <= 0L || reqLong > Integer.MAX_VALUE) return null;
            int required = (int) reqLong, collected = 0;
            ItemStack combined = ItemStack.EMPTY;
            for (var it = remaining.iterator(); it.hasNext() && collected < required; ) {
                ItemStack cand = it.next();
                if (!IngredientMatcher.test(spec.ingredient(), cand)) continue;
                if (!combined.isEmpty() && !MaterialMatcher.equivalentRuntimeFragment(combined, cand)) continue;
                int take = Math.min(required - collected, cand.getCount());
                if (combined.isEmpty()) combined = cand.copyWithCount(take); else combined.grow(take);
                cand.shrink(take);
                collected += take;
                if (cand.isEmpty()) it.remove();
            }
            if (collected != required) return null;
            normalized.add(combined);
        }
        return remaining.isEmpty() ? List.copyOf(normalized) : null;
    }

    @Override public OutputContract outputContract() {
        if (!supportsInputBuffer()) return OutputContract.none();
        ItemStack exp = getExpectedOutput();
        return exp == null || exp.isEmpty() ? OutputContract.none()
                : new OutputContract(List.of(new OutputContract.Port("malum:altar:primary", null, exp, exp.getCount(),
                        OutputContract.Kind.PRIMARY, OutputContract.Source.WORLD)));
    }

    @Override public ExpectedProduction getExpectedProduction() {
        ItemStack exp = getExpectedOutput();
        if (exp == null || exp.isEmpty() || bufferedOperations <= 0) return null;
        long count = (long) exp.getCount() * bufferedOperations;
        return count > Integer.MAX_VALUE ? null : new ExpectedProduction(exp, (int) count);
    }

    // ── Execution (single + prepared unified) ───────────────────

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        boolean started = false;
        try {
            started = startSingleImpl(player);
            return started;
        } finally {
            if (!started) releasePreparationResources();
        }
    }

    private boolean startSingleImpl(ServerPlayer player) {
        this.player = player;
        this.ledger = materialAccess().newLedger();
        if (storageEndpoint() == null) setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        this.ledger.setStorageEndpoint(storageEndpoint());
        this.usingSharedLedger = false;

        if (!verifyIdleAltarForStart(player)) return false;
        pedestals = capturePedestals(myLevel, myPos);
        if (pedestals == null) return false;

        Object inputObj = readField(recipe, "input");
        List<?> extraItems = (List<?>) readField(recipe, "extraItems");
        List<?> spirits = (List<?>) readField(recipe, "spirits");
        int needed = requiredPedestalSlots(extraItems);
        if (needed > countEmptyPedestalSlots(myLevel, pedestals) || !reservePedestals(needed)) return false;

        List<ItemStack> placedOrder = new ArrayList<>();
        if (inputObj != null) {
            Ingredient centerIng = (Ingredient) readField(inputObj, "ingredient");
            if (centerIng != null) {
                ItemStack s = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, centerIng,
                        LodestoneRecipeInputs.readIngredientCount(inputObj, 1), ledger);
                if (s.isEmpty()) return false;
                placedOrder.add(s);
            }
        }
        if (extraItems != null) {
            for (Object e : extraItems) {
                Ingredient ing = (Ingredient) readField(e, "ingredient");
                if (ing == null) continue;
                ItemStack s = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, ing,
                        LodestoneRecipeInputs.readIngredientCount(e, 1), ledger);
                if (s.isEmpty()) return false;
                placedOrder.add(s);
            }
        }
        if (spirits != null) {
            for (Object swc : spirits) {
                Optional<Object> itemOpt = Reflect.invoke(swc, "getItem");
                if (itemOpt.isEmpty() || !(itemOpt.get() instanceof Item spiritItem)) return false;
                ItemStack s = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, Ingredient.of(spiritItem),
                        LodestoneRecipeInputs.readIngredientCount(swc, 1), ledger);
                if (s.isEmpty()) return false;
                placedOrder.add(s);
            }
        }
        if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;
        return placeOnAltarAndActivate(placedOrder, inputObj != null, extraItems == null ? 0 : extraItems.size(),
                spirits == null ? 0 : spirits.size(), true);
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                          ExtractionLedger sharedLedger) {
        boolean started = false;
        try {
            started = startPreparedImpl(player, materials, sharedLedger);
            return started;
        } finally {
            if (!started) releasePreparationResources();
        }
    }

    private boolean startPreparedImpl(ServerPlayer player, List<ItemStack> materials, ExtractionLedger sharedLedger) {
        this.player = player;
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        this.ledger = null;
        if (storageEndpoint() == null && sharedLedger != null) setStorageEndpoint(sharedLedger.storageEndpoint());
        if (!verifyIdleAltarForStart(player)) return false;

        int extraCount = recipeListSize("extraItems"), spiritCount = recipeListSize("spirits");
        List<ItemStack> placement = normalizePlacementMaterials(recipeSlots(), extraCount, spiritCount,
                Math.max(1, bufferedOperations), materials);
        Object inputObj = readField(recipe, "input");
        int expectedCount = (inputObj != null ? 1 : 0) + extraCount + spiritCount;
        if (placement == null || placement.size() != expectedCount) return false;

        pedestals = capturePedestals(myLevel, myPos);
        if (pedestals == null) return false;
        int required = 0;
        for (int i = 0; i < extraCount; i++) {
            ItemStack s = placement.get((inputObj != null ? 1 : 0) + i);
            required += pedestalSlotsForCount(s.getCount(), s.getMaxStackSize());
        }
        if (required > countEmptyPedestalSlots(myLevel, pedestals) || !reservePedestals(required)) return false;
        return placeOnAltarAndActivate(placement, inputObj != null, extraCount, spiritCount, false);
    }

    private boolean verifyIdleAltarForStart(ServerPlayer player) {
        if (myPos != null && myLevel != null && myLevel.isLoaded(myPos)) {
            BlockEntity cur = myLevel.getBlockEntity(myPos);
            if (cur == null || cur.isRemoved()) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.error.machine_missing"));
                if (ledger != null && ledger.isCommitted()) ledger.refundCommittedToEndpoint(storageEndpoint(), player);
                return false;
            }
        }
        Boolean crafting = (Boolean) readField(altar, "isCrafting");
        return Boolean.FALSE.equals(crafting) && Boolean.TRUE.equals(call0(invMain, "isEmpty"));
    }

    private boolean placeOnAltarAndActivate(List<ItemStack> items, boolean hasCenter,
                                            int extraCount, int spiritCount, boolean recoverOnInitFail) {
        this.filledPedestalIndices = new ArrayList<>();
        try {
            int idx = 0;
            if (hasCenter && idx < items.size()) {
                ItemStack center = items.get(idx++);
                if (!center.isEmpty()) invSet(invMain, 0, center);
            }
            int pedIdx = 0;
            for (int i = 0; i < extraCount && idx < items.size(); i++) {
                ItemStack extra = items.get(idx++);
                if (!extra.isEmpty()) pedIdx = placeAcrossPedestals(pedestals, pedIdx, extra);
            }
            for (int i = 0; i < spiritCount && idx < items.size(); i++) {
                ItemStack spirit = items.get(idx++);
                if (!spirit.isEmpty()) invSet(invSpirit, i, spirit);
            }
            refreshInventoryCaches();
            MethodHandle init = Reflect.methodHandle(altar.getClass(), "init");
            if (init == null) throw new IllegalStateException("altar.init missing");
            init.invoke(altar);
            if (readField(altar, "recipe") == null) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.batch.error.machine_mismatch"));
                if (recoverOnInitFail) recoverFromAltar(); else clearPlacedSlots(spiritCount);
                return false;
            }
            refreshAccelerators(altar);
            craftStarted = true;
            craftWasSeenActive = false;
            return true;
        } catch (Throwable t) {
            RsiCore.LOGGER.error("[RSI-Batch-Malum] Altar placement/init failed", t);
            if (recoverOnInitFail) recoverFromAltar(); else clearPlacedSlots(spiritCount);
            return false;
        }
    }

    private void clearPlacedSlots(int spiritCount) {
        clearPedestals();
        invSet(invMain, 0, ItemStack.EMPTY);
        for (int i = 0; i < spiritCount; i++) invSet(invSpirit, i, ItemStack.EMPTY);
    }

    private void refreshInventoryCaches() {
        call0(invMain, "updateData");
        call0(invSpirit, "updateData");
        if (pedestals == null || filledPedestalIndices == null) return;
        for (int index : filledPedestalIndices) {
            Object ped = pedestals.get(index);
            if (!isSpiritCrucible(ped)) call0(call0(ped, "getSuppliedInventory"), "updateData");
        }
    }

    static boolean refreshAccelerators(Object altar) {
        if (altar == null) return false;
        MethodHandle mh = Reflect.methodHandle(altar.getClass(), "recalibrateAccelerators");
        if (mh == null) return false;
        Reflect.call(mh, altar);
        return true;
    }

    // ── Observation, Collection, Cleanup ────────────────────────

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        if (!craftStarted) return false;
        if (Boolean.TRUE.equals(readField(be, "isCrafting"))) { craftWasSeenActive = true; return false; }
        if (bufferedOperations > 1) return false;
        ItemStack expected = getExpectedOutput();
        if (expected == null || expected.isEmpty()) expected = ModRecipeHandlers.tryGetUncachedResultItem(recipe, level.registryAccess());
        if (expected.isEmpty()) return false;
        final ItemStack exp = expected;
        return !level.getEntitiesOfClass(ItemEntity.class, new AABB(be.getBlockPos()).inflate(3),
                e -> ItemStack.isSameItemSameTags(e.getItem(), exp) || ItemStack.isSameItem(e.getItem(), exp)).isEmpty();
    }

    @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(this::takeResult, outputContract()); }

    private ItemStack takeResult(ServerPlayer player) {
        ItemStack expected = ModRecipeHandlers.tryGetUncachedResultItem(recipe, player.serverLevel().registryAccess());
        if (expected.isEmpty() || myPos == null) return ItemStack.EMPTY;
        ServerLevel level = resolveMachineLevel(player);
        if (!level.isLoaded(myPos)) return ItemStack.EMPTY;
        for (ItemEntity e : level.getEntitiesOfClass(ItemEntity.class, new AABB(myPos).inflate(3),
                ent -> ItemStack.isSameItemSameTags(ent.getItem(), expected) || ItemStack.isSameItem(ent.getItem(), expected))) {
            ItemStack collected = e.getItem().copyWithCount(Math.min(e.getItem().getCount(), expected.getCount()));
            e.getItem().shrink(collected.getCount());
            e.setItem(e.getItem().copy());
            if (e.getItem().isEmpty()) e.discard();
            return collected;
        }
        return ItemStack.EMPTY;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        craftStarted = false; craftWasSeenActive = false;
        recordFailureRecoveredInputs(recoverFromAltar());
        resetState();
    }

    @Override
    protected void resetState() {
        releasePreparationResources();
        super.resetState();
        bufferedOperations = 1;
    }

    @Override
    public void releasePreparationResources() {
        if (pedestalLease != null) { pedestalLease.close(); pedestalLease = null; }
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        craftStarted = false; craftWasSeenActive = false;
        clearPlacedSlots(recipeListSize("spirits"));
        resetState();
    }

    private List<ItemStack> recoverFromAltar() {
        List<ItemStack> recovered = new ArrayList<>();
        ItemStack main = invGet(invMain, 0);
        if (!main.isEmpty()) recovered.add(main.copy());
        invSet(invMain, 0, ItemStack.EMPTY);

        if (pedestals != null && filledPedestalIndices != null) {
            for (int idx : filledPedestalIndices) {
                if (idx < 0 || idx >= pedestals.size() || isSpiritCrucible(pedestals.get(idx))) continue;
                Object inv = call0(pedestals.get(idx), "getSuppliedInventory");
                ItemStack s = invGet(inv, 0);
                if (!s.isEmpty()) recovered.add(s.copy());
                invSet(inv, 0, ItemStack.EMPTY);
            }
        }
        for (int i = 0, n = invSlots(invExtras); i < n; i++) {
            ItemStack s = invGet(invExtras, i);
            if (!s.isEmpty()) recovered.add(s.copy());
            invSet(invExtras, i, ItemStack.EMPTY);
        }
        for (int i = 0, n = recipeListSize("spirits"); i < n; i++) {
            ItemStack s = invGet(invSpirit, i);
            if (!s.isEmpty()) recovered.add(s.copy());
            invSet(invSpirit, i, ItemStack.EMPTY);
        }
        call0(altar, "init");
        if (altar != null) Reflect.write(Reflect.setterHandle(altar.getClass(), "isCrafting"), altar, false);
        return recovered;
    }

    @Override public BlockPos getMachinePos() { return myPos; }
    @Override public boolean allowsOverlappingOutputCaptureOrigins() { return true; }
    @Override public AABB getOutputCaptureRegion() { return myPos == null ? null : new AABB(myPos).inflate(3); }

    @Override
    public ItemStack getExpectedOutput() {
        if (recipe == null || myLevel == null) return null;
        Object rawOut = readField(recipe, "output");
        ItemStack expected = rawOut instanceof ItemStack s ? s.copy()
                : ModRecipeHandlers.tryGetUncachedResultItem(recipe, myLevel.registryAccess());
        if (Boolean.TRUE.equals(readField(recipe, "useNbtFromInput"))) expected.setTag(null);
        return expected.isEmpty() ? null : expected;
    }

    // ── Pedestal & Plan Warning Helpers ─────────────────────────

    private static boolean isSpiritCrucible(Object ap) {
        return MalumReflection.crucibleBEClass != null && MalumReflection.crucibleBEClass.isInstance(ap);
    }

    @Nullable private static List<?> capturePedestals(ServerLevel level, BlockPos pos) {
        if (MalumReflection.altarCraftingHelperClass == null) return null;
        MethodHandle mh = Reflect.methodHandle(MalumReflection.altarCraftingHelperClass, "capturePedestals", Level.class, BlockPos.class);
        Object v = Reflect.callWithArgs(mh, null, level, pos);
        return v instanceof List<?> list ? list : null;
    }

    private static int countEmptyPedestalSlots(@Nullable ServerLevel level, List<?> pedestals) {
        int count = 0;
        for (Object ap : pedestals) {
            if ((level == null || MalumAltarPedestals.available(level, ap)) && emptyPedestal(ap)) count++;
        }
        return count;
    }

    private boolean reservePedestals(int required) {
        pedestalLease = MalumAltarPedestals.tryReserve(myLevel, (BlockEntity) altar, pedestals, required, MalumBatchDelegate::emptyPedestal);
        if (pedestalLease == null) return false;
        pedestals = pedestalLease.captured();
        return pedestals.size() == required;
    }

    private static boolean emptyPedestal(Object ped) {
        return !isSpiritCrucible(ped) && Boolean.TRUE.equals(call0(call0(ped, "getSuppliedInventory"), "isEmpty"));
    }

    private int placeAcrossPedestals(List<?> pedestals, int startIdx, ItemStack stack) {
        int nextIdx = startIdx, remaining = stack.getCount(), maxPer = Math.max(1, stack.getMaxStackSize());
        while (remaining > 0) {
            int amt = Math.min(remaining, maxPer);
            int placedIdx = -1;
            for (int i = nextIdx; i < pedestals.size(); i++) {
                Object ap = pedestals.get(i);
                if (isSpiritCrucible(ap)) continue;
                Object inv = call0(ap, "getSuppliedInventory");
                if (Boolean.TRUE.equals(call0(inv, "isEmpty"))) {
                    invSet(inv, 0, stack.copyWithCount(amt));
                    placedIdx = i + 1;
                    break;
                }
            }
            if (placedIdx < 0) throw new IllegalStateException("No empty pedestal slot from " + nextIdx);
            filledPedestalIndices.add(placedIdx - 1);
            nextIdx = placedIdx;
            remaining -= amt;
        }
        return nextIdx;
    }

    private static int requiredPedestalSlots(@Nullable List<?> extraItems) {
        if (extraItems == null || extraItems.isEmpty()) return 0;
        int required = 0;
        for (Object extra : extraItems) {
            Object countObj = readField(extra, "count");
            int count = countObj instanceof Number n ? Math.max(0, n.intValue()) : 1;
            int maxStack = Integer.MAX_VALUE;
            if (readField(extra, "ingredient") instanceof Ingredient ing) {
                for (ItemStack opt : ing.getItems()) if (!opt.isEmpty()) maxStack = Math.min(maxStack, Math.max(1, opt.getMaxStackSize()));
            }
            required += pedestalSlotsForCount(count, maxStack == Integer.MAX_VALUE ? 1 : maxStack);
        }
        return required;
    }

    static int pedestalSlotsForCount(int count, int maxStackSize) {
        return count <= 0 ? 0 : (count + Math.max(1, maxStackSize) - 1) / Math.max(1, maxStackSize);
    }

    private void clearPedestals() {
        if (pedestals == null || filledPedestalIndices == null) return;
        boolean isReal = ledger != null && ledger.isCommitted();
        for (int idx : filledPedestalIndices) {
            if (idx < 0 || idx >= pedestals.size() || isSpiritCrucible(pedestals.get(idx))) continue;
            Object inv = call0(pedestals.get(idx), "getSuppliedInventory");
            ItemStack s = invGet(inv, 0);
            if (!s.isEmpty() && isReal) returnItem(s);
            invSet(inv, 0, ItemStack.EMPTY);
        }
    }

    private void returnItem(ItemStack stack) {
        if (stack.isEmpty()) return;
        ItemStack rem = insertIntoStorage(player, stack, false);
        if (!rem.isEmpty() && player != null) ItemHandlerHelper.giveItemToPlayer(player, rem);
        else if (player != null && !player.getInventory().add(stack)) player.drop(stack, false);
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        if (!MalumReflection.isAvailable()) return warnings;
        List<?> spirits = (List<?>) readField(recipe, "spirits");
        if (spirits != null) {
            List<String> spiritNames = new ArrayList<>(spirits.size());
            for (Object swc : spirits) {
                Object type = readField(swc, "type");
                Object count = readField(swc, "count");
                Object id = readField(type, "identifier");
                if (count instanceof Number n && id instanceof String s) spiritNames.add(n.intValue() + "x " + s);
            }
            if (dim != null && pos != null && MalumReflection.spiritAltarBEClass != null) {
                ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
                if (level != null && level.isLoaded(pos)) {
                    BlockEntity be = level.getBlockEntity(pos);
                    if (be != null && MalumReflection.spiritAltarBEClass.isInstance(be)) {
                        int slots = invSlots(readField(be, "spiritInventory"));
                        if (slots > 0 && slots < spirits.size()) {
                            warnings.add(Component.translatable("rsi.malum.warn.spirit_slots_insufficient", spirits.size(), slots));
                        }
                    }
                }
            }
            if (!spiritNames.isEmpty()) warnings.add(SharedText.SPIRIT_REQUIRED.text(String.join(", ", spiritNames)));
        }
        if (dim != null && pos != null) {
            int needed = requiredPedestalSlots((List<?>) readField(recipe, "extraItems"));
            if (needed > 0) {
                ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
                List<?> peds = (level != null && level.isLoaded(pos)) ? capturePedestals(level, pos) : null;
                if (peds != null) {
                    int empty = countEmptyPedestalSlots(null, peds);
                    if (empty < needed) warnings.add(Component.translatable("rsi.malum.warn.pedestals_insufficient", needed, empty));
                }
            }
        }
        return warnings;
    }

    // ── Compact MethodHandle utilities ──────────────────────────

    private int recipeListSize(String field) {
        return readField(recipe, field) instanceof List<?> list ? list.size() : 0;
    }

    @Nullable private static InputBufferPlan.InputSlot inputById(InputBufferPlan plan, String id) {
        for (InputBufferPlan.InputSlot in : plan.inputs()) if (id.equals(in.entryId())) return in;
        return null;
    }

    private static boolean validBufferedInput(@Nullable InputBufferPlan.InputSlot in, IngredientSpec spec, int ops) {
        long exp = (long) spec.count() * ops;
        return in != null && !in.consumption().reusableWithinWorkerBatch() && !in.stack().isEmpty()
                && in.perOperation() == spec.count() && exp <= Integer.MAX_VALUE && in.stack().getCount() == (int) exp;
    }

    private static ItemStack ingredientPrototype(@Nullable IngredientSpec spec) {
        if (spec == null || spec.ingredient() == null) return ItemStack.EMPTY;
        for (ItemStack s : spec.ingredient().getItems()) if (s != null && !s.isEmpty()) return s.copy();
        return ItemStack.EMPTY;
    }

    private static int handlerSlotCapacity(@Nullable Object handler, int slot, ItemStack proto) {
        int cap = Math.max(1, proto.getMaxStackSize());
        if (handler == null) return cap;
        Object v = Reflect.callWithArgs(Reflect.methodHandle(handler.getClass(), "getSlotLimit", int.class), handler, slot);
        return v instanceof Number n ? Math.min(cap, Math.max(1, n.intValue())) : cap;
    }

    private int pedestalCapacity(int logicalIndex, ItemStack proto) {
        if (pedestals == null) return Math.max(1, proto.getMaxStackSize());
        int seen = 0;
        for (Object ped : pedestals) {
            if (isSpiritCrucible(ped)) continue;
            Object inv = call0(ped, "getSuppliedInventory");
            if (Boolean.TRUE.equals(call0(inv, "isEmpty")) && seen++ == logicalIndex) return handlerSlotCapacity(inv, 0, proto);
        }
        return Math.max(1, proto.getMaxStackSize());
    }

    private static boolean malumBufferEnabled() {
        try { return RSIntegrationConfig.ENABLE_MALUM_ALTAR_INPUT_BUFFER.get(); }
        catch (IllegalStateException | NullPointerException ignored) { return true; }
    }

    private static int malumBufferLimit() {
        try { return RSIntegrationConfig.MALUM_ALTAR_INPUT_BUFFER_LIMIT.get(); }
        catch (IllegalStateException | NullPointerException ignored) { return 64; }
    }

    @Nullable private static Object readField(@Nullable Object obj, String name) {
        return obj == null ? null : Reflect.read(Reflect.getterHandle(obj.getClass(), name), obj);
    }

    @Nullable private static Object call0(@Nullable Object obj, String name) {
        return obj == null ? null : Reflect.call(Reflect.methodHandle(obj.getClass(), name), obj);
    }

    private static int invSlots(@Nullable Object handler) {
        Object v = call0(handler, "getSlots");
        return v instanceof Number n ? n.intValue() : 0;
    }

    private static ItemStack invGet(@Nullable Object handler, int slot) {
        if (handler == null) return ItemStack.EMPTY;
        Object v = Reflect.callWithArgs(Reflect.methodHandle(handler.getClass(), "getStackInSlot", int.class), handler, slot);
        return v instanceof ItemStack s ? s : ItemStack.EMPTY;
    }

    private static void invSet(@Nullable Object handler, int slot, ItemStack stack) {
        if (handler == null) return;
        Reflect.callWithArgs(Reflect.methodHandle(handler.getClass(), "setStackInSlot", int.class, ItemStack.class), handler, slot, stack);
    }
}
