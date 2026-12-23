package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.*;
import com.huanghuang.rsintegration.crafting.plan.client.RecipeCandidateRules;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.*;
import com.huanghuang.rsintegration.crafting.recipe.ops.DirectMaterialAllocator;
import com.huanghuang.rsintegration.crafting.service.*;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeModel;
import com.huanghuang.rsintegration.mods.farmersdelight.CuttingBoardRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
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
import vectorwing.farmersdelight.common.crafting.CuttingBoardRecipe;
import vectorwing.farmersdelight.common.crafting.ingredient.ChanceResult;
import vectorwing.farmersdelight.common.crafting.ingredient.ToolActionIngredient;

import java.util.*;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CraftingBatchConsolidatedTest2 {
    @Nested class GenericBatchDelegateTest extends BootstrapTest {
        @Test void collectAllResultsDrainsPrimaryAndRecipeRemaindersTogether() {
            var d = new GenericBatchDelegate(); RsiTestKit.setField(d, "pendingResult", new ItemStack(Items.DIAMOND, 2));
            List<ItemStack> sec = RsiTestKit.getField(d, "pendingSecondary");
            sec.add(new ItemStack(Items.BUCKET)); sec.add(new ItemStack(Items.STICK, 3));
            var res = d.outputSource().collectFinal(null).stacks();
            assertEquals(3, res.size()); assertEquals(2, res.get(0).getCount()); assertEquals(Items.DIAMOND, res.get(0).getItem());
            assertEquals(Items.BUCKET, res.get(1).getItem()); assertEquals(3, res.get(2).getCount()); assertEquals(Items.STICK, res.get(2).getItem());
            assertTrue(d.outputSource().collectFinal(null).stacks().isEmpty());
        }

        @Test void repeatedCraftingReusesCatalystAndReturnsItOnlyOnce() {
            var d = new GenericBatchDelegate();
            var specs = List.of(new IngredientSpec(Ingredient.of(Items.SHEARS), 1, DemandRole.CATALYST), new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1, DemandRole.CONSUMED));
            assertTrue(d.captureRepeatedCraftingOutputs(new ReusableCatalystRecipe(), specs, List.of(new ItemStack(Items.SHEARS), new ItemStack(Items.IRON_INGOT, 3)), 3, RegistryAccess.EMPTY));
            var res = d.outputSource().collectFinal(null).stacks();
            assertEquals(2, res.size()); assertEquals(Items.DIAMOND, res.get(0).getItem()); assertEquals(3, res.get(0).getCount());
            assertEquals(Items.SHEARS, res.get(1).getItem()); assertEquals(1, res.get(1).getCount());
        }

        @Test void repeatedCraftingFeedsAStatefulCatalystRemainderForward() {
            var d = new GenericBatchDelegate();
            var specs = List.of(new IngredientSpec(Ingredient.of(Items.SHEARS), 1, DemandRole.CATALYST), new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1, DemandRole.CONSUMED));
            ItemStack cat = new ItemStack(Items.SHEARS); cat.getOrCreateTag().putInt("uses", 0);
            assertTrue(d.captureRepeatedCraftingOutputs(new StatefulCatalystRecipe(), specs, List.of(cat, new ItemStack(Items.IRON_INGOT, 3)), 3, RegistryAccess.EMPTY));
            var res = d.outputSource().collectFinal(null).stacks();
            assertEquals(2, res.size()); assertEquals(3, res.get(0).getCount()); assertEquals(Items.SHEARS, res.get(1).getItem());
            assertEquals(3, res.get(1).getTag().getInt("uses"));
        }

        private static class ReusableCatalystRecipe extends ShapelessRecipe {
            ReusableCatalystRecipe() { super(id("reusable_catalyst_batch"), "", CraftingBookCategory.MISC, new ItemStack(Items.DIAMOND), NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.SHEARS), Ingredient.of(Items.IRON_INGOT))); }
            @Override public NonNullList<ItemStack> getRemainingItems(CraftingContainer c) {
                var rems = NonNullList.withSize(c.getContainerSize(), ItemStack.EMPTY);
                for (int i = 0; i < c.getContainerSize(); i++) if (c.getItem(i).is(Items.SHEARS)) rems.set(i, c.getItem(i).copyWithCount(1));
                return rems;
            }
        }
        private static final class StatefulCatalystRecipe extends ReusableCatalystRecipe {
            @Override public NonNullList<ItemStack> getRemainingItems(CraftingContainer c) {
                var rems = super.getRemainingItems(c);
                for (var r : rems) if (r.is(Items.SHEARS)) r.getOrCreateTag().putInt("uses", r.getOrCreateTag().getInt("uses") + 1);
                return rems;
            }
        }
    }

    @Nested class InstantBatchDelegateTest extends BootstrapTest {
        @Test void sharesBoundedFlatGraphAndParallelSizing() {
            var d = new TestDelegate(8);
            assertEquals(8, d.prepareFlatBatch(100)); assertEquals(8, d.cur());
            assertEquals(8, d.preferredParallelBatchSize(100, 10)); d.prepareGraphBatch(100); assertEquals(8, d.cur());
        }
        @Test void disabledModeFallsBackToSingleExecution() {
            var d = new TestDelegate(8); d.enabled = false;
            assertEquals(1, d.prepareFlatBatch(100)); d.prepareGraphBatch(100); assertEquals(1, d.cur());
            assertEquals(1, d.preferredParallelBatchSize(100, 4));
        }
        @Test void scaledCopiesSaturateAndResetReturnsToSingleExecution() {
            var d = new TestDelegate(64); d.prepareFlatBatch(64);
            assertEquals(512, d.scale(new ItemStack(Items.STONE, 8), 64).getCount());
            assertEquals(Integer.MAX_VALUE, d.scaleN(Integer.MAX_VALUE, 2));
            d.resetInstantBatch(); assertEquals(1, d.cur());
        }
        private static final class TestDelegate extends InstantBatchDelegate {
            final int cap; boolean enabled = true; TestDelegate(int c) { cap = c; }
            int cur() { return preparedExecutions(); }
            ItemStack scale(ItemStack s, int e) { return scaledCopy(s, e); }
            int scaleN(int c, int e) { return scaledCount(c, e); }
            @Override protected boolean supportsInstantBatch() { return enabled; }
            @Override protected int instantBatchCapacity() { return cap; }
            @Override public BlockPos getMachinePos() { return BlockPos.ZERO; }
            @Override public boolean validateAndInit(ServerPlayer p, ResourceLocation r, ResourceLocation d, BlockPos pos) { return true; }
            @Override protected boolean isMachineCraftFinished(ServerLevel l, BlockEntity be) { return true; }
            @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(p -> ItemStack.EMPTY, outputContract()); }
            @Override public void cleanup(ServerPlayer p) {}
        }
    }

    @Nested class MachineSlotExtractionTest extends BootstrapTest {
        @Test void preservesItemsWhenExtractionStopsAndDoesNotTouchAnotherSlot() {
            var inv = new ItemStackHandler(2) {
                @Override public ItemStack extractItem(int s, int amt, boolean sim) { return s == 0 && getStackInSlot(s).getCount() <= 2 ? ItemStack.EMPTY : super.extractItem(s, amt, sim); }
            };
            ItemStack out = new ItemStack(Items.MUSHROOM_STEW, 3); out.getOrCreateTag().putString("source", "machine");
            inv.setStackInSlot(0, out.copy()); inv.setStackInSlot(1, new ItemStack(Items.COAL, 4));
            var ext = MachineSlotExtraction.extractVisibleContents(inv, 0);
            assertEquals(1, ext.size()); assertTrue(ItemStack.matches(out.copyWithCount(1), ext.get(0)));
            assertTrue(ItemStack.matches(out.copyWithCount(2), inv.getStackInSlot(0)));
            assertTrue(ItemStack.matches(new ItemStack(Items.COAL, 4), inv.getStackInSlot(1)));
        }
    }

    @Nested class MaterialPlanTest extends BootstrapTest {
        @Test void terminalCuttingPrefixKeepsAnUnbreakableToolForThreeHundredOperations() {
            ItemStack pick = new ItemStack(Items.IRON_PICKAXE); pick.getOrCreateTag().putBoolean("Unbreakable", true);
            var stock = Map.of(StackKey.of(pick, true), 1L);
            var pre = CraftTerminalSteps.prefixInputs(List.of(new ScaledIngredientSpec(Ingredient.of(Items.IRON_PICKAXE), 1L, InputConsumption.durability(1L))), 300, stock);
            var dem = CraftIngredientPlanMath.directTerminalInputGraph(pre, DirectMaterialAllocator.allocateScaled(pre, stock)).rootDemands().get(0);
            assertEquals(DemandRole.DURABILITY, dem.role()); assertEquals(1L, dem.quantity()); assertEquals(0L, dem.unresolvedQuantity());
            assertTrue(ItemStack.isSameItemSameTags(pick, dem.allocations().get(0).material().toStack(1)));
        }
        @Test void separatesGraphAndSupplementalEntriesWithoutLosingSlots() {
            var p = new MaterialPlan(List.of(
                    new MaterialPlan.Entry("ore", new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 2, DemandRole.CONSUMED), MaterialPlan.Allocation.GRAPH, 0),
                    new MaterialPlan.Entry("catalyst", new IngredientSpec(Ingredient.of(Items.BUCKET), 1, DemandRole.CATALYST), MaterialPlan.Allocation.SUPPLEMENTAL, 5)));
            assertEquals(List.of("ore"), p.graphEntries().stream().map(MaterialPlan.Entry::id).toList());
            assertEquals(List.of("catalyst"), p.supplementalEntries().stream().map(MaterialPlan.Entry::id).toList());
            assertEquals(List.of("catalyst"), p.reusableEntries().stream().map(MaterialPlan.Entry::id).toList());
            assertEquals(List.of(2, 1), p.entries().stream().map(e -> e.spec().count()).toList());
        }
        @Test void graphSlotDeclarationNamesEachInput() {
            var p = MaterialPlan.graphSlots(List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1), new IngredientSpec(Ingredient.of(Items.BUCKET), 1, DemandRole.CATALYST)));
            assertEquals(List.of("slot:0", "slot:1"), p.entries().stream().map(MaterialPlan.Entry::id).toList());
            assertEquals(List.of(false, true), p.entries().stream().map(MaterialPlan.Entry::reusable).toList());
            assertEquals(List.of(0, 1), p.entries().stream().map(MaterialPlan.Entry::inputSlot).toList());
        }
        @Test void rejectsDuplicateMaterialIdentityOrSlot() {
            var s = new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1);
            assertThrows(IllegalArgumentException.class, () -> new MaterialPlan(List.of(new MaterialPlan.Entry("same", s, MaterialPlan.Allocation.GRAPH, 0), new MaterialPlan.Entry("same", s, MaterialPlan.Allocation.GRAPH, 1))));
            assertThrows(IllegalArgumentException.class, () -> new MaterialPlan(List.of(new MaterialPlan.Entry("base", s, MaterialPlan.Allocation.GRAPH, 0), new MaterialPlan.Entry("tip", s, MaterialPlan.Allocation.SUPPLEMENTAL, 0))));
        }
    }

    @Nested class MaterialRecipeOptionsTest extends BootstrapTest {
        private static ImmutableRecipeGraph producers(ResourceLocation recipeId, ItemStack output) {
            var material = ImmutableRecipeGraphProjector.material(output, true);
            return new ImmutableRecipeGraph(Map.of(material,
                    List.of(new RecipeNode(recipeId, material, output.getCount(), List.of()))));
        }

        private static ShapelessRecipe recipe(String p, ItemStack o) { return new ShapelessRecipe(id(p), "", CraftingBookCategory.MISC, o, NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.IRON_NUGGET))); }
        private static PlanGraphView stockGraph(ItemStack m) {
            return new PlanGraphView(1, List.of(), List.of(), List.of(new PlanGraphView.RootView(m, 4, 0, List.of(new PlanGraphView.RootEdgeView(new PlanGraphView.SourceView(true, -1, -1), m, 4)))), List.of(), List.of());
        }

        @Test void stockOnlyGraphOffersAvailableProducersWithoutAddingExecutionSteps() {
            ItemStack ing = new ItemStack(Items.IRON_INGOT); var r = recipe("iron_ingot_from_nuggets", ing); var g = stockGraph(ing);
            var graph = producers(r.getId(), ing);
            var terminalOnly = recipe("random_iron", ing);
            var idx = Map.of(Items.IRON_INGOT, List.of(
                    new RecipeCatalogEntry(r, ModType.GENERIC, ResourceLocation.parse("minecraft:crafting")),
                    new RecipeCatalogEntry(terminalOnly, ModType.CUSTOM_GUI, id("random_machine"))));
            var en = CraftDisplayMaterials.attachMaterialRecipeOptions(g, graph, idx, RegistryAccess.EMPTY, (c, t) -> true);
            assertEquals(List.of(new PlanGraphView.RecipeOption(r.getId(), "generic")), en.recipeOptions().get(IngredientKey.of(ing)));
            assertTrue(en.nodes().isEmpty()); assertEquals(g.roots(), en.roots());
            assertTrue(CraftDisplayMaterials.attachMaterialRecipeOptions(g, graph, idx, RegistryAccess.EMPTY, (c, t) -> false).recipeOptions().isEmpty());
        }

        @Test void nbtDistinctOutputsCannotBeOfferedAsEachOthersProducer() {
            ItemStack w = new ItemStack(Items.POTION), o = new ItemStack(Items.POTION);
            w.getOrCreateTag().putString("Potion", "minecraft:water"); o.getOrCreateTag().putString("Potion", "minecraft:awkward");
            try (var mods = mockStatic(ModList.class)) {
                mods.when(ModList::get).thenReturn(mock(ModList.class));
                assertTrue(CraftDisplayMaterials.attachMaterialRecipeOptions(stockGraph(w),
                        producers(id("other_potion"), o),
                        Map.of(Items.POTION, List.of(new RecipeCatalogEntry(recipe("other_potion", o), ModType.GENERIC, ResourceLocation.parse("minecraft:crafting")))),
                        RegistryAccess.EMPTY, (c, t) -> true).recipeOptions().isEmpty());
            }
        }

        @Test void stockedAmethystKeepsRealCuttingChoiceAndToolRoleThroughDraftAndWire() {
            ItemStack sh = new ItemStack(Items.AMETHYST_SHARD), pick = new ItemStack(Items.IRON_PICKAXE);
            var specs = List.of(ScaledIngredientSpec.of(new IngredientSpec(Ingredient.of(sh), 4), 4), ScaledIngredientSpec.of(new IngredientSpec(Ingredient.of(pick), 1, DemandRole.DURABILITY), 1));
            var stock = Map.of(StackKey.of(sh, true), 20L, StackKey.of(pick, true), 1L);
            PlanGraphView g = PlanGraphProjection.from(CraftIngredientPlanMath.directTerminalInputGraph(specs, DirectMaterialAllocator.allocateScaled(specs, stock)));
            var cut = new CuttingBoardRecipe(id("farmersdelight:cutting/amethyst_block"), "", Ingredient.of(Items.AMETHYST_BLOCK), new ToolActionIngredient(ToolActions.PICKAXE_DIG),
                    NonNullList.of(ChanceResult.EMPTY, new ChanceResult(sh.copyWithCount(4), 1.0F)), "");
            var h = new CuttingBoardRecipeHandler(); ModType t = mock(ModType.class); when(t.id()).thenReturn("farmersdelight_cutting_board");
            try (var hs = mockStatic(ModRecipeHandlers.class, CALLS_REAL_METHODS)) {
                hs.when(() -> ModRecipeHandlers.claimFor(cut)).thenReturn(new ModRecipeHandlers.Claim(h, List.of(h)));
                g = CraftDisplayMaterials.attachMaterialRecipeOptions(g, producers(cut.getId(), sh),
                        Map.of(Items.AMETHYST_SHARD, List.of(new RecipeCatalogEntry(cut, t, id("farmersdelight:cutting")))),
                        RegistryAccess.EMPTY, (c, m) -> true);
            }
            var term = new PlanStep(id("target"), new ItemStack(Items.DIAMOND), 1, List.of(sh.copyWithCount(4), pick));
            var bill = PlanMaterialSummary.summarize(Map.of(), Map.of(), Map.of(Items.AMETHYST_SHARD, 20L, Items.IRON_PICKAXE, 1L), stock, term.output(), List.of(term), 1, g, false);
            var draft = new PlanResponseDraft(true, "", term.output(), List.of(term), bill.materials(), List.of(), term.recipeId().toString(), null, null, 0, 0, 0, List.of(), 1, null, null, null, 0L, false, false, false, null, Set.of(), Map.of(), null, g);
            var dec = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(draft.toResponse(), 1)).plan();
            var tree = PlanTreeModel.from(dec); var mat = tree.findByKey(IngredientKey.of(sh)); var tool = tree.findByKey(IngredientKey.of(pick));
            assertTrue(bill.feasible()); assertEquals(new PlanResponse.Availability(4, 20), dec.materials().get(IngredientKey.of(sh)));
            assertNotNull(mat); assertNull(mat.step); assertEquals(4, mat.amount);
            assertEquals("farmersdelight_cutting_board", RecipeCandidateRules.optionsFor(mat).get(cut.getId()));
            assertTrue(RecipeCandidateRules.canSelect(mat, cut.getId())); assertEquals(DemandRole.DURABILITY, tool.demandRole);
            assertTrue(dec.graph().nodes().isEmpty());
        }
    }

    @Nested class MonitorProgressCodecTest extends BootstrapTest {
        @Test void fullAndDeltaPreserveSourceIdentityLongQuantitiesNbtAndPartialCycleCoverage() {
            ItemStack cop = new ItemStack(Items.COPPER_INGOT); cop.getOrCreateTag().putString("variant", "exact");
            var n = new NodeProgress(10, NodeState.BLOCKED, "test:consumer", "test", new ItemStack(Items.DIAMOND), 2, 10, 1, "overworld@1,2,3", Reason.NONE, "", false,
                    List.of(new WaitingInput(cop, 9_000_000_000L, 7), new WaitingInput(cop, 2, -1)), true, new MachineCycleProgress(60, 100, 1, 2));
            var snap = new CraftProgressSnapshot(UUID.randomUUID(), 2, Result.RUNNING, Reason.NONE, 0, 1, 1, null, List.of(n));
            var buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                new CraftProgressPacket(snap).encode(buf); assertEquals(n, CraftProgressPacket.decode(buf).snapshot().nodes().get(0)); assertFalse(buf.isReadable());
                buf.clear(); new CraftProgressDeltaPacket(snap.craftId(), 1, snap, List.of(n)).encode(buf);
                assertEquals(n, CraftProgressDeltaPacket.decode(buf).changedNodes().get(0)); assertFalse(buf.isReadable());
                assertEquals(60, n.machineProgress().percent()); assertTrue(CraftProgressPublisher.changedNodes(snap, snap).isEmpty());
            } finally { buf.release(); }
        }

        @Test void rejectsUnboundedWaitListsAndInvalidMachineCounters() {
            var base = new NodeProgress(0, NodeState.RUNNING, "", "", ItemStack.EMPTY, 0, 1, 1, "", Reason.NONE, "", false);
            var buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                buf.writeVarInt(CraftProgressSnapshot.MAX_WAITING_INPUTS + 1);
                assertThrows(DecoderException.class, () -> CraftProgressPacket.readNodeMonitorData(buf, base));
                buf.clear(); buf.writeVarInt(0); buf.writeBoolean(false); buf.writeVarLong(101); buf.writeVarLong(100); buf.writeVarInt(1); buf.writeVarInt(1);
                assertThrows(DecoderException.class, () -> CraftProgressPacket.readNodeMonitorData(buf, base));
                assertFalse(MachineCycleProgress.of(10, 0).known()); assertFalse(MachineCycleProgress.of(101, 100).known());
            } finally { buf.release(); }
        }
    }
}
