package com.huanghuang.rsintegration.mods.aether;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation.CraftPhase;
import com.huanghuang.rsintegration.crafting.batch.OperationLifecycle;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext.ReservedMaterial;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.mixin.minecraft.accessor.AbstractFurnaceAccessor;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.huanghuang.rsintegration.util.ForcedChunkTicketManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CookingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.wrapper.InvWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.setField;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 使用真实炉库存和计时访问器验证天境炉的收货协议，不启动天境注册表或服务器。 */
class AetherOutputReceptionTest extends BootstrapTest {
    private static final BlockPos POS = new BlockPos(4, 64, 8);
    private AetherFurnaceBatchDelegate delegate;
    private TestFreezer furnace;
    private ServerLevel level;
    private ServerPlayer player;
    private CraftStorageEndpoint endpoint;
    private MockedStatic<ForcedChunkTicketManager> tickets;
    private OperationLifecycle operation;

    @BeforeAll
    static void configure() {
        RsiTestKit.initModConfigs();
    }

    @BeforeEach
    void createFurnace() {
        tickets = mockStatic(ForcedChunkTicketManager.class);
        delegate = new AetherFurnaceBatchDelegate();
        furnace = new TestFreezer();
        var env = RsiTestKit.mockEnv().withBlockEntity(POS, furnace);
        level = env.level();
        player = env.player();
        when(level.getBlockState(POS)).thenReturn(Blocks.FURNACE.defaultBlockState());
        when(level.getRecipeManager()).thenReturn(new RecipeManager());
        furnace.setLevel(level);
        furnace.setItem(1, new ItemStack(Items.COAL, 8));
        setField(delegate, "myLevel", level);
        setField(delegate, "myPos", POS);
        setField(delegate, "recipe", recipe());
        endpoint = mock(CraftStorageEndpoint.class);
        when(endpoint.extractExact(eq(player), any(ItemStack.class), anyLong(), eq(false)))
                .thenAnswer(call -> StorageOperationResult.extracted(
                        StorageOperationMode.PERFORM, call.getArgument(2, Long.class), List.of()));
        delegate.setStorageEndpoint(endpoint);
    }

    @AfterEach
    void closeTickets() {
        if (tickets != null) tickets.close();
    }

    @Test
    void collectedOutputWaitsForInputAndTimerAndDistinctIdleTicks() {
        try (var session = openSession()) {
            assertTrue(delegate.acceptsFixedOutput());
            assertTrue(start(3));
            assertEquals(3, session.current().remaining("aether:furnace:output"));
            furnace.setItem(2, ingot(3));
            assertEquals(CraftPhase.WORKING, delegate.observeMachineCraft(level, furnace).phase());
            assertEquals(3, furnace.getItem(2).getCount());
            assertEquals(CraftPhase.WORKING, observe(1));
            assertEquals(3, session.current().received("aether:furnace:output"));
            assertTrue(furnace.getItem(2).isEmpty());
            furnace.setItem(0, ItemStack.EMPTY);
            furnace.progress = 20;
            assertEquals(CraftPhase.WORKING, observe(2));
            furnace.progress = 0;
            assertEquals(CraftPhase.WORKING, observe(3));
            assertEquals(CraftPhase.WORKING, observe(3));
            assertEquals(CraftPhase.DONE, observe(4));
            assertTrue(delegate.outputSource().collectFinal(player).ports().isEmpty());
            assertEquals(3, session.drainStacks().get(0).getCount());
            assertTrue(session.drainStacks().isEmpty());
        }
    }

    @Test
    void oldSlotContentsAreReturnedWithoutCountingAsNewFurnaceOutput() {
        try (var session = openSession()) {
            furnace.setItem(2, ingot(2));
            stubAcceptingInsert();

            assertTrue(start(2));

            assertTrue(furnace.getItem(2).isEmpty());
            assertEquals(2, session.current().remaining("aether:furnace:output"));
            assertTrue(session.drainStacks().isEmpty());
            verify(endpoint).insert(eq(player), argThat(s -> ItemStack.matches(s, ingot(2))), eq(false));
        }
    }

