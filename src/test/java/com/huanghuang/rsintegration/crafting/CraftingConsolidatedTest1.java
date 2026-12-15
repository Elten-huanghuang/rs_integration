package com.huanghuang.rsintegration.crafting;

import com.blamejared.crafttweaker.api.ingredient.transform.type.TransformDamage;
import com.huanghuang.rsintegration.crafting.batch.CraftProgressPacket;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.consumption.*;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.*;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.progress.model.CraftFailureUserReason;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureDiagnosis;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Reason;
import com.huanghuang.rsintegration.crafting.recipe.CraftTweakerRecipeInputs;
import com.huanghuang.rsintegration.crafting.recipe.CraftingIngredientRoles;
import com.huanghuang.rsintegration.crafting.recipe.ops.CraftingGridOperations;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.recovery.FluidRecoveryStore;
import com.huanghuang.rsintegration.crafting.recovery.FluidRefundItem;
import com.huanghuang.rsintegration.crafting.runtime.*;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.BoundMachine;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.huanghuang.rsintegration.util.CraftLogContext;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.*;

import static com.huanghuang.rsintegration.crafting.GraphPreparationFixture.component;
import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CraftingConsolidatedTest1 {
    @Nested class ActiveCraftRegistryTest {
        @Test void addGetAndRemoveUseStableCraftIdentity() {
            var reg = new ActiveCraftRegistry<UUID, Object>(); UUID id = UUID.randomUUID(); Object c = new Object();
            assertTrue(reg.add(id, c)); assertSame(c, reg.get(id)); assertEquals(1, reg.size());
            assertTrue(reg.remove(id)); assertNull(reg.get(id)); assertEquals(0, reg.size());
        }
        @Test void duplicateCraftIdentityIsRejectedWithoutReplacement() {
            var reg = new ActiveCraftRegistry<UUID, Object>(); UUID id = UUID.randomUUID(); Object first = new Object();
            assertTrue(reg.add(id, first)); assertFalse(reg.add(id, new Object())); assertSame(first, reg.get(id));
        }
        @Test void removalIsIdempotent() {
            var reg = new ActiveCraftRegistry<UUID, Object>(); UUID id = UUID.randomUUID(); reg.add(id, new Object());
            assertTrue(reg.remove(id)); assertFalse(reg.remove(id));
        }
        @Test void snapshotPreservesSubmissionOrder() {
            var reg = new ActiveCraftRegistry<UUID, String>(); reg.add(UUID.randomUUID(), "first"); reg.add(UUID.randomUUID(), "second");
            assertEquals(List.of("first", "second"), reg.snapshot());
        }
    }

    @Nested class AsyncCraftChainFailureLocalizationTest extends BootstrapTest {
        @Test void failureChatUsesTheLocalizedProductNameInsteadOfRecipeId() {
            ItemStack out = new ItemStack(Items.STONE); out.setHoverName(Component.literal("本地化产物"));
            ResolutionStep step = mock(ResolutionStep.class); when(step.syntheticOutput()).thenReturn(out);
            assertEquals("本地化产物", AsyncCraftChain.stepFailureTarget(step, mock(ServerPlayer.class)).getString());
        }
    }

    @Nested class AsyncCraftChainLongMaterialTest extends BootstrapTest {
        @Test void splitsLongBrokerDemandWithoutChangingTotal() {
            MaterialKey dia = MaterialKey.of(new ItemStack(Items.DIAMOND)); long req = (long) Integer.MAX_VALUE + 5L;
            List<MaterialBroker.Request> reqs = new ArrayList<>();
            AsyncCraftChain.addBrokerRequests(reqs, new MaterialSource.InitialPool(dia), dia, req);
            assertEquals(1, reqs.size()); assertEquals(req, reqs.get(0).quantity());
            assertEquals(req, reqs.stream().mapToLong(MaterialBroker.Request::quantity).sum());
        }
    }

    @Nested class AsyncCraftChainMonitorDiagnosticsTest {
        @Test void noBindingsAndUnloadedChunksHaveDistinctEvidenceWithoutChangingRetryDecisions() throws Throwable {
            try (var f = new GraphPreparationFixture(0, 1, true)) {
                var r = f.prepare(); assertEquals("FATAL", component(r, "state").toString()); assertEquals(Reason.NO_BOUND_MACHINE, component(r, "reason"));
            }
            try (var f = new GraphPreparationFixture(2, 1, true)) {
                f.unavailable.addAll(List.of(0, 1)); var r = f.prepare();
                assertEquals("RETRY", component(r, "state").toString()); assertEquals(Reason.CHUNK_UNLOADED, component(r, "reason"));
                String detail = (String) component(r, "detail"); assertTrue(AsyncCraftChain.isMachineWait(detail));
                retry(f.chain, detail, Reason.CHUNK_UNLOADED);
                var n = nodeSnap(f.chain, DagScheduler.NodeState.READY);
                assertEquals(Reason.CHUNK_UNLOADED, n.reason()); assertEquals(detail, n.technicalDetail());
                assertTrue(n.machineLabel().contains("@0, 64, 0") && n.machineLabel().contains("(+1)"));
                var buf = new FriendlyByteBuf(Unpooled.buffer());
                try {
                    new CraftProgressPacket(new CraftProgressSnapshot(UUID.randomUUID(), 1, CraftProgressSnapshot.Result.WAITING, Reason.NONE, 0, 1, 0, null, List.of(n))).encode(buf);
                    var d = CraftProgressPacket.decode(buf).snapshot().nodes().get(0);
                    assertEquals(n.reason(), d.reason()); assertEquals(n.machineLabel(), d.machineLabel()); assertEquals(n.technicalDetail(), d.technicalDetail());
                } finally { buf.release(); }
            }
        }

        @Test void adapterRejectionsStayUncertainAndRetryEvidenceChangesWhenTheCauseChanges() throws Throwable {
            try (var f = new GraphPreparationFixture(1, 1, true)) {
                f.resultAt = i -> IBatchDelegate.PreparationResult.retry("needs energy");
                assertEquals(Reason.UNKNOWN, component(f.prepare(), "reason"));
                retry(f.chain, "needs energy", Reason.UNKNOWN); assertEquals(Reason.UNKNOWN, nodeSnap(f.chain, DagScheduler.NodeState.READY).reason());
                retry(f.chain, "material admission unavailable", Reason.WAITING_MATERIALS);
                var w = nodeSnap(f.chain, DagScheduler.NodeState.READY);
                assertEquals(Reason.WAITING_MATERIALS, w.reason()); assertEquals("material admission unavailable", w.technicalDetail());
                assertTrue(w.machineLabel().contains("@0, 64, 0"));
            }
        }

        @Test void abortPreservesLocalizedUserReasonInTerminalSnapshot() throws Throwable {
            try (var f = new GraphPreparationFixture(1, 1, true)) {
                f.chain.abort("Earth Heart tainting requires an empty main-inventory slot", Component.translatable("rsi.async.earth_heart.error.empty_slot_required"));
                assertEquals("Earth Heart tainting requires an empty main-inventory slot", f.chain.abortReason());
                var term = f.chain.nextStatusSnapshot(); assertEquals(CraftProgressSnapshot.Result.FAILED, term.result());
                var dec = CraftFailureUserReason.extract(term.technicalDetail()); assertNotNull(dec.userReason());
                assertEquals("rsi.async.earth_heart.error.empty_slot_required", ((TranslatableContents) dec.userReason().getContents()).getKey());
                assertEquals("Earth Heart tainting requires an empty main-inventory slot", dec.rawTechnicalDetail());
                assertEquals("rsi.async.earth_heart.error.empty_slot_required", ((TranslatableContents) CraftFailureDiagnosis.analyze(term, ItemStack.EMPTY).headlineReasonText().getContents()).getKey());
            }
        }

        @Test void laterFailureReplacesAnEarlierRetryReasonWithoutLosingTheKnownMachineLocation() throws Throwable {
            try (var f = new GraphPreparationFixture(1, 1, true)) {
                f.prepare(); retry(f.chain, "machine occupied", Reason.MACHINE_BUSY);
                RsiTestKit.<Map<NodeId, Object>>getField(f.chain, "graphFailureCodes").put(GraphPreparationFixture.NODE, CraftFailureCode.CONTRACT_INCOMPATIBLE);
                RsiTestKit.<Map<NodeId, Object>>getField(f.chain, "graphFailureDetails").put(GraphPreparationFixture.NODE, "plan became stale after reload");
                var n = nodeSnap(f.chain, DagScheduler.NodeState.FAILED);
                assertEquals(Reason.CONTRACT_INCOMPATIBLE, n.reason()); assertEquals("plan became stale after reload", n.technicalDetail());
                assertTrue(n.machineLabel().contains("@0, 64, 0"));
            }
        }

        private static void retry(AsyncCraftChain c, String detail, Reason r) { RsiTestKit.call(c, "graphRetry", GraphPreparationFixture.NODE, detail, List.of(), r); }
        private static CraftProgressSnapshot.NodeProgress nodeSnap(AsyncCraftChain c, DagScheduler.NodeState st) {
            var s = mock(DagScheduler.class); when(s.state(GraphPreparationFixture.NODE)).thenReturn(st);
            RsiTestKit.setField(c, "graphScheduler", s); return RsiTestKit.call(c, "buildGraphNodeProgress", GraphPreparationFixture.NODE);
        }
    }

    @Nested class BrewingMachineConcurrencyTest {
        private static final ModType BREWING = ModType.byId("vanilla_brewing_stand");
        private static final ResourceLocation OW = ResourceLocation.parse("minecraft:overworld");
        private static BoundMachine machine(int x) { return new BoundMachine(OW, new BlockPos(x, 64, 1), BREWING, "brewing_stand"); }
        private static MachineLeaseRegistry.MachineKey key(BoundMachine m) { return new MachineLeaseRegistry.MachineKey(m.dim(), m.pos(), BREWING.id()); }
        private static OperationId owner(int n) { return new OperationId(UUID.randomUUID(), new NodeId(n), 0); }

        @Test void twoBrewingStandsCanRunDifferentOrdersIndependently() {
            BoundMachine a = machine(1), b = machine(3); var reg = new MachineLeaseRegistry();
            var l1 = reg.tryAcquire(key(a), owner(1)); var l2 = reg.tryAcquire(key(b), owner(2));
            assertNotNull(l1); assertNotNull(l2); assertEquals(2, reg.size());
            assertTrue(reg.release(l1)); assertTrue(reg.isLeased(key(b))); assertTrue(reg.release(l2)); assertEquals(0, reg.size());
        }

        @Test void occupiedBrewingStandIsSkippedWhileAnotherRemainsAvailable() {
            BoundMachine busy = machine(1), avail = machine(3); var reg = new MachineLeaseRegistry();
            var l = reg.tryAcquire(key(busy), owner(7)); assertNotNull(l);
            assertEquals(List.of(avail), MachineDispatchPlanner.filterUnleased(List.of(busy, avail), reg, BREWING.id()));
            assertTrue(reg.release(l));
        }
    }

    @Nested class CraftFluidRecoveryTest extends BootstrapTest {
        private static ServerPlayer player() {
            ServerPlayer p = mock(ServerPlayer.class); RsiTestKit.setField(p, "server", mock(MinecraftServer.class));
            when(p.getUUID()).thenReturn(UUID.randomUUID()); return p;
        }
        private static ItemStack token(int amt) { return FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), new FluidStack(Fluids.WATER, amt)); }

        @Test void onlineRefundBecomesOneNormalItemContainingTheFullAmount() {
            ServerPlayer p = player(); Inventory inv = mock(Inventory.class); Level lvl = mock(Level.class);
            when(p.getInventory()).thenReturn(inv); when(inv.getFreeSlot()).thenReturn(0);
            when(p.level()).thenReturn(lvl); when(p.blockPosition()).thenReturn(BlockPos.ZERO); when(lvl.hasChunkAt(BlockPos.ZERO)).thenReturn(true);
            ItemStack v = new ItemStack(Items.PAPER);
            try (var items = mockStatic(FluidRefundItem.class); var del = mockStatic(PlayerUtils.class)) {
                items.when(() -> FluidRefundItem.create(any(CompoundTag.class), isNull())).thenReturn(v);
                CraftFluidRecovery.retainToEndpoint(p, token(1000), null);
                var cap = ArgumentCaptor.forClass(CompoundTag.class); items.verify(() -> FluidRefundItem.create(cap.capture(), isNull()));
                assertEquals(1000, cap.getValue().getInt("Amount")); del.verify(() -> PlayerUtils.safeGiveToStorage(p, v, null));
            }
        }

        @Test void fullInventoryKeepsTheRefundInTheWorldSave() {
            ServerPlayer p = player(); Inventory inv = mock(Inventory.class); when(p.getInventory()).thenReturn(inv); when(inv.getFreeSlot()).thenReturn(-1);
            var rec = mock(FluidRecoveryStore.class); when(rec.retainRaw(eq(p.getUUID()), any(CompoundTag.class), isNull())).thenReturn(true);
            try (var sd = mockStatic(FluidRecoveryStore.class)) {
                sd.when(() -> FluidRecoveryStore.get(p.server)).thenReturn(rec);
                CraftFluidRecovery.retainToEndpoint(p, token(1000), null);
            }
            var cap = ArgumentCaptor.forClass(CompoundTag.class); verify(rec).retainRaw(eq(p.getUUID()), cap.capture(), isNull());
            assertEquals(1000, cap.getValue().getInt("Amount")); verify(p, never()).level();
        }

        @Test void legacyTokenTurnsIntoTheNewRefundItem() {
            ServerPlayer p = player(); ItemStack v = new ItemStack(Items.PAPER);
            when(p.getItemInHand(InteractionHand.MAIN_HAND)).thenReturn(token(250));
            try (var items = mockStatic(FluidRefundItem.class)) {
                items.when(() -> FluidRefundItem.create(any(CompoundTag.class), isNull())).thenReturn(v);
                InkFluidTestFixtures.tokenItem().use(mock(Level.class), p, InteractionHand.MAIN_HAND);
                var cap = ArgumentCaptor.forClass(CompoundTag.class); items.verify(() -> FluidRefundItem.create(cap.capture(), isNull()));
                assertEquals(250, cap.getValue().getInt("Amount"));
            }
            verify(p).setItemInHand(InteractionHand.MAIN_HAND, v);
        }
    }

    @Nested class CraftOutputInterceptorZoneTest extends BootstrapTest {
        @Test void collectorScanDetectsOnlyOverlappingCaptureZones() {
            var h = CraftOutputInterceptor.arm(Level.OVERWORLD, new AABB(10, 64, 10, 12, 66, 12), new ItemStack(Items.DIAMOND));
            try {
                assertTrue(CraftOutputInterceptor.intersectsActiveZone(Level.OVERWORLD, new AABB(11, 63, 11, 13, 65, 13)));
                assertFalse(CraftOutputInterceptor.intersectsActiveZone(Level.OVERWORLD, new AABB(30, 64, 30, 31, 65, 31)));
                assertFalse(CraftOutputInterceptor.intersectsActiveZone(Level.NETHER, new AABB(11, 63, 11, 13, 65, 13)));
            } finally { if (h != null) h.drainAndClose(); }
        }

        @Test void serverLifecycleCleanupRemovesOrphanedCaptureZones() {
            var h = CraftOutputInterceptor.arm(Level.OVERWORLD, new AABB(20, 64, 20, 22, 66, 22), new ItemStack(Items.EMERALD));
            assertEquals(1, CraftOutputInterceptor.activeZoneCount());
            assertEquals(1, CraftOutputInterceptor.clearAll()); assertEquals(0, CraftOutputInterceptor.activeZoneCount());
            if (h != null) h.drainAndClose();
        }

        @Test void machineOwnedOutputsMayUseOverlappingCaptureZones() {
            var a = CraftOutputInterceptor.arm(Level.OVERWORLD, new AABB(0, 64, 0, 2, 66, 2), new ItemStack(Items.EGG), true);
            var b = CraftOutputInterceptor.arm(Level.OVERWORLD, new AABB(1, 64, 0, 3, 66, 2), new ItemStack(Items.EGG), true);
            try { assertNotNull(a); assertNotNull(b); assertEquals(2, CraftOutputInterceptor.activeZoneCount()); }
            finally { if (a != null) a.drainAndClose(); if (b != null) b.drainAndClose(); }
        }
    }

    @Nested class CraftingIngredientCatalystTest extends BootstrapTest {
        @Test void unchangedForgeRemainderIsReusableCatalyst() {
            Ingredient ing = Ingredient.of(Items.SHEARS);
            var spec = new IngredientSpec(ing, 1, CraftingIngredientRoles.craftingDemandRole(ing, s -> s.copyWithCount(1)));
            assertEquals(DemandRole.CATALYST, spec.role()); assertEquals(1, RecipeConsumption.requiredCount(spec, 16));
            assertEquals(1, IngredientMatcher.remainderExecutions(new ItemStack(Items.SHEARS), List.of(spec), 16));
        }

        @Test void replacementContainerStillScalesPerExecution() {
            var rec = new ShapelessRecipe(id("replacement_container"), "", CraftingBookCategory.MISC, new ItemStack(Items.COPPER_INGOT), NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.WATER_BUCKET)));
            var spec = RecipeIngredients.extractCraftingIngredientSpecs(rec).get(0);
            assertEquals(DemandRole.CONTAINER_RETURNING, spec.role()); assertEquals(16, RecipeConsumption.requiredCount(spec, 16));
            var rems = CraftingGridOperations.getRecipeRemainders(rec, new ItemStack[]{new ItemStack(Items.WATER_BUCKET)});
            assertTrue(rems.get(0).is(Items.BUCKET)); assertEquals(16, IngredientMatcher.remainderExecutions(rems.get(0), List.of(spec), 16));
        }

        @Test void mixedTagCandidatesAreNotAssumedReusable() {
            assertEquals(DemandRole.CONTAINER_RETURNING, CraftingIngredientRoles.craftingDemandRole(Ingredient.of(Items.SHEARS, Items.IRON_INGOT), s -> s.is(Items.SHEARS) ? s.copyWithCount(1) : ItemStack.EMPTY));
        }
    }

    @Nested class CraftTweakerDamageTest extends BootstrapTest {
        @Test void transformDamageUsesActualDamageAmountAndDurabilityScaling() {
            var c = CraftTweakerRecipeInputs.craftTweakerTransformerConsumption(new TransformDamage(5));
            assertEquals(InputConsumption.Kind.DURABILITY, c.kind()); assertEquals(5L, c.unitsPerOperation());
            // getAmount 返回 0 时必须继续回退到 getDamage。
            var fallback = CraftTweakerRecipeInputs.craftTweakerTransformerConsumption(new TransformDamage(0, 7));
            assertEquals(InputConsumption.Kind.DURABILITY, fallback.kind()); assertEquals(7L, fallback.unitsPerOperation());
        }
    }

    @Nested class TargetedCraftingExecutionTest extends BootstrapTest {
        private static final ResourceLocation RECIPE = id("targeted_slab_to_block");

        @Test void targetOutputSelectsTheActualSlabIngredients() {
            var inv = new ArrayList<>(List.of(new ItemStack(Items.OAK_SLAB, 2)));
            assertEquals(FlatCraftExecutor.Status.SUCCESS, execute(new SlabToBlockRecipe(true, new ItemStack(Items.OAK_PLANKS)), inv).status());
            assertTrue(inv.stream().anyMatch(s -> s.is(Items.OAK_PLANKS) && s.getCount() == 1));
            assertTrue(inv.stream().noneMatch(s -> s.is(Items.OAK_SLAB)));
        }

        @Test void conflictingGridIsRejectedBeforeConsumption() { assertRejected(new SlabToBlockRecipe(false, new ItemStack(Items.OAK_PLANKS))); }
        @Test void emptyAssemblyIsRejectedBeforeConsumption() { assertRejected(new SlabToBlockRecipe(true, ItemStack.EMPTY)); }
        @Test void mismatchedAssemblyIsRejectedBeforeConsumption() { assertRejected(new SlabToBlockRecipe(true, new ItemStack(Items.OAK_LOG))); }

        private static void assertRejected(SlabToBlockRecipe r) {
            var inv = new ArrayList<>(List.of(new ItemStack(Items.OAK_SLAB, 2)));
            assertEquals(FlatCraftExecutor.Status.FAILURE, execute(r, inv).status());
            assertEquals(1, inv.size()); assertEquals(2, inv.get(0).getCount()); assertTrue(inv.get(0).is(Items.OAK_SLAB));
        }

        @Test void gridValidationUsesBothActuallyAllocatedStacks() {
            ItemStack plain = new ItemStack(Items.OAK_SLAB), marked = new ItemStack(Items.OAK_SLAB); marked.getOrCreateTag().putBoolean("test_marker", true);
            var inv = new ArrayList<>(List.of(plain, marked));
            assertEquals(FlatCraftExecutor.Status.FAILURE, execute(new SlabToBlockRecipe(true, new ItemStack(Items.OAK_PLANKS)), inv).status());
            assertEquals(List.of(plain, marked), inv); assertEquals(1, plain.getCount()); assertEquals(1, marked.getCount());
        }

        private static FlatCraftExecutor.ExecutionResult execute(SlabToBlockRecipe recipe, List<ItemStack> inv) {
            var env = RsiTestKit.mockEnv(); when(env.recipes().byKey(RECIPE)).thenAnswer(i -> Optional.of(recipe));
            var step = new ResolutionStep(RECIPE, ModType.GENERIC, ResourceLocation.parse("minecraft:crafting"), List.of(), List.of(), false, 1, null, new ItemStack(Items.OAK_PLANKS));
            ModRecipeHandler h = mock(ModRecipeHandler.class);
            when(h.getTargetIngredients(eq(recipe), any())).thenReturn(List.of(new IngredientSpec(Ingredient.of(Items.OAK_SLAB), 1), new IngredientSpec(Ingredient.of(Items.OAK_SLAB), 1)));
            try (var claims = mockStatic(ModRecipeHandlers.class)) {
                claims.when(() -> ModRecipeHandlers.claimFor(recipe)).thenReturn(new ModRecipeHandlers.Claim(h, List.of(h)));
                return FlatCraftExecutor.executeDetailed(step, env.player(), inv,
                        new FlatCraftExecutor.Context(env.level(), CraftLogContext.create(env.playerId(), RECIPE), RECIPE, new ItemStack(Items.OAK_PLANKS), mock(FlatCraftExecutor.Host.class)));
            }
        }

        private static final class SlabToBlockRecipe extends CustomRecipe {
            final boolean matchable; final ItemStack assembled;
            SlabToBlockRecipe(boolean m, ItemStack a) { super(RECIPE, CraftingBookCategory.MISC); matchable = m; assembled = a; }
            @Override public boolean matches(CraftingContainer c, Level l) {
                if (!matchable) return false; int slabs = 0;
                for (int i = 0; i < c.getContainerSize(); i++) { ItemStack s = c.getItem(i); if (s.hasTag()) return false; if (!s.isEmpty()) slabs++; }
                return slabs == 2;
            }
            @Override public ItemStack assemble(CraftingContainer c, RegistryAccess a) {
                int slabs = 0; for (int i = 0; i < c.getContainerSize(); i++) if (c.getItem(i).is(Items.OAK_SLAB)) slabs++;
                return slabs >= 2 ? assembled.copy() : ItemStack.EMPTY;
            }
            @Override public boolean canCraftInDimensions(int w, int h) { return w * h >= 2; }
            @Override public RecipeSerializer<?> getSerializer() { return RecipeSerializer.SHAPELESS_RECIPE; }
        }
    }
}
