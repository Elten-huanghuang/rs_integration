package com.huanghuang.rsintegration.mods.youkaishomecoming.kettle;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.service.OperationInputRecovery;
import com.huanghuang.rsintegration.mods.common.BufferedSlotMachineDelegate;
import com.huanghuang.rsintegration.mods.common.IdleInventoryEvacuator;
import com.huanghuang.rsintegration.mods.common.MachineWaterSupply;
import com.huanghuang.rsintegration.mods.youkaishomecoming.kettle.KettleRecipeSupport.Brewing;
import com.huanghuang.rsintegration.reflection.probes.YHKReflection;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.fluids.capability.IFluidHandler.FluidAction;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.util.List;
import java.util.function.Consumer;

/** Batch delegate for Youkais Homecoming Kettle (backed by {@link BufferedSlotMachineDelegate}). */
public final class KettleBatchDelegate extends BufferedSlotMachineDelegate {
    private Brewing brewing;
    private OperationInputRecovery inputRecovery;

    @Override public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return BatchConcurrencyCapabilities.delegateResult();
    }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!initBaseContext(player, recipeId, dim, pos,
                r -> YHKReflection.kettleRecipeClass != null && YHKReflection.kettleRecipeClass.isInstance(r))) {
            return false;
        }
        this.brewing = KettleRecipeSupport.brewing(recipe);
        return brewing != null;
    }

    @Override protected List<IngredientSpec> recipeSlots() {
        return brewing == null ? List.of() : brewing.ingredients();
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
        if (sharedLedger != null && sharedLedger.storageEndpoint() != null) {
            setStorageEndpoint(sharedLedger.storageEndpoint());
        }
        if (brewing == null || !matchesMaterials(brewing, materials)) return false;

        forceMachineChunk(myLevel, myPos, true);
        if (!myLevel.hasChunkAt(myPos)) return false;
        BlockEntity be = findNearbyBlockEntity(KettleBatchDelegate::isKettleBE);
        if (be == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.machine_not_found"));
            forceMachineChunk(myLevel, myPos, false);
            return false;
        }
        if (!isHeatedAt(be)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.youkaishomecoming.no_heat"));
            forceMachineChunk(myLevel, myPos, false);
            return false;
        }
        SimpleContainer items = getItemContainer(be);
        if (items == null || items.getContainerSize() < 4 || !hasStorageAccess()) {
            forceMachineChunk(myLevel, myPos, false);
            return false;
        }
        int evacuated = evacuateIdleItems(items, getProcessingProgress(be), this::refundToStorageOrPlayer);
        if (evacuated < 0) {
            forceMachineChunk(myLevel, myPos, false);
            return false;
        }
        if (evacuated > 0) be.setChanged();

        IFluidHandler fluidHandler = findFluidHandler(be, "getFluidHandler", "fluids");
        if (fluidHandler == null || !ensureWater(fluidHandler, be)) {
            forceMachineChunk(myLevel, myPos, false);
            return false;
        }

        inputRecovery = new OperationInputRecovery();
        inputRecovery.hold(materials.get(brewing.solids().size()));
        for (int slot = 0; slot < brewing.solids().size(); slot++) {
            ItemStack solid = materials.get(slot);
            inputRecovery.hold(solid).place(be, items, slot);
            items.setItem(slot, solid.copy());
        }
        be.setChanged();
        markCraftStarted();
        return true;
    }

    static boolean matchesMaterials(Brewing brewing, List<ItemStack> materials) {
        List<IngredientSpec> specs = brewing.ingredients();
        if (materials.size() != specs.size()) return false;
        for (int i = 0; i < specs.size(); i++) {
            IngredientSpec spec = specs.get(i);
            ItemStack mat = materials.get(i);
            if (mat.getCount() != spec.count() || !spec.ingredient().test(mat)) return false;
        }
        return true;
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        if (inputRecovery == null || !isKettleBE(be)) return false;
        IFluidHandler tank = findFluidHandler(be, "getFluidHandler", "fluids");
        return tank != null && canCollect(brewing, tank);
    }

    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.single(this::takeResult, outputContract());
    }

    private ItemStack takeResult(ServerPlayer player) {
        if (inputRecovery == null) return ItemStack.EMPTY;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        IFluidHandler tank = be != null && isKettleBE(be) ? findFluidHandler(be, "getFluidHandler", "fluids") : null;
        if (tank == null) return ItemStack.EMPTY;
        ItemStack result = collectBrewed(brewing, tank);
        if (result.isEmpty()) return result;
        inputRecovery.release();
        inputRecovery = null;
        be.setChanged();
        return result;
    }

    private static boolean canCollect(Brewing brewing, IFluidHandler tank) {
        return tank.drain(brewing.fluid().copy(), FluidAction.SIMULATE).isFluidStackIdentical(brewing.fluid());
    }

    static ItemStack collectBrewed(Brewing brewing, IFluidHandler tank) {
        if (!canCollect(brewing, tank)) return ItemStack.EMPTY;
        FluidStack drained = tank.drain(brewing.fluid().copy(), FluidAction.EXECUTE);
        return drained.isFluidStackIdentical(brewing.fluid()) ? brewing.result().copy() : ItemStack.EMPTY;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        if (player != null) {
            ItemStack result = takeResult(player);
            if (!result.isEmpty()) refundToStorageOrPlayer(result);
        }
        recoverInputs(myLevel);
    }

    @Override protected void clearMissingMachineState(@Nullable ServerPlayer player) { recoverInputs(null); }
    @Override protected void clearUnavailableMachineState(@Nullable ServerPlayer player) { recoverInputs(null); }

    private void recoverInputs(@Nullable ServerLevel level) {
        List<ItemStack> recovered = inputRecovery == null ? List.of() : inputRecovery.recover(level);
        inputRecovery = null;
        if (usingSharedLedger) recordFailureRecoveredInputs(recovered);
        else recovered.forEach(this::refundToStorageOrPlayer);
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        forceMachineChunk(myLevel, myPos, false);
        setStorageEndpoint(null);
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        return List.of(
                Component.translatable("rsi.youkaishomecoming.kettle_water_warning"),
                Component.translatable("rsi.youkaishomecoming.heat_warning"));
    }

    private static boolean isKettleBE(BlockEntity be) {
        if (YHKReflection.kettleBEClass == null) return false;
        if (YHKReflection.kettleBEClass.isAssignableFrom(be.getClass())) return true;
        for (Class<?> c = be.getClass(); c != null; c = c.getSuperclass()) {
            if (YHKReflection.kettleBEClass.getName().equals(c.getName())) return true;
        }
        return false;
    }

    @Nullable
    private static SimpleContainer getItemContainer(BlockEntity be) {
        MethodHandle mh = Reflect.methodHandle(be.getClass(), "getItemHandler");
        Object res = Reflect.call(mh, be);
        return res instanceof SimpleContainer c ? c : null;
    }

    private boolean ensureWater(IFluidHandler fluidHandler, BlockEntity be) {
        FluidStack tankFluid = fluidHandler.getFluidInTank(0);
        if (!tankFluid.isEmpty() && tankFluid.getFluid() == Fluids.WATER && tankFluid.getAmount() >= 1000) return true;
        if (!tankFluid.isEmpty() && tankFluid.getFluid() != Fluids.WATER) return false;
        IFluidHandler internal = findFluidHandler(be, "fluids");
        IFluidHandler tank = internal != null ? internal : fluidHandler;
        int amount = Math.max(0, Math.min(1000, tank.getTankCapacity(0)) - tankFluid.getAmount());
        if (amount > 0 && MachineWaterSupply.fill(materialAccess(), "youkaishomecoming_kettle", tank, amount,
                storageEndpoint(), player) == amount) {
            be.setChanged();
            return true;
        }
        CraftChatNotifier.sendWarn(player, Component.translatable("rsi.youkaishomecoming.kettle_water_warning"));
        return false;
    }

    static int evacuateIdleItems(SimpleContainer items, float progress, Consumer<ItemStack> returnItem) {
        if (items == null || progress > 0.0F) return -1;
        IdleInventoryEvacuator.Result result = IdleInventoryEvacuator.evacuate(
                items, true, ignored -> IdleInventoryEvacuator.SlotPolicy.RETURN, returnItem);
        return result.cleared() ? result.returnedCount() : -1;
    }

    private static float getProcessingProgress(BlockEntity be) {
        return Reflect.<Number>invoke(be, "inProgress").map(Number::floatValue).orElse(1.0F);
    }
}
