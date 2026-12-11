package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.batch.*;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.*;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.model.*;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.runtime.*;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.*;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class CraftingConsolidatedTest3 {
    @Nested class GraphMaterialWakeIndexTest {
        private static final MaterialSource S1 = new MaterialSource.ProducerOutput(new OutputPortId(new NodeId(0), 0)),
                S2 = new MaterialSource.ProducerOutput(new OutputPortId(new NodeId(1), 0));
        private static BitSet bits(int... ps) { BitSet b = new BitSet(); for (int p : ps) b.set(p); return b; }

        @Test void readyConsumersAreRemovedFromEachSourceAfterLazyCompaction() {
            var idx = new GraphMaterialWakeIndex(); NodeId act = new NodeId(10), rdy = new NodeId(20), canc = new NodeId(30);
            idx.subscribe(S1, act, 2); idx.subscribe(S1, rdy, 5); idx.subscribe(S2, rdy, 5); idx.subscribe(S1, canc, 8); idx.subscribe(S1, act, 2);
            BitSet c = new BitSet(); idx.include(S1, c); assertEquals(bits(2, 5, 8), c);
            idx.unsubscribe(rdy); idx.unsubscribe(canc); c.clear(); idx.include(S1, c); assertEquals(bits(2), c);
            c.clear(); idx.include(S1, c); assertEquals(bits(2), c); c.clear(); idx.include(S2, c); assertEquals(new BitSet(), c);
        }

        @Test void blockedConsumersRemainSubscribedUntilExplicitlyUnsubscribed() {
            var idx = new GraphMaterialWakeIndex(); NodeId con = new NodeId(7); idx.subscribe(S1, con, 4); idx.subscribe(S2, con, 4);
            BitSet c = new BitSet(); idx.include(S1, c); assertEquals(bits(4), c); c.clear(); idx.include(S2, c); assertEquals(bits(4), c);
        }
    }

    @Nested class GraphVanillaBatchBudgetTest extends BootstrapTest {
        @Test void stableGraphBatchCostsOneOperationRegardlessOfExpandedExecutions() {
            var b = new VanillaCraftingTickBudget(8);
            assertEquals(114, AsyncCraftChain.claimGraphVanillaExecutions(b.allowance(8), 114, true)); assertEquals(1, b.used());
        }

        @Test void nonStableGraphNodeSlicesAcrossTicksInsteadOfWaitingForFullBudget() {
            int rem = 114, ticks = 0, tot = 0;
            while (rem > 0 && ticks < 20) {
                int g = AsyncCraftChain.claimGraphVanillaExecutions(new VanillaCraftingTickBudget(8).allowance(8), rem, false);
                assertTrue(g > 0 && g <= 8); rem -= g; tot += g; ticks++;
            }
            assertEquals(114, tot); assertEquals(0, rem); assertEquals(15, ticks);
        }

        @Test void durabilityGraphInputsKeepTheirPlannedPhysicalItemCount() {
            var specs = AsyncCraftChain.plannedDurabilityGraphSpecs(List.of(
                    new InputDemand(new InputPortId(new NodeId(0), 0), Ingredient.of(Items.IRON_PICKAXE), 2L, InputConsumption.durability(1L), new ItemStack(Items.IRON_PICKAXE)),
                    new InputDemand(new InputPortId(new NodeId(0), 1), Ingredient.of(Items.REDSTONE), 3L, InputConsumption.consumed(), new ItemStack(Items.REDSTONE))));
            assertEquals(2, specs.get(0).count()); assertEquals(InputConsumption.Kind.DURABILITY, specs.get(0).consumption().kind()); assertEquals(3, specs.get(1).count());
        }

        @Test void durabilityGraphSpecsFollowPortIndexNotResolutionOrder() {
            var specs = AsyncCraftChain.plannedDurabilityGraphSpecs(List.of(
                    new InputDemand(new InputPortId(new NodeId(0), 1), Ingredient.of(Items.IRON_PICKAXE), 1L, InputConsumption.durability(1L), new ItemStack(Items.IRON_PICKAXE)),
                    new InputDemand(new InputPortId(new NodeId(0), 0), Ingredient.of(Items.OAK_PLANKS), 1L, InputConsumption.consumed(), new ItemStack(Items.OAK_PLANKS))));
            assertEquals(InputConsumption.Kind.CONSUMED, specs.get(0).consumption().kind());
            assertEquals(InputConsumption.Kind.DURABILITY, specs.get(1).consumption().kind());
        }
    }

    @Nested class InitialMaterialPlanTest extends BootstrapTest {
        @Test void fluidAdmissionCountsNetExternalAmountNotUpstreamProduction() {
            MaterialKey w = MaterialKey.of(FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), new FluidStack(Fluids.WATER, 1)));
            var g = mock(CraftPlanGraph.class); when(g.nodes()).thenReturn(List.of()); when(g.rootDemands()).thenReturn(List.of());
            when(g.allocations()).thenReturn(List.of(
                    new MaterialAllocation(new AllocationId(0), new InputPortId(new NodeId(1), 0), new MaterialSource.InitialPool(w), w, 300),
                    new MaterialAllocation(new AllocationId(1), new InputPortId(new NodeId(1), 0), new MaterialSource.ProducerOutput(new OutputPortId(new NodeId(0), 0)), w, 700)));
            assertEquals(Map.of(w, 300L), InitialMaterialPlan.from(g).materials());
        }

        @Test void sumsInitialEdgesAndRootsWithoutChargingProducerOutputs() {
            MaterialKey iron = MaterialKey.of(new ItemStack(Items.IRON_INGOT)), gold = MaterialKey.of(new ItemStack(Items.GOLD_INGOT));
            var g = mock(CraftPlanGraph.class); when(g.nodes()).thenReturn(List.of());
            when(g.allocations()).thenReturn(List.of(
                    new MaterialAllocation(new AllocationId(0), new InputPortId(new NodeId(0), 0), new MaterialSource.InitialPool(iron), iron, Integer.MAX_VALUE),
                    new MaterialAllocation(new AllocationId(1), new InputPortId(new NodeId(1), 0), new MaterialSource.ProducerOutput(new OutputPortId(new NodeId(0), 0)), gold, 100)));
            when(g.rootDemands()).thenReturn(List.of(new RootDemand(Ingredient.of(Items.IRON_INGOT), 3, 0, iron.toStack(1), List.of(new RootAllocation(new MaterialSource.InitialPool(iron), iron, 3)))));
            assertEquals(Map.of(iron, (long) Integer.MAX_VALUE + 3), InitialMaterialPlan.from(g).materials());
        }
    }

    @Nested class InventoryProtectionPolicyTest extends BootstrapTest {
        @Test void protectsEnchantedDamagedAndNamedTools() {
            ItemStack ench = new ItemStack(Items.DIAMOND_PICKAXE); ench.enchant(Enchantments.BLOCK_EFFICIENCY, 1);
            ItemStack dmg = new ItemStack(Items.DIAMOND_PICKAXE); dmg.setDamageValue(1);
            ItemStack nam = new ItemStack(Items.DIAMOND_PICKAXE); nam.setHoverName(Component.literal("Mining tool"));
            assertTrue(InventoryProtectionPolicy.isProtectedBackpackItem(ench));
            assertTrue(InventoryProtectionPolicy.isProtectedBackpackItem(dmg));
            assertTrue(InventoryProtectionPolicy.isProtectedBackpackItem(nam));
            assertFalse(InventoryProtectionPolicy.isProtectedBackpackItem(new ItemStack(Items.DIAMOND_PICKAXE)));
        }

        @Test void broadIngredientsCannotConsumeProtectedBackpackEquipment() {
            ItemStack t = new ItemStack(Items.DIAMOND_PICKAXE); t.enchant(Enchantments.BLOCK_EFFICIENCY, 1);
            assertFalse(InventoryProtectionPolicy.mayUseFromBackpack(t, Ingredient.of(Items.DIAMOND_PICKAXE)));
        }
    }

    @Nested class MachineWaitNotifierTest {
        @Test void wholeCraftSendsOnlyTheFirstActionableWaitMessage() {
            var n = new MachineWaitNotifier(); ServerPlayer p = mock(ServerPlayer.class);
            Component r = Component.translatable("rsi.wr.info.waiting_wissen", "615", "1,000");
            n.notifyWait(p, null); n.notifyWait(p, r); n.notifyWait(p, r);
            n.notifyWait(p, Component.translatable("rsi.tlm.info.waiting_power", "1", "2"));
            verify(p, times(1)).sendSystemMessage(any(Component.class));
        }
    }

    @Nested class MaterialIdentityConsistencyTest extends BootstrapTest {
        @Test void reorderedCompoundsHaveOneCanonicalIdentityAcrossProjections() {
            ItemStack a = tagged(false), b = tagged(true); ResourceLocation dia = BuiltInRegistries.ITEM.getKey(Items.DIAMOND);
            assertEquals(MaterialKey.of(a), MaterialKey.of(b)); assertEquals(StackKey.of(a, true), StackKey.of(b, true));
            assertEquals(IngredientKey.of(a), IngredientKey.of(b));
            assertEquals(new MaterialRef(dia, a.getTag().toString()), new MaterialRef(dia, b.getTag().toString()));
            assertEquals(CanonicalNbt.exactSnbt(a.getTag()), MaterialKey.of(a).tag());
        }

        @Test void exactIdentityPreservesDefaultDamageTag() {
            ItemStack a = new ItemStack(Items.DIAMOND_SWORD), b = new ItemStack(Items.DIAMOND_SWORD); b.getOrCreateTag().putInt("Damage", 0);
            MaterialKey ka = MaterialKey.of(a), kb = MaterialKey.of(b);
            assertEquals(ka, kb); assertNotNull(ka.tag()); assertNotNull(kb.tag());
            assertEquals(StackKey.of(a, true), StackKey.of(b, true));
        }

        @Test void runtimeNbtCannotBecomeExactNbt() {
            ResourceLocation sw = BuiltInRegistries.ITEM.getKey(Items.DIAMOND_SWORD);
            assertNotEquals(new MaterialRef(sw, "", true), new MaterialRef(sw, "{Damage:0}"));
        }

        private static ItemStack tagged(boolean rev) {
            ItemStack s = new ItemStack(Items.DIAMOND); CompoundTag n = new CompoundTag(), t = new CompoundTag();
            ListTag l = new ListTag(); l.add(StringTag.valueOf("tail")); l.add(StringTag.valueOf("head"));
            if (rev) { n.putString("owner", "player"); n.putInt("level", 3); t.put("nested", n); t.put("list", l); t.putString("name", "canonical"); }
            else { t.putString("name", "canonical"); t.put("list", l); n.putInt("level", 3); n.putString("owner", "player"); t.put("nested", n); }
            s.setTag(t); return s;
        }
    }

    @Nested class MaterialLocksTest extends BootstrapTest {
        private static final ResourceLocation RECIPE = id("table");

        @Test void keyIsStableAcrossCandidateOrderAndScopedToRecipe() {
            Ingredient f = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS), r = Ingredient.of(Items.BIRCH_PLANKS, Items.OAK_PLANKS);
            assertEquals(MaterialLocks.key(RECIPE, f), MaterialLocks.key(RECIPE, r));
            assertNotEquals(MaterialLocks.key(RECIPE, f), MaterialLocks.key(id("child"), f));
        }

        @Test void legalSelectionNarrowsEveryEquivalentSlotToOneConcreteItem() {
            Ingredient p = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS); var locks = Map.of(MaterialLocks.key(RECIPE, p), new ItemStack(Items.OAK_PLANKS));
            for (Ingredient in : List.of(p, Ingredient.of(Items.BIRCH_PLANKS, Items.OAK_PLANKS))) {
                Ingredient nar = MaterialLocks.narrow(RECIPE, in, locks);
                assertTrue(IngredientMatcher.test(nar, new ItemStack(Items.OAK_PLANKS)));
                assertFalse(IngredientMatcher.test(nar, new ItemStack(Items.BIRCH_PLANKS)));
            }
        }

        @Test void serverCanonicalizesSelectionAndRejectsNonMember() {
            Ingredient p = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS); String k = MaterialLocks.key(RECIPE, p);
            ItemStack forged = new ItemStack(Items.OAK_PLANKS, 64); forged.getOrCreateTag().putString("client", "forged");
            Ingredient nar = MaterialLocks.narrow(RECIPE, p, Map.of(k, forged));
            assertFalse(nar.getItems()[0].hasTag()); assertEquals(1, nar.getItems()[0].getCount());
            assertThrows(IllegalArgumentException.class, () -> MaterialLocks.narrow(RECIPE, p, Map.of(k, new ItemStack(Items.DIAMOND))));
        }
    }

    @Nested class MaterialReservationPlannerTest extends BootstrapTest {
        @Test void reusableDurabilitySpecScalesByActualToolCapacity() {
            var s = MaterialReservationPlanner.scaleGraphSpecsForExecutions(List.of(new IngredientSpec(Ingredient.of(Items.IRON_SWORD), 1, InputConsumption.durability(1L))), 300);
            assertEquals(2, s.get(0).count()); assertEquals(InputConsumption.Kind.DURABILITY, s.get(0).consumption().kind());
        }
        @Test void singleExecutionKeepsThePlannedDurabilityItemCount() {
            var s = MaterialReservationPlanner.scaleGraphSpecsForExecutions(List.of(new IngredientSpec(Ingredient.of(Items.IRON_SWORD), 2, InputConsumption.durability(1L))), 1);
            assertEquals(2, s.get(0).count()); assertEquals(InputConsumption.Kind.DURABILITY, s.get(0).consumption().kind());
        }
        @Test void reusableCatalystIsNotMultipliedByExecutions() {
            assertEquals(1, MaterialReservationPlanner.scaleGraphSpecsForExecutions(List.of(new IngredientSpec(Ingredient.of(Items.DIAMOND), 1, InputConsumption.catalyst())), 64).get(0).count());
        }
        @Test void preservesEmptyPhysicalSlotsWhileScalingRealInputs() {
            var e = new IngredientSpec(Ingredient.EMPTY, 0);
            var s = MaterialReservationPlanner.scaleGraphSpecsForExecutions(List.of(e, new IngredientSpec(Ingredient.of(Items.IRON_BLOCK), 1), e), 3);
            assertEquals(3, s.size()); assertTrue(s.get(0).isEmpty()); assertEquals(3, s.get(1).count()); assertTrue(s.get(2).isEmpty());
        }
    }

    @Nested class PreparedDelegateOwnershipTest extends BootstrapTest {
        private static final ResourceLocation RECIPE = id("prepared_delegate");

        @Test void rejectedValidationReleasesPreparationResources() {
            var d = new TrackingDelegate(false, false); assertFalse(AsyncCraftChain.validatePreparedDelegate(d, null, RECIPE, null, BlockPos.ZERO)); assertEquals(1, d.releases);
        }
        @Test void validationExceptionReleasesPreparationResources() {
            var d = new TrackingDelegate(false, true); assertThrows(IllegalStateException.class, () -> AsyncCraftChain.validatePreparedDelegate(d, null, RECIPE, null, BlockPos.ZERO)); assertEquals(1, d.releases);
        }
        @Test void acceptedValidationTransfersPreparationOwnership() {
            var d = new TrackingDelegate(true, false); assertTrue(AsyncCraftChain.validatePreparedDelegate(d, null, RECIPE, null, BlockPos.ZERO)); assertEquals(0, d.releases);
        }
        @Test void preparedValidationUsesStructuredPreparationResult() {
            var d = new TrackingDelegate(false, true) { @Override public PreparationResult prepare(ServerPlayer p, ResourceLocation r, ResourceLocation dim, BlockPos pos) { return PreparationResult.ready(); } };
            assertTrue(AsyncCraftChain.validatePreparedDelegate(d, null, RECIPE, null, BlockPos.ZERO)); assertEquals(0, d.releases);
        }

        private static class TrackingDelegate implements IBatchDelegate, MachineOperation {
            final boolean ok, fail; int releases;
            TrackingDelegate(boolean ok, boolean fail) { this.ok = ok; this.fail = fail; }
            @Override public MachineOperation machineOperation() { return this; }
            @Override public boolean validateAndInit(ServerPlayer p, ResourceLocation r, ResourceLocation d, BlockPos pos) { if (fail) throw new IllegalStateException("fail"); return ok; }
            @Override public boolean start(OperationStartContext c) { return false; }
            @Override public CraftObservation observe(ServerLevel l) { return new CraftObservation(CraftPhase.WORKING); }
            @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(p -> ItemStack.EMPTY, outputContract()); }
            @Override public void releasePreparationResources() { releases++; }
            @Override public void recover(ServerPlayer p, String r) {}
            @Override public void cleanup(ServerPlayer p) {}
            @Override public BlockPos getMachinePos() { return BlockPos.ZERO; }
        }
    }
}
