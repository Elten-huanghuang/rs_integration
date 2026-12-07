package com.huanghuang.rsintegration.mods.goety;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftingResolver;
import com.huanghuang.rsintegration.crafting.RecipeIndex;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.graph.MaterialBroker;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.ActiveRootRecipe;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanningThreadContext;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.items.ItemStackHandler;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class GoetyRecipeHandlerTest extends BootstrapTest {

    private static final class CraftItemRitual {}
    private static final class EnchantItemRitual {}
    public static final class NoSacrificeRecipe {
        public boolean requiresSacrifice() { return false; }
    }
    private static final class CustomRitual {}
    private static final class TeleportRitual {}

    private record StubRecipe(ResourceLocation id, NonNullList<Ingredient> ingredients) implements Recipe<Container> {
        StubRecipe(ResourceLocation id) { this(id, NonNullList.create()); }
        public Object getRitual() { return new EnchantItemRitual(); }
        public Enchantment getEnchantment() { return Enchantments.SHARPNESS; }
        @Override public NonNullList<Ingredient> getIngredients() { return ingredients; }
        @Override public boolean matches(Container container, Level level) { return false; }
        @Override public ItemStack assemble(Container container, RegistryAccess access) {
            return ItemStack.EMPTY;
        }
        @Override public boolean canCraftInDimensions(int width, int height) { return false; }
        @Override public ItemStack getResultItem(RegistryAccess access) {
            return ItemStack.EMPTY;
        }
        @Override public ResourceLocation getId() { return id; }
        @Override public RecipeSerializer<?> getSerializer() { return RecipeSerializer.SHAPELESS_RECIPE; }
        @Override public RecipeType<?> getType() { return RecipeType.CRAFTING; }
    }

    @Test
    void ritualEligibilityIsNeverCachedByRecipeClass() {
        assertFalse(GoetyRecipeHandler.ritual().cacheByRecipeClass());
        assertTrue(GoetyRecipeHandler.brazier().cacheByRecipeClass());
    }

    @Test
    void goetySemanticInputsTakePriorityOverGenericExtraction() {
        assertTrue(GoetyRecipeHandler.ritual().preferHandlerIngredients());
        assertTrue(GoetyRecipeHandler.brazier().preferHandlerIngredients());
    }

    @Test
    void craftItemRitualOutputNbtIsRuntimeDependent() {
        assertTrue(GoetyRecipeHandler.isCraftItemRitual(new CraftItemRitual()));
        assertFalse(GoetyRecipeHandler.isCraftItemRitual(new EnchantItemRitual()));
        assertFalse(GoetyRecipeHandler.isCraftItemRitual(null));
    }

    @Test
    void jeiPlaceholdersRequireManualStartEvenForCustomRitualClasses() {
        var recipe = new NoSacrificeRecipe();
        var ritual = new CustomRitual();
        assertEquals(GoetyRitualPolicy.Execution.MANUAL_CONFIRMATION,
                GoetyRitualPolicy.classify(recipe, ritual, new ResourceLocation("goety", "jei_dummy/none")));
        assertEquals(GoetyRitualPolicy.Execution.MANUAL_CONFIRMATION,
                GoetyRitualPolicy.classify(recipe, ritual, new ResourceLocation("goety", "jei_dummy/sacrifice")));
        assertEquals(GoetyRitualPolicy.Execution.AUTOMATIC,
                GoetyRitualPolicy.classify(recipe, ritual, new ResourceLocation("goety", "frost_staff")));
        assertEquals(GoetyRitualPolicy.Execution.UNSUPPORTED,
                GoetyRitualPolicy.classify(recipe, new TeleportRitual(),
                        new ResourceLocation("goety", "jei_dummy/none")));
    }

    @Test
    void substitutePlaceholderRecipesAreRecognizedForIndexExclusion() {
        assertTrue(GoetyRecipeHandler.isRuntimeTransformedSubstituteRecipeId(
                new ResourceLocation("goeticlegacy", "substitute_ritual_magic")));
        assertTrue(GoetyRecipeHandler.isRuntimeTransformedSubstituteRecipeId(
                new ResourceLocation("goeticlegacy", "substitute_ritual_end")));
        assertFalse(GoetyRecipeHandler.isRuntimeTransformedSubstituteRecipeId(
                new ResourceLocation("goety", "substitute_ritual_magic")));
        assertFalse(GoetyRecipeHandler.isRuntimeTransformedSubstituteRecipeId(
                new ResourceLocation("goeticlegacy", "ordinary_ritual")));

        GoetyRecipeHandler handler = GoetyRecipeHandler.ritual();
        assertFalse(handler.indexPrimaryOutput(new StubRecipe(
                new ResourceLocation("goeticlegacy", "substitute_ritual_magic"))));
        assertTrue(handler.indexPrimaryOutput(new StubRecipe(
                new ResourceLocation("goeticlegacy", "ordinary_ritual"))));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void recordedRitualFlowMatchesLevelAndConsumptionOfEveryUpgrade(int startingLevel) {
        var enchantment = Enchantments.SHARPNESS;
        var recipeId = new ResourceLocation("goety", "enchant/sharpness");
        var ritual = new StubRecipe(recipeId, NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.IRON_INGOT)));
        ItemStack target = GoetyDynamicRitualRecipe.buildOutput(enchantment, 3);
        ItemStack blank = new ItemStack(Items.BOOK);
        ItemStack start = startingLevel == 0 ? blank : GoetyDynamicRitualRecipe.buildOutput(enchantment, startingLevel);
        List<IngredientSpec> specs = List.of(
                new IngredientSpec(StrictNBTIngredient.of(GoetyDynamicRitualRecipe.buildInput(enchantment, 3, target)), 1),
                new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1));
        var indexed = new ImmutableRecipeGraph(Map.of());
        var terminal = ImmutableRecipeGraphProjector.projectRecipe(ritual, target, specs, "goety", recipeId)
                .withBoundExecutionOutput();
        var frozen = GoetyDynamicRitualRecipe.freezePredecessors(ritual, enchantment, target);
        assertNotNull(frozen);
        var graph = ImmutableRecipeGraphProjector.captureDynamicTarget(indexed, terminal, frozen);
        assertEquals(2, frozen.size());
        assertEquals(1, graph.recipesByOutput().size());
        assertTrue(indexed.recipesByOutput().isEmpty());

        var ingot = new ItemStack(Items.IRON_INGOT);
        var stock = new LinkedHashMap<StackKey, Long>();
        stock.put(StackKey.of(blank, true), 1L);
        stock.put(StackKey.of(start, true), 1L);
        stock.put(StackKey.of(ingot, true), (long) (3 - startingLevel));
        var pure = PlanningThreadContext.runInBackground(() -> PureRecipePlanner.resolve(
                graph, ImmutableRecipeGraphProjector.projectAvailability(stock), terminal.inputs(), 32));
        assertTrue(pure.feasible(), pure.toString());

        List<ScaledIngredientSpec> terminalInputs = specs.stream().map(spec -> ScaledIngredientSpec.of(spec, 1)).toList();
        var execution = PurePlanGraphAdapter.toInputGraph(pure, stock, terminalInputs);
        assertEquals(2 - startingLevel, execution.nodes().size());
        assertEquals(2 - startingLevel, pure.steps().size());
        assertEquals(frozen, graph.frozenVariants());

        MaterialBroker broker = new MaterialBroker();
        stock.forEach((key, count) -> {
            MaterialKey material = MaterialKey.of(key.toStack());
            broker.publish(new MaterialSource.InitialPool(material), material, count);
        });
        int level = startingLevel;
        for (var node : execution.nodes()) {
            level++;
            ItemStack expected = GoetyDynamicRitualRecipe.buildOutput(enchantment, level);
            assertEquals(recipeId, node.recipeId());
            assertTrue(ItemStack.isSameItemSameTags(expected, node.syntheticOutput()));
            var requests = execution.allocations().stream().filter(a -> a.consumer().nodeId().equals(node.id()))
                    .map(a -> new MaterialBroker.Request(a.source(), a.material(), a.quantity())).toList();
            var reservation = broker.reserve(node.id(), requests);
            assertNotNull(reservation);
            var checkout = broker.checkout(reservation);
            ItemStack required = GoetyDynamicRitualRecipe.buildInput(enchantment, level, expected);
            assertTrue(checkout.fragments().stream().anyMatch(f -> ItemStack.isSameItemSameTags(required, f.stack())));
            assertEquals(2, checkout.fragments().stream().mapToInt(f -> f.stack().getCount()).sum());
            broker.commit(reservation);
            broker.settle(reservation);
            ItemStack actual;
            if (required.is(Items.BOOK)) {
                actual = GoetyDynamicRitualRecipe.buildOutput(enchantment, 1);
            } else {
                actual = required.copy();
                EnchantmentHelper.setEnchantments(Map.of(enchantment, level), actual);
            }
            assertTrue(ItemStack.isSameItemSameTags(expected, actual));
            var output = node.outputs().get(0);
            broker.publishActual(new MaterialSource.ProducerOutput(output.id()), output.material(), actual);
        }

        var roots = execution.rootDemands().stream().flatMap(root -> root.allocations().stream())
                .map(a -> new MaterialBroker.Request(a.source(), a.material(), a.quantity())).toList();
        assertTrue(roots.stream().anyMatch(r -> r.material().equals(MaterialKey.of(
                GoetyDynamicRitualRecipe.buildInput(enchantment, 3, target)))));
        var terminalReservation = broker.reserve(new NodeId(99), roots);
        assertNotNull(terminalReservation);
        var terminalInputsTaken = broker.checkout(terminalReservation);
        ItemStack lastLevel = terminalInputsTaken.fragments().stream().map(MaterialBroker.Fragment::stack)
                .filter(stack -> stack.is(Items.ENCHANTED_BOOK)).findFirst().orElseThrow();
        ItemStack actualTarget = lastLevel.copy();
        EnchantmentHelper.setEnchantments(Map.of(enchantment, 3), actualTarget);
        assertTrue(ItemStack.isSameItemSameTags(target, actualTarget));
        assertEquals(2, terminalInputsTaken.fragments().stream().mapToInt(f -> f.stack().getCount()).sum());
        broker.commit(terminalReservation);
        broker.settle(terminalReservation);
        assertEquals(startingLevel == 0 ? 0 : 1, broker.totalAvailable());
        assertEquals(startingLevel == 0 ? 0L : 1L,
                broker.outstandingInitialMaterials().getOrDefault(MaterialKey.of(blank), 0L));
        assertEquals(0L, broker.outstandingInitialMaterials().getOrDefault(MaterialKey.of(ingot), 0L));

        var shortage = new LinkedHashMap<>(stock);
        shortage.remove(StackKey.of(ingot, true));
        var missing = PureRecipePlanner.resolve(graph, ImmutableRecipeGraphProjector.projectAvailability(shortage),
                terminal.inputs(), 32);
        assertEquals(PureRecipePlanner.Feasibility.INFEASIBLE, missing.feasibility());
        assertEquals(PureRecipePlanner.FailureReason.MISSING_INPUTS, missing.failureReason());

        var old = replayLegacy(ritual, target, terminalInputs, stock);
        assertTrue(old.missing().isEmpty(), old.missing().toString());
        assertEquals(execution.nodes().size(), old.graph().nodes().size());
        assertEquals(initialSupply(execution), initialSupply(old.graph()));
        var oldMissing = replayLegacy(ritual, target, terminalInputs, shortage);
        assertFalse(oldMissing.missing().isEmpty());
    }

    private static Map<MaterialKey, Long> initialSupply(CraftPlanGraph graph) {
        Map<MaterialKey, Long> result = new LinkedHashMap<>();
        var roots = graph.rootDemands().stream().flatMap(root -> root.allocations().stream())
                .map(a -> new MaterialBroker.Request(a.source(), a.material(), a.quantity()));
        var nodes = graph.allocations().stream()
                .map(a -> new MaterialBroker.Request(a.source(), a.material(), a.quantity()));
        Stream.concat(nodes, roots)
                .filter(allocation -> allocation.source() instanceof MaterialSource.InitialPool)
                .forEach(allocation -> result.merge(allocation.material(), allocation.quantity(), Long::sum));
        return result;
    }

    private static LegacyReplay replayLegacy(StubRecipe ritual, ItemStack target,
            List<ScaledIngredientSpec> inputs, Map<StackKey, Long> stock) {
        if (!RSIntegrationConfig.SERVER_SPEC.isLoaded()) {
            var config = CommentedConfig.inMemory();
            RSIntegrationConfig.SERVER_SPEC.correct(config);
            RSIntegrationConfig.SERVER_SPEC.setConfig(config);
        }
        var level = mock(ServerLevel.class);
        var player = mock(ServerPlayer.class);
        var type = mock(ModType.class);
        var manager = mock(RecipeManager.class);
        var handler = GoetyRecipeHandler.ritual();
        when(type.id()).thenReturn("goety");
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.getRecipeManager()).thenReturn(manager);
        when(manager.byKey(ritual.getId())).thenAnswer(call -> Optional.of(ritual));
        when(player.serverLevel()).thenReturn(level);
        var missing = new ArrayList<String>();
        try (var recipes = mockStatic(GoetyRecipeHandler.class, CALLS_REAL_METHODS);
             var index = mockStatic(RecipeIndex.class);
             var handlers = mockStatic(ModRecipeHandlers.class, CALLS_REAL_METHODS);
             var machines = mockStatic(AltarBindingRegistry.class)) {
            recipes.when(() -> GoetyRecipeHandler.isRitualRecipe(ritual)).thenReturn(true);
            handlers.when(() -> ModRecipeHandlers.claimFor(ritual))
                    .thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
            assertTrue(GoetyDynamicRitualRecipe.isSupported(ritual));
            machines.when(() -> AltarBindingRegistry.hasBindingForRecipe(player, ritual, type)).thenReturn(true);
            index.when(() -> RecipeIndex.get(level)).thenReturn(Map.of(Items.ENCHANTED_BOOK,
                    List.of(new RecipeIndex.Entry(ritual, type, new ResourceLocation("goety", "ritual")))));
            var graph = CraftingResolver.resolveMachineGraphForScaledSpecsWithTypes(
                    inputs, stock, level, player, null, missing, Map.of(), false, 10_000,
                    new ActiveRootRecipe(ritual.getId(), target), Map.of());
            return new LegacyReplay(List.copyOf(missing), graph);
        }
    }

    private record LegacyReplay(List<String> missing, CraftPlanGraph graph) {}

    @Test
    void claimsOnlyTheExpectedBookAndLeavesTheWrongLevelInTheAltar() {
        var enchantment = Enchantments.SHARPNESS;
        ItemStack wrong = GoetyDynamicRitualRecipe.buildOutput(enchantment, 2);
        ItemStack expected = GoetyDynamicRitualRecipe.buildOutput(enchantment, 3);
        var altar = new ItemStackHandler(1);
        altar.setStackInSlot(0, wrong);
        assertTrue(GoetyBatchDelegate.claimMatchingOutput(
                altar, 0, expected, ItemStack::isSameItemSameTags).isEmpty());
        assertTrue(ItemStack.isSameItemSameTags(wrong, altar.getStackInSlot(0)));
        altar.setStackInSlot(0, expected);
        assertTrue(ItemStack.isSameItemSameTags(expected, GoetyBatchDelegate.claimMatchingOutput(
                altar, 0, expected, ItemStack::isSameItemSameTags)));
        assertTrue(altar.getStackInSlot(0).isEmpty());
    }

}
