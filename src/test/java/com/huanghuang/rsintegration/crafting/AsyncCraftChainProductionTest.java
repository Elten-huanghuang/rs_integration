package com.huanghuang.rsintegration.crafting;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.execution.CollectedOutput;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.OutputAccounting;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.NodeOutputAccumulator;
import com.huanghuang.rsintegration.crafting.graph.NodeOutputAccumulator.Publication;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraft.world.item.EnchantedBookItem;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.EnchantmentInstance;
import net.minecraft.world.item.enchantment.Enchantments;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AsyncCraftChainProductionTest extends BootstrapTest {

    @ParameterizedTest
    @CsvSource({
            "false, 1.0, 64, false",
            "true, 1.0, 64, false",
            "false, 0.5, 0, true",
            "true, 0.5, 0, true",
            "false, 1.0, 32, true"
    })
    void monitorDistinguishesInheritedNbtFromUncertainYield(
            boolean dynamicIdentity, double chance, long minimum, boolean uncertain) {
        NodeId nodeId = new NodeId(0);
        MaterialKey material = MaterialKey.of(new ItemStack(Items.GRAY_DYE));
        OutputProbability probability = chance == 1.0 ? OutputProbability.guaranteed()
                : OutputProbability.probabilistic(chance, 16, "test:monitor");
        OutputDeclaration output = OutputDeclaration.item(new OutputPortId(nodeId, 0),
                material, 64, OutputKind.PRIMARY, minimum, 64, probability, dynamicIdentity, null);
        ResourceLocation recipeId = ResourceLocation.parse("test:monitor_output");
        CraftNode node = new CraftNode(nodeId, recipeId, ModType.GENERIC.id(), recipeId,
                64, List.of(), List.of(), false, null, null, List.of(), List.of(output));
        RootDemand root = new RootDemand(Ingredient.of(Items.GRAY_DYE), 64, 0,
                new ItemStack(Items.GRAY_DYE), List.of(new RootAllocation(
                new MaterialSource.ProducerOutput(output.id()), material, 64)));
        CraftPlanGraph graph = new CraftPlanGraph(1, List.of(node), List.of(), List.of(root),
                List.of(), List.of(nodeId));
        AsyncCraftChain chain = new AsyncCraftChain(UUID.randomUUID(), mock(MinecraftServer.class), null, graph);

        var row = chain.monitorMaterialView().rows().get(0);

        assertEquals(material, row.material());
        assertEquals(uncertain, row.uncertain());
        assertEquals(uncertain ? 0L : 64L, row.scheduled());
        assertEquals(0L, row.produced());
    }

    @Test
    void earthHeartTaintStepIsRecognizedBeforeGenericRejection() {
        ResolutionStep taint = mock(ResolutionStep.class);
        when(taint.recipeId()).thenReturn(ResolutionStep.TAINT_EARTH_HEART_STEP);
        assertTrue(AsyncCraftChain.isEarthHeartTaintStep(taint));

        ResolutionStep generic = mock(ResolutionStep.class);
        when(generic.recipeId()).thenReturn(new ResourceLocation("minecraft", "stick"));
        assertFalse(AsyncCraftChain.isEarthHeartTaintStep(generic));
    }

    @Test
    void countsOnlyMatchingRealStacks() {
        var expected = new IBatchDelegate.ExpectedProduction(new ItemStack(Items.IRON_INGOT), 3);
        int actual = AsyncCraftChain.countMatchingProduction(List.of(
                new ItemStack(Items.IRON_INGOT, 2),
                new ItemStack(Items.GOLD_INGOT, 8),
                ItemStack.EMPTY), expected);
        assertEquals(2, actual);
    }

    @Test
    void countsDynamicNbtByItemType() {
        ItemStack actualStack = new ItemStack(Items.IRON_INGOT, 2);
        CompoundTag tag = new CompoundTag();
        tag.putString("runtime", "preserved");
        actualStack.setTag(tag);

        var expected = new IBatchDelegate.ExpectedProduction(new ItemStack(Items.IRON_INGOT), 2);
        assertEquals(2, AsyncCraftChain.countMatchingProduction(List.of(actualStack), expected));
    }

    @Test
    void capturedWorldOutputUsesOnlyItsUniqueDeclaredPort() {
        OutputContract contract = new OutputContract(List.of(
                new OutputContract.Port("world:primary", null, new ItemStack(Items.IRON_INGOT), 1,
                        OutputContract.Kind.PRIMARY, OutputContract.Source.WORLD)));

        List<OutputAccounting.CollectedOutput> outputs = OutputAccounting.capturedWorldOutputRecords(
                contract, List.of(new ItemStack(Items.IRON_INGOT)));

        assertEquals("world:primary", outputs.get(0).portId());
        assertEquals(OutputContract.Source.WORLD, outputs.get(0).source());
        assertTrue(OutputAccounting.assess(contract, 1, outputs).complete());
    }

    @Test
    void graphOutputAccumulatorCompletesFromFluidResources() {
        IntegrationResourceKey water =
                IntegrationResourceKey.fluid(
                        new FluidStack(Fluids.WATER, 1));
        MaterialKey token = MaterialKey.of(
                FluidTokenItem.token(
                        InkFluidTestFixtures.tokenItem(),
                        new FluidStack(Fluids.WATER, 1)
                )
        );
        OutputPortId port = new OutputPortId(
                new NodeId(0), 0);
        OutputDeclaration declaration =
                new OutputDeclaration(
                        port,
                        token,
                        750L,
                        OutputKind.PRIMARY,
                        750L,
                        750L,
                        OutputProbability.guaranteed(),
                        false,
                        null,
                        water
                );
        NodeOutputAccumulator accumulator =
                new NodeOutputAccumulator(
                        List.of(declaration));
        ResourceLocation portId =
                new ResourceLocation("test", "fluid");

        accumulator.add(
                List.of(),
                List.of(CollectedOutput.primary(
                        water, 500L, portId))
        );
        assertEquals(500L,
                accumulator.publishedQuantity(port));
        assertFalse(accumulator.isComplete());

        accumulator.add(
                List.of(),
                List.of(CollectedOutput.primary(
                        water, 250L, portId))
        );
        assertEquals(750L,
                accumulator.publishedQuantity(port));
        assertTrue(accumulator.isComplete());
    }

    @Test
    void ambiguousCapturedWorldOutputIsNotAssignedToEitherPort() {
        OutputContract contract = new OutputContract(List.of(
                new OutputContract.Port("world:first", null, new ItemStack(Items.IRON_INGOT), 1,
                        OutputContract.Kind.PRIMARY, OutputContract.Source.WORLD),
                new OutputContract.Port("world:second", null, new ItemStack(Items.IRON_INGOT), 1,
                        OutputContract.Kind.SECONDARY, OutputContract.Source.WORLD)));

        List<OutputAccounting.CollectedOutput> outputs = OutputAccounting.capturedWorldOutputRecords(
                contract, List.of(new ItemStack(Items.IRON_INGOT)));

        assertEquals("unmatched:world:0", outputs.get(0).portId());
        assertFalse(OutputAccounting.assess(contract, 1, outputs).complete());
    }

    @Test
    void graphReservationScalesConsumablesButNotReusableWorkerMaterials() {
        List<IngredientSpec> scaled = AsyncCraftChain.scaleGraphSpecsForExecutions(
                List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 2),
                        new IngredientSpec(Ingredient.of(Items.BUCKET), 1,
                                InputConsumption.catalyst())),
                3);

        assertEquals(6, scaled.get(0).count());
        assertEquals(1, scaled.get(1).count());
    }

    @Test
    void graphReservationPreservesCatalystRoleAndQuantity() {
        IngredientSpec catalyst = new IngredientSpec(
                Ingredient.of(Items.BUCKET), 1, DemandRole.CATALYST);

        List<IngredientSpec> scaled = AsyncCraftChain.scaleGraphSpecsForExecutions(
                List.of(catalyst),
                12);

        assertEquals(1, scaled.get(0).count());
        assertEquals(DemandRole.CATALYST, scaled.get(0).role());
    }

    @Test
    void findsEveryReusableMaterialInsteadOfOnlyTheFirst() {
        assertEquals(List.of(0, 2), AsyncCraftChain.reusableMaterialIndices(List.of(
                new IngredientSpec(Ingredient.of(Items.BUCKET), 1,
                        InputConsumption.catalyst()),
                new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1),
                new IngredientSpec(Ingredient.of(Items.SHEARS), 1,
                        InputConsumption.durability(1L))), 3));
    }

    @Test
    void graphCheckoutRejectsUnconsumedPlannedFragments() {
        assertTrue(AsyncCraftChain.graphMaterialPoolsDrained(
                List.of(ItemStack.EMPTY), List.of()));
        assertFalse(AsyncCraftChain.graphMaterialPoolsDrained(
                List.of(new ItemStack(Items.IRON_INGOT)), List.of()));
        assertFalse(AsyncCraftChain.graphMaterialPoolsDrained(
                List.of(), List.of(new ItemStack(Items.GOLD_INGOT))));
    }

    @Test
    void graphNodeTargetKeepsIntermediateEnchantLevel() {
        ItemStack efficiencyFour = EnchantedBookItem.createForEnchantment(
                new EnchantmentInstance(Enchantments.BLOCK_EFFICIENCY, 4));
        NodeId nodeId = new NodeId(4);
        CraftNode node = new CraftNode(nodeId,
                new ResourceLocation("goety", "enchant/efficiency"), "goety", null,
                2, List.of(), List.of(), false, null, null, List.of(),
                List.of(OutputDeclaration.item(new OutputPortId(nodeId, 0),
                        MaterialKey.of(efficiencyFour), 2, OutputKind.PRIMARY)));

        ItemStack target = AsyncCraftChain.graphNodeTargetOutput(node);

        assertEquals(1, target.getCount());
        assertEquals(4, EnchantmentHelper.getEnchantments(target)
                .getOrDefault(Enchantments.BLOCK_EFFICIENCY, 0));
    }

    @Test
    void reusableRequirementDoesNotScaleWithExecutions() {
        IngredientSpec consumed = new IngredientSpec(
                Ingredient.of(Items.IRON_INGOT), 2, DemandRole.CONSUMED);
        IngredientSpec catalyst = new IngredientSpec(
                Ingredient.of(Items.BUCKET), 1, DemandRole.CATALYST);

        assertEquals(20, RecipeConsumption.requiredCount(consumed, 10));
        assertEquals(1, RecipeConsumption.requiredCount(catalyst, 10));
    }

    @Test
    void nullExpectationOptsOut() {
        assertEquals(0, AsyncCraftChain.countMatchingProduction(
                List.of(new ItemStack(Items.IRON_INGOT, 64)), null));
    }

    @Test
    void onlyPrimaryGraphPublicationsAdvanceCraftedItemProgress() {
        NodeId nodeId = new NodeId(7);
        OutputDeclaration primary = OutputDeclaration.item(new OutputPortId(nodeId, 0),
                MaterialKey.of(new ItemStack(Items.IRON_INGOT)), 2, OutputKind.PRIMARY);
        OutputDeclaration remainder = OutputDeclaration.item(new OutputPortId(nodeId, 1),
                MaterialKey.of(new ItemStack(Items.BUCKET)), 1, OutputKind.REMAINDER);
        CraftNode node = new CraftNode(nodeId, new ResourceLocation("test", "smelting"),
                "generic", null, 1, List.of(), List.of(), false, null, null,
                List.of(), List.of(primary, remainder));

        assertTrue(AsyncCraftChain.isPrimaryGraphPublication(node,
                new Publication(
                        primary.id(), primary.material(),
                        new ItemStack(Items.IRON_INGOT, 2), primary.resource())));
        assertFalse(AsyncCraftChain.isPrimaryGraphPublication(node,
                new Publication(
                        remainder.id(), remainder.material(),
                        new ItemStack(Items.BUCKET), remainder.resource())));
    }

    @Test
    void flatCraftedProgressSelectsOnlyDeclaredPrimaryQuantity() {
        List<ItemStack> selected = AsyncCraftChain.selectCraftedPrimaryOutputs(List.of(
                        new ItemStack(Items.IRON_INGOT, 2),
                        new ItemStack(Items.GOLD_INGOT, 8),
                        new ItemStack(Items.IRON_INGOT, 2)),
                new IBatchDelegate.ExpectedProduction(new ItemStack(Items.IRON_INGOT), 3),
                ItemStack.EMPTY);

        assertEquals(2, selected.size());
        assertEquals(2, selected.get(0).getCount());
        assertEquals(1, selected.get(1).getCount());
        assertTrue(selected.stream().allMatch(stack -> stack.is(Items.IRON_INGOT)));
    }

    @Test
    void graphFinalOutputUsesRootDeclarationInsteadOfClickedStackNbt() {
        MaterialKey declared = new MaterialKey(Items.DIAMOND_SWORD, null);
        MaterialSource source = new MaterialSource.ProducerOutput(
                new OutputPortId(new NodeId(0), 0));
        CraftPlanGraph graph = new CraftPlanGraph(CraftPlanGraph.CURRENT_VERSION,
                List.of(), List.of(),
                List.of(new RootDemand(Ingredient.of(Items.DIAMOND_SWORD), 1, 0,
                        new ItemStack(Items.DIAMOND_SWORD),
                        List.of(new RootAllocation(source, declared, 1)))),
                List.of(), List.of());
        ItemStack runtimeOutput = new ItemStack(Items.DIAMOND_SWORD);
        runtimeOutput.getOrCreateTag().putInt("runtime_state", 1);

        assertTrue(AsyncCraftChain.matchesGraphFinalOutput(graph, runtimeOutput));
        assertFalse(AsyncCraftChain.matchesGraphFinalOutput(graph,
                new ItemStack(Items.IRON_SWORD)));
    }

    @Test
    void completeGraphRootRemainsAuthoritativeForRuntimeNbtOutput() {
        MaterialKey declared = new MaterialKey(Items.DIAMOND_SWORD, null);
        MaterialSource source = new MaterialSource.ProducerOutput(
                new OutputPortId(new NodeId(0), 0));
        CraftPlanGraph graph = new CraftPlanGraph(CraftPlanGraph.CURRENT_VERSION,
                List.of(), List.of(),
                List.of(new RootDemand(Ingredient.of(Items.DIAMOND_SWORD), 1, 0,
                        new ItemStack(Items.DIAMOND_SWORD),
                        List.of(new RootAllocation(source, declared, 1)))),
                List.of(), List.of());
        ItemStack runtimeOutput = new ItemStack(Items.DIAMOND_SWORD);
        runtimeOutput.getOrCreateTag().putString("malum_runtime_state", "changed");

        ItemStack clickedOutput = new ItemStack(Items.DIAMOND_SWORD);
        clickedOutput.getOrCreateTag().putString("preview_state", "different");

        assertTrue(AsyncCraftChain.matchesFinalTarget(
                runtimeOutput, graph, clickedOutput));
        assertFalse(AsyncCraftChain.matchesFinalTarget(
                runtimeOutput, null, clickedOutput));
    }

    @Test
    void standaloneChainRoutesPristineUnbreakableRuntimeOutputToPlayerInventory() throws CommandSyntaxException {
        ItemStack clickedOutput = new ItemStack(Items.DIAMOND_SWORD);
        clickedOutput.setTag(TagParser.parseTag("{Unbreakable:1}"));
        ItemStack runtimeOutput = clickedOutput.copy();
        runtimeOutput.getOrCreateTag().putInt("Damage", 0);
        runtimeOutput.getOrCreateTag().putInt("RepairCost", 8);
        runtimeOutput.getOrCreateTag().putString("itemModifier", "celestial_forge:vicious");

        assertTrue(AsyncCraftChain.matchesFinalTarget(runtimeOutput, null, clickedOutput));
        runtimeOutput.setDamageValue(1);
        assertFalse(AsyncCraftChain.matchesFinalTarget(runtimeOutput, null, clickedOutput));
    }
}
