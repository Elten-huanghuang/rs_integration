package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.crafting.fluid.token.ExperienceFluidNormalization;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.api.storage.IStorage;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.preview.FluidCraftingPreviewElement;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.preview.ItemCraftingPreviewElement;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.availability.MaterialAvailability;
import com.huanghuang.rsintegration.crafting.availability.RecipeAvailabilityKey;
import com.huanghuang.rsintegration.crafting.endpoint.SessionCraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.service.CraftPlanStorageService;
import com.huanghuang.rsintegration.crafting.service.CraftRecipeResolver;
import com.huanghuang.rsintegration.crafting.service.RecipeAvailabilityChecker;
import com.huanghuang.rsintegration.crafting.support.RecipeStageGate;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.CookingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.autocrafting.ICraftingManager;
import com.refinedmods.refinedstorage.api.autocrafting.ICraftingPattern;
import com.refinedmods.refinedstorage.api.autocrafting.ICraftingPatternContainer;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.INetworkNodeGraph;
import com.refinedmods.refinedstorage.api.network.INetworkNodeGraphEntry;
import com.refinedmods.refinedstorage.api.network.node.INetworkNode;
import com.refinedmods.refinedstorage.api.network.security.ISecurityManager;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.CraftingManager;
import com.refinedmods.refinedstorage.apiimpl.storage.cache.ItemStorageCache;
import com.refinedmods.refinedstorage.apiimpl.storage.cache.FluidStorageCache;
import com.refinedmods.refinedstorage.apiimpl.storage.disk.ItemStorageDisk;
import com.refinedmods.refinedstorage.apiimpl.storage.disk.FluidStorageDisk;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.ForgeConfigSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest.Decision.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NativePatternLookupTest extends BootstrapTest {
    private ServerPlayer player;
    private ForgeConfigSpec.BooleanValue original;
    private ForgeConfigSpec.BooleanValue config;
    private static final StorageReference REFERENCE = new StorageReference(RefinedStorageIds.BACKEND, "pattern-test");

    @BeforeEach
    void setup() throws Exception {
        MinecraftServer server = mock(MinecraftServer.class);
        when(server.isSameThread()).thenReturn(true);
        player = mock(ServerPlayer.class);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        var serverField = ServerPlayer.class.getField("server");
        serverField.setAccessible(true);
        serverField.set(player, server);
        original = RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW;
        config = mock(ForgeConfigSpec.BooleanValue.class);
        RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW = config;
        when(config.get()).thenReturn(true);
        PatternRequest.configChanged();
    }

    @AfterEach
    void restore() {
        RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW = original;
        PatternRequest.configChanged();
    }

    @Test
    void nativePatternVersionsAreExplicitlyVerifiedNotAssumedByRange() {
        assertTrue(NativePatternExtractionFence.supportedVersion("1.12.3"));
        assertTrue(NativePatternExtractionFence.supportedVersion("1.12.4"));
        for (String unknown : new String[]{"1.12.2", "1.12.5", "1.13.0", "1.12.3-custom", "", null}) {
            assertFalse(NativePatternExtractionFence.supportedVersion(unknown));
        }
    }

    @Test void unboundSmeltingButtonNeedsAnExactAuthorizedPatternAndNeverStartsCrafting() {
        assertTrue(original.getDefault());
        var fixture = new Fixture();
        var level = mock(ServerLevel.class);
        when(player.serverLevel()).thenReturn(level);
        when(player.getServer()).thenReturn(player.server);
        var id = ResourceLocation.parse("test:unbound_smelting");
        var output = new ItemStack(Items.IRON_INGOT);
        var recipe = new SmeltingRecipe(id, "", CookingBookCategory.MISC,
                Ingredient.of(Items.RAW_IRON), output, 0, 200);
        var key = RecipeAvailabilityKey.pattern(id);
        var auto = RSIntegrationConfig.ENABLE_AUTO_CRAFTING;
        var enabled = mock(ForgeConfigSpec.BooleanValue.class);
        RSIntegrationConfig.ENABLE_AUTO_CRAFTING = enabled;
        when(enabled.get()).thenReturn(true);
        try (var recipes = mockStatic(CraftRecipeResolver.class);
             var stages = mockStatic(RecipeStageGate.class);
             var storage = mockStatic(CraftPlanStorageService.class)) {
            recipes.when(() -> CraftRecipeResolver.resolve(level, id)).thenReturn(recipe);
            storage.when(() -> CraftPlanStorageService.resolveEndpoint(eq(player), isNull(), isNull(), any()))
                    .thenReturn(new SessionCraftStorageEndpoint(fixture.session));
            var tagged = output.copy();
            tagged.getOrCreateTag().putInt("grade", 2);
            fixture.outputs(tagged);
            assertEquals(MaterialAvailability.UNKNOWN, RecipeAvailabilityChecker.check(player, key));
            fixture.outputs(output);
            assertEquals(MaterialAvailability.PATTERN, RecipeAvailabilityChecker.check(player, key));
            when(fixture.security.hasPermission(Permission.AUTOCRAFTING, player)).thenReturn(false);
            assertEquals(MaterialAvailability.UNKNOWN, RecipeAvailabilityChecker.check(player, key));
            when(fixture.security.hasPermission(Permission.AUTOCRAFTING, player)).thenReturn(true);
            when(config.get()).thenReturn(false);
            assertEquals(MaterialAvailability.UNKNOWN, RecipeAvailabilityChecker.check(player, key));
            assertTrue(fixture.manager.getTasks().isEmpty());
        } finally {
            RSIntegrationConfig.ENABLE_AUTO_CRAFTING = auto;
        }
    }

    @Test void parentEscrowAlreadyHasAnOwnerBeforeFirstNativeLeaf() {
        var parent = UUID.randomUUID();
        var anchor = UUID.randomUUID();
        var network = mock(INetwork.class, withSettings().extraInterfaces(PatternNetworkIdentity.class));
        var identity = (PatternNetworkIdentity) network;
        when(identity.rsi$ensurePatternAnchor()).thenReturn(anchor);
        when(identity.rsi$patternAnchor()).thenReturn(anchor);
        try {
            assertTrue(OwnedPatternTasks.registerParent(network, player.getUUID(), parent, REFERENCE));
            assertFalse(OwnedPatternTasks.registerParent(network, UUID.randomUUID(), parent, REFERENCE));
            var origin = OwnedPatternTasks.escrowOrigin(player.server, REFERENCE, parent);
            assertNotNull(origin);
            assertEquals(player.getUUID(), origin.owner());
            assertEquals(anchor, origin.anchor());
            assertTrue(origin.verified());
            OwnedPatternTasks.networkRemoved(network);
            var offline = OwnedPatternTasks.escrowOrigin(player.server, REFERENCE, parent);
            assertNotNull(offline);
            assertEquals(origin.owner(), offline.owner());
            assertFalse(offline.verified());
            OwnedPatternTasks.releaseParent(parent);
            assertNull(OwnedPatternTasks.escrowOrigin(player.server, REFERENCE, parent));
        } finally {
            OwnedPatternTasks.finishNormalStop(player.server);
        }
    }

    @Test void convertibleFluidNeverEntersNativeDiskWriteOrConversion() {
        var network = mock(INetwork.class);
        var offered = new FluidStack(Fluids.WATER, 1000);
        try (var normalization = mockStatic(ExperienceFluidNormalization.class)) {
            normalization.when(() -> ExperienceFluidNormalization.canNormalize(offered)).thenReturn(true);
            var rest = NativePatternWriteFence.fluid(network, offered, 250, Action.PERFORM,
                    () -> fail("不允许在原生回写中触发转换或插入"));
            assertEquals(250, rest.getAmount());
            assertEquals(1000, offered.getAmount());
            normalization.verify(() -> ExperienceFluidNormalization.canNormalize(offered));
            verifyNoInteractions(network);
        }
    }

    @Test
    void exactNullEmptyAndHashCollisionsDoNotSharePositiveOrNegativeCacheEntries() {
        Fixture fixture = new Fixture();
        ItemStack plain = new ItemStack(Items.IRON_INGOT);
        ItemStack empty = new ItemStack(Items.IRON_INGOT);
        empty.setTag(new CompoundTag());
        ItemStack aa = tagged("Aa", 3);
        ItemStack bb = tagged("BB", 1);
        fixture.outputs(empty, aa);
        var p = PatternTarget.of(plain);
        var e = PatternTarget.of(empty);
        var a = PatternTarget.of(aa);
        var b = PatternTarget.of(bb);
        assertNotEquals(p, e);
        assertNotEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertNull(p.toStack().getTag());
        assertEquals(new CompoundTag(), e.toStack().getTag());

        // 原始栈及生成的查询栈此后可以被修改，但键本身不可受影响。
        aa.getTag().putInt("mutated", 1);
        a.toStack().getTag().putInt("mutated", 2);
        assertEquals(PatternTarget.of(tagged("Aa", 64)), a);
        var request = PatternRequest.open(player, fixture.session);
        assertEquals(MISS, request.probe(p));
        assertEquals(HIT, request.probe(e));
        assertEquals(HIT, request.probe(a));
        assertEquals(MISS, request.probe(b));
        for (int i = 0; i < 100; i++) {
            assertEquals(HIT, request.probe(PatternTarget.of(tagged("Aa", i + 1))));
            assertEquals(MISS, request.probe(b));
            assertEquals(UNKNOWN, request.probe(null));
        }
        verify(fixture.manager, times(4)).getPattern(any(ItemStack.class));
        verify(fixture.manager, never()).getPatterns();

        var reverse = PatternRequest.open(player, fixture.session);
        assertEquals(MISS, reverse.probe(b));
        assertEquals(HIT, reverse.probe(a));
        assertEquals(HIT, reverse.probe(e));
        assertEquals(MISS, reverse.probe(p));
        verify(fixture.manager, times(8)).getPattern(any(ItemStack.class));
        verify(fixture.manager, never()).create(any(ItemStack.class), anyInt());
    }

    @Test
    void stableInvalidPatternUsesSingleProbeAcrossConsumersAndSlicesButNewRequestMayRetry() {
        Fixture fixture = new Fixture();
        var target = PatternTarget.of(new ItemStack(Items.IRON_INGOT));
        fixture.outputs(target.toStack());
        var invalid = mock(ICraftingPattern.class);
        doReturn(invalid).when(fixture.manager).getPattern(any(ItemStack.class));
        when(invalid.isValid()).thenReturn(false);
        clearInvocations(fixture.manager);
        var request = PatternRequest.open(player, fixture.session);
        for (int slice = 0; slice < 2; slice++) {
            request.beginSlice();
            try {
                for (int consumer = 0; consumer < 200; consumer++) assertEquals(UNKNOWN, request.probe(target));
            } finally {
                request.endSlice();
            }
        }
        assertEquals(UNKNOWN, request.probe(target));
        verify(fixture.manager, times(1)).getPattern(any(ItemStack.class));
        verify(fixture.manager, never()).getPatterns();
        verify(fixture.manager, never()).create(any(ItemStack.class), anyInt());

        // 同一请求保持未决，不允许把暂时故障猜成未命中，下一独立请求仍可恢复。
        when(invalid.isValid()).thenReturn(true);
        assertEquals(UNKNOWN, request.probe(target));
        assertEquals(HIT, PatternRequest.open(player, fixture.session).probe(target));
        verify(fixture.manager, times(2)).getPattern(any(ItemStack.class));
        when(fixture.security.hasPermission(Permission.AUTOCRAFTING, player)).thenReturn(false);
        assertThrows(PatternRequest.StaleCaptureException.class, request::beginSlice);
        verify(fixture.manager, times(2)).getPattern(any(ItemStack.class));
    }

    @Test
    void nativeRebuildInvalidatesCachedMissAndHitWithoutOrdinaryStockChangesInvalidating() {
        Fixture fixture = new Fixture();
        PatternTarget target = PatternTarget.of(new ItemStack(Items.IRON_INGOT));
        var old = PatternRequest.open(player, fixture.session);
        assertEquals(MISS, old.probe(target));
        fixture.items.add(new ItemStack(Items.GOLD_INGOT), 1, false, false);
        assertTrue(PatternRequest.isCurrent(player, fixture.session, old.stamp()));
        fixture.outputs(target.toStack());
        assertEquals(UNKNOWN, old.probe(target));
        assertFalse(PatternRequest.isCurrent(player, fixture.session, old.stamp()));

        var updated = PatternRequest.open(player, fixture.session);
        assertEquals(HIT, updated.probe(target));
        fixture.outputs();
        assertFalse(PatternRequest.isCurrent(player, fixture.session, updated.stamp()));
        assertEquals(UNKNOWN, updated.probe(target));
        assertEquals(MISS, PatternRequest.open(player, fixture.session).probe(target));
    }

    @Test
    void sameReferenceWithNewNativeInstanceAndObservedDisconnectInvalidateStamp() {
        Fixture fixture = new Fixture();
        var old = PatternRequest.open(player, fixture.session);
        Fixture replacement = new Fixture();
        assertEquals(fixture.session.reference(), replacement.session.reference());
        assertFalse(PatternRequest.isCurrent(player, replacement.session, old.stamp()));
        when(fixture.network.canRun()).thenReturn(false);
        assertEquals(PatternStamp.Mode.INDETERMINATE, PatternRequest.open(player, fixture.session).stamp().mode());
        assertFalse(PatternRequest.isCurrent(player, fixture.session, old.stamp()));
        when(fixture.network.canRun()).thenReturn(true);
        assertFalse(PatternRequest.isCurrent(player, fixture.session, old.stamp()));
    }

    @Test
    void authorizationAndConfigAreRequiredEvenForCachedHitsAndMisses() {
        Fixture fixture = new Fixture();
        PatternTarget target = PatternTarget.of(new ItemStack(Items.IRON_INGOT));
        fixture.outputs(target.toStack());
        var old = PatternRequest.open(player, fixture.session);
        assertEquals(HIT, old.probe(target));
        when(fixture.security.hasPermission(Permission.AUTOCRAFTING, player)).thenReturn(false);
        assertEquals(UNKNOWN, old.probe(target));
        assertFalse(PatternRequest.isCurrent(player, fixture.session, old.stamp()));
        var denied = PatternRequest.open(player, fixture.session);
        assertEquals(PatternStamp.Mode.UNAVAILABLE, denied.stamp().mode());
        assertEquals(UNKNOWN, denied.probe(target));
        verify(fixture.manager, times(1)).getPattern(any(ItemStack.class));
        when(fixture.security.hasPermission(Permission.AUTOCRAFTING, player)).thenReturn(true);
        assertFalse(PatternRequest.isCurrent(player, fixture.session, denied.stamp()));
        var allowed = PatternRequest.open(player, fixture.session);
        when(config.get()).thenReturn(false);
        PatternRequest.configChanged();
        var disabled = PatternRequest.open(player, fixture.session);
        assertEquals(PatternStamp.DISABLED, disabled.stamp());
        assertEquals(UNKNOWN, disabled.probe(target));
        assertFalse(PatternRequest.isCurrent(player, fixture.session, allowed.stamp()));
        when(config.get()).thenReturn(true);
        PatternRequest.configChanged();
        assertFalse(PatternRequest.isCurrent(player, fixture.session, allowed.stamp()));
        verify(fixture.manager, times(1)).getPattern(any(ItemStack.class));
    }

    @Test
    void oldEntranceMayOnlyProveEmptyForTheStandardCurrentManager() {
        Fixture fixture = new Fixture();
        var request = PatternRequest.open(player, fixture.session);
        assertTrue(request.isKnownEmpty());
        verify(fixture.manager, times(1)).getPatterns();
        verify(fixture.manager, never()).getPattern(any(ItemStack.class));
        fixture.outputs(new ItemStack(Items.IRON_INGOT));
        assertFalse(request.isKnownEmpty());
        assertFalse(PatternRequest.open(player, fixture.session).isKnownEmpty());
        ICraftingManager unknown = mock(ICraftingManager.class);
        when(fixture.network.getCraftingManager()).thenReturn(unknown);
        var unknownRequest = PatternRequest.open(player, fixture.session);
        assertEquals(PatternStamp.Mode.INDETERMINATE, unknownRequest.stamp().mode());
        assertFalse(unknownRequest.isKnownEmpty());
        assertEquals(UNKNOWN, unknownRequest.probe(PatternTarget.of(new ItemStack(Items.IRON_INGOT))));
        verify(unknown, never()).getPatterns();
        verify(unknown, never()).getPattern(any(ItemStack.class));
    }

    @Test
    void oneCaptureSliceReusesBothCacheResultsWithoutPerConsumerAuthorizationReads() {
        Fixture fixture = new Fixture();
        PatternTarget hit = PatternTarget.of(new ItemStack(Items.GOLD_INGOT));
        PatternTarget miss = PatternTarget.of(new ItemStack(Items.IRON_INGOT));
        fixture.outputs(hit.toStack());
        var request = PatternRequest.open(player, fixture.session);
        clearInvocations(fixture.security, fixture.manager);
        request.beginSlice();
        try {
            for (int i = 0; i < 100; i++) {
                assertEquals(HIT, request.probe(hit));
                assertEquals(MISS, request.probe(miss));
            }
        } finally {
            request.endSlice();
        }
        verify(fixture.manager, times(2)).getPattern(any(ItemStack.class));
        // 每片两次授权＋每个真实目标前后授权各一次，不随消费边数增长。
        verify(fixture.security, times(6)).hasPermission(Permission.AUTOCRAFTING, player);
        clearInvocations(fixture.security, fixture.manager);
        request.beginSlice();
        try {
            for (int i = 0; i < 100; i++) assertEquals(MISS, request.probe(miss));
        } finally {
            request.endSlice();
        }
        verify(fixture.manager, never()).getPattern(any(ItemStack.class));
        verify(fixture.security, times(2)).hasPermission(Permission.AUTOCRAFTING, player);
    }

    @Test
    void changedPatternWithinSlicePoisonsRequestBeforeReturningAnyResult() {
        Fixture fixture = new Fixture();
        PatternTarget target = PatternTarget.of(new ItemStack(Items.IRON_INGOT));
        var request = PatternRequest.open(player, fixture.session);
        request.beginSlice();
        assertEquals(MISS, request.probe(target));
        fixture.outputs(target.toStack());
        // 同片的值只是暂存；出口不得把旧 MISS 所生成的普通图交给后续求解。
        assertEquals(MISS, request.probe(target));
        assertThrows(PatternRequest.StaleCaptureException.class, request::endSlice);
        assertThrows(PatternRequest.StaleCaptureException.class, request::beginSlice);
        assertEquals(UNKNOWN, request.probe(target));
        assertEquals(HIT, PatternRequest.open(player, fixture.session).probe(target));
    }

    @Test
    void captureSliceRechecksBetweenSlicesAndDoesNotSurviveAnException() {
        Fixture fixture = new Fixture();
        PatternTarget target = PatternTarget.of(new ItemStack(Items.IRON_INGOT));
        var request = PatternRequest.open(player, fixture.session);
        RuntimeException injected = new RuntimeException("test failure");
        assertSame(injected, assertThrows(RuntimeException.class, () -> {
            request.beginSlice();
            try {
                assertEquals(MISS, request.probe(target));
                assertThrows(IllegalStateException.class, request::beginSlice);
                throw injected;
            } finally {
                request.endSlice();
            }
        }));
        // 已结束且未过期的请求可以重新进入，不会遗留上片的 scope。
        request.beginSlice();
        request.endSlice();
        when(fixture.security.hasPermission(Permission.AUTOCRAFTING, player)).thenReturn(false);
        assertThrows(PatternRequest.StaleCaptureException.class, request::beginSlice);
        when(fixture.security.hasPermission(Permission.AUTOCRAFTING, player)).thenReturn(true);
        // 观察到撤权的请求不可重新激活；直接探测也不能取之前的MISS。
        assertEquals(UNKNOWN, request.probe(target));

        var second = PatternRequest.open(player, fixture.session);
        second.beginSlice();
        assertEquals(MISS, second.probe(target));
        second.endSlice();
        fixture.outputs(target.toStack());
        assertThrows(PatternRequest.StaleCaptureException.class, second::beginSlice);
    }

    @Test
    void anotherThreadCannotReadEvenTheCachedSliceResult() {
        Fixture fixture = new Fixture();
        PatternTarget target = PatternTarget.of(new ItemStack(Items.IRON_INGOT));
        var request = PatternRequest.open(player, fixture.session);
        request.beginSlice();
        try {
            assertEquals(MISS, request.probe(target));
            var rejected = new AtomicBoolean();
            var worker = new Thread(() -> {
                try {
                    request.probe(target);
                } catch (IllegalStateException expected) {
                    rejected.set(true);
                }
            });
            worker.start();
            try {
                worker.join(2000L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                fail(interrupted);
            }
            assertFalse(worker.isAlive());
            assertTrue(rejected.get());
        } finally {
            request.endSlice();
        }
    }

    @Test
    void stage2OnlyCallsVerifiedFinalFactoryAndRejectsRootPositiveOverflow() {
        Fixture fixture = new Fixture();
        ItemStack target = new ItemStack(Items.DIAMOND);
        fixture.outputs(target);
        var request = PatternRequest.open(player, fixture.session);
        var exact = PatternTarget.of(target);
        assertEquals(NativePatternPreview.Status.UNSUPPORTED, request.preview(exact, 1).status());
        assertEquals(NativePatternPreview.Status.UNSAFE_QUANTITY, request.preview(exact, Integer.MAX_VALUE + 1L).status());
        request.beginSlice();
        try {
            assertThrows(IllegalStateException.class, () -> request.preview(exact, 1));
        } finally {
            request.endSlice();
        }
        verify(fixture.manager, never()).create(any(ItemStack.class), anyInt());

        ICraftingPattern pattern = mock(ICraftingPattern.class);
        when(pattern.isProcessing()).thenReturn(true);
        when(pattern.getOutputs()).thenReturn(NonNullList.of(ItemStack.EMPTY, target));
        when(pattern.getInputs()).thenReturn(List.of(NonNullList.of(ItemStack.EMPTY, new ItemStack(Items.COAL, 32))));
        when(pattern.getFluidInputs()).thenReturn(List.of());
        when(pattern.getFluidOutputs()).thenReturn(NonNullList.create());
        assertTrue(NativePatternPreviewReader.rootQuantitySafe(pattern, target, 1));
        assertFalse(NativePatternPreviewReader.rootQuantitySafe(pattern, target, 134_217_729L));
        assertFalse(NativePatternPreviewReader.rootQuantitySafe(pattern, target, Integer.MAX_VALUE + 1L));
    }

    @Test
    void stage2NativeDisplayValuesRemainDistinctFromExactMaterialIdentity() {
        ItemStack emptyTag = new ItemStack(Items.IRON_INGOT);
        emptyTag.setTag(new CompoundTag());
        var item = NativePatternPreviewReader.display(new ItemCraftingPreviewElement(emptyTag, 3, true, 11));
        assertNotNull(item);
        assertFalse(item.fluid());
        assertEquals("minecraft:iron_ingot", item.resourceId().toString());
        assertEquals("{}", item.variant());
        assertEquals(3, item.available());
        assertTrue(item.missing());
        assertEquals(11, item.toCraft());
        assertNotNull(item.gapKey());
        var tagged = new ItemStack(Items.OAK_LOG);
        tagged.getOrCreateTag().putString("variant", "oak".repeat(40));
        var gap = NativePatternPreviewReader.display(new ItemCraftingPreviewElement(tagged, 1, true, 2));
        assertNotNull(gap);
        assertTrue(gap.variant().endsWith("…"));
        assertNotNull(gap.gapKey());
        assertTrue(gap.gapKey().matches(tagged));
        tagged.getOrCreateTag().putString("variant", "oak".repeat(2048));
        var oversized = NativePatternPreviewReader.display(new ItemCraftingPreviewElement(tagged, 1, true, 2));
        assertNotNull(oversized);
        assertNull(oversized.gapKey());
        assertTrue(oversized.missing());

        FluidStack water = new FluidStack(Fluids.WATER, 100);
        var fluid = NativePatternPreviewReader.display(new FluidCraftingPreviewElement(water, 50, false, 200));
        assertNotNull(fluid);
        assertTrue(fluid.fluid());
        assertEquals(50, fluid.available());
        assertFalse(fluid.missing());
        assertEquals(200, fluid.toCraft());
    }

    @Test
    void stage2StockAndSimulatedExtractionDoNotMergeEmptyAndAbsentTags() {
        Fixture fixture = new Fixture();
        ItemStack plain = new ItemStack(Items.IRON_INGOT);
        ItemStack empty = new ItemStack(Items.IRON_INGOT);
        empty.setTag(new CompoundTag());
        FluidStack water = new FluidStack(Fluids.WATER, 1);
        FluidStack taggedWater = new FluidStack(Fluids.WATER, 1);
        taggedWater.setTag(new CompoundTag());
        assertFalse(FluidStack.areFluidStackTagsEqual(water, taggedWater));
        assertNotEquals(FrozenKey.fluid(water), FrozenKey.fluid(taggedWater));
        fixture.items.add(plain, 3, false, false);
        fixture.items.add(empty, 5, false, false);
        fixture.network.getFluidStorageCache().add(water, 100, false, false);
        fixture.network.getFluidStorageCache().add(taggedWater, 200, false, false);
        var request = PatternRequest.open(player, fixture.session);
        var expected = Map.of(FrozenKey.item(plain), 3L, FrozenKey.item(empty), 5L,
                FrozenKey.fluid(water), 100L, FrozenKey.fluid(taggedWater), 200L);
        assertEquals(expected, request.readStock(expected.keySet()));

        // 普通 mock 网络只会返回聚合量，从未见证真实物料来源，不能作为阶段4的可提证明。
        clearInvocations(fixture.network);
        assertNull(request.simulateStock(expected));
        verify(fixture.network, never()).extractItem(any(ItemStack.class), anyInt(), any(Action.class));
        verify(fixture.network, never()).extractFluid(any(FluidStack.class), anyInt(), any(Action.class));
        clearInvocations(fixture.network);
        assertNull(request.simulateStock(Map.of(FrozenKey.item(plain), Integer.MAX_VALUE + 1L,
                FrozenKey.fluid(water), 1L)));
        verify(fixture.network, never()).extractItem(any(ItemStack.class), anyInt(), any(Action.class));
        verify(fixture.network, never()).extractFluid(any(FluidStack.class), anyInt(), any(Action.class));
    }

    @Test
    void actualPerSourceWitnessRejectsLaterSameHashWrongTagAndKeepsKnownPartialEvidence() {
        var network = mock(INetwork.class);
        var level = mock(ServerLevel.class);
        var first = new ItemStorageDisk(level, 1000, UUID.randomUUID());
        var second = new ItemStorageDisk(level, 1000, UUID.randomUUID());
        var aa = tagged("Aa", 10);
        var bb = tagged("BB", 7);
        assertEquals(PatternTarget.of(aa).hashCode(), PatternTarget.of(bb).hashCode());
        assertNotEquals(PatternTarget.of(aa), PatternTarget.of(bb));

        // detached scope 测真正来源回执算法；实际 hook 注册和物理仓盘由 Forge GameTest 证明。
        try (var proof = new NativePatternExtractionFence.Scope(network, Action.PERFORM)) {
            assertTrue(proof.expect(aa, 10));
            assertTrue(proof.beforeSource(first, aa, 10, IComparer.COMPARE_NBT, Action.PERFORM));
            assertTrue(proof.afterSource(first, aa, 10, aa.copyWithCount(3)));
            assertTrue(proof.beforeSource(second, aa, 7, IComparer.COMPARE_NBT, Action.PERFORM));
            assertFalse(proof.afterSource(second, aa, 7, bb));
            assertTrue(proof.uncertain());
            assertFalse(proof.complete());
            assertFalse(proof.beforeSource(first, aa, 7, IComparer.COMPARE_NBT, Action.PERFORM));
            assertTrue(proof.holdingMatches(Map.of(FrozenKey.item(aa), 3L)));
            assertFalse(proof.holdingMatches(Map.of(FrozenKey.item(aa), 10L)));
            var actual = proof.evidence().getCompound("returned");
            assertTrue(actual.getBoolean("tagPresent"));
            assertEquals(bb.getTag(), actual.getCompound("tag"));
            assertEquals(7, actual.getInt("quantity"));
            assertNull(NativePatternExtractionFence.current(network, aa), "脱离实际已授权栈的普通提取不能被捕获");
        }
    }

    @Test
    void unprovedCandidatesAreNeverCalledAndOnlyFullyWitnessedAmountCanSucceedAfterSkip() {
        var network = mock(INetwork.class);
        var disk = new ItemStorageDisk(mock(ServerLevel.class), 1000, UUID.randomUUID());
        IStorage<?> unknown = mock(IStorage.class);
        var resource = new ItemStack(Items.OAK_PLANKS, 6);
        try (var proof = new NativePatternExtractionFence.Scope(network, Action.SIMULATE)) {
            assertTrue(proof.expect(resource, 6));
            assertFalse(proof.acceptsSource(unknown, resource));
            assertTrue(proof.acceptsSource(disk, resource));
            assertTrue(proof.beforeSource(disk, resource, 6, IComparer.COMPARE_NBT, Action.SIMULATE));
            assertTrue(proof.afterSource(disk, resource, 6, resource.copyWithCount(6)));
            assertTrue(proof.simulated(resource, 6));
        }
        try (var proof = new NativePatternExtractionFence.Scope(network, Action.SIMULATE)) {
            assertTrue(proof.expect(resource, 6));
            assertFalse(proof.acceptsSource(unknown, resource));
            assertTrue(proof.beforeSource(disk, resource, 6, IComparer.COMPARE_NBT, Action.SIMULATE));
            assertTrue(proof.afterSource(disk, resource, 6, resource.copyWithCount(3)));
            assertFalse(proof.simulated(resource, 3), "存在未证候选时不能把已知短取误称全网真实缺料");
            assertFalse(proof.uncertain(), "尚未实际取料");
        }
        try (var proof = new NativePatternExtractionFence.Scope(network, Action.SIMULATE)) {
            assertTrue(proof.expect(resource, 6));
            assertTrue(proof.beforeSource(disk, resource, 6, IComparer.COMPARE_NBT, Action.SIMULATE));
            assertTrue(proof.afterSource(disk, resource, 6, resource.copyWithCount(3)));
            assertTrue(proof.simulated(resource, 3), "无未证候选时真实已知缺额仍可报告");
        }
        try (var proof = new NativePatternExtractionFence.Scope(network, Action.PERFORM)) {
            assertTrue(proof.expect(resource, 6));
            assertFalse(proof.acceptsSource(unknown, resource));
            assertTrue(proof.beforeSource(disk, resource, 6, IComparer.COMPARE_NBT, Action.PERFORM));
            assertTrue(proof.afterSource(disk, resource, 6, resource.copyWithCount(3)));
            assertTrue(proof.returned(resource, resource.copyWithCount(3)));
            assertFalse(proof.complete());
            assertTrue(proof.holdingMatches(Map.of(FrozenKey.item(resource), 3L)));
            assertFalse(proof.uncertain(), "真实短取仅退实际拥有的3，不能补抽未知源");
        }
        verifyNoInteractions(unknown);
    }

    @Test
    void duplicatePhysicalSourceUnknownBackendAndOverReturnCannotBecomeVerifiedStock() {
        var network = mock(INetwork.class);
        var level = mock(ServerLevel.class);
        var disk = new ItemStorageDisk(level, 1000, UUID.randomUUID());
        var plain = new ItemStack(Items.IRON_INGOT);
        try (var proof = new NativePatternExtractionFence.Scope(network, Action.SIMULATE)) {
            assertTrue(proof.expect(plain, 10));
            assertTrue(proof.beforeSource(disk, plain, 10, IComparer.COMPARE_NBT, Action.SIMULATE));
            assertTrue(proof.afterSource(disk, plain, 10, plain.copyWithCount(6)));
            assertFalse(proof.beforeSource(disk, plain, 4, IComparer.COMPARE_NBT, Action.SIMULATE));
            assertFalse(proof.simulated(plain, 10));
            assertFalse(proof.uncertain(), "拒绝重复读源无真实副作用");
        }
        IStorage<?> unknown = mock(IStorage.class);
        try (var proof = new NativePatternExtractionFence.Scope(network, Action.PERFORM)) {
            assertTrue(proof.expect(plain, 1));
            assertFalse(proof.beforeSource(unknown, plain, 1, IComparer.COMPARE_NBT, Action.PERFORM));
            assertFalse(proof.uncertain());
            assertTrue(proof.holdingMatches(Map.of()));
            verifyNoInteractions(unknown);
        }
        try (var proof = new NativePatternExtractionFence.Scope(network, Action.PERFORM)) {
            assertTrue(proof.expect(plain, 1));
            assertTrue(proof.beforeSource(disk, plain, 1, IComparer.COMPARE_NBT, Action.PERFORM));
            assertFalse(proof.afterSource(disk, plain, 1, plain.copyWithCount(Integer.MAX_VALUE)));
            assertTrue(proof.uncertain());
            assertFalse(proof.complete());
        }
    }

    @Test
    void fluidPerSourceWitnessAndOrdinaryQuantityPreserveExactRawTagAndKnownShortage() {
        var network = mock(INetwork.class);
        var level = mock(ServerLevel.class);
        var first = new FluidStorageDisk(level, 1000, UUID.randomUUID());
        var second = new FluidStorageDisk(level, 1000, UUID.randomUUID());
        var water = new FluidStack(Fluids.WATER, 10);
        var emptyTag = new FluidStack(Fluids.WATER, 4);
        emptyTag.setTag(new CompoundTag());
        try (var proof = new NativePatternExtractionFence.Scope(network, Action.SIMULATE)) {
            assertTrue(proof.expect(water, 10));
            assertTrue(proof.beforeSource(first, water, 10, IComparer.COMPARE_NBT, Action.SIMULATE));
            assertTrue(proof.afterSource(first, water, 10, new FluidStack(Fluids.WATER, 6)));
            assertTrue(proof.beforeSource(second, water, 4, IComparer.COMPARE_NBT, Action.SIMULATE));
            assertFalse(proof.afterSource(second, water, 4, emptyTag));
            assertFalse(proof.simulated(water, 10));
            assertFalse(proof.uncertain(), "模拟错身份不会假装真实消费");
        }
        try (var proof = new NativePatternExtractionFence.Scope(network, Action.PERFORM)) {
            assertTrue(proof.expect(water, 10));
            assertTrue(proof.beforeSource(first, water, 10, IComparer.COMPARE_NBT, Action.PERFORM));
            assertTrue(proof.afterSource(first, water, 10, new FluidStack(Fluids.WATER, 6)));
            assertFalse(proof.complete());
            assertTrue(proof.holdingMatches(Map.of(FrozenKey.fluid(water), 6L)));
            assertFalse(proof.uncertain(), "只允许退款真实见证的短取量");
        }
    }
    private static ItemStack tagged(String key, int amount) {
        var stack = new ItemStack(Items.IRON_INGOT, amount);
        stack.getOrCreateTag().putInt(key, 1);
        return stack;
    }

    private final class Fixture {
        final INetwork network = mock(INetwork.class);
        final ISecurityManager security = mock(ISecurityManager.class);
        final ICraftingPatternContainer container;
        final ItemStorageCache items = new ItemStorageCache(network);
        final CraftingManager manager = spy(new CraftingManager(network));
        final RefinedStorageSession session = new RefinedStorageSession(
                new NativeRefinedStorageDriver(network), REFERENCE, (p, ref, stack) -> {});

        Fixture() {
            var graph = mock(INetworkNodeGraph.class);
            var node = mock(INetworkNode.class, withSettings().extraInterfaces(ICraftingPatternContainer.class));
            container = (ICraftingPatternContainer) node;
            var entry = mock(INetworkNodeGraphEntry.class);
            when(entry.getNode()).thenReturn(node);
            when(node.isActive()).thenReturn(true);
            when(container.getPosition()).thenReturn(BlockPos.ZERO);
            when(graph.all()).thenReturn(List.of(entry));
            when(network.getNodeGraph()).thenReturn(graph);
            when(network.getLevel()).thenReturn(mock(Level.class));
            when(network.getItemStorageCache()).thenReturn(items);
            when(network.getFluidStorageCache()).thenReturn(new FluidStorageCache(network));
            when(network.getCraftingManager()).thenReturn(manager);
            when(network.getSecurityManager()).thenReturn(security);
            when(network.canRun()).thenReturn(true);
            when(security.hasPermission(Permission.AUTOCRAFTING, player)).thenReturn(true);
            outputs();
        }

        void outputs(ItemStack... outputs) {
            List<ICraftingPattern> patterns = Arrays.stream(outputs).map(stack -> {
                var pattern = mock(ICraftingPattern.class);
                when(pattern.getOutputs()).thenReturn(NonNullList.of(ItemStack.EMPTY, stack.copy()));
                when(pattern.getFluidOutputs()).thenReturn(NonNullList.create());
                when(pattern.isValid()).thenReturn(true);
                return pattern;
            }).toList();
            when(container.getPatterns()).thenReturn(patterns);
            manager.invalidate();
            clearInvocations(manager);
        }
    }
}
