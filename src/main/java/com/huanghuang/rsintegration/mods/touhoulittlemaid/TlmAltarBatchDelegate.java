package com.huanghuang.rsintegration.mods.touhoulittlemaid;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.mods.common.WorldDropRitualDelegate;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.reflection.probes.TLMReflection;
import com.huanghuang.rsintegration.storage.service.StorageRestockSupport;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.items.ItemStackHandler;
import net.minecraftforge.registries.ForgeRegistries;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Batch delegate for Touhou Little Maid altar multiblock crafting. */
public final class TlmAltarBatchDelegate extends WorldDropRitualDelegate {

    private static final ResourceLocation PP_ID = new ResourceLocation(ModIds.TOUHOU_LITTLE_MAID, "power_point");

    private Object altar;
    private Object blockAltar;
    @Nullable private BlockPos centrePos;
    @Nullable private AABB outputCaptureRegion;
    @Nullable private TaskOutputReception.Writer production;
    private boolean craftEverConfirmed;
    @Nullable private ExtractionLedger powerTopUpLedger;
    private float powerBeforeTopUp;
    private int reservedPowerPointItems;
    private boolean powerTopUpApplied;
    private int plannedOperationCount = 1;
    private boolean batchPowerProvisioned;

    private List<BlockPos> storagePositions;
    private List<Object> storageBlockEntities;
    private boolean[] slotsFilled;

    @Override
    public void prepareOperationCount(int totalOperations) {
        int normalized = Math.max(1, totalOperations);
        if (plannedOperationCount != normalized) {
            plannedOperationCount = normalized;
            batchPowerProvisioned = false;
        }
    }

    @SuppressWarnings("unchecked")
    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (TLMReflection.altarBEClass == null || TLMReflection.blockAltarClass == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.batch.error.mod_missing", "Touhou Little Maid"));
            return false;
        }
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

        if (!level.isLoaded(pos)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.error.chunk_unloaded"));
            return false;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || !TLMReflection.altarBEClass.isInstance(be)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.tlm.error.altar_not_found"));
            return false;
        }
        this.altar = be;
        TlmAltarStructure.Resolved resolved = TlmAltarStructure.resolve(level, be);
        if (resolved != null) {
            this.myPos = resolved.mainPos();
            this.altar = resolved.mainEntity();
            this.outputCaptureRegion = resolved.bounds();
        }
        if (Reflect.call(Reflect.methodHandle(altar.getClass(), "getStorageState"), altar) == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.tlm.error.multiblock_incomplete"));
            return false;
        }
        this.blockAltar = level.getBlockState(myPos).getBlock();

