package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.crafting.CraftingResolver.ResolutionStep;
import com.huanghuang.rsintegration.crafting.CraftingResolver.StackKey;
import com.huanghuang.rsintegration.crafting.DirectMaterialAllocator;
import com.huanghuang.rsintegration.crafting.ExecutionEquivalence;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.IngredientSpec;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.availability.MaterialAvailability;
import com.huanghuang.rsintegration.crafting.availability.RecipeAvailabilityKey;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Origin;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext.ReservedMaterial;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.DemandRole;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.mods.summoningrituals.SummoningRitualAltarBatchDelegate;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import io.netty.buffer.Unpooled;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class CraftingBatchConsolidatedTest3 {
    @Nested
    class OperationStartContextTest extends BootstrapTest {
        @Test
        void reorderedReservationsPlaceEachRoleInItsDeclaredSparseSlot() {
            var iron = new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1);
            var plan = new MaterialPlan(List.of(
                    new MaterialPlan.Entry("tip", iron, MaterialPlan.Allocation.SUPPLEMENTAL, 4),
                    new MaterialPlan.Entry("base", iron, MaterialPlan.Allocation.GRAPH, 0)));
            ItemStack tip = new ItemStack(Items.IRON_INGOT);
            tip.getOrCreateTag().putString("variant", "polished");
            var context = new OperationStartContext(mock(ServerPlayer.class), ExtractionLedger.external(),
                    OperationStartContext.MaterialOwnership.CHAIN_RESERVED, plan,
                    List.of(new ReservedMaterial("base", new ItemStack(Items.IRON_INGOT)),
                            new ReservedMaterial("tip", tip)), null, null);
            var placed = context.inputSlots();
            assertEquals(Items.IRON_INGOT, placed.get(0).getItem());
            assertNull(placed.get(0).getTag());
            assertEquals("polished", placed.get(4).getTag().getString("variant"));
            assertEquals(ItemStack.EMPTY, placed.get(1));
        }

        @Test
        void sameInputFromTwoSourcesFillsOneSlotAndDebitsEachSourceExactlyOnce() {
            var iron = new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 3);
            var pool = new CountedOperationMaterials.Pool()
                    .add(Origin.PRODUCER, new ItemStack(Items.IRON_INGOT), 1)
                    .add(Origin.INITIAL, new ItemStack(Items.IRON_INGOT), 2);
            var plan = new MaterialPlan(List.of(new MaterialPlan.Entry("base", iron, MaterialPlan.Allocation.GRAPH, 4)));
            var counted = new CountedOperationMaterials.Builder(1, 1).add(plan.entries().get(0), pool).build();
            var context = OperationStartContext.chainReserved(mock(ServerPlayer.class), ExtractionLedger.external(),
                    plan, counted.batchMaterials(0, 0, 1), null);
            assertEquals(3, context.inputSlots().get(4).getCount());
            assertEquals(1, counted.materials(Origin.PRODUCER, 0, 1).get(0).getCount());
            assertEquals(2, counted.materials(Origin.INITIAL, 0, 1).get(0).getCount());
        }

        @Test
        void legacyContextsHaveNoFabricatedOperationIdentity() {
            ServerPlayer player = mock(ServerPlayer.class);
            OperationStartContext context = new OperationStartContext(
                    player,
                    ExtractionLedger.external(),
                    OperationStartContext.MaterialOwnership.CHAIN_RESERVED,
                    MaterialPlan.none(),
                    List.of(),
                    InputBufferPlan.none(),
                    null
            );

            assertNull(context.transactionId());
            assertNull(context.operationId());
            assertEquals(1, context.attempt());
        }

        @Test
        void operationIdentityRequiresBothIdsAndPositiveAttempt() {
            ServerPlayer player = mock(ServerPlayer.class);
            OperationStartContext context = new OperationStartContext(
                    player,
                    ExtractionLedger.external(),
                    OperationStartContext.MaterialOwnership.CHAIN_RESERVED,
                    MaterialPlan.none(),
                    List.of(),
                    InputBufferPlan.none(),
                    null
            );
            UUID transactionId = UUID.randomUUID();
            UUID operationId = UUID.randomUUID();

            OperationStartContext identified =
                    context.withOperationIdentity(transactionId, operationId, 2);

            assertEquals(transactionId, identified.transactionId());
            assertEquals(operationId, identified.operationId());
            assertEquals(2, identified.attempt());
            assertThrows(IllegalArgumentException.class,
                    () -> context.withOperationIdentity(
                            transactionId, operationId, 0));
            assertThrows(IllegalArgumentException.class, () ->
                    new OperationStartContext(
                            player,
                            ExtractionLedger.external(),
                            OperationStartContext.MaterialOwnership.CHAIN_RESERVED,
                            MaterialPlan.none(),
                            List.of(),
                            InputBufferPlan.none(),
                            null,
                            transactionId,
                            null,
                            1
                    ));
        }
    }

    @Nested
    class ParallelBatchSizingTest {

        @Test
        void physicalBatchIsBoundedByRequestAndCapacity() {
            assertEquals(8, ParallelBatchSizing.boundedBatch(8, 8));
            assertEquals(8, ParallelBatchSizing.boundedBatch(64, 8));
            assertEquals(3, ParallelBatchSizing.boundedBatch(3, 8));
            assertEquals(1, ParallelBatchSizing.boundedBatch(0, 8));
            assertEquals(1, ParallelBatchSizing.boundedBatch(8, 0));
        }

        @Test
        void operationsAreEvenlySharedWithoutExceedingPhysicalCapacity() {
            assertEquals(6, ParallelBatchSizing.boundedEvenShare(17, 3, 8));
            assertEquals(8, ParallelBatchSizing.boundedEvenShare(17, 1, 8));
            assertEquals(1, ParallelBatchSizing.boundedEvenShare(2, 3, 8));
            assertEquals(1, ParallelBatchSizing.boundedEvenShare(17, 0, 8));
            assertEquals(1, ParallelBatchSizing.boundedEvenShare(17, 3, 0));
            assertEquals(Integer.MAX_VALUE,
                    ParallelBatchSizing.boundedEvenShare(Integer.MAX_VALUE, 1, Integer.MAX_VALUE));
        }

        @Test
        void multipliedCountsSaturateInsteadOfOverflowing() {
            assertEquals(24, ParallelBatchSizing.multipliedCount(8, 3));
            assertEquals(0, ParallelBatchSizing.multipliedCount(8, 0));
            assertEquals(Integer.MAX_VALUE,
                    ParallelBatchSizing.multipliedCount(Integer.MAX_VALUE, 2));
        }
    }

    @Nested
    class PlanResultGateTest {
        @Test
        void acceptsOnlyOneTerminalResult() {
            PlanResultGate gate = new PlanResultGate();

            assertTrue(gate.tryEnterTerminal());
            assertFalse(gate.tryEnterTerminal());
            assertTrue(gate.isTerminal());
        }

        @Test
        void rejectsStaleGenerationBeforeItCanConsumeTheGate() {
            PlanResultGate gate = new PlanResultGate(42L, 100L);

            assertFalse(gate.tryEnterTerminal(41L));
            assertFalse(gate.isTerminal());
            assertTrue(gate.tryEnterTerminal(42L));
            assertFalse(gate.tryEnterTerminal(42L));
        }

        @Test
        void expirationAndCancellationAreTerminalLifecycleOperations() {
            PlanResultGate expired = new PlanResultGate(7L, 100L);
            assertTrue(expired.expired(200L, 100L));

            PlanResultGate cancelled = new PlanResultGate(7L, 100L);
            cancelled.cancel();
            assertFalse(cancelled.tryEnterTerminal(7L));
        }
    }

    @Nested
    class PreparationMessageScopeTest {

        @Test
        void nestedScopeRestoresPreviousState() {
            assertFalse(PreparationMessageScope.isSilent());
            PreparationMessageScope.callSilently(() -> {
                assertTrue(PreparationMessageScope.isSilent());
                PreparationMessageScope.callSilently(() -> {
                    assertTrue(PreparationMessageScope.isSilent());
                    return null;
                });
                assertTrue(PreparationMessageScope.isSilent());
                return null;
            });
            assertFalse(PreparationMessageScope.isSilent());
        }

        @Test
        void exceptionCannotLeakSilentState() {
            assertThrows(IllegalStateException.class, () ->
                    PreparationMessageScope.callSilently(() -> {
                        throw new IllegalStateException("test");
                    }));
            assertFalse(PreparationMessageScope.isSilent());
        }
    }

    @Nested
    class PreviewBindingCaptureTest {
        @Test
        void wideCaptureCarriesCandidateAndBindingStateAcrossSlices() {
            Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
            for (int index = 0; index < 96; index++) {
                MaterialRef output = new MaterialRef(ResourceLocation.parse("test:output_" + index), "");
                recipes.put(output, List.of(candidate(index, output, false), candidate(index, output, true)));
            }
            AtomicInteger runtimeCalls = new AtomicInteger();
            AtomicInteger machineCalls = new AtomicInteger();
            var capture = new PreviewBindingCapture(new ImmutableRecipeGraph(recipes), node -> {
                runtimeCalls.incrementAndGet();
                return !node.recipeId().getPath().startsWith("disabled_");
            }, node -> {
                machineCalls.incrementAndGet();
                int route = Integer.parseInt(node.modTypeId());
                return route != 47;
            });

            int slices = 0;
            while (true) {
                AtomicInteger budget = new AtomicInteger(5);
                int before = runtimeCalls.get();
                boolean done = capture.advance(() -> budget.getAndDecrement() > 0);
                assertTrue(runtimeCalls.get() - before <= 5);
                slices++;
                if (done) break;
                if (slices == 1) assertThrows(IllegalStateException.class, capture::result);
                assertTrue(slices < 96);
            }
            var result = capture.result();
            assertEquals(192, runtimeCalls.get());
            assertEquals(96, machineCalls.get());
            assertEquals(94, result.graph().recipesById().size());
            assertEquals(Set.of(ResourceLocation.parse("test:output_47"), ResourceLocation.parse("test:output_95")),
                    result.blockedOutputIds());
            assertTrue(result.graph().recipesById().keySet().stream().noneMatch(id -> id.getPath().startsWith("disabled_")));
        }

        private static RecipeNode candidate(int index, MaterialRef output, boolean enabled) {
            return new RecipeNode(ResourceLocation.parse("test:" + (enabled ? "enabled_" : "disabled_") + index),
                    output, 1, List.of(), Integer.toString(index % 48), ResourceLocation.parse("test:binding"));
        }
    }

    @Nested
    class RecipeAvailabilityCheckerTest extends BootstrapTest {
        @Test void repeatedSlotsAndQuantitiesCannotReuseOneItem() {
            var specs = List.of(new IngredientSpec(Ingredient.of(Items.DIAMOND), 2),
                    new IngredientSpec(Ingredient.of(Items.DIAMOND), 1));
            var key = new StackKey(Items.DIAMOND, null);
            assertEquals(MaterialAvailability.MISSING, RecipeAvailabilityChecker.evaluate(specs, Map.of(key, 2)));
            assertEquals(MaterialAvailability.READY, RecipeAvailabilityChecker.evaluate(specs, Map.of(key, 3)));
        }

        @Test void alternativesDoNotStealSpecificInputs() {
            var specs = List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT, Items.GOLD_INGOT), 1),
                    new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1));
            assertEquals(MaterialAvailability.READY, RecipeAvailabilityChecker.evaluate(specs,
                    Map.of(new StackKey(Items.IRON_INGOT, null), 1, new StackKey(Items.GOLD_INGOT, null), 1)));
        }

        @Test void preservesNbtAndUnknownInputs() {
            ItemStack required = new ItemStack(Items.ENCHANTED_BOOK);
            required.getOrCreateTag().putInt("level", 2);
            var specs = List.of(new IngredientSpec(StrictNBTIngredient.of(required), 1));
            assertEquals(MaterialAvailability.MISSING, RecipeAvailabilityChecker.evaluate(specs,
                    Map.of(new StackKey(Items.ENCHANTED_BOOK, null), 1)));
            assertEquals(MaterialAvailability.UNKNOWN, RecipeAvailabilityChecker.evaluate(null, Map.of()));
            assertEquals(MaterialAvailability.UNKNOWN, RecipeAvailabilityChecker.evaluate(List.of(), Map.of()));
        }

        @Test void packetsPreserveVariantMachineAndRequestTicket() {
            ItemStack output = new ItemStack(Items.ENCHANTED_BOOK);
            output.getOrCreateTag().putInt("level", 2);
            var key = RecipeAvailabilityKey.of(new ResourceLocation("test", "recipe"),
                    new ResourceLocation("minecraft", "overworld"), new BlockPos(1, 2, 3),
                    new ItemStack(Items.BOOK), output);
            FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                var request = new RecipeAvailabilityRequestPacket(key, 123);
                request.encode(buf);
                assertEquals(request, RecipeAvailabilityRequestPacket.decode(buf));
                buf.clear();
                var response = new RecipeAvailabilityResultPacket(key, 123, MaterialAvailability.READY);
                response.encode(buf);
                assertEquals(response, RecipeAvailabilityResultPacket.decode(buf));
            } finally { buf.release(); }
        }
    }

    @Nested
    class RepeatedCraftingOutputAccumulatorTest extends BootstrapTest {

        @Test
        void emptyLaterOutputCannotReusePreviousIteration() {
            RepeatedCraftingOutputAccumulator outputs = new RepeatedCraftingOutputAccumulator();

            assertTrue(outputs.add(new ItemStack(Items.DIAMOND, 1)));
            assertFalse(outputs.add(ItemStack.EMPTY));
            assertEquals(1, outputs.result().getCount());
        }

        @Test
        void identicalOutputsAreSummedAcrossIterations() {
            RepeatedCraftingOutputAccumulator outputs = new RepeatedCraftingOutputAccumulator();

            assertTrue(outputs.add(new ItemStack(Items.DIAMOND, 2)));
            assertTrue(outputs.add(new ItemStack(Items.DIAMOND, 3)));

            assertEquals(5, outputs.result().getCount());
        }

        @Test
        void differentNbtVariantsCannotBeFlattenedIntoOneResult() {
            RepeatedCraftingOutputAccumulator outputs = new RepeatedCraftingOutputAccumulator();
            ItemStack first = taggedDiamond("first");
            ItemStack second = taggedDiamond("second");

            assertTrue(outputs.add(first));
            assertFalse(outputs.add(second));
            assertEquals("first", outputs.result().getTag().getString("variant"));
        }

        private static ItemStack taggedDiamond(String variant) {
            ItemStack stack = new ItemStack(Items.DIAMOND);
            CompoundTag tag = new CompoundTag();
            tag.putString("variant", variant);
            stack.setTag(tag);
            return stack;
        }
    }

    @Nested
    class ScaledIngredientPlanTest extends BootstrapTest {
        @Test
        void scaledDemandKeepsAggregateAboveIntegerMaximum() {
            long executions = (long) Integer.MAX_VALUE + 5L;

            List<ScaledIngredientSpec> scaled = CraftIngredientPlanMath.scaleIngredientSpecs(
                    List.of(new IngredientSpec(Ingredient.of(Items.DIAMOND), 2)), executions);

            assertEquals(2L * executions, scaled.get(0).count());
        }

        @Test
        void directAllocationUsesTheLongAggregateWithoutTruncation() {
            long amount = (long) Integer.MAX_VALUE + 5L;
            StackKey diamond = new StackKey(Items.DIAMOND, null);
            ScaledIngredientSpec demand = new ScaledIngredientSpec(
                    Ingredient.of(Items.DIAMOND), amount, InputConsumption.consumed());

            DirectMaterialAllocator.Result result =
                    DirectMaterialAllocator.allocateScaled(List.of(demand), Map.of(diamond, amount));

            assertTrue(result.feasible());
            assertEquals(amount, result.allocations().get(0).count());
        }
    }

    @Nested
    class StorageEndpointSelectionTest {

        @Test
        void chainSelectedEndpointCannotBeClearedByMachinePreparation() {
            TestDelegate delegate = new TestDelegate();
            CraftStorageEndpoint selected = () -> null;
            delegate.setStorageEndpoint(selected);
            AtomicBoolean resolved = new AtomicBoolean();

            delegate.resolveIfMissing(() -> {
                resolved.set(true);
                return null;
            });

            assertSame(selected, delegate.endpoint());
            assertFalse(resolved.get());
        }

        @Test
        void missingEndpointCanStillBeResolvedByMachinePreparation() {
            TestDelegate delegate = new TestDelegate();
            CraftStorageEndpoint resolvedEndpoint = () -> null;
            AtomicBoolean resolved = new AtomicBoolean();

            delegate.resolveIfMissing(() -> {
                resolved.set(true);
                return resolvedEndpoint;
            });

            assertTrue(resolved.get());
            assertSame(resolvedEndpoint, delegate.endpoint());
        }

        private static final class TestDelegate extends AbstractBatchDelegate {
            @Override
            public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                           ResourceLocation dimension, BlockPos position) {
                return true;
            }

            @Override public OperationOutputSource outputSource() {
                return OperationOutputSource.single(player -> ItemStack.EMPTY, outputContract());
            }

            @Override
            public void cleanup(ServerPlayer player) {
            }

            @Override
            public BlockPos getMachinePos() {
                return null;
            }

            void resolveIfMissing(Supplier<CraftStorageEndpoint> resolver) {
                resolveStorageEndpointIfMissing(resolver);
            }

            CraftStorageEndpoint endpoint() {
                return storageEndpoint();
            }
        }
    }

    @Nested
    class SummoningRitualTerminalTest extends BootstrapTest {
        @ParameterizedTest
        @CsvSource({"false,false", "false,true", "true,false", "true,true"})
        void altarPreparationComposesWithoutClaimingWorldOutputs(
                boolean alreadyStocked, boolean itemOutput) {
            ModType type = ModType.findById("summoning_rituals");
            if (type == null) {
                type = ModType.register("summoning_rituals", new String[0], new String[0],
                        new String[0], SummoningRitualAltarBatchDelegate::new);
            }
            List<ScaledIngredientSpec> specs = alreadyStocked ? List.of() : List.of(
                    ScaledIngredientSpec.of(new IngredientSpec(
                            Ingredient.of(Items.STICK), 1, DemandRole.CATALYST), 1),
                    ScaledIngredientSpec.of(new IngredientSpec(Ingredient.of(Items.DIAMOND), 1), 6));
            Map<StackKey, Long> stock = alreadyStocked ? Map.of()
                    : Map.of(new StackKey(Items.STICK, null), 1L,
                            new StackKey(Items.DIAMOND, null), 6L);
            var allocation = DirectMaterialAllocator.allocateScaledSingleVariant(specs, stock);
            assertTrue(allocation.feasible());
            CraftPlanGraph inputs = CraftIngredientPlanMath.directTerminalInputGraph(specs, allocation);
            ResourceLocation recipeId = new ResourceLocation("test", "altar");
            ResolutionStep step = new ResolutionStep(
                    recipeId, type, recipeId, List.of(), List.of(), false, 6);
            ItemStack output = itemOutput ? new ItemStack(Items.EMERALD) : ItemStack.EMPTY;
            ServerLevel level = mock(ServerLevel.class);
            when(level.getRecipeManager()).thenReturn(mock(RecipeManager.class));

            CraftPlanGraph graph = CraftTerminalSteps.composeEquivalentTerminalGraph(
                    inputs, step, output, level);

            assertEquals(1, graph.nodes().size());
            assertEquals(6, graph.nodes().get(0).executions());
            assertEquals(alreadyStocked ? 0 : 2, graph.nodes().get(0).inputs().size());
            assertTrue(graph.nodes().get(0).outputs().isEmpty());
            assertTrue(graph.rootDemands().isEmpty());
            assertNull(ExecutionEquivalence.projectFlatSteps(graph).get(0).productionTarget());
            assertTrue(ExecutionEquivalence.compare(graph, List.of(step)).equivalent());
        }
    }

}
