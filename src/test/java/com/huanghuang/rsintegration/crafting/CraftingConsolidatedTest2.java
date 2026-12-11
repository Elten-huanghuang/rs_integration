package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.execution.CollectedOutput;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.graph.*;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.runtime.CraftProductionHistory;
import com.huanghuang.rsintegration.crafting.runtime.CraftTickWindow;
import com.huanghuang.rsintegration.crafting.support.CraftingText;
import com.huanghuang.rsintegration.mods.farmingforblockheads.MarketRecipeWrapper;
import com.huanghuang.rsintegration.mods.malum.LodestoneRecipeInputs;
import com.huanghuang.rsintegration.recipe.RecipeOutputIdentity;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.mockito.Mockito.*;

class CraftingConsolidatedTest2 {
    @Nested class LodestoneIngredientWithCountProbeTest extends BootstrapTest {
        @Test void missingOptionalLodestoneClassIsCached() {
            boolean avail = false;
            try { Class.forName("team.lodestar.lodestone.systems.recipe.IngredientWithCount", false, LodestoneRecipeInputs.class.getClassLoader()); avail = true; }
            catch (ClassNotFoundException ignored) {}
            assumeFalse(avail, "Requires Lodestone absent");
            assertNull(LodestoneRecipeInputs.extractLodestoneIngredients(new Object()));
            Object first = RsiTestKit.getStaticField(LodestoneRecipeInputs.class, "ingredientWithCountProbe");
            assertNotNull(first);
            assertNull(LodestoneRecipeInputs.extractLodestoneIngredients(new Object()));
            assertSame(first, RsiTestKit.getStaticField(LodestoneRecipeInputs.class, "ingredientWithCountProbe"));
        }
    }

    @Nested class CraftingMissingMaterialNameTest extends BootstrapTest {
        @Test void potionCharmTemplateSuppliesTheMissingPotionNameArgument() {
            var charm = assertInstanceOf(TranslatableContents.class, CraftingText.missingMaterialName("item.apotheosis.potion_charm").getContents());
            assertEquals("item.apotheosis.potion_charm", charm.getKey()); assertEquals(1, charm.getArgs().length);
            var pot = assertInstanceOf(TranslatableContents.class, assertInstanceOf(Component.class, charm.getArgs()[0]).getContents());
            assertEquals("item.minecraft.potion", pot.getKey());
        }

        @Test void ordinaryItemNameDoesNotReceiveSpuriousArguments() {
            var c = assertInstanceOf(TranslatableContents.class, CraftingText.missingMaterialName("item.minecraft.iron_ingot").getContents());
            assertEquals("item.minecraft.iron_ingot", c.getKey()); assertEquals(0, c.getArgs().length);
        }

        @Test void plannerItemIdsBecomeClientTranslationKeys() {
            assertEquals("item.minecraft.iron_ingot", CraftingText.missingMaterialKey(ResourceLocation.parse("minecraft:iron_ingot")));
            assertEquals("missing_mod:unknown_item", CraftingText.missingMaterialKey(ResourceLocation.parse("missing_mod:unknown_item")));
        }
    }

    @Nested class CraftPlanningRevisionTest extends BootstrapTest {
        private static CraftPlanGraph graph(long rev) {
            NodeId n = new NodeId(0); MaterialKey tgt = MaterialKey.of(new ItemStack(Items.STICK));
            return new CraftPlanGraph(1, List.of(new CraftNode(n, id("node"), "generic", ResourceLocation.parse("minecraft:crafting"), 1, List.of(), List.of(), false, null, null, List.of(), List.of())),
                    List.of(), List.of(new RootDemand(Ingredient.of(Items.STICK), 1, 0, new ItemStack(Items.STICK), List.of(new RootAllocation(new MaterialSource.InitialPool(tgt), tgt, 1)))), List.of(), List.of(n), rev);
        }

        @Test void bumpInvalidatesExistingGraphButNotRunningSettlement() {
            var g = graph(CraftPlanningRevision.current()); assertTrue(CraftPlanningRevision.isCurrent(g.planningRevision()));
            var sched = new DagScheduler(g); var set = new AtomicInteger();
            Queue<ConcurrentNodeExecutor.Observation> obs = new ArrayDeque<>(List.of(ConcurrentNodeExecutor.Observation.WORKING, ConcurrentNodeExecutor.Observation.SUCCEEDED));
            var exec = new ConcurrentNodeExecutor(sched, n -> ConcurrentNodeExecutor.StartResult.started(obs::remove), 1, n -> false,
                    (n, w) -> { set.incrementAndGet(); return ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED; });
            exec.tick(); assertEquals(DagScheduler.NodeState.RUNNING, sched.state(new NodeId(0)));
            CraftPlanningRevision.bump(); assertFalse(CraftPlanningRevision.isCurrent(g.planningRevision()));
            exec.tick(); exec.tick(); assertEquals(1, set.get()); assertTrue(sched.allSucceeded());
        }

