package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.ResolvedStepMachine;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AnalyzedAssembly;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AnalyzedStep;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AssemblyStepKind;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreatePhysicalRecovery;
import com.simibubi.create.content.fluids.spout.SpoutBlockEntity;
import com.simibubi.create.content.kinetics.deployer.DeployerBlockEntity;
import com.simibubi.create.content.kinetics.deployer.DeployerItemHandler;
import com.simibubi.create.content.kinetics.saw.SawBlockEntity;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import com.simibubi.create.foundation.blockEntity.behaviour.fluid.SmartFluidTankBehaviour;
import com.simibubi.create.foundation.fluid.SmartFluidTank;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 序列装配阶段化取消/故障/卸载/离线安全回收核算协作者（同包 package-private）。
 *
 * <p>核心资源守恒规则：</p>
 * <ul>
 *     <li>Step 0 尚未结算前取消：精准退回原始材料（含注液器中尚未消耗的超额注入流体，绝不盗抽玩家预存流体）。</li>
 *     <li>完成 ≥ 1 步或当前步已结算后取消：标记 {@code inputsConsumed = true}（绝不把半成品还原成原材料、绝不双退），
 *     安全取出并保留真实半成品完整 {@code "SequencedAssembly"} NBT、磨损耐久工具、催化剂、副产物，
 *     同时仅退回后续未执行步骤的余料与流体。</li>
 *     <li>区块卸载取消（{@code inspectActiveMachine == false}）：若工件仍在未加载机器内（{@code currentItemInMachine == true}），
 *     绝不从内存复制一份退回（杜绝卸载刷物），同时仍诚实归还尚未执行的后续步骤余料。</li>
 *     <li>全面经 {@link CreatePhysicalRecovery} 投递已取出实物与流体（支持 {@code player == null} 与离线玩家，
 *     绝不静默吞掉半成品/工具/成品，也绝不泄漏裸 {@link FluidTokenItem}）。</li>
 * </ul>
 */
final class SequencedAssemblyRecoveryPlanner {
    private SequencedAssemblyRecoveryPlanner() {}

    /** 纯恢复计划快照。 */
    record RecoveryPlan(
            boolean inputsConsumed,
            List<ItemStack> unconsumedOriginalInputs,
            List<ItemStack> transformedAndByproductReturns) {
        RecoveryPlan {
            unconsumedOriginalInputs = List.copyOf(unconsumedOriginalInputs);
            transformedAndByproductReturns = List.copyOf(transformedAndByproductReturns);
        }
    }

    record SettledRecovery(boolean inputsConsumed, List<ItemStack> unconsumedOriginalInputs) {}