        this.recipe = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (recipe != null && TLMReflection.altarRecipeClass != null && !TLMReflection.altarRecipeClass.isInstance(recipe)) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.generic.error.wrong_recipe_type_detail", recipeId, "AltarRecipe", recipe.getClass().getSimpleName()));
            return false;
        }

        Object posList = Reflect.call(Reflect.methodHandle(altar.getClass(), "getCanPlaceItemPosList"), altar);
        this.storagePositions = posList == null ? null
                : (List<BlockPos>) Reflect.call(Reflect.methodHandle(posList.getClass(), "getData"), posList);
        if (storagePositions == null || storagePositions.isEmpty()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.tlm.error.multiblock_incomplete"));
            return false;
        }

        Object blockPosData = Reflect.call(Reflect.methodHandle(altar.getClass(), "getBlockPosList"), altar);
        List<BlockPos> allPositions = blockPosData == null ? null
                : (List<BlockPos>) Reflect.call(Reflect.methodHandle(blockPosData.getClass(), "getData"), blockPosData);
        if (allPositions != null && !allPositions.isEmpty()) {
            for (BlockPos bp : allPositions) {
                if (!level.hasChunkAt(bp)) {
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.error.chunk_unloaded"));
                    return false;
                }
            }
            int targetY = myPos.getY() - 2, count = 0;
            long sumX = 0, sumZ = 0;
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (BlockPos bp : allPositions) {
                minX = Math.min(minX, bp.getX()); minY = Math.min(minY, bp.getY()); minZ = Math.min(minZ, bp.getZ());
                maxX = Math.max(maxX, bp.getX()); maxY = Math.max(maxY, bp.getY()); maxZ = Math.max(maxZ, bp.getZ());
                if (bp.getY() == targetY) { sumX += bp.getX(); sumZ += bp.getZ(); count++; }
            }
            if (count == 8) {
                this.centrePos = new BlockPos((int) (sumX / 8L), targetY, (int) (sumZ / 8L));
                BlockPos spawnPos = centrePos.above(2);
                AABB spawnBox = new AABB(spawnPos).inflate(1.0);
                this.outputCaptureRegion = outputCaptureRegion == null
                        ? new AABB(minX, Math.min(minY, spawnPos.getY()), minZ,
                                maxX + 1, Math.max(maxY + 1, spawnPos.getY() + 1), maxZ + 1).inflate(1.0)
                        : outputCaptureRegion.minmax(spawnBox);
            }
        }

        this.storageBlockEntities = new ArrayList<>(storagePositions.size());
        for (BlockPos p : storagePositions) {
            if (!level.hasChunkAt(p)) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.error.chunk_unloaded"));
                return false;
            }
            BlockEntity storageBe = level.getBlockEntity(p);
            storageBlockEntities.add(storageBe != null && TLMReflection.altarBEClass.isInstance(storageBe) ? storageBe : null);
        }
        this.slotsFilled = new boolean[storagePositions.size()];
        if (!areAllHandlersEmpty()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.tlm.error.handler_not_empty"));
            return false;
        }
        float powerCost = readPowerCost(recipe);
        if (powerCost > 0) {
            Float current = readCurrentPower(player);
            if (current != null && current < powerCost) {
                CraftChatNotifier.sendWarn(player, Component.translatable(
                        "rsi.tlm.warn.insufficient_power_bind", String.format("%.1f", current), String.format("%.1f", powerCost)));
            }
        }
        return true;
    }

    @Override
    public PreparationResult prepare(ServerPlayer player, ResourceLocation recipeId,
                                     @Nullable ResourceLocation dim, BlockPos pos) {
        if (!validateAndInit(player, recipeId, dim, pos)) {
            return PreparationResult.retry("altar validation did not accept the machine yet");
        }
        float cost = readPowerCost(recipe);
        if (cost > 0) {
            Float current = readCurrentPower(player);
            if (current != null && current < cost
                    && countPowerPointItems(player, dim, pos, storageEndpoint()) < powerItemsNeeded(current, cost)) {
                return PreparationResult.waiting("insufficient altar power",
                        Component.translatable("rsi.tlm.info.waiting_power",
                                String.format("%.1f", current), String.format("%.1f", cost)));
            }
        }
        return PreparationResult.ready();
    }

    @Override
    protected List<IngredientSpec> recipeSlots() {
        if (recipe == null) return null;
        List<Ingredient> ings = recipe.getIngredients();
        if (ings.isEmpty()) return null;
        List<IngredientSpec> specs = new ArrayList<>(ings.size());
        for (Ingredient ing : ings) if (!ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
        return specs.isEmpty() ? null : specs;
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        this.player = player;
        this.ledger = materialAccess().newLedger();
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        }
        this.ledger.setStorageEndpoint(storageEndpoint());
        this.craftEverConfirmed = false;
        this.usingSharedLedger = false;
        clearSlotsFilled();

        if (!verifyLiveAltarAndEmptyHandlers(player) || recipe == null) return false;
        List<Ingredient> ingredients = recipe.getIngredients();
        List<ItemStack> templates = new ArrayList<>();
        for (Ingredient ing : ingredients) {
            if (ing.isEmpty()) continue;
            ItemStack t = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, ing, 1, ledger);
            if (t.isEmpty()) return false;
            templates.add(t);
        }
        if (templates.size() > storageBlockEntities.size()) return false;
        if (!reservePowerTopUp(player, ledger, false)) return false;
        if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;
        if (!applyReservedPowerTopUp(player)) {
            ledger.refundCommittedToEndpoint(storageEndpoint(), player);
            return false;
        }
        return placeAndTriggerAltar(resolveMachineLevel(player), templates);
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                          ExtractionLedger sharedLedger) {
        this.player = player;
        this.sharedLedger = sharedLedger;
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        }
        this.usingSharedLedger = true;
        this.craftEverConfirmed = false;
        clearSlotsFilled();

        if (!verifyLiveAltarAndEmptyHandlers(player) || materials.size() > storageBlockEntities.size()) return false;
        if (!reservePowerTopUp(player, materialAccess().newLedger(), true) || !applyReservedPowerTopUp(player)) {
            return false;
        }
        return placeAndTriggerAltar(resolveMachineLevel(player), materials);
    }

    private boolean verifyLiveAltarAndEmptyHandlers(ServerPlayer player) {
        ServerLevel level = resolveMachineLevel(player);
        if (myPos != null && level.isLoaded(myPos)) {
            BlockEntity current = level.getBlockEntity(myPos);
            if (current == null || current.isRemoved()) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.error.machine_missing"));
                if (ledger != null && ledger.isCommitted()) ledger.refundCommittedToEndpoint(storageEndpoint(), player);
                return false;
            }
        }
        return areAllHandlersEmpty();
    }

    private boolean placeAndTriggerAltar(ServerLevel level, List<ItemStack> stacks) {
        try {
            int slot = 0;
            for (ItemStack stack : stacks) {
                if (stack == null || stack.isEmpty()) continue;
                if (slot >= storageBlockEntities.size()) break;
                Object storageBe = storageBlockEntities.get(slot);
                if (storageBe == null || !level.isLoaded(storagePositions.get(slot))) { rollbackAll(); return false; }
                ItemStackHandler handler = altarHandler(storageBe);
                if (handler == null) { rollbackAll(); return false; }
                handler.setStackInSlot(0, stack.copy());
                slotsFilled[slot] = true;
                ((BlockEntity) storageBe).setChanged();
                Reflect.call(Reflect.methodHandle(storageBe.getClass(), "refresh"), storageBe);
                slot++;
            }
        } catch (Exception e) {
            RsiCore.LOGGER.error("[RSI-Batch-TLM] Material placement failed", e);
            rollbackAll();
            return false;
        }
        if (!invokeAltarCraft(level) || !areAllHandlersEmpty()) {
            rollbackAll();
            return false;
        }
        this.craftEverConfirmed = true;
        finishPowerTopUp();
        return true;
    }

    @Override protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) { return craftEverConfirmed; }
    @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(this::takeResult, outputContract()); }
    @Override public void bindProduction(TaskOutputReception.Writer writer) { production = writer; }

    @Override
    public OutputContract outputContract() {
        if (!(recipe instanceof TlmAltarOutputHook)) return OutputContract.none();
        ItemStack expected = getExpectedOutput();
        if (expected == null) return OutputContract.none();
        return new OutputContract(List.of(new OutputContract.Port(
                "touhou_little_maid:altar:output", null, outputPrototype(expected), expected.getCount(),
                OutputContract.Kind.PRIMARY, OutputContract.Source.WORLD)));
    }

    private ItemStack outputPrototype(ItemStack expected) {
        ItemStack proto = expected.copy();
        if (new TlmAltarRecipeHandler().hasRuntimeDependentPrimaryNbt(recipe)) proto.setTag(null);
        return proto;
    }

    void armAltarOutput(TlmAltarOutputHook hook, ServerLevel level) {
        if (production == null || recipe == null) return;
        ItemStack expected = ModRecipeHandlers.tryGetUncachedResultItem(recipe, level.registryAccess());
        if (expected.isEmpty()) return;
        var decl = MaterialKey.of(outputPrototype(expected));
        TaskOutputReception.Writer receiver = production;
        hook.rsi$setAltarOutputReceiver(entity -> entity instanceof ItemEntity item && item.level() == level
                && MaterialMatcher.matchesOutputDeclaration(decl, item.getItem()) && receiver.tryHold(item.getItem()));
    }

    private ItemStack takeResult(ServerPlayer player) {
        if (recipe instanceof TlmAltarOutputHook) return ItemStack.EMPTY;
        ServerLevel level = resolveMachineLevel(player);
        BlockPos scanCenter = centrePos != null ? centrePos : myPos;
        AABB scanRegion = outputCaptureRegion != null ? outputCaptureRegion : new AABB(scanCenter.above(2)).inflate(2.0);
        ItemStack expected = getExpectedOutput();
        if (expected == null || expected.isEmpty()) return ItemStack.EMPTY;
        for (ItemEntity entity : level.getEntitiesOfClass(ItemEntity.class, scanRegion)) {
            if (!entity.isRemoved() && !entity.getItem().isEmpty() && ItemStack.isSameItem(expected, entity.getItem())) {
                ItemStack copy = entity.getItem().copy();
                entity.discard();
                return copy;
            }
        }
        return ItemStack.EMPTY;
    }

    @Override protected void clearMachineState(BlockEntity be, ServerPlayer player) { rollbackAll(); resetLocal(); }
    @Override public void cleanup(@NotNull ServerPlayer player) { clearHandlers(); resetLocal(); }

    private void resetLocal() {
        resetState();
        craftEverConfirmed = false;
        plannedOperationCount = 1;
        batchPowerProvisioned = false;
        clearSlotsFilled();
    }

    @Override public ItemStack getExpectedOutput() {
        if (recipe == null || machineServer == null) return null;
        ItemStack out = ModRecipeHandlers.tryGetUncachedResultItem(recipe, machineServer.registryAccess());
        return out.isEmpty() ? null : out;
    }

    @Override public AABB getOutputCaptureRegion() {
        if (recipe instanceof TlmAltarOutputHook) return null;
        if (outputCaptureRegion != null) return outputCaptureRegion;
        BlockPos base = centrePos != null ? centrePos : myPos;
        return base == null ? null : new AABB(base.above(2)).inflate(2.0);
    }

    // ── Power & handler helpers ─────────────────────────────────

    static int powerItemsNeeded(float current, float cost) {
        if (!Float.isFinite(current) || !Float.isFinite(cost) || cost <= current) return 0;
        return Math.max(0, (int) Math.ceil((double) cost - current - 1.0e-6d));
    }

    private boolean checkPower(ServerPlayer player) {
        if (powerCapToken() == null || recipe == null) return true;
        float cost = readPowerCost(recipe);
        if (cost <= 0) return true;
        Float current = readCurrentPower(player);
        if (current == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.tlm.error.no_power"));
            return false;
        }
        if (current < cost) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.tlm.error.insufficient_power", String.format("%.1f", current), String.format("%.1f", cost)));
            return false;
        }
        return true;
    }

    private boolean reservePowerTopUp(ServerPlayer player, ExtractionLedger targetLedger, boolean commitSeparately) {
        if (targetLedger.storageEndpoint() == null) targetLedger.setStorageEndpoint(storageEndpoint());
        Float current = readCurrentPower(player);
        float cost = readPowerCost(recipe);
        if (current == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.tlm.error.no_power"));
            return false;
        }
        if (commitSeparately && batchPowerProvisioned) return true;
        int needed = powerItemsNeeded(current, cost * Math.max(1, plannedOperationCount));
        if (needed == 0) return true;
        var item = ForgeRegistries.ITEMS.getValue(PP_ID);
        if (item == null) return false;
        if (targetLedger.reserveExactAcrossNetworkAndInventory(new ItemStack(item), needed, storageEndpoint(), player).isEmpty()) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.tlm.error.insufficient_power", String.format("%.1f", current), String.format("%.1f", cost)));
            return false;
        }
        if (commitSeparately && !targetLedger.commitToEndpoint(storageEndpoint(), player)) return false;
        powerTopUpLedger = commitSeparately ? targetLedger : null;
        powerBeforeTopUp = current;
        reservedPowerPointItems = needed;
        powerTopUpApplied = false;
        return true;
    }

    private boolean applyReservedPowerTopUp(ServerPlayer player) {
        if (reservedPowerPointItems == 0) return checkPower(player);
        Object cap = resolvePowerCapability(player);
        MethodHandle add = cap == null ? null : Reflect.methodHandle(cap.getClass(), "add", float.class);
        if (add != null) {
            Reflect.callWithArgs(add, cap, (float) reservedPowerPointItems);
            powerTopUpApplied = true;
            Float after = readCurrentPower(player);
            if (after != null && after + 1.0e-6f >= readPowerCost(recipe)) return true;
        }
        rollbackPowerTopUp();
        return false;
    }

    private void rollbackPowerTopUp() {
        if (powerTopUpApplied && player != null) {
            Object cap = resolvePowerCapability(player);
            if (cap != null) Reflect.callWithArgs(Reflect.methodHandle(cap.getClass(), "set", float.class), cap, powerBeforeTopUp);
        }
        if (powerTopUpLedger != null && powerTopUpLedger.isCommitted()) {
            powerTopUpLedger.refundCommittedToEndpoint(storageEndpoint(), player);
        }
        clearPowerTopUpState();
    }

    private void finishPowerTopUp() {
        if (powerTopUpLedger != null) powerTopUpLedger.reset();
        if (usingSharedLedger && plannedOperationCount > 1) batchPowerProvisioned = true;
        clearPowerTopUpState();
    }

    private void clearPowerTopUpState() {
        powerTopUpLedger = null; powerBeforeTopUp = 0f; reservedPowerPointItems = 0; powerTopUpApplied = false;
    }

    private boolean areAllHandlersEmpty() {
        if (storageBlockEntities == null) return true;
        for (Object storageBe : storageBlockEntities) {
            if (storageBe == null) continue;
            ItemStackHandler h = altarHandler(storageBe);
            if (h == null || !h.getStackInSlot(0).isEmpty()) return false;
        }
        return true;
    }

    private boolean invokeAltarCraft(ServerLevel level) {
        TlmAltarOutputHook hook = recipe instanceof TlmAltarOutputHook nativeRecipe ? nativeRecipe : null;
        MethodHandle mh = Reflect.methodHandle(TLMReflection.blockAltarClass, "altarCraft",
                Level.class, TLMReflection.altarBEClass, Player.class);
        if (mh == null) return false;
        try {
            if (hook != null) armAltarOutput(hook, level);
            mh.invokeWithArguments(blockAltar, level, altar, player);
            return true;
        } catch (Throwable t) {
            RsiCore.LOGGER.error("[RSI-Batch-TLM] altarCraft failed", t);
            return false;
        } finally {
            if (hook != null) hook.rsi$setAltarOutputReceiver(null);
        }
    }

    private void rollbackAll() { rollbackPowerTopUp(); clearHandlers(); }

    private void clearHandlers() {
        if (storageBlockEntities == null || slotsFilled == null) return;
        boolean refundToRS = player == null;
        ServerLevel machineLevel = resolveMachineLevel(player);
        for (int i = 0; i < storageBlockEntities.size(); i++) {
            if (!slotsFilled[i]) continue;
            Object storageBe = storageBlockEntities.get(i);
            ItemStackHandler h = storageBe == null ? null : altarHandler(storageBe);
            if (h == null) continue;
            ItemStack stack = h.getStackInSlot(0);
            if (stack.isEmpty()) continue;
            if (!usingSharedLedger && refundToRS) {
                if (storageEndpoint() != null) {
                    ItemStack rem = insertIntoStorage(player, stack, false);
                    if (!rem.isEmpty() && player != null) ItemHandlerHelper.giveItemToPlayer(player, rem);
                } else if (player != null) {
                    ItemHandlerHelper.giveItemToPlayer(player, stack);
                }
            }
            if (machineLevel != null && machineLevel.isLoaded(storagePositions.get(i))) {
                h.setStackInSlot(0, ItemStack.EMPTY);
                ((BlockEntity) storageBe).setChanged();
                Reflect.call(Reflect.methodHandle(storageBe.getClass(), "refresh"), storageBe);
            }
        }
    }

    private void clearSlotsFilled() { if (slotsFilled != null) Arrays.fill(slotsFilled, false); }

    @Nullable private static ItemStackHandler altarHandler(Object storageBe) {
        Object val = Reflect.read(Reflect.getterHandle(TLMReflection.altarBEClass, "handler"), storageBe);
        return val instanceof ItemStackHandler h ? h : null;
    }

    @Nullable private static Object powerCapToken() {
        return TLMReflection.powerCapProviderClass == null ? null
                : Reflect.read(Reflect.getterHandle(TLMReflection.powerCapProviderClass, "POWER_CAP"), null);
    }

    @Nullable private static Object resolvePowerCapability(ServerPlayer player) {
        Object token = powerCapToken();
        return token == null ? null : player.getCapability((Capability<?>) token).resolve().orElse(null);
    }

    private static float readPowerCost(@Nullable Recipe<?> recipe) {
        if (recipe == null) return 0f;
        Object v = Reflect.call(Reflect.methodHandle(recipe.getClass(), "getPowerCost"), recipe);
        return v instanceof Number n ? n.floatValue() : 0f;
    }

    @Nullable private static Float readCurrentPower(ServerPlayer player) {
        Object cap = resolvePowerCapability(player);
        Object v = cap == null ? null : Reflect.call(Reflect.methodHandle(cap.getClass(), "get"), cap);
        return v instanceof Number n ? n.floatValue() : null;
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        return getPlanWarnings(player, recipe, dim, pos, null);
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos,
                                                  @Nullable CraftStorageEndpoint selectedEndpoint) {
        List<Component> warnings = new ArrayList<>();
        float cost = readPowerCost(recipe);
        if (cost <= 0) return warnings;
        Float cap = readCurrentPower(player);
        CraftStorageEndpoint endpoint = selectedEndpoint != null ? selectedEndpoint : StorageRestockSupport.resolve(player).orElse(null);
        float totalPower = (cap == null ? 0f : cap) + countPowerPointItems(player, dim, pos, endpoint);
        if (totalPower < cost) {
            warnings.add(Component.translatable("rsi.tlm.warn.insufficient_power_points",
                    String.format("%.1f", totalPower), String.format("%.1f", cost)));
        }
        return warnings;
    }

    private static int countPowerPointItems(ServerPlayer player, @Nullable ResourceLocation dim,
                                            @Nullable BlockPos pos, @Nullable CraftStorageEndpoint endpoint) {
        int count = 0;
        for (ItemStack s : player.getInventory().items) if (isPowerPoint(s)) count += s.getCount();
        CraftStorageEndpoint resolved = endpoint;
        if (resolved == null && dim != null && pos != null) {
            resolved = CraftEndpointSelection.resolveEndpointForCraft(
                    player, ResourceKey.create(Registries.DIMENSION, dim), pos).orElse(null);
        }
        if (resolved != null) {
            var snap = resolved.snapshot(player).snapshot().orElse(null);
            if (snap != null) {
                for (var e : snap.items()) {
                    if (isPowerPoint(e.stack())) count = (int) Math.min(Integer.MAX_VALUE, (long) count + e.amount());
                }
            }
        }
        return count;
    }

    private static boolean isPowerPoint(ItemStack s) {
        return !s.isEmpty() && PP_ID.equals(ForgeRegistries.ITEMS.getKey(s.getItem()));
    }
}
