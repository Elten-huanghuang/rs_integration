package com.huanghuang.rsintegration.crafting.batch;
import com.huanghuang.rsintegration.crafting.service.CraftDisplayMaterials;
import com.huanghuang.rsintegration.crafting.service.CraftIngredientPlanMath;
import com.huanghuang.rsintegration.crafting.service.CraftTerminalSteps;
import com.huanghuang.rsintegration.crafting.service.InstantBatchDelegate;
import com.huanghuang.rsintegration.crafting.service.MachineSlotExtraction;
import com.huanghuang.rsintegration.crafting.service.PlanGraphProjection;
import com.huanghuang.rsintegration.crafting.service.PlanMaterialSummary;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.recipe.ops.DirectMaterialAllocator;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanResponseDraft;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePacket;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.plan.client.RecipeCandidateRules;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeState;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Reason;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.WaitingInput;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeModel;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.mods.farmersdelight.CuttingBoardRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.ToolActions;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import vectorwing.farmersdelight.common.crafting.CuttingBoardRecipe;
import vectorwing.farmersdelight.common.crafting.ingredient.ChanceResult;
import vectorwing.farmersdelight.common.crafting.ingredient.ToolActionIngredient;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class CraftingBatchConsolidatedTest2 {
    @Nested
    class GenericBatchDelegateTest extends BootstrapTest {

        @Test
        void collectAllResultsDrainsPrimaryAndRecipeRemaindersTogether() throws Exception {
            GenericBatchDelegate delegate = new GenericBatchDelegate();
            setField(delegate, "pendingResult", new ItemStack(Items.DIAMOND, 2));
            pendingSecondary(delegate).add(new ItemStack(Items.BUCKET));
            pendingSecondary(delegate).add(new ItemStack(Items.STICK, 3));

            List<ItemStack> results = delegate.outputSource().collectFinal(null).stacks();

            assertEquals(3, results.size());
            assertEquals(2, results.get(0).getCount());
            assertEquals(Items.DIAMOND, results.get(0).getItem());
            assertEquals(Items.BUCKET, results.get(1).getItem());
            assertEquals(3, results.get(2).getCount());
            assertEquals(Items.STICK, results.get(2).getItem());
            assertTrue(delegate.outputSource().collectFinal(null).stacks().isEmpty());
        }

        @Test
        void repeatedCraftingReusesCatalystAndReturnsItOnlyOnce() {
            GenericBatchDelegate delegate = new GenericBatchDelegate();
            ShapelessRecipe recipe = new ReusableCatalystRecipe();
            List<IngredientSpec> specs = List.of(
                    new IngredientSpec(Ingredient.of(Items.SHEARS), 1, DemandRole.CATALYST),
                    new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1, DemandRole.CONSUMED));
            assertTrue(delegate.captureRepeatedCraftingOutputs(
                    recipe, specs,
                    List.of(new ItemStack(Items.SHEARS), new ItemStack(Items.IRON_INGOT, 3)),
                    3, RegistryAccess.EMPTY));

            List<ItemStack> results = delegate.outputSource().collectFinal(null).stacks();
            assertEquals(2, results.size());
            assertEquals(Items.DIAMOND, results.get(0).getItem());
            assertEquals(3, results.get(0).getCount());
            assertEquals(Items.SHEARS, results.get(1).getItem());
            assertEquals(1, results.get(1).getCount());
        }

        @Test
        void repeatedCraftingFeedsAStatefulCatalystRemainderForward() {
            GenericBatchDelegate delegate = new GenericBatchDelegate();
            ShapelessRecipe recipe = new StatefulCatalystRecipe();
            List<IngredientSpec> specs = List.of(
                    new IngredientSpec(Ingredient.of(Items.SHEARS), 1, DemandRole.CATALYST),
                    new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1, DemandRole.CONSUMED));
            ItemStack catalyst = new ItemStack(Items.SHEARS);
            catalyst.getOrCreateTag().putInt("uses", 0);

            assertTrue(delegate.captureRepeatedCraftingOutputs(
                    recipe, specs,
                    List.of(catalyst, new ItemStack(Items.IRON_INGOT, 3)),
                    3, RegistryAccess.EMPTY));

            List<ItemStack> results = delegate.outputSource().collectFinal(null).stacks();
            assertEquals(2, results.size());
            assertEquals(3, results.get(0).getCount());
            assertEquals(Items.SHEARS, results.get(1).getItem());
            assertEquals(3, results.get(1).getTag().getInt("uses"));
        }

        private static class ReusableCatalystRecipe extends ShapelessRecipe {
            private ReusableCatalystRecipe() {
                super(new ResourceLocation("test", "reusable_catalyst_batch"), "",
                        CraftingBookCategory.MISC, new ItemStack(Items.DIAMOND),
                        NonNullList.of(Ingredient.EMPTY,
                                Ingredient.of(Items.SHEARS), Ingredient.of(Items.IRON_INGOT)));
            }

            @Override
            public NonNullList<ItemStack> getRemainingItems(CraftingContainer container) {
                NonNullList<ItemStack> remainders = NonNullList.withSize(
                        container.getContainerSize(), ItemStack.EMPTY);
                for (int slot = 0; slot < container.getContainerSize(); slot++) {
                    ItemStack input = container.getItem(slot);
                    if (input.is(Items.SHEARS)) {
                        remainders.set(slot, input.copyWithCount(1));
                    }
                }
                return remainders;
            }
        }

        private static final class StatefulCatalystRecipe extends ReusableCatalystRecipe {
            @Override
            public NonNullList<ItemStack> getRemainingItems(CraftingContainer container) {
                NonNullList<ItemStack> remainders = super.getRemainingItems(container);
                for (int slot = 0; slot < remainders.size(); slot++) {
                    ItemStack remainder = remainders.get(slot);
                    if (remainder.is(Items.SHEARS)) {
                        remainder.getOrCreateTag().putInt("uses",
                                remainder.getOrCreateTag().getInt("uses") + 1);
                    }
                }
                return remainders;
            }
        }

        @SuppressWarnings("unchecked")
        private static List<ItemStack> pendingSecondary(GenericBatchDelegate delegate) throws Exception {
            Field field = GenericBatchDelegate.class.getDeclaredField("pendingSecondary");
            field.setAccessible(true);
            return (List<ItemStack>) field.get(delegate);
        }

        private static void setField(GenericBatchDelegate delegate, String name, Object value) throws Exception {
            Field field = GenericBatchDelegate.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(delegate, value);
        }
    }

    @Nested
    class InstantBatchDelegateTest extends BootstrapTest {

        @Test
        void sharesBoundedFlatGraphAndParallelSizing() {
            TestDelegate delegate = new TestDelegate(8);

            assertEquals(8, delegate.prepareFlatBatch(100));
            assertEquals(8, delegate.currentExecutions());
            assertEquals(8, delegate.preferredParallelBatchSize(100, 10));

            delegate.prepareGraphBatch(100);
            assertEquals(8, delegate.currentExecutions());
        }

        @Test
        void disabledModeFallsBackToSingleExecution() {
            TestDelegate delegate = new TestDelegate(8);
            delegate.enabled = false;

            assertEquals(1, delegate.prepareFlatBatch(100));
            delegate.prepareGraphBatch(100);
            assertEquals(1, delegate.currentExecutions());
            assertEquals(1, delegate.preferredParallelBatchSize(100, 4));
        }

        @Test
        void scaledCopiesSaturateAndResetReturnsToSingleExecution() {
            TestDelegate delegate = new TestDelegate(64);
            delegate.prepareFlatBatch(64);

            ItemStack scaled = delegate.scale(new ItemStack(Items.STONE, 8), 64);
            assertEquals(512, scaled.getCount());
            assertEquals(Integer.MAX_VALUE,
                    delegate.scaledCountForTest(Integer.MAX_VALUE, 2));

            delegate.resetInstantBatch();
            assertEquals(1, delegate.currentExecutions());
        }

        private static final class TestDelegate extends InstantBatchDelegate {
            private final int capacity;
            private boolean enabled = true;

            private TestDelegate(int capacity) {
                this.capacity = capacity;
            }

            @Override
            protected boolean supportsInstantBatch() {
                return enabled;
            }

            @Override
            protected int instantBatchCapacity() {
                return capacity;
            }

            private int currentExecutions() {
                return preparedExecutions();
            }

            private ItemStack scale(ItemStack stack, int executions) {
                return scaledCopy(stack, executions);
            }

            private int scaledCountForTest(int count, int executions) {
                return scaledCount(count, executions);
            }

            @Override
            public BlockPos getMachinePos() {
                return BlockPos.ZERO;
            }

            @Override
            public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                           ResourceLocation dim, BlockPos pos) {
                return true;
            }

            @Override
            protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity blockEntity) {
                return true;
            }

            @Override public OperationOutputSource outputSource() {
                return OperationOutputSource.single(player -> ItemStack.EMPTY, outputContract());
            }

            @Override
            public void cleanup(ServerPlayer player) {
            }
        }
    }

    @Nested
    class MachineSlotExtractionTest extends BootstrapTest {
        @Test
        void preservesItemsWhenExtractionStopsAndDoesNotTouchAnotherSlot() {
            ItemStackHandler inventory = new ItemStackHandler(2) {
                @Override
                public ItemStack extractItem(int slot, int amount, boolean simulate) {
                    if (slot == 0 && getStackInSlot(slot).getCount() <= 2) return ItemStack.EMPTY;
                    return super.extractItem(slot, amount, simulate);
                }
            };
            ItemStack output = new ItemStack(Items.MUSHROOM_STEW, 3);
            output.getOrCreateTag().putString("source", "machine");
            inventory.setStackInSlot(0, output.copy());
            inventory.setStackInSlot(1, new ItemStack(Items.COAL, 4));

            var extracted = MachineSlotExtraction.extractVisibleContents(inventory, 0);

            assertEquals(1, extracted.size());
            assertTrue(ItemStack.matches(output.copyWithCount(1), extracted.get(0)));
            assertTrue(ItemStack.matches(output.copyWithCount(2), inventory.getStackInSlot(0)));
            assertTrue(ItemStack.matches(new ItemStack(Items.COAL, 4), inventory.getStackInSlot(1)));
        }
    }

    @Nested
    class MaterialPlanTest extends BootstrapTest {
        @Test
        void terminalCuttingPrefixKeepsAnUnbreakableToolForThreeHundredOperations() {
            ItemStack pickaxe = new ItemStack(Items.IRON_PICKAXE);
            pickaxe.getOrCreateTag().putBoolean("Unbreakable", true);
            var stock = Map.of(StackKey.of(pickaxe, true), 1L);
            var tool = new ScaledIngredientSpec(Ingredient.of(Items.IRON_PICKAXE), 1L,
                    InputConsumption.durability(1L));

            var prefix = CraftTerminalSteps.prefixInputs(List.of(tool), 300, stock);
            var allocation = DirectMaterialAllocator.allocateScaled(prefix, stock);
            var graph = CraftIngredientPlanMath.directTerminalInputGraph(prefix, allocation);
            var demand = graph.rootDemands().get(0);

            assertEquals(DemandRole.DURABILITY, demand.role());
            assertEquals(1L, demand.quantity());
            assertEquals(0L, demand.unresolvedQuantity());
            assertTrue(ItemStack.isSameItemSameTags(pickaxe, demand.allocations().get(0).material().toStack(1)));
        }

        @Test
        void separatesGraphAndSupplementalEntriesWithoutLosingSlots() {
            MaterialPlan plan = new MaterialPlan(List.of(
                    new MaterialPlan.Entry("ore", new IngredientSpec(
                            Ingredient.of(Items.IRON_INGOT), 2, DemandRole.CONSUMED),
                            MaterialPlan.Allocation.GRAPH, 0),
                    new MaterialPlan.Entry("catalyst", new IngredientSpec(
                            Ingredient.of(Items.BUCKET), 1, DemandRole.CATALYST),
                            MaterialPlan.Allocation.SUPPLEMENTAL, 5)));

            assertEquals(List.of("ore"), plan.graphEntries().stream()
                    .map(MaterialPlan.Entry::id).toList());
            assertEquals(List.of("catalyst"), plan.supplementalEntries().stream()
                    .map(MaterialPlan.Entry::id).toList());
            assertEquals(List.of("catalyst"), plan.reusableEntries().stream()
                    .map(MaterialPlan.Entry::id).toList());
            assertEquals(List.of(2, 1), plan.entries().stream().map(MaterialPlan.Entry::spec)
                    .map(IngredientSpec::count).toList());
        }

        @Test
        void graphSlotDeclarationNamesEachInput() {
            MaterialPlan plan = MaterialPlan.graphSlots(List.of(
                    new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1),
                    new IngredientSpec(Ingredient.of(Items.BUCKET), 1, DemandRole.CATALYST)));

            assertEquals(List.of("slot:0", "slot:1"),
                    plan.entries().stream().map(MaterialPlan.Entry::id).toList());
            assertEquals(List.of(false, true), plan.entries().stream()
                    .map(MaterialPlan.Entry::reusable).toList());
            assertEquals(List.of(0, 1), plan.entries().stream()
                    .map(MaterialPlan.Entry::inputSlot).toList());
        }

        @Test
        void rejectsDuplicateMaterialIdentityOrSlot() {
            IngredientSpec spec = new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1);
            assertThrows(IllegalArgumentException.class, () -> new MaterialPlan(List.of(
                    new MaterialPlan.Entry("same", spec, MaterialPlan.Allocation.GRAPH, 0),
                    new MaterialPlan.Entry("same", spec, MaterialPlan.Allocation.GRAPH, 1))));
            assertThrows(IllegalArgumentException.class, () -> new MaterialPlan(List.of(
                    new MaterialPlan.Entry("base", spec, MaterialPlan.Allocation.GRAPH, 0),
                    new MaterialPlan.Entry("tip", spec, MaterialPlan.Allocation.SUPPLEMENTAL, 0))));
        }

    }

    @Nested
    class MaterialRecipeOptionsTest extends BootstrapTest {
        @Test
        void stockOnlyGraphOffersAvailableProducersWithoutAddingExecutionSteps() {
            ItemStack ingot = new ItemStack(Items.IRON_INGOT);
            ShapelessRecipe recipe = recipe("iron_ingot_from_nuggets", ingot);
            PlanGraphView graph = stockGraph(ingot);
            var index = Map.of(Items.IRON_INGOT, List.of(new RecipeCatalogEntry(
                    recipe, ModType.GENERIC, new ResourceLocation("minecraft", "crafting"))));

            PlanGraphView enriched = CraftDisplayMaterials.attachMaterialRecipeOptions(
                    graph, index, RegistryAccess.EMPTY, (candidate, type) -> true);

            assertEquals(List.of(new PlanGraphView.RecipeOption(recipe.getId(), "generic")),
                    enriched.recipeOptions().get(IngredientKey.of(ingot)));
            assertTrue(enriched.nodes().isEmpty());
            assertEquals(graph.roots(), enriched.roots());
            assertTrue(CraftDisplayMaterials.attachMaterialRecipeOptions(
                    graph, index, RegistryAccess.EMPTY, (candidate, type) -> false).recipeOptions().isEmpty());
        }

        @Test
        void nbtDistinctOutputsCannotBeOfferedAsEachOthersProducer() {
            ItemStack wanted = new ItemStack(Items.POTION);
            wanted.getOrCreateTag().putString("Potion", "minecraft:water");
            ItemStack other = new ItemStack(Items.POTION);
            other.getOrCreateTag().putString("Potion", "minecraft:awkward");
            ShapelessRecipe recipe = recipe("other_potion", other);
            try (MockedStatic<ModList> mods = mockStatic(ModList.class)) {
                mods.when(ModList::get).thenReturn(mock(ModList.class));
                PlanGraphView enriched = CraftDisplayMaterials.attachMaterialRecipeOptions(
                        stockGraph(wanted), Map.of(Items.POTION, List.of(new RecipeCatalogEntry(
                                recipe, ModType.GENERIC, new ResourceLocation("minecraft", "crafting")))),
                        RegistryAccess.EMPTY, (candidate, type) -> true);

                assertTrue(enriched.recipeOptions().isEmpty());
            }
        }

        @Test
        void stockedAmethystKeepsRealCuttingChoiceAndToolRoleThroughDraftAndWire() {
            ItemStack shards = new ItemStack(Items.AMETHYST_SHARD);
            ItemStack pickaxe = new ItemStack(Items.IRON_PICKAXE);
            List<ScaledIngredientSpec> specs = List.of(
                    ScaledIngredientSpec.of(new IngredientSpec(Ingredient.of(shards), 4), 4),
                    ScaledIngredientSpec.of(new IngredientSpec(
                            Ingredient.of(pickaxe), 1, DemandRole.DURABILITY), 1));
            Map<StackKey, Long> stock = Map.of(StackKey.of(shards, true), 20L,
                    StackKey.of(pickaxe, true), 1L);
            PlanGraphView graph = PlanGraphProjection.from(CraftIngredientPlanMath.directTerminalInputGraph(
                    specs, DirectMaterialAllocator.allocateScaled(specs, stock)));
            CuttingBoardRecipe cutting = new CuttingBoardRecipe(
                    new ResourceLocation("farmersdelight", "cutting/amethyst_block"), "",
                    Ingredient.of(Items.AMETHYST_BLOCK), new ToolActionIngredient(ToolActions.PICKAXE_DIG),
                    NonNullList.of(ChanceResult.EMPTY,
                            new ChanceResult(shards.copyWithCount(4), 1.0F)), "");
            CuttingBoardRecipeHandler handler = new CuttingBoardRecipeHandler();
            ModType type = mock(ModType.class);
            when(type.id()).thenReturn("farmersdelight_cutting_board");
            try (MockedStatic<ModRecipeHandlers> handlers =
                         mockStatic(ModRecipeHandlers.class, CALLS_REAL_METHODS)) {
                handlers.when(() -> ModRecipeHandlers.claimFor(cutting))
                        .thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
                graph = CraftDisplayMaterials.attachMaterialRecipeOptions(graph,
                        Map.of(Items.AMETHYST_SHARD, List.of(new RecipeCatalogEntry(
                                cutting, type, new ResourceLocation("farmersdelight", "cutting")))),
                        RegistryAccess.EMPTY, (candidate, machineType) -> true);
            }
            PlanStep terminal = new PlanStep(new ResourceLocation("test", "target"),
                    new ItemStack(Items.DIAMOND), 1, List.of(shards.copyWithCount(4), pickaxe));
            var bill = PlanMaterialSummary.summarize(Map.of(), Map.of(),
                    Map.of(Items.AMETHYST_SHARD, 20L, Items.IRON_PICKAXE, 1L),
                    stock, terminal.output(), List.of(terminal), 1, graph, false);
            PlanResponseDraft draft = new PlanResponseDraft(true, "", terminal.output(),
                    List.of(terminal), bill.materials(), List.of(), terminal.recipeId().toString(),
                    null, null, 0, 0, 0, List.of(), 1, null, null, null, 0L,
                    false, false, false, null, Set.of(), Map.of(), null, graph);
            PlanResponse decoded = PlanResponsePacket.decodePayload(
                    PlanResponsePacket.encodePayload(draft.toResponse(), 1)).plan();
            PlanTreeModel tree = PlanTreeModel.from(decoded);
            PlanTreeNode material = tree.findByKey(IngredientKey.of(shards));
            PlanTreeNode tool = tree.findByKey(IngredientKey.of(pickaxe));

            assertTrue(bill.feasible());
            assertEquals(new PlanResponse.Availability(4, 20),
                    decoded.materials().get(IngredientKey.of(shards)));
            assertNotNull(material);
            assertNull(material.step);
            assertEquals(4, material.amount);
            assertEquals("farmersdelight_cutting_board",
                    RecipeCandidateRules.optionsFor(material).get(cutting.getId()));
            assertTrue(RecipeCandidateRules.canSelect(material, cutting.getId()));
            assertEquals(DemandRole.DURABILITY, tool.demandRole);
            assertTrue(decoded.graph().nodes().isEmpty());
        }

        private static ShapelessRecipe recipe(String path, ItemStack output) {
            return new ShapelessRecipe(new ResourceLocation("test", path), "",
                    CraftingBookCategory.MISC, output,
                    NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.IRON_NUGGET)));
        }

        private static PlanGraphView stockGraph(ItemStack material) {
            return new PlanGraphView(1, List.of(), List.of(),
                    List.of(new PlanGraphView.RootView(material, 4, 0, List.of(
                            new PlanGraphView.RootEdgeView(
                                    new PlanGraphView.SourceView(true, -1, -1), material, 4)))),
                    List.of(), List.of());
        }
    }

    @Nested
    class MonitorProgressCodecTest extends BootstrapTest {
        @Test void fullAndDeltaPreserveSourceIdentityLongQuantitiesNbtAndPartialCycleCoverage() {
            var copper = new ItemStack(Items.COPPER_INGOT);
            copper.getOrCreateTag().putString("variant", "exact");
            var node = new NodeProgress(10, NodeState.BLOCKED, "test:consumer", "test", new ItemStack(Items.DIAMOND),
                    2, 10, 1, "overworld@1,2,3", Reason.NONE, "", false,
                    List.of(new WaitingInput(copper, 9_000_000_000L, 7), new WaitingInput(copper, 2, -1)),
                    true, new MachineCycleProgress(60, 100, 1, 2));
            var snapshot = new CraftProgressSnapshot(UUID.randomUUID(), 2, CraftProgressSnapshot.Result.RUNNING,
                    Reason.NONE, 0, 1, 1, null, List.of(node));
            var buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                new CraftProgressPacket(snapshot).encode(buffer);
                assertEquals(node, CraftProgressPacket.decode(buffer).snapshot().nodes().get(0));
                assertFalse(buffer.isReadable());
                buffer.clear();
                new CraftProgressDeltaPacket(snapshot.craftId(), 1, snapshot, List.of(node)).encode(buffer);
                assertEquals(node, CraftProgressDeltaPacket.decode(buffer).changedNodes().get(0));
                assertFalse(buffer.isReadable());
                assertEquals(60, node.machineProgress().percent());
                assertTrue(CraftProgressPublisher.changedNodes(snapshot, snapshot).isEmpty());
            } finally { buffer.release(); }
        }

        @Test void rejectsUnboundedWaitListsAndInvalidMachineCounters() {
            var base = new NodeProgress(0, NodeState.RUNNING, "", "", ItemStack.EMPTY,
                    0, 1, 1, "", Reason.NONE, "", false);
            var buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                buffer.writeVarInt(CraftProgressSnapshot.MAX_WAITING_INPUTS + 1);
                assertThrows(DecoderException.class, () -> CraftProgressPacket.readNodeMonitorData(buffer, base));
                buffer.clear();
                buffer.writeVarInt(0);
                buffer.writeBoolean(false);
                buffer.writeVarLong(101);
                buffer.writeVarLong(100);
                buffer.writeVarInt(1);
                buffer.writeVarInt(1);
                assertThrows(DecoderException.class, () -> CraftProgressPacket.readNodeMonitorData(buffer, base));
                assertFalse(MachineCycleProgress.of(10, 0).known());
                assertFalse(MachineCycleProgress.of(101, 100).known());
            } finally { buffer.release(); }
        }
    }

}