    /**
     * 纯函数恢复核算器（供 {@link SequencedAssemblyBatchDelegate#buildCancellationRecovery} 与单元测试直接验证）。
     */
    static RecoveryPlan buildCancellationRecovery(
            int completedSteps,
            boolean activeStepSettled,
            ItemStack recoveredActiveItem,
            ItemStack recoveredActiveHeld,
            boolean activeHeldIsReusable,
            ItemStack recoveredActiveFluidToken,
            List<ItemStack> remainingFutureSlots,
            List<IngredientSpec> requiredSpecs,
            Map<Integer, ItemStack> reusableHeldStock,
            List<ItemStack> byproducts) {
        boolean anyConsumed = completedSteps > 0 || activeStepSettled;
        List<ItemStack> unconsumedOriginals = new ArrayList<>();
        List<ItemStack> transformedReturns = new ArrayList<>();

        // 1. 当前活动工件：Step 0 未结算时属于未消耗原基底；否则为已转化半成品（保留完整 NBT）或成品。
        if (recoveredActiveItem != null && !recoveredActiveItem.isEmpty()) {
            if (!anyConsumed && !SequencedAssemblyRecipeSupport.hasSequencedAssemblyTag(recoveredActiveItem)) {
                unconsumedOriginals.add(recoveredActiveItem.copy());
            } else {
                transformedReturns.add(recoveredActiveItem.copy());
            }
        }

        // 2. 当前机械手主手手持物：
        if (recoveredActiveHeld != null && !recoveredActiveHeld.isEmpty()) {
            if (!activeStepSettled) {
                unconsumedOriginals.add(recoveredActiveHeld.copy());
            } else if (activeHeldIsReusable && recoveredActiveHeld.isDamageableItem()
                    && recoveredActiveHeld.getDamageValue() > 0) {
                transformedReturns.add(recoveredActiveHeld.copy());
            } else if (activeHeldIsReusable) {
                unconsumedOriginals.add(recoveredActiveHeld.copy());
            } else {
                // 已消耗手持物的容器剩余物（例如空桶/空瓶）
                transformedReturns.add(recoveredActiveHeld.copy());
            }
        }

        // 3. 当前注液步尚未消耗的抽回流体凭据（绝不含玩家预存流体）：
        if (!activeStepSettled && recoveredActiveFluidToken != null && !recoveredActiveFluidToken.isEmpty()) {
            unconsumedOriginals.add(recoveredActiveFluidToken.copy());
        }

        // 4. 所有未执行后续步骤的剩余原料（物品 + 流体凭据）：
        if (remainingFutureSlots != null) {
            for (ItemStack slot : remainingFutureSlots) {
                if (slot != null && !slot.isEmpty()) {
                    unconsumedOriginals.add(slot.copy());
                }
            }
        }

        // 5. 跨轮复用的存活催化剂与耐久工具：
        if (reusableHeldStock != null) {
            for (Map.Entry<Integer, ItemStack> entry : reusableHeldStock.entrySet()) {
                ItemStack stack = entry.getValue();
                if (stack == null || stack.isEmpty()) continue;
                int slot = entry.getKey();
                boolean isDamagedTool = stack.isDamageableItem() && stack.getDamageValue() > 0
                        && slot >= 0 && slot < requiredSpecs.size()
                        && requiredSpecs.get(slot).role() == DemandRole.DURABILITY;
                if (isDamagedTool) {
                    transformedReturns.add(stack.copy());
                } else {
                    unconsumedOriginals.add(stack.copy());
                }
            }
        }

        // 6. 先前已完成步骤收集到的全部副产物/容器剩余物：
        if (byproducts != null) {
            for (ItemStack byproduct : byproducts) {
                if (byproduct != null && !byproduct.isEmpty()) {
                    transformedReturns.add(byproduct.copy());
                }
            }
        }

        return new RecoveryPlan(anyConsumed, unconsumedOriginals, transformedReturns);
    }

