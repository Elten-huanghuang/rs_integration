package com.huanghuang.rsintegration.crafting.batch;
import com.huanghuang.rsintegration.crafting.service.CraftTerminalSteps;

import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.crafting.graph.ExecutionEquivalence;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.recipe.KubeJsCraftingSemantics;
import com.huanghuang.rsintegration.crafting.model.ProductionTarget;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.crafting.graph.TerminalGraphComposer;
import com.huanghuang.rsintegration.mods.aetherworks.AetherworksRecipeHandler;
import com.huanghuang.rsintegration.mods.crockpot.BirdcageEggRecipe;
import com.huanghuang.rsintegration.mods.crockpot.ParrotFeedingRecipeHandler;
import com.huanghuang.rsintegration.mods.malum.MalumRecipeHandler;
import com.huanghuang.rsintegration.mods.wishingfountain.WishingFountainRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;

class CraftTerminalStepsTest extends BootstrapTest {
    @Test
    void malumInheritedNbtKeepsItsFixedOutputQuantity() {
        var recipe = new InheritedNbtRecipe();
        var handler = new MalumRecipeHandler();
        var level = mock(Level.class);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        var terminal = terminalStep(64);
        try (var registry = mockStatic(ModRecipeHandlers.class)) {
            registry.when(() -> ModRecipeHandlers.claimFor(recipe))
                    .thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
            var output = CraftTerminalSteps.terminalOutputs(terminal,
                    handler.getResultItem(recipe, RegistryAccess.EMPTY), level, recipe).get(0);

            assertTrue(output.dynamicIdentity());
            assertTrue(output.probability().isGuaranteed());
            assertEquals(1, output.perOperation());
            assertEquals(1, output.minimumPerOperation());
            assertEquals(1, output.maximumPerOperation());
            assertEquals(0, output.sourceInputIndex());
        }
    }

    /** 模拟默认继承中央输入 NBT、每次固定产出一个物品的注魔配方。 */
    private static final class InheritedNbtRecipe extends ShapelessRecipe {
        public final boolean useNbtFromInput = true;
        public final ItemStack output = new ItemStack(Items.GRAY_DYE);

        private InheritedNbtRecipe() {
            super(ResourceLocation.parse("test:inherited_nbt"), "", CraftingBookCategory.MISC,
                    new ItemStack(Items.GRAY_DYE), NonNullList.of(Ingredient.EMPTY,
                            Ingredient.of(Items.GUNPOWDER), Ingredient.of(Items.GLOWSTONE_DUST)));
        }
    }

    @Nested
    class RequestLocalAdmission {
        @Test
        void acceptsOnlyAnUnindexedTargetWithInputsAndAVerifiedOutput() {
            var output = new ItemStack(Items.BOOK);
            var recipe = new SyntheticCuttingRecipe(ResourceLocation.parse("test:request_local"), output);
            var handler = mock(ModRecipeHandler.class);
            try (var registry = mockStatic(ModRecipeHandlers.class)) {
                registry.when(() -> ModRecipeHandlers.claimFor(recipe)).thenReturn(new ModRecipeHandlers.Claim(null, List.of()));
                assertEquals(CraftTerminalSteps.FreezeReason.NO_HANDLER, decision(recipe, null).reason());
                registry.when(() -> ModRecipeHandlers.claimFor(recipe))
                        .thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
                when(handler.getIngredients(recipe)).thenReturn(List.of());
                assertEquals(CraftTerminalSteps.FreezeReason.NO_INPUTS, decision(recipe, null).reason());

                when(handler.getIngredients(recipe)).thenReturn(List.of(new IngredientSpec(Ingredient.of(Items.PAPER), 1)));
                assertEquals(CraftTerminalSteps.FreezeReason.NO_OUTPUT, decision(recipe, null).reason());
                when(handler.requiresTargetedProduction(recipe, output)).thenReturn(true);
                assertEquals(ModRecipeHandler.TerminalMode.ACTUAL_OUTPUT, decision(recipe, output).mode());

                when(handler.hasDeterministicPrimaryOutput(recipe)).thenReturn(true);
                when(handler.hasStructuredOutputContract(recipe)).thenReturn(true);
                when(handler.getResultItem(recipe, RegistryAccess.EMPTY)).thenReturn(ItemStack.EMPTY);
                assertFalse(decision(recipe, output).freezable());

                when(handler.getResultItem(recipe, RegistryAccess.EMPTY)).thenReturn(output);
                when(handler.hasRuntimeDependentPrimaryNbt(recipe)).thenReturn(true);
                when(handler.getPrimaryOutputNbtSourceInput(recipe)).thenReturn(null);
                assertEquals(CraftTerminalSteps.FreezeReason.UNVERIFIED_OUTPUT_IDENTITY, decision(recipe, output).reason());
                when(handler.getPrimaryOutputNbtSourceInput(recipe)).thenReturn(0);
                assertEquals(CraftTerminalSteps.FreezeReason.UNINDEXED, decision(recipe, null).reason());
                assertTrue(decision(recipe, null).freezable());

                try (var scripts = mockStatic(KubeJsCraftingSemantics.class)) {
                    scripts.when(() -> KubeJsCraftingSemantics.isKubeJsRecipe(recipe)).thenReturn(true);
                    scripts.when(() -> KubeJsCraftingSemantics.hasUnfrozenResult(recipe)).thenReturn(true);
                    var rejected = decision(recipe, output);
                    assertEquals(CraftTerminalSteps.FreezeReason.UNFROZEN_SCRIPT, rejected.reason());
                    assertTrue(rejected.rejectsTargetContract());
                }
                when(handler.machineSlotBindings(recipe)).thenReturn(Map.of(0, MachineSlotBinding.SINGLE_OPERATION));
                var machine = decision(recipe, output);
                assertEquals(CraftTerminalSteps.FreezeReason.BOUND_SLOTS, machine.reason());
                assertFalse(machine.freezable());
                assertFalse(machine.rejectsTargetContract());
            }
        }

