package com.huanghuang.rsintegration.mods.crockpot;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation.CraftPhase;
import com.huanghuang.rsintegration.crafting.batch.OperationLifecycle;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ForcedChunkTicketManager;
import com.sihenzhang.crockpot.block.entity.CrockPotBlockEntity;
import com.sihenzhang.crockpot.recipe.cooking.CrockPotCookingRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class CrockPotPreparedOperationTest extends BootstrapTest {
    private static final int INPUT_SLOTS = CrockPotRecipeHandler.INPUT_SLOT_COUNT;
    private static final int OUTPUT_SLOT = INPUT_SLOTS + 1;
    private static final BlockPos POS = new BlockPos(20, 65, -4);
    private static final ResourceLocation RECIPE = ResourceLocation.parse("crockpot:test_food_order");

    @BeforeAll
    static void initializeRuntime() throws ClassNotFoundException {
        var context = mock(FMLJavaModLoadingContext.class);
        when(context.getModEventBus()).thenReturn(mock(IEventBus.class));
        try (var loading = mockStatic(FMLJavaModLoadingContext.class)) {
            loading.when(FMLJavaModLoadingContext::get).thenReturn(context);
            Class.forName(RSIntegrationMod.class.getName());
        }
    }

    @Test
    void incompleteOrOversizedPreparedMaterialsAreRejectedBeforeTouchingTheMachine() throws Exception {
        CrockPotBatchDelegate delegate = new CrockPotBatchDelegate();
        var slots = CrockPotBatchDelegate.class.getDeclaredField("inputSlots");
        slots.setAccessible(true);
        slots.setInt(delegate, CrockPotRecipeHandler.INPUT_SLOT_COUNT);
        ServerPlayer player = mock(ServerPlayer.class);
        ExtractionLedger ledger = mock(ExtractionLedger.class);

        assertFalse(delegate.startPreparedOperation(player, List.of(), ledger));
        assertFalse(delegate.startPreparedOperation(player,
                List.of(new ItemStack(Items.COD), new ItemStack(Items.STICK, 2)), ledger));
        assertFalse(delegate.startPreparedOperation(player,
                List.of(new ItemStack(Items.COD), new ItemStack(Items.STICK, 4)), ledger));
        verifyNoInteractions(player, ledger);
    }

    @Test
    void wrongDishIsRecoveredWithoutPublishingItOrRefundingConsumedIngredients() {
        Fixture fixture = new Fixture();
        ItemStack wrongDish = new ItemStack(Items.MUSHROOM_STEW, 2);
        try (var inventory = mockStatic(CrockPotInventory.class);
             var tickets = mockStatic(ForcedChunkTicketManager.class)) {
            inventory.when(() -> CrockPotInventory.getItemHandler(fixture.pot)).thenReturn(fixture.slots);
            CrockPotBatchDelegate first = fixture.prepare();
            assertTrue(fixture.start(first));

            fixture.finish(wrongDish);
            assertEquals(CraftPhase.DONE, first.observe(fixture.level).phase());
            verifyNoInteractions(fixture.endpoint);

            var firstOperation = new OperationLifecycle(first);
            assertFalse(firstOperation.finish(fixture.player, 1, List::of, published -> {
                assertTrue(published.isEmpty());
                assertTrue(fixture.slots.getStackInSlot(OUTPUT_SLOT).isEmpty());
                verify(fixture.endpoint, times(2)).insert(eq(fixture.player),
                        argThat(stack -> ItemStack.matches(stack, wrongDish.copyWithCount(1))), eq(false));
            }, null, () -> {}));
            assertTrue(firstOperation.returnedOutputMismatch().contains(
                    "expected minecraft:cooked_cod x1, got minecraft:mushroom_stew x1"));

            CrockPotBatchDelegate next = fixture.prepare();
            assertTrue(fixture.start(next));
            fixture.finish(new ItemStack(Items.COOKED_COD));
            assertEquals(CraftPhase.DONE, next.observe(fixture.level).phase());
            var result = next.outputSource().collectFinal(fixture.player).stacks();
            assertEquals(1, result.size());
            assertTrue(ItemStack.matches(new ItemStack(Items.COOKED_COD), result.get(0)));
            next.cleanup(fixture.player);
            verifyNoMoreInteractions(fixture.endpoint);
        }
    }

    @Test
    void cancellationStillReturnsTheDishFromTheOriginalPot() {
        Fixture fixture = new Fixture();
        ItemStack wrongDish = new ItemStack(Items.MUSHROOM_STEW);
        try (var inventory = mockStatic(CrockPotInventory.class);
             var tickets = mockStatic(ForcedChunkTicketManager.class)) {
            inventory.when(() -> CrockPotInventory.getItemHandler(fixture.pot)).thenReturn(fixture.slots);
            CrockPotBatchDelegate delegate = fixture.prepare();
            assertTrue(fixture.start(delegate));
            fixture.finish(wrongDish);

            delegate.recover(null, "cancelled");

            assertTrue(delegate.physicalFailureCleanupCompleted());
            assertEquals(List.of(), delegate.failureRecoveredInputs());
            assertTrue(fixture.slots.getStackInSlot(OUTPUT_SLOT).isEmpty());
            verify(fixture.endpoint).insert(eq(fixture.player),
                    argThat(stack -> ItemStack.matches(stack, wrongDish)), eq(false));
        }
    }

    @Test
    void potCannotBeClaimedWhileCookingOrWhenBelowRecipeTier() {
        Fixture fixture = new Fixture();
        try (var inventory = mockStatic(CrockPotInventory.class)) {
            inventory.when(() -> CrockPotInventory.getItemHandler(fixture.pot)).thenReturn(fixture.slots);
            CrockPotBatchDelegate delegate = new CrockPotBatchDelegate();
            delegate.setStorageEndpoint(fixture.endpoint);
            when(fixture.pot.getPotLevel()).thenReturn(0);
            assertFalse(delegate.validateAndInit(fixture.player, RECIPE, null, POS));

            when(fixture.pot.getPotLevel()).thenReturn(1);
            assertTrue(delegate.validateAndInit(fixture.player, RECIPE, null, POS));
            when(fixture.pot.isCooking()).thenReturn(true);
            assertFalse(fixture.start(delegate));
            assertTrue(fixture.slots.getStackInSlot(0).isEmpty());
            assertFalse(delegate.validateAndInit(fixture.player, RECIPE, null, POS));
        }
    }

    private static final class Fixture {
        final ServerLevel level = mock(ServerLevel.class);
        final ServerPlayer player = mock(ServerPlayer.class);
        final CrockPotBlockEntity pot = mock(CrockPotBlockEntity.class);
        final CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        final ItemStackHandler slots = new ItemStackHandler(INPUT_SLOTS + 2);

        Fixture() {
            var server = mock(MinecraftServer.class);
            var recipes = mock(RecipeManager.class);
            var recipe = new CrockPotCookingRecipe(RECIPE, List.of(), new ItemStack(Items.COOKED_COD), 0, 1, 200, 1);
            doReturn(Optional.of(recipe)).when(recipes).byKey(RECIPE);
            when(player.level()).thenReturn(level);
            when(level.getRecipeManager()).thenReturn(recipes);
            when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
            when(level.dimension()).thenReturn(Level.OVERWORLD);
            when(level.getServer()).thenReturn(server);
            when(server.getLevel(Level.OVERWORLD)).thenReturn(level);
            when(level.getBlockEntity(POS)).thenReturn(pot);
            when(level.hasChunkAt(POS)).thenReturn(true);
            when(pot.getPotLevel()).thenReturn(1);
            when(pot.isBurning()).thenReturn(true);
            slots.setStackInSlot(INPUT_SLOTS, new ItemStack(Items.COAL, 64));
            when(endpoint.insert(eq(player), any(ItemStack.class), eq(false))).thenAnswer(call ->
                    StorageOperationResult.inserted(StorageOperationMode.PERFORM, call.getArgument(1), ItemStack.EMPTY));
        }

        CrockPotBatchDelegate prepare() {
            CrockPotBatchDelegate delegate = new CrockPotBatchDelegate();
            delegate.setStorageEndpoint(endpoint);
            assertTrue(delegate.validateAndInit(player, RECIPE, null, POS));
            return delegate;
        }

        boolean start(CrockPotBatchDelegate delegate) {
            return delegate.startPreparedOperation(player, List.of(new ItemStack(Items.COD, INPUT_SLOTS)),
                    mock(ExtractionLedger.class));
        }

        void finish(ItemStack cooked) {
            for (int slot = 0; slot < INPUT_SLOTS; slot++) slots.setStackInSlot(slot, ItemStack.EMPTY);
            slots.setStackInSlot(OUTPUT_SLOT, cooked.copy());
        }
    }
}
