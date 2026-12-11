package com.huanghuang.rsintegration.crafting.external;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.ResourceMatchMode;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.api.recipe.*;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.registry.ModType;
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

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExternalRecipeProjectionTest extends BootstrapTest {
    private static IntegrationResourceKey item(Item i, CompoundTag tag) { return new IntegrationResourceKey(IntegrationResourceKey.ResourceKind.ITEM, BuiltInRegistries.ITEM.getKey(i), tag); }
    private static IntegrationResourceKey item(Item i) { return item(i, new CompoundTag()); }
    private static MaterialRef ref(Item i) { return new MaterialRef(BuiltInRegistries.ITEM.getKey(i), ""); }
    private static ItemIngredientView ing(ResourceMatchMode m, IntegrationResourceKey k) { return new ItemIngredientView(List.of(new ItemAlternative(k)), m); }
    private static MaterialRequirement mat(String e, ItemIngredientView i, long amt, InputConsumption c) { return new MaterialRequirement(id(e), i, amt, c, "ingredients", 0, true); }
    private static OutputDeclaration primary(String p, Item i, long amt) { return new OutputDeclaration(id(p), "output", item(i), OutputAmount.exactly(amt), OutputKind.PRIMARY, OutputProbability.guaranteed(), false, false, null); }
    private static OutputDeclaration secondary(String p, IntegrationResourceKey k, OutputAmount a, OutputProbability pr, boolean dyn, boolean tgt) { return new OutputDeclaration(id(p), "output", k, a, OutputKind.SECONDARY, pr, dyn, tgt, null); }
    private static Recipe<?> mockRecipe(ResourceLocation rid) { Recipe<?> r = mock(Recipe.class); when(r.getId()).thenReturn(rid); return r; }
    private static ExternalRecipeProjection.Result inspect(RecipeView v) { return ExternalRecipeProjection.inspect(new StubIntegration(v), mock(Recipe.class), RegistryAccess.EMPTY); }
    private static RecipeView view(List<MaterialRequirement> mats, List<OutputDeclaration> outs) {
        return new RecipeView(id("recipe"), id("process"), mats, List.of(), outs, new RecipeFlags(true,
                outs.stream().anyMatch(OutputDeclaration::targetProducing),
                outs.stream().noneMatch(o -> o.probability().mode() != OutputProbabilityMode.GUARANTEED),
                outs.stream().anyMatch(OutputDeclaration::dynamicIdentity),
                mats.stream().anyMatch(m -> m.consumption().kind() == InputConsumption.Kind.FUEL), true, false));
    }

    @Test void untargetedExternalCoProductCanFollowALaterPrimaryWithoutBecomingATarget() {
        MaterialRef coal = ref(Items.COAL), dia = ref(Items.DIAMOND), stick = ref(Items.STICK);
        for (boolean guar : List.of(true, false)) {
            var sec = secondary("secondary", item(Items.STICK), OutputAmount.exactly(1), guar ? OutputProbability.guaranteed() : new OutputProbability(OutputProbabilityMode.PROBABILISTIC, 0.5D, 1, "bonus"), false, false);
            var v = view(List.of(mat("input", ing(ResourceMatchMode.EXACT_IDENTITY, item(Items.COAL)), 1, InputConsumption.consumed())), List.of(primary("primary", Items.DIAMOND, 1), sec));
            var nodes = ExternalRecipeProjection.pureRecipeNodes(mockRecipe(v.recipeId()), v, "integration_api", true);
            assertEquals(1, nodes.size()); var g = new ImmutableRecipeGraph(Map.of(dia, nodes));
            for (var roots : List.of(List.of(new IngredientRef(List.of(stick), 1), new IngredientRef(List.of(dia), 1)),
                    List.of(new IngredientRef(List.of(dia), 1), new IngredientRef(List.of(stick), 1)))) {
                var r = PureRecipePlanner.resolve(g, Map.of(coal, 1), roots, 10);
                assertEquals(guar, r.feasible());
                if (guar) assertEquals(List.of(new PureRecipePlanner.PlannedStep(v.recipeId(), 1)), r.steps());
            }
            assertFalse(g.recipesByOutput().containsKey(stick));
            assertFalse(PureRecipePlanner.resolve(g, Map.of(coal, 1), List.of(new IngredientRef(List.of(stick), 1)), 10).feasible());
        }
    }

    @Test void projectionsShareAllGuaranteedOutputsAndMergeDuplicateItems() {
        CompoundTag tpl = new CompoundTag(); tpl.putString("variant", "unknown");
        var v = view(List.of(), List.of(primary("primary", Items.DIAMOND, 1),
                secondary("duplicate", item(Items.DIAMOND), OutputAmount.exactly(2), OutputProbability.guaranteed(), false, true),
                secondary("secondary", item(Items.EMERALD), new OutputAmount(1, 3), OutputProbability.guaranteed(), false, true),
                secondary("untargeted", item(Items.STICK), OutputAmount.exactly(4), OutputProbability.guaranteed(), false, false),
                secondary("random", item(Items.APPLE), OutputAmount.exactly(1), new OutputProbability(OutputProbabilityMode.PROBABILISTIC, 0.5D, 1, "bonus"), false, true),
                secondary("dynamic", item(Items.DIAMOND_SWORD, tpl), OutputAmount.exactly(1), OutputProbability.guaranteed(), true, true)));
        var nodes = ExternalRecipeProjection.pureRecipeNodes(mockRecipe(v.recipeId()), v, "integration_api", true);
        assertEquals(3, nodes.size());
        var exp = Map.of(ref(Items.DIAMOND), 3L, ref(Items.EMERALD), 1L, ref(Items.STICK), 4L);
        for (var n : nodes) if (!n.output().runtimeNbt()) assertEquals(exp, n.guaranteedOutputs());
        assertEquals(3L, nodes.get(0).outputCount());
        assertEquals(exp, nodes.get(0).withOutputAndInputs(ref(Items.DIAMOND), List.of()).guaranteedOutputs());
    }

    @Test void externalFuelIsReservedOncePerOperationForStandardIo() {
        IngredientSpec fuel = ExternalRecipeProjection.ingredients(view(List.of(mat("fuel", ing(ResourceMatchMode.ANY_IDENTITY, item(Items.COAL)), 1, InputConsumption.fuel(200))), List.of(primary("result", Items.EMERALD, 1)))).get(0);
        assertEquals("CONSUMED", fuel.consumption().kind().name()); assertEquals(11, RecipeConsumption.requiredCount(fuel, 11));
    }

    @Test void mapsInputsCountsConsumptionAndExactNbt() {
        CompoundTag idt = new CompoundTag(); idt.putString("variant", "fine");
        var res = inspect(view(List.of(mat("input", ing(ResourceMatchMode.EXACT_IDENTITY, item(Items.DIAMOND, idt)), 3, InputConsumption.durability(2))), List.of(primary("result", Items.STICK, 2))));
        assertTrue(res.available()); var ins = ExternalRecipeProjection.ingredients(res.view());
        assertEquals(1, ins.size()); assertEquals(3, ins.get(0).count()); assertEquals("DURABILITY", ins.get(0).consumption().kind().name());
        ItemStack cand = new ItemStack(Items.DIAMOND); cand.setTag(idt.copy());
        assertTrue(ins.get(0).ingredient().test(cand)); assertFalse(ins.get(0).ingredient().test(new ItemStack(Items.DIAMOND)));
    }

    @Test void anyIdentityIgnoresNbtAndPartialIdentityRequiresSubset() {
        CompoundTag tpl = new CompoundTag(), nest = new CompoundTag(); tpl.putString("quality", "fine"); nest.putString("school", "fire"); tpl.put("spell", nest);
        var any = ExternalRecipeProjection.ingredients(view(List.of(mat("any", ing(ResourceMatchMode.ANY_IDENTITY, item(Items.DIAMOND, tpl)), 1, InputConsumption.consumed())), List.of(primary("result", Items.STICK, 1)))).get(0);
        ItemStack unrel = new ItemStack(Items.DIAMOND); unrel.getOrCreateTag().putString("other", "value"); assertTrue(any.ingredient().test(unrel));
        var part = ExternalRecipeProjection.ingredients(view(List.of(mat("partial", ing(ResourceMatchMode.PARTIAL_IDENTITY, item(Items.DIAMOND, tpl)), 1, InputConsumption.consumed())), List.of(primary("result", Items.STICK, 1)))).get(0);
        ItemStack rich = unrel.copy(); rich.getOrCreateTag().putString("quality", "fine");
        CompoundTag sp = new CompoundTag(); sp.putString("school", "fire"); sp.putInt("level", 3); rich.getOrCreateTag().put("spell", sp);
        assertTrue(part.ingredient().test(rich)); rich.getOrCreateTag().putString("quality", "plain"); assertFalse(part.ingredient().test(rich));
    }

    @Test void exactSecondaryProjectionDoesNotInventProbabilisticOutputs() {
        var outs = ExternalRecipeProjection.exactSecondaryOutputs(view(List.of(), List.of(primary("primary", Items.DIAMOND, 1), primary("secondary", Items.STICK, 4),
                secondary("probabilistic", item(Items.APPLE), OutputAmount.exactly(1), new OutputProbability(OutputProbabilityMode.PROBABILISTIC, 0.25D, 1, "bonus"), false, false))));
        assertEquals(1, outs.size()); assertEquals(Items.STICK, outs.get(0).getItem()); assertEquals(4, outs.get(0).getCount());
    }

    @Test void oversizedSlotAmountIsRejectedInsteadOfTruncated() {
        var r = inspect(view(List.of(mat("input", ing(ResourceMatchMode.ANY_IDENTITY, item(Items.DIAMOND)), (long) Integer.MAX_VALUE + 1L, InputConsumption.consumed())), List.of(primary("result", Items.STICK, 1))));
        assertFalse(r.available()); assertEquals(IntegrationDiagnosticCode.MATERIAL_DECLARATION_INVALID, r.diagnostics().get(0).code());
    }

    @Test void fluidRequirementsRemainPartOfTheRecipeInsteadOfBeingRejectedAsItems() {
        var fl = new IntegrationResourceKey(IntegrationResourceKey.ResourceKind.FLUID, ForgeRegistries.FLUIDS.getKey(Fluids.WATER), new CompoundTag());
        var req = new FluidRequirement(id("water"), new FluidIngredientView(List.of(fl), ResourceMatchMode.EXACT_IDENTITY), 1000, InputConsumption.consumed(), "fluids", 0, true);
        var base = view(List.of(mat("input", ing(ResourceMatchMode.ANY_IDENTITY, item(Items.DIAMOND)), 1, InputConsumption.consumed())), List.of(primary("result", Items.STICK, 1)));
        var res = inspect(new RecipeView(base.recipeId(), base.processId(), base.materials(), List.of(req), base.outputs(), base.flags()));
        assertTrue(res.available()); assertEquals(1000L, res.view().fluids().get(0).amount());
    }

    @Test void fluidOnlyOutputProjectsIntoTheImmutableResourceGraph() {
        CompoundTag idt = new CompoundTag(); idt.putString("temperature", "hot");
        FluidStack molten = new FluidStack(Fluids.WATER, 1); molten.setTag(idt.copy()); var fl = IntegrationResourceKey.fluid(molten);
        var v = new RecipeView(id("fluid_only_recipe"), id("fluid_process"), List.of(),
                List.of(new FluidRequirement(id("water"), new FluidIngredientView(List.of(fl), ResourceMatchMode.EXACT_IDENTITY), 1500, InputConsumption.consumed(), "fluids", 0, true)),
                List.of(new OutputDeclaration(id("molten"), "output", fl, OutputAmount.exactly(2000), OutputKind.PRIMARY, OutputProbability.guaranteed(), false, true, null)),
                new RecipeFlags(true, true, true, false, false, true, false));
        var nodes = ExternalRecipeProjection.pureRecipeNodes(mockRecipe(v.recipeId()), v, "integration_api", true);
        assertEquals(1, nodes.size()); var n = nodes.get(0);
        assertEquals(ImmutableRecipeGraph.ResourceKind.FLUID, n.output().kind()); assertEquals(fl.id(), n.output().resourceId());
        assertEquals(2000L, n.outputCount()); assertTrue(n.hasFluidOutputs()); assertEquals(1, n.inputs().size());
        assertEquals(ImmutableRecipeGraph.ResourceKind.FLUID, n.inputs().get(0).alternatives().get(0).kind()); assertEquals(1500L, n.inputs().get(0).count());
    }

    @Test void dynamicItemOutputProjectsAsRuntimeIdentityNode() {
        CompoundTag tpl = new CompoundTag(); tpl.putString("template", "sword");
        var v = new RecipeView(id("dynamic_recipe"), id("dynamic_process"), List.of(), List.of(),
                List.of(new OutputDeclaration(id("dynamic"), "output", item(Items.DIAMOND_SWORD, tpl), OutputAmount.exactly(1), OutputKind.PRIMARY, OutputProbability.guaranteed(), true, false, null)),
                new RecipeFlags(true, false, true, true, false, true, false));
        var nodes = ExternalRecipeProjection.pureRecipeNodes(mockRecipe(v.recipeId()), v, "integration_api", true);
        assertEquals(1, nodes.size()); assertTrue(nodes.get(0).output().runtimeNbt());
        assertTrue(nodes.get(0).dynamicIdentityTargetable()); assertEquals("", nodes.get(0).output().nbt());
    }

    @Test void probabilisticFluidPrimaryParticipatesInTypedTargeting() {
        var water = IntegrationResourceKey.fluid(new FluidStack(Fluids.WATER, 1));
        var v = new RecipeView(id("fluid_probability"), id("fluid_probability_process"), List.of(), List.of(),
                List.of(new OutputDeclaration(id("water"), "output", water, OutputAmount.exactly(250), OutputKind.PRIMARY, new OutputProbability(OutputProbabilityMode.PROBABILISTIC, 0.25D, 16, "water_roll"), false, false, null)),
                new RecipeFlags(true, false, false, false, false, true, false));
        var r = mockRecipe(v.recipeId());
        var h = new ExternalRecipeHandler(new StubIntegration(v), ModType.EXTERNAL_INTEGRATION, 0, i -> true);
        assertEquals(water, h.getPrimaryOutputResource(r, RegistryAccess.EMPTY));
        assertEquals(250L, h.getPrimaryOutputUnits(r, RegistryAccess.EMPTY));
        assertTrue(h.supportsTargetedProduction(r)); assertTrue(h.requiresTargetedProduction(r, water));
    }

    private record StubIntegration(RecipeView view) implements RecipeIntegration<Recipe<?>> {
        @Override public RecipeProjectionThread projectionThread() { return RecipeProjectionThread.BACKGROUND_SAFE; }
        @Override public ResourceLocation id() { return RsiTestKitId.INTEGRATION; }
        @Override public boolean supports(Recipe<?> r) { return true; }
        @Override public RecipeInspectionResult inspect(RecipeContext c, Recipe<?> r) { return new RecipeInspectionResult(view, List.of()); }
    }
    private static final class RsiTestKitId { static final ResourceLocation INTEGRATION = id("integration"); }
}
