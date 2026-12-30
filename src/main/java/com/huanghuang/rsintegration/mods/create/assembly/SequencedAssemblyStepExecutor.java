package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.DeployerState;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.ResolvedStepMachine;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AnalyzedStep;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AssemblyStepKind;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.simibubi.create.content.fluids.spout.FillingBySpout;
import com.simibubi.create.content.fluids.spout.SpoutBlockEntity;
import com.simibubi.create.content.kinetics.belt.transport.TransportedItemStack;
import com.simibubi.create.content.kinetics.deployer.DeployerApplicationRecipe;
import com.simibubi.create.content.kinetics.deployer.DeployerBlockEntity;
import com.simibubi.create.content.kinetics.deployer.DeployerItemHandler;
import com.simibubi.create.content.kinetics.press.MechanicalPressBlockEntity;
import com.simibubi.create.content.kinetics.press.PressingBehaviour;
import com.simibubi.create.content.kinetics.saw.SawBlockEntity;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import com.simibubi.create.foundation.blockEntity.behaviour.fluid.SmartFluidTankBehaviour;
import com.simibubi.create.foundation.fluid.SmartFluidTank;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 序列装配单步物理驱动与状态观测协作者（同包 package-private）。
 *
 * <p>集中封装 4 类真实 Create 机器（机械手+置物台、辊压机+置物台、注液器+置物台、动力锯）的
 * 真实投料、动画/计时器观测与物理产出收取：</p>
 * <ul>
 *     <li>严禁跳过原生动画与计时器；让 Create 自己推进 {@code SequencedAssembly} NBT 与终步掷骰。</li>
 *     <li>压机结算收紧为 {@code runningTicks > PressingBehaviour.CYCLE / 2 || pb.finished}（防 tick-120 竞态）。</li>
 *     <li>注液器结算收紧为 {@code processingTicks < 5 || (processingTicks == 5 && hasSpoutAlreadyApplied)}
 *     （防 Tick-5 跨 BE 顺序竞态），并记录 {@code preExistingFluidMb} 保护玩家预存流体。</li>
 *     <li>机械手仅在 {@code RETRACTING && timer < 1000} 时标记已结算，并缓存当 tick 状态供外层复用。</li>
 * </ul>
 */
final class SequencedAssemblyStepExecutor {

    enum StepPollResult {
        RUNNING,
        STEP_DONE,
        FAILED
    }

    /** 派发结果：STARTED=已真实投料，WAIT_IDLE=机械手正在空手空拍回收需下 tick 回到 WAITING 后再投，FAILED=不可恢复错误。 */
    enum DispatchResult {
        STARTED,
        WAIT_IDLE,
        FAILED
    }

    /** 提供对主执行器账本槽位与副产物列表的轻量回调，避免循环依赖。 */
    interface PipelineCallbacks {
        void consumeSlotPartial(int slotIndex, int count);

        void onStepSettled();

        void onStepProgressObserved();

        void onStepFailure(Component message);

        void onByproductCollected(ItemStack stack);

        void onStepCompletedWithOutput(ItemStack nextWorkpiece);
    }

    // 当前活动步骤运行时状态
    private boolean currentItemInMachine;
    private boolean sawActiveMachineRunning;
    private boolean activeStepSettled;
    private int activeStepInputSlot = -1;
    private ItemStack activePlacedHeld = ItemStack.EMPTY;
    private boolean activeHeldIsReusable;
    private FluidStack activeInjectedFluid = FluidStack.EMPTY;
    private int activeSpoutPreExistingFluidMb;
    private ItemStack activeStepInputSnapshot = ItemStack.EMPTY;
    @Nullable
    private DeployerState cachedDeployerState;

    void resetAll() {
        clearActiveStep();
    }

