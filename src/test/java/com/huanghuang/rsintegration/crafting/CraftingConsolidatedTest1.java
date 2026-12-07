package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.recipe.CraftTweakerRecipeInputs;
import com.huanghuang.rsintegration.crafting.recipe.CraftingGridOperations;
import com.huanghuang.rsintegration.crafting.recipe.CraftingIngredientRoles;
import com.huanghuang.rsintegration.crafting.recipe.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.blamejared.crafttweaker.api.ingredient.transform.type.TransformDamage;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.crafting.batch.CraftProgressPacket;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.graph.DagScheduler;
import com.huanghuang.rsintegration.crafting.graph.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.MachineLeaseRegistry;
import com.huanghuang.rsintegration.crafting.graph.MaterialBroker;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OperationId;
import com.huanghuang.rsintegration.crafting.progress.CraftFailureDiagnosis;
import com.huanghuang.rsintegration.crafting.progress.CraftFailureUserReason;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressSnapshot.Reason;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.recovery.FluidRecoveryStore;
import com.huanghuang.rsintegration.crafting.recovery.FluidRefundItem;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidSupport;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.BoundMachine;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.PlayerUtils;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import static com.huanghuang.rsintegration.crafting.GraphPreparationFixture.component;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class CraftingConsolidatedTest1 {
    @Nested
    class ActiveCraftRegistryTest {

        @Test
        void addGetAndRemoveUseStableCraftIdentity() {
            ActiveCraftRegistry<UUID, Object> registry = new ActiveCraftRegistry<>();
            UUID craftId = UUID.randomUUID();
            Object craft = new Object();

            assertTrue(registry.add(craftId, craft));
            assertSame(craft, registry.get(craftId));
            assertEquals(1, registry.size());
            assertTrue(registry.remove(craftId));
            assertNull(registry.get(craftId));
            assertEquals(0, registry.size());
        }

        @Test
        void duplicateCraftIdentityIsRejectedWithoutReplacement() {
            ActiveCraftRegistry<UUID, Object> registry = new ActiveCraftRegistry<>();
            UUID craftId = UUID.randomUUID();
            Object first = new Object();

            assertTrue(registry.add(craftId, first));
            assertFalse(registry.add(craftId, new Object()));
            assertSame(first, registry.get(craftId));
        }

        @Test
        void removalIsIdempotent() {
            ActiveCraftRegistry<UUID, Object> registry = new ActiveCraftRegistry<>();
            UUID craftId = UUID.randomUUID();
            registry.add(craftId, new Object());

            assertTrue(registry.remove(craftId));
            assertFalse(registry.remove(craftId));
        }

        @Test
        void snapshotPreservesSubmissionOrder() {
            ActiveCraftRegistry<UUID, String> registry = new ActiveCraftRegistry<>();
            registry.add(UUID.randomUUID(), "first");
            registry.add(UUID.randomUUID(), "second");

            assertEquals(List.of("first", "second"), registry.snapshot());
        }
    }

    @Nested
    class AsyncCraftChainFailureLocalizationTest extends BootstrapTest {

        @Test
        void failureChatUsesTheLocalizedProductNameInsteadOfRecipeId() {
            ItemStack output = new ItemStack(Items.STONE);
            output.setHoverName(Component.literal("本地化产物"));
            ResolutionStep step = mock(ResolutionStep.class);
            when(step.syntheticOutput()).thenReturn(output);

            Component target = AsyncCraftChain.stepFailureTarget(step, mock(ServerPlayer.class));

            assertEquals("本地化产物", target.getString());
        }
    }

    @Nested
    class AsyncCraftChainLongMaterialTest extends BootstrapTest {
        @Test
        void splitsLongBrokerDemandWithoutChangingTotal() {
            MaterialKey diamond = MaterialKey.of(new ItemStack(Items.DIAMOND));
            MaterialSource source = new MaterialSource.InitialPool(diamond);
            long requested = (long) Integer.MAX_VALUE + 5L;
            List<MaterialBroker.Request> requests = new ArrayList<>();

            AsyncCraftChain.addBrokerRequests(requests, source, diamond, requested);

            assertEquals(1, requests.size());
            assertEquals(requested, requests.get(0).quantity());
            assertEquals(requested, requests.stream()
                    .mapToLong(MaterialBroker.Request::quantity).sum());
        }
    }

    @Nested
    class AsyncCraftChainMonitorDiagnosticsTest {
        @Test void noBindingsAndUnloadedChunksHaveDistinctEvidenceWithoutChangingRetryDecisions() throws Throwable {
            try (var fixture = new GraphPreparationFixture(0, 1, true)) {
                var result = fixture.prepare();
                assertEquals("FATAL", component(result, "state").toString());
                assertEquals(Reason.NO_BOUND_MACHINE, component(result, "reason"));
            }
            try (var fixture = new GraphPreparationFixture(2, 1, true)) {
                fixture.unavailable.addAll(List.of(0, 1));
                var result = fixture.prepare();
                assertEquals("RETRY", component(result, "state").toString());
                assertEquals(Reason.CHUNK_UNLOADED, component(result, "reason"));
                var detail = (String) component(result, "detail");
                assertTrue(AsyncCraftChain.isMachineWait(detail), "监控分类不能改变现有短退避规则");
                invokeRetry(fixture.chain, detail, Reason.CHUNK_UNLOADED);
                var node = nodeSnapshot(fixture.chain);
                assertEquals(Reason.CHUNK_UNLOADED, node.reason());
                assertEquals(detail, node.technicalDetail());
                assertTrue(node.machineLabel().contains("@0, 64, 0"));
                assertTrue(node.machineLabel().contains("(+1)"));
                var snapshot = new CraftProgressSnapshot(UUID.randomUUID(), 1, CraftProgressSnapshot.Result.WAITING,
                        Reason.NONE, 0, 1, 0, null, List.of(node));
                var buffer = new FriendlyByteBuf(Unpooled.buffer());
                try {
                    new CraftProgressPacket(snapshot).encode(buffer);
                    var decoded = CraftProgressPacket.decode(buffer).snapshot().nodes().get(0);
                    assertEquals(node.reason(), decoded.reason());
                    assertEquals(node.machineLabel(), decoded.machineLabel());
                    assertEquals(node.technicalDetail(), decoded.technicalDetail());
                } finally { buffer.release(); }
            }
        }

        @Test void adapterRejectionsStayUncertainAndRetryEvidenceChangesWhenTheCauseChanges() throws Throwable {
            try (var fixture = new GraphPreparationFixture(1, 1, true)) {
                fixture.resultAt = index -> IBatchDelegate.PreparationResult.retry("needs energy");
                var result = fixture.prepare();
                assertEquals(Reason.UNKNOWN, component(result, "reason"), "不能从自然语言猜测机器错误类型");
                invokeRetry(fixture.chain, "needs energy", Reason.UNKNOWN);
                assertEquals(Reason.UNKNOWN, nodeSnapshot(fixture.chain).reason());
                invokeRetry(fixture.chain, "material admission unavailable", Reason.WAITING_MATERIALS);
                var waiting = nodeSnapshot(fixture.chain);
                assertEquals(Reason.WAITING_MATERIALS, waiting.reason());
                assertEquals("material admission unavailable", waiting.technicalDetail());
                assertTrue(waiting.machineLabel().contains("@0, 64, 0"));
            }
        }

        @Test void abortPreservesLocalizedUserReasonInTerminalSnapshot() throws Throwable {
            try (var fixture = new GraphPreparationFixture(1, 1, true)) {
                fixture.chain.abort("Earth Heart tainting requires an empty main-inventory slot",
                        Component.translatable("rsi.async.earth_heart.error.empty_slot_required"));
                assertEquals("Earth Heart tainting requires an empty main-inventory slot", fixture.chain.abortReason());
                CraftProgressSnapshot terminal = fixture.chain.nextStatusSnapshot();
                assertEquals(CraftProgressSnapshot.Result.FAILED, terminal.result());
                var decoded = CraftFailureUserReason.extract(terminal.technicalDetail());
                assertNotNull(decoded.userReason());
                assertEquals("rsi.async.earth_heart.error.empty_slot_required",
                        ((TranslatableContents) decoded.userReason().getContents()).getKey());
                assertEquals("Earth Heart tainting requires an empty main-inventory slot", decoded.rawTechnicalDetail());
                CraftFailureDiagnosis diagnosis = CraftFailureDiagnosis.analyze(terminal, ItemStack.EMPTY);
                assertEquals("rsi.async.earth_heart.error.empty_slot_required",
                        ((TranslatableContents) diagnosis.headlineReasonText().getContents()).getKey());
            }
        }

        @Test void laterFailureReplacesAnEarlierRetryReasonWithoutLosingTheKnownMachineLocation() throws Throwable {
            try (var fixture = new GraphPreparationFixture(1, 1, true)) {
                fixture.prepare();
                invokeRetry(fixture.chain, "machine occupied", Reason.MACHINE_BUSY);
                map(fixture.chain, "graphFailureCodes").put(GraphPreparationFixture.NODE, CraftFailureCode.CONTRACT_INCOMPATIBLE);
                map(fixture.chain, "graphFailureDetails").put(GraphPreparationFixture.NODE, "plan became stale after reload");
                var node = nodeSnapshot(fixture.chain, DagScheduler.NodeState.FAILED);
                assertEquals(Reason.CONTRACT_INCOMPATIBLE, node.reason());
                assertEquals("plan became stale after reload", node.technicalDetail());
                assertTrue(node.machineLabel().contains("@0, 64, 0"));
            }
        }

        @SuppressWarnings("unchecked")
        private static Map<NodeId, Object> map(AsyncCraftChain chain, String name) throws Exception {
            var field = AsyncCraftChain.class.getDeclaredField(name);
            field.setAccessible(true);
            return (Map<NodeId, Object>) field.get(chain);
        }

        private static void invokeRetry(AsyncCraftChain chain, String detail, Reason reason) throws Exception {
            var method = AsyncCraftChain.class.getDeclaredMethod("graphRetry", NodeId.class, String.class, List.class, Reason.class);
            method.setAccessible(true);
            method.invoke(chain, GraphPreparationFixture.NODE, detail, List.of(), reason);
        }

        private static CraftProgressSnapshot.NodeProgress nodeSnapshot(AsyncCraftChain chain) throws Exception {
            return nodeSnapshot(chain, DagScheduler.NodeState.READY);
        }

        private static CraftProgressSnapshot.NodeProgress nodeSnapshot(AsyncCraftChain chain, DagScheduler.NodeState state) throws Exception {
            var scheduler = mock(DagScheduler.class);
            when(scheduler.state(GraphPreparationFixture.NODE)).thenReturn(state);
            var field = AsyncCraftChain.class.getDeclaredField("graphScheduler");
            field.setAccessible(true);
            field.set(chain, scheduler);
            var method = AsyncCraftChain.class.getDeclaredMethod("buildGraphNodeProgress", NodeId.class);
            method.setAccessible(true);
            return (CraftProgressSnapshot.NodeProgress) method.invoke(chain, GraphPreparationFixture.NODE);
        }
    }

    @Nested
    class BrewingMachineConcurrencyTest {
        private static final ModType BREWING = ModType.byId("vanilla_brewing_stand");
        private static final ResourceLocation OVERWORLD = new ResourceLocation("minecraft", "overworld");

        @Test
        void twoBrewingStandsCanRunDifferentOrdersIndependently() {
            BoundMachine first = machine(1, 64, 1);
            BoundMachine second = machine(3, 64, 1);
            MachineLeaseRegistry leases = new MachineLeaseRegistry();

            MachineLeaseRegistry.Lease firstLease = leases.tryAcquire(key(first), owner(1));
            MachineLeaseRegistry.Lease secondLease = leases.tryAcquire(key(second), owner(2));

            assertNotNull(firstLease);
            assertNotNull(secondLease);
            assertEquals(2, leases.size());
            assertTrue(leases.release(firstLease));
            assertTrue(leases.isLeased(key(second)));
            assertTrue(leases.release(secondLease));
            assertEquals(0, leases.size());
        }

        @Test
        void occupiedBrewingStandIsSkippedWhileAnotherRemainsAvailable() {
            BoundMachine busy = machine(1, 64, 1);
            BoundMachine available = machine(3, 64, 1);
            MachineLeaseRegistry leases = new MachineLeaseRegistry();
            MachineLeaseRegistry.Lease lease = leases.tryAcquire(key(busy), owner(7));
            assertNotNull(lease);

            List<BoundMachine> candidates = MachineDispatchPlanner.filterUnleased(
                    List.of(busy, available), leases, BREWING.id());

            assertEquals(List.of(available), candidates);
            assertTrue(leases.release(lease));
        }

        private static BoundMachine machine(int x, int y, int z) {
            return new BoundMachine(OVERWORLD, new BlockPos(x, y, z), BREWING, "brewing_stand");
        }

        private static MachineLeaseRegistry.MachineKey key(BoundMachine machine) {
            return new MachineLeaseRegistry.MachineKey(machine.dim(), machine.pos(), BREWING.id());
        }

        private static OperationId owner(int node) {
            return new OperationId(UUID.randomUUID(), new NodeId(node), 0);
        }
    }

    @Nested
    class CraftFluidRecoveryTest extends BootstrapTest {
        @Test
        void onlineRefundBecomesOneNormalItemContainingTheFullAmount() throws Exception {
            ServerPlayer player = player();
            Inventory inventory = mock(Inventory.class);
            Level level = mock(Level.class);
            when(player.getInventory()).thenReturn(inventory);
            when(inventory.getFreeSlot()).thenReturn(0);
            when(player.level()).thenReturn(level);
            when(player.blockPosition()).thenReturn(BlockPos.ZERO);
            when(level.hasChunkAt(BlockPos.ZERO)).thenReturn(true);
            ItemStack token = token(1000);
            ItemStack voucher = new ItemStack(Items.PAPER);

            try (MockedStatic<FluidRefundItem> items = mockStatic(FluidRefundItem.class);
                 MockedStatic<PlayerUtils> delivery = mockStatic(PlayerUtils.class)) {
                items.when(() -> FluidRefundItem.create(any(CompoundTag.class), isNull()))
                        .thenReturn(voucher);
                CraftFluidRecovery.retainToEndpoint(player, token, null);
                ArgumentCaptor<CompoundTag> captured = ArgumentCaptor.forClass(CompoundTag.class);
                items.verify(() -> FluidRefundItem.create(captured.capture(), isNull()));
                assertEquals(1000, captured.getValue().getInt("Amount"));
                delivery.verify(() -> PlayerUtils.safeGiveToStorage(player, voucher, null));
            }
        }

        @Test
        void fullInventoryKeepsTheRefundInTheWorldSave() throws Exception {
            ServerPlayer player = player();
            Inventory inventory = mock(Inventory.class);
            when(player.getInventory()).thenReturn(inventory);
            when(inventory.getFreeSlot()).thenReturn(-1);
            UUID owner = player.getUUID();
            FluidRecoveryStore recovery = mock(FluidRecoveryStore.class);
            when(recovery.retainRaw(eq(owner), any(CompoundTag.class), isNull())).thenReturn(true);
            try (MockedStatic<FluidRecoveryStore> savedData = mockStatic(FluidRecoveryStore.class)) {
                savedData.when(() -> FluidRecoveryStore.get(player.server)).thenReturn(recovery);
                CraftFluidRecovery.retainToEndpoint(player, token(1000), null);
            }
            ArgumentCaptor<CompoundTag> captured = ArgumentCaptor.forClass(CompoundTag.class);
            verify(recovery).retainRaw(eq(owner), captured.capture(), isNull());
            assertEquals(1000, captured.getValue().getInt("Amount"));
            verify(player, never()).level();
        }

        @Test
        void legacyTokenTurnsIntoTheNewRefundItem() throws Exception {
            ServerPlayer player = player();
            ItemStack token = token(250);
            ItemStack voucher = new ItemStack(Items.PAPER);
            when(player.getItemInHand(InteractionHand.MAIN_HAND)).thenReturn(token);
            try (MockedStatic<FluidRefundItem> items = mockStatic(FluidRefundItem.class)) {
                items.when(() -> FluidRefundItem.create(any(CompoundTag.class), isNull()))
                        .thenReturn(voucher);
                InkFluidTestFixtures.tokenItem().use(mock(Level.class), player, InteractionHand.MAIN_HAND);
                ArgumentCaptor<CompoundTag> captured = ArgumentCaptor.forClass(CompoundTag.class);
                items.verify(() -> FluidRefundItem.create(captured.capture(), isNull()));
                assertEquals(250, captured.getValue().getInt("Amount"));
            }
            verify(player).setItemInHand(InteractionHand.MAIN_HAND, voucher);
        }

        private static ServerPlayer player() throws Exception {
            ServerPlayer player = mock(ServerPlayer.class);
            MinecraftServer server = mock(MinecraftServer.class);
            Field serverField = ServerPlayer.class.getField("server");
            serverField.setAccessible(true);
            serverField.set(player, server);
            when(player.getUUID()).thenReturn(UUID.randomUUID());
            return player;
        }

        private static ItemStack token(int amount) {
            return InkFluidSupport.token(InkFluidTestFixtures.tokenItem(),
                    new FluidStack(Fluids.WATER, amount));
        }
    }

    @Nested
    class CraftItemRecoveryTest extends BootstrapTest {
        @Test
        void mergesAndRoundTripsPendingRefunds() {
            UUID owner = UUID.randomUUID();
            CraftItemRecovery recovery = new CraftItemRecovery();
            recovery.retain(owner, new ItemStack(Items.IRON_INGOT, 3));
            recovery.retain(owner, new ItemStack(Items.IRON_INGOT, 4));

            CraftItemRecovery loaded =
                    new CraftItemRecovery(recovery.save(new CompoundTag()));
            assertEquals(1, loaded.pendingStacksForTests(owner).size());
            assertEquals(7, loaded.pendingStacksForTests(owner).get(0).getCount());
        }

        @Test
        void refundAttemptIdPreventsDuplicateItemsAfterReload() {
            UUID owner = UUID.randomUUID();
            UUID refundId = UUID.randomUUID();
            CraftItemRecovery recovery = new CraftItemRecovery();
            assertTrue(recovery.retainOnce(owner, new ItemStack(Items.IRON_INGOT, 3), refundId));
            assertFalse(recovery.retainOnce(owner, new ItemStack(Items.IRON_INGOT, 3), refundId));

            CraftItemRecovery loaded = new CraftItemRecovery(recovery.save(new CompoundTag()));
            assertFalse(loaded.retainOnce(owner, new ItemStack(Items.IRON_INGOT, 3), refundId));
            assertEquals(3, loaded.pendingStacksForTests(owner).get(0).getCount());
        }

        @Test
        void claimRemovesOnlyStacksAcceptedByThePlayerInventory() {
            ServerPlayer player = mock(ServerPlayer.class);
            UUID owner = UUID.randomUUID();
            when(player.getUUID()).thenReturn(owner);
            when(player.getInventory()).thenReturn(new Inventory(player));
            CraftItemRecovery recovery = new CraftItemRecovery();
            recovery.retain(owner, new ItemStack(Items.IRON_INGOT, 2));

            try (MockedStatic<PlayerUtils> playerUtils = mockStatic(PlayerUtils.class)) {
                playerUtils.when(() -> PlayerUtils.insertIntoPlayerInventory(
                        eq(player), any(ItemStack.class))).thenReturn(ItemStack.EMPTY);
                assertEquals(1, recovery.claim(player));
            }

            assertFalse(recovery.hasPending(owner));
        }
    }

    @Nested
    class CraftOutputInterceptorZoneTest extends BootstrapTest {

        @Test
        void collectorScanDetectsOnlyOverlappingCaptureZones() {
            CraftOutputInterceptor.CaptureHandle handle = CraftOutputInterceptor.arm(
                    Level.OVERWORLD, new AABB(10, 64, 10, 12, 66, 12),
                    new ItemStack(Items.DIAMOND));
            try {
                assertTrue(CraftOutputInterceptor.intersectsActiveZone(
                        Level.OVERWORLD, new AABB(11, 63, 11, 13, 65, 13)));
                assertFalse(CraftOutputInterceptor.intersectsActiveZone(
                        Level.OVERWORLD, new AABB(30, 64, 30, 31, 65, 31)));
                assertFalse(CraftOutputInterceptor.intersectsActiveZone(
                        Level.NETHER, new AABB(11, 63, 11, 13, 65, 13)));
            } finally {
                if (handle != null) handle.drainAndClose();
            }
        }

        @Test
        void serverLifecycleCleanupRemovesOrphanedCaptureZones() {
            CraftOutputInterceptor.CaptureHandle handle = CraftOutputInterceptor.arm(
                    Level.OVERWORLD, new AABB(20, 64, 20, 22, 66, 22),
                    new ItemStack(Items.EMERALD));
            assertEquals(1, CraftOutputInterceptor.activeZoneCount());

            assertEquals(1, CraftOutputInterceptor.clearAll());
            assertEquals(0, CraftOutputInterceptor.activeZoneCount());

            if (handle != null) handle.drainAndClose();
        }

        @Test
        void machineOwnedOutputsMayUseOverlappingCaptureZones() {
            CraftOutputInterceptor.CaptureHandle first = CraftOutputInterceptor.arm(
                    Level.OVERWORLD, new AABB(0, 64, 0, 2, 66, 2),
                    new ItemStack(Items.EGG), true);
            CraftOutputInterceptor.CaptureHandle second = CraftOutputInterceptor.arm(
                    Level.OVERWORLD, new AABB(1, 64, 0, 3, 66, 2),
                    new ItemStack(Items.EGG), true);
            try {
                assertTrue(first != null);
                assertTrue(second != null);
                assertEquals(2, CraftOutputInterceptor.activeZoneCount());
            } finally {
                if (first != null) first.drainAndClose();
                if (second != null) second.drainAndClose();
            }
        }
    }

    @Nested
    class CraftingIngredientCatalystTest extends BootstrapTest {

        @Test
        void unchangedForgeRemainderIsReusableCatalyst() {
            Ingredient ingredient = Ingredient.of(Items.SHEARS);
            DemandRole role = CraftingIngredientRoles.craftingDemandRole(
                    ingredient, stack -> stack.copyWithCount(1));
            IngredientSpec spec = new IngredientSpec(ingredient, 1, role);

            assertEquals(DemandRole.CATALYST, spec.role());
            assertEquals(1, RecipeConsumption.requiredCount(spec, 16));
            assertEquals(1, RecipeConsumption.remainderExecutions(
                    new ItemStack(Items.SHEARS), List.of(spec), 16));
        }

        @Test
        void replacementContainerStillScalesPerExecution() {
            ShapelessRecipe recipe = recipe("replacement_container", Ingredient.of(Items.WATER_BUCKET));

            IngredientSpec spec = RecipeIngredients.extractCraftingIngredientSpecs(recipe).get(0);

            assertEquals(DemandRole.CONTAINER_RETURNING, spec.role());
            assertEquals(16, RecipeConsumption.requiredCount(spec, 16));
            List<ItemStack> remainders = CraftingGridOperations.getRecipeRemainders(
                    recipe, new ItemStack[]{new ItemStack(Items.WATER_BUCKET)});
            assertTrue(remainders.get(0).is(Items.BUCKET));
            assertEquals(16, RecipeConsumption.remainderExecutions(remainders.get(0), List.of(spec), 16));
        }

        @Test
        void mixedTagCandidatesAreNotAssumedReusable() {
            Ingredient mixed = Ingredient.of(Items.SHEARS, Items.IRON_INGOT);

            assertEquals(DemandRole.CONTAINER_RETURNING,
                    CraftingIngredientRoles.craftingDemandRole(mixed, stack ->
                            stack.is(Items.SHEARS) ? stack.copyWithCount(1) : ItemStack.EMPTY));
        }

        private static ShapelessRecipe recipe(String path, Ingredient ingredient) {
            return new ShapelessRecipe(new ResourceLocation("test", path), "",
                    CraftingBookCategory.MISC,
                    new ItemStack(Items.COPPER_INGOT),
                    NonNullList.of(Ingredient.EMPTY, ingredient));
        }
    }

    @Nested
    class CraftTweakerDamageTest extends BootstrapTest {

        @Test
        void transformDamageUsesActualDamageAmountAndDurabilityScaling() {
            InputConsumption consumption = CraftTweakerRecipeInputs
                    .craftTweakerTransformerConsumption(new TransformDamage(5));

            assertEquals(InputConsumption.Kind.DURABILITY, consumption.kind());
            assertEquals(5L, consumption.unitsPerOperation());
        }
    }

}
