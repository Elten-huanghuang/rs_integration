package com.huanghuang.rsintegration.mods.botania;

import com.huanghuang.rsintegration.crafting.loadbalancer.OperationQueue;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.p3pp3rf1y.sophisticatedcore.upgrades.magnet.MagnetUpgradeWrapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ManaPoolParallelOwnershipTest extends BootstrapTest {
    private static final BlockPos POOL = new BlockPos(0, 64, 0);

    @Test
    void carriedAndPlacedBackpackMagnetsSkipOperationInputsButStillAcceptOrdinaryDrops() throws Exception {
        ItemEntity input = mock(ItemEntity.class);
        ItemEntity ordinary = mock(ItemEntity.class);
        when(input.getUUID()).thenReturn(UUID.randomUUID());
        when(input.getPersistentData()).thenReturn(new CompoundTag());
        when(ordinary.getPersistentData()).thenReturn(new CompoundTag());
        BotaniaDelegateSupport.protectOperationInput(input);

        var wrapper = mock(MagnetUpgradeWrapper.class, CALLS_REAL_METHODS);
        var canNotPickup = MagnetUpgradeWrapper.class.getDeclaredMethod("canNotPickup", Entity.class, Entity.class);
        canNotPickup.setAccessible(true);
        Player carrier = mock(Player.class);
        assertTrue((boolean) canNotPickup.invoke(wrapper, input, carrier));
        assertTrue((boolean) canNotPickup.invoke(wrapper, input, null));
        assertFalse((boolean) canNotPickup.invoke(wrapper, ordinary, carrier));
        assertFalse((boolean) canNotPickup.invoke(wrapper, ordinary, null));
    }

    @Test
    void oldWideScanWouldConsumeLaterAdjacentReplicationInputs() {
        ItemStack expected = new ItemStack(Items.DIAMOND, 2);
        ItemStack otherInput = new ItemStack(Items.DIAMOND, 5);
        Vec3 otherPoolInput = new Vec3(1.5, 64.75, 0.5);
        assertTrue(new AABB(POOL).inflate(1.5).contains(otherPoolInput));
        assertTrue(ItemStack.isSameItemSameTags(otherInput, expected));
        assertTrue(otherInput.getCount() >= expected.getCount());
        assertFalse(ManaPoolBatchDelegate.acceptsPhysicalOutput(
                POOL, otherPoolInput, otherInput, expected, false));
    }

    @Test
    void evenSamePoolInputRequiresBotaniaInfusionFlag() {
        ItemStack stack = new ItemStack(Items.DIAMOND, 5);
        assertFalse(ManaPoolBatchDelegate.acceptsPhysicalOutput(
                POOL, new Vec3(0.5, 64.75, 0.5), stack, stack, false));
    }

    @Test
    void neighborOutputsCannotBeCollectedEvenWhenTheyHaveNativeFlag() {
        ItemStack stack = new ItemStack(Items.DIAMOND, 2);
        assertFalse(ManaPoolBatchDelegate.acceptsPhysicalOutput(
                POOL, new Vec3(1.5, 65.5, 0.5), stack, stack, true));
    }

    @Test
    void splitOutputBelowRecipeStackCountStillBelongsToThisPool() {
        ItemStack expected = new ItemStack(Items.DIAMOND, 2);
        assertTrue(ManaPoolBatchDelegate.acceptsPhysicalOutput(
                POOL, new Vec3(0.5, 65.5, 0.5), expected.copyWithCount(1), expected, true));
        ItemStack differentState = expected.copy();
        differentState.getOrCreateTag().putInt("state", 1);
        assertFalse(ManaPoolBatchDelegate.acceptsPhysicalOutput(
                POOL, new Vec3(0.5, 65.5, 0.5), differentState, expected, true));
    }

    @Test
    void sixAdjacentWorkersFinishUnevenWindowsWithoutStealingInputs() {
        int completed = 0;
        int produced = 0;
        for (int window = 0; window < 32; window++) {
            OperationQueue queue = new OperationQueue(32);
            List<Integer> batches = new ArrayList<>();
            for (int worker = 0; worker < 6; worker++) {
                batches.add(queue.claimBatch(worker,
                        ManaPoolBatchDelegate.parallelWorkerBatchSize(32, 6)).size());
            }
            assertEquals(List.of(6, 6, 6, 6, 6, 2), batches);
            for (int worker = 0; worker < 6; worker++) {
                BlockPos pool = POOL.offset(worker, 0, 0);
                ItemStack expected = new ItemStack(Items.DIAMOND, 2);
                for (int other = worker + 1; other < 6; other++) {
                    assertFalse(ManaPoolBatchDelegate.acceptsPhysicalOutput(pool,
                            new Vec3(other + 0.5, 64.75, 0.5),
                            expected.copyWithCount(batches.get(other)), expected, false));
                }
                for (int operation = 0; operation < batches.get(worker); operation++) {
                    assertTrue(ManaPoolBatchDelegate.acceptsPhysicalOutput(pool,
                            new Vec3(worker + 0.5, 65.5, 0.5), expected, expected, true));
                    produced += expected.getCount();
                }
                completed += queue.completeBatch(worker).size();
            }
            assertTrue(queue.isComplete());
            assertEquals(0, queue.runningOperations());
        }
        assertEquals(1024, completed);
        assertEquals(2048, produced);
    }

    @Test
    void parallelShareRespectsManaWithoutIncreasingOrZeroingClaim() {
        int share = ManaPoolBatchDelegate.parallelWorkerBatchSize(32, 6);
        assertEquals(6, ManaPoolBatchDelegate.physicalBatchSize(share, 12000, 2000));
        assertEquals(2, ManaPoolBatchDelegate.physicalBatchSize(share, 4000, 2000));
        assertEquals(1, ManaPoolBatchDelegate.physicalBatchSize(share, 0, 2000));
    }

}