    void clearActiveStep() {
        currentItemInMachine = false;
        sawActiveMachineRunning = false;
        activeStepSettled = false;
        activeStepInputSlot = -1;
        activePlacedHeld = ItemStack.EMPTY;
        activeHeldIsReusable = false;
        activeInjectedFluid = FluidStack.EMPTY;
        activeSpoutPreExistingFluidMb = 0;
        activeStepInputSnapshot = ItemStack.EMPTY;
        cachedDeployerState = null;
    }

    boolean isCurrentItemInMachine() {
        return currentItemInMachine;
    }

    boolean sawActiveMachineRunning() {
        return sawActiveMachineRunning;
    }

    boolean isActiveStepSettled() {
        return activeStepSettled;
    }

    boolean isActiveHeldReusable() {
        return activeHeldIsReusable;
    }

    FluidStack activeInjectedFluid() {
        return activeInjectedFluid;
    }

    int activeSpoutPreExistingFluidMb() {
        return activeSpoutPreExistingFluidMb;
    }

    @Nullable
    DeployerState cachedDeployerState() {
        return cachedDeployerState;
    }

    void markActiveStepSettledAndClearFluid() {
        activeStepSettled = true;
        activeInjectedFluid = FluidStack.EMPTY;
        activeSpoutPreExistingFluidMb = 0;
    }

    boolean matchesUnchangedActiveInput(ItemStack stack) {
        return stack != null && !stack.isEmpty()
                && !activeStepInputSnapshot.isEmpty()
                && ItemStack.isSameItemSameTags(stack, activeStepInputSnapshot);
    }

    boolean hasSpoutTankConsumedInjected(SpoutBlockEntity spout) {
        if (activeInjectedFluid.isEmpty()) return true;
        SmartFluidTankBehaviour tb = spout.getBehaviour(SmartFluidTankBehaviour.TYPE);
        if (tb == null) return false;
        FluidStack stored = tb.getPrimaryHandler().getFluid();
        if (stored.isEmpty() || !stored.isFluidEqual(activeInjectedFluid)) return true;
        return stored.getAmount() <= activeSpoutPreExistingFluidMb;
    }

    boolean hasSpoutAlreadyApplied(SpoutBlockEntity spout, DepotBlockEntity depotBe) {
        if (hasSpoutTankConsumedInjected(spout)) return true;
        DepotBehaviour depot = depotBe.getBehaviour(DepotBehaviour.TYPE);
        if (depot == null || depot.isEmpty()) return true;
        return !matchesUnchangedActiveInput(depot.getHeldItemStack());
    }

    // -------------------------------------------------------------------------
    // 四类真实机器步骤派发
    // -------------------------------------------------------------------------

    DispatchResult dispatchStep(
            AnalyzedStep step,
            ResolvedStepMachine machine,
            ItemStack currentItem,
            List<ItemStack> remaining,
            Map<Integer, ItemStack> reusableHeldStock,
            PipelineCallbacks callbacks) {
        cachedDeployerState = null;
        return switch (step.kind()) {
            case DEPLOYING -> dispatchDeployerStep(step, machine, currentItem, remaining, reusableHeldStock, callbacks);
            case PRESSING -> dispatchPressStep(machine, currentItem) ? DispatchResult.STARTED : DispatchResult.FAILED;
            case FILLING -> dispatchSpoutStep(step, machine, currentItem, remaining, callbacks)
                    ? DispatchResult.STARTED : DispatchResult.FAILED;
            case CUTTING -> dispatchSawStep(step, machine, currentItem, callbacks)
                    ? DispatchResult.STARTED : DispatchResult.FAILED;
        };
    }

    private DispatchResult dispatchDeployerStep(
            AnalyzedStep step,
            ResolvedStepMachine machine,
            ItemStack currentItem,
            List<ItemStack> remaining,
            Map<Integer, ItemStack> reusableHeldStock,
            PipelineCallbacks callbacks) {
        DeployerBlockEntity deployer = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.machinePos(), DeployerBlockEntity.class);
        DepotBlockEntity depotBe = SequencedAssemblyMachineSupport.validateDepotBelow(
                machine.level(), machine.machinePos());
        if (deployer == null || depotBe == null) return DispatchResult.FAILED;
        DepotBehaviour depot = depotBe.getBehaviour(DepotBehaviour.TYPE);
        DeployerItemHandler handler = SequencedAssemblyMachineSupport.resolveDeployerHandler(deployer);
        if (depot == null || !depot.isEmpty() || handler == null || handler.getSlots() != 1
                || !handler.getHeld().isEmpty()) {
            return DispatchResult.FAILED;
        }