        private CraftTerminalSteps.FreezeDecision decision(Recipe<?> recipe, ItemStack clicked) {
            return CraftTerminalSteps.freezeDecision(recipe, ModType.GENERIC, RegistryAccess.EMPTY, null, clicked, true);
        }
    }

    @Nested
    class FrozenMachineInputs {
        @Test
        void finalUseCanConsumeTheRemainingDurability() {
            var tool = new ItemStack(Items.IRON_PICKAXE);
            tool.setDamageValue(tool.getMaxDamage() - 3);
            var spec = new ScaledIngredientSpec(Ingredient.of(Items.IRON_PICKAXE), 1,
                    InputConsumption.durability(2));
            var plan = CraftTerminalSteps.prefixInputs(List.of(spec), 2, Map.of(StackKey.of(tool, true), 1L));
            assertEquals(1, plan.get(0).count());
            assertTrue(plan.get(0).ingredient().test(tool));
        }
    }

    @Nested
    class TerminalsWithoutGuaranteedOutput {
        @Test
        void birdcageEggWeatherAndRandomAnvilDoNotPromiseAnOutput() {
            var bird = mock(BirdcageEggRecipe.class);
            when(bird.getId()).thenReturn(ResourceLocation.parse("test:bird_egg"));
            when(bird.getResultItem(RegistryAccess.EMPTY)).thenReturn(new ItemStack(Items.EGG));
            when(bird.ingredient()).thenReturn(Ingredient.of(Items.PAPER));
            var cases = Map.<Recipe<?>, ModRecipeHandler>of(bird, new ParrotFeedingRecipeHandler(),
                    new WeatherRecipe(), new WishingFountainRecipeHandler(),
                    new RandomAnvilRecipe(), new AetherworksRecipeHandler());
            try (var registry = mockStatic(ModRecipeHandlers.class)) {
                cases.forEach((recipe, handler) -> {
                    registry.when(() -> ModRecipeHandlers.claimFor(recipe))
                            .thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
                    var decision = CraftTerminalSteps.freezeDecision(recipe, ModType.GENERIC, RegistryAccess.EMPTY,
                            null, null, true);
                    assertTrue(decision.freezable());
                    var mode = recipe instanceof RandomAnvilRecipe ? ModRecipeHandler.TerminalMode.ATTEMPTS
                            : ModRecipeHandler.TerminalMode.SIDE_EFFECT;
                    assertEquals(mode, decision.mode());
                    if (mode == ModRecipeHandler.TerminalMode.SIDE_EFFECT) assertFalse(handler.indexPrimaryOutput(recipe));
                    var output = handler.getResultItem(recipe, RegistryAccess.EMPTY);
                    var level = mock(Level.class);
                    var manager = mock(RecipeManager.class);
                    var id = recipe.getId();
                    when(level.getRecipeManager()).thenReturn(manager);
                    when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
                    doReturn(Optional.of(recipe)).when(manager).byKey(id);
                    var prefix = new CraftPlanGraph(1, List.of(), List.of(), List.of(rootDemand(Items.PAPER)), List.of(), List.of());
                    var step = CraftTerminalSteps.selectedTerminalStep(id, ModType.GENERIC, false, 3, mode, output);
                    var terminal = CraftTerminalSteps.composeEquivalentTerminalGraph(prefix, step, output, level).nodes().get(0);
                    assertEquals(3, terminal.executions());
                    assertTrue(terminal.outputs().isEmpty());
                });
            }
        }

