package com.huanghuang.rsintegration.mods.ironsspellbooks;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.batch.ProductionEvidence;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler.TerminalMode;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.items.ItemStackHandler;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.lang.reflect.Method;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IronSpellBooksRecipeTest extends BootstrapTest {
    @Test
    void scrollForgeUsesVersionIndependentValidatedOutput() {
        assertTrue(IronSpellBooksBatchDelegate.usesDeterministicScrollOutput(
                IronSpellBooksRecipe.Machine.SCROLL_FORGE));
        assertFalse(IronSpellBooksBatchDelegate.usesDeterministicScrollOutput(
                IronSpellBooksRecipe.Machine.ARCANE_ANVIL));
    }

    @Test
    void scrollForgeEvacuationReturnsInputsButDiscardsDerivedPreview() {
        ItemStackHandler handler = new ItemStackHandler(4);
        handler.setStackInSlot(0, new ItemStack(Items.INK_SAC, 2));
        handler.setStackInSlot(1, new ItemStack(Items.PAPER, 3));
        handler.setStackInSlot(2, new ItemStack(Items.AMETHYST_SHARD));
        handler.setStackInSlot(3, new ItemStack(Items.MAP));
        List<ItemStack> returned = new ArrayList<>();

        int returnedCount = IronSpellBooksBatchDelegate.evacuateScrollForgeInventory(
                handler, returned::add);

        assertEquals(6, returnedCount);
        assertEquals(3, returned.size());
        assertEquals(Items.INK_SAC, returned.get(0).getItem());
        assertEquals(Items.PAPER, returned.get(1).getItem());
        assertEquals(Items.AMETHYST_SHARD, returned.get(2).getItem());
        assertTrue(handler.getStackInSlot(0).isEmpty());
        assertTrue(handler.getStackInSlot(1).isEmpty());
        assertTrue(handler.getStackInSlot(2).isEmpty());
        assertTrue(handler.getStackInSlot(3).isEmpty());
    }

    @Test
    void retainsExplicitScrollLevelForExecutionValidation() {
        IronSpellBooksRecipe recipe = new IronSpellBooksRecipe(
                new ResourceLocation("test", "scroll"),
                IronSpellBooksRecipe.Machine.SCROLL_FORGE,
                List.of(new ItemStack(Items.PAPER)),
                List.of(Ingredient.of(Items.PAPER)),
                new ItemStack(Items.PAPER), "test:spell", 2);

        assertEquals(2, recipe.spellLevel());
    }

    @Test
    void readsLegacySpellDataShapeWithoutAConcreteElementCast() {
        assertEquals(new IronSpellBooksRecipeCatalog.SpellScrollKey(
                        new ResourceLocation("test", "legacy_spell"), 3),
                IronSpellBooksRecipeCatalog.spellEntryKey(
                        new LegacySpellData(new TestSpell("test:legacy_spell"), 3)));
    }

    @Test
    void scrollRecyclingRequiresTargetedInkProduction() {
        ItemStack ink = FluidTokenItem.token(
                InkFluidTestFixtures.tokenItem(),
                new FluidStack(Fluids.WATER, 250)
        );
        IronSpellBooksRecipe recipe = new IronSpellBooksRecipe(
                new ResourceLocation("test", "scroll_recycling"),
                IronSpellBooksRecipe.Machine.ALCHEMIST_CAULDRON,
                List.of(new ItemStack(Items.PAPER)),
                List.of(Ingredient.of(Items.PAPER)),
                ink,
                "test:spell",
                1
        );
        IronSpellBooksRecipeHandler handler =
                new IronSpellBooksRecipeHandler();

        assertTrue(recipe.isScrollRecycling());
        assertFalse(handler.hasDeterministicPrimaryOutput(recipe));
        assertEquals(TerminalMode.ACTUAL_OUTPUT, handler.terminalMode(recipe));
        assertTrue(handler.supportsTargetedProduction(recipe));
        assertTrue(handler.requiresTargetedProduction(recipe, ink));
        IntegrationResourceKey fluid = handler.getPrimaryOutputResource(
                recipe, RegistryAccess.EMPTY);
        assertTrue(fluid != null);
        assertEquals(
                IntegrationResourceKey.ResourceKind.FLUID,
                fluid.kind());
        assertEquals(250L, handler.getPrimaryOutputUnits(
                recipe, RegistryAccess.EMPTY));
        assertTrue(handler.requiresTargetedProduction(
                recipe, fluid));
        assertTrue(handler.hasFluidOutputs(recipe));
    }

    @Test
    void recyclingCanPlanAnExactScrollBeforeRunningTheTerminal() {
        var blank = new ItemStack(Items.PAPER);
        var scroll = new ItemStack(Items.MAP);
        scroll.getOrCreateTag().putString("spell", "test:spell");
        var strictScroll = StrictNBTIngredient.of(scroll);
        var id = ResourceLocation.parse("test:make_scroll");
        var producer = ImmutableRecipeGraphProjector.projectRecipe(id, scroll,
                List.of(new IngredientSpec(Ingredient.of(blank), 1)), "generic", id);
        var ink = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), new FluidStack(Fluids.WATER, 250));
        var recycle = new IronSpellBooksRecipe(ResourceLocation.parse("test:recycle_scroll"),
                IronSpellBooksRecipe.Machine.ALCHEMIST_CAULDRON, List.of(scroll), List.of(strictScroll),
                ink, "test:spell", 1);
        var handler = new IronSpellBooksRecipeHandler();
        var graph = new ImmutableRecipeGraph(Map.of(producer.output(), List.of(producer)));
        var terminalInputs = handler.getIngredients(recycle).stream()
                .map(ImmutableRecipeGraphProjector::projectIngredient).toList();
        var stock = Map.of(ImmutableRecipeGraphProjector.material(blank, true), 1);
        var prefix = PureRecipePlanner.resolve(graph, stock, terminalInputs, 16);
        assertTrue(prefix.feasible());
        assertEquals(List.of(id), prefix.steps().stream().map(PureRecipePlanner.PlannedStep::recipeId).toList());
        assertFalse(PureRecipePlanner.resolve(graph, Map.of(), terminalInputs, 16).feasible());
    }

    @Test
    void alchemistReportsCollectedInkAsFluidProduction()
            throws ReflectiveOperationException {
        ItemStack ink = FluidTokenItem.token(
                InkFluidTestFixtures.tokenItem(),
                new FluidStack(Fluids.WATER, 250)
        );
        IronAlchemistBatchDelegate delegate =
                new IronAlchemistBatchDelegate();
        Method record = IronAlchemistBatchDelegate.class
                .getDeclaredMethod(
                        "recordObservedFluid", ItemStack.class);
        record.setAccessible(true);

        record.invoke(delegate, ink);
        var observed = ProductionEvidence.from(delegate).takeObserved();

        assertEquals(1, observed.size());
        assertEquals(
                IntegrationResourceKey.ResourceKind.FLUID,
                observed.get(0).resource().kind());
        assertEquals(250L, observed.get(0).amount());
        assertTrue(ProductionEvidence.from(delegate).takeObserved().isEmpty());
    }

    @Test
    void readsModernSpellSlotShapeWithoutLinkingTheNewClass() {
        assertEquals(new IronSpellBooksRecipeCatalog.SpellScrollKey(
                        new ResourceLocation("test", "modern_spell"), 7),
                IronSpellBooksRecipeCatalog.spellEntryKey(
                        new ModernSpellSlot(new TestSpell("test:modern_spell"), 7, 0)));
    }

    @Test
    void rejectsMalformedSpellEntriesConservatively() {
        assertNull(IronSpellBooksRecipeCatalog.spellEntryKey(new Object()));
        assertNull(IronSpellBooksRecipeCatalog.spellEntryKey(
                new LegacySpellData(new TestSpell("not a resource id"), 2)));
    }

    public record TestSpell(String getSpellId) { }

    public record LegacySpellData(TestSpell getSpell, int getLevel) { }

    public record ModernSpellSlot(TestSpell getSpell, int getLevel, int index) { }
}