        DeployerState ds = SequencedAssemblyMachineSupport.readDeployerState(deployer);
        cachedDeployerState = ds;
        if (!SequencedAssemblyMachineSupport.DEPLOYER_MODE_USE.equals(ds.mode())) {
            callbacks.onStepFailure(Component.translatable("rsi.create.error.assembly_deployer_mode"));
            return DispatchResult.FAILED;
        }
        if (ds.redstoneLocked()) {
            return DispatchResult.WAIT_IDLE;
        }
        // 空手机械手可能正在自动空拍（EXPANDING/RETRACTING）：绝不强行写手或失败，等待其自动收手回到 WAITING。
        if (!SequencedAssemblyMachineSupport.DEPLOYER_STATE_WAITING.equals(ds.state())) {
            return DispatchResult.WAIT_IDLE;
        }

        ItemStack heldToPlace;
        int slot = step.aggregatedInputSlot();
        if (step.isReusableHeld()) {
            ItemStack reusable = reusableHeldStock.get(slot);
            if (reusable == null || reusable.isEmpty()) {
                callbacks.onStepFailure(Component.translatable("rsi.create.error.assembly_tool_broken"));
                return DispatchResult.FAILED;
            }
            heldToPlace = reusable.copyWithCount(1);
        } else {
            if (slot < 0 || slot >= remaining.size() || remaining.get(slot).isEmpty()) {
                return DispatchResult.FAILED;
            }
            heldToPlace = remaining.get(slot).copyWithCount(1);
        }

        if (!CreateKineticSupport.filterAllowsItem(deployer, heldToPlace)) {
            callbacks.onStepFailure(Component.translatable("rsi.create.error.assembly_deployer_filter"));
            return DispatchResult.FAILED;
        }
        // 干扰守卫 #2：手持砂纸若命中打磨配方会抢占序列装配。
        if (SequencedAssemblyMachineSupport.isPreemptedBySandpaperPolishing(
                machine.level(), currentItem, heldToPlace)) {
            callbacks.onStepFailure(Component.translatable("rsi.create.error.assembly_sandpaper_conflict"));
            return DispatchResult.FAILED;
        }

        handler.set(heldToPlace.copy());
        Recipe<?> nativeMatch = deployer.getRecipe(currentItem.copy());
        if (!(nativeMatch instanceof DeployerApplicationRecipe)) {
            handler.set(ItemStack.EMPTY);
            callbacks.onStepFailure(Component.translatable("rsi.create.error.assembly_deployer_conflict"));
            return DispatchResult.FAILED;
        }

        if (!step.isReusableHeld()) {
            callbacks.consumeSlotPartial(slot, 1);
        } else {
            reusableHeldStock.remove(slot);
        }

        activeStepInputSlot = slot;
        activePlacedHeld = heldToPlace.copy();
        activeHeldIsReusable = step.isReusableHeld();
        activeStepInputSnapshot = currentItem.copy();
        sawActiveMachineRunning = false;
        activeStepSettled = false;

