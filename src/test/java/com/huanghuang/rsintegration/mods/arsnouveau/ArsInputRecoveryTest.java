package com.huanghuang.rsintegration.mods.arsnouveau;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation.CraftPhase;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.setField;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ArsInputRecoveryTest extends BootstrapTest {
    @BeforeAll
    static void initializeModRuntime() {
        RsiTestKit.initModConfigs();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void offlineAbortRecoversActualInputAndPedestalSurvivorsOnly(boolean apparatus) {
        Fixture f = new Fixture(apparatus);
        assertTrue(f.start());
        f.machine.stack.shrink(1);
        f.pedestal.stack.shrink(2);

        f.recover("offline");
        f.recover("repeat");

        assertEquals(List.of(2, 2), counts(f.delegate.failureRecoveredInputs()));
        assertTrue(f.machine.stack.isEmpty());
        assertTrue(f.pedestal.stack.isEmpty());
        assertTrue(f.delegate.physicalFailureCleanupCompleted());
        verifyNoInteractions(f.endpoint);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void abortKeepsCompletedOutputAndForeignPedestalItems(boolean apparatus) {
        Fixture f = new Fixture(apparatus);
        assertTrue(f.start());
        f.machine.stack = new ItemStack(Items.NETHERITE_INGOT);
        f.pedestal.stack = tagged("foreign", 4);

        f.recover("offline");

        assertTrue(f.delegate.failureRecoveredInputs().isEmpty());
        assertEquals(Items.NETHERITE_INGOT, f.machine.stack.getItem());
        assertEquals("foreign", f.pedestal.stack.getTag().getString("owner"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void replacementMachineIsNotStoppedOrClaimed(boolean apparatus) {
        Fixture f = new Fixture(apparatus);
        assertTrue(f.start());
        Machine replacement = f.holder(BlockPos.ZERO, true);
        replacement.isCrafting = true;
        replacement.counter = 50;
        replacement.stack = tagged("central", 3);

        f.recover("replaced");

        assertEquals(1, f.delegate.failureRecoveredInputs().size());
        assertEquals(4, f.delegate.failureRecoveredInputs().get(0).getCount());
        assertEquals(3, f.machine.stack.getCount());
        assertEquals(3, replacement.stack.getCount());
        assertTrue(replacement.isCrafting);
        assertEquals(50, replacement.counter);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void missingMachineStillRecoversItsOriginalSupportPedestal(boolean apparatus) {
        Fixture f = new Fixture(apparatus);
        assertTrue(f.start());
        when(f.level.getBlockEntity(BlockPos.ZERO)).thenReturn(null);

        f.recover("missing");

        assertEquals(1, f.delegate.failureRecoveredInputs().size());
        assertEquals(4, f.delegate.failureRecoveredInputs().get(0).getCount());
        assertEquals(3, f.machine.stack.getCount());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void partialPlacementFailureReturnsHeldAndPlacedInputsThroughOneReceipt(boolean apparatus) {
        Fixture f = new Fixture(apparatus);
        f.machine.positions = List.of(BlockPos.ZERO.east(), BlockPos.ZERO.west());
        setField(f.delegate, "pedestalLayout", ArsPedestalLayout.captureAllowEmpty(f.level, BlockPos.ZERO));
        List<ItemStack> materials = List.of(tagged("central", 3), tagged("pedestal", 4), tagged("unplaced", 2));

        assertFalse(f.delegate.startPreparedOperation(f.player, materials, f.ledger));
        f.recover("start rejected");

        assertEquals(List.of(3, 4, 2), counts(f.delegate.failureRecoveredInputs()));
        assertTrue(f.machine.stack.isEmpty());
        assertTrue(f.pedestal.stack.isEmpty());
        verifyNoInteractions(f.endpoint);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectedBusyStartDoesNotClearManualInputsOrRefundTheSharedLedger(boolean apparatus) {
        Fixture f = new Fixture(apparatus);
        f.machine.stack = new ItemStack(Items.GOLD_INGOT);
        f.machine.isCrafting = true;

        assertFalse(f.start());
        f.recover("busy");

        assertEquals(List.of(3, 4), counts(f.delegate.failureRecoveredInputs()));
        assertEquals(Items.GOLD_INGOT, f.machine.stack.getItem());
        assertTrue(f.machine.isCrafting);
        verifyNoInteractions(f.endpoint);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unavailableWorldDoesNotInventRefundsForPlacedInputs(boolean apparatus) {
        Fixture f = new Fixture(apparatus);
        assertTrue(f.start());
        f.delegate.setMachineServer(mock(MinecraftServer.class));

        f.recover("dimension unavailable");

        assertTrue(f.delegate.failureRecoveredInputs().isEmpty());
        assertEquals(3, f.machine.stack.getCount());
        assertEquals(4, f.pedestal.stack.getCount());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void abortDoesNotStopAnotherCraftInTheSameBlockEntity(boolean apparatus) {
        Fixture f = new Fixture(apparatus);
        assertTrue(f.start());
        f.machine.stack = tagged("another craft", 3);
        f.machine.isCrafting = true;
        f.machine.counter = 80;

        f.recover("external replacement");

        assertTrue(f.machine.isCrafting);
        assertEquals(80, f.machine.counter);
        assertEquals("another craft", f.machine.stack.getTag().getString("owner"));
        assertEquals(1, f.delegate.failureRecoveredInputs().size());
    }

    @Test
    void busyRepeatDoesNotRefundASecondCopyOfReusableCatalysts() {
        Fixture f = new Fixture(false);
        assertTrue(f.start());
        f.machine.stack = new ItemStack(Items.NETHERITE_INGOT);
        assertEquals(Items.NETHERITE_INGOT, f.delegate.outputSource().collectFinal(f.player).stacks().get(0).getItem());
        f.pedestal.stack.shrink(2);
        f.machine.stack = new ItemStack(Items.GOLD_INGOT);

        assertFalse(f.start());
        f.recover("repeat busy");

        assertEquals(List.of(2, 3), counts(f.delegate.failureRecoveredInputs()));
        assertEquals(Items.GOLD_INGOT, f.machine.stack.getItem());
        assertTrue(f.pedestal.stack.isEmpty());
        verifyNoInteractions(f.endpoint);
    }

    @ParameterizedTest
    @ValueSource(ints = {100, 99, 90, 1, 0})
    void imbuementCollectsOutputEvenWhenExtraTicksRunBeforeFirstPoll(int remainingTicks) {
        Fixture f = new Fixture(false);
        assertTrue(f.start());
        // 灌注室写入成品会重置倒计时，加速时同一游戏刻内还会继续更新。
        f.machine.setItem(0, new ItemStack(Items.NETHERITE_INGOT));
        f.machine.craftTicks = remainingTicks;

        try (var access = mockStatic(ArsTileAccess.class, CALLS_REAL_METHODS)) {
            access.when(() -> ArsTileAccess.isImbuement(f.machine)).thenReturn(true);
            assertEquals(CraftPhase.DONE, f.delegate.observe(f.level).phase());
            var output = f.delegate.outputSource();
            assertEquals(List.of(Items.NETHERITE_INGOT),
                    output.collectFinal(f.player).stacks().stream().map(ItemStack::getItem).toList());
            assertTrue(output.collectFinal(f.player).stacks().isEmpty());
            assertEquals(4, f.pedestal.stack.getCount());
        }
    }

    @Test
    void imbuementWaitsForReplacementAndRechecksOutputBeforeExtraction() {
        Fixture f = new Fixture(false);
        setField(f.delegate, "expectedOutput", tagged("central", 3));
        assertTrue(f.start());
        try (var access = mockStatic(ArsTileAccess.class, CALLS_REAL_METHODS)) {
            access.when(() -> ArsTileAccess.isImbuement(f.machine)).thenReturn(true);
            // 即使原料与产物完全相同，也不能在机器实际替换堆之前收走原料。
            f.machine.craftTicks = 100;
            assertEquals(CraftPhase.WORKING, f.delegate.observe(f.level).phase());
            f.machine.setItem(0, tagged("other", 3));
            assertEquals(CraftPhase.WORKING, f.delegate.observe(f.level).phase());
            f.machine.setItem(0, tagged("central", 2));
            assertEquals(CraftPhase.WORKING, f.delegate.observe(f.level).phase());
            f.machine.setItem(0, tagged("central", 3));
            assertEquals(CraftPhase.DONE, f.delegate.observe(f.level).phase());

            f.machine.setItem(0, tagged("other", 3));
            assertTrue(f.delegate.outputSource().collectFinal(f.player).stacks().isEmpty());
            assertEquals("other", f.machine.stack.getTag().getString("owner"));
        }
    }

    @Test
    void imbuementDoesNotCollectMatchingOutputFromReplacementMachine() {
        Fixture f = new Fixture(false);
        assertTrue(f.start());
        Machine replacement = f.holder(BlockPos.ZERO, false);
        replacement.setItem(0, new ItemStack(Items.NETHERITE_INGOT));

        assertTrue(f.delegate.outputSource().collectFinal(f.player).stacks().isEmpty());
        assertEquals(Items.NETHERITE_INGOT, replacement.stack.getItem());
    }

    @Test
    void imbuementPublishesOnlyActualOwnedPedestalSurvivors() {
        Fixture f = new Fixture(false);
        assertTrue(f.start());
        f.pedestal.stack.shrink(2);

        List<ItemStack> returned = f.delegate.collectReusableMaterials(f.player);

        assertEquals(1, returned.size());
        assertEquals(2, returned.get(0).getCount());
        assertEquals("pedestal", returned.get(0).getTag().getString("owner"));
        assertTrue(f.pedestal.stack.isEmpty());
        assertEquals(3, f.machine.stack.getCount());
        assertTrue(f.delegate.collectReusableMaterials(f.player).isEmpty());
        verifyNoInteractions(f.endpoint);
    }

    @Test
    void imbuementDoesNotPublishForeignOrReplacedPedestalContents() {
        Fixture f = new Fixture(false);
        assertTrue(f.start());
        f.pedestal.stack = tagged("foreign", 4);
        assertTrue(f.delegate.collectReusableMaterials(f.player).isEmpty());
        assertEquals("foreign", f.pedestal.stack.getTag().getString("owner"));

        f = new Fixture(false);
        assertTrue(f.start());
        Machine replacement = f.holder(BlockPos.ZERO.east(), false);
        replacement.stack = tagged("pedestal", 4);
        assertTrue(f.delegate.collectReusableMaterials(f.player).isEmpty());
        assertEquals(4, replacement.stack.getCount());
        assertEquals(4, f.pedestal.stack.getCount());
    }

    @Test
    void imbuementHandsOffPedestalOwnershipAndRecoversItOnceAfterRejectedStart() {
        Fixture f = new Fixture(false);
        ArsImbuementBatchDelegate next = f.completeAndHandOff();

        // 交接后的前驱不再拥有基座物品，即使误收到了失败通知也不能取回。
        f.recover("old operation already handed off");
        assertTrue(f.delegate.failureRecoveredInputs().isEmpty());
        assertEquals(4, f.pedestal.stack.getCount());
        f.machine.stack = new ItemStack(Items.GOLD_INGOT);
        assertFalse(f.start(next));
        next.machineOperation().recover(null, "busy");
        next.machineOperation().recover(null, "repeat");

        assertEquals(List.of(3, 4), counts(next.failureRecoveredInputs()));
        assertTrue(f.pedestal.stack.isEmpty());
        assertEquals(Items.GOLD_INGOT, f.machine.stack.getItem());
        assertTrue(next.collectReusableMaterials(f.player).isEmpty());
        verifyNoInteractions(f.endpoint);
    }

    @Test
    void freshImbuementOperationReusesTheSamePedestalAndPublishesItAtTheEnd() {
        Fixture f = new Fixture(false);
        ArsImbuementBatchDelegate next = f.completeAndHandOff();
        assertTrue(f.start(next));
        f.machine.stack = new ItemStack(Items.NETHERITE_INGOT);
        next.outputSource().collectFinal(f.player).stacks();
        next.machineOperation().cleanup(f.player);

        assertTrue(f.delegate.collectReusableMaterials(f.player).isEmpty());
        List<ItemStack> returned = next.collectReusableMaterials(f.player);

        assertEquals(1, returned.size());
        assertEquals(4, returned.get(0).getCount());
        assertEquals("pedestal", returned.get(0).getTag().getString("owner"));
        assertTrue(f.pedestal.stack.isEmpty());
        assertTrue(next.collectReusableMaterials(f.player).isEmpty());
        verifyNoInteractions(f.endpoint);
    }

    private static List<Integer> counts(List<ItemStack> stacks) {
        return stacks.stream().map(ItemStack::getCount).toList();
    }

    private static ItemStack tagged(String owner, int count) {
        ItemStack stack = new ItemStack(Items.IRON_INGOT, count);
        stack.getOrCreateTag().putString("owner", owner);
        return stack;
    }

    public static final class Machine extends BlockEntity implements Container {
        public ItemStack stack = ItemStack.EMPTY;
        public boolean isCrafting;
        public int counter;
        public int craftTicks;
        private final boolean hidesWhileCrafting;
        List<BlockPos> positions = List.of(BlockPos.ZERO.east());

        Machine(BlockPos pos, boolean hidesWhileCrafting) {
            super(BlockEntityType.CHEST, pos, Blocks.CHEST.defaultBlockState());
            this.hidesWhileCrafting = hidesWhileCrafting;
        }

        public List<BlockPos> pedestalList() { return positions; }
        public Object getRecipeNow() { return stack.isEmpty() ? null : this; }
        @Override public int getContainerSize() { return 1; }
        @Override public boolean isEmpty() { return stack.isEmpty(); }
        @Override public ItemStack getItem(int slot) { return hidesWhileCrafting && isCrafting ? ItemStack.EMPTY : stack; }
        @Override public ItemStack removeItem(int slot, int amount) {
            return hidesWhileCrafting && isCrafting ? ItemStack.EMPTY : stack.split(amount);
        }
        @Override public ItemStack removeItemNoUpdate(int slot) { return removeItem(slot, 64); }
        @Override public void setItem(int slot, ItemStack value) {
            stack = value;
            if (hidesWhileCrafting && !value.isEmpty()) isCrafting = true;
        }
        @Override public boolean stillValid(Player player) { return true; }
        @Override public void clearContent() { stack = ItemStack.EMPTY; }
        @Override public void setChanged() {}
    }

    private static final class Fixture {
        final RsiTestKit.MockEnv env = RsiTestKit.mockEnv().withOverworld();
        final ServerLevel level = env.level();
        final ServerPlayer player = env.player();
        final CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        final ExtractionLedger ledger = ExtractionLedger.external();
        final AbstractBatchDelegate delegate;
        final Machine machine;
        final Machine pedestal;

        Fixture(boolean apparatus) {
            when(level.hasChunkAt(any())).thenReturn(true);
            machine = holder(BlockPos.ZERO, apparatus);
            pedestal = holder(BlockPos.ZERO.east(), false);
            ledger.setStorageEndpoint(endpoint);
            delegate = wire(apparatus ? new ArsApparatusBatchDelegate() : new ArsImbuementBatchDelegate());
        }

        private <T extends AbstractBatchDelegate> T wire(T d) {
            d.setMachineDim(Level.OVERWORLD.location());
            d.setMachineServer(env.server());
            setField(d, "player", player);
            setField(d, "dimension", Level.OVERWORLD);
            setField(d, "machinePos", BlockPos.ZERO);
            setField(d, "expectedOutput", new ItemStack(Items.NETHERITE_INGOT));
            setField(d, "pedestalLayout", ArsPedestalLayout.captureAllowEmpty(level, BlockPos.ZERO));
            return d;
        }

        Machine holder(BlockPos pos, boolean apparatus) {
            Machine h = new Machine(pos, apparatus);
            h.setLevel(level);
            when(level.getBlockEntity(pos)).thenReturn(h);
            return h;
        }

        boolean start() { return start(delegate); }
        boolean start(AbstractBatchDelegate d) {
            return d.startPreparedOperation(player, List.of(tagged("central", 3), tagged("pedestal", 4)), ledger);
        }
        void recover(String reason) { delegate.machineOperation().recover(null, reason); }

        ArsImbuementBatchDelegate completeAndHandOff() {
            assertTrue(start());
            machine.stack = new ItemStack(Items.NETHERITE_INGOT);
            delegate.outputSource().collectFinal(player).stacks();
            delegate.machineOperation().cleanup(player);
            ArsImbuementBatchDelegate next = wire(new ArsImbuementBatchDelegate());
            assertTrue(delegate.transferReusableMaterialsTo(next));
            return next;
        }
    }
}