        @Test
        void preserveTheRequestedOperationCountWithoutCreatingOutputPorts() {
            for (var mode : List.of(ModRecipeHandler.TerminalMode.ATTEMPTS, ModRecipeHandler.TerminalMode.SIDE_EFFECT)) {
                var id = ResourceLocation.parse("test:terminal_" + mode.ordinal());
                var recipe = new SyntheticCuttingRecipe(id, ItemStack.EMPTY);
                ModRecipeHandlers.register(new ModRecipeHandler() {
                    @Override public ModType modType() { return ModType.GENERIC; }
                    @Override public boolean canHandle(Recipe<?> candidate) { return candidate == recipe; }
                    @Override public TerminalMode terminalMode(Recipe<?> candidate) { return mode; }
                    @Override public ItemStack getResultItem(Recipe<?> candidate, RegistryAccess access) { return ItemStack.EMPTY; }
                    @Override public List<IngredientSpec> getIngredients(Recipe<?> candidate) {
                        return List.of(new IngredientSpec(Ingredient.of(Items.PAPER), 1));
                    }
                });
                var level = mock(Level.class);
                var manager = mock(RecipeManager.class);
                when(level.getRecipeManager()).thenReturn(manager);
                doReturn(Optional.of(recipe)).when(manager).byKey(id);
                var input = new CraftPlanGraph(1, List.of(), List.of(), List.of(rootDemand(Items.PAPER)), List.of(), List.of());
                var step = CraftTerminalSteps.selectedTerminalStep(id, ModType.GENERIC, false, 3, mode, ItemStack.EMPTY);

                var graph = CraftTerminalSteps.composeEquivalentTerminalGraph(input, step, ItemStack.EMPTY, level);
                assertTrue(CraftTerminalSteps.allowsEmptyOutput(mode));
                assertEquals(3, graph.nodes().get(0).executions());
                assertTrue(graph.nodes().get(0).outputs().isEmpty());
                assertNull(ExecutionEquivalence.projectFlatSteps(graph).get(0).productionTarget());
            }
        }
    }

