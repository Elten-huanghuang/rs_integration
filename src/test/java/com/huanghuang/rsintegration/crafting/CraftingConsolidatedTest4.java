package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.ProductionTarget;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.crafting.graph.OutputKind;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.feature.resonance.bridge.RSResonanceDiskAccess;
import com.huanghuang.rsintegration.feature.resonance.disk.ResonanceDiskWrapper;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipeCatalog;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.rs.RefinedStorageBackend;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.INetwork;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class CraftingConsolidatedTest4 {
    @Nested
    class ProbabilityPlanningTest extends BootstrapTest {
        @Test
        void supplementalCandidatesExcludeWaitingParentsEvenWhenForced() {
            ResourceLocation id = new ResourceLocation("test", "waiting_parent");
            ShapedRecipe recipe = new ShapedRecipe(id, "", CraftingBookCategory.MISC, 1, 1,
                    NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.STONE)), new ItemStack(Items.EGG));
            RecipeIndex.Entry entry = new RecipeIndex.Entry(recipe, ModType.GENERIC,
                    new ResourceLocation("minecraft", "crafting"));
            ResolutionContext context = new ResolutionContext(null, Map.of(Items.EGG, List.of(entry)),
                    List.of(new ItemStack(Items.STONE)), Map.of(new ResourceLocation("minecraft", "egg"), id));
            context.excludedRecipes = Set.of(id);
            assertTrue(CandidateEngine.findCandidates(Ingredient.of(Items.EGG), context).isEmpty());
            assertTrue(context.steps.isEmpty());
        }

        @Test
        void graphProjectionPreservesTargetIdentityAndTotalQuantity() {
            NodeId nodeId = new NodeId(4);
            ItemStack output = new ItemStack(Items.PAPER);
            output.getOrCreateTag().putString("quality", "rare");
            MaterialKey material = MaterialKey.of(output);
            CraftNode node = new CraftNode(nodeId, new ResourceLocation("test", "recycle"),
                    ModType.GENERIC.id(), new ResourceLocation("test", "type"), 3,
                    List.of(), List.of(), false, null, null, List.of(),
                    List.of(OutputDeclaration.item(new OutputPortId(nodeId, 0), material, 750, OutputKind.PRIMARY)));
            ProductionTarget target = ExecutionEquivalence.projectStep(node).productionTarget();
            assertNotNull(target);
            assertEquals(750, target.quantity());
            assertEquals(material, target.material());
            assertNull(new ResolutionStep(node.recipeId(), ModType.GENERIC,
                    node.recipeTypeId()).productionTarget());
        }
    }

    @Nested
    class ProgressWatchdogTest {
        @Test
        void progressRenewsTheFullIdleWindow() {
            ProgressWatchdog watchdog = new ProgressWatchdog(3);
            assertFalse(watchdog.tick());
            assertFalse(watchdog.tick());
            watchdog.markProgress();

            assertEquals(0, watchdog.idleTicks());
            assertFalse(watchdog.tick());
            assertFalse(watchdog.tick());
            assertFalse(watchdog.tick());
            assertTrue(watchdog.tick());
        }

        @Test
        void rejectsNonPositiveTimeouts() {
            assertThrows(IllegalArgumentException.class, () -> new ProgressWatchdog(0));
        }
    }

    @Nested
    class RecipeCycleGuardTest extends BootstrapTest {

        @Test
        void terminalRecipeBoundaryRejectsDependencyThatReturnsToItsOutput() {
            RecipeCycleGuard guard = new RecipeCycleGuard();
            ResourceLocation terminal = new ResourceLocation("test", "ingot_from_nuggets");
            ItemStack ingot = new ItemStack(Items.IRON_INGOT);

            guard.enter(terminal, ingot);

            assertTrue(guard.containsBranch(terminal, ingot));
            assertTrue(guard.containsOutput(ingot));
            assertFalse(guard.containsOutput(new ItemStack(Items.IRON_NUGGET)));
            assertTrue(guard.containsAnyOutput(Set.of(
                    StackKey.of(ingot, false))));
            assertFalse(guard.containsAnyOutput(Set.of(
                    StackKey.of(new ItemStack(Items.IRON_NUGGET), false))));

            guard.leave(terminal, ingot);
            assertFalse(guard.containsBranch(terminal, ingot));
            assertFalse(guard.containsOutput(ingot));
            assertFalse(guard.containsAnyOutput(Set.of(
                    StackKey.of(ingot, false))));
        }

        @Test
        void outputCycleIdentityPreservesNbtVariants() {
            RecipeCycleGuard guard = new RecipeCycleGuard();
            ResourceLocation recipe = new ResourceLocation("test", "level_upgrade");
            ItemStack levelTwo = taggedPaper(2);

            guard.enter(recipe, levelTwo);

            assertTrue(guard.containsOutput(taggedPaper(2)));
            assertFalse(guard.containsOutput(taggedPaper(1)));
        }

        private static ItemStack taggedPaper(int level) {
            ItemStack stack = new ItemStack(Items.PAPER);
            CompoundTag tag = new CompoundTag();
            tag.putInt("level", level);
            stack.setTag(tag);
            return stack;
        }
    }

    @Nested
    class RecipeIndexIdentityRecipeTest extends BootstrapTest {
        @Test
        void tagContainingOutputAndOtherItemsRemainsRecursive() {
            ShapedRecipe recipe = recipe("tag_to_oak", Ingredient.of(Items.OAK_LOG, Items.BIRCH_LOG),
                    new ItemStack(Items.OAK_LOG, 2));
            assertFalse(RecipeIndex.isIdentityRecipe(recipe, recipe.getResultItem(null), null));
        }

        @Test
        void pureSelfInputRemainsIdentity() {
            ShapedRecipe recipe = recipe("oak_to_oak", Ingredient.of(Items.OAK_LOG),
                    new ItemStack(Items.OAK_LOG));
            assertTrue(RecipeIndex.isIdentityRecipe(recipe, recipe.getResultItem(null), null));
        }

        private static ShapedRecipe recipe(String path, Ingredient input, ItemStack output) {
            return new ShapedRecipe(new ResourceLocation("test", path), "", CraftingBookCategory.MISC,
                    1, 1, NonNullList.of(Ingredient.EMPTY, input), output);
        }
    }

    @Nested
    class RecipeIndexTest {
        @Test
        void externalClaimOwnsIndexedTypeWithoutLegacyClassification() {
            Recipe<?> recipe = mock(Recipe.class);
            ModRecipeHandler handler = mock(ModRecipeHandler.class);
            ModType external = ModType.EXTERNAL_INTEGRATION;
            when(handler.modType(recipe)).thenReturn(external);

            try (MockedStatic<ModType> classifications =
                         mockStatic(ModType.class)) {
                assertEquals(
                        external,
                        RecipeIndex.resolveIndexedModType(recipe, handler)
                );
                classifications.verify(
                        () -> ModType.classifyRecipe(recipe),
                        never()
                );
            }
        }

        @Test
        void internalHandlerRetainsRecipeFamilyClassification() {
            Recipe<?> recipe = mock(Recipe.class);
            ModRecipeHandler handler = mock(ModRecipeHandler.class);
            ModType claimed = ModType.GENERIC;
            ModType classified = ModType.CUSTOM_GUI;
            when(handler.modType(recipe)).thenReturn(claimed);

            try (MockedStatic<ModType> classifications =
                         mockStatic(ModType.class)) {
                classifications.when(
                        () -> ModType.classifyRecipe(recipe)
                ).thenReturn(classified);

                assertEquals(
                        classified,
                        RecipeIndex.resolveIndexedModType(recipe, handler)
                );
            }
        }

        @Test
        void backgroundProjectionKeepsExternalClaimOwnership() {
            Recipe<?> recipe = mock(Recipe.class);
            ModRecipeHandler handler = mock(ModRecipeHandler.class);
            when(handler.modType(recipe))
                    .thenReturn(ModType.EXTERNAL_INTEGRATION);
            when(handler.supportsBackgroundPlanning(recipe)).thenReturn(true);
            when(handler.hasDeterministicPrimaryOutput(recipe)).thenReturn(true);

            try (MockedStatic<ModRecipeHandlers> claims =
                         mockStatic(ModRecipeHandlers.class)) {
                claims.when(() -> ModRecipeHandlers.claimFor(recipe))
                        .thenReturn(new ModRecipeHandlers.Claim(
                                handler, List.of(handler)));

                assertTrue(RecipeIndex.isBackgroundProjectable(recipe));
            }
        }
    }

    @Nested
    class RecoveryRoutePolicyTest extends BootstrapTest {
        @Test
        void liveClassificationRequiresTheExpectedConsumptionAndGuaranteedOutput() {
            DeepPlanningFixture.initializeMod();
            var recipe = mock(Recipe.class);
            when(recipe.getId()).thenReturn(ResourceLocation.parse("legendary_monsters:iron_ingot_knights_sword_half"));
            var route = new RecipeIndex.Entry(recipe, ModType.GENERIC, ResourceLocation.parse("minecraft:crafting"));
            var ctx = mock(ResolutionContext.class);
            var output = new ItemStack(Items.IRON_INGOT);
            // 配方声明的是不带 NBT 的剑刃材料，不用会自带 Damage 标签的成品剑当替身。
            var input = Ingredient.of(Items.FLINT);
            var ids = Map.of(Items.FLINT, ResourceLocation.parse("legendary_monsters:knights_sword_blade_half"),
                    Items.IRON_INGOT, ResourceLocation.parse("minecraft:iron_ingot"));
            var primary = RecipeOutputSpec.item(MaterialKey.of(output), 1, OutputKind.PRIMARY);
            when(ctx.declaredRecipeOutputs(recipe)).thenReturn(List.of(primary));
            when(ctx.declaredRecursiveInputs(route)).thenReturn(List.of(new IngredientSpec(input, 1)));
            assertEquals(RecoveryRoutePolicy.EQUIPMENT_RECOVERY, RecoveryRoutePolicy.classify(route, output, ctx, ids::get));
            when(ctx.declaredRecursiveInputs(route)).thenReturn(List.of(new IngredientSpec(input, 1, DemandRole.CATALYST)));
            assertEquals(RecoveryRoutePolicy.NORMAL, RecoveryRoutePolicy.classify(route, output, ctx, ids::get));
            when(ctx.declaredRecursiveInputs(route)).thenReturn(List.of(new IngredientSpec(input, 1)));
            when(ctx.declaredRecipeOutputs(recipe)).thenReturn(List.of(primary,
                    RecipeOutputSpec.item(MaterialKey.of(new ItemStack(Items.GOLD_INGOT)), 1, OutputKind.SECONDARY)));
            assertEquals(RecoveryRoutePolicy.NORMAL, RecoveryRoutePolicy.classify(route, output, ctx, ids::get));
        }
    }

    @Nested
    class ResolutionContextDurabilityTest extends BootstrapTest {

        @Test
        void damagePerOperationIsAppliedOnceToExistingAndFreshTools() {
            IngredientSpec spec = new IngredientSpec(Ingredient.of(Items.IRON_PICKAXE),
                    1, InputConsumption.durability(2));
            ItemStack worn = new ItemStack(Items.IRON_PICKAXE);
            worn.setDamageValue(worn.getMaxDamage() - 4);
            Level level = mock(Level.class);
            try (var routes = mockStatic(RecipeIndex.class)) {
                routes.when(() -> RecipeIndex.reusableCatalystRoutes(any())).thenReturn(Map.of());
                ResolutionContext context = new ResolutionContext(level, Map.of(),
                        Map.of(StackKey.of(worn, true), 1L), null, false, null);

                assertEquals(1L, context.requiredDurabilityItems(spec, 2L));
                assertEquals(2L, context.requiredDurabilityItems(spec, 127L));
                assertEquals(3L, context.requiredDurabilityItems(spec, 128L));
            }
        }

        @Test
        void wornToolCapacityUsesItsActualDamageInsteadOfTheTemplateDurability() {
            Ingredient ingredient = Ingredient.of(Items.IRON_PICKAXE);
            IngredientSpec spec = new IngredientSpec(
                    ingredient, 1, InputConsumption.durability(1));
            ItemStack worn = new ItemStack(Items.IRON_PICKAXE);
            worn.setDamageValue(worn.getMaxDamage() - 2);
            StackKey wornKey =
                    StackKey.of(worn, true);

            Level level = mock(Level.class);
            when(level.registryAccess())
                    .thenReturn(RegistryAccess.EMPTY);
            try (var routes = mockStatic(RecipeIndex.class)) {
                routes.when(() -> RecipeIndex.reusableCatalystRoutes(any()))
                        .thenReturn(Map.of());
                ResolutionContext context = new ResolutionContext(
                        level, Map.of(), Map.of(wornKey, 1L),
                        null, false, null);

                assertEquals(2L, context.requiredDurabilityItems(spec, 6L));
                assertEquals(3L, context.requiredDurabilityItems(spec, 300L));
            }
        }
    }

    @Nested
    class ResolutionContextMaterialLockTest extends BootstrapTest {

        @Test
        void missingIngredientSpecsDoNotFailWhileApplyingMaterialLocks() {
            Map<StackKey, Number> counts = Map.of();
            ResolutionContext context = new ResolutionContext(
                    null, Map.of(), counts, null, false, null);
            context.withMaterialLocks(Map.of(
                    "embers:alchemy/yuusha_qb|test", new ItemStack(Items.DIAMOND)));

            assertNull(context.lockedSpecs(
                    new ResourceLocation("embers", "alchemy/yuusha_qb"), null));
        }
    }

    @Nested
    class ResonanceCraftingSourceTest extends BootstrapTest {
        @Test
        void selectedRsNetworkDoesNotExpandToAnotherNetwork() {
            StorageReference reference = new StorageReference(
                    new StorageBackendId("refinedstorage"), "v1|minecraft:overworld@1,64,1");
            StorageSession session = mock(StorageSession.class);
            when(session.reference()).thenReturn(reference);
            CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
            when(endpoint.session()).thenReturn(session);
            ServerPlayer player = mock(ServerPlayer.class);
            INetwork networkA = mock(INetwork.class);
            INetwork networkB = mock(INetwork.class);
            ResonanceDiskWrapper viewA = mock(ResonanceDiskWrapper.class);
            ResonanceDiskWrapper viewB = mock(ResonanceDiskWrapper.class);

            try (MockedStatic<RefinedStorageBackend> backend =
                         mockStatic(RefinedStorageBackend.class);
                 MockedStatic<RSResonanceDiskAccess> disks =
                         mockStatic(RSResonanceDiskAccess.class)) {
                backend.when(() -> RefinedStorageBackend.resolveNativeNetwork(reference, player))
                        .thenReturn(networkA);
                disks.when(() -> RSResonanceDiskAccess.find(networkA)).thenReturn(viewA);
                disks.when(() -> RSResonanceDiskAccess.find(networkB)).thenReturn(viewB);

                assertEquals(List.of(viewA), ResonanceCraftingSource.viewsFor(endpoint, player));

                disks.verify(() -> RSResonanceDiskAccess.find(networkA));
                disks.verify(() -> RSResonanceDiskAccess.find(networkB), never());
            }
        }
    }

    @Nested
    class SelfAmplifyingRecipePolicyTest extends BootstrapTest {

        @Test
        void executionIngredientExcludesNeutralSelfOutput() {
            IngredientSpec broadChest = new IngredientSpec(
                    Ingredient.of(Items.CHEST, Items.TRAPPED_CHEST), 1);

            IngredientSpec filtered = SelfAmplifyingRecipePolicy
                    .excludeNonProductiveSelfCandidate(
                            broadChest, new ItemStack(Items.TRAPPED_CHEST));

            assertTrue(filtered.ingredient().test(new ItemStack(Items.CHEST)));
            assertFalse(filtered.ingredient().test(new ItemStack(Items.TRAPPED_CHEST)));
        }

        @Test
        void amplifyingSelfInputRemainsAvailable() {
            IngredientSpec self = new IngredientSpec(Ingredient.of(Items.DIAMOND), 1);
            List<IngredientSpec> scaled = SelfAmplifyingRecipePolicy.scaleTargetInputs(
                    List.of(self), new ItemStack(Items.DIAMOND, 2), 6);

            assertTrue(scaled.get(0).ingredient().test(new ItemStack(Items.DIAMOND)));
            assertTrue(scaled.get(0).count() == 1);
        }
    }

    @Nested
    class SpellScrollSelectionTest extends BootstrapTest {
        @Test
        void lowerLevelSortsBeforeSpellIdAndMissingMetadata() {
            var levelOne = new IronSpellBooksRecipeCatalog.SpellScrollKey(
                    new ResourceLocation("test", "z_spell"), 1);
            var levelTwo = new IronSpellBooksRecipeCatalog.SpellScrollKey(
                    new ResourceLocation("test", "a_spell"), 2);

            assertTrue(SpellScrollSelection.compareKeys(levelOne, levelTwo) < 0);
            assertTrue(SpellScrollSelection.compareKeys(levelOne, null) < 0);
        }

        @Test
        void equalLevelsUseStableSpellIdOrder() {
            var first = new IronSpellBooksRecipeCatalog.SpellScrollKey(
                    new ResourceLocation("test", "a_spell"), 1);
            var second = new IronSpellBooksRecipeCatalog.SpellScrollKey(
                    new ResourceLocation("test", "b_spell"), 1);

            assertTrue(SpellScrollSelection.compareKeys(first, second) < 0);
        }

        @Test
        void commonRaritySortsBeforeLowerLevelUncommonScroll() {
            assertTrue(SpellScrollSelection.compareCost(0, 2, 1, 1) < 0);
        }

        @Test
        void ordinaryIngredientsNeverEnableScrollPolicy() {
            assertFalse(SpellScrollSelection.acceptsAnyScroll(Ingredient.of(Items.PAPER)));
        }
    }

    @Nested
    class StackPoolTransactionTest extends BootstrapTest {

        @Test
        void failedReservationDoesNotShrinkEitherPool() {
            List<ItemStack> initial = new ArrayList<>(List.of(new ItemStack(Items.IRON_INGOT, 3)));
            List<ItemStack> producer = new ArrayList<>(List.of(new ItemStack(Items.DIAMOND, 2)));

            Object result = StackPoolTransaction.execute(initial, producer, (workingInitial, workingProducer) -> {
                workingInitial.get(0).shrink(1);
                workingProducer.get(0).shrink(2);
                return null;
            });

            assertNull(result);
            assertEquals(3, initial.get(0).getCount());
            assertEquals(2, producer.get(0).getCount());
        }

        @Test
        void successfulReservationCommitsBothPools() {
            List<ItemStack> initial = new ArrayList<>(List.of(new ItemStack(Items.IRON_INGOT, 3)));
            List<ItemStack> producer = new ArrayList<>(List.of(new ItemStack(Items.DIAMOND, 2)));

            Integer result = StackPoolTransaction.execute(initial, producer, (workingInitial, workingProducer) -> {
                workingInitial.get(0).shrink(1);
                workingProducer.get(0).shrink(2);
                return 7;
            });

            assertEquals(7, result);
            assertEquals(2, initial.get(0).getCount());
            assertEquals(0, producer.get(0).getCount());
        }
    }

    @Nested
    class StatefulGraphMaterialTest extends BootstrapTest {

        @Test
        void exactPhysicalSelectionConsumesTheVariantReturnedByTheLedger() {
            ItemStack first = tagged("first");
            ItemStack selected = tagged("selected");
            List<ItemStack> pool = new ArrayList<>(List.of(first, selected));

            ItemStack broadPlan = AsyncCraftChain.findMatching(
                    pool, Ingredient.of(Items.IRON_SWORD), 1, false);
            assertEquals("first", broadPlan.getTag().getString("state"));
            assertEquals(1, pool.get(0).getCount());

            assertTrue(AsyncCraftChain.takeExactMatching(pool, selected, 1));
            assertEquals(1, pool.get(0).getCount());
            assertTrue(pool.get(1).isEmpty());
        }

        @Test
        void exactPhysicalSelectionRejectsMixedNbtVariants() {
            List<ItemStack> pool = new ArrayList<>(List.of(tagged("first"), tagged("second")));
            ItemStack requested = tagged("first");
            requested.setCount(2);

            assertFalse(AsyncCraftChain.takeExactMatching(pool, requested, 2));
            assertEquals(1, pool.get(0).getCount());
            assertEquals(1, pool.get(1).getCount());
        }

        @Test
        void brokerSelectedDamagedToolIsNotReplacedByBroadIngredientSelection() {
            ItemStack full = tagged("full");
            ItemStack damaged = tagged("damaged");
            damaged.setDamageValue(1);
            List<ItemStack> checkout = new ArrayList<>(List.of(damaged, full));

            ItemStack selected = AsyncCraftChain.findMatching(
                    checkout, Ingredient.of(Items.IRON_SWORD), 1, true);

            assertEquals(1, selected.getDamageValue());
            assertEquals("damaged", selected.getTag().getString("state"));
        }

        private static ItemStack tagged(String state) {
            ItemStack stack = new ItemStack(Items.IRON_SWORD);
            stack.getOrCreateTag().putString("state", state);
            return stack;
        }
    }

}
