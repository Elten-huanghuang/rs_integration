package com.huanghuang.rsintegration.mods.embers;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.reflection.probes.EmbersReflection;
import com.huanghuang.rsintegration.util.ChunkUtils;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.IItemHandlerModifiable;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.registries.ForgeRegistries;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Batch delegate for Embers Alchemy Tablet (deterministic mode). */
public final class EreAlchemyBatchDelegate extends AbstractBatchDelegate {
    private static final String LOG_TAG = "[RSI-Embers]";
    private static final ResourceLocation ALCHEMY_TABLET_BLOCK_ID =
            new ResourceLocation("embers", "alchemy_tablet");

    private ServerLevel level;
    private BlockPos machinePos;
    private Object recipe;
    private List<Ingredient> code;
    private MaterialPlan materials;
    private Object tablet;
    private List<PedestalInfo> pedestals;
    private boolean craftStarted;
    private boolean waitingForEmber;
    private long emberWaitDeadline;
    private final List<ItemStack> retainedCatalysts = new ArrayList<>();
    private boolean reusingCatalysts;
    @Nullable private EreAlchemyLock.Lease lockLease;
    @Nullable private ServerPlayer player;
    private CraftObservation ignitionState;

    @Override
    public MaterialPlan materialPlan() {
        return materials == null ? MaterialPlan.privateExtraction() : materials;
    }

    @Override
    @SuppressWarnings("unchecked")
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        this.player = player;
        this.machinePos = pos;
        TabletValidation valid = validateTabletAndRecipe(player, recipeId, dim, pos, LOG_TAG);
        if (valid == null) return false;
        this.level = valid.level();
        this.tablet = valid.tablet();
        this.recipe = valid.recipe();