    @Test
    void partialCollectionAndIncrementalPublicationCannotReturnTheSameResourceTwice() {
        try (var session = openSession()) {
            assertTrue(start(3));
            furnace.setItem(2, ingot(1));
            assertEquals(CraftPhase.WORKING, observe(1));
            assertEquals(1, session.drainStacks().get(0).getCount());
            furnace.setItem(2, ingot(2));
            assertEquals(CraftPhase.WORKING, observe(2));
            assertTrue(furnace.getItem(2).isEmpty());
            assertEquals(2, session.drainStacks().get(0).getCount());
            furnace.setItem(0, ItemStack.EMPTY);
            assertEquals(CraftPhase.WORKING, observe(3));
            assertEquals(CraftPhase.DONE, observe(4));
            assertTrue(delegate.outputSource().collectFinal(player).stacks().isEmpty());
            assertTrue(session.drainStacks().isEmpty());
        }
    }

    @Test
    void emptyInputWithoutReceivedOutputDoesNotFinish() {
        try (var session = openSession()) {
            assertTrue(start(2));
            furnace.setItem(0, ItemStack.EMPTY);
            assertEquals(CraftPhase.WORKING, observe(1));
            assertEquals(CraftPhase.WORKING, observe(2));
            furnace.setItem(2, ingot(2));
            assertEquals(CraftPhase.DONE, observe(3));
            assertEquals(2, session.drainStacks().get(0).getCount());
        }
    }

    @Test
    void idleFurnaceHandsOffPartialOutputBeforeQuantityIsJudged() {
        try (var session = openSession()) {
            assertTrue(start(2));
            furnace.setItem(0, ItemStack.EMPTY);
            furnace.setItem(2, ingot(1));
            assertEquals(CraftPhase.WORKING, observe(1));
            assertEquals(CraftPhase.DONE, observe(2));

            var published = new ArrayList<ItemStack>();
            assertFalse(operation.finish(player, 2, List::of, published::addAll, null, () -> {}));
            assertTrue(furnace.getItem(2).isEmpty());
            assertEquals(1, published.size());
            assertTrue(ItemStack.matches(ingot(1), published.get(0)));
        }
    }

    @Test
    void actualOutputBeyondTheDeclarationIsStillHeld() {
        try (var session = openSession()) {
            assertTrue(start(2));
            furnace.setItem(0, ItemStack.EMPTY);
            furnace.setItem(2, ingot(4));
            assertEquals(CraftPhase.WORKING, observe(1));
            assertEquals(CraftPhase.DONE, observe(2));
            assertEquals(4, session.drainStacks().get(0).getCount());
        }
    }

    @Test
    void failedStartClosesReceptionButKeepsSynchronousDelivery() {
        furnace.setItem(1, new ItemStack(Items.COAL));
        try (var session = openSession()) {
            furnace.onInputInserted = () -> {
                assertFalse(session.current().complete());
                // 模拟受控收取在投料回调中已经移交实物，后续启动失败仍须保留。
                assertEquals(1, session.current().collect(TaskOutputReception.resource(ingot(1)), 1));
            };
            assertFalse(start(11));
            assertTrue(session.closed());
            assertTrue(furnace.getItem(0).isEmpty());
            assertEquals(11, delegate.failureRecoveredInputs().get(0).getCount());
            assertEquals(1, session.drainStacks().get(0).getCount());
        }
    }

    @Test
    void cancellationKeepsReceivedOutputAndRecoversOnlyRemainingInput() {
        try (var session = openSession()) {
            assertTrue(start(3));
            furnace.setItem(0, new ItemStack(Items.IRON_ORE, 2));
            furnace.setItem(2, ingot(1));
            assertEquals(CraftPhase.WORKING, observe(1));
            operation.recover(player, "cancelled");
            assertTrue(session.closed());
            assertTrue(furnace.getItem(0).isEmpty());
            assertEquals(2, delegate.failureRecoveredInputs().get(0).getCount());
            assertEquals(1, session.drainStacks().get(0).getCount());
            assertTrue(session.drainStacks().isEmpty());
        }
    }

