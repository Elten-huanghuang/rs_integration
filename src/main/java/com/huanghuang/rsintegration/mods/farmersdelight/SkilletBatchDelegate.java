package com.huanghuang.rsintegration.mods.farmersdelight;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.service.PhysicalInputRecovery;
import com.huanghuang.rsintegration.mods.common.BufferedSlotMachineDelegate;
import com.huanghuang.rsintegration.mods.vanilla.CampfireCookingOperation;
import com.huanghuang.rsintegration.recipe.CampfireRecipeSupport;
import com.huanghuang.rsintegration.reflection.probes.FarmersDelightReflection;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CampfireCookingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.items.ItemStackHandler;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Batch delegate for Farmer's Delight Skillet, Arcane Stove, and Campfire (backed by {@link BufferedSlotMachineDelegate}). */
public final class SkilletBatchDelegate extends BufferedSlotMachineDelegate {
    private boolean isArcaneStove;
    private boolean skilletStarted;
    private ItemStack placedInput = ItemStack.EMPTY;
    private CampfireBlockEntity campfireBE;
    private CampfireCookingOperation campfireOperation;
    private TaskOutputReception.Writer production;
    private int arcaneSlot = -1;
    private final Set<UUID> arcaneEntitiesBefore = new HashSet<>();
    private long arcaneStartTick;