        depot.setCenteredHeldItem(new TransportedItemStack(currentItem.copy()));
        depotBe.notifyUpdate();
        deployer.sendData();
        currentItemInMachine = true;
        return DispatchResult.STARTED;
    }

    private boolean dispatchPressStep(ResolvedStepMachine machine, ItemStack currentItem) {
        MechanicalPressBlockEntity press = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.machinePos(), MechanicalPressBlockEntity.class);
        DepotBlockEntity depotBe = SequencedAssemblyMachineSupport.validateDepotBelow(
                machine.level(), machine.machinePos());
        if (press == null || depotBe == null || press.getPressingBehaviour().running) return false;
        DepotBehaviour depot = depotBe.getBehaviour(DepotBehaviour.TYPE);
        if (depot == null || !depot.isEmpty()) return false;

        activeStepInputSlot = -1;
        activePlacedHeld = ItemStack.EMPTY;
        activeHeldIsReusable = false;
        activeStepInputSnapshot = currentItem.copy();
        sawActiveMachineRunning = false;
        activeStepSettled = false;

        depot.setCenteredHeldItem(new TransportedItemStack(currentItem.copy()));
        depotBe.notifyUpdate();
        currentItemInMachine = true;
        return true;
    }

    private boolean dispatchSpoutStep(
            AnalyzedStep step,
            ResolvedStepMachine machine,
            ItemStack currentItem,
            List<ItemStack> remaining,
            PipelineCallbacks callbacks) {
        SpoutBlockEntity spout = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.machinePos(), SpoutBlockEntity.class);
        DepotBlockEntity depotBe = SequencedAssemblyMachineSupport.validateDepotBelow(
                machine.level(), machine.machinePos());
        if (spout == null || depotBe == null || spout.processingTicks != -1) return false;
        DepotBehaviour depot = depotBe.getBehaviour(DepotBehaviour.TYPE);
        if (depot == null || !depot.isEmpty()) return false;

        int slot = step.aggregatedInputSlot();
        if (slot < 0 || slot >= remaining.size() || remaining.get(slot).isEmpty()) return false;
        FluidStack availableTokenFluid = FluidTokenItem.fluid(remaining.get(slot));
        int reqMb = step.requiredFluidMb();
        if (availableTokenFluid.isEmpty() || availableTokenFluid.getAmount() < reqMb) return false;

        FluidStack toInject = availableTokenFluid.copy();
        toInject.setAmount(reqMb);

        // 主线程二次核验 Create 原生 FillingBySpout 精确消耗量。
        if (!FillingBySpout.canItemBeFilled(machine.level(), currentItem)
                || FillingBySpout.getRequiredAmountForItem(machine.level(), currentItem, toInject.copy()) != reqMb) {
            callbacks.onStepFailure(Component.translatable("rsi.create.error.assembly_spout_mismatch"));
            return false;
        }

        SmartFluidTankBehaviour tankBehaviour = spout.getBehaviour(SmartFluidTankBehaviour.TYPE);
        if (tankBehaviour == null) return false;
        SmartFluidTank tank = tankBehaviour.getPrimaryHandler();
        int preExistingMb = tank.isEmpty() ? 0 : tank.getFluidAmount();
        if (!tank.isEmpty() && (!tank.getFluid().isFluidEqual(toInject) || tank.getSpace() < reqMb)) {
            callbacks.onStepFailure(Component.translatable("rsi.create.error.assembly_spout_tank"));
            return false;
        }
        int filled = tank.fill(toInject.copy(), IFluidHandler.FluidAction.EXECUTE);
        if (filled != reqMb) {
            if (filled > 0) {
                FluidStack undo = toInject.copy();
                undo.setAmount(filled);
                tank.drain(undo, IFluidHandler.FluidAction.EXECUTE);
            }
            return false;
        }

        callbacks.consumeSlotPartial(slot, reqMb);
        activeStepInputSlot = slot;
        activeInjectedFluid = toInject.copy();
        activeSpoutPreExistingFluidMb = preExistingMb;
        activeStepInputSnapshot = currentItem.copy();
        sawActiveMachineRunning = false;
        activeStepSettled = false;

        depot.setCenteredHeldItem(new TransportedItemStack(currentItem.copy()));
        depotBe.notifyUpdate();
        currentItemInMachine = true;
        return true;
    }

    private boolean dispatchSawStep(
            AnalyzedStep step,
            ResolvedStepMachine machine,
            ItemStack currentItem,
            PipelineCallbacks callbacks) {
        SawBlockEntity saw = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.machinePos(), SawBlockEntity.class);
        if (saw == null || !saw.inventory.isEmpty()) return false;
        if (!CreateKineticSupport.filterAllowsItem(saw, step.declaredStepResult())) {
            callbacks.onStepFailure(Component.translatable("rsi.create.error.assembly_saw_filter"));
            return false;
        }

        activeStepInputSlot = -1;
        activeStepInputSnapshot = currentItem.copy();
        sawActiveMachineRunning = false;
        activeStepSettled = false;

        ItemStack leftover = saw.inventory.insertItem(0, currentItem.copy(), false);
        if (!leftover.isEmpty()) return false;
        saw.sendData();
        currentItemInMachine = true;
        return true;
    }

    // -------------------------------------------------------------------------
    // 四类真实机器步骤完成轮询（真实计时器与物理产物收取）
    // -------------------------------------------------------------------------

    StepPollResult pollActiveStep(
            AnalyzedStep step,
            ResolvedStepMachine machine,
            Map<Integer, ItemStack> reusableHeldStock,
            PipelineCallbacks callbacks) {
        return switch (step.kind()) {
            case DEPLOYING -> pollDeployerStep(step, machine, reusableHeldStock, callbacks);
            case PRESSING -> pollPressStep(machine, callbacks);
            case FILLING -> pollSpoutStep(machine, callbacks);
            case CUTTING -> pollSawStep(machine, callbacks);
        };
    }

    private StepPollResult pollDeployerStep(
            AnalyzedStep step,
            ResolvedStepMachine machine,
            Map<Integer, ItemStack> reusableHeldStock,
            PipelineCallbacks callbacks) {
        DeployerBlockEntity deployer = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.machinePos(), DeployerBlockEntity.class);
        DepotBlockEntity depotBe = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.depotPos(), DepotBlockEntity.class);
        if (deployer == null || depotBe == null) {
            callbacks.onStepFailure(Component.translatable("rsi.create.error.structure_changed"));
            return StepPollResult.FAILED;
        }
        DeployerState ds = SequencedAssemblyMachineSupport.readDeployerState(deployer);
        cachedDeployerState = ds;
        if (!SequencedAssemblyMachineSupport.DEPLOYER_MODE_USE.equals(ds.mode())) {
            callbacks.onStepFailure(Component.translatable("rsi.create.error.assembly_deployer_mode"));
            return StepPollResult.FAILED;
        }
        if (SequencedAssemblyMachineSupport.DEPLOYER_STATE_EXPANDING.equals(ds.state())
                || SequencedAssemblyMachineSupport.DEPLOYER_STATE_RETRACTING.equals(ds.state())) {
            sawActiveMachineRunning = true;
            callbacks.onStepProgressObserved();
        }
        // 仅在 RETRACTING && timer < 1000 时确认 BeltDeployerCallbacks 已结算，避免 timer == 1000 竞态。
        if (SequencedAssemblyMachineSupport.DEPLOYER_STATE_RETRACTING.equals(ds.state())
                && ds.timer() < 1000) {
            activeStepSettled = true;
            callbacks.onStepSettled();
        }

        if (!sawActiveMachineRunning || !SequencedAssemblyMachineSupport.DEPLOYER_STATE_WAITING.equals(ds.state())) {
            return StepPollResult.RUNNING;
        }

        List<ItemStack> depotItems = drainDepot(depotBe);
        harvestDeployerHandAndOverflow(deployer, step, reusableHeldStock, callbacks);

        if (depotItems.isEmpty()) {
            callbacks.onStepFailure(Component.translatable("rsi.create.error.output_removed"));
            return StepPollResult.FAILED;
        }
        for (int i = 1; i < depotItems.size(); i++) {
            callbacks.onByproductCollected(depotItems.get(i).copy());
        }
        activeStepSettled = true;
        callbacks.onStepSettled();
        callbacks.onStepCompletedWithOutput(depotItems.get(0).copy());
        return StepPollResult.STEP_DONE;
    }

    private StepPollResult pollPressStep(
            ResolvedStepMachine machine, PipelineCallbacks callbacks) {
        MechanicalPressBlockEntity press = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.machinePos(), MechanicalPressBlockEntity.class);
        DepotBlockEntity depotBe = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.depotPos(), DepotBlockEntity.class);
        if (press == null || depotBe == null) {
            callbacks.onStepFailure(Component.translatable("rsi.create.error.structure_changed"));
            return StepPollResult.FAILED;
        }
        PressingBehaviour pb = press.getPressingBehaviour();
        if (pb.running) {
            sawActiveMachineRunning = true;
            callbacks.onStepProgressObserved();
        }
        // 收紧为严格 > CYCLE / 2（> 120）或 pb.finished，避免 tick-120 执行前竞态误判已消费。
        if (pb.runningTicks > PressingBehaviour.CYCLE / 2 || pb.finished) {
            activeStepSettled = true;
            callbacks.onStepSettled();
        }
        if (!sawActiveMachineRunning || pb.running) {
            return StepPollResult.RUNNING;
        }

        List<ItemStack> depotItems = drainDepot(depotBe);
        if (depotItems.isEmpty()) {
            callbacks.onStepFailure(Component.translatable("rsi.create.error.output_removed"));
            return StepPollResult.FAILED;
        }
        for (int i = 1; i < depotItems.size(); i++) {
            callbacks.onByproductCollected(depotItems.get(i).copy());
        }
        activeStepSettled = true;
        callbacks.onStepSettled();
        callbacks.onStepCompletedWithOutput(depotItems.get(0).copy());
        return StepPollResult.STEP_DONE;
    }

    private StepPollResult pollSpoutStep(
            ResolvedStepMachine machine, PipelineCallbacks callbacks) {
        SpoutBlockEntity spout = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.machinePos(), SpoutBlockEntity.class);
        DepotBlockEntity depotBe = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.depotPos(), DepotBlockEntity.class);
        if (spout == null || depotBe == null) {
            callbacks.onStepFailure(Component.translatable("rsi.create.error.structure_changed"));
            return StepPollResult.FAILED;
        }
        if (spout.processingTicks >= 0) {
            sawActiveMachineRunning = true;
            callbacks.onStepProgressObserved();
            // 防 Tick-5 跨 BE tick 顺序竞态：仅在 ticks < 5 或 ticks == 5 且确认槽量/Depot 工件已变化时结算。
            if (spout.processingTicks < 5
                    || (spout.processingTicks == 5 && hasSpoutAlreadyApplied(spout, depotBe))) {
                markActiveStepSettledAndClearFluid();
                callbacks.onStepSettled();
            }
            return StepPollResult.RUNNING;
        }
        if (!sawActiveMachineRunning) {
            return StepPollResult.RUNNING;
        }

        List<ItemStack> depotItems = drainDepot(depotBe);
        if (depotItems.isEmpty()) {
            callbacks.onStepFailure(Component.translatable("rsi.create.error.output_removed"));
            return StepPollResult.FAILED;
        }
        for (int i = 1; i < depotItems.size(); i++) {
            callbacks.onByproductCollected(depotItems.get(i).copy());
        }
        markActiveStepSettledAndClearFluid();
        callbacks.onStepSettled();
        callbacks.onStepCompletedWithOutput(depotItems.get(0).copy());
        return StepPollResult.STEP_DONE;
    }

    private StepPollResult pollSawStep(
            ResolvedStepMachine machine, PipelineCallbacks callbacks) {
        SawBlockEntity saw = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.machinePos(), SawBlockEntity.class);
        if (saw == null) {
            callbacks.onStepFailure(Component.translatable("rsi.create.error.structure_changed"));
            return StepPollResult.FAILED;
        }
        if (!saw.inventory.isEmpty()) {
            sawActiveMachineRunning = true;
            callbacks.onStepProgressObserved();
        }
        if (!saw.inventory.appliedRecipe) {
            if (sawActiveMachineRunning && saw.inventory.isEmpty()) {
                callbacks.onStepFailure(Component.translatable("rsi.create.error.output_removed"));
                return StepPollResult.FAILED;
            }
            return StepPollResult.RUNNING;
        }

        // 在 Create 抛出掉落物前直接从 saw.inventory 槽 1..31 拦截真实产物。
        List<ItemStack> outputs = new ArrayList<>();
        for (int slot = 1; slot < saw.inventory.getSlots(); slot++) {
            ItemStack s = saw.inventory.getStackInSlot(slot);
            if (!s.isEmpty()) outputs.add(s.copy());
        }
        saw.inventory.clear();
        saw.inventory.remainingTime = -1.0F;
        saw.sendData();

        if (outputs.isEmpty()) {
            callbacks.onStepFailure(Component.translatable("rsi.create.error.output_removed"));
            return StepPollResult.FAILED;
        }
        for (int i = 1; i < outputs.size(); i++) {
            callbacks.onByproductCollected(outputs.get(i).copy());
        }
        activeStepSettled = true;
        callbacks.onStepSettled();
        callbacks.onStepCompletedWithOutput(outputs.get(0).copy());
        return StepPollResult.STEP_DONE;
    }

    // -------------------------------------------------------------------------
    // 底层机器槽位提取工具（供步骤完成与取消恢复共用）
    // -------------------------------------------------------------------------

    static List<ItemStack> drainDepot(DepotBlockEntity depotBe) {
        List<ItemStack> drained = new ArrayList<>();
        IItemHandler handler = depotBe.getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(null);
        if (handler != null) {
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                ItemStack stack = handler.getStackInSlot(slot);
                if (stack.isEmpty()) continue;
                ItemStack extracted = handler.extractItem(slot, stack.getCount(), false);
                if (!extracted.isEmpty()) drained.add(extracted.copy());
            }
        }
        DepotBehaviour depot = depotBe.getBehaviour(DepotBehaviour.TYPE);
        if (depot != null && !depot.getHeldItemStack().isEmpty()) {
            drained.add(depot.getHeldItemStack().copy());
            depot.removeHeldItem();
        }
        depotBe.notifyUpdate();
        return drained;
    }

    private static void harvestDeployerHandAndOverflow(
            DeployerBlockEntity deployer,
            AnalyzedStep step,
            Map<Integer, ItemStack> reusableHeldStock,
            PipelineCallbacks callbacks) {
        DeployerItemHandler handler = SequencedAssemblyMachineSupport.resolveDeployerHandler(deployer);
        if (handler == null) return;
        ItemStack held = handler.getHeld();
        if (!held.isEmpty()) {
            if (step.isReusableHeld()) {
                reusableHeldStock.put(step.aggregatedInputSlot(), held.copy());
            } else {
                // 消耗品残留的容器剩余物（如空桶/空瓶）归入副产物收集。
                callbacks.onByproductCollected(held.copy());
            }
            handler.set(ItemStack.EMPTY);
        }
        drainDeployerOverflowToByproducts(deployer, handler, callbacks::onByproductCollected);
    }

    static void drainDeployerOverflowToByproducts(
            DeployerBlockEntity deployer,
            DeployerItemHandler handler,
            Consumer<ItemStack> byproductSink) {
        int overflowCount = Math.max(0, handler.getSlots() - 1);
        for (int i = 0; i < overflowCount; i++) {
            ItemStack st = handler.extractItem(i, 64, false);
            if (!st.isEmpty()) byproductSink.accept(st.copy());
        }
        if (deployer.getPlayer() != null) {
            Inventory inv = deployer.getPlayer().getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                if (i == inv.selected) continue;
                ItemStack st = inv.getItem(i);
                if (!st.isEmpty()) {
                    byproductSink.accept(st.copy());
                    inv.setItem(i, ItemStack.EMPTY);
                }
            }
        }
    }
}
