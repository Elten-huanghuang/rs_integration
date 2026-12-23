package com.huanghuang.rsintegration.mods.goety;

import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.graph.MaterialBroker;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler.TerminalMode;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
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
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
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
        var substitute = new StubRecipe(new ResourceLocation("goeticlegacy", "substitute_ritual_magic"));
        assertFalse(handler.indexPrimaryOutput(substitute));
        assertEquals(TerminalMode.ATTEMPTS, handler.terminalMode(substitute));
        assertTrue(handler.getResultItem(substitute, RegistryAccess.EMPTY).isEmpty());
        assertTrue(handler.getDeclaredOutputs(substitute, RegistryAccess.EMPTY).isEmpty());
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

    }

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

    @Nested
    class GoldenBookResonanceTest {
        private ResonanceStorageView viewOf(ResonanceStorageView.StoredStack... stacks) {
            ResonanceStorageView view = mock(ResonanceStorageView.class);
            when(view.storedStacks()).thenReturn(List.of(stacks));
            return view;
        }

        @Test
        void appendsCarriersFromAnyResonanceSlotAndAvoidsAllocationWhenAbsent() {
            ItemStack invCarrier = new ItemStack(Items.WRITTEN_BOOK);
            List<ItemStack> existing = List.of(invCarrier);
            ResonanceStorageView noMatch = viewOf(new ResonanceStorageView.StoredStack(0, new ItemStack(Items.STONE)));
            assertSame(existing, GoldenBookResonance.appendCarriers(
                    existing, List.of(noMatch), stack -> stack.is(Items.WRITTEN_BOOK)));

            ItemStack diskCarrier = new ItemStack(Items.WRITTEN_BOOK);
            ResonanceStorageView withCarrier = viewOf(
                    new ResonanceStorageView.StoredStack(3, diskCarrier),
                    new ResonanceStorageView.StoredStack(30, new ItemStack(Items.ENCHANTED_BOOK)));
            List<ItemStack> merged = GoldenBookResonance.appendCarriers(
                    List.of(), List.of(withCarrier), stack -> stack.is(Items.WRITTEN_BOOK));
            assertEquals(1, merged.size());
            assertTrue(merged.get(0).is(Items.WRITTEN_BOOK));
            assertNotSame(diskCarrier, merged.get(0));
        }

        @Test
        void mergesLooseBooksWithDeduplicationAndFindsFirstMatching() {
            ItemStack invBook = new ItemStack(Items.BOOK);
            Set<ItemStack> existing = Set.of(invBook);

            ItemStack dupBook = new ItemStack(Items.BOOK);
            ItemStack uniqueBook = new ItemStack(Items.WRITABLE_BOOK);
            ItemStack secondDup = new ItemStack(Items.WRITABLE_BOOK);
            ResonanceStorageView view = viewOf(
                    new ResonanceStorageView.StoredStack(0, dupBook),
                    new ResonanceStorageView.StoredStack(12, uniqueBook),
                    new ResonanceStorageView.StoredStack(28, secondDup));

            Set<ItemStack> merged = GoldenBookResonance.mergeMatchingBooks(
                    existing, List.of(view), stack -> stack.is(Items.BOOK) || stack.is(Items.WRITABLE_BOOK));
            assertEquals(2, merged.size());
            assertTrue(merged.stream().anyMatch(s -> s.is(Items.BOOK)));
            assertTrue(merged.stream().anyMatch(s -> s.is(Items.WRITABLE_BOOK)));

            Set<ItemStack> unchanged = GoldenBookResonance.mergeMatchingBooks(
                    existing, List.of(viewOf(new ResonanceStorageView.StoredStack(5, dupBook))),
                    stack -> stack.is(Items.BOOK));
            assertSame(existing, unchanged);

            ItemStack found = GoldenBookResonance.findFirstMatching(List.of(view), s -> s.is(Items.WRITABLE_BOOK));
            assertTrue(found.is(Items.WRITABLE_BOOK));
            assertNotSame(uniqueBook, found);
            assertTrue(GoldenBookResonance.findFirstMatching(List.of(view), s -> s.is(Items.DIAMOND)).isEmpty());
        }

        @Test
        void takesHighestLuckCountAcrossExistingAndResonanceGoldenBooks() {
            ItemStack low = new ItemStack(Items.BOOK);
            ItemStack high = new ItemStack(Items.WRITTEN_BOOK);
            ResonanceStorageView view = viewOf(
                    new ResonanceStorageView.StoredStack(1, low),
                    new ResonanceStorageView.StoredStack(15, high));
            int max = GoldenBookResonance.maxLuckCount(3, List.of(view),
                    stack -> stack.is(Items.WRITTEN_BOOK) ? 7 : 2);
            assertEquals(7, max);
            assertEquals(9, GoldenBookResonance.maxLuckCount(9, List.of(view),
                    stack -> stack.is(Items.WRITTEN_BOOK) ? 7 : 2));
        }
    }

}