    public static final class WeatherRecipe extends ShapelessRecipe {
        WeatherRecipe() {
            super(ResourceLocation.parse("test:weather"), "", CraftingBookCategory.MISC, ItemStack.EMPTY,
                    NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.PAPER)));
        }
        public String getMapType() { return "weather"; }
    }

    public static final class RandomAnvilRecipe extends ShapelessRecipe {
        RandomAnvilRecipe() {
            super(ResourceLocation.parse("test:random_anvil"), "", CraftingBookCategory.MISC, ItemStack.EMPTY,
                    NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.PAPER)));
        }
        public List<ItemStack> getAllResults() { return List.of(new ItemStack(Items.DIAMOND), new ItemStack(Items.EMERALD)); }
    }

    @Nested
    class ClickedRandomSecondary {
        @Test
        void retainsBothTheSelectedProbabilityAndTheGuaranteedMainOutput() {
            var main = new ItemStack(Items.SALMON);
            var secondary = new ItemStack(Items.ENDER_PEARL);
            var chance = OutputProbability.probabilistic(0.5, 16, "test:clam");
            var id = new ResourceLocation("test", "clam");
            var recipe = new SyntheticCuttingRecipe(id, main);
            ModRecipeHandlers.register(new ModRecipeHandler() {
                @Override public ModType modType() { return ModType.GENERIC; }
                @Override public boolean canHandle(Recipe<?> candidate) { return candidate == recipe; }
                @Override public boolean usesFrozenTerminalPrefix(Recipe<?> candidate) { return true; }
                @Override public boolean hasStructuredOutputContract(Recipe<?> candidate) { return true; }
                @Override public ItemStack getResultItem(Recipe<?> candidate, RegistryAccess access) { return main; }
                @Override public List<IngredientSpec> getIngredients(Recipe<?> candidate) { return List.of(); }
                @Override public List<RecipeOutputSpec> getDeclaredOutputs(Recipe<?> candidate, RegistryAccess access) {
                    return List.of(RecipeOutputSpec.item(MaterialKey.of(main), 1, 1, 1, OutputKind.PRIMARY,
                                    OutputProbability.guaranteed(), false, null),
                            RecipeOutputSpec.item(MaterialKey.of(secondary), 0, 0, 1, OutputKind.SECONDARY,
                                    chance, false, null));
                }
            });
            var mode = CraftTerminalSteps.mode(recipe, secondary);
            assertEquals(ModRecipeHandler.TerminalMode.ACTUAL_OUTPUT, mode);
            assertNull(CraftTerminalSteps.mode(recipe, main));
            var terminal = CraftTerminalSteps.selectedTerminalStep(id, ModType.GENERIC, false, 3, mode, secondary);
            var level = mock(Level.class);
            when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
            var input = new CraftPlanGraph(1, List.of(), List.of(), List.of(rootDemand(Items.PAPER)), List.of(), List.of());
            var graph = TerminalGraphComposer.compose(input, terminal,
                    CraftTerminalSteps.terminalOutputs(terminal, secondary, level, recipe));
            var outputs = graph.nodes().get(0).outputs();
            assertEquals(IntegrationResourceKey.item(secondary), outputs.get(0).resource());
            assertEquals(3L, outputs.get(0).quantity());
            assertEquals(0L, outputs.get(0).guaranteedMinimum());
            assertEquals(chance, outputs.get(0).probability());
            assertEquals(IntegrationResourceKey.item(main), outputs.get(1).resource());
            assertEquals(3L, outputs.get(1).guaranteedMinimum());
        }
    }

    private static final class SyntheticCuttingRecipe extends ShapelessRecipe {
        private SyntheticCuttingRecipe(ResourceLocation id, ItemStack output) {
            super(id, "", CraftingBookCategory.MISC, output, NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.PAPER)));
        }
    }
    @Test
    void fixedRandomOperationsDoNotBecomeAQuantityTarget() {
        TerminalGraphComposer.TerminalOutput primary = TerminalGraphComposer.TerminalOutput.item(
                MaterialKey.of(new ItemStack(Items.DIAMOND)), 1, 0, 1, OutputKind.PRIMARY,
                OutputProbability.probabilistic(0.35, 16, "diamond"), false, null);
        ResolutionStep terminal = terminalStep(3);

        assertNull(CraftTerminalSteps.expectedTerminalStep(terminal, List.of(primary))
                .productionTarget());
    }

    @Test
    void fixedDynamicOperationsDoNotTurnTheDisplayTagIntoATarget() {
        var template = new ItemStack(Items.DIAMOND);
        template.getOrCreateTag().putString("quality", "display");
        var primary = TerminalGraphComposer.TerminalOutput.item(MaterialKey.of(template),
                1, OutputKind.PRIMARY, OutputProbability.guaranteed(), true);
        var terminal = terminalStep(3);
        var input = new CraftPlanGraph(1, List.of(), List.of(), List.of(rootDemand(Items.PAPER)), List.of(), List.of());
        var graph = TerminalGraphComposer.compose(input, terminal, List.of(primary));

        assertTrue(graph.nodes().get(0).outputs().get(0).dynamicIdentity());
        assertEquals(3, graph.nodes().get(0).executions());
        assertNull(ExecutionEquivalence.projectFlatSteps(graph).get(0).productionTarget());
        assertTrue(ExecutionEquivalence.compare(graph,
                List.of(CraftTerminalSteps.expectedTerminalStep(terminal, List.of(primary)))).equivalent());
    }

    @Test
    void explicitTotalQuantityIsNotMultipliedByTheAttemptCountAgain() {
        CraftPlanGraph input = new CraftPlanGraph(1, List.of(), List.of(),
                List.of(rootDemand(Items.PAPER)), List.of(), List.of());
        ProductionTarget target = ProductionTarget.of(new ItemStack(Items.DIAMOND), 4L);
        ResolutionStep terminal = new ResolutionStep(new ResourceLocation("test", "random_terminal"),
                ModType.GENERIC, new ResourceLocation("test", "type"), List.of(), List.of(),
                false, 3, null, null, target);
        TerminalGraphComposer.TerminalOutput primary = TerminalGraphComposer.TerminalOutput.item(
                MaterialKey.of(new ItemStack(Items.DIAMOND)), 4, 0, 4, OutputKind.PRIMARY,
                OutputProbability.probabilistic(0.35, 16, "diamond"), false, null);

        CraftPlanGraph graph = TerminalGraphComposer.compose(input, terminal, List.of(primary));

        assertEquals(4L, graph.nodes().get(0).outputs().get(0).quantity());
        assertEquals(0L, graph.nodes().get(0).outputs().get(0).guaranteedMinimum());
        assertEquals(4L, ExecutionEquivalence.projectFlatSteps(graph).get(0).productionTarget().quantity());
    }


    @Test
    void expectedTerminalAddsThePrimaryProductionTarget() {
        ResolutionStep terminal = terminalStep(3);
        ItemStack output = new ItemStack(Items.DIAMOND);
        TerminalGraphComposer.TerminalOutput primary =
                TerminalGraphComposer.TerminalOutput.item(
                        MaterialKey.of(output), 2, OutputKind.PRIMARY);

        ResolutionStep expected = CraftTerminalSteps.expectedTerminalStep(
                terminal, List.of(primary));

        assertEquals(
                IntegrationResourceKey.item(output),
                expected.productionTarget().resource()
        );
        assertEquals(6L, expected.productionTarget().quantity());
    }

    @Test
    void expectedTerminalKeepsAnExplicitProductionTarget() {
        ProductionTarget explicit = ProductionTarget.of(
                new ItemStack(Items.GOLD_INGOT), 4);
        ResolutionStep terminal = new ResolutionStep(
                new ResourceLocation("test", "terminal"),
                ModType.GENERIC,
                new ResourceLocation("test", "type"),
                List.of(),
                List.of(),
                false,
                3,
                null,
                null,
                explicit,
                List.of()
        );
        TerminalGraphComposer.TerminalOutput primary =
                TerminalGraphComposer.TerminalOutput.item(
                        MaterialKey.of(new ItemStack(Items.DIAMOND)),
                        1,
                        OutputKind.PRIMARY
                );

        ResolutionStep expected = CraftTerminalSteps.expectedTerminalStep(
                terminal, List.of(primary));

        assertEquals(explicit, expected.productionTarget());
    }

    @Test
    void stockedSmithingInputsStillComposeATerminalOnlyGraph() {
        if (ModType.findById("smithing") == null) {
            BatchDelegateRegistry.register("smithing", new String[]{
                    "net.minecraft.world.item.crafting.SmithingTransformRecipe",
                    "net.minecraft.world.item.crafting.SmithingTrimRecipe"},
                    new String[]{"smithing_table"}, new String[]{"smithing"}, () -> null);
        }
        // 材料齐全时解析器只给出根需求、没有中间节点；旧实现要求 interSteps 非空才追加
        // 锻造终端，导致“材料齐全的锻造”直接落到“不支持的机器类型”兜底上。
        CraftPlanGraph inputGraph = new CraftPlanGraph(1, List.of(), List.of(),
                List.of(
                        rootDemand(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE),
                        rootDemand(Items.DIAMOND_SWORD),
                        rootDemand(Items.NETHERITE_INGOT)),
                List.of(), List.of());

        List<ResolutionStep> flatSteps = ExecutionEquivalence.projectFlatSteps(inputGraph);

        assertTrue(flatSteps.isEmpty(), "库存全部满足时不应产生中间步骤");
        assertTrue(CraftTerminalSteps.canComposeEquivalentTerminalGraph(
                inputGraph, flatSteps, List.of()));

        ResolutionStep terminal = CraftTerminalSteps.smithingTerminalStep(
                new ResourceLocation("minecraft", "netherite_sword_smithing"), 1);
        assertEquals(ModType.byId("smithing"), terminal.modType());
        assertEquals(new ResourceLocation("minecraft", "smithing"), terminal.recipeTypeId());
        assertEquals(1, terminal.executions());
        var output = new ItemStack(Items.NETHERITE_SWORD);
        var graph = TerminalGraphComposer.compose(inputGraph, terminal, List.of(
                TerminalGraphComposer.TerminalOutput.item(MaterialKey.of(output), 1, OutputKind.PRIMARY)));
        assertEquals("smithing", graph.nodes().get(0).modTypeId());
        assertEquals(ModType.byId("smithing"), ExecutionEquivalence.projectFlatSteps(graph).get(0).modType());
    }

    private static RootDemand rootDemand(Item item) {
        ItemStack stack = new ItemStack(item);
        MaterialKey key = MaterialKey.of(stack);
        return new RootDemand(Ingredient.of(item), 1, 0, stack,
                List.of(new RootAllocation(new MaterialSource.InitialPool(key), key, 1)));
    }

    private static ResolutionStep terminalStep(int executions) {
        return new ResolutionStep(
                new ResourceLocation("test", "terminal"),
                ModType.GENERIC,
                new ResourceLocation("test", "type"),
                List.of(),
                List.of(),
                false,
                executions
        );
    }
}