    @Test
    void dynamicAssemblyAndIncubatorDoNotOptIn() {
        assertTrue(AetherFurnaceBatchDelegate.inheritsFixedCookingOutput(recipe()));
        SmeltingRecipe dynamic = new SmeltingRecipe(new ResourceLocation("test", "dynamic"), "",
                CookingBookCategory.MISC, Ingredient.of(Items.IRON_ORE), ingot(1), 0, 200) {
            @Override public ItemStack assemble(Container inventory, RegistryAccess access) {
                return inventory.getItem(0).copy();
            }
        };
        assertFalse(AetherFurnaceBatchDelegate.inheritsFixedCookingOutput(dynamic));
        setField(delegate, "recipe", dynamic);
        assertFalse(delegate.acceptsFixedOutput());
        setField(delegate, "recipe", recipe());
        setField(delegate, "isIncubator", true);
        assertFalse(delegate.acceptsFixedOutput());
    }

    @Test
    void dynamicResultAndMissingTimerDoNotOptIn() {
        SmeltingRecipe dynamic = new SmeltingRecipe(new ResourceLocation("test", "dynamic_result"), "",
                CookingBookCategory.MISC, Ingredient.of(Items.IRON_ORE), ingot(1), 0, 200) {
            @Override public ItemStack getResultItem(RegistryAccess access) {
                return new ItemStack(Items.GOLD_INGOT);
            }
        };
        assertFalse(AetherFurnaceBatchDelegate.inheritsFixedCookingOutput(dynamic));
        when(level.getBlockEntity(POS)).thenReturn(new FurnaceBlockEntity(POS, Blocks.FURNACE.defaultBlockState()));
        assertFalse(delegate.acceptsFixedOutput());
    }

    @Test
    void sameItemConversionAndContainerRemaindersDoNotOptIn() {
        setField(delegate, "recipe", smelting("same_item", Items.IRON_INGOT, Items.IRON_INGOT));
        assertFalse(delegate.acceptsFixedOutput());
        setField(delegate, "recipe", smelting("container", Items.LAVA_BUCKET, Items.IRON_INGOT));
        assertFalse(delegate.acceptsFixedOutput());
    }

    @Test
    void outputsMarkedToCopyInputNbtAreNotTreatedAsFixedIdentity() {
        ItemStack output = mock(ItemStack.class);
        when(output.is(any(TagKey.class))).thenReturn(true);
        assertFalse(AetherFurnaceBatchDelegate.fixedFurnaceResources(recipe(), output));
    }

    @Test
    void partialInsertionIsRemovedAndItsRemainderIsIncludedInRecovery() {
        try (var session = openSession()) {
            furnace.partialInput = true;
            assertFalse(start(3));
            assertTrue(session.closed());
            assertTrue(furnace.getItem(0).isEmpty());
            assertEquals(3, delegate.failureRecoveredInputs().stream().mapToInt(ItemStack::getCount).sum());
        }
    }

    @Test
    void disabledInputBufferDoesNotDisableSingleOperationReception() {
        boolean old = RSIntegrationConfig.ENABLE_AETHER_FURNACE_INPUT_BUFFER.get();
        try {
            RSIntegrationConfig.ENABLE_AETHER_FURNACE_INPUT_BUFFER.set(false);
            assertFalse(delegate.supportsInputBuffer());
            assertTrue(delegate.acceptsFixedOutput());
            assertEquals(1, delegate.outputContract().ports().size());
        } finally {
            RSIntegrationConfig.ENABLE_AETHER_FURNACE_INPUT_BUFFER.set(old);
        }
    }

    @Test
    void wrongNbtIsReturnedBeforeSettlementAndDoesNotCountEvenIfExpectedOutputAlsoArrives() {
        try (var session = openSession()) {
            assertTrue(start(1));
            stubAcceptingInsert();
            ItemStack tagged = ingot(1);
            tagged.getOrCreateTag().putString("owner", "other");
            furnace.setItem(2, tagged.copy());

            assertEquals(CraftPhase.WORKING, observe(1));
            assertTrue(furnace.getItem(2).isEmpty());
            assertTrue(session.drainStacks().isEmpty());
            verify(endpoint).insert(eq(player), argThat(s -> ItemStack.matches(s, tagged)), eq(false));

            furnace.setItem(0, ItemStack.EMPTY);
            furnace.setItem(2, ingot(1));
            assertEquals(CraftPhase.WORKING, observe(2));
            assertEquals(CraftPhase.DONE, observe(3));
            var published = new ArrayList<ItemStack>();
            assertFalse(operation.finish(player, 1, List::of, published::addAll, null, () -> {}));
            assertNotNull(operation.returnedOutputMismatch());
            assertEquals(1, published.size());
            assertTrue(ItemStack.matches(ingot(1), published.get(0)));
        }
    }

