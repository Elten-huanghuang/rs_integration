package com.huanghuang.rsintegration.mods.goety;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.MaterialAccountView;
import com.huanghuang.rsintegration.crafting.batch.*;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationResult;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationState;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView.State;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.core.*;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.*;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.lang.reflect.Method;
import java.util.*;

import static com.huanghuang.rsintegration.mods.goety.GoetyBatchDelegate.*;
import static com.huanghuang.rsintegration.testutil.RsiTestKit.setField;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class GoetyBatchDelegateTest extends BootstrapTest {
    private static final ResourceLocation PERSONAL_COURT = new ResourceLocation("goeticlegacy", "personal_court");

    @BeforeAll static void initializeModRuntime() { RsiTestKit.initModConfigs(); }

    @Test void structureCheckUsesPlayerAndBoundWorldAndRespectsRejections() {
        ServerPlayer player = mock(ServerPlayer.class);
        ServerLevel level = mock(ServerLevel.class), overworld = mock(ServerLevel.class);
        BlockEntity altar = mock(BlockEntity.class);
        when(level.dimension()).thenReturn(ResourceKey.create(Registries.DIMENSION, PERSONAL_COURT));
        when(overworld.dimension()).thenReturn(Level.OVERWORLD);
        when(player.serverLevel()).thenReturn(overworld);
        when(altar.getBlockPos()).thenReturn(BlockPos.ZERO);

        assertTrue(checkNativeStructure(PlayerAwareStructure.class, BlockEntity.class, "end", player, altar, level));
        assertTrue(checkNativeStructure(PlayerAwareStructure.class, BlockEntity.class, "expert_nether", player, altar, level));
        assertFalse(checkNativeStructure(PlayerAwareStructure.class, BlockEntity.class, "end", player, altar, player.serverLevel()));
        when(altar.getBlockPos()).thenReturn(new BlockPos(1, 0, 0));
        assertFalse(checkNativeStructure(PlayerAwareStructure.class, BlockEntity.class, "end", player, altar, level));
    }

    @Test void olderGoetyCanStillCheckStructuresWithoutPlayerOverload() {
        BlockEntity altar = mock(BlockEntity.class);
        when(altar.getBlockPos()).thenReturn(BlockPos.ZERO);
        assertTrue(checkNativeStructure(LegacyStructure.class, BlockEntity.class, "end",
                mock(ServerPlayer.class), altar, mock(ServerLevel.class)));
    }

    @Test void offlineCancellationRecoversOnlyRemainingOwnedInputsAndStopsRitualOnce() {
        ServerLevel level = mock(ServerLevel.class);
        RitualHolder altar = holder(level, BlockPos.ZERO), remaining = holder(level, BlockPos.ZERO.east()),
                consumed = holder(level, BlockPos.ZERO.west()), replaced = holder(level, BlockPos.ZERO.north());
        ItemStack material = tagged(3);
        remaining.inventory.setStackInSlot(0, material.copyWithCount(2));
        replaced.inventory.setStackInSlot(0, new ItemStack(Items.GOLD_INGOT));
        altar.inventory.setStackInSlot(0, new ItemStack(Items.PAPER));
        Object recipe = new Object();
        altar.currentRitualRecipe = recipe;
        altar.currentRitualRecipeId = new ResourceLocation("test", "ritual");

        GoetyBatchDelegate d = altarDelegate(level, altar, recipe, true, new ArrayList<>(List.of(
                new PlacedPedestal(remaining, material.copy()), new PlacedPedestal(consumed, material.copy()),
                new PlacedPedestal(replaced, material.copy()))));
        d.machineOperation().recover(null, "offline");
        d.machineOperation().recover(null, "repeat");

        List<ItemStack> recovered = d.failureRecoveredInputs();
        assertEquals(2, recovered.size());
        assertTrue(ItemStack.isSameItemSameTags(material, recovered.get(0)));
        assertEquals(2, recovered.get(0).getCount());
        assertEquals(Items.PAPER, recovered.get(1).getItem());
        assertTrue(remaining.inventory.getStackInSlot(0).isEmpty());
        assertEquals(Items.GOLD_INGOT, replaced.inventory.getStackInSlot(0).getItem());
        assertTrue(altar.inventory.getStackInSlot(0).isEmpty());
        assertEquals(1, altar.stops);
        assertNull(altar.currentRitualRecipeId);
        assertTrue(d.physicalFailureCleanupCompleted());
    }

    @Test void cancellationDoesNotTouchReplacedBlockEntityOrAnotherRitual() {
        ServerLevel level = mock(ServerLevel.class);
        RitualHolder altar = holder(level, BlockPos.ZERO), stale = holder(level, BlockPos.ZERO.east());
        stale.inventory.setStackInSlot(0, tagged(1));
        when(level.getBlockEntity(stale.getBlockPos())).thenReturn(mock(BlockEntity.class));
        altar.inventory.setStackInSlot(0, new ItemStack(Items.PAPER));
        altar.currentRitualRecipe = new Object();
        GoetyBatchDelegate d = altarDelegate(level, altar, new Object(), false, List.of(new PlacedPedestal(stale, tagged(1))));

        d.machineOperation().recover(null, "offline");
        assertTrue(d.failureRecoveredInputs().isEmpty());
        assertEquals(1, stale.inventory.getStackInSlot(0).getCount());
        assertEquals(1, altar.inventory.getStackInSlot(0).getCount());
        assertEquals(0, altar.stops);
    }

    @ParameterizedTest(name = "火盆={0}, 已移除的方块实体仍可读取={1}")
    @CsvSource({"false, false", "false, true", "true, false", "true, true"})
    void rejectedSharedStartRecoversUnplacedInputsExactlyOnce(boolean isBrazier, boolean removed) {
        var env = RsiTestKit.mockEnv();
        var level = env.level();
        var player = env.player();
        var machine = isBrazier ? new BrazierHolder(BlockPos.ZERO) : holder(level, BlockPos.ZERO);
        machine.setLevel(level);
        var d = offlineDelegate(level, machine);
        d.setStorageEndpoint(mock(CraftStorageEndpoint.class));
        setField(d, "isBrazier", isBrazier);
        setField(d, isBrazier ? "brazier" : "altar", machine);
        when(level.isLoaded(BlockPos.ZERO)).thenReturn(true);
        if (removed) machine.setRemoved();
        when(level.getBlockEntity(BlockPos.ZERO)).thenReturn(removed ? machine : null);

        ItemStack input = tagged(2);
        Ingredient ingredient = Ingredient.of(input);
        var account = mock(MaterialAccountView.class);
        when(account.belongsTo(player)).thenReturn(true);
        when(account.usable()).thenReturn(true);
        when(account.heldMaterials()).thenReturn(Map.of(StackKey.of(input, true), 2L));
        when(account.take(any(), eq(2))).thenReturn(
                StorageOperationResult.extracted(StorageOperationMode.PERFORM, 2, List.of(input.copy())));
        try (var ledger = new ExtractionLedger(account)) {
            ItemStack reserved = ledger.reserveAssigned(ingredient, 2, player, null);
            assertEquals(2, reserved.getCount());
            assertTrue(ledger.commitToEndpoint(null, player));

            var slot = MaterialPlan.graphSlot(1, new IngredientSpec(ingredient, 2));
            var start = OperationStartContext.chainReserved(player, ledger, new MaterialPlan(List.of(slot)),
                    List.of(new OperationStartContext.ReservedMaterial(slot.id(), reserved)), null);
            var operation = d.machineOperation();
            try (var errors = CraftChatNotifier.captureErrors(player)) {
                assertFalse(operation.start(start));
                assertEquals("rsi.error.machine_missing",
                        assertInstanceOf(TranslatableContents.class, errors.firstError().getContents()).getKey());
            }

            operation.recover(player, "machine missing");
            assertTrue(d.physicalFailureCleanupCompleted());
            var recovered = d.failureRecoveredInputs();
            assertEquals(1, recovered.size());
            assertTrue(ItemStack.matches(input, recovered.get(0)));
            verify(account, never()).add(any());
            ledger.retainCommittedRefunds(recovered);
            ledger.refundCommittedToEndpoint(null, player);

            operation.recover(player, "repeat");
            assertEquals(1, d.failureRecoveredInputs().size());
            assertTrue(ItemStack.matches(input, d.failureRecoveredInputs().get(0)));
            ledger.refundCommittedToEndpoint(null, player);
            var refund = ArgumentCaptor.forClass(ItemStack.class);
            verify(account, times(1)).add(refund.capture());
            assertTrue(ItemStack.matches(input, refund.getValue()));
        }
    }

    @Test void reservedActivationIsNotRecoverableBeforeCommit() {
        ServerLevel level = mock(ServerLevel.class);
        RitualHolder altar = holder(level, BlockPos.ZERO);
        GoetyBatchDelegate d = offlineDelegate(level, altar);
        ServerPlayer player = mock(ServerPlayer.class);
        ExtractionLedger ledger = ExtractionLedger.external();
        setField(d, "player", player);
        setField(d, "altar", altar);
        setField(d, "ledger", ledger);
        Ingredient ingredient = Ingredient.of(Items.PAPER);
        try (MockedStatic<MaterialAccess> crafting = mockStatic(MaterialAccess.class)) {
            crafting.when(() -> MaterialAccess.ensureMaterialAvailable(
                    eq(player), any(), eq(BlockPos.ZERO), eq(ingredient), eq(1), eq(ledger)))
                    .thenReturn(new ItemStack(Items.PAPER));
            assertEquals(Items.PAPER, RsiTestKit.<ItemStack>call(d, "extractActivation", ingredient).getItem());
        }
        d.machineOperation().recover(null, "not committed");
        assertTrue(d.failureRecoveredInputs().isEmpty());
    }

    @Test void brazierCancellationAuditsSurvivorsWithoutRefundingConsumedOrForeignItems() {
        ServerLevel level = mock(ServerLevel.class);
        BrazierHolder brazier = new BrazierHolder(BlockPos.ZERO);
        brazier.setLevel(level);
        when(level.getBlockEntity(BlockPos.ZERO)).thenReturn(brazier);
        brazier.items.set(0, tagged(2));
        brazier.items.set(2, new ItemStack(Items.GOLD_INGOT));
        brazier.recipe = new Object();
        brazier.recipeId = new ResourceLocation("test", "brazier");
        brazier.currentTime = 100;
        GoetyBatchDelegate d = offlineDelegate(level, brazier);
        setField(d, "isBrazier", true);
        setField(d, "brazier", brazier);
        setField(d, "brazierRecipeObj", brazier.recipe);
        d.rememberBrazierPlacement(List.of(tagged(3), tagged(1), tagged(1)));

        d.machineOperation().recover(null, "offline");
        assertEquals(1, d.failureRecoveredInputs().size());
        assertEquals(2, d.failureRecoveredInputs().get(0).getCount());
        assertTrue(brazier.items.get(0).isEmpty());
        assertEquals(Items.GOLD_INGOT, brazier.items.get(2).getItem());
        assertNull(brazier.recipe);
        assertNull(brazier.recipeId);
        assertEquals(0, brazier.currentTime);
    }

    @Test void matchesRuntimeNbtOutputByItemType() {
        ItemStack expected = new ItemStack(Items.IRON_LEGGINGS), enchanted = expected.copy();
        CompoundTag tag = new CompoundTag();
        tag.putString("runtime_enchantment", "present");
        enchanted.setTag(tag);
        assertTrue(IBatchDelegate.matchesProducedItem(enchanted, expected));
        assertFalse(IBatchDelegate.matchesProducedItem(new ItemStack(Items.IRON_CHESTPLATE), expected));
    }

    @Test void claimsAltarOutputExactlyOnceForDeferredSettlement() {
        ItemStack expected = new ItemStack(Items.NETHERITE_INGOT);
        ItemStackHandler altar = singleSlot(expected.copy());
        assertEquals(1, claimMatchingOutput(altar, 0, expected).getCount());
        assertTrue(altar.getStackInSlot(0).isEmpty());
        assertTrue(claimMatchingOutput(altar, 0, expected).isEmpty());
    }

    @Test void missingBrazierOutputDoesNotConsumeExistingPlayerItem() {
        var env = RsiTestKit.mockEnv();
        ItemStack expected = new ItemStack(Items.INK_SAC, 2);
        env.inventory().items.set(0, expected.copyWithCount(5));
        when(env.level().getEntitiesOfClass(eq(ItemEntity.class), any(AABB.class), any())).thenReturn(List.of());
        GoetyBatchDelegate d = new GoetyBatchDelegate();
        setField(d, "player", env.player());
        setField(d, "isBrazier", true);
        setField(d, "myPos", BlockPos.ZERO);
        setField(d, "brazierRecipeObj", new ShapelessRecipe(
                new ResourceLocation("test", "brazier_output"), "", CraftingBookCategory.MISC, expected, NonNullList.create()));
        setField(d, "brazier", new BrazierHolder(BlockPos.ZERO));

        assertTrue(d.outputSource().collectFinal(env.player()).stacks().isEmpty());
        assertEquals(5, env.inventory().items.get(0).getCount());
    }

    @Test void doesNotClaimPartialOrWrongAltarOutput() {
        ItemStackHandler altar = singleSlot(new ItemStack(Items.IRON_INGOT));
        assertTrue(claimMatchingOutput(altar, 0, new ItemStack(Items.IRON_INGOT, 2)).isEmpty());
        assertEquals(1, altar.getStackInSlot(0).getCount());
        assertTrue(claimMatchingOutput(altar, 0, new ItemStack(Items.GOLD_INGOT)).isEmpty());
        assertEquals(1, altar.getStackInSlot(0).getCount());
    }

    @Test void recognizesOnlyTaggedActivationScrollAsSubstituteResult() {
        ItemStack activation = new ItemStack(Items.PAPER), result = subScroll(activation);
        result.getOrCreateTag().putInt("GoeticLegacySubRerolls", 0);
        assertTrue(matchesGoeticLegacySubstituteResult(result, activation));
        assertFalse(matchesGoeticLegacySubstituteResult(activation, activation));
        assertFalse(matchesGoeticLegacySubstituteResult(new ItemStack(Items.BOOK), activation));
        ItemStack pending = new ItemStack(Items.BOOK);
        pending.getOrCreateTag().putBoolean("GoeticLegacySubPending", true);
        assertFalse(matchesGoeticLegacySubstituteResult(pending, activation));
    }

    @Test void claimsTaggedSubstituteOutputExactlyOnce() {
        ItemStack activation = new ItemStack(Items.PAPER);
        ItemStackHandler altar = singleSlot(subScroll(activation));
        assertTrue(matchesGoeticLegacySubstituteResult(claimGoeticLegacySubstituteOutput(altar, 0, activation), activation));
        assertTrue(altar.getStackInSlot(0).isEmpty());
        assertTrue(claimGoeticLegacySubstituteOutput(altar, 0, activation).isEmpty());
    }

    @Test void pedestalInsertionMustBeCompleteAndObservable() {
        ItemStackHandler pedestal = new ItemStackHandler(1);
        assertTrue(insertPedestalStack(pedestal, new ItemStack(Items.IRON_INGOT, 4)));
        assertEquals(4, pedestal.getStackInSlot(0).getCount());
        assertFalse(insertPedestalStack(pedestal, new ItemStack(Items.GOLD_INGOT)));
        assertEquals(Items.IRON_INGOT, pedestal.getStackInSlot(0).getItem());
        assertTrue(insertPedestalStack(pedestal, ItemStack.EMPTY));
        assertTrue(pedestal.getStackInSlot(0).isEmpty());
    }

    @Test void researchLookupAcceptsApiParameterSuperclass() throws Exception {
        Object player = new Object();
        AddonResearch research = new AddonResearch();
        Method m = findCompatibleStaticMethod(ResearchApi.class, "hasResearch", player, research);
        assertTrue(m != null && Boolean.TRUE.equals(m.invoke(null, player, research)));
    }

    @Test void researchLookupNeverSelectsInstanceMethod() {
        assertNull(findCompatibleStaticMethod(ResearchApi.class, "instanceOnly", new Object(), new Research()));
    }

    @Test void sacrificeDisplayAcceptsGoetyStringAndComponents() {
        assertEquals("Zombie", displayComponent("Zombie").getString());
        assertEquals("Skeleton", displayComponent(Component.literal("Skeleton")).getString());
        assertEquals("?", displayComponent(null).getString());
    }

    @Test void verifiedAltarWinsOverOtherCandidates() {
        assertEquals(PlanStructureOutcome.VERIFIED, summarizePlanStructureProbes(
                List.of(PlanStructureProbe.STRUCTURE_MISMATCH, PlanStructureProbe.VERIFIED, PlanStructureProbe.UNLOADED)));
    }

    @Test void unloadedAltarDefersPreviewInsteadOfBlocking() {
        assertEquals(PlanStructureOutcome.DEFERRED_UNLOADED, summarizePlanStructureProbes(
                List.of(PlanStructureProbe.STRUCTURE_MISMATCH, PlanStructureProbe.UNLOADED)));
    }

    @Test void explicitStructureMismatchStillBlocks() {
        assertEquals(PlanStructureOutcome.STRUCTURE_MISMATCH, summarizePlanStructureProbes(
                List.of(PlanStructureProbe.INVALID_BINDING, PlanStructureProbe.STRUCTURE_MISMATCH)));
    }

    @Test void emptyCandidateListReportsNoBinding() {
        assertEquals(PlanStructureOutcome.NO_BINDING, summarizePlanStructureProbes(List.of()));
    }

    @Test void machineSpecificPrerequisiteFailureRemainsRetryable() {
        assertEquals(PreparationState.RETRY, prerequisiteFailureState(false));
        assertEquals(PreparationState.FATAL, prerequisiteFailureState(true));
    }

    @Test void soulProbeCombinesTaskReservationWithAltarEnergy() {
        int available = combinedSoulAvailability(50, 0, 50);
        assertEquals(100, available);
        assertEquals(PreparationState.READY, soulPreparationResult(100, available).state());
    }

    @Test void soulProbeCombinesUnreservedStorageWithAltarEnergy() {
        assertEquals(100, combinedSoulAvailability(50, 50, 0));
    }

    @Test void removedSoulTotemProducesRetryableSpecificFailure() {
        PreparationResult result = soulPreparationResult(100, 0);
        assertEquals(PreparationState.RETRY, result.state());
        assertTrue(result.detail().contains("required=100"));
        assertEquals("rsi.goety.error.insufficient_souls", ((TranslatableContents) result.userMessage().getContents()).getKey());
    }

    @Test void readyAltarWinsWhenAnotherAltarHasNoTotem() {
        MachineCandidateView missing = missingTotem(), ready = candidate(State.READY, Component.translatable("rsi.machine_candidate.ready"));
        assertEquals(ready, firstReadyMachine(List.of(missing, ready)));
        assertTrue(hasReadyMachine(List.of(missing, ready)));
    }

    @Test void allAltarsWithoutSoulTotemsHaveNoReadyCandidate() {
        List<MachineCandidateView> candidates = List.of(missingTotem(), missingTotem());
        assertNull(firstReadyMachine(candidates));
        assertFalse(hasReadyMachine(candidates));
    }

    @Test void temporaryCandidatesRemainRetryableWhenNoAltarIsReady() {
        assertTrue(hasTemporaryMachine(List.of(missingTotem())));
    }

    private static RitualHolder holder(ServerLevel level, BlockPos pos) {
        RitualHolder h = new RitualHolder(pos);
        h.setLevel(level);
        when(level.hasChunkAt(pos)).thenReturn(true);
        when(level.getBlockEntity(pos)).thenReturn(h);
        return h;
    }

    private static GoetyBatchDelegate offlineDelegate(ServerLevel level, BlockEntity machine) {
        MinecraftServer server = mock(MinecraftServer.class);
        when(server.getLevel(Level.OVERWORLD)).thenReturn(level);
        when(level.hasChunkAt(machine.getBlockPos())).thenReturn(true);
        GoetyBatchDelegate d = new GoetyBatchDelegate();
        d.setMachineDim(Level.OVERWORLD.location());
        d.setMachineServer(server);
        setField(d, "myPos", machine.getBlockPos());
        setField(d, "usingSharedLedger", true);
        return d;
    }

    private static GoetyBatchDelegate altarDelegate(ServerLevel level, RitualHolder altar, Object recipe,
            boolean activationPlaced, List<PlacedPedestal> pedestals) {
        GoetyBatchDelegate d = offlineDelegate(level, altar);
        setField(d, "altar", altar);
        setField(d, "ritualRecipe", recipe);
        setField(d, "altarStartAttempted", true);
        if (activationPlaced) setField(d, "activationPlacedInAltar", true);
        setField(d, "ritualActivationTemplate", new ItemStack(Items.PAPER));
        setField(d, "filledPedestals", pedestals);
        return d;
    }

    private static ItemStack tagged(int count) {
        ItemStack s = new ItemStack(Items.IRON_INGOT, count);
        s.getOrCreateTag().putString("owner", "ritual");
        return s;
    }

    private static ItemStack subScroll(ItemStack activation) {
        ItemStack r = activation.copy();
        r.getOrCreateTag().putString("GoeticLegacySub", "example:research");
        return r;
    }

    private static ItemStackHandler singleSlot(ItemStack stack) {
        ItemStackHandler h = new ItemStackHandler(1);
        h.setStackInSlot(0, stack);
        return h;
    }

    private static MachineCandidateView missingTotem() { return candidate(State.TEMPORARY, soulPreparationResult(100, 0).userMessage()); }
    private static MachineCandidateView candidate(State state, Component status) {
        return new MachineCandidateView("minecraft:overworld", 0, 64, 0, ItemStack.EMPTY, state, status);
    }

    public static class LegacyStructure {
        public static boolean getProperStructure(String type, BlockEntity altar, BlockPos pos, Level level) { return pos.equals(altar.getBlockPos()); }
    }

    public static class PlayerAwareStructure extends LegacyStructure {
        public static boolean getProperStructure(String type, Player player, BlockEntity altar, BlockPos pos, Level level) {
            assertTrue(PreparationMessageScope.isSilent());
            return player != null && level != null && level.dimension().location().equals(PERSONAL_COURT) && pos.equals(BlockPos.ZERO);
        }
    }

    public static class RitualHolder extends BlockEntity {
        final ItemStackHandler inventory = new ItemStackHandler(1);
        public final LazyOptional<IItemHandler> itemStackHandler = LazyOptional.of(() -> inventory);
        public Object currentRitualRecipe, currentRitualRecipeId;
        public int stops;
        RitualHolder(BlockPos pos) { super(BlockEntityType.CHEST, pos, Blocks.CHEST.defaultBlockState()); }
        public void stopRitual(boolean completed) { assertTrue(inventory.getStackInSlot(0).isEmpty()); stops++; currentRitualRecipe = null; }
        @Override public void setChanged() {}
    }

    public static final class BrazierHolder extends RitualHolder {
        final NonNullList<ItemStack> items = NonNullList.withSize(3, ItemStack.EMPTY);
        public Object recipe, recipeId;
        public int currentTime;
        BrazierHolder(BlockPos pos) { super(pos); }
        public int getContainerSize() { return items.size(); }
        public NonNullList<ItemStack> getItems() { return items; }
        public ItemStack getItem(int slot) { return items.get(slot); }
        public ItemStack removeItem(int slot, int amount) { return items.get(slot).split(amount); }
        public void stopBrazier(boolean completed) { recipe = null; recipeId = null; currentTime = 0; }
    }

    private static class Research {}
    private static final class AddonResearch extends Research {}
    private static final class ResearchApi {
        public static boolean hasResearch(Object player, Research research) { return player != null && research != null; }
        public boolean instanceOnly(Object player, Research research) { return true; }
    }
}