        this.code = EreAlchemyCalcDelegate.computeCode(valid.recipe(), level.getSeed());
        List<Ingredient> inputs = readField(recipe, "inputs") instanceof List<?> list
                ? (List<Ingredient>) list : Collections.emptyList();
        Ingredient tabletIngredient = readField(recipe, "tablet") instanceof Ingredient ing ? ing : null;
        if (inputs.size() != code.size()) {
            RsiCore.LOGGER.warn("{} Code/input count mismatch: {} code entries, {} inputs",
                    LOG_TAG, code.size(), inputs.size());
            return false;
        }
        this.materials = EreAlchemyMaterials.create(tabletIngredient, code, inputs);
        this.pedestals = scanPedestals(level, pos);
        if (pedestals.size() < code.size()) {
            RsiCore.LOGGER.warn("{} Pedestal count mismatch: {} available, {} needed",
                    LOG_TAG, pedestals.size(), code.size());
            CraftChatNotifier.sendError(player, !ChunkUtils.isAreaLoaded(level, pos, 3)
                    ? Component.translatable("rsi.embers.error.scan_area_unloaded")
                    : Component.translatable("rsi.embers.error.pedestals_insufficient", code.size(), pedestals.size()));
            return false;
        }
        if (storageEndpoint() == null) setStorageEndpoint(CraftStorageEndpoints.resolveDefault(player).orElse(null));
        this.lockLease = EreAlchemyLock.tryAcquire(level.dimension(), pos, player.getUUID());
        if (lockLease == null) return false;
        recycleBlockingItems(level, pos, pedestals, player, storageEndpoint());
        if (!verifyPedestalsReady(level, pedestals, player, LOG_TAG)) return false;
        RsiCore.LOGGER.debug("{} validateAndInit OK: recipe={} pedestals={}", LOG_TAG, recipeId, pedestals.size());
        return true;
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                          ExtractionLedger sharedLedger) {
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        if (tablet == null || pedestals == null || code == null) return false;
        if (!checkTabletReadyForStart(player, level, machinePos, tablet, ledger, storageEndpoint(), LOG_TAG)) return false;
        int expectedCount = this.materials != null ? this.materials.entries().size() : 1 + 2 * code.size();
        if (materials.size() < expectedCount) {
            RsiCore.LOGGER.error("{} Material count mismatch: expected >= {}, got {}",
                    LOG_TAG, expectedCount, materials.size());
            return false;
        }
        if (reusingCatalysts && !hasCompleteRetainedCatalysts()) return false;
        EmbersBeamCannonIgnition.Result ignition = placeAndIgnite(
                level, machinePos, tablet, pedestals, code.size(),
                readField(recipe, "tablet") instanceof Ingredient, materials,
                reusingCatalysts ? retainedCatalysts : null, player,
                () -> { clearAllSlots(); releaseAlchemyLease(); }, LOG_TAG);
        if (ignition == null) return false;
        this.reusingCatalysts = false;
        if (ignition == EmbersBeamCannonIgnition.Result.INSUFFICIENT_EMBER) {
            this.waitingForEmber = true;
            this.emberWaitDeadline = level.getGameTime() + EmbersBeamCannonIgnition.ENERGY_WAIT_TICKS;
        } else {
            this.craftStarted = true;
        }
        return true;
    }

    @Override
    protected CraftObservation observeMachineCraft(ServerLevel level, BlockEntity be) {
        return ignitionState != null ? ignitionState : super.observeMachineCraft(level, be);
    }

    @Override
    public void advance(ServerLevel current) {
        ignitionState = null;
        if (!waitingForEmber) return;
        ServerLevel lvl = resolveMachineLevel(current);
        if (lvl == null || !lvl.hasChunkAt(machinePos)) return;
        BlockEntity machine = lvl.getBlockEntity(machinePos);
        if (machine != null && !machine.isRemoved()) ignitionState = advanceIgnition(lvl, machine);
    }

    private CraftObservation advanceIgnition(ServerLevel lvl, BlockEntity be) {
        EmbersBeamCannonIgnition.Result ignition = EmbersBeamCannonIgnition.ignite(lvl, machinePos, be);
        if (ignition == EmbersBeamCannonIgnition.Result.STARTED) {
            this.waitingForEmber = false;
            this.craftStarted = true;
            RsiCore.LOGGER.debug("{} Beam Cannon reached 1000 Ember and started the Alchemy Tablet", LOG_TAG);
            return workingObservation();
        }
        if (ignition == EmbersBeamCannonIgnition.Result.INSUFFICIENT_EMBER && lvl.getGameTime() < emberWaitDeadline) {
            return workingObservation();
        }
        if (player != null) CraftChatNotifier.sendError(player, ignition.translationKey());
        if (ignition == EmbersBeamCannonIgnition.Result.INSUFFICIENT_EMBER) {
            RsiCore.LOGGER.warn("{} Beam Cannon still below 1000 Ember after 10 seconds", LOG_TAG);
            return failObservation("Beam Cannon did not reach 1000 Ember within 10 seconds");
        }
        RsiCore.LOGGER.warn("{} Beam Cannon ignition failed while waiting for Ember: {}", LOG_TAG, ignition);
        return failObservation("Beam Cannon ignition failed: " + ignition);
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        if (tablet == null) return true;
        int progress = readIntField(be, "progress", -1);
        boolean complete = craftStarted && progress == 0;
        if (complete) RsiCore.debug("{} isCraftComplete=TRUE: craftStarted={} progress={}", LOG_TAG, craftStarted, progress);
        return complete;
    }

    @Override public void releasePreparationResources() { releaseAlchemyLease(); }
    @Override public void cleanup(@NotNull ServerPlayer player) { releaseAlchemyLease(); }
    @Override public BlockPos getMachinePos() { return machinePos != null ? machinePos : BlockPos.ZERO; }
    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.single(this::takeResult, outputContract());
    }

    private void releaseAlchemyLease() {
        if (lockLease == null) return;
        EreAlchemyLock.release(lockLease);
        lockLease = null;
    }

    private ItemStack takeResult(ServerPlayer player) {
        this.craftStarted = false;
        this.waitingForEmber = false;
        if (tablet == null) return ItemStack.EMPTY;
        ItemStack result = readTabletOrBinResult(tablet, level, machinePos, true);
        if (!result.isEmpty()) {
            clearAllSlots(true);
            RsiCore.LOGGER.debug("{} Collected result: {} x{}", LOG_TAG,
                    result.getHoverName().getString(), result.getCount());
            return result;
        }
        RsiCore.LOGGER.warn("{} collectResult: NO RESULT FOUND in outputHandler or IBin", LOG_TAG);
        return ItemStack.EMPTY;
    }

    @Nullable
    @Override
    public ExpectedProduction getExpectedProduction() {
        if (!(recipe instanceof Recipe<?> alchemyRecipe) || level == null) return null;
        ItemStack result = ModRecipeHandlers.tryGetResultItem(alchemyRecipe, level.registryAccess());
        return result.isEmpty() ? null : new ExpectedProduction(result, result.getCount());
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        releaseAlchemyLease();
        this.craftStarted = false;
        this.waitingForEmber = false;
        clearAllSlots(false);
    }

    @Override
    public List<ItemStack> collectReusableMaterials(@NotNull ServerPlayer player) {
        List<ItemStack> recovered = List.copyOf(retainedCatalysts);
        retainedCatalysts.clear();
        reusingCatalysts = false;
        return recovered;
    }

    @Override public void releaseReusableMaterials(@NotNull ServerPlayer player) {
        refundStacks(collectReusableMaterials(player));
    }

    @Override
    public boolean transferReusableMaterialsTo(@NotNull IBatchDelegate successor) {
        if (!(successor instanceof EreAlchemyBatchDelegate next)
                || level != next.level || recipe != next.recipe
                || machinePos == null || !machinePos.equals(next.machinePos)
                || !next.retainedCatalysts.isEmpty() || next.reusingCatalysts
                || !hasCompleteRetainedCatalysts()) return false;
        next.retainedCatalysts.addAll(retainedCatalysts);
        next.reusingCatalysts = true;
        retainedCatalysts.clear();
        reusingCatalysts = false;
        return true;
    }

    private boolean hasCompleteRetainedCatalysts() {
        if (code == null || retainedCatalysts.size() != code.size()) return false;
        for (int i = 0; i < code.size(); i++) {
            ItemStack actual = retainedCatalysts.get(i);
            if (actual.getCount() != 1 || !code.get(i).test(actual)) return false;
        }
        return true;
    }

    private void clearAllSlots() { clearAllSlots(false); }

    private void clearAllSlots(boolean retainCatalysts) {
        List<ItemStack> toRefund = new ArrayList<>();
        if (!retainCatalysts) {
            toRefund.addAll(retainedCatalysts);
            retainedCatalysts.clear();
            reusingCatalysts = false;
        }
        drainSlot0(tablet, "inventory", toRefund);
        if (pedestals != null && level != null) {
            for (PedestalInfo top : pedestals) {
                drainSlot0(top.be(), "inventory", toRefund);
                BlockPos bottomPos = top.pos().below();
                if (!level.isLoaded(bottomPos)) continue;
                BlockEntity bottomBE = level.getBlockEntity(bottomPos);
                // 批次内只交接实际取出的象征，不能一边退回仓库一边复用预留模板。
                if (isBottomPedestal(bottomBE)) {
                    drainSlot0(bottomBE, "inventory", retainCatalysts ? retainedCatalysts : toRefund);
                }
            }
        }
        refundStacks(toRefund);
    }

    private void refundStacks(List<ItemStack> toRefund) {
        for (ItemStack stack : toRefund) {
            if (stack.isEmpty()) continue;
            ItemStack leftover = storageEndpoint() == null ? stack : insertIntoStorage(player, stack, false);
            if (leftover.isEmpty()) continue;
            RsiCore.LOGGER.warn("{} Refund partial: {} x{}", LOG_TAG,
                    leftover.getHoverName().getString(), leftover.getCount());
            if (player != null) ItemHandlerHelper.giveItemToPlayer(player, leftover);
        }
    }

    // ── Plan Warnings ─────────────────────────────────────────────

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        if (dim == null || pos == null) {
            warnings.add(Component.translatable("rsi.embers.warn.no_tablet_bound"));
            return warnings;
        }
        ServerLevel lvl = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (lvl != null) {
            if (!lvl.hasChunkAt(pos)) {
                warnings.add(Component.translatable("rsi.error.chunk_unloaded"));
                return warnings;
            }
            BlockEntity be = lvl.getBlockEntity(pos);
            if (!isAlchemyTabletBlock(lvl, pos)) warnings.add(Component.translatable("rsi.embers.warn.tablet_missing"));
            else if (!isAlchemyTabletBlockEntity(be)) warnings.add(Component.translatable("rsi.embers.warn.tablet_data_unavailable"));
            else if (EmbersReflection.alchemyRecipeClass != null && EmbersReflection.alchemyRecipeClass.isInstance(recipe)) {
                int needed = EreAlchemyCalcDelegate.computeCode(recipe, lvl.getSeed()).size();
                List<PedestalInfo> nearby = scanPedestals(lvl, pos);
                if (nearby.size() < needed) {
                    warnings.add(!ChunkUtils.isAreaLoaded(lvl, pos, 3)
                            ? Component.translatable("rsi.embers.warn.scan_area_unloaded")
                            : Component.translatable("rsi.embers.warn.pedestals_insufficient", needed, nearby.size()));
                }
                for (PedestalInfo p : nearby) {
                    if (!isBottomPedestal(lvl.getBlockEntity(p.pos().below()))) {
                        warnings.add(Component.translatable("rsi.embers.warn.pedestal_invalid"));
                        break;
                    }
                }
            }
        }
        if (!EreAlchemyDelegateMode.seedModeEnabled()) {
            boolean cached = KnownCodeSavedData.get(player.serverLevel()).getCode(recipe.getId().toString()) != null;
            warnings.add(Component.translatable(cached ? "rsi.embers.info.code_cached" : "rsi.embers.warn.infer_mode_only"));
        }
        return warnings;
    }

    // ── Shared Alchemy Helpers (deterministic & infer delegates) ──

    static boolean fail(ServerPlayer player, String key, Object... args) {
        CraftChatNotifier.sendError(player, key, args);
        return false;
    }

    @Nullable
    static TabletValidation validateTabletAndRecipe(ServerPlayer player, ResourceLocation recipeId,
                                                    @Nullable ResourceLocation dim, BlockPos pos, String logTag) {
        if (!EmbersReflection.isAvailable()) { fail(player, "rsi.batch.error.mod_missing", "Embers"); return null; }
        ServerLevel lvl = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (lvl == null) { fail(player, "rsi.generic.error.dim_not_found"); return null; }
        if (!lvl.hasChunkAt(pos)) { fail(player, "rsi.error.chunk_unloaded"); return null; }
        if (!isAlchemyTabletBlock(lvl, pos)) {
            RsiCore.LOGGER.warn("{} No Alchemy Tablet block at {}", logTag, pos);
            fail(player, "rsi.embers.error.not_tablet");
            return null;
        }
        BlockEntity be = lvl.getBlockEntity(pos);
        if (!isAlchemyTabletBlockEntity(be)) {
            RsiCore.LOGGER.warn("{} Alchemy Tablet block at {}, but block entity unavailable", logTag, pos);
            fail(player, "rsi.embers.error.tablet_data_unavailable");
            return null;
        }
        Recipe<?> r = lvl.getRecipeManager().byKey(recipeId).orElse(null);
        if (r == null || !EmbersReflection.alchemyRecipeClass.isInstance(r)) {
            RsiCore.LOGGER.warn("{} Recipe {} is not an AlchemyRecipe", logTag, recipeId);
            fail(player, "rsi.embers.error.not_alchemy_recipe", recipeId.toString());
            return null;
        }
        return new TabletValidation(lvl, be, r);
    }

    static boolean verifyPedestalsReady(ServerLevel lvl, List<PedestalInfo> pedestals,
                                        ServerPlayer player, String logTag) {
        for (PedestalInfo p : pedestals) {
            ItemStack topStack = accessSlot0(readField(p.be(), "inventory"), false);
            if (!topStack.isEmpty()) {
                RsiCore.LOGGER.warn("{} Pedestal top at {} still occupied after recycle: {}", logTag, p.pos(), topStack);
                return fail(player, "rsi.embers.error.pedestal_top_occupied", p.pos().toShortString(), topStack.getHoverName());
            }
            BlockPos bottomPos = p.pos().below();
            BlockEntity bottomBE = lvl.getBlockEntity(bottomPos);
            if (!isBottomPedestal(bottomBE)) {
                String reason = bottomBE == null ? "missing block entity" : "type=" + bottomBE.getClass().getSimpleName();
                RsiCore.LOGGER.warn("{} Pedestal bottom at {} missing or invalid: {}", logTag, bottomPos, reason);
                return fail(player, "rsi.embers.error.pedestal_bottom_invalid", bottomPos.toShortString(), reason);
            }
            if (bottomBE.isRemoved()) {
                RsiCore.LOGGER.debug("{} Pedestal bottom at {} isRemoved=true but BE type valid — ignoring", logTag, bottomPos);
            }
            ItemStack bottomStack = accessSlot0(readField(bottomBE, "inventory"), false);
            if (!bottomStack.isEmpty()) {
                RsiCore.LOGGER.warn("{} Pedestal bottom at {} still occupied after recycle: {}", logTag, bottomPos, bottomStack);
                return fail(player, "rsi.embers.error.pedestal_bottom_occupied", bottomPos.toShortString(), bottomStack.getHoverName());
            }
        }
        return true;
    }

    static boolean checkTabletReadyForStart(ServerPlayer player, @Nullable ServerLevel level, @Nullable BlockPos pos,
                                            @Nullable Object tablet, @Nullable ExtractionLedger ledger,
                                            @Nullable CraftStorageEndpoint endpoint, String logTag) {
        if (pos != null && level != null && level.isLoaded(pos)) {
            BlockEntity current = level.getBlockEntity(pos);
            if (current == null || current.isRemoved()) {
                if (ledger != null && ledger.isCommitted()) ledger.refundCommittedToEndpoint(endpoint, player);
                return fail(player, "rsi.error.machine_missing");
            }
        }
        if (!accessSlot0(readField(tablet, "outputHandler"), false).isEmpty()) {
            RsiCore.LOGGER.warn("{} Tablet output slot not empty", logTag);
            return fail(player, "rsi.embers.error.tablet_output_occupied");
        }
        return true;
    }

    @Nullable
    static EmbersBeamCannonIgnition.Result placeAndIgnite(
            ServerLevel level, BlockPos machinePos, Object tablet, List<PedestalInfo> pedestals,
            int count, boolean hasTablet, List<ItemStack> materials,
            @Nullable List<ItemStack> reusedCatalysts, ServerPlayer player, Runnable onFail, String logTag) {
        try {
            int idx = 0;
            Object tabletInv = readField(tablet, "inventory");
            if (hasTablet && tabletInv != null) writeSlot0(tabletInv, materials.get(idx++));
            ((BlockEntity) tablet).setChanged();
            for (int i = 0; i < count; i++) {
                PedestalInfo pi = pedestals.get(i);
                BlockPos bottomPos = pi.pos().below();
                BlockEntity bottomBE = level.isLoaded(bottomPos) ? level.getBlockEntity(bottomPos) : null;
                if (!isBottomPedestal(bottomBE)) {
                    RsiCore.LOGGER.error("{} No bottom pedestal at {}", logTag, bottomPos);
                    fail(player, "rsi.embers.error.bottom_pedestal_missing");
                    onFail.run();
                    return null;
                }
                Object bottomInv = readField(bottomBE, "inventory");
                if (bottomInv != null) {
                    writeSlot0(bottomInv, reusedCatalysts != null ? reusedCatalysts.remove(0) : materials.get(idx));
                }
                idx++;
                bottomBE.setChanged();
                Object topInv = readField(pi.be(), "inventory");
                ItemStack topInput = materials.get(idx++);
                if (topInv != null) writeSlot0(topInv, topInput);
                ((BlockEntity) pi.be()).setChanged();
            }
            EmbersBeamCannonIgnition.Result ignition = EmbersBeamCannonIgnition.ignite(
                    level, machinePos, (BlockEntity) tablet);
            if (ignition == EmbersBeamCannonIgnition.Result.INSUFFICIENT_EMBER) {
                RsiCore.LOGGER.debug("{} Beam Cannon is below 1000 Ember; waiting up to 10 seconds", logTag);
                return ignition;
            }
            if (ignition != EmbersBeamCannonIgnition.Result.STARTED) {
                RsiCore.LOGGER.warn("{} Beam Cannon ignition failed: {}", logTag, ignition);
                fail(player, ignition.translationKey());
                onFail.run();
                return null;
            }
            return ignition;
        } catch (Exception e) {
            RsiCore.LOGGER.error("{} Material placement failed:", logTag, e);
            fail(player, "rsi.embers.error.placement_failed");
            onFail.run();
            return null;
        }
    }

    static ItemStack readTabletOrBinResult(@Nullable Object tablet, @Nullable ServerLevel level,
                                           @Nullable BlockPos pos, boolean extract) {
        ItemStack out = accessSlot0(readField(tablet, "outputHandler"), extract);
        if (!out.isEmpty()) {
            if (extract && tablet instanceof BlockEntity be) be.setChanged();
            return out;
        }
        if (level == null || pos == null || EmbersReflection.ibinClass == null) return ItemStack.EMPTY;
        BlockPos below = pos.below();
        if (!level.isLoaded(below)) return ItemStack.EMPTY;
        BlockEntity bin = level.getBlockEntity(below);
        if (bin == null || !EmbersReflection.ibinClass.isInstance(bin)) return ItemStack.EMPTY;
        out = accessSlot0(call0(bin, "getInventory"), extract);
        if (extract && !out.isEmpty()) bin.setChanged();
        return out;
    }

    static boolean isAlchemyTabletBlockId(@Nullable ResourceLocation blockId) { return ALCHEMY_TABLET_BLOCK_ID.equals(blockId); }
    static boolean isAlchemyTabletBlock(Level level, BlockPos pos) {
        return level != null && pos != null && level.isLoaded(pos)
                && isAlchemyTabletBlockId(ForgeRegistries.BLOCKS.getKey(level.getBlockState(pos).getBlock()));
    }
    static boolean isAlchemyTabletBlockEntity(@Nullable BlockEntity be) {
        return be != null && EmbersReflection.alchemyTabletBEClass != null && EmbersReflection.alchemyTabletBEClass.isInstance(be);
    }
    static boolean isBottomPedestal(@Nullable BlockEntity be) {
        return be != null && EmbersReflection.alchemyPedestalBEClass != null && EmbersReflection.alchemyPedestalBEClass.isInstance(be);
    }

    static List<PedestalInfo> scanPedestals(Level level, BlockPos tabletPos) {
        List<PedestalInfo> result = new ArrayList<>();
        BlockPos.MutableBlockPos mpos = tabletPos.mutable();
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                mpos.set(tabletPos.getX() + dx, tabletPos.getY() + 1, tabletPos.getZ() + dz);
                if (!level.isLoaded(mpos)) continue;
                BlockEntity be = level.getBlockEntity(mpos);
                if (be != null && EmbersReflection.alchemyPedestalTopBEClass != null
                        && EmbersReflection.alchemyPedestalTopBEClass.isInstance(be)) {
                    result.add(new PedestalInfo(mpos.immutable(), be));
                }
            }
        }
        return result;
    }

    static void recycleBlockingItems(ServerLevel level, BlockPos tabletPos, List<PedestalInfo> pedestals,
                                     ServerPlayer player, @Nullable CraftStorageEndpoint endpoint) {
        if (endpoint == null) RsiCore.LOGGER.warn("{} No RS network for recycling, clearing pedestals anyway", LOG_TAG);
        List<ItemStack> recycled = new ArrayList<>();
        BlockEntity tabletBE = level.getBlockEntity(tabletPos);
        if (isAlchemyTabletBlockEntity(tabletBE)) {
            drainSlot0(tabletBE, "inventory", recycled);
            drainSlot0(tabletBE, "outputHandler", recycled);
        }
        if (pedestals != null) {
            for (PedestalInfo p : pedestals) {
                drainSlot0(p.be(), "inventory", recycled);
                BlockPos bottomPos = p.pos().below();
                if (!level.isLoaded(bottomPos)) continue;
                BlockEntity bottomBE = level.getBlockEntity(bottomPos);
                if (isBottomPedestal(bottomBE)) drainSlot0(bottomBE, "inventory", recycled);
            }
        }
        if (recycled.isEmpty()) return;
        int totalRecycled = 0;
        for (ItemStack s : recycled) {
            if (s.isEmpty()) continue;
            if (endpoint != null) {
                ItemStack leftover = CraftStorageEndpoint.insertInternal(endpoint, player, s, false)
                        .remainder().orElse(ItemStack.EMPTY);
                if (!leftover.isEmpty()) {
                    RsiCore.LOGGER.warn("{} Recycle partial: {} x{} → leftover {}", LOG_TAG,
                            s.getHoverName().getString(), s.getCount(), leftover.getCount());
                    ItemHandlerHelper.giveItemToPlayer(player, leftover);
                }
                totalRecycled++;
            } else {
                ItemHandlerHelper.giveItemToPlayer(player, s);
            }
        }
        if (totalRecycled > 0 && player != null) {
            player.displayClientMessage(Component.translatable("rsi.embers.info.recycled", totalRecycled), true);
        }
        RsiCore.LOGGER.debug("{} Recycled {} blocking items from previous craft", LOG_TAG, recycled.size());
    }

    // ── Compact MethodHandle & Slot Helpers ───────────────────────

    @Nullable static Object readField(@Nullable Object obj, String name) {
        return obj == null ? null : Reflect.read(Reflect.getterHandle(obj.getClass(), name), obj);
    }
    static int readIntField(@Nullable Object obj, String name, int fallback) {
        return obj == null ? fallback : Reflect.readInt(Reflect.getterHandle(obj.getClass(), name), obj, fallback);
    }
    @Nullable static Object call0(@Nullable Object obj, String name) {
        return obj == null ? null : Reflect.call(Reflect.methodHandle(obj.getClass(), name), obj);
    }

    static ItemStack accessSlot0(@Nullable Object inv, boolean extract) {
        if (inv == null) return ItemStack.EMPTY;
        if (inv instanceof IItemHandler h) return extract ? h.extractItem(0, 64, false) : h.getStackInSlot(0);
        Object v = extract
                ? Reflect.callWithArgs(Reflect.methodHandle(inv.getClass(), "extractItem", int.class, int.class, boolean.class), inv, 0, 64, false)
                : Reflect.callWithArgs(Reflect.methodHandle(inv.getClass(), "getStackInSlot", int.class), inv, 0);
        return v instanceof ItemStack s ? s : ItemStack.EMPTY;
    }

    static void writeSlot0(@Nullable Object inv, ItemStack stack) {
        if (inv == null) return;
        if (inv instanceof IItemHandlerModifiable h) { h.setStackInSlot(0, stack); return; }
        Reflect.callWithArgs(Reflect.methodHandle(inv.getClass(), "setStackInSlot",
                int.class, ItemStack.class), inv, 0, stack);
    }

    static void drainSlot0(@Nullable Object owner, String fieldName, List<ItemStack> out) {
        if (owner == null) return;
        Object inv = readField(owner, fieldName);
        if (inv == null) return;
        ItemStack stack = accessSlot0(inv, false);
        if (stack.isEmpty()) return;
        out.add(stack.copy());
        writeSlot0(inv, ItemStack.EMPTY);
        if (owner instanceof BlockEntity be) be.setChanged();
    }

    record TabletValidation(ServerLevel level, BlockEntity tablet, Recipe<?> recipe) {}
    record PedestalInfo(BlockPos pos, Object be) {}
}
