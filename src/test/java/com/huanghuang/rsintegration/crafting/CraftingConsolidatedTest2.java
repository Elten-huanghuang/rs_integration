package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.recipe.RecipeOutputIdentity;
import com.huanghuang.rsintegration.crafting.support.CraftingText;
import com.huanghuang.rsintegration.mods.malum.LodestoneRecipeInputs;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.execution.CollectedOutput;
import com.huanghuang.rsintegration.crafting.graph.ConcurrentNodeExecutor;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.DagScheduler;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.graph.InputPortId;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.crafting.graph.OutputKind;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.graph.OutputProbability;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.mods.farmingforblockheads.MarketRecipeWrapper;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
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
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class CraftingConsolidatedTest2 {
    @Nested
    class LodestoneIngredientWithCountProbeTest extends BootstrapTest {

        private static final String INGREDIENT_WITH_COUNT_CLASS =
                "team.lodestar.lodestone.systems.recipe.IngredientWithCount";

        @Test
        void missingOptionalLodestoneClassIsCached() throws ReflectiveOperationException {
            boolean classAvailable;
            try {
                Class.forName(INGREDIENT_WITH_COUNT_CLASS, false,
                        LodestoneRecipeInputs.class.getClassLoader());
                classAvailable = true;
            } catch (ClassNotFoundException expected) {
                classAvailable = false;
            }
            assumeFalse(classAvailable, "This regression test requires Lodestone to be absent");

            assertNull(LodestoneRecipeInputs.extractLodestoneIngredients(new Object()));
            Field probeField = LodestoneRecipeInputs.class.getDeclaredField("ingredientWithCountProbe");
            probeField.setAccessible(true);
            Object firstProbe = probeField.get(null);
            assertNotNull(firstProbe);

            assertNull(LodestoneRecipeInputs.extractLodestoneIngredients(new Object()));
            assertSame(firstProbe, probeField.get(null));
        }
    }

    @Nested
    class CraftingMissingMaterialNameTest extends BootstrapTest {

        @Test
        void potionCharmTemplateSuppliesTheMissingPotionNameArgument() {
            Component name = CraftingText.missingMaterialName(
                    "item.apotheosis.potion_charm");

            TranslatableContents charm = assertInstanceOf(
                    TranslatableContents.class, name.getContents());
            assertEquals("item.apotheosis.potion_charm", charm.getKey());
            assertEquals(1, charm.getArgs().length);

            Component potionName = assertInstanceOf(Component.class, charm.getArgs()[0]);
            TranslatableContents potion = assertInstanceOf(
                    TranslatableContents.class, potionName.getContents());
            assertEquals("item.minecraft.potion", potion.getKey());
        }

        @Test
        void ordinaryItemNameDoesNotReceiveSpuriousArguments() {
            Component name = CraftingText.missingMaterialName("item.minecraft.iron_ingot");

            TranslatableContents contents = assertInstanceOf(
                    TranslatableContents.class, name.getContents());
            assertEquals("item.minecraft.iron_ingot", contents.getKey());
            assertEquals(0, contents.getArgs().length);
        }

        @Test
        void plannerItemIdsBecomeClientTranslationKeys() {
            assertEquals("item.minecraft.iron_ingot", CraftingText.missingMaterialKey(
                    new ResourceLocation("minecraft", "iron_ingot")));
            assertEquals("missing_mod:unknown_item", CraftingText.missingMaterialKey(
                    new ResourceLocation("missing_mod", "unknown_item")));
        }
    }

    @Nested
    class CraftPlanningRevisionTest extends BootstrapTest {

        @Test
        void bumpInvalidatesExistingGraphButNotRunningSettlement() {
            long revision = CraftPlanningRevision.current();
            CraftPlanGraph graph = graph(revision);
            assertTrue(CraftPlanningRevision.isCurrent(graph.planningRevision()));

            DagScheduler scheduler = new DagScheduler(graph);
            AtomicInteger settlements = new AtomicInteger();
            Queue<ConcurrentNodeExecutor.Observation> observations = new ArrayDeque<>(
                    List.of(ConcurrentNodeExecutor.Observation.WORKING,
                            ConcurrentNodeExecutor.Observation.SUCCEEDED));
            ConcurrentNodeExecutor executor = new ConcurrentNodeExecutor(scheduler,
                    node -> ConcurrentNodeExecutor.StartResult.started(new ConcurrentNodeExecutor.Worker() {
                        @Override public ConcurrentNodeExecutor.Observation observe() {
                            return observations.remove();
                        }
                    }), 1, node -> false,
                    (node, worker) -> {
                        settlements.incrementAndGet();
                        return ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED;
                    });

            executor.tick();
            assertEquals(DagScheduler.NodeState.RUNNING, scheduler.state(new NodeId(0)));
            CraftPlanningRevision.bump();
            assertFalse(CraftPlanningRevision.isCurrent(graph.planningRevision()));

            executor.tick();
            executor.tick();
            assertEquals(1, settlements.get());
            assertTrue(scheduler.allSucceeded());
        }

        @Test
        void newGraphCapturesCurrentRevision() {
            CraftPlanningRevision.bump();
            CraftPlanGraph graph = graph(CraftPlanningRevision.current());
            assertTrue(CraftPlanningRevision.isCurrent(graph.planningRevision()));
        }

        private static CraftPlanGraph graph(long revision) {
            NodeId nodeId = new NodeId(0);
            CraftNode node = new CraftNode(nodeId, new ResourceLocation("test", "node"),
                    "generic", new ResourceLocation("minecraft", "crafting"), 1,
                    List.of(), List.of(), false, null, null, List.of(), List.of());
            MaterialKey target = MaterialKey.of(new ItemStack(Items.STICK));
            return new CraftPlanGraph(1, List.of(node), List.of(),
                    List.of(new RootDemand(Ingredient.of(Items.STICK), 1, 0,
                            new ItemStack(Items.STICK), List.of(new RootAllocation(
                            new MaterialSource.InitialPool(target), target, 1)))),
                    List.of(), List.of(nodeId), revision);
        }
    }

    @Nested
    class CraftProductionHistoryTest extends BootstrapTest {
        @Test
        void countsActualVariantsAndLargeBatchesButNotReturnedInputs() {
            var history = new CraftProductionHistory();
            ItemStack intermediate = new ItemStack(Items.IRON_INGOT, 3);
            ItemStack variant = intermediate.copyWithCount(1);
            variant.getOrCreateTag().putInt("variant", 1);
            var variantKey = IntegrationResourceKey.item(variant);

            history.record(intermediate);
            history.record(variant, OutputKind.SECONDARY);
            history.record(variant, 3_000_000_000L);
            history.record(CollectedOutput.primary(variantKey, 4, ResourceLocation.tryParse("test:result")));
            history.record(new ItemStack(Items.BUCKET), OutputKind.CONTAINER);
            history.record(new ItemStack(Items.DIAMOND), OutputKind.CATALYST_RETURN);
            intermediate.shrink(2);
            variant.getOrCreateTag().putInt("variant", 2);
            var snapshot = history.snapshot();
            assertEquals(Map.of(IntegrationResourceKey.item(intermediate), 3L, variantKey, 3_000_000_005L), snapshot);
            assertThrows(UnsupportedOperationException.class, snapshot::clear);
        }
    }

    @Nested
    class CraftTickWindowTest {

        @Test
        void immediateSubmissionsShareTheSameTickBudget() {
            CraftTickWindow window = new CraftTickWindow(
                    42L, System.nanoTime(), 1_000_000_000L, 10);
            UUID first = UUID.randomUUID();
            UUID second = UUID.randomUUID();

            VanillaCraftingTickBudget.ChainAllowance firstAllowance =
                    window.allowance(first, 8);
            assertEquals(8, firstAllowance.claimUpTo(8));
            window.record(first, firstAllowance.used());

            assertEquals(2, window.remainingVanillaOperations(second, 8));
            VanillaCraftingTickBudget.ChainAllowance secondAllowance =
                    window.allowance(second, 8);
            assertEquals(2, secondAllowance.claimUpTo(8));
            window.record(second, secondAllowance.used());

            assertEquals(10, window.usedVanillaOperations());
            assertEquals(0, window.remainingVanillaOperations(first, 8));
        }

        @Test
        void repeatedPumpCannotReusePerChainAllowance() {
            CraftTickWindow window = new CraftTickWindow(
                    7L, System.nanoTime(), 1_000_000_000L, 24);
            UUID craft = UUID.randomUUID();

            VanillaCraftingTickBudget.ChainAllowance first =
                    window.allowance(craft, 5);
            assertEquals(5, first.claimUpTo(5));
            window.record(craft, first.used());

            assertEquals(0, window.remainingVanillaOperations(craft, 5));
            VanillaCraftingTickBudget.ChainAllowance second =
                    window.allowance(craft, 5);
            assertEquals(0, second.claimUpTo(5));
        }

        @Test
        void eachChainReceivesAtMostOneLogicalAdvancePerTickWindow() {
            CraftTickWindow window = new CraftTickWindow(
                    9L, System.nanoTime(), 1_000_000_000L, 24);
            UUID craft = UUID.randomUUID();

            assertFalse(window.alreadyAdvanced(craft));
            window.markAdvanced(craft);
            assertTrue(window.alreadyAdvanced(craft));
        }

        @Test
        void liveWindowReportsRemainingTimeAndExpiredWindowDoesNot() {
            CraftTickWindow live = new CraftTickWindow(
                    1L, System.nanoTime(), 1_000_000_000L, 8);
            CraftTickWindow expired = new CraftTickWindow(
                    2L, System.nanoTime() - 1_000_000L, 1L, 8);

            assertTrue(live.hasTime());
            assertFalse(expired.hasTime());
        }
    }

    @Nested
    class CraftingCatalystStateTest extends BootstrapTest {
        private static final NodeId NODE = new NodeId(0);

        @Test
        void mergedCatalystPortKeepsEachSelectedItemsActualNbt() {
            ItemStack first = charged(86, "first");
            ItemStack second = charged(60, "second");
            InputPortId input = new InputPortId(NODE, 0);
            CraftingCatalystState state = new CraftingCatalystState(List.of(
                    new InputDemand(input, Ingredient.of(Items.TOTEM_OF_UNDYING), 2,
                            DemandRole.CATALYST, first)));
            ItemStack firstReturn = charged(64, "first");
            ItemStack secondReturn = charged(38, "second");
            state.record(specs(), new ItemStack[]{first, second}, List.of(firstReturn, secondReturn));
            List<ItemStack> inventory = new ArrayList<>(List.of(secondReturn.copy(), firstReturn.copy()));
            OutputDeclaration firstOutput = output(0, input, first);
            OutputDeclaration secondOutput = output(1, input, second);

            assertTrue(state.tracks(firstOutput));
            assertTrue(state.tracks(secondOutput));
            assertEquals(1, state.returnedQuantity(firstOutput));
            assertEquals(1, state.returnedQuantity(secondOutput));
            assertTrue(ItemStack.isSameItemSameTags(firstReturn, state.removeReturned(firstOutput, inventory).get(0)));
            assertTrue(ItemStack.isSameItemSameTags(secondReturn, state.removeReturned(secondOutput, inventory).get(0)));
            assertTrue(inventory.stream().allMatch(ItemStack::isEmpty));
        }

        @Test
        void sameItemCatalystsBindToTheirSelectedGraphPortsBeforeFallingBackToOrder() {
            ItemStack first = charged(86, "first");
            ItemStack second = charged(60, "second");
            InputPortId secondPort = new InputPortId(NODE, 0);
            InputPortId firstPort = new InputPortId(NODE, 1);
            CraftingCatalystState state = new CraftingCatalystState(List.of(
                    new InputDemand(secondPort, StrictNBTIngredient.of(second), 1, DemandRole.CATALYST, second),
                    new InputDemand(firstPort, StrictNBTIngredient.of(first), 1, DemandRole.CATALYST, first)));
            ItemStack firstReturn = charged(64, "first");
            ItemStack secondReturn = charged(38, "second");
            state.record(specs(), new ItemStack[]{first, second}, List.of(firstReturn, secondReturn));
            List<ItemStack> inventory = new ArrayList<>(List.of(firstReturn.copy(), secondReturn.copy()));

            assertTrue(ItemStack.isSameItemSameTags(secondReturn,
                    state.removeReturned(output(0, secondPort, second), inventory).get(0)));
            assertTrue(ItemStack.isSameItemSameTags(firstReturn,
                    state.removeReturned(output(1, firstPort, first), inventory).get(0)));
            assertTrue(inventory.stream().allMatch(ItemStack::isEmpty));
        }

        @Test
        void changedCatalystDoesNotTakeAnotherSlotsExactGraphPort() {
            ItemStack firstPlanned = charged(100, "first");
            ItemStack firstActual = charged(84, "first");
            ItemStack second = charged(80, "second");
            InputPortId secondPort = new InputPortId(NODE, 0);
            InputPortId firstPort = new InputPortId(NODE, 1);
            CraftingCatalystState state = new CraftingCatalystState(List.of(
                    new InputDemand(secondPort, StrictNBTIngredient.of(second), 1, DemandRole.CATALYST, second),
                    new InputDemand(firstPort, StrictNBTIngredient.of(firstPlanned), 1, DemandRole.CATALYST, firstPlanned)));
            ItemStack firstReturn = charged(62, "first");
            ItemStack secondReturn = charged(58, "second");
            state.record(specs(), new ItemStack[]{firstActual, second}, List.of(firstReturn, secondReturn));
            List<ItemStack> inventory = new ArrayList<>(List.of(firstReturn.copy(), secondReturn.copy()));

            assertTrue(ItemStack.isSameItemSameTags(firstReturn,
                    state.removeReturned(output(0, firstPort, firstPlanned), inventory).get(0)));
            assertTrue(ItemStack.isSameItemSameTags(secondReturn,
                    state.removeReturned(output(1, secondPort, second), inventory).get(0)));
            assertTrue(inventory.stream().allMatch(ItemStack::isEmpty));
        }

        private static List<IngredientSpec> specs() {
            return List.of(new IngredientSpec(Ingredient.of(Items.TOTEM_OF_UNDYING), 1, DemandRole.CATALYST),
                    new IngredientSpec(Ingredient.of(Items.TOTEM_OF_UNDYING), 1, DemandRole.CATALYST));
        }

        private static OutputDeclaration output(int index, InputPortId input, ItemStack original) {
            return OutputDeclaration.item(new OutputPortId(NODE, index), MaterialKey.of(original), 1,
                    OutputKind.CATALYST_RETURN, 1, 1, OutputProbability.guaranteed(), false, input);
        }

        private static ItemStack charged(int souls, String identity) {
            ItemStack stack = new ItemStack(Items.TOTEM_OF_UNDYING);
            stack.getOrCreateTag().putInt("Souls", souls);
            stack.getOrCreateTag().putString("identity", identity);
            return stack;
        }
    }

    @Nested
    class CraftingResolverHiddenOutputTest extends BootstrapTest {

        /** 模拟市场交易：真正的产物无 NBT，支付物（护手一类）带 {Damage:0} 之类的 NBT。 */
        @Test
        void marketExchangeDoesNotTreatPaymentAsHiddenOutput() {
            ItemStack compass = new ItemStack(Items.COMPASS);
            ItemStack payment = taggedSword();
            MarketRecipeWrapper recipe = new MarketRecipeWrapper(
                    UUID.nameUUIDFromBytes("market-payment".getBytes()), compass, payment);

            ItemStack declared = RecipeOutputIdentity.resolveDeclaredOutput(recipe, compass.copy(), null);

            assertEquals(Items.COMPASS, declared.getItem(),
                    "市场配方的产物必须是条目里写死的可见结果，不能是支付物");
            assertFalse(declared.hasTag(), "指南针本身没有 NBT，声明里也不应出现支付物的 NBT");
        }

        /** 非交换配方的材料字段同样带 NBT 时，物品不同就不该被当成产物。 */
        @Test
        void taggedCatalystFieldIsIgnoredWhenItemDiffers() {
            ItemStack compass = new ItemStack(Items.COMPASS);
            FakeRecipe recipe = new FakeRecipe(
                    new ResourceLocation("test", "hidden_output/catalyst"), compass, taggedSword());

            ItemStack declared = RecipeOutputIdentity.resolveDeclaredOutput(recipe, compass.copy(), null);

            assertEquals(Items.COMPASS, declared.getItem());
            assertTrue(RecipeOutputIdentity.extractHiddenOutput(recipe, compass.copy()).isEmpty(),
                    "物品与可见产物不同，隐藏扫描必须放弃这个字段");
        }

        /** 缓存过的错误值在物品不一致时不能复用。 */
        @Test
        void cachedHiddenOutputIsIgnoredWhenItemDiffers() {
            ItemStack compass = new ItemStack(Items.COMPASS);
            FakeRecipe recipe = new FakeRecipe(
                    new ResourceLocation("test", "hidden_output/cache"), compass, taggedSword());

            // 先在没有可见产物身份的情况下扫描一次，把支付物写进缓存（旧行为）。
            assertEquals(Items.DIAMOND_SWORD, RecipeOutputIdentity.extractHiddenOutput(recipe).getItem());

            assertTrue(RecipeOutputIdentity.extractHiddenOutput(recipe, compass.copy()).isEmpty(),
                    "缓存里的护手与可见产物不是同物品，必须重新判断而不是直接返回");
        }

        /** 同一物品的带 NBT 字段仍然是真产物（TACZ / Applied Armorer 这类配方的既有行为）。 */
        @Test
        void sameItemTaggedResultIsStillFound() {
            ItemStack plain = new ItemStack(Items.COMPASS);
            ItemStack tagged = new ItemStack(Items.COMPASS);
            tagged.getOrCreateTag().putInt("CustomModelData", 7);
            FakeRecipe recipe = new FakeRecipe(
                    new ResourceLocation("test", "hidden_output/same_item"), plain, tagged);

            ItemStack declared = RecipeOutputIdentity.resolveDeclaredOutput(recipe, plain.copy(), null);

            assertEquals(Items.COMPASS, declared.getItem());
            assertTrue(declared.hasTag(), "同物品的隐藏栈才是真产物");
            assertEquals(7, declared.getTag().getInt("CustomModelData"));
        }

        private static ItemStack taggedSword() {
            ItemStack sword = new ItemStack(Items.DIAMOND_SWORD);
            sword.getOrCreateTag().putInt("Damage", 0);
            return sword;
        }

        /** 带一个可见产物字段和一个「材料/支付物」字段的最小配方。 */
        private static final class FakeRecipe implements Recipe<Container> {
            private final ResourceLocation id;
            private final ItemStack result;
            private final ItemStack extra;

            FakeRecipe(ResourceLocation id, ItemStack result, ItemStack extra) {
                this.id = id;
                this.result = result;
                this.extra = extra;
            }

            @Override
            public boolean matches(Container container, Level level) {
                return false;
            }

            @Override
            public ItemStack assemble(Container container, RegistryAccess access) {
                return result.copy();
            }

            @Override
            public boolean canCraftInDimensions(int width, int height) {
                return true;
            }

            @Override
            public ItemStack getResultItem(RegistryAccess access) {
                return result.copy();
            }

            @Override
            public ResourceLocation getId() {
                return id;
            }

            @Override
            public RecipeSerializer<?> getSerializer() {
                return null;
            }

            @Override
            public RecipeType<?> getType() {
                return null;
            }

            @Override
            public NonNullList<Ingredient> getIngredients() {
                return NonNullList.withSize(1, Ingredient.EMPTY);
            }
        }
    }

    @Nested
    class CraftingResolverSelectionTest extends BootstrapTest {
        @Test
        void taggedVariantsHaveDistinctStablePreferenceKeys() {
            ItemStack first = new ItemStack(Items.DIAMOND);
            first.getOrCreateTag().putString("gem", "apotheosis:core/warlord");
            ItemStack same = first.copy();
            ItemStack other = new ItemStack(Items.DIAMOND);
            other.getOrCreateTag().putString("gem", "apotheosis:core/samurai");

            ResourceLocation firstKey = new ResourceLocation("rs_integration", "stack/336c58049a6236a99917a0fe124d86ac");
            assertEquals(firstKey, PlanningPreferences.preferenceKey(first));
            assertEquals(firstKey, PlanningPreferences.preferenceKey(new MaterialRef(
                    new ResourceLocation("minecraft", "diamond"), "{gem:\"apotheosis:core/warlord\"}")));
            assertEquals(firstKey, PlanningPreferences.preferenceKey(same));
            assertNotEquals(firstKey, PlanningPreferences.preferenceKey(other));
            assertTrue(PlanningPreferences.isStackPreferenceKey(firstKey));
        }

        @Test
        void untaggedStacksKeepLegacyItemKey() {
            assertEquals(new ResourceLocation("minecraft", "diamond"),
                    PlanningPreferences.preferenceKey(new ItemStack(Items.DIAMOND)));
        }

        @Test
        void forcedExecutionDoesNotDestroyTheSelectableCandidateList() {
            ResourceLocation ars = new ResourceLocation("ars_nouveau", "efficiency_1");
            ResourceLocation goety = new ResourceLocation("goety", "enchant/efficiency");
            List<ResourceLocation> selectable = List.of(ars, goety);

            List<ResourceLocation> execution = CraftingResolver.forcedExecutionCandidates(
                    selectable, id -> id, goety);
            List<ResourceLocation> validationOrder = CraftingResolver.prioritizeForcedCandidate(
                    selectable, id -> id, goety);

            assertEquals(List.of(goety), execution);
            assertEquals(List.of(goety, ars), validationOrder);
            assertEquals(List.of(ars, goety), selectable);
        }

        @Test
        void machineRootsResolveConcreteInputsBeforeTagsAndPreserveOriginalSlotOrder() {
            List<IngredientSpec> specs = List.of(
                    new IngredientSpec(
                            Ingredient.of(Items.OAK_LOG, Items.BIRCH_LOG), 1,
                            DemandRole.CONSUMED),
                    new IngredientSpec(
                            Ingredient.of(Items.DIAMOND), 1,
                            DemandRole.CONSUMED),
                    new IngredientSpec(
                            Ingredient.of(Items.BUCKET), 1,
                            DemandRole.CATALYST));

            assertEquals(List.of(1, 0, 2),
                    CraftingResolver.machineRootResolutionOrder(specs));
        }
    }

    @Nested
    class ExtractionLedgerBatchAvailabilityTest extends BootstrapTest {

        @Test
        void batchAvailabilityAggregatesAcrossIntSizedStacksWithoutOverflow() {
            Inventory inventory = new Inventory(mock(Player.class));
            inventory.setItem(0, new ItemStack(Items.COBBLESTONE, 1_500_000_000));
            inventory.setItem(1, new ItemStack(Items.COBBLESTONE, 1_500_000_000));
            ServerPlayer player = mock(ServerPlayer.class);
            when(player.getInventory()).thenReturn(inventory);

            try (ExtractionLedger ledger = ExtractionLedger.external()) {
                assertEquals(3_000_000_000L,
                        ledger.countAvailableExactForBatch(
                                new ItemStack(Items.COBBLESTONE), player));
            }
        }
    }

}