    @Override public void bindProduction(TaskOutputReception.Writer writer) { if (campfireBE != null) production = writer; }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!initBaseContext(player, recipeId, dim, pos, r -> r instanceof CampfireCookingRecipe)) return false;
        this.skilletStarted = false;
        this.placedInput = ItemStack.EMPTY;
        this.isArcaneStove = false;
        this.campfireBE = null;
        this.arcaneSlot = -1;
        this.arcaneEntitiesBefore.clear();
        BlockEntity be = myLevel.getBlockEntity(pos);
        if (be != null && ArcaneStoveSupport.isArcaneStove(be)) {
            this.isArcaneStove = true;
            return true;
        }
        if (be != null && !isSkilletBE(be) && be instanceof CampfireBlockEntity campfire) {
            if (CampfireCookingOperation.freeSlot(campfire) < 0) return false;
            this.campfireBE = campfire;
        }
        return true;
    }

    @Override
    protected List<IngredientSpec> recipeSlots() {
        List<IngredientSpec> specs = super.recipeSlots();
        return specs != null ? specs : RecipeIngredients.extractIngredientSpecs(recipe);
    }

    @Override
    protected boolean startOperationImpl(OperationStartContext context) {
        if (campfireBE != null && !context.inputSlots().isEmpty()
                && context.materialOwnership() == OperationStartContext.MaterialOwnership.CHAIN_RESERVED) {
            useSharedLedger(context.ledger());
        }
        return super.startOperationImpl(context);
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        return runSingleWithPrivateLedger(player, recipeSlots(),
                (p, materials) -> startPreparedOperation(p, materials, null));
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                         @Nullable ExtractionLedger sharedLedger) {
        this.player = player;
        this.craftDone = false;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || materials.isEmpty()) return false;
        ItemStack input = materials.get(0).copyWithCount(1);

        if (campfireBE != null) {
            if (be != campfireBE || materials.size() != 1 || materials.get(0).getCount() != 1
                    || !(recipe instanceof CampfireCookingRecipe cooking)) return false;
            campfireOperation = CampfireCookingOperation.start(campfireBE, input, cooking.getCookingTime(), production);
            if (campfireOperation == null) return false;
            campfireOperation.updateCampfire(myLevel);
            forceMachineChunk(myLevel, myPos, true);
            return true;
        }
        if (isArcaneStove) return tryStartArcaneStove(be, input);
        return isSkilletBE(be) && tryStartSkillet(be, input);
    }

    private boolean tryStartArcaneStove(BlockEntity be, ItemStack input) {
        ItemStackHandler stoveItems = ArcaneStoveSupport.items(be);
        if (stoveItems == null || stoveItems.getSlots() <= 0) return false;
        boolean[] emptyBefore = new boolean[stoveItems.getSlots()];
        boolean hasEmpty = false;
        for (int slot = 0; slot < stoveItems.getSlots(); slot++) {
            if (stoveItems.getStackInSlot(slot).isEmpty()) {
                emptyBefore[slot] = true;
                hasEmpty = true;
            }
        }
        if (!hasEmpty) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.farmersdelight.arcane_stove.full"));
            return false;
        }
        int cookTime = recipe instanceof CampfireCookingRecipe ccr ? ccr.getCookingTime() : 200;
        if (!ArcaneStoveSupport.ensureBurning(player, be, cookTime, new ArcaneStoveSupport.FuelAccess() {
            @Override public ItemStack extract(ItemStack template) { return extractExactFromStorage(player, template, 1, false); }
            @Override public void refund(ItemStack stack) { refundToStorageOrPlayer(stack); }
        })) return false;

        arcaneEntitiesBefore.clear();
        for (var e : myLevel.getEntitiesOfClass(ItemEntity.class, new AABB(myPos).inflate(1.5))) arcaneEntitiesBefore.add(e.getUUID());
        if (!ArcaneStoveSupport.placeFood(be, player, input, cookTime)) return false;
        arcaneSlot = -1;
        for (int slot = 0; slot < stoveItems.getSlots() && slot < emptyBefore.length; slot++) {
            ItemStack stored = stoveItems.getStackInSlot(slot);
            if (emptyBefore[slot] && !stored.isEmpty() && PhysicalInputRecovery.recoveredExpected(stored, input)) {
                arcaneSlot = slot;
                break;
            }
        }
        placedInput = input.copy();
        arcaneStartTick = myLevel.getGameTime();
        forceMachineChunk(myLevel, myPos, true);
        be.setChanged();
        return true;
    }

    private boolean tryStartSkillet(BlockEntity be, ItemStack input) {
        if (!callBooleanMethod(be, "isHeated")) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.farmersdelight.no_heat"));
            return false;
        }
        MethodHandle mhPlayer = Reflect.methodHandle(be.getClass(), "addItemToCook", ItemStack.class, Player.class);
        if (mhPlayer != null) {
            Reflect.callWithArgs(mhPlayer, be, input, player);
        } else {
            MethodHandle mhRecipe = Reflect.methodHandle(be.getClass(), "addItemToCook", ItemStack.class, CampfireCookingRecipe.class);
            if (mhRecipe == null) return false;
            Reflect.callWithArgs(mhRecipe, be, input, (CampfireCookingRecipe) recipe);
        }
        be.setChanged();
        forceMachineChunk(myLevel, myPos, true);
        skilletStarted = true;
        placedInput = input.copy();
        return true;
    }

    @Override
    protected CraftObservation observeMachineCraft(ServerLevel level, BlockEntity be) {
        if (campfireBE == null) return super.observeMachineCraft(level, be);
        if (campfireOperation == null) return failObservation("campfire cooking not started");
        if (campfireOperation.completed()) return doneObservation();
        if (!campfireOperation.ownsInput(be)) return failObservation("campfire input removed or replaced");
        observedCycle = campfireOperation.progress();
        return workingObservation(observedCycle.completedTicks());
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        if (isArcaneStove) {
            ItemStack expected = getExpectedOutput();
            if (expected == null || expected.isEmpty()) return false;
            return !level.getEntitiesOfClass(ItemEntity.class, new AABB(myPos).inflate(1.5),
                    e -> e.isAlive() && level.getGameTime() >= arcaneStartTick
                            && !arcaneEntitiesBefore.contains(e.getUUID())
                            && ItemStack.isSameItemSameTags(e.getItem(), expected)).isEmpty();
        }
        if (isSkilletBE(be)) {
            if (!skilletStarted || callBooleanMethod(be, "isCooking")) return false;
            ItemStack stored = getStoredStack(be);
            if (!stored.isEmpty()) {
                ItemStack rawInput = firstRawInput();
                return rawInput.isEmpty() || !ItemStack.isSameItem(stored, rawInput);
            }
            return true;
        }
        return false;
    }

    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.single(this::takeResult, outputContract());
    }

    private ItemStack takeResult(ServerPlayer player) {
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || isArcaneStove || campfireBE != null || !isSkilletBE(be)) return ItemStack.EMPTY;
        Object result = Reflect.call(Reflect.methodHandle(be.getClass(), "removeItem"), be);
        be.setChanged();
        craftDone = true;
        return result instanceof ItemStack s && !s.isEmpty() ? s : ItemStack.EMPTY;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        List<ItemStack> recoveredInputs = new ArrayList<>();
        ItemStack recovered = ItemStack.EMPTY;
        if (campfireBE != null) {
            recovered = campfireOperation == null ? ItemStack.EMPTY : campfireOperation.cancel(be);
            campfireOperation = null;
        } else if (isArcaneStove) {
            recovered = clearArcaneInput(be);
        } else if (isSkilletBE(be) && callBooleanMethod(be, "isCooking")) {
            ItemStack taken = takeResult(player);
            if (PhysicalInputRecovery.recoveredExpected(taken, placedInput)) {
                recovered = taken.copyWithCount(placedInput.getCount());
            }
        }
        if (!recovered.isEmpty()) {
            recoveredInputs.add(recovered.copy());
            if (!usingSharedLedger) refundToStorageOrPlayer(recovered);
        }
        recordFailureRecoveredInputs(recoveredInputs);
        craftDone = false;
        placedInput = ItemStack.EMPTY;
        arcaneSlot = -1;
    }

    private ItemStack clearArcaneInput(BlockEntity be) {
        ItemStackHandler handler = ArcaneStoveSupport.items(be);
        if (handler == null || placedInput.isEmpty() || arcaneSlot < 0 || arcaneSlot >= handler.getSlots()) return ItemStack.EMPTY;
        ItemStack visible = handler.getStackInSlot(arcaneSlot);
        if (visible.isEmpty() || !PhysicalInputRecovery.recoveredExpected(visible, placedInput)) return ItemStack.EMPTY;
        ItemStack recovered = handler.extractItem(arcaneSlot, Math.min(visible.getCount(), placedInput.getCount()), false);
        be.setChanged();
        return recovered;
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        releaseCampfireOperation();
        releaseMachineChunk();
        craftDone = false;
        setStorageEndpoint(null);
    }

    @Override
    public ItemStack getExpectedOutput() {
        if (campfireBE != null || recipe == null || myLevel == null || myPos == null) return null;
        ItemStack expected = CampfireRecipeSupport.resolveOutput(recipe, myLevel.registryAccess());
        return expected.isEmpty() ? null : expected;
    }

    @Override
    public OutputContract outputContract() {
        return campfireBE == null ? super.outputContract()
                : CampfireCookingOperation.outputContract(CampfireRecipeSupport.resolveOutput(recipe, myLevel.registryAccess()));
    }

    @Override
    public boolean canCollectResultWithoutWorldCapture() {
        if (recipe == null || myLevel == null || myPos == null) return false;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || !isSkilletBE(be)) return false;
        ItemStack stored = getStoredStack(be);
        if (stored.isEmpty()) return false;
        ItemStack rawInput = firstRawInput();
        return rawInput.isEmpty() || !ItemStack.isSameItem(stored, rawInput);
    }

    @Override public AABB getOutputCaptureRegion() {
        return campfireBE != null || myPos == null ? null : new AABB(myPos).inflate(1.5);
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        if (pos != null) {
            ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
            if (level != null && level.hasChunkAt(pos) && ArcaneStoveSupport.isArcaneStove(level.getBlockEntity(pos))) {
                return List.of(Component.translatable("rsi.farmersdelight.arcane_stove.plan_fuel"));
            }
        }
        return List.of(Component.translatable("rsi.farmersdelight.heat_warning"));
    }

    private ItemStack firstRawInput() {
        if (recipe == null || recipe.getIngredients().isEmpty()) return ItemStack.EMPTY;
        ItemStack[] items = recipe.getIngredients().get(0).getItems();
        return items.length > 0 ? items[0] : ItemStack.EMPTY;
    }

    private static ItemStack getStoredStack(BlockEntity be) {
        Object val = Reflect.call(Reflect.methodHandle(be.getClass(), "getStoredStack"), be);
        return val instanceof ItemStack s ? s : ItemStack.EMPTY;
    }

    private static boolean isSkilletBE(BlockEntity be) {
        return FarmersDelightReflection.skilletBEClass != null
                && FarmersDelightReflection.skilletBEClass.isAssignableFrom(be.getClass());
    }

    @Override protected void clearMissingMachineState(@Nullable ServerPlayer player) { releaseCampfireOperation(); }
    @Override protected void clearUnavailableMachineState(@Nullable ServerPlayer player) { releaseCampfireOperation(); }

    private void releaseCampfireOperation() {
        if (campfireOperation != null) {
            campfireOperation.release();
            campfireOperation = null;
        }
    }
}
