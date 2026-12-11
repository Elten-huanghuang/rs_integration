package com.huanghuang.rsintegration.crafting.external;

import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.ResourceMatchMode;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.api.recipe.InputConsumption;
import com.huanghuang.rsintegration.api.recipe.FluidIngredientView;
import com.huanghuang.rsintegration.api.recipe.FluidRequirement;
import com.huanghuang.rsintegration.api.recipe.ItemAlternative;
import com.huanghuang.rsintegration.api.recipe.ItemIngredientView;
import com.huanghuang.rsintegration.api.recipe.MaterialRequirement;
import com.huanghuang.rsintegration.api.recipe.OutputAmount;
import com.huanghuang.rsintegration.api.recipe.OutputDeclaration;
import com.huanghuang.rsintegration.api.recipe.OutputKind;
import com.huanghuang.rsintegration.api.recipe.OutputProbability;
import com.huanghuang.rsintegration.api.recipe.OutputProbabilityMode;
import com.huanghuang.rsintegration.api.recipe.RecipeContext;
import com.huanghuang.rsintegration.api.recipe.RecipeFlags;
import com.huanghuang.rsintegration.api.recipe.RecipeInspectionResult;
import com.huanghuang.rsintegration.api.recipe.RecipeIntegration;
import com.huanghuang.rsintegration.api.recipe.RecipeView;
import com.huanghuang.rsintegration.api.recipe.RecipeProjectionThread;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ExternalRecipeProjectionTest extends BootstrapTest {
    @Test
    void untargetedExternalCoProductCanFollowALaterPrimaryWithoutBecomingATarget() {
        var coal = new MaterialRef(BuiltInRegistries.ITEM.getKey(Items.COAL), "");
        var diamond = new MaterialRef(BuiltInRegistries.ITEM.getKey(Items.DIAMOND), "");
        var stick = new MaterialRef(BuiltInRegistries.ITEM.getKey(Items.STICK), "");
        for (boolean guaranteed : List.of(true, false)) {
            OutputDeclaration secondary = new OutputDeclaration(id("secondary"), "output",
                    item(Items.STICK, new CompoundTag()), OutputAmount.exactly(1L), OutputKind.SECONDARY,
                    guaranteed ? OutputProbability.guaranteed()
                            : new OutputProbability(OutputProbabilityMode.PROBABILISTIC, 0.5D, 1, "bonus"),
                    false, false, null);
            RecipeView view = view(List.of(material("input",
                    ingredient(ResourceMatchMode.EXACT_IDENTITY, item(Items.COAL, new CompoundTag())),
                    1L, InputConsumption.consumed(), true)), List.of(output("primary", Items.DIAMOND, 1L), secondary));
            Recipe<?> recipe = mock(Recipe.class);
            when(recipe.getId()).thenReturn(view.recipeId());
            var nodes = ExternalRecipeProjection.pureRecipeNodes(recipe, view, "integration_api", true);
            assertEquals(1, nodes.size());
            var graph = new ImmutableRecipeGraph(Map.of(diamond, nodes));
            for (var roots : List.of(List.of(new IngredientRef(List.of(stick), 1), new IngredientRef(List.of(diamond), 1)),
                    List.of(new IngredientRef(List.of(diamond), 1), new IngredientRef(List.of(stick), 1)))) {
                var result = PureRecipePlanner.resolve(graph, Map.of(coal, 1), roots, 10);
                assertEquals(guaranteed, result.feasible(), result.toString());
                if (guaranteed) assertEquals(List.of(new PureRecipePlanner.PlannedStep(view.recipeId(), 1)), result.steps());
            }
            assertFalse(graph.recipesByOutput().containsKey(stick));
            assertFalse(PureRecipePlanner.resolve(graph, Map.of(coal, 1),
                    List.of(new IngredientRef(List.of(stick), 1)), 10).feasible());
        }
    }

    @Test
    void projectionsShareAllGuaranteedOutputsAndMergeDuplicateItems() {
        OutputDeclaration primary = output("primary", Items.DIAMOND, 1L);
        OutputDeclaration duplicate = new OutputDeclaration(id("duplicate"), "output",
                item(Items.DIAMOND, new CompoundTag()), OutputAmount.exactly(2L),
                OutputKind.SECONDARY, OutputProbability.guaranteed(), false, true, null);
        OutputDeclaration secondary = new OutputDeclaration(id("secondary"), "output",
                item(Items.EMERALD, new CompoundTag()), new OutputAmount(1L, 3L),
                OutputKind.SECONDARY, OutputProbability.guaranteed(), false, true, null);
        OutputDeclaration untargeted = new OutputDeclaration(id("untargeted"), "output",
                item(Items.STICK, new CompoundTag()), OutputAmount.exactly(4L),
                OutputKind.SECONDARY, OutputProbability.guaranteed(), false, false, null);
        OutputDeclaration random = new OutputDeclaration(id("random"), "output",
                item(Items.APPLE, new CompoundTag()), OutputAmount.exactly(1L), OutputKind.SECONDARY,
                new OutputProbability(OutputProbabilityMode.PROBABILISTIC, 0.5D, 1, "bonus"), false, true, null);
        CompoundTag template = new CompoundTag();
        template.putString("variant", "unknown");
        OutputDeclaration dynamic = new OutputDeclaration(id("dynamic"), "output",
                item(Items.DIAMOND_SWORD, template), OutputAmount.exactly(1L),
                OutputKind.SECONDARY, OutputProbability.guaranteed(), true, true, null);
        RecipeView view = view(List.of(), List.of(primary, duplicate, secondary, untargeted, random, dynamic));
        Recipe<?> recipe = mock(Recipe.class);
        when(recipe.getId()).thenReturn(view.recipeId());
        var nodes = ExternalRecipeProjection.pureRecipeNodes(recipe, view, "integration_api", true);
        var diamond = new ImmutableRecipeGraph.MaterialRef(BuiltInRegistries.ITEM.getKey(Items.DIAMOND), "");
        var emerald = new ImmutableRecipeGraph.MaterialRef(BuiltInRegistries.ITEM.getKey(Items.EMERALD), "");
        var stick = new ImmutableRecipeGraph.MaterialRef(BuiltInRegistries.ITEM.getKey(Items.STICK), "");
        assertEquals(3, nodes.size());
        var expected = Map.of(diamond, 3L, emerald, 1L, stick, 4L);
        for (var node : nodes) {
            if (!node.output().runtimeNbt()) assertEquals(expected, node.guaranteedOutputs());
        }
        assertEquals(3L, nodes.get(0).outputCount());
        assertEquals(expected, nodes.get(0).withOutputAndInputs(diamond, List.of()).guaranteedOutputs());
    }

    @Test
    void externalFuelIsReservedOncePerOperationForStandardIo() {
        RecipeView view = view(
                List.of(material(
                        "fuel",
                        ingredient(ResourceMatchMode.ANY_IDENTITY,
                                item(Items.COAL, new CompoundTag())),
                        1L,
                        InputConsumption.fuel(200L),
                        true
                )),
                List.of(output("result", Items.EMERALD, 1L))
        );

        IngredientSpec fuel = ExternalRecipeProjection
                .ingredients(view).get(0);

        assertEquals("CONSUMED", fuel.consumption().kind().name());
        assertEquals(11, RecipeConsumption.requiredCount(fuel, 11));
    }

    @Test
    void mapsInputsCountsConsumptionAndExactNbt() {
        CompoundTag identity = new CompoundTag();
        identity.putString("variant", "fine");
        RecipeView view = view(
                List.of(material(
                        "input",
                        ingredient(ResourceMatchMode.EXACT_IDENTITY,
                                item(Items.DIAMOND, identity)),
                        3L,
                        InputConsumption.durability(2),
                        true)),
                List.of(output("result", Items.STICK, 2L))
        );

        ExternalRecipeProjection.Result result = inspect(view);
        assertTrue(result.available());
        List<IngredientSpec> ingredients =
                ExternalRecipeProjection.ingredients(result.view());

        assertEquals(1, ingredients.size());
        assertEquals(3, ingredients.get(0).count());
        assertEquals("DURABILITY",
                ingredients.get(0).consumption().kind().name());
        ItemStack candidate = new ItemStack(Items.DIAMOND);
        candidate.setTag(identity.copy());
        assertTrue(ingredients.get(0).ingredient().test(candidate));
        assertFalse(ingredients.get(0).ingredient().test(
                new ItemStack(Items.DIAMOND)));
    }

    @Test
    void anyIdentityIgnoresNbtAndPartialIdentityRequiresSubset() {
        CompoundTag template = new CompoundTag();
        template.putString("quality", "fine");
        CompoundTag nested = new CompoundTag();
        nested.putString("school", "fire");
        template.put("spell", nested);

        IngredientSpec any = ExternalRecipeProjection.ingredients(view(
                List.of(material(
                        "any",
                        ingredient(ResourceMatchMode.ANY_IDENTITY,
                                item(Items.DIAMOND, template)),
                        1L,
                        InputConsumption.consumed(),
                        true)),
                List.of(output("result", Items.STICK, 1L))
        )).get(0);
        ItemStack unrelated = new ItemStack(Items.DIAMOND);
        unrelated.getOrCreateTag().putString("other", "value");
        assertTrue(any.ingredient().test(unrelated));

        IngredientSpec partial = ExternalRecipeProjection.ingredients(view(
                List.of(material(
                        "partial",
                        ingredient(ResourceMatchMode.PARTIAL_IDENTITY,
                                item(Items.DIAMOND, template)),
                        1L,
                        InputConsumption.consumed(),
                        true)),
                List.of(output("result", Items.STICK, 1L))
        )).get(0);
        ItemStack richer = unrelated.copy();
        richer.getOrCreateTag().putString("quality", "fine");
        CompoundTag spell = new CompoundTag();
        spell.putString("school", "fire");
        spell.putInt("level", 3);
        richer.getOrCreateTag().put("spell", spell);
        assertTrue(partial.ingredient().test(richer));
        richer.getOrCreateTag().putString("quality", "plain");
        assertFalse(partial.ingredient().test(richer));
    }

    @Test
    void exactSecondaryProjectionDoesNotInventProbabilisticOutputs() {
        OutputDeclaration primary = output("primary", Items.DIAMOND, 1L);
        OutputDeclaration secondary = output("secondary", Items.STICK, 4L);
        OutputDeclaration probabilistic = new OutputDeclaration(
                id("probabilistic"),
                "output",
                item(Items.APPLE, new CompoundTag()),
                OutputAmount.exactly(1L),
                OutputKind.SECONDARY,
                new OutputProbability(
                        OutputProbabilityMode.PROBABILISTIC, 0.25D, 1, "bonus"),
                false,
                false,
                null
        );

        List<ItemStack> outputs = ExternalRecipeProjection.exactSecondaryOutputs(
                view(List.of(), List.of(primary, secondary, probabilistic)));

        assertEquals(1, outputs.size());
        assertEquals(Items.STICK, outputs.get(0).getItem());
        assertEquals(4, outputs.get(0).getCount());
    }

    @Test
    void oversizedSlotAmountIsRejectedInsteadOfTruncated() {
        RecipeView view = view(
                List.of(material(
                        "input",
                        ingredient(ResourceMatchMode.ANY_IDENTITY,
                                item(Items.DIAMOND, new CompoundTag())),
                        (long) Integer.MAX_VALUE + 1L,
                        InputConsumption.consumed(),
                        true)),
                List.of(output("result", Items.STICK, 1L))
        );

        ExternalRecipeProjection.Result result = inspect(view);

        assertFalse(result.available());
        assertEquals(
                IntegrationDiagnosticCode.MATERIAL_DECLARATION_INVALID,
                result.diagnostics().get(0).code());
    }

    @Test
    void fluidRequirementsRemainPartOfTheRecipeInsteadOfBeingRejectedAsItems() {
        FluidStack water = new FluidStack(Fluids.WATER, 1);
        IntegrationResourceKey fluid = new IntegrationResourceKey(
                IntegrationResourceKey.ResourceKind.FLUID,
                ForgeRegistries.FLUIDS.getKey(water.getFluid()),
                new CompoundTag()
        );
        FluidRequirement requirement = new FluidRequirement(
                id("water"),
                new FluidIngredientView(
                        List.of(fluid),
                        ResourceMatchMode.EXACT_IDENTITY
                ),
                1000L,
                InputConsumption.consumed(),
                "fluids",
                0,
                true
        );
        RecipeView base = view(
                List.of(material(
                        "input",
                        ingredient(
                                ResourceMatchMode.ANY_IDENTITY,
                                item(Items.DIAMOND, new CompoundTag())),
                        1L,
                        InputConsumption.consumed(),
                        true)),
                List.of(output("result", Items.STICK, 1L))
        );
        RecipeView withFluid = new RecipeView(
                base.recipeId(),
                base.processId(),
                base.materials(),
                List.of(requirement),
                base.outputs(),
                base.flags()
        );

        ExternalRecipeProjection.Result result = inspect(withFluid);

        assertTrue(result.available());
        assertEquals(1000L, result.view().fluids().get(0).amount());
    }

    @Test
    void fluidOnlyOutputProjectsIntoTheImmutableResourceGraph() {
        CompoundTag identity = new CompoundTag();
        identity.putString("temperature", "hot");
        FluidStack molten = new FluidStack(Fluids.WATER, 1);
        molten.setTag(identity.copy());
        IntegrationResourceKey fluid = IntegrationResourceKey.fluid(molten);
        FluidRequirement input = new FluidRequirement(
                id("water"),
                new FluidIngredientView(
                        List.of(fluid),
                        ResourceMatchMode.EXACT_IDENTITY
                ),
                1_500L,
                InputConsumption.consumed(),
                "fluids",
                0,
                true
        );
        OutputDeclaration output = new OutputDeclaration(
                id("molten"),
                "output",
                fluid,
                OutputAmount.exactly(2_000L),
                OutputKind.PRIMARY,
                OutputProbability.guaranteed(),
                false,
                true,
                null
        );
        RecipeView view = new RecipeView(
                id("fluid_only_recipe"),
                id("fluid_process"),
                List.of(),
                List.of(input),
                List.of(output),
                new RecipeFlags(
                        true,
                        true,
                        true,
                        false,
                        false,
                        true,
                        false
                )
        );
        Recipe<?> recipe = mock(Recipe.class);
        when(recipe.getId()).thenReturn(view.recipeId());

        List<ImmutableRecipeGraph.RecipeNode> nodes =
                ExternalRecipeProjection.pureRecipeNodes(
                        recipe, view, "integration_api", true);

        assertEquals(1, nodes.size());
        ImmutableRecipeGraph.RecipeNode node = nodes.get(0);
        assertEquals(ImmutableRecipeGraph.ResourceKind.FLUID,
                node.output().kind());
        assertEquals(fluid.id(), node.output().resourceId());
        assertEquals(2_000L, node.outputCount());
        assertTrue(node.hasFluidOutputs());
        assertEquals(1, node.inputs().size());
        assertEquals(ImmutableRecipeGraph.ResourceKind.FLUID,
                node.inputs().get(0).alternatives().get(0).kind());
        assertEquals(1_500L, node.inputs().get(0).count());
    }

    @Test
    void dynamicItemOutputProjectsAsRuntimeIdentityNode() {
        CompoundTag template = new CompoundTag();
        template.putString("template", "sword");
        OutputDeclaration output = new OutputDeclaration(
                id("dynamic"),
                "output",
                item(Items.DIAMOND_SWORD, template),
                OutputAmount.exactly(1L),
                OutputKind.PRIMARY,
                OutputProbability.guaranteed(),
                true,
                false,
                null
        );
        RecipeView view = new RecipeView(
                id("dynamic_recipe"),
                id("dynamic_process"),
                List.of(),
                List.of(),
                List.of(output),
                new RecipeFlags(
                        true,
                        false,
                        true,
                        true,
                        false,
                        true,
                        false
                )
        );
        Recipe<?> recipe = mock(Recipe.class);
        when(recipe.getId()).thenReturn(view.recipeId());

        List<ImmutableRecipeGraph.RecipeNode> nodes =
                ExternalRecipeProjection.pureRecipeNodes(
                        recipe, view, "integration_api", true);

        assertEquals(1, nodes.size());
        assertTrue(nodes.get(0).output().runtimeNbt());
        assertTrue(nodes.get(0).dynamicIdentityTargetable());
        assertEquals("", nodes.get(0).output().nbt());
    }

    @Test
    void probabilisticFluidPrimaryParticipatesInTypedTargeting() {
        IntegrationResourceKey water =
                IntegrationResourceKey.fluid(
                        new FluidStack(Fluids.WATER, 1));
        OutputDeclaration output = new OutputDeclaration(
                id("water"),
                "output",
                water,
                OutputAmount.exactly(250L),
                OutputKind.PRIMARY,
                new OutputProbability(
                        OutputProbabilityMode.PROBABILISTIC,
                        0.25D,
                        16,
                        "water_roll"
                ),
                false,
                false,
                null
        );
        RecipeView view = new RecipeView(
                id("fluid_probability"),
                id("fluid_probability_process"),
                List.of(),
                List.of(),
                List.of(output),
                new RecipeFlags(
                        true,
                        false,
                        false,
                        false,
                        false,
                        true,
                        false
                )
        );
        Recipe<?> recipe = mock(Recipe.class);
        when(recipe.getId()).thenReturn(view.recipeId());
        ExternalRecipeHandler handler = new ExternalRecipeHandler(
                new StubIntegration(view),
                ModType.EXTERNAL_INTEGRATION,
                0,
                ignored -> true
        );

        assertEquals(water,
                handler.getPrimaryOutputResource(
                        recipe, RegistryAccess.EMPTY));
        assertEquals(250L,
                handler.getPrimaryOutputUnits(
                        recipe, RegistryAccess.EMPTY));
        assertTrue(handler.supportsTargetedProduction(recipe));
        assertTrue(handler.requiresTargetedProduction(
                recipe, water));
    }

    private static ExternalRecipeProjection.Result inspect(RecipeView view) {
        return ExternalRecipeProjection.inspect(
                new StubIntegration(view),
                mock(Recipe.class),
                RegistryAccess.EMPTY
        );
    }

    private static RecipeView view(
            List<MaterialRequirement> materials,
            List<OutputDeclaration> outputs
    ) {
        boolean runtimeIdentity = outputs.stream().anyMatch(
                OutputDeclaration::dynamicIdentity);
        boolean probabilistic = outputs.stream().anyMatch(output ->
                output.probability().mode() != OutputProbabilityMode.GUARANTEED);
        boolean fuel = materials.stream().anyMatch(material ->
                material.consumption().kind() == InputConsumption.Kind.FUEL);
        return new RecipeView(
                id("recipe"),
                id("process"),
                materials,
                List.of(),
                outputs,
                new RecipeFlags(
                        true,
                        outputs.stream().anyMatch(OutputDeclaration::targetProducing),
                        !probabilistic,
                        runtimeIdentity,
                        fuel,
                        true,
                        false
                )
        );
    }

    private static MaterialRequirement material(
            String entry,
            ItemIngredientView ingredient,
            long amount,
            InputConsumption consumption,
            boolean recursive
    ) {
        return new MaterialRequirement(
                id(entry),
                ingredient,
                amount,
                consumption,
                "ingredients",
                0,
                recursive
        );
    }

    private static ItemIngredientView ingredient(
            ResourceMatchMode mode,
            IntegrationResourceKey resource
    ) {
        return new ItemIngredientView(
                List.of(new ItemAlternative(resource)),
                mode
        );
    }

    private static OutputDeclaration output(
            String port,
            Item item,
            long amount
    ) {
        return new OutputDeclaration(
                id(port),
                "output",
                item(item, new CompoundTag()),
                OutputAmount.exactly(amount),
                OutputKind.PRIMARY,
                OutputProbability.guaranteed(),
                false,
                false,
                null
        );
    }

    private static IntegrationResourceKey item(
            Item item,
            CompoundTag identity
    ) {
        return new IntegrationResourceKey(
                IntegrationResourceKey.ResourceKind.ITEM,
                BuiltInRegistries.ITEM.getKey(item),
                identity
        );
    }

    private static ResourceLocation id(String path) {
        return new ResourceLocation("test", path);
    }

    private record StubIntegration(RecipeView view)
            implements RecipeIntegration<Recipe<?>> {
        @Override
        public RecipeProjectionThread projectionThread() {
            return RecipeProjectionThread.BACKGROUND_SAFE;
        }

        @Override
        public ResourceLocation id() {
            return new ResourceLocation("test", "integration");
        }

        @Override
        public boolean supports(Recipe<?> recipe) {
            return true;
        }

        @Override
        public RecipeInspectionResult inspect(
                RecipeContext context,
                Recipe<?> recipe
        ) {
            return new RecipeInspectionResult(view, List.of());
        }
    }
}
