package com.huanghuang.rsintegration.crafting;
import com.huanghuang.rsintegration.feature.resonance.bridge.ResonanceCraftingSource;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.graph.ExecutionEquivalence;
import com.huanghuang.rsintegration.crafting.planning.SelfAmplifyingRecipePolicy;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain;
import com.huanghuang.rsintegration.crafting.runtime.ProgressWatchdog;
import com.huanghuang.rsintegration.crafting.runtime.StackPoolTransaction;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.ProductionTarget;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.feature.resonance.bridge.RSResonanceDiskAccess;
import com.huanghuang.rsintegration.feature.resonance.disk.ResonanceDiskWrapper;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.rs.RefinedStorageBackend;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.INetwork;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.NonNullList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class CraftingConsolidatedTest4 {
    @Nested
    class ProbabilityPlanningTest extends BootstrapTest {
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