        @Test void newGraphCapturesCurrentRevision() {
            CraftPlanningRevision.bump(); assertTrue(CraftPlanningRevision.isCurrent(graph(CraftPlanningRevision.current()).planningRevision()));
        }
    }

    @Nested class CraftProductionHistoryTest extends BootstrapTest {
        @Test void countsActualVariantsAndLargeBatchesButNotReturnedInputs() {
            var h = new CraftProductionHistory();
            ItemStack mid = new ItemStack(Items.IRON_INGOT, 3), var = mid.copyWithCount(1); var.getOrCreateTag().putInt("variant", 1);
            var vk = IntegrationResourceKey.item(var);
            h.record(mid); h.record(var, OutputKind.SECONDARY); h.record(var, 3_000_000_000L);
            h.record(CollectedOutput.primary(vk, 4, id("result")));
            h.record(new ItemStack(Items.BUCKET), OutputKind.CONTAINER); h.record(new ItemStack(Items.DIAMOND), OutputKind.CATALYST_RETURN);
            mid.shrink(2); var.getOrCreateTag().putInt("variant", 2);
            var snap = h.snapshot();
            assertEquals(Map.of(IntegrationResourceKey.item(mid), 3L, vk, 3_000_000_005L), snap);
            assertThrows(UnsupportedOperationException.class, snap::clear);
        }
    }

    @Nested class CraftTickWindowTest {
        @Test void immediateSubmissionsShareTheSameTickBudget() {
            var w = new CraftTickWindow(42L, System.nanoTime(), 1_000_000_000L, 10); UUID a = UUID.randomUUID(), b = UUID.randomUUID();
            var a1 = w.allowance(a, 8); assertEquals(8, a1.claimUpTo(8)); w.record(a, a1.used());
            assertEquals(2, w.remainingVanillaOperations(b, 8));
            var a2 = w.allowance(b, 8); assertEquals(2, a2.claimUpTo(8)); w.record(b, a2.used());
            assertEquals(10, w.usedVanillaOperations()); assertEquals(0, w.remainingVanillaOperations(a, 8));
        }

        @Test void repeatedPumpCannotReusePerChainAllowance() {
            var w = new CraftTickWindow(7L, System.nanoTime(), 1_000_000_000L, 24); UUID c = UUID.randomUUID();
            var a1 = w.allowance(c, 5); assertEquals(5, a1.claimUpTo(5)); w.record(c, a1.used());
            assertEquals(0, w.remainingVanillaOperations(c, 5)); assertEquals(0, w.allowance(c, 5).claimUpTo(5));
        }

        @Test void eachChainReceivesAtMostOneLogicalAdvancePerTickWindow() {
            var w = new CraftTickWindow(9L, System.nanoTime(), 1_000_000_000L, 24); UUID c = UUID.randomUUID();
            assertFalse(w.alreadyAdvanced(c)); w.markAdvanced(c); assertTrue(w.alreadyAdvanced(c));
        }

        @Test void liveWindowReportsRemainingTimeAndExpiredWindowDoesNot() {
            assertTrue(new CraftTickWindow(1L, System.nanoTime(), 1_000_000_000L, 8).hasTime());
            assertFalse(new CraftTickWindow(2L, System.nanoTime() - 1_000_000L, 1L, 8).hasTime());
        }
    }

    @Nested class CraftingCatalystStateTest extends BootstrapTest {
        private static final NodeId NODE = new NodeId(0);
        private static List<IngredientSpec> specs() { return List.of(new IngredientSpec(Ingredient.of(Items.TOTEM_OF_UNDYING), 1, DemandRole.CATALYST), new IngredientSpec(Ingredient.of(Items.TOTEM_OF_UNDYING), 1, DemandRole.CATALYST)); }
        private static OutputDeclaration out(int idx, InputPortId in, ItemStack orig) { return OutputDeclaration.item(new OutputPortId(NODE, idx), MaterialKey.of(orig), 1, OutputKind.CATALYST_RETURN, 1, 1, OutputProbability.guaranteed(), false, in); }
        private static ItemStack charged(int souls, String id) { ItemStack s = new ItemStack(Items.TOTEM_OF_UNDYING); s.getOrCreateTag().putInt("Souls", souls); s.getOrCreateTag().putString("identity", id); return s; }

