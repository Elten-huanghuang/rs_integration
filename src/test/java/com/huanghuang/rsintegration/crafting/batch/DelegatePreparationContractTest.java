package com.huanghuang.rsintegration.crafting.batch;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Modifier;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DelegatePreparationContractTest {

    @Test
    void publicOperationEntryCannotBeBypassedBySubclasses() throws Exception {
        assertTrue(Modifier.isFinal(AbstractBatchDelegate.class
                .getMethod("start", OperationStartContext.class)
                .getModifiers()));
    }

    @Test
    void legacyValidationSuccessMapsToReady() {
        IBatchDelegate delegate = new StubDelegate(true);
        assertEquals(IBatchDelegate.PreparationState.READY,
                delegate.prepare(null, new ResourceLocation("test", "recipe"), null, BlockPos.ZERO).state());
    }

    @Test
    void legacyValidationFailureRemainsRetryable() {
        IBatchDelegate delegate = new StubDelegate(false);
        IBatchDelegate.PreparationResult result = delegate.prepare(
                null, new ResourceLocation("test", "recipe"), null, BlockPos.ZERO);
        assertEquals(IBatchDelegate.PreparationState.RETRY, result.state());
    }

    @Test
    void delegateCanDeclarePermanentContractFailure() {
        IBatchDelegate delegate = new StubDelegate(false) {
            @Override
            public PreparationResult prepare(ServerPlayer player, ResourceLocation recipeId,
                                             ResourceLocation dim, BlockPos pos) {
                return PreparationResult.fatal("recipe type unsupported");
            }
        };
        IBatchDelegate.PreparationResult result = delegate.prepare(
                null, new ResourceLocation("test", "recipe"), null, BlockPos.ZERO);
        assertEquals(IBatchDelegate.PreparationState.FATAL, result.state());
        assertEquals("recipe type unsupported", result.detail());
    }

    @Test
    void fatalPreparationCanCarryLocalizedPlayerMessage() {
        Component message = Component.translatable("rsi.wr.error.insufficient_wissen", "0", "1,000");
        IBatchDelegate.PreparationResult result =
                IBatchDelegate.PreparationResult.fatal("insufficient Wissen", message);

        assertEquals(IBatchDelegate.PreparationState.FATAL, result.state());
        assertEquals(message, result.userMessage());
    }

    @Test
    void genericWaitingPreparationIsRetryableAndCarriesItsReason() {
        Component message = Component.translatable(
                "rsi.wr.info.waiting_wissen", "0", "1,000");
        IBatchDelegate.PreparationResult result =
                IBatchDelegate.PreparationResult.waiting(
                        "machine requires more energy", message);

        assertEquals(IBatchDelegate.PreparationState.RETRY, result.state());
        assertEquals("machine requires more energy", result.detail());
        assertEquals(message, result.userMessage());
    }

    @Test
    void operationLeaseUsesDelegatesPhysicalMachinePosition() {
        IBatchDelegate delegate = new StubDelegate(true);
        assertEquals(BlockPos.ZERO,
                delegate.getOperationMachinePos(new BlockPos(8, 64, 8)));
    }

    @Test
    void operationLeaseFallsBackToBindingForVirtualDelegate() {
        BlockPos binding = new BlockPos(8, 64, 8);
        IBatchDelegate delegate = new StubDelegate(true) {
            @Override public BlockPos getMachinePos() { return null; }
        };
        assertEquals(binding, delegate.getOperationMachinePos(binding));
    }

    /** 清理后共享账本标记会重置；允许第二次结算就可能重复退款。 */
    @Test
    void repeatOnBatchFailedIsIgnored() {
        CountingDelegate delegate = new CountingDelegate();

        // 直接验证回收使用的防重入口，无须启动游戏和日志系统。
        assertTrue(delegate.claimTerminal(), "first settle must win");
        assertFalse(delegate.claimTerminal(), "second settle must be rejected");
        assertFalse(delegate.claimTerminal(), "third settle must be rejected");
    }

    private static class CountingDelegate extends AbstractBatchDelegate {
        int missingStateCleanups;

        boolean claimTerminal() {
            return markTerminalCleanup();
        }

        @Override
        protected void clearMissingMachineState(ServerPlayer player) {
            missingStateCleanups++;
        }

        @Override
        protected void clearMachineState(net.minecraft.world.level.block.entity.BlockEntity be,
                                         ServerPlayer player) {
            missingStateCleanups++;
        }

        @Override
        protected boolean isMachineCraftFinished(
                ServerLevel level, net.minecraft.world.level.block.entity.BlockEntity be) {
            return false;
        }

        @Override
        public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                      ResourceLocation dim, BlockPos pos) {
            return true;
        }

        @Override protected boolean startOperationImpl(OperationStartContext context) { return false; }
        @Override public OperationOutputSource outputSource() {
            return OperationOutputSource.single(player -> ItemStack.EMPTY, outputContract());
        }
        @Override public void cleanup(ServerPlayer player) {}
        // 返回坐标，让回收走物理机器分支。
        @Override public BlockPos getMachinePos() { return BlockPos.ZERO; }
    }

    private static class StubDelegate implements IBatchDelegate, MachineOperation {
        @Override public MachineOperation machineOperation() { return this; }

        private final boolean valid;

        StubDelegate(boolean valid) {
            this.valid = valid;
        }

        @Override
        public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                       ResourceLocation dim, BlockPos pos) {
            return valid;
        }

        @Override public boolean start(OperationStartContext context) { return false; }
        @Override public CraftObservation observe(ServerLevel level) { return new CraftObservation(false ? CraftPhase.DONE : CraftPhase.WORKING); }
        @Override public OperationOutputSource outputSource() {
            return OperationOutputSource.single(player -> ItemStack.EMPTY, outputContract());
        }
        @Override public void recover(ServerPlayer player, String reason) {}
        @Override public void cleanup(ServerPlayer player) {}
        @Override public BlockPos getMachinePos() { return BlockPos.ZERO; }
    }
}
