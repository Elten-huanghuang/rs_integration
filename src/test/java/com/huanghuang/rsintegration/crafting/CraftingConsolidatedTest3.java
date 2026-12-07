package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.CanonicalNbt;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.graph.AllocationId;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.graph.InputPortId;
import com.huanghuang.rsintegration.crafting.graph.MaterialAllocation;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.Diagnostics;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class CraftingConsolidatedTest3 {
    @Nested
    class GraphMaterialWakeIndexTest {
        private static final MaterialSource FIRST_SOURCE =
                new MaterialSource.ProducerOutput(new OutputPortId(new NodeId(0), 0));
        private static final MaterialSource SECOND_SOURCE =
                new MaterialSource.ProducerOutput(new OutputPortId(new NodeId(1), 0));

        @Test
        void readyConsumersAreRemovedFromEachSourceAfterLazyCompaction() {
            GraphMaterialWakeIndex index = new GraphMaterialWakeIndex();
            NodeId active = new NodeId(10);
            NodeId ready = new NodeId(20);
            NodeId cancelled = new NodeId(30);
            index.subscribe(FIRST_SOURCE, active, 2);
            index.subscribe(FIRST_SOURCE, ready, 5);
            index.subscribe(SECOND_SOURCE, ready, 5);
            index.subscribe(FIRST_SOURCE, cancelled, 8);
            index.subscribe(FIRST_SOURCE, active, 2);

            BitSet candidates = new BitSet();
            index.include(FIRST_SOURCE, candidates);
            assertEquals(bits(2, 5, 8), candidates);

            index.unsubscribe(ready);
            index.unsubscribe(cancelled);
            candidates.clear();
            index.include(FIRST_SOURCE, candidates);
            assertEquals(bits(2), candidates);

            candidates.clear();
            index.include(FIRST_SOURCE, candidates);
            assertEquals(bits(2), candidates);

            candidates.clear();
            index.include(SECOND_SOURCE, candidates);
            assertEquals(new BitSet(), candidates);
        }

        @Test
        void blockedConsumersRemainSubscribedUntilExplicitlyUnsubscribed() {
            GraphMaterialWakeIndex index = new GraphMaterialWakeIndex();
            NodeId consumer = new NodeId(7);
            index.subscribe(FIRST_SOURCE, consumer, 4);
            index.subscribe(SECOND_SOURCE, consumer, 4);

            BitSet candidates = new BitSet();
            index.include(FIRST_SOURCE, candidates);
            assertEquals(bits(4), candidates);
            candidates.clear();
            index.include(SECOND_SOURCE, candidates);
            assertEquals(bits(4), candidates);
        }

        private static BitSet bits(int... positions) {
            BitSet result = new BitSet();
            for (int position : positions) result.set(position);
            return result;
        }
    }

    @Nested
    class GraphVanillaBatchBudgetTest extends BootstrapTest {

        @Test
        void stableGraphBatchCostsOneOperationRegardlessOfExpandedExecutions() {
            VanillaCraftingTickBudget budget = new VanillaCraftingTickBudget(8);
            assertEquals(114, AsyncCraftChain.claimGraphVanillaExecutions(
                    budget.allowance(8), 114, true));
            assertEquals(1, budget.used());
        }

        @Test
        void nonStableGraphNodeSlicesAcrossTicksInsteadOfWaitingForFullBudget() {
            int remaining = 114;
            int ticks = 0;
            int totalGranted = 0;
            while (remaining > 0 && ticks < 20) {
                VanillaCraftingTickBudget budget = new VanillaCraftingTickBudget(8);
                int granted = AsyncCraftChain.claimGraphVanillaExecutions(
                        budget.allowance(8), remaining, false);
                assertTrue(granted > 0 && granted <= 8);
                remaining -= granted;
                totalGranted += granted;
                ticks++;
            }
            assertEquals(114, totalGranted);
            assertEquals(0, remaining);
            assertEquals(15, ticks);
        }

        @Test
        void durabilityGraphInputsKeepTheirPlannedPhysicalItemCount() {
            List<InputDemand> inputs = List.of(
                    new InputDemand(
                            new InputPortId(new NodeId(0), 0),
                            Ingredient.of(Items.IRON_PICKAXE),
                            2L,
                            InputConsumption.durability(1L),
                            new ItemStack(Items.IRON_PICKAXE)),
                    new InputDemand(
                            new InputPortId(new NodeId(0), 1),
                            Ingredient.of(Items.REDSTONE),
                            3L,
                            InputConsumption.consumed(),
                            new ItemStack(Items.REDSTONE)));

            List<IngredientSpec> specs =
                    AsyncCraftChain.plannedDurabilityGraphSpecs(inputs);

            assertEquals(2, specs.get(0).count());
            assertEquals(InputConsumption.Kind.DURABILITY,
                    specs.get(0).consumption().kind());
            assertEquals(3, specs.get(1).count());
        }

        @Test
        void durabilityGraphSpecsFollowPortIndexNotResolutionOrder() {
            // 规划期先解析窄条件（工具=单物品），再解析宽的标签输入，
            // 于是 inputs 的解析顺序是 [工具, 原料]；派发必须还原成槽位顺序。
            List<InputDemand> inputs = List.of(
                    new InputDemand(
                            new InputPortId(new NodeId(0), 1),
                            Ingredient.of(Items.IRON_PICKAXE),
                            1L,
                            InputConsumption.durability(1L),
                            new ItemStack(Items.IRON_PICKAXE)),
                    new InputDemand(
                            new InputPortId(new NodeId(0), 0),
                            Ingredient.of(Items.OAK_PLANKS),
                            1L,
                            InputConsumption.consumed(),
                            new ItemStack(Items.OAK_PLANKS)));

            List<IngredientSpec> specs = AsyncCraftChain.plannedDurabilityGraphSpecs(inputs);

            assertEquals(InputConsumption.Kind.CONSUMED, specs.get(0).consumption().kind());
            assertEquals(InputConsumption.Kind.DURABILITY, specs.get(1).consumption().kind());
        }
    }

    @Nested
    class InitialMaterialPlanTest extends BootstrapTest {
        @Test
        void fluidAdmissionCountsNetExternalAmountNotUpstreamProduction() {
            MaterialKey water = MaterialKey.of(FluidTokenItem.token(InkFluidTestFixtures.tokenItem(),
                    new FluidStack(Fluids.WATER, 1)));
            CraftPlanGraph graph = mock(CraftPlanGraph.class);
            when(graph.nodes()).thenReturn(List.of());
            when(graph.rootDemands()).thenReturn(List.of());
            when(graph.allocations()).thenReturn(List.of(
                    new MaterialAllocation(new AllocationId(0), new InputPortId(new NodeId(1), 0),
                            new MaterialSource.InitialPool(water), water, 300),
                    new MaterialAllocation(new AllocationId(1), new InputPortId(new NodeId(1), 0),
                            new MaterialSource.ProducerOutput(new OutputPortId(new NodeId(0), 0)), water, 700)));
            assertEquals(Map.of(water, 300L), InitialMaterialPlan.from(graph).materials());
        }

        @Test
        void sumsInitialEdgesAndRootsWithoutChargingProducerOutputs() {
            MaterialKey iron = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
            MaterialKey gold = MaterialKey.of(new ItemStack(Items.GOLD_INGOT));
            CraftPlanGraph graph = mock(CraftPlanGraph.class);
            when(graph.nodes()).thenReturn(List.of());
            when(graph.allocations()).thenReturn(List.of(
                    new MaterialAllocation(new AllocationId(0), new InputPortId(new NodeId(0), 0),
                            new MaterialSource.InitialPool(iron), iron, (long) Integer.MAX_VALUE),
                    new MaterialAllocation(new AllocationId(1), new InputPortId(new NodeId(1), 0),
                            new MaterialSource.ProducerOutput(new OutputPortId(new NodeId(0), 0)), gold, 100)));
            when(graph.rootDemands()).thenReturn(List.of(new RootDemand(Ingredient.of(Items.IRON_INGOT),
                    3, 0, iron.toStack(1), List.of(new RootAllocation(new MaterialSource.InitialPool(iron), iron, 3)))));
            assertEquals(Map.of(iron, (long) Integer.MAX_VALUE + 3), InitialMaterialPlan.from(graph).materials());
        }

    }

    @Nested
    class InventoryProtectionPolicyTest extends BootstrapTest {

        @Test
        void protectsEnchantedDamagedAndNamedTools() {
            ItemStack enchanted = new ItemStack(Items.DIAMOND_PICKAXE);
            enchanted.enchant(Enchantments.BLOCK_EFFICIENCY, 1);
            ItemStack damaged = new ItemStack(Items.DIAMOND_PICKAXE);
            damaged.setDamageValue(1);
            ItemStack named = new ItemStack(Items.DIAMOND_PICKAXE);
            named.setHoverName(Component.literal("Mining tool"));

            assertTrue(InventoryProtectionPolicy.isProtectedBackpackItem(enchanted));
            assertTrue(InventoryProtectionPolicy.isProtectedBackpackItem(damaged));
            assertTrue(InventoryProtectionPolicy.isProtectedBackpackItem(named));
            assertFalse(InventoryProtectionPolicy.isProtectedBackpackItem(
                    new ItemStack(Items.DIAMOND_PICKAXE)));
        }

        @Test
        void broadIngredientsCannotConsumeProtectedBackpackEquipment() {
            ItemStack tool = new ItemStack(Items.DIAMOND_PICKAXE);
            tool.enchant(Enchantments.BLOCK_EFFICIENCY, 1);

            assertFalse(InventoryProtectionPolicy.mayUseFromBackpack(
                    tool, Ingredient.of(Items.DIAMOND_PICKAXE)));
        }
    }

    @Nested
    class MachineWaitNotifierTest {
        @Test
        void wholeCraftSendsOnlyTheFirstActionableWaitMessage() {
            MachineWaitNotifier notifier = new MachineWaitNotifier();
            ServerPlayer player = mock(ServerPlayer.class);
            Component reason = Component.translatable(
                    "rsi.wr.info.waiting_wissen", "615", "1,000");

            notifier.notifyWait(player, null);
            notifier.notifyWait(player, reason);
            notifier.notifyWait(player, reason);
            notifier.notifyWait(player, Component.translatable(
                    "rsi.tlm.info.waiting_power", "1", "2"));

            verify(player, times(1)).sendSystemMessage(any(Component.class));
        }
    }

    @Nested
    class MaterialIdentityConsistencyTest extends BootstrapTest {
        @Test
        void reorderedCompoundsHaveOneCanonicalIdentityAcrossProjections() {
            ItemStack first = tagged(false);
            ItemStack second = tagged(true);

            MaterialKey firstMaterial = MaterialKey.of(first);
            MaterialKey secondMaterial = MaterialKey.of(second);
            StackKey firstStack = StackKey.of(first, true);
            StackKey secondStack = StackKey.of(second, true);
            IngredientKey firstIngredient = IngredientKey.of(first);
            IngredientKey secondIngredient = IngredientKey.of(second);
            ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(Items.DIAMOND);
            MaterialRef firstRef = new MaterialRef(itemId, first.getTag().toString());
            MaterialRef secondRef = new MaterialRef(itemId, second.getTag().toString());

            assertEquals(firstMaterial, secondMaterial);
            assertEquals(firstStack, secondStack);
            assertEquals(firstIngredient, secondIngredient);
            assertEquals(firstRef, secondRef);
            assertEquals(CanonicalNbt.exactSnbt(first.getTag()), firstMaterial.tag());
        }

        @Test
        void exactIdentityPreservesDefaultDamageTag() {
            ItemStack plain = new ItemStack(Items.DIAMOND_SWORD);
            ItemStack pristine = new ItemStack(Items.DIAMOND_SWORD);
            pristine.getOrCreateTag().putInt("Damage", 0);

            MaterialKey plainKey = MaterialKey.of(plain);
            MaterialKey pristineKey = MaterialKey.of(pristine);

            assertEquals(plainKey, pristineKey);
            assertNotNull(plainKey.tag());
            assertNotNull(pristineKey.tag());
            assertEquals(
                    StackKey.of(plain, true),
                    StackKey.of(pristine, true));
        }

        @Test
        void runtimeNbtCannotBecomeExactNbt() {
            ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(Items.DIAMOND_SWORD);

            MaterialRef runtime = new MaterialRef(itemId, "", true);
            MaterialRef exact = new MaterialRef(itemId, "{Damage:0}");

            assertNotEquals(runtime, exact);
        }

        private static ItemStack tagged(boolean reverse) {
            ItemStack stack = new ItemStack(Items.DIAMOND);
            CompoundTag nested = new CompoundTag();
            CompoundTag tag = new CompoundTag();
            if (reverse) {
                nested.putString("owner", "player");
                nested.putInt("level", 3);
                tag.put("nested", nested);
                ListTag list = new ListTag();
                list.add(net.minecraft.nbt.StringTag.valueOf("tail"));
                list.add(net.minecraft.nbt.StringTag.valueOf("head"));
                tag.put("list", list);
                tag.putString("name", "canonical");
            } else {
                tag.putString("name", "canonical");
                ListTag list = new ListTag();
                list.add(net.minecraft.nbt.StringTag.valueOf("tail"));
                list.add(net.minecraft.nbt.StringTag.valueOf("head"));
                tag.put("list", list);
                nested.putInt("level", 3);
                nested.putString("owner", "player");
                tag.put("nested", nested);
            }
            stack.setTag(tag);
            return stack;
        }
    }

    @Nested
    class MaterialLocksTest extends BootstrapTest {
        private static final ResourceLocation RECIPE = new ResourceLocation("test", "table");

        @Test
        void keyIsStableAcrossCandidateOrderAndScopedToRecipe() {
            Ingredient first = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS);
            Ingredient reversed = Ingredient.of(Items.BIRCH_PLANKS, Items.OAK_PLANKS);

            assertEquals(MaterialLocks.key(RECIPE, first), MaterialLocks.key(RECIPE, reversed));
            assertNotEquals(MaterialLocks.key(RECIPE, first),
                    MaterialLocks.key(new ResourceLocation("test", "child"), first));
        }

        @Test
        void legalSelectionNarrowsEveryEquivalentSlotToOneConcreteItem() {
            boolean diagnosticsEnabled = Diagnostics.isEnabled();
            // 纯测试没有 FML 模组实例，启用独立诊断器以避开模组日志入口。
            Diagnostics.setEnabled(true);
            try {
                Ingredient planks = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS);
                String key = MaterialLocks.key(RECIPE, planks);
                ResolutionContext context = new ResolutionContext(null, Map.of(),
                        List.of(new ItemStack(Items.OAK_PLANKS, 3),
                                new ItemStack(Items.BIRCH_PLANKS, 64)), null)
                        .withMaterialLocks(Map.of(key, new ItemStack(Items.OAK_PLANKS)));

                Ingredient firstSlot = context.lockedIngredient(RECIPE, planks);
                Ingredient secondSlot = context.lockedIngredient(RECIPE, planks);

                assertEquals(3, context.countMatching(firstSlot));
                assertEquals(3, context.countMatching(secondSlot));
                assertFalse(IngredientMatcher.test(firstSlot, new ItemStack(Items.BIRCH_PLANKS)));
            } finally {
                Diagnostics.setEnabled(diagnosticsEnabled);
                Diagnostics.clear();
            }
        }

        @Test
        void serverCanonicalizesSelectionAndRejectsNonMember() {
            Ingredient planks = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS);
            String key = MaterialLocks.key(RECIPE, planks);
            ItemStack forged = new ItemStack(Items.OAK_PLANKS, 64);
            CompoundTag clientOnly = new CompoundTag();
            clientOnly.putString("client", "forged");
            forged.setTag(clientOnly);

            Ingredient narrowed = MaterialLocks.narrow(RECIPE, planks, Map.of(key, forged));
            assertFalse(narrowed.getItems()[0].hasTag());
            assertEquals(1, narrowed.getItems()[0].getCount());
            assertThrows(IllegalArgumentException.class, () -> MaterialLocks.narrow(
                    RECIPE, planks, Map.of(key, new ItemStack(Items.DIAMOND))));
        }
    }

    @Nested
    class MaterialReservationPlannerTest extends BootstrapTest {
        @Test
        void reusableDurabilitySpecScalesByActualToolCapacity() {
            IngredientSpec tool = new IngredientSpec(
                    Ingredient.of(Items.IRON_SWORD), 1, InputConsumption.durability(1L));

            List<IngredientSpec> scaled = MaterialReservationPlanner.scaleGraphSpecsForExecutions(
                    List.of(tool),
                    300);

            assertEquals(2, scaled.get(0).count());
            assertEquals(InputConsumption.Kind.DURABILITY,
                    scaled.get(0).consumption().kind());
        }

        @Test
        void singleExecutionKeepsThePlannedDurabilityItemCount() {
            // 规划阶段已经把"执行这么多次需要几件工具"换算成物理件数，
            // 再按 1 次执行重算会被压成 1 件，导致砧板等机器只预留一把工具。
            IngredientSpec tool = new IngredientSpec(
                    Ingredient.of(Items.IRON_SWORD), 2, InputConsumption.durability(1L));

            List<IngredientSpec> scaled = MaterialReservationPlanner.scaleGraphSpecsForExecutions(
                    List.of(tool),
                    1);

            assertEquals(2, scaled.get(0).count());
            assertEquals(InputConsumption.Kind.DURABILITY,
                    scaled.get(0).consumption().kind());
        }

        @Test
        void reusableCatalystIsNotMultipliedByExecutions() {
            IngredientSpec catalyst = new IngredientSpec(
                    Ingredient.of(Items.DIAMOND), 1, InputConsumption.catalyst());

            List<IngredientSpec> scaled = MaterialReservationPlanner.scaleGraphSpecsForExecutions(
                    List.of(catalyst),
                    64);

            assertEquals(1, scaled.get(0).count());
        }

        @Test
        void preservesEmptyPhysicalSlotsWhileScalingRealInputs() {
            IngredientSpec emptySlot = new IngredientSpec(Ingredient.EMPTY, 0);
            IngredientSpec iron = new IngredientSpec(Ingredient.of(Items.IRON_BLOCK), 1);

            List<IngredientSpec> scaled = MaterialReservationPlanner.scaleGraphSpecsForExecutions(
                    List.of(emptySlot, iron, emptySlot),
                    3);

            assertEquals(3, scaled.size());
            assertTrue(scaled.get(0).isEmpty());
            assertEquals(3, scaled.get(1).count());
            assertTrue(scaled.get(2).isEmpty());
        }

    }

    @Nested
    class PreparedDelegateOwnershipTest extends BootstrapTest {

        private static final ResourceLocation RECIPE = new ResourceLocation("test", "prepared_delegate");

        @Test
        void rejectedValidationReleasesPreparationResources() {
            TrackingDelegate delegate = new TrackingDelegate(false, false);

            boolean valid = AsyncCraftChain.validatePreparedDelegate(
                    delegate, null, RECIPE, null, BlockPos.ZERO);

            assertTrue(!valid);
            assertEquals(1, delegate.preparationReleases);
        }

        @Test
        void validationExceptionReleasesPreparationResources() {
            TrackingDelegate delegate = new TrackingDelegate(false, true);

            assertThrows(IllegalStateException.class, () ->
                    AsyncCraftChain.validatePreparedDelegate(
                            delegate, null, RECIPE, null, BlockPos.ZERO));

            assertEquals(1, delegate.preparationReleases);
        }

        @Test
        void acceptedValidationTransfersPreparationOwnership() {
            TrackingDelegate delegate = new TrackingDelegate(true, false);

            boolean valid = AsyncCraftChain.validatePreparedDelegate(
                    delegate, null, RECIPE, null, BlockPos.ZERO);

            assertTrue(valid);
            assertEquals(0, delegate.preparationReleases);
        }

        @Test
        void preparedValidationUsesStructuredPreparationResult() {
            TrackingDelegate delegate = new TrackingDelegate(false, true) {
                @Override
                public PreparationResult prepare(ServerPlayer player, ResourceLocation recipeId,
                                                 ResourceLocation dimension, BlockPos position) {
                    return PreparationResult.ready();
                }
            };

            assertTrue(AsyncCraftChain.validatePreparedDelegate(
                    delegate, null, RECIPE, null, BlockPos.ZERO));
            assertEquals(0, delegate.preparationReleases);
        }

        private static class TrackingDelegate implements IBatchDelegate, MachineOperation {
            @Override public MachineOperation machineOperation() { return this; }

            private final boolean validationResult;
            private final boolean throwDuringValidation;
            private int preparationReleases;

            private TrackingDelegate(boolean validationResult, boolean throwDuringValidation) {
                this.validationResult = validationResult;
                this.throwDuringValidation = throwDuringValidation;
            }

            @Override
            public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                           ResourceLocation dim, BlockPos pos) {
                if (throwDuringValidation) throw new IllegalStateException("validation failed");
                return validationResult;
            }

            @Override public boolean start(OperationStartContext context) { return false; }
            @Override public CraftObservation observe(ServerLevel level) { return new CraftObservation(false ? CraftPhase.DONE : CraftPhase.WORKING); }
            @Override public OperationOutputSource outputSource() {
                return OperationOutputSource.single(player -> ItemStack.EMPTY, outputContract());
            }
            @Override public void releasePreparationResources() { preparationReleases++; }
            @Override public void recover(ServerPlayer player, String reason) {}
            @Override public void cleanup(ServerPlayer player) {}
            @Override public BlockPos getMachinePos() { return BlockPos.ZERO; }
        }
    }

}