    /**
     * 执行物理提取、回收核算并通过 {@link CreatePhysicalRecovery} 安全归还所有已转化实物与副产物。
     * 返回 {@link SettledRecovery} 交由主委托做 {@code settleFailureRecoveredInputs}。
     */
    static SettledRecovery executePipelineRecovery(
            @Nullable ServerPlayer player,
            @Nullable MinecraftServer server,
            @Nullable UUID ownerPlayerId,
            @Nullable CraftStorageEndpoint endpoint,
            @Nullable ServerLevel fallbackDropLevel,
            @Nullable BlockPos fallbackDropPos,
            @Nullable AnalyzedAssembly analyzed,
            Map<AssemblyStepKind, ResolvedStepMachine> assignedMachines,
            SequencedAssemblyStepExecutor stepExecutor,
            int currentStep,
            ItemStack currentItem,
            ItemStack finalPhysicalOutput,
            List<ItemStack> remaining,
            List<IngredientSpec> required,
            Map<Integer, ItemStack> reusableHeldStock,
            List<ItemStack> collectedByproducts,
            boolean inspectActiveMachine) {
        ItemStack recoveredWorkpiece = ItemStack.EMPTY;
        ItemStack recoveredHeld = ItemStack.EMPTY;
        ItemStack recoveredFluidToken = ItemStack.EMPTY;
        ServerLevel dropLevel = fallbackDropLevel;
        BlockPos dropPos = fallbackDropPos;

        boolean currentItemInMachine = stepExecutor.isCurrentItemInMachine();
        if (inspectActiveMachine && currentItemInMachine && analyzed != null && currentStep < analyzed.totalSteps()) {
            AnalyzedStep step = analyzed.stepForGlobalIndex(currentStep);
            ResolvedStepMachine machine = assignedMachines.get(step.kind());
            if (machine != null && CreateKineticSupport.isPosLoaded(machine.level(), machine.machinePos())) {
                dropLevel = machine.level();
                dropPos = machine.depotPos() != null ? machine.depotPos() : machine.machinePos();
                switch (step.kind()) {
                    case DEPLOYING -> {
                        DepotBlockEntity depotBe = CreateKineticSupport.loadedBlockEntity(
                                machine.level(), machine.depotPos(), DepotBlockEntity.class);
                        if (depotBe != null) {
                            List<ItemStack> items = SequencedAssemblyStepExecutor.drainDepot(depotBe);
                            if (!items.isEmpty()) recoveredWorkpiece = items.get(0);
                            for (int i = 1; i < items.size(); i++) collectedByproducts.add(items.get(i));
                        }
                        DeployerBlockEntity deployer = CreateKineticSupport.loadedBlockEntity(
                                machine.level(), machine.machinePos(), DeployerBlockEntity.class);
                        if (deployer != null) {
                            DeployerItemHandler handler = SequencedAssemblyMachineSupport.resolveDeployerHandler(deployer);
                            if (handler != null) {
                                ItemStack held = handler.getHeld();
                                if (!held.isEmpty()) {
                                    recoveredHeld = held.copy();
                                    handler.set(ItemStack.EMPTY);
                                }
                                SequencedAssemblyStepExecutor.drainDeployerOverflowToByproducts(
                                        deployer, handler, collectedByproducts::add);
                            }
                        }
                    }
                    case PRESSING -> {
                        DepotBlockEntity depotBe = CreateKineticSupport.loadedBlockEntity(
                                machine.level(), machine.depotPos(), DepotBlockEntity.class);
                        if (depotBe != null) {
                            List<ItemStack> items = SequencedAssemblyStepExecutor.drainDepot(depotBe);
                            if (!items.isEmpty()) recoveredWorkpiece = items.get(0);
                            for (int i = 1; i < items.size(); i++) collectedByproducts.add(items.get(i));
                        }
                    }
                    case FILLING -> {
                        DepotBlockEntity depotBe = CreateKineticSupport.loadedBlockEntity(
                                machine.level(), machine.depotPos(), DepotBlockEntity.class);
                        if (depotBe != null) {
                            List<ItemStack> items = SequencedAssemblyStepExecutor.drainDepot(depotBe);
                            if (!items.isEmpty()) recoveredWorkpiece = items.get(0);
                            for (int i = 1; i < items.size(); i++) collectedByproducts.add(items.get(i));
                        }
                        SpoutBlockEntity spout = CreateKineticSupport.loadedBlockEntity(
                                machine.level(), machine.machinePos(), SpoutBlockEntity.class);
                        if (!stepExecutor.isActiveStepSettled()) {
                            boolean itemAlreadyTransformed = recoveredWorkpiece.isEmpty()
                                    || !stepExecutor.matchesUnchangedActiveInput(recoveredWorkpiece);
                            boolean spoutPastApplyPoint = spout != null
                                    && ((spout.processingTicks >= 0 && spout.processingTicks < 5)
                                    || (spout.processingTicks == 5 && stepExecutor.hasSpoutTankConsumedInjected(spout)));
                            if (itemAlreadyTransformed || spoutPastApplyPoint) {
                                stepExecutor.markActiveStepSettledAndClearFluid();
                            }
                        }
                        FluidStack activeFluid = stepExecutor.activeInjectedFluid();
                        if (!stepExecutor.isActiveStepSettled() && !activeFluid.isEmpty() && spout != null) {
                            // 绝不盗抽玩家预存流体，也不在注液于两次 poll 间已完成至 -1 时二次回收：
                            // 仅在明确未结算时抽回高于 preExistingMb 的超额注入量。
                            boolean safeToDrain = spout.processingTicks > 5
                                    || (spout.processingTicks == 5 && !stepExecutor.hasSpoutTankConsumedInjected(spout))
                                    || (spout.processingTicks == -1
                                    && !stepExecutor.sawActiveMachineRunning()
                                    && stepExecutor.matchesUnchangedActiveInput(recoveredWorkpiece));
                            if (safeToDrain) {
                                SmartFluidTankBehaviour tb = spout.getBehaviour(SmartFluidTankBehaviour.TYPE);
                                if (tb != null) {
                                    SmartFluidTank tank = tb.getPrimaryHandler();
                                    FluidStack stored = tank.getFluid();
                                    if (!stored.isEmpty() && stored.isFluidEqual(activeFluid)) {
                                        int surplus = Math.max(0,
                                                stored.getAmount() - stepExecutor.activeSpoutPreExistingFluidMb());
                                        int drainable = Math.min(activeFluid.getAmount(), surplus);
                                        if (drainable > 0) {
                                            FluidStack request = activeFluid.copy();
                                            request.setAmount(drainable);
                                            FluidStack drained = tank.drain(request, IFluidHandler.FluidAction.EXECUTE);
                                            if (!drained.isEmpty()) {
                                                recoveredFluidToken = FluidTokenItem.token(drained);
                                            }
                                        }
                                    }
                                }
                                spout.processingTicks = -1;
                                spout.notifyUpdate();
                            }
                        }
                    }
                    case CUTTING -> {
                        SawBlockEntity saw = CreateKineticSupport.loadedBlockEntity(
                                machine.level(), machine.machinePos(), SawBlockEntity.class);
                        if (saw != null && !saw.inventory.isEmpty()) {
                            if (!saw.inventory.appliedRecipe) {
                                recoveredWorkpiece = saw.inventory.getStackInSlot(0).copy();
                            } else {
                                stepExecutor.markActiveStepSettledAndClearFluid();
                                for (int s = 1; s < saw.inventory.getSlots(); s++) {
                                    ItemStack st = saw.inventory.getStackInSlot(s);
                                    if (!st.isEmpty()) {
                                        if (recoveredWorkpiece.isEmpty()) recoveredWorkpiece = st.copy();
                                        else collectedByproducts.add(st.copy());
                                    }
                                }
                            }
                            saw.inventory.clear();
                            saw.inventory.remainingTime = -1.0F;
                            saw.sendData();
                        }
                    }
                }
            }
        } else if (!currentItemInMachine && !currentItem.isEmpty()) {
            // 仅当工件确实不在任何机器内时才退回内存中的 currentItem，彻底杜绝区块卸载取消复制工件。
            recoveredWorkpiece = currentItem.copy();
        } else if (!currentItemInMachine && !finalPhysicalOutput.isEmpty()) {
            // 已产出成品尚未交接即被取消：绝不静默丢弃！
            recoveredWorkpiece = finalPhysicalOutput.copy();
        }

        RecoveryPlan plan = buildCancellationRecovery(
                currentStep,
                stepExecutor.isActiveStepSettled(),
                recoveredWorkpiece,
                recoveredHeld,
                stepExecutor.isActiveHeldReusable(),
                recoveredFluidToken,
                remaining,
                required,
                reusableHeldStock,
                collectedByproducts);

        boolean finalConsumed = plan.inputsConsumed() || (currentItemInMachine && !inspectActiveMachine);

        // 通过 Wave 1 CreatePhysicalRecovery 无玩家安全归还真实半成品 NBT、已产成品、磨损工具与副产物。
        CreatePhysicalRecovery.returnPhysicalItemsSafely(
                player, server, ownerPlayerId, endpoint, dropLevel, dropPos,
                plan.transformedAndByproductReturns());

        return new SettledRecovery(finalConsumed, plan.unconsumedOriginalInputs());
    }
}
