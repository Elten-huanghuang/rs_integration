package com.huanghuang.rsintegration.crafting.fluid;

import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.PlannedStep;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.*;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkBottleFluidHandler;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import io.netty.buffer.Unpooled;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import net.minecraft.world.item.alchemy.*;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.fluids.*;
import net.minecraftforge.fluids.capability.*;
import net.minecraftforge.fluids.capability.wrappers.FluidBucketWrapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;
import java.util.function.*;

import static com.huanghuang.rsintegration.crafting.fluid.FluidContainerCatalog.*;
import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static com.huanghuang.rsintegration.testutil.RsiTestKit.recipe;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class FluidContainerCatalogTest extends BootstrapTest {

    @BeforeAll static void initializeModLogger() { RsiTestKit.initModConfigs(); }

    @Test void diskCacheRestoresExactContainersAndRejectsChangedSamples(@TempDir Path directory) throws Exception {
        var file = directory.resolve("fluid-container-catalog.bin");
        var recipe = waterFill();
        var empty = recipe.emptyContainer();
        empty.getOrCreateTag().putString("container", "test");
        var fluid = recipe.fluid();
        fluid.getOrCreateTag().putInt("purity", 3);
        var exact = new FluidContainerRecipe(recipe.getId(), true, empty, recipe.filledContainer(), fluid, token(fluid));

        var miss = loadCache(file, empty, fluid);
        assertNotNull(miss);
        assertNull(miss.payload());
        var encoder = new FluidContainerDiskCache.Encoder(1);
        encoder.add(exact);
        assertEquals(Boolean.TRUE, FluidContainerDiskCache.write(miss, encoder).get(5, TimeUnit.SECONDS));

        var hit = loadCache(file, empty.copyWithCount(32), fluid);
        assertNotNull(hit.payload());
        withMockedTokens(() -> {
            var decoder = new FluidContainerDiskCache.Decoder(hit.payload());
            assertFalse(decoder.advance());
            assertTrue(decoder.advance());
            var restored = decoder.recipes().get(0);
            assertRecipeMatches(exact, restored);
            assertEquals(fluid.getAmount(), restored.specs().get(1).count());
        });

        empty.getOrCreateTag().putString("container", "changed");
        assertNull(loadCache(file, empty, fluid).payload());
    }

    @Test void catalogSyncPacketRoundTripsContainerAndFluidData() {
        var recipe = waterFill();
        var packet = FluidContainerCatalogSyncPacket.snapshot(UUID.randomUUID(), 0, 1, List.of(recipe));
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            withMockedTokens(() -> {
                FluidContainerCatalogSyncPacket.encode(packet, buffer);
                var decoded = FluidContainerCatalogSyncPacket.decode(buffer);
                var r = decoded.recipes().get(0);
                assertEquals(packet.transferId(), decoded.transferId());
                assertEquals(recipe.filling(), r.filling());
                assertRecipeMatches(recipe, r);
                assertEquals(recipe.fluid().getAmount(), r.fluid().getAmount());
            });
        } finally { buffer.release(); }
    }

    @Test void syncedClientCatalogResolvesServerGeneratedDefinitions() {
        var level = mock(ClientLevel.class);
        when(level.getRecipeManager()).thenReturn(mock(RecipeManager.class));
        when(level.isClientSide()).thenReturn(true);
        var recipe = waterFill();
        try {
            FluidContainerCatalog.publishSyncedClientRecipes(level, List.of(recipe));
            assertSame(recipe, resolve(level, recipe.getId()));
            assertSame(recipe, FluidContainerCatalog.publishedRecipes(level).get(0));
        } finally {
            FluidContainerCatalog.invalidateClientRecipes(level);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void interleavedManagersKeepBothPublishedCatalogsResolvable(boolean reverseOrder) {
        ItemStack firstSample = flintSample(1375, "review_first"), secondSample = flintSample(1375, "review_second");
        LevelFixture first = levelFixture("review_first", firstSample), second = levelFixture("review_second", secondSample);
        withMockedFluidEnv(() -> {
            var firstBuild = completeIncremental(first.level(), () -> true);
            var secondBuild = completeIncremental(second.level(), () -> true);
            ResourceLocation firstId = discoverNbtWater(firstSample).get(0).getId(), secondId = discoverNbtWater(secondSample).get(0).getId();
            assertById(false, firstId, secondId);
            assertNull(resolve(first.level(), firstId));

            var compat = discoverNbtWater(flintSample(1375, "compatibility_only"));
            FluidContainerCatalog.publish(compat, new HashMap<>(), new HashSet<>(), new HashMap<>());
            var compatId = compat.get(0).getId();
            assertSame(compat.get(0), byId(compatId));

            assertTrue((reverseOrder ? secondBuild : firstBuild).publish());
            assertById(true, reverseOrder ? secondId : firstId);
            assertById(false, reverseOrder ? firstId : secondId);
            assertTrue((reverseOrder ? firstBuild : secondBuild).publish());
            var uniqueFirst = allRecipes(first.level()).stream()
                    .filter(r -> r.emptyContainer().hasTag() && "review_first".equals(r.emptyContainer().getTag().getString("owner")))
                    .findFirst().orElseThrow();
            assertFalse(allRecipes(first.level()).isEmpty());
            assertNotNull(byId(uniqueFirst.getId()), "后发布的目录不能清掉另一 manager 已发布且仍被缓存的转换 ID");
            assertById(true, secondId);
            assertSame(compat.get(0), byId(compatId));
            for (var lvl : List.of(first.level(), second.level())) {
                for (var r : allRecipes(lvl)) { assertNotNull(byId(r.getId())); assertSame(r, resolve(lvl, r.getId())); }
            }
            List<FluidContainerRecipe> firstPublished = allRecipes(first.level()), secondPublished = allRecipes(second.level());
            var cancelled = completeIncremental(first.level(), () -> true);
            cancelled.cancel();
            assertCannotPublish(cancelled);
            assertSame(firstPublished, allRecipes(first.level()));
            assertSame(secondPublished, allRecipes(second.level()));
            assertById(true, firstId, secondId);

            when(first.manager().getRecipes()).thenReturn(List.of());
            indexSync(first.level());
            assertById(false, firstId);
            assertNull(resolve(first.level(), firstId));
            assertById(true, secondId);
            assertSame(secondPublished, allRecipes(second.level()));
            assertSame(compat.get(0), byId(compatId));
            assertCannotPublish(firstBuild);

            when(first.manager().getRecipes()).thenReturn(List.of(first.recipe()));
            var stale = completeIncremental(second.level(), () -> true);
            FluidContainerCatalog.invalidate();
            assertById(false, firstId, secondId, compatId);
            assertCannotPublish(stale, firstBuild, secondBuild);

            indexSync(first.level());
            assertById(true, firstId);
            assertById(false, secondId);
            assertFalse(allRecipes(second.level()).isEmpty());
            assertById(true, firstId, secondId);
        });
    }

    @Test void incrementalDiscoveryPreservesNbtInkAndBucketConversions() {
        var special = flintSample(250, "special");
        var samples = List.of(special, special.copy(), stack(Items.BUCKET), stack(Items.LAVA_BUCKET),
                waterBottle(2), stack(Items.GLASS_BOTTLE));
        var fluids = List.of(water(1), purityWater(2));
        Function<ItemStack, IFluidHandlerItem> handlers = s -> {
            if (s.is(Items.FLINT) || s.is(Items.STICK)) return new NbtContainer(s);
            var bottle = InkBottleFluidHandler.create(s);
            return bottle != null ? bottle : bucketHandler(s);
        };
        var expected = discover(samples, fluids, handlers);
        var build = new FluidContainerCatalog.Discovery(samples, fluids, handlers, FluidContainerCatalogTest::token);
        int advances = advanceSlices(build::advance, 1, () -> assertThrows(IllegalStateException.class, build::result));
        assertTrue(advances > samples.size());
        assertEquals(ids(expected), ids(build.result()));
        assertTrue(build.advance(() -> true));
        assertThrows(UnsupportedOperationException.class, () -> build.result().clear());
    }

    @Test void incrementalCatalogPublishesOnlyAfterCompletionAndRejectsStaleSessions() {
        var level = levelFixture("special_container", flintSample(1375, "recipe_only")).level();
        withMockedFluidEnv(() -> {
            var current = new AtomicBoolean(true);
            var build = startIncremental(level, current::get);
            assertFalse(build.advance(() -> true));
            assertTrue(allRecipes(level).isEmpty());
            assertCannotPublish(build);
            int advances = advanceSlices(build::advance, 64, () -> {
                assertById(false, waterFill().getId());
                assertTrue(allRecipes(level).isEmpty());
            });
            assertById(false, waterFill().getId());
            assertTrue(allRecipes(level).isEmpty());
            assertTrue(advances > 1 && advances < 10_000);
            assertTrue(build.publish());
            assertTrue(build.publish());
            var ready = allRecipes(level);
            assertFalse(ready.isEmpty());
            assertTrue(ready.stream().anyMatch(r -> r.filling() && r.fluid().getAmount() == 1375
                    && "recipe_only".equals(r.emptyContainer().getTag().getString("owner"))));
            assertSame(ready, allRecipes(level));

            FluidContainerCatalog.invalidate();
            assertCannotPublish(build);
            var cancelled = startIncremental(level, current::get);
            cancelled.cancel();
            assertFalse(cancelled.advance(() -> false));
            assertCannotPublish(cancelled);

            var stale = completeIncremental(level, current::get);
            current.set(false);
            assertCannotPublish(stale);
            current.set(true);
            CraftPlanningRevision.bump();
            assertCannotPublish(stale);

            assertTrue(completeIncremental(level, () -> true).publish());
            assertEquals(ids(ready), ids(allRecipes(level)));

            var replaced = completeIncremental(level, () -> true);
            when(level.getRecipeManager()).thenReturn(mock(RecipeManager.class));
            assertCannotPublish(replaced);
        });
    }

    @Test void probesRealForgeBucketsWithoutMutatingSamples() {
        var bucket = stack(Items.BUCKET, 6);
        var recipes = discoverBuckets(List.of(bucket, bucket.copy()), water(1));
        assertEquals(2, recipes.size());
        var fill = findFill(recipes);
        assertEquals(1000, fill.specs().get(1).count());
        assertTrue(fill.output().is(Items.WATER_BUCKET));
        assertEquals(6, bucket.getCount());
        assertFalse(bucket.hasTag());
        assertEquals(fill.getId(), waterFill().getId());
    }

    @Test void sourceFilledBucketDiscoversItsEmptyContainerAndFluid() {
        var recipes = discoverBuckets(List.of(stack(Items.LAVA_BUCKET)));
        assertEquals(2, recipes.size());
        var drain = findDrain(recipes);
        assertEquals(1000, drain.output().getCount());
        assertEquals(Fluids.LAVA, FluidTokenItem.fluid(drain.output()).getFluid());
        assertEquals(1, drain.secondaryOutputs().size());
        assertTrue(drain.secondaryOutputs().get(0).is(Items.BUCKET));
    }

    @Test void duplicateConversionOnlyCreatesOneRecipePerId() {
        var tokensCreated = new AtomicInteger();
        var recipes = FluidContainerCatalog.discover(List.of(stack(Items.WATER_BUCKET)), List.of(),
                FluidContainerCatalogTest::bucketHandler, f -> { tokensCreated.incrementAndGet(); return token(f); });
        assertEquals(2, recipes.size());
        assertEquals(recipes.size(), tokensCreated.get());
    }

    @Test void bucketSubclassWithoutCapabilitiesDiscoversBothConversionsFromFilledSample() {
        var buckets = FluidContainerBucketTestFixtures.subclassBuckets("poisonwater");
        var filled = stack(buckets.filled(), 3);
        assertNull(FluidContainerBucketTestFixtures.handler(filled.copyWithCount(1)));
        var recipes = discover(List.of(filled), List.of(), FluidContainerBucketTestFixtures::handler);
        assertEquals(2, recipes.size());
        assertTrue(recipes.stream().allMatch(r -> r.filledContainer().is(buckets.filled())
                && r.emptyContainer().is(Items.BUCKET) && r.fluid().getAmount() == 1000));
        var drain = findDrain(recipes);
        assertEquals(((BucketItem) buckets.filled()).getFluid(), FluidTokenItem.fluid(drain.output()).getFluid());
        assertTrue(drain.secondaryOutputs().get(0).is(Items.BUCKET));
        assertEquals(3, filled.getCount());
        assertFalse(filled.hasTag());
    }

    @Test void fluidCandidateCanFillIntoBucketSubclassWithoutCapabilities() {
        var buckets = FluidContainerBucketTestFixtures.subclassBuckets("candidate_poisonwater");
        var recipes = discover(List.of(stack(Items.BUCKET)),
                List.of(new FluidStack(((BucketItem) buckets.filled()).getFluid(), 1)),
                FluidContainerBucketTestFixtures::handler);
        assertEquals(2, recipes.size());
        var fill = findFill(recipes);
        assertTrue(fill.output().is(buckets.filled()));
        assertEquals(1000, fill.specs().get(1).count());
    }

    @Test void missingCapabilitiesDoNotTurnMobBucketsIntoPlainWaterRecipes() {
        assertTrue(discover(List.of(stack(Items.COD_BUCKET), stack(Items.AXOLOTL_BUCKET)), List.of(), s -> null).isEmpty());
        assertFalse(FluidContainerBucketSupport.needsFallback(stack(Items.COD_BUCKET)));
    }

    @Test void nonCanonicalBucketSubclassesRequireTheirRealFluidCapabilities() {
        var special = FluidContainerBucketTestFixtures.nonCanonicalBucket("special_water_bucket");
        var sample = stack(special);
        assertTrue(discover(List.of(sample), List.of(), s -> null).isEmpty());
        var recipes = discover(List.of(sample), List.of(),
                s -> s.is(special) || s.is(Items.BUCKET) || s.is(Items.WATER_BUCKET) ? new FluidBucketWrapper(s) : null);
        assertTrue(recipes.stream().anyMatch(r -> !r.filling() && r.filledContainer().is(special)));
    }

    @Test void bucketsWithoutCapabilitiesKeepTheirDeclaredEmptyContainers() {
        var buckets = FluidContainerBucketTestFixtures.buckets("missing_capability_wood");
        var recipes = discover(List.of(stack(buckets.filled())), List.of(), s -> null);
        assertEquals(2, recipes.size());
        assertTrue(recipes.stream().allMatch(r -> r.filledContainer().is(buckets.filled()) && r.emptyContainer().is(buckets.empty())));
    }

    @Test void thirdPartyBucketPairsKeepTheirOwnContainersInBothDirections() {
        var wood = FluidContainerBucketTestFixtures.buckets("wood");
        var bamboo = FluidContainerBucketTestFixtures.buckets("bamboo");
        var woodFilled = stack(wood.filled(), 3);
        var raw = FluidContainerBucketTestFixtures.handler(woodFilled.copyWithCount(1));
        raw.drain(1000, IFluidHandler.FluidAction.EXECUTE);
        assertTrue(raw.getContainer().is(Items.BUCKET));

        var recipes = discover(List.of(woodFilled, stack(bamboo.filled()), stack(Items.WATER_BUCKET)),
                List.of(), FluidContainerBucketTestFixtures::handler);
        assertEquals(6, recipes.size());
        for (var b : List.of(wood, bamboo)) {
            var pair = recipes.stream().filter(r -> r.filledContainer().is(b.filled())).toList();
            assertEquals(2, pair.size());
            assertTrue(pair.stream().allMatch(r -> r.emptyContainer().is(b.empty())));
            assertTrue(pair.stream().filter(r -> !r.filling()).allMatch(r -> r.secondaryOutputs().get(0).is(b.empty())));
        }
        assertTrue(recipes.stream().filter(r -> r.filledContainer().is(Items.WATER_BUCKET))
                .allMatch(r -> r.emptyContainer().is(Items.BUCKET)));
        var result = PureRecipePlanner.resolve(graph(recipes),
                Map.of(mat(wood.empty()), 1, waterMat(), 1000), List.of(demand(bamboo.filled(), 1)), 20);
        assertFalse(result.feasible(), result.toString());
        assertEquals(3, woodFilled.getCount());
    }

    @Test void customBucketCapabilitiesKeepTheirDeclaredDrainBehavior() {
        var buckets = FluidContainerBucketTestFixtures.buckets("custom_capability");
        var recipes = discover(List.of(stack(buckets.filled())), List.of(),
                s -> s.getItem() instanceof BucketItem ? new FluidBucketWrapper(s) {} : null);
        assertFalse(recipes.isEmpty());
        assertTrue(recipes.stream().filter(r -> !r.filling()).allMatch(r -> r.secondaryOutputs().get(0).is(Items.BUCKET)));
        assertFalse(recipes.stream().anyMatch(r -> r.emptyContainer().is(buckets.empty())));
    }

    @Test void ordinaryBucketCannotSilentlyStripFluidNbt() {
        var tagged = water(1000);
        tagged.getOrCreateTag().putString("variant", "special");
        assertTrue(discoverBuckets(List.of(stack(Items.BUCKET)), tagged).isEmpty());
    }

    @Test void thirstPurityWaterDiscoversGlassBottleConversionsInBothDirections() {
        var recipes = discoverPurityBottles();
        assertEquals(2, recipes.size());
        FluidContainerRecipe fill = findFill(recipes), drain = findDrain(recipes);
        assertTrue(fill.emptyContainer().is(Items.GLASS_BOTTLE));
        assertTrue(fill.output().is(Items.POTION));
        assertEquals(2, fill.output().getTag().getInt("Purity"));
        assertEquals(250, fill.fluid().getAmount());
        assertEquals(2, fill.fluid().getTag().getInt("Purity"));
        assertTrue(drain.filledContainer().is(Items.POTION));
        assertEquals(2, drain.filledContainer().getTag().getInt("Purity"));
        assertTrue(drain.secondaryOutputs().get(0).is(Items.GLASS_BOTTLE));
    }

    @Test void recursivePlanCanFillThirstPurityWaterIntoARequestedPlainWaterBottle() {
        var recipes = discoverPurityBottles();
        var result = PureRecipePlanner.resolve(graph(recipes),
                Map.of(mat(Items.GLASS_BOTTLE), 1, material(token(purityWater(2, 1))), 250), List.of(demand(waterBottle(0), 1)), 20);
        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(new PlannedStep(findFill(recipes).getId(), 1)), result.steps());
    }

    @Test void customCapacityAndFluidNbtAreKeptInBothDirections() {
        for (int capacity : List.of(250, 2000)) {
            var empty = flintSample(capacity, null);
            var tagged = water(1);
            tagged.getOrCreateTag().putString("variant", "special");
            var recipes = discover(List.of(empty), List.of(tagged), NbtContainer::new);
            assertEquals(2, recipes.size());
            FluidContainerRecipe fill = findFill(recipes), drain = findDrain(recipes);
            assertEquals(capacity, fill.specs().get(1).count());
            assertEquals(capacity, fill.fluid().getAmount());
            assertEquals("special", fill.fluid().getTag().getString("variant"));
            assertEquals(capacity, drain.output().getCount());
            assertEquals("special", FluidTokenItem.fluid(drain.output()).getTag().getString("variant"));
            assertTrue(ItemStack.isSameItemSameTags(empty, drain.secondaryOutputs().get(0)));
            assertFalse(empty.getTag().contains("content"));
        }
    }

    @Test void stackIdentityIgnoresCountButKeepsNbtDistinct() {
        var small = flintSample(250, null).copyWithCount(2);
        var recipes = discover(List.of(small, small.copyWithCount(7), flintSample(2000, null).copyWithCount(2)),
                List.of(water(1)), NbtContainer::new);
        assertEquals(4, recipes.size());
        assertEquals(1, recipes.stream().filter(FluidContainerRecipe::filling)
                .filter(r -> r.emptyContainer().getTag().getInt("capacity") == 250).count());
        assertEquals(1, recipes.stream().filter(FluidContainerRecipe::filling)
                .filter(r -> r.emptyContainer().getTag().getInt("capacity") == 2000).count());
    }

    @Test void nonBucketValidationOnlyProbesTheRequiredRuntimeHandler() {
        var recipe = new FluidContainerRecipe(id("missing_capability"), true,
                stack(Items.FLINT), stack(Items.STICK), water(250), token(water(250)));
        try (var capabilities = mockStatic(FluidUtil.class)) {
            capabilities.when(() -> FluidUtil.getFluidHandler(any(ItemStack.class))).thenReturn(LazyOptional.empty());
            assertFalse(FluidContainerCatalog.isValid(recipe));
            capabilities.verify(() -> FluidUtil.getFluidHandler(any(ItemStack.class)), times(1));
        }
    }

    @Test void multiTankContainersAreNotReducedToOneFluid() {
        assertTrue(discover(List.of(flintSample(250, null)), List.of(water(1)),
                s -> new NbtContainer(s) { @Override public int getTanks() { return 2; } }).isEmpty());
    }

    @Test void waterAndBucketBecomeARealRecipeNode() {
        var result = planBuckets(Map.of(mat(Items.BUCKET), 1, waterMat(), 1000), demand(Items.WATER_BUCKET, 1));
        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(new PlannedStep(waterFill().getId(), 1)), result.steps());
        assertEquals(0L, result.remaining().getOrDefault(mat(Items.BUCKET), 0L));
        assertEquals(0L, result.remaining().getOrDefault(waterMat(), 0L));
        assertTrue(ModType.FLUID_CONTAINER.isVirtual());
        assertEquals(ModType.PureProjectionAudit.SUPPORTED, ModType.FLUID_CONTAINER.pureProjectionAudit());
    }

    @Test void recursivelyProducesFluidAndMissingBucketBeforeFilling() {
        var produceWater = waterProducer("produce_water");
        var makeBucket = recipe("make_bucket", mat(Items.BUCKET), 1, demand(Items.IRON_INGOT, 3));
        var result = PureRecipePlanner.resolve(bucketGraphWith(produceWater, makeBucket),
                Map.of(mat(Items.ICE), 2, mat(Items.IRON_INGOT), 3), List.of(demand(Items.WATER_BUCKET, 1)), 25);
        assertTrue(result.feasible(), result.toString());
        assertEquals(3, result.steps().size());
        assertTrue(result.steps().contains(new PlannedStep(produceWater.recipeId(), 2)));
        assertTrue(result.steps().contains(new PlannedStep(makeBucket.recipeId(), 1)));
        assertEquals(waterFill().getId(), result.steps().get(2).recipeId());
    }

    @Test void existingFilledBucketNeedsNoConversion() {
        var result = planBuckets(Map.of(mat(Items.WATER_BUCKET), 1), demand(Items.WATER_BUCKET, 1));
        assertTrue(result.feasible());
        assertTrue(result.steps().isEmpty());
    }

    @Test void downstreamRecipeRecursivelyProducesFluidAndFillsItsBucket() {
        var produceWater = waterProducer("produce_water_for_clay");
        var useBucket = recipe("use_water_bucket", mat(Items.CLAY_BALL), 4, demand(Items.WATER_BUCKET, 1), demand(Items.DIRT, 1));
        var result = PureRecipePlanner.resolve(bucketGraphWith(produceWater, useBucket),
                Map.of(mat(Items.ICE), 2, mat(Items.BUCKET), 1, mat(Items.DIRT), 1), List.of(demand(Items.CLAY_BALL, 4)), 25);
        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(new PlannedStep(produceWater.recipeId(), 2), new PlannedStep(waterFill().getId(), 1),
                new PlannedStep(useBucket.recipeId(), 1)), result.steps());
    }

    @Test void twoDemandsCannotShareOneBucketOrTheSameFluid() {
        for (var stock : List.of(Map.of(mat(Items.BUCKET), 1, waterMat(), 2000), Map.of(mat(Items.BUCKET), 2, waterMat(), 1000))) {
            var result = planBuckets(stock, demand(Items.WATER_BUCKET, 1), demand(Items.WATER_BUCKET, 1));
            assertFalse(result.feasible(), result.toString());
        }
    }

    @Test void reverseConversionsCannotCreateResourcesWithoutStock() {
        assertFalse(planBuckets(Map.of(), demand(Items.WATER_BUCKET, 1)).feasible());
    }

    @Test void filledBucketCanSupplyLiquidDemand() {
        var result = planBuckets(Map.of(mat(Items.WATER_BUCKET), 1), demand(token(water(1)), 750));
        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(new PlannedStep(waterDrain().getId(), 1)), result.steps());
        assertEquals(250, result.remaining().get(waterMat()));
    }

    // ── Shared & Local Builders / Fixtures ──

    static ItemStack token(FluidStack fluid) { return FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), fluid); }
    static List<FluidContainerRecipe> buckets() { return discoverBuckets(List.of(stack(Items.BUCKET), stack(Items.WATER_BUCKET)), water(1), new FluidStack(Fluids.LAVA, 1)); }
    static FluidContainerRecipe waterFill() { return buckets().stream().filter(r -> r.filling() && r.fluid().getFluid() == Fluids.WATER).findFirst().orElseThrow(); }
    static FluidContainerRecipe waterDrain() { return buckets().stream().filter(r -> !r.filling() && r.fluid().getFluid() == Fluids.WATER).findFirst().orElseThrow(); }
    static MaterialRef material(ItemStack s) { return ImmutableRecipeGraphProjector.material(s, true); }
    static IngredientRef demand(ItemStack s, int count) { return new IngredientRef(List.of(material(s)), count, NbtMatchMode.EXACT); }

    static ImmutableRecipeGraph graph(List<FluidContainerRecipe> recipes) {
        Map<Item, List<RecipeCatalogEntry>> index = new HashMap<>();
        Map<MaterialRef, List<RecipeNode>> projected = new HashMap<>();
        FluidContainerCatalog.publish(recipes, index, new HashSet<>(), projected);
        for (var r : recipes) assertTrue(index.get(r.output().getItem()).stream().anyMatch(e -> e.recipe().getId().equals(r.getId())));
        return new ImmutableRecipeGraph(projected);
    }

    private static ItemStack stack(Item item) { return new ItemStack(item); }
    private static ItemStack stack(Item item, int count) { return new ItemStack(item, count); }
    private static MaterialRef mat(Item item) { return material(stack(item)); }
    private static MaterialRef waterMat() { return material(token(water(1))); }
    private static IngredientRef demand(Item item, int count) { return demand(stack(item), count); }
    private static FluidStack water(int amount) { return new FluidStack(Fluids.WATER, amount); }
    private static List<?> ids(List<FluidContainerRecipe> recipes) { return recipes.stream().map(FluidContainerRecipe::getId).toList(); }
    private static FluidContainerRecipe findFill(List<FluidContainerRecipe> recipes) { return recipes.stream().filter(FluidContainerRecipe::filling).findFirst().orElseThrow(); }
    private static FluidContainerRecipe findDrain(List<FluidContainerRecipe> recipes) { return recipes.stream().filter(r -> !r.filling()).findFirst().orElseThrow(); }
    private static List<FluidContainerRecipe> discover(List<ItemStack> s, List<FluidStack> f, Function<ItemStack, IFluidHandlerItem> h) { return FluidContainerCatalog.discover(s, f, h, FluidContainerCatalogTest::token); }
    private static List<FluidContainerRecipe> discoverBuckets(List<ItemStack> s, FluidStack... f) { return discover(s, List.of(f), FluidContainerCatalogTest::bucketHandler); }
    private static IFluidHandlerItem bucketHandler(ItemStack s) { return s.is(Items.BUCKET) || s.is(Items.WATER_BUCKET) || s.is(Items.LAVA_BUCKET) ? new FluidBucketWrapper(s) : null; }
    private static PureRecipePlanner.Result planBuckets(Map<MaterialRef, Integer> stock, IngredientRef... demands) { return PureRecipePlanner.resolve(graph(buckets()), stock, List.of(demands), 20); }
    private static FluidContainerCatalog.IncrementalIndex startIncremental(ServerLevel level, BooleanSupplier valid) { return FluidContainerCatalog.incrementalIndex(level, new HashMap<>(), new HashSet<>(), new HashMap<>(), valid); }
    private static void indexSync(ServerLevel level) { FluidContainerCatalog.index(level, new HashMap<>(), new HashSet<>(), new HashMap<>()); }
    private static FluidStack purityWater(int purity) { return purityWater(purity, 250); }
    private static FluidStack purityWater(int purity, int amt) { var f = water(amt); f.getOrCreateTag().putInt("Purity", purity); return f; }
    private static ItemStack waterBottle(int purity) { var b = PotionUtils.setPotion(stack(Items.POTION), Potions.WATER); if (purity != 0) b.getOrCreateTag().putInt("Purity", purity); return b; }
    private static List<FluidContainerRecipe> discoverPurityBottles() { return discover(List.of(stack(Items.GLASS_BOTTLE), waterBottle(2)), List.of(purityWater(2, 1)), InkBottleFluidHandler::create); }
    private static RecipeNode waterProducer(String name) { return new RecipeNode(id(name), waterMat(), 500, List.of(demand(Items.ICE, 1)), "generic", id("test_machine")); }
    private static void assertRecipeMatches(FluidContainerRecipe expected, FluidContainerRecipe actual) {
        assertEquals(expected.getId(), actual.getId());
        assertTrue(ItemStack.isSameItemSameTags(expected.emptyContainer(), actual.emptyContainer()));
        assertTrue(ItemStack.isSameItemSameTags(expected.filledContainer(), actual.filledContainer()));
        assertTrue(expected.fluid().isFluidEqual(actual.fluid()));
    }
    private static List<FluidContainerRecipe> discoverNbtWater(ItemStack sample) { return discover(List.of(sample), List.of(water(1)), NbtContainer::new); }
    private static void assertById(boolean present, ResourceLocation... ids) { for (var id : ids) if (present) assertNotNull(byId(id)); else assertNull(byId(id)); }
    private static void assertCannotPublish(FluidContainerCatalog.IncrementalIndex... builds) { for (var b : builds) assertFalse(b.publish()); }
    private static int advanceSlices(Predicate<BooleanSupplier> step, int sliceWork, Runnable whileIncomplete) {
        int advances = 0;
        while (true) {
            var work = new AtomicInteger();
            boolean done = step.test(() -> work.getAndIncrement() >= sliceWork);
            advances++;
            if (done) return advances;
            whileIncomplete.run();
            assertTrue(advances < 10_000);
        }
    }
    private static FluidContainerCatalog.IncrementalIndex completeIncremental(ServerLevel level, BooleanSupplier valid) {
        var build = startIncremental(level, valid); assertTrue(build.advance(() -> false)); return build;
    }
    private static FluidContainerDiskCache.Match loadCache(Path file, ItemStack empty, FluidStack fluid) throws Exception {
        var cache = new FluidContainerDiskCache(file, () -> new byte[32]);
        assertNotNull(cache.loading().get(5, TimeUnit.SECONDS));
        cache.add(empty); cache.add(fluid); return cache.match();
    }
    private static void withMockedTokens(Runnable body) {
        try (var tokens = mockStatic(FluidTokenItem.class, CALLS_REAL_METHODS)) {
            tokens.when(() -> FluidTokenItem.token(any(FluidStack.class))).thenAnswer(c -> token(c.getArgument(0)));
            body.run();
        }
    }
    private static ImmutableRecipeGraph bucketGraphWith(RecipeNode... extras) {
        var projected = new HashMap<>(graph(buckets()).recipesByOutput());
        for (var node : extras) {
            var list = new ArrayList<>(projected.getOrDefault(node.output(), List.of()));
            list.add(node); projected.put(node.output(), list);
        }
        return new ImmutableRecipeGraph(projected);
    }
    private record LevelFixture(ServerLevel level, RecipeManager manager, Recipe<?> recipe) {}
    private static LevelFixture levelFixture(String recipeName, ItemStack sample) {
        var level = mock(ServerLevel.class); var manager = mock(RecipeManager.class);
        when(level.getRecipeManager()).thenReturn(manager); when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        Recipe<?> recipe = new ShapelessRecipe(id(recipeName), "", CraftingBookCategory.MISC, sample, NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.DIRT)));
        when(manager.getRecipes()).thenReturn(List.of(recipe));
        return new LevelFixture(level, manager, recipe);
    }
    private static ItemStack flintSample(int capacity, String owner) {
        var s = stack(Items.FLINT); s.getOrCreateTag().putInt("capacity", capacity);
        if (owner != null) s.getOrCreateTag().putString("owner", owner); return s;
    }
    private static void withMockedFluidEnv(Runnable body) {
        FluidContainerCatalog.invalidate();
        try {
            withMockedTokens(() -> {
                try (var cap = mockStatic(FluidUtil.class, CALLS_REAL_METHODS)) {
                    cap.when(() -> FluidUtil.getFluidHandler(any(ItemStack.class))).thenAnswer(c -> {
                        ItemStack s = c.getArgument(0);
                        IFluidHandlerItem h = s.is(Items.FLINT) || s.is(Items.STICK) ? new NbtContainer(s) : bucketHandler(s);
                        return h == null ? LazyOptional.empty() : LazyOptional.of(() -> h);
                    });
                    body.run();
                }
            });
        } finally { FluidContainerCatalog.invalidate(); }
    }
    private static class NbtContainer implements IFluidHandlerItem {
        private ItemStack stack;
        NbtContainer(ItemStack stack) { this.stack = stack; }
        @Override public ItemStack getContainer() { return stack; }
        @Override public int getTanks() { return 1; }
        @Override public FluidStack getFluidInTank(int tank) {
            return stack.hasTag() && stack.getTag().contains("content")
                    ? FluidStack.loadFluidStackFromNBT(stack.getTag().getCompound("content")) : FluidStack.EMPTY;
        }
        @Override public int getTankCapacity(int tank) { return stack.getOrCreateTag().getInt("capacity"); }
        @Override public boolean isFluidValid(int tank, FluidStack resource) { return true; }
        @Override public int fill(FluidStack resource, FluidAction action) {
            if (!getFluidInTank(0).isEmpty()) return 0;
            int amount = Math.min(resource.getAmount(), getTankCapacity(0));
            if (action.execute() && amount > 0) {
                var tag = stack.getTag().copy(); var filled = resource.copy(); filled.setAmount(amount);
                tag.put("content", filled.writeToNBT(new CompoundTag()));
                stack = stack(Items.STICK); stack.setTag(tag);
            }
            return amount;
        }
        @Override public FluidStack drain(FluidStack r, FluidAction a) { return r.isFluidEqual(getFluidInTank(0)) ? drain(r.getAmount(), a) : FluidStack.EMPTY; }
        @Override public FluidStack drain(int amount, FluidAction action) {
            var fluid = getFluidInTank(0);
            if (fluid.isEmpty() || amount < fluid.getAmount()) return FluidStack.EMPTY;
            if (action.execute()) { var tag = stack.getTag().copy(); tag.remove("content"); stack = stack(Items.FLINT); stack.setTag(tag); }
            return fluid;
        }
    }
}
