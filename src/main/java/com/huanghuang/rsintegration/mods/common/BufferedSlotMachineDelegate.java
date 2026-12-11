package com.huanghuang.rsintegration.mods.common;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.service.ReceivingMachineDelegate;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.batch.ParallelBatchSizing;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * Shared execution kernel for slot-based and input-buffered machines
 * (cooking pots, coolers, kettles, steamers, fermenters, frying pans, smokers, etc.).
 * Consolidates level/recipe validation, input-buffer sizing, private-ledger fallback,
 * MethodHandle-backed inventory/property probing, idle evacuation, and recovery cleanup.
 */
public abstract class BufferedSlotMachineDelegate extends ReceivingMachineDelegate {
    @Override public boolean acceptsFixedOutput() { return false; }
    protected ServerPlayer player;
    protected ServerLevel myLevel;
    protected ResourceKey<Level> myDim;
    protected BlockPos myPos;
    protected Recipe<?> recipe;
    protected boolean craftDone;
    protected int plannedOperations = 1;
    protected int activeOperations = 1;
    @Nullable
    protected String startFailureDetail;

    protected final boolean initBaseContext(ServerPlayer player, ResourceLocation recipeId,
                                            @Nullable ResourceLocation dim, BlockPos pos,
                                            @Nullable Predicate<Recipe<?>> recipePredicate) {
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (level == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.dim_not_found"));
            return false;
        }
        this.myLevel = level;
        this.myDim = level.dimension();
        this.myPos = pos;
        this.player = player;
        this.machineDim = level.dimension().location();
        this.machineServer = player.server;

        Recipe<?> found = resolveRecipe(level, recipeId);
        if (found == null || (recipePredicate != null && !recipePredicate.test(found))) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
            return false;
        }
        this.recipe = found;
        this.craftDone = false;
        this.plannedOperations = 1;
        this.activeOperations = 1;
        this.startFailureDetail = null;
        return true;
    }

    @Nullable
    protected Recipe<?> resolveRecipe(ServerLevel level, ResourceLocation recipeId) {
        return level.getRecipeManager().byKey(recipeId).orElse(null);
    }

    @Nullable
    @Override
    public BlockPos getMachinePos() {
        return myPos;
    }

    @Nullable
    @Override
    public String lastStartFailureDetail() {
        return startFailureDetail;
    }

    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(recipeSlots());
    }

    @Nullable
    protected List<IngredientSpec> recipeSlots() {
        if (recipe == null) return null;
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        return handler == null ? null : handler.getIngredients(recipe);
    }

    protected ItemStack resultItem() {
        return recipe == null || myLevel == null
                ? ItemStack.EMPTY
                : ModRecipeHandlers.tryGetResultItem(recipe, myLevel.registryAccess());
    }

    protected int expectedOutputCount() {
        ItemStack result = resultItem();
        if (result.isEmpty()) return 0;
        long count = (long) result.getCount() * Math.max(1, activeOperations);
        return count > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) count;
    }

    @Nullable
    @Override
    public ExpectedProduction getExpectedProduction() {
        ItemStack result = resultItem();
        return result.isEmpty() ? null : new ExpectedProduction(result, expectedOutputCount());
    }

    protected boolean isExpectedOutput(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        ItemStack expected = resultItem();
        return !expected.isEmpty() && IBatchDelegate.matchesProducedItem(stack, expected);
    }

    // ── Standard input-buffer sizing delegation ─────────────────

    protected int inputBufferLimit() {
        return 1;
    }

    @Override
    public int prepareFlatBatch(int remainingOperations) {
        if (!supportsInputBuffer()) return Math.max(0, Math.min(1, remainingOperations));
        plannedOperations = inputBufferPlan(Math.max(1, remainingOperations)).operations();
        return plannedOperations;
    }

    @Override
    public void prepareGraphBatch(int executions) {
        plannedOperations = Math.max(1, executions);
    }

    @Override
    public int preferredParallelBatchSize(int totalOperations, int workerCount) {
        int capacity = supportsInputBuffer()
                ? inputBufferPlan(Math.max(1, totalOperations)).operations() : 1;
        return ParallelBatchSizing.boundedEvenShare(totalOperations, workerCount, Math.max(1, capacity));
    }

    @Override
    public int flatBatchOperationLimit(int configuredLimit) {
        return supportsInputBuffer()
                ? Math.max(Math.max(1, configuredLimit), inputBufferLimit())
                : Math.max(1, configuredLimit);
    }

    @Override
    public boolean expandsFlatBatchOperationLimit() {
        return supportsInputBuffer();
    }

    @Override
    public InputBufferPlan inputBufferPlan(int requestedOperations) {
        return inputBufferContract().plan(requestedOperations);
    }

    protected OutputContract singlePortOutputContract(String portId, @Nullable Integer slot,
                                                      OutputContract.Source source) {
        if (!supportsInputBuffer()) return OutputContract.none();
        ItemStack result = resultItem();
        return result.isEmpty() ? OutputContract.none()
                : new OutputContract(List.of(new OutputContract.Port(
                        portId, slot, result, result.getCount(), OutputContract.Kind.PRIMARY, source)));
    }

    // ── Private-ledger single-operation helper ──────────────────

    protected final boolean runSingleWithPrivateLedger(ServerPlayer player, List<IngredientSpec> specs,
                                                       BiPredicate<ServerPlayer, List<ItemStack>> starter) {
        return runSingleWithPrivateLedger(player, specs, starter, false);
    }

    /** 机器会用实际取回的输入结算此账本；拒绝启动时必须尚未接收材料。 */
    protected final boolean runSingleWithRecoverablePrivateLedger(ServerPlayer player, List<IngredientSpec> specs,
            BiPredicate<ServerPlayer, List<ItemStack>> starter) {
        return runSingleWithPrivateLedger(player, specs, starter, true);
    }

    private boolean runSingleWithPrivateLedger(ServerPlayer player, List<IngredientSpec> specs,
            BiPredicate<ServerPlayer, List<ItemStack>> starter, boolean retainLedger) {
        if (specs == null || specs.isEmpty()) return false;
        List<ItemStack> materials = new ArrayList<>(specs.size());
        try (ExtractionLedger privateLedger = materialAccess().newLedger()) {
            CraftStorageEndpoint endpoint = storageEndpoint();
            if (endpoint == null) return false;
            privateLedger.setStorageEndpoint(endpoint);
            for (IngredientSpec spec : specs) {
                if (spec == null || spec.isEmpty()) continue;
                ItemStack reserved = privateLedger.usesTaskAccount()
                        ? privateLedger.reserveAssigned(spec.ingredient(), spec.count(), player, endpoint)
                        : privateLedger.reserve(spec.ingredient(), spec.count(), endpoint, player, myDim, myPos);
                if (reserved.isEmpty()) return false;
                materials.add(reserved.copy());
            }
            if (!privateLedger.commitToEndpoint(endpoint, player)) return false;
            this.usingSharedLedger = false;
            if (starter.test(player, materials)) {
                if (retainLedger) ledger = privateLedger;
                return true;
            }
            if (retainLedger) {
                privateLedger.refundCommittedToEndpoint(endpoint, player);
            } else {
                for (ItemStack mat : materials) {
                    if (!mat.isEmpty()) refundMaterial(player, mat);
                }
            }
            return false;
        }
    }

    // ── Shared inventory, slot capacity, recovery & refund utils ─

    protected boolean drainExistingContents(IItemHandler handler) {
        return drainExistingContents(handler, false);
    }

    /** 灵魂锅原有兼容规则：完全无法提取时，交给后续逐槽检查。 */
    protected final boolean drainExistingContentsAllowingNoExtraction(IItemHandler handler) {
        return drainExistingContents(handler, true);
    }

    private boolean drainExistingContents(IItemHandler handler, boolean allowNoExtraction) {
        boolean drained = true;
        boolean changed = false;
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            ItemStack existing = handler.getStackInSlot(slot);
            if (existing.isEmpty()) continue;
            ItemStack removed = handler.extractItem(slot, existing.getCount(), false);
            if (removed.isEmpty()) {
                drained = false;
                continue;
            }
            changed = true;
            refundToStorageOrPlayer(removed.copy());
            if (!handler.getStackInSlot(slot).isEmpty()) drained = false;
        }
        return drained || allowNoExtraction && !changed;
    }

    protected void refundToStorageOrPlayer(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        ItemStack leftover = insertIntoStorage(player, stack, false);
        if (!leftover.isEmpty() && player != null) {
            ItemHandlerHelper.giveItemToPlayer(player, leftover);
        }
    }

    protected static ItemStack extractOwnedFromSlot(IItemHandler handler, int slot, @Nullable ItemStack expected) {
        if (expected == null || expected.isEmpty()) return ItemStack.EMPTY;
        ItemStack visible = handler.getStackInSlot(slot);
        if (visible.isEmpty() || !ItemStack.isSameItemSameTags(visible, expected)) return ItemStack.EMPTY;
        return handler.extractItem(slot, Math.min(visible.getCount(), expected.getCount()), false);
    }

    protected static boolean sameNonEmpty(ItemStack left, ItemStack right) {
        return !left.isEmpty() && !right.isEmpty() && ItemStack.isSameItemSameTags(left, right);
    }

    protected static int slotCapacity(IItemHandler handler, int slot, ItemStack prototype) {
        return Math.max(1, Math.min(handler.getSlotLimit(slot), prototype.getMaxStackSize()));
    }

    public static int bufferedOperationCapacity(int configuredLimit,
                                                List<InputBufferContract.InputSlot> inputs,
                                                int outputPerOperation, int outputCapacity) {
        if (configuredLimit <= 0 || inputs == null || inputs.isEmpty()
                || outputPerOperation <= 0 || outputCapacity <= 0) return 0;
        int operations = Math.min(configuredLimit, outputCapacity / outputPerOperation);
        for (InputBufferContract.InputSlot input : inputs) {
            if (input == null || input.perOperation() <= 0 || input.capacity() <= 0) return 0;
            operations = Math.min(operations, input.capacity() / input.perOperation());
        }
        return Math.max(0, operations);
    }

    @Nullable
    protected static InputBufferPlan.InputSlot inputByEntryId(InputBufferPlan plan, String entryId) {
        List<InputBufferPlan.InputSlot> inputs = plan.inputs();
        for (int i = 0, n = inputs.size(); i < n; i++) {
            InputBufferPlan.InputSlot slot = inputs.get(i);
            if (entryId.equals(slot.entryId())) return slot;
        }
        return null;
    }

    protected static ItemStack ingredientPrototype(@Nullable IngredientSpec spec) {
        if (spec == null || spec.ingredient() == null) return ItemStack.EMPTY;
        for (ItemStack candidate : spec.ingredient().getItems()) {
            if (candidate != null && !candidate.isEmpty()) return candidate.copy();
        }
        return ItemStack.EMPTY;
    }

    // ── Safe config & MethodHandle reflection helpers ───────────

    protected static boolean safeConfigBool(ForgeConfigSpec.BooleanValue value) {
        try {
            return value.get();
        } catch (IllegalStateException | NullPointerException ignored) {
            return false;
        }
    }

    protected static int safeConfigInt(ForgeConfigSpec.IntValue value) {
        try {
            return Math.max(1, value.get());
        } catch (IllegalStateException | NullPointerException ignored) {
            return 1;
        }
    }

    @Nullable
    protected static IItemHandler findItemHandler(@Nullable BlockEntity be, String... fieldOrMethodNames) {
        if (be == null) return null;
        for (String name : fieldOrMethodNames) {
            MethodHandle getter = Reflect.getterHandle(be.getClass(), name);
            if (getter != null) {
                Object val = Reflect.read(getter, be);
                if (val instanceof IItemHandler handler) return handler;
            }
            MethodHandle method = Reflect.methodHandle(be.getClass(), name);
            if (method != null) {
                Object val = Reflect.call(method, be);
                if (val instanceof IItemHandler handler) return handler;
            }
        }
        return be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
    }

    @Nullable
    protected static net.minecraftforge.fluids.capability.IFluidHandler findFluidHandler(
            @Nullable BlockEntity be, String... fieldOrMethodNames) {
        if (be == null) return null;
        for (String name : fieldOrMethodNames) {
            MethodHandle getter = Reflect.getterHandle(be.getClass(), name);
            if (getter != null) {
                Object val = Reflect.read(getter, be);
                if (val instanceof net.minecraftforge.fluids.capability.IFluidHandler handler) return handler;
            }
            MethodHandle method = Reflect.methodHandle(be.getClass(), name);
            if (method != null) {
                Object val = Reflect.call(method, be);
                if (val instanceof net.minecraftforge.fluids.capability.IFluidHandler handler) return handler;
            }
        }
        return be.getCapability(ForgeCapabilities.FLUID_HANDLER).resolve().orElse(null);
    }

    @Nullable
    protected BlockEntity findNearbyBlockEntity(Predicate<BlockEntity> predicate) {
        if (myLevel == null || myPos == null) return null;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be != null && predicate.test(be)) return be;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = -1; dy <= 1; dy++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    BlockPos check = myPos.offset(dx, dy, dz);
                    be = myLevel.getBlockEntity(check);
                    if (be != null && predicate.test(be)) {
                        myPos = check.immutable();
                        return be;
                    }
                }
            }
        }
        return null;
    }

    protected boolean isHeatedAt(@Nullable BlockEntity be) {
        return isHeatedAt(be, myPos);
    }

    protected boolean isHeatedAt(@Nullable BlockEntity be, @Nullable BlockPos pos) {
        if (be == null || myLevel == null || pos == null) {
            RsiCore.LOGGER.debug("热源判定缺少机器、维度或坐标：{}", pos);
            return false;
        }
        MethodHandle method;
        try {
            method = Reflect.methodHandle(be.getClass(), "isHeated", Level.class, BlockPos.class);
        } catch (LinkageError failure) {
            RsiCore.LOGGER.debug("无法解析 {} 在 {} 的热源判定方法", be.getClass().getName(), pos, failure);
            return false;
        }
        if (method == null) {
            RsiCore.LOGGER.debug("找不到 {} 在 {} 的热源判定方法", be.getClass().getName(), pos);
            return false;
        }
        Object result = Reflect.callWithArgs(method, be, myLevel, pos);
        if (result instanceof Boolean heated) return heated;
        RsiCore.LOGGER.debug("{} 在 {} 的热源判定未返回布尔值", be.getClass().getName(), pos);
        return false;
    }

    protected static boolean callBooleanMethod(@Nullable Object target, String methodName) {
        if (target == null) return false;
        MethodHandle mh = Reflect.methodHandle(target.getClass(), methodName);
        return Boolean.TRUE.equals(Reflect.call(mh, target));
    }

    protected static int readIntField(@Nullable Object target, int fallback, String... names) {
        if (target == null) return fallback;
        MethodHandle mh = Reflect.getterHandle(target.getClass(), names);
        return Reflect.readInt(mh, target, fallback);
    }
}
