package com.huanghuang.rsintegration.mods.common;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.service.InstantBatchDelegate;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/** 瞬时服务端菜单机器的共同材料和实物移交；具体菜单槽位、按钮及产物判定仍归适配器。 */
public abstract class MenuMachineBatchDelegate extends InstantBatchDelegate {
    protected ServerLevel level;
    protected BlockPos pos;
    protected ItemStack expected = ItemStack.EMPTY;
    protected final List<ItemStack> results = new ArrayList<>();
    protected boolean done;

    /** 菜单委托原有私有账本路径允许端点解析，不能用普通槽位预分配路径替代。 */
    protected final boolean startPrivateMenuOperation(ServerPlayer player, List<IngredientSpec> specs,
                                                      ResourceKey<Level> dimension) {
        try (ExtractionLedger privateLedger = materialAccess().newLedger()) {
            this.ledger = privateLedger;
            this.usingSharedLedger = false;
            if (storageEndpoint() == null) {
                setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, dimension, pos).orElse(null));
            }
            privateLedger.setStorageEndpoint(storageEndpoint());
            List<ItemStack> materials = new ArrayList<>(specs.size());
            for (IngredientSpec spec : specs) {
                ItemStack stack = MaterialAccess.ensureMaterialAvailable(player, dimension, pos,
                        spec.ingredient(), spec.count(), privateLedger);
                if (stack.isEmpty()) {
                    privateLedger.cancelUncommittedReservations();
                    return false;
                }
                materials.add(stack.copy());
            }
            if (!privateLedger.commitToEndpoint(storageEndpoint(), player)) return false;
            if (privateLedger.committedMatchesSlots(materials) && startMenuOperation(player, materials)) return true;
            privateLedger.refundCommittedToEndpoint(storageEndpoint(), player);
            return false;
        }
    }

    @Override public boolean startPreparedOperation(@Nonnull ServerPlayer player,
            @Nonnull List<ItemStack> materials, @Nonnull ExtractionLedger sharedLedger) {
        this.ledger = sharedLedger;
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        return startMenuOperation(player, materials);
    }

    protected abstract boolean startMenuOperation(ServerPlayer player, List<ItemStack> materials);

    @Override public BatchConcurrencyCapabilities concurrencyCapabilities() { return BatchConcurrencyCapabilities.delegateResult(); }
    @Override protected boolean isMachineCraftFinished(@Nonnull ServerLevel level, @Nonnull BlockEntity be) { return done; }
    @Override protected CraftObservation observeMissingMachineCraft(@Nonnull ServerLevel level, @Nonnull BlockPos pos) {
        return done ? doneObservation() : workingObservation();
    }

    @Override public OperationOutputSource outputSource() {
        return player -> {
            List<ItemStack> output = results.stream().map(ItemStack::copy).toList();
            results.clear();
            done = false;
            resetInstantBatch();
            afterMenuOutput();
            return OperationOutputSource.Handoff.physical(output, outputContract());
        };
    }

    /** 保留具体菜单原有的私有账本结算时机。共享账本由父链结算。 */
    protected void afterMenuOutput() {}

    @Override public ExpectedProduction getExpectedProduction() {
        return expected.isEmpty() ? null : new ExpectedProduction(
                expected, scaledCount(expected.getCount(), preparedExecutions()));
    }

    protected abstract void clearMenu();

    protected final void resetMenuOperation() {
        clearMenu();
        results.clear();
        done = false;
        resetInstantBatch();
        resetState();
    }

    @Override protected void clearMachineState(BlockEntity be, ServerPlayer player) { resetMenuOperation(); }
    @Override public void cleanup(@Nullable ServerPlayer player) { resetMenuOperation(); }
    @Override public BlockPos getMachinePos() { return pos; }
}