        @Test void mergedCatalystPortKeepsEachSelectedItemsActualNbt() {
            ItemStack f = charged(86, "first"), s = charged(60, "second"), fr = charged(64, "first"), sr = charged(38, "second");
            InputPortId in = new InputPortId(NODE, 0);
            var st = new CraftingCatalystState(List.of(new InputDemand(in, Ingredient.of(Items.TOTEM_OF_UNDYING), 2, DemandRole.CATALYST, f)));
            st.record(specs(), new ItemStack[]{f, s}, List.of(fr, sr));
            var inv = new ArrayList<>(List.of(sr.copy(), fr.copy())); OutputDeclaration o1 = out(0, in, f), o2 = out(1, in, s);
            assertTrue(st.tracks(o1) && st.tracks(o2)); assertEquals(1, st.returnedQuantity(o1)); assertEquals(1, st.returnedQuantity(o2));
            assertTrue(ItemStack.isSameItemSameTags(fr, st.removeReturned(o1, inv).get(0)));
            assertTrue(ItemStack.isSameItemSameTags(sr, st.removeReturned(o2, inv).get(0))); assertTrue(inv.stream().allMatch(ItemStack::isEmpty));
        }

        @Test void sameItemCatalystsBindToTheirSelectedGraphPortsBeforeFallingBackToOrder() {
            ItemStack f = charged(86, "first"), s = charged(60, "second"), fr = charged(64, "first"), sr = charged(38, "second");
            InputPortId sp = new InputPortId(NODE, 0), fp = new InputPortId(NODE, 1);
            var st = new CraftingCatalystState(List.of(new InputDemand(sp, StrictNBTIngredient.of(s), 1, DemandRole.CATALYST, s), new InputDemand(fp, StrictNBTIngredient.of(f), 1, DemandRole.CATALYST, f)));
            st.record(specs(), new ItemStack[]{f, s}, List.of(fr, sr)); var inv = new ArrayList<>(List.of(fr.copy(), sr.copy()));
            assertTrue(ItemStack.isSameItemSameTags(sr, st.removeReturned(out(0, sp, s), inv).get(0)));
            assertTrue(ItemStack.isSameItemSameTags(fr, st.removeReturned(out(1, fp, f), inv).get(0))); assertTrue(inv.stream().allMatch(ItemStack::isEmpty));
        }

        @Test void changedCatalystDoesNotTakeAnotherSlotsExactGraphPort() {
            ItemStack fp = charged(100, "first"), fa = charged(84, "first"), s = charged(80, "second"), fr = charged(62, "first"), sr = charged(58, "second");
            InputPortId sp = new InputPortId(NODE, 0), fPort = new InputPortId(NODE, 1);
            var st = new CraftingCatalystState(List.of(new InputDemand(sp, StrictNBTIngredient.of(s), 1, DemandRole.CATALYST, s), new InputDemand(fPort, StrictNBTIngredient.of(fp), 1, DemandRole.CATALYST, fp)));
            st.record(specs(), new ItemStack[]{fa, s}, List.of(fr, sr)); var inv = new ArrayList<>(List.of(fr.copy(), sr.copy()));
            assertTrue(ItemStack.isSameItemSameTags(fr, st.removeReturned(out(0, fPort, fp), inv).get(0)));
            assertTrue(ItemStack.isSameItemSameTags(sr, st.removeReturned(out(1, sp, s), inv).get(0))); assertTrue(inv.stream().allMatch(ItemStack::isEmpty));
        }
    }

    @Nested class HiddenRecipeOutputTest extends BootstrapTest {
        private static ItemStack taggedSword() { ItemStack s = new ItemStack(Items.DIAMOND_SWORD); s.getOrCreateTag().putInt("Damage", 0); return s; }

        @Test void marketExchangeDoesNotTreatPaymentAsHiddenOutput() {
            ItemStack c = new ItemStack(Items.COMPASS);
            var decl = RecipeOutputIdentity.resolveDeclaredOutput(new MarketRecipeWrapper(UUID.nameUUIDFromBytes("market-payment".getBytes()), c, taggedSword()), c.copy(), null);
            assertEquals(Items.COMPASS, decl.getItem()); assertFalse(decl.hasTag());
        }