    @Test
    void replacedFurnaceIsNotCapturedEvenWhenItsOutputMatchesTheRecipe() {
        try (var session = openSession()) {
            assertTrue(start(1));
            var replacement = new TestFreezer();
            replacement.setItem(2, ingot(1));
            when(level.getBlockEntity(POS)).thenReturn(replacement);

            assertEquals(CraftPhase.FAILED, operation.poll(level).phase());
            operation.recover(player, "replaced furnace");

            assertTrue(session.drainStacks().isEmpty());
            assertEquals(1, replacement.getItem(2).getCount());
        }
    }

    @Test
    void legacyPreparedEntryStillReturnsTheSlotStack() {
        delegate.prepareGraphBatch(2);
        assertTrue(delegate.startPreparedOperation(player,
                List.of(new ItemStack(Items.IRON_ORE, 2)), mock(ExtractionLedger.class)));
        furnace.setItem(0, ItemStack.EMPTY);
        furnace.setItem(2, ingot(2));
        assertEquals(2, delegate.outputSource().collectFinal(player).stacks().get(0).getCount());
    }

    private static ItemStack ingot(int count) { return new ItemStack(Items.IRON_INGOT, count); }

    private static SmeltingRecipe smelting(String path, Item in, Item out) {
        return new SmeltingRecipe(new ResourceLocation("test", path), "",
                CookingBookCategory.MISC, Ingredient.of(in), new ItemStack(out), 0, 200);
    }

    private static Recipe<?> recipe() { return smelting("aether_output", Items.IRON_ORE, Items.IRON_INGOT); }

    private TaskOutputReception.Session openSession() {
        var session = TaskOutputReception.open();
        operation = new OperationLifecycle(delegate, session);
        return session;
    }

    private void stubAcceptingInsert() {
        when(endpoint.insert(eq(player), any(ItemStack.class), eq(false)))
                .thenAnswer(call -> StorageOperationResult.inserted(
                        StorageOperationMode.PERFORM, call.getArgument(1), ItemStack.EMPTY));
    }

    private boolean start(int operations) {
        delegate.prepareGraphBatch(operations);
        return operation.start(OperationStartContext.chainReserved(player,
                mock(ExtractionLedger.class), delegate.materialPlan(),
                List.of(new ReservedMaterial("slot:0", new ItemStack(Items.IRON_ORE, operations))), null));
    }

    private CraftPhase observe(long tick) {
        when(level.getGameTime()).thenReturn(tick);
        delegate.outputSource().transferAvailable(level);
        return delegate.observeMachineCraft(level, furnace).phase();
    }

    private static final class TestFreezer extends FurnaceBlockEntity implements AbstractFurnaceAccessor {
        private int progress;
        private Runnable onInputInserted;
        private boolean partialInput;
        private final LazyOptional<InvWrapper> inventory = LazyOptional.of(() -> new InvWrapper(this) {
            @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
                if (partialInput && !simulate && slot == 0 && stack.getCount() > 1) {
                    ItemStack rejected = super.insertItem(slot, stack.copyWithCount(1), false);
                    return stack.copyWithCount(stack.getCount() - 1 + rejected.getCount());
                }
                return super.insertItem(slot, stack, simulate);
            }
        });

        private TestFreezer() { super(POS, Blocks.FURNACE.defaultBlockState()); }

        @Override public <T> LazyOptional<T> getCapability(Capability<T> capability, Direction side) {
            return capability == ForgeCapabilities.ITEM_HANDLER ? inventory.cast() : super.getCapability(capability, side);
        }
        @Override public void setItem(int slot, ItemStack stack) {
            super.setItem(slot, stack);
            if (slot == 0 && !stack.isEmpty() && onInputInserted != null) onInputInserted.run();
        }
        @Override public int rsi$getCookingProgress() { return progress; }
        @Override public int rsi$getCookingTotalTime() { return 200; }
        @Override public int rsi$callGetBurnDuration(ItemStack stack) { return stack.is(Items.COAL) ? 400 : 0; }
    }
}
