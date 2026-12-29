package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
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
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.ForgeConfigSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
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