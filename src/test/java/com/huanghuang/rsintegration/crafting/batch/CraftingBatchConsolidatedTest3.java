package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.availability.MaterialAvailability;
import com.huanghuang.rsintegration.crafting.availability.RecipeAvailabilityKey;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Origin;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext.ReservedMaterial;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.ExecutionEquivalence;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.recipe.ops.DirectMaterialAllocator;
import com.huanghuang.rsintegration.crafting.service.*;
import com.huanghuang.rsintegration.mods.summoningrituals.SummoningRitualAltarBatchDelegate;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CraftingBatchConsolidatedTest3 {
    @Nested class OperationStartContextTest extends BootstrapTest {
        @Test void reorderedReservationsPlaceEachRoleInItsDeclaredSparseSlot() {
            var iron = new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1);
            var plan = new MaterialPlan(List.of(new MaterialPlan.Entry("tip", iron, MaterialPlan.Allocation.SUPPLEMENTAL, 4), new MaterialPlan.Entry("base", iron, MaterialPlan.Allocation.GRAPH, 0)));
            ItemStack tip = new ItemStack(Items.IRON_INGOT); tip.getOrCreateTag().putString("variant", "polished");
            var placed = new OperationStartContext(mock(ServerPlayer.class), ExtractionLedger.external(), OperationStartContext.MaterialOwnership.CHAIN_RESERVED, plan,
                    List.of(new ReservedMaterial("base", new ItemStack(Items.IRON_INGOT)), new ReservedMaterial("tip", tip)), null, null).inputSlots();
            assertEquals(Items.IRON_INGOT, placed.get(0).getItem()); assertNull(placed.get(0).getTag());
            assertEquals("polished", placed.get(4).getTag().getString("variant")); assertEquals(ItemStack.EMPTY, placed.get(1));
        }
        @Test void sameInputFromTwoSourcesFillsOneSlotAndDebitsEachSourceExactlyOnce() {
            var pool = new CountedOperationMaterials.Pool().add(Origin.PRODUCER, new ItemStack(Items.IRON_INGOT), 1).add(Origin.INITIAL, new ItemStack(Items.IRON_INGOT), 2);
            var plan = new MaterialPlan(List.of(new MaterialPlan.Entry("base", new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 3), MaterialPlan.Allocation.GRAPH, 4)));
            var cnt = new CountedOperationMaterials.Builder(1, 1).add(plan.entries().get(0), pool).build();
            var ctx = OperationStartContext.chainReserved(mock(ServerPlayer.class), ExtractionLedger.external(), plan, cnt.batchMaterials(0, 0, 1), null);
            assertEquals(3, ctx.inputSlots().get(4).getCount());
            assertEquals(1, cnt.materials(Origin.PRODUCER, 0, 1).get(0).getCount()); assertEquals(2, cnt.materials(Origin.INITIAL, 0, 1).get(0).getCount());
        }
        @Test void legacyContextsHaveNoFabricatedOperationIdentity() {
            var c = new OperationStartContext(mock(ServerPlayer.class), ExtractionLedger.external(), OperationStartContext.MaterialOwnership.CHAIN_RESERVED, MaterialPlan.none(), List.of(), InputBufferPlan.none(), null);
            assertNull(c.transactionId()); assertNull(c.operationId()); assertEquals(1, c.attempt());
        }
        @Test void operationIdentityRequiresBothIdsAndPositiveAttempt() {
            ServerPlayer p = mock(ServerPlayer.class); UUID tx = UUID.randomUUID(), op = UUID.randomUUID();
            var c = new OperationStartContext(p, ExtractionLedger.external(), OperationStartContext.MaterialOwnership.CHAIN_RESERVED, MaterialPlan.none(), List.of(), InputBufferPlan.none(), null);
            var idc = c.withOperationIdentity(tx, op, 2);
            assertEquals(tx, idc.transactionId()); assertEquals(op, idc.operationId()); assertEquals(2, idc.attempt());
            assertThrows(IllegalArgumentException.class, () -> c.withOperationIdentity(tx, op, 0));
            assertThrows(IllegalArgumentException.class, () -> new OperationStartContext(p, ExtractionLedger.external(), OperationStartContext.MaterialOwnership.CHAIN_RESERVED, MaterialPlan.none(), List.of(), InputBufferPlan.none(), null, tx, null, 1));
        }
    }

    @Nested class ParallelBatchSizingTest {
        @Test void physicalBatchIsBoundedByRequestAndCapacity() {
            assertEquals(8, ParallelBatchSizing.boundedBatch(8, 8)); assertEquals(8, ParallelBatchSizing.boundedBatch(64, 8));
            assertEquals(3, ParallelBatchSizing.boundedBatch(3, 8)); assertEquals(1, ParallelBatchSizing.boundedBatch(0, 8)); assertEquals(1, ParallelBatchSizing.boundedBatch(8, 0));
        }
        @Test void operationsAreEvenlySharedWithoutExceedingPhysicalCapacity() {
            assertEquals(6, ParallelBatchSizing.boundedEvenShare(17, 3, 8)); assertEquals(8, ParallelBatchSizing.boundedEvenShare(17, 1, 8));
            assertEquals(1, ParallelBatchSizing.boundedEvenShare(2, 3, 8)); assertEquals(1, ParallelBatchSizing.boundedEvenShare(17, 0, 8));
            assertEquals(1, ParallelBatchSizing.boundedEvenShare(17, 3, 0)); assertEquals(Integer.MAX_VALUE, ParallelBatchSizing.boundedEvenShare(Integer.MAX_VALUE, 1, Integer.MAX_VALUE));
        }
        @Test void multipliedCountsSaturateInsteadOfOverflowing() {
            assertEquals(24, ParallelBatchSizing.multipliedCount(8, 3)); assertEquals(0, ParallelBatchSizing.multipliedCount(8, 0));
            assertEquals(Integer.MAX_VALUE, ParallelBatchSizing.multipliedCount(Integer.MAX_VALUE, 2));
        }
    }

    @Nested class PreparationMessageScopeTest {
        @Test void nestedScopeRestoresPreviousState() {
            assertFalse(PreparationMessageScope.isSilent());
            PreparationMessageScope.callSilently(() -> {
                assertTrue(PreparationMessageScope.isSilent());
                PreparationMessageScope.callSilently(() -> { assertTrue(PreparationMessageScope.isSilent()); return null; });
                assertTrue(PreparationMessageScope.isSilent()); return null;
            });
            assertFalse(PreparationMessageScope.isSilent());
        }
        @Test void exceptionCannotLeakSilentState() {
            assertThrows(IllegalStateException.class, () -> PreparationMessageScope.callSilently(() -> { throw new IllegalStateException("test"); }));
            assertFalse(PreparationMessageScope.isSilent());
        }
    }

    @Nested class PreviewBindingCaptureTest {
        @Test void wideCaptureCarriesCandidateAndBindingStateAcrossSlices() {
            var recs = new LinkedHashMap<MaterialRef, List<RecipeNode>>();
            for (int i = 0; i < 96; i++) {
                var o = new MaterialRef(id("output_" + i), "");
                recs.put(o, List.of(new RecipeNode(id("disabled_" + i), o, 1, List.of(), Integer.toString(i % 48), id("binding")),
                        new RecipeNode(id("enabled_" + i), o, 1, List.of(), Integer.toString(i % 48), id("binding"))));
            }
            var rt = new AtomicInteger(); var mc = new AtomicInteger();
            var cap = new PreviewBindingCapture(new ImmutableRecipeGraph(recs), n -> { rt.incrementAndGet(); return !n.recipeId().getPath().startsWith("disabled_"); },
                    n -> { mc.incrementAndGet(); return Integer.parseInt(n.modTypeId()) != 47; });
            int slices = 0;
            while (true) {
                var bud = new AtomicInteger(5); int bef = rt.get(); boolean done = cap.advance(() -> bud.getAndDecrement() > 0);
                assertTrue(rt.get() - bef <= 5); slices++; if (done) break;
                if (slices == 1) assertThrows(IllegalStateException.class, cap::result); assertTrue(slices < 96);
            }
            var r = cap.result();
            assertEquals(192, rt.get()); assertEquals(96, mc.get()); assertEquals(94, r.graph().recipesById().size());
            assertEquals(Set.of(id("output_47"), id("output_95")), r.blockedOutputIds());
            assertTrue(r.graph().recipesById().keySet().stream().noneMatch(i -> i.getPath().startsWith("disabled_")));
        }
    }

    @Nested class RecipeAvailabilityCheckerTest extends BootstrapTest {
        @Test void repeatedSlotsAndQuantitiesCannotReuseOneItem() {
            var specs = List.of(new IngredientSpec(Ingredient.of(Items.DIAMOND), 2), new IngredientSpec(Ingredient.of(Items.DIAMOND), 1));
            var k = new StackKey(Items.DIAMOND, null);
            assertEquals(MaterialAvailability.MISSING, RecipeAvailabilityChecker.evaluate(specs, Map.of(k, 2)));
            assertEquals(MaterialAvailability.READY, RecipeAvailabilityChecker.evaluate(specs, Map.of(k, 3)));
        }
        @Test void alternativesDoNotStealSpecificInputs() {
            assertEquals(MaterialAvailability.READY, RecipeAvailabilityChecker.evaluate(
                    List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT, Items.GOLD_INGOT), 1), new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1)),
                    Map.of(new StackKey(Items.IRON_INGOT, null), 1, new StackKey(Items.GOLD_INGOT, null), 1)));
        }
        @Test void preservesNbtAndUnknownInputs() {
            ItemStack req = new ItemStack(Items.ENCHANTED_BOOK); req.getOrCreateTag().putInt("level", 2);
            assertEquals(MaterialAvailability.MISSING, RecipeAvailabilityChecker.evaluate(List.of(new IngredientSpec(StrictNBTIngredient.of(req), 1)), Map.of(new StackKey(Items.ENCHANTED_BOOK, null), 1)));
            assertEquals(MaterialAvailability.UNKNOWN, RecipeAvailabilityChecker.evaluate(null, Map.of()));
            assertEquals(MaterialAvailability.UNKNOWN, RecipeAvailabilityChecker.evaluate(List.of(), Map.of()));
        }
        @Test void patternProbeOnlyCarriesTheRecipeAndCannotReuseMachineResults() {
            var key = RecipeAvailabilityKey.pattern(id("smelt"));
            assertNotEquals(key, RecipeAvailabilityKey.of(key.recipeId(), ResourceLocation.parse("minecraft:overworld"),
                    BlockPos.ZERO, null, null));
            assertThrows(IllegalArgumentException.class, () -> RecipeAvailabilityKey.of(
                    key.recipeId(), null, null, null, new ItemStack(Items.DIAMOND)));
            var buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                var req = new RecipeAvailabilityRequestPacket(key, 124);
                req.encode(buf);
                assertEquals(req, RecipeAvailabilityRequestPacket.decode(buf));
                var result = new RecipeAvailabilityResultPacket(key, 124, MaterialAvailability.PATTERN);
                result.encode(buf);
                assertEquals(result, RecipeAvailabilityResultPacket.decode(buf));
                assertFalse(buf.isReadable());
            } finally { buf.release(); }
        }

        @Test void packetsPreserveVariantMachineAndRequestTicket() {
            ItemStack out = new ItemStack(Items.ENCHANTED_BOOK); out.getOrCreateTag().putInt("level", 2);
            var key = RecipeAvailabilityKey.of(id("recipe"), ResourceLocation.parse("minecraft:overworld"), new BlockPos(1, 2, 3), new ItemStack(Items.BOOK), out);
            var buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                var req = new RecipeAvailabilityRequestPacket(key, 123); req.encode(buf); assertEquals(req, RecipeAvailabilityRequestPacket.decode(buf));
                buf.clear(); var res = new RecipeAvailabilityResultPacket(key, 123, MaterialAvailability.READY); res.encode(buf); assertEquals(res, RecipeAvailabilityResultPacket.decode(buf));
            } finally { buf.release(); }
        }
    }

    @Nested class RepeatedCraftingOutputAccumulatorTest extends BootstrapTest {
        @Test void emptyLaterOutputCannotReusePreviousIteration() {
            var o = new RepeatedCraftingOutputAccumulator(); assertTrue(o.add(new ItemStack(Items.DIAMOND, 1)));
            assertFalse(o.add(ItemStack.EMPTY)); assertEquals(1, o.result().getCount());
        }
        @Test void identicalOutputsAreSummedAcrossIterations() {
            var o = new RepeatedCraftingOutputAccumulator(); assertTrue(o.add(new ItemStack(Items.DIAMOND, 2)));
            assertTrue(o.add(new ItemStack(Items.DIAMOND, 3))); assertEquals(5, o.result().getCount());
        }
        @Test void differentNbtVariantsCannotBeFlattenedIntoOneResult() {
            var o = new RepeatedCraftingOutputAccumulator(); ItemStack a = new ItemStack(Items.DIAMOND), b = new ItemStack(Items.DIAMOND);
            a.getOrCreateTag().putString("variant", "first"); b.getOrCreateTag().putString("variant", "second");
            assertTrue(o.add(a)); assertFalse(o.add(b)); assertEquals("first", o.result().getTag().getString("variant"));
        }
    }

    @Nested class ScaledIngredientPlanTest extends BootstrapTest {
        @Test void scaledDemandKeepsAggregateAboveIntegerMaximum() {
            long ex = (long) Integer.MAX_VALUE + 5L;
            assertEquals(2L * ex, CraftIngredientPlanMath.scaleIngredientSpecs(List.of(new IngredientSpec(Ingredient.of(Items.DIAMOND), 2)), ex).get(0).count());
        }
        @Test void directAllocationUsesTheLongAggregateWithoutTruncation() {
            long amt = (long) Integer.MAX_VALUE + 5L;
            var r = DirectMaterialAllocator.allocateScaled(List.of(new ScaledIngredientSpec(Ingredient.of(Items.DIAMOND), amt, InputConsumption.consumed())), Map.of(new StackKey(Items.DIAMOND, null), amt));
            assertTrue(r.feasible()); assertEquals(amt, r.allocations().get(0).count());
        }
    }

    @Nested class StorageEndpointSelectionTest {
        @Test void chainSelectedEndpointCannotBeClearedByMachinePreparation() {
            var d = new TestDelegate(); CraftStorageEndpoint sel = () -> null; d.setStorageEndpoint(sel); var res = new AtomicBoolean();
            d.resolveIfMissing(() -> { res.set(true); return null; }); assertSame(sel, d.endpoint()); assertFalse(res.get());
        }
        @Test void missingEndpointCanStillBeResolvedByMachinePreparation() {
            var d = new TestDelegate(); CraftStorageEndpoint ep = () -> null; var res = new AtomicBoolean();
            d.resolveIfMissing(() -> { res.set(true); return ep; }); assertTrue(res.get()); assertSame(ep, d.endpoint());
        }
        private static final class TestDelegate extends AbstractBatchDelegate {
            @Override public boolean validateAndInit(ServerPlayer p, ResourceLocation r, ResourceLocation d, BlockPos pos) { return true; }
            @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(p -> ItemStack.EMPTY, outputContract()); }
            @Override public void cleanup(ServerPlayer p) {}
            @Override public BlockPos getMachinePos() { return null; }
            void resolveIfMissing(Supplier<CraftStorageEndpoint> r) { resolveStorageEndpointIfMissing(r); }
            CraftStorageEndpoint endpoint() { return storageEndpoint(); }
        }
    }

    @Nested class SummoningRitualTerminalTest extends BootstrapTest {
        @ParameterizedTest @CsvSource({"false,false", "false,true", "true,false", "true,true"})
        void altarPreparationComposesWithoutClaimingWorldOutputs(boolean alreadyStocked, boolean itemOutput) {
            ModType t = ModType.findById("summoning_rituals");
            if (t == null) t = BatchDelegateRegistry.register("summoning_rituals", new String[0], new String[0], new String[0], SummoningRitualAltarBatchDelegate::new);
            List<ScaledIngredientSpec> specs = alreadyStocked ? List.of() : List.of(
                    ScaledIngredientSpec.of(new IngredientSpec(Ingredient.of(Items.STICK), 1, DemandRole.CATALYST), 1),
                    ScaledIngredientSpec.of(new IngredientSpec(Ingredient.of(Items.DIAMOND), 1), 6));
            Map<StackKey, Long> stock = alreadyStocked ? Map.of() : Map.of(new StackKey(Items.STICK, null), 1L, new StackKey(Items.DIAMOND, null), 6L);
            var alloc = DirectMaterialAllocator.allocateScaledSingleVariant(specs, stock); assertTrue(alloc.feasible());
            ResourceLocation rid = id("altar"); var step = new ResolutionStep(rid, t, rid, List.of(), List.of(), false, 6);
            ServerLevel lvl = mock(ServerLevel.class); when(lvl.getRecipeManager()).thenReturn(mock(RecipeManager.class));
            CraftPlanGraph g = CraftTerminalSteps.composeEquivalentTerminalGraph(CraftIngredientPlanMath.directTerminalInputGraph(specs, alloc), step, itemOutput ? new ItemStack(Items.EMERALD) : ItemStack.EMPTY, lvl);
            assertEquals(1, g.nodes().size()); assertEquals(6, g.nodes().get(0).executions()); assertEquals(alreadyStocked ? 0 : 2, g.nodes().get(0).inputs().size());
            assertTrue(g.nodes().get(0).outputs().isEmpty()); assertTrue(g.rootDemands().isEmpty());
            assertNull(ExecutionEquivalence.projectFlatSteps(g).get(0).productionTarget());
            assertTrue(ExecutionEquivalence.compare(g, List.of(step)).equivalent());
        }
    }
}