        @Test void taggedCatalystFieldIsIgnoredWhenItemDiffers() {
            ItemStack c = new ItemStack(Items.COMPASS); var rec = new FakeRecipe(id("hidden_output/catalyst"), c, taggedSword());
            assertEquals(Items.COMPASS, RecipeOutputIdentity.resolveDeclaredOutput(rec, c.copy(), null).getItem());
            assertTrue(RecipeOutputIdentity.extractHiddenOutput(rec, c.copy()).isEmpty());
        }

        @Test void cachedHiddenOutputIsIgnoredWhenItemDiffers() {
            ItemStack c = new ItemStack(Items.COMPASS); var rec = new FakeRecipe(id("hidden_output/cache"), c, taggedSword());
            assertEquals(Items.DIAMOND_SWORD, RecipeOutputIdentity.extractHiddenOutput(rec).getItem());
            assertTrue(RecipeOutputIdentity.extractHiddenOutput(rec, c.copy()).isEmpty());
        }

        @Test void sameItemTaggedResultIsStillFound() {
            ItemStack plain = new ItemStack(Items.COMPASS), tag = new ItemStack(Items.COMPASS); tag.getOrCreateTag().putInt("CustomModelData", 7);
            var decl = RecipeOutputIdentity.resolveDeclaredOutput(new FakeRecipe(id("hidden_output/same_item"), plain, tag), plain.copy(), null);
            assertEquals(Items.COMPASS, decl.getItem()); assertTrue(decl.hasTag()); assertEquals(7, decl.getTag().getInt("CustomModelData"));
        }

        private record FakeRecipe(ResourceLocation id, ItemStack result, ItemStack extra) implements Recipe<Container> {
            @Override public boolean matches(Container c, Level l) { return false; }
            @Override public ItemStack assemble(Container c, RegistryAccess a) { return result.copy(); }
            @Override public boolean canCraftInDimensions(int w, int h) { return true; }
            @Override public ItemStack getResultItem(RegistryAccess a) { return result.copy(); }
            @Override public ResourceLocation getId() { return id; }
            @Override public RecipeSerializer<?> getSerializer() { return null; }
            @Override public RecipeType<?> getType() { return null; }
            @Override public NonNullList<Ingredient> getIngredients() { return NonNullList.withSize(1, Ingredient.EMPTY); }
        }
    }

    @Nested class RecipePreferenceKeysTest extends BootstrapTest {
        @Test void taggedVariantsHaveDistinctStablePreferenceKeys() {
            ItemStack a = new ItemStack(Items.DIAMOND), b = new ItemStack(Items.DIAMOND);
            a.getOrCreateTag().putString("gem", "apotheosis:core/warlord"); b.getOrCreateTag().putString("gem", "apotheosis:core/samurai");
            var fk = ResourceLocation.parse("rs_integration:stack/336c58049a6236a99917a0fe124d86ac");
            assertEquals(fk, PlanningPreferences.preferenceKey(a));
            assertEquals(fk, PlanningPreferences.preferenceKey(new MaterialRef(ResourceLocation.parse("minecraft:diamond"), "{gem:\"apotheosis:core/warlord\"}")));
            assertEquals(fk, PlanningPreferences.preferenceKey(a.copy())); assertNotEquals(fk, PlanningPreferences.preferenceKey(b));
            assertTrue(PlanningPreferences.isStackPreferenceKey(fk));
        }
        @Test void untaggedStacksKeepLegacyItemKey() {
            assertEquals(ResourceLocation.parse("minecraft:diamond"), PlanningPreferences.preferenceKey(new ItemStack(Items.DIAMOND)));
        }
    }

    @Nested class ExtractionLedgerBatchAvailabilityTest extends BootstrapTest {
        @Test void batchAvailabilityAggregatesAcrossIntSizedStacksWithoutOverflow() {
            Inventory inv = new Inventory(mock(Player.class));
            inv.setItem(0, new ItemStack(Items.COBBLESTONE, 1_500_000_000)); inv.setItem(1, new ItemStack(Items.COBBLESTONE, 1_500_000_000));
            ServerPlayer p = mock(ServerPlayer.class); when(p.getInventory()).thenReturn(inv);
            try (var ledger = ExtractionLedger.external()) { assertEquals(3_000_000_000L, ledger.countAvailableExactForBatch(new ItemStack(Items.COBBLESTONE), p)); }
        }
    }
}
