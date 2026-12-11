package com.huanghuang.rsintegration.crafting;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;

import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext.MainThreadPlanningRequiredException;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs.DriftProbe;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs.DriftResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecipeIndexDynamicIsolationTest extends BootstrapTest {
    @Test
    void keepsPublishedIndexDuringDriftChecksAndInvalidatesOnceOnConfirmedChange() {
        var scans = new AtomicInteger();
        var slices = new AtomicInteger();
        withReadyIndex(() -> {
            int scan = scans.incrementAndGet();
            int initialSlices = slices.get();
            return shouldYield -> {
                if (slices.incrementAndGet() == initialSlices + 1) return DriftResult.PENDING;
                return scan == 1 ? DriftResult.UNCHANGED : DriftResult.CHANGED;
            };
        }, (level, server, tick) -> {
            var original = RecipeIndex.get(level);
            long revision = CraftPlanningRevision.current();

            when(server.isSameThread()).thenReturn(false);
            assertThrows(MainThreadPlanningRequiredException.class, () -> RecipeIndex.tickWarmUp(level));
            assertEquals(0, scans.get());
            when(server.isSameThread()).thenReturn(true);

            advanceToSlice(level, tick, slices, 1);
            assertSame(original, RecipeIndex.get(level));
            tick.incrementAndGet();
            advanceToSlice(level, tick, slices, 2);
            assertSame(original, RecipeIndex.get(level));
            assertEquals(revision, CraftPlanningRevision.current());

            tick.set(99);
            RecipeIndex.tickWarmUp(level);
            assertEquals(1, scans.get());
            tick.set(100);
            advanceToSlice(level, tick, slices, 3);
            assertSame(original, RecipeIndex.get(level));

            tick.incrementAndGet();
            advanceToSlice(level, tick, slices, 4);
            assertFalse(RecipeIndex.isReady(level));
            assertEquals(revision + 1, CraftPlanningRevision.current());
            tick.incrementAndGet();
            RecipeIndex.tickWarmUp(level);
            assertEquals(revision + 1, CraftPlanningRevision.current());
            assertEquals(2, scans.get());
        });
    }

    @Test
    void revisionChangeDiscardsUnfinishedProbe() {
        var slices = new AtomicInteger();
        withReadyIndex(() -> shouldYield -> {
            assertEquals(1, slices.incrementAndGet(), "旧代际的检查不应继续推进");
            return DriftResult.PENDING;
        }, (level, server, tick) -> {
            advanceToSlice(level, tick, slices, 1);
            long revision = CraftPlanningRevision.bump();

            tick.incrementAndGet();
            RecipeIndex.tickWarmUp(level);
            assertEquals(1, slices.get());
            assertEquals(revision, CraftPlanningRevision.current());
        });
    }

    @Test
    void driftChecksAreSampledAndWorldTimeResetDoesNotSuppressThem() {
        assertTrue(RecipeIndex.driftCheckDue(0, Long.MIN_VALUE));
        assertFalse(RecipeIndex.driftCheckDue(99, 0));
        assertTrue(RecipeIndex.driftCheckDue(100, 0));
        assertTrue(RecipeIndex.driftCheckDue(0, 1000));
    }

    private static void advanceToSlice(ServerLevel level, AtomicLong tick, AtomicInteger slices, int target) {
        for (int attempt = 0; attempt < 20; attempt++) {
            RecipeIndex.tickWarmUp(level);
            if (slices.get() == target) return;
            tick.incrementAndGet();
        }
        assertEquals(target, slices.get());
    }

    private static void withReadyIndex(Supplier<DriftProbe> probe, ReadyIndexWork work) {
        var registry = new VirtualRecipeCatalogs();
        registry.register("dynamic-test", 0, capture -> shouldYield -> true, () -> {}, probe);
        var tick = new AtomicLong();
        var level = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var manager = mock(RecipeManager.class);
        when(level.getServer()).thenReturn(server);
        when(level.getGameTime()).thenAnswer(call -> tick.get());
        when(level.getRecipeManager()).thenReturn(manager);
        when(manager.getRecipes()).thenReturn(List.of());
        when(server.isSameThread()).thenReturn(true);
        var mods = mock(ModList.class);
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class);
             var modList = mockStatic(ModList.class);
             var catalogs = mockStatic(VirtualRecipeCatalogs.class)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
            modList.when(ModList::get).thenReturn(mods);
            catalogs.when(VirtualRecipeCatalogs::server).thenReturn(registry);
            RecipeIndex.invalidate();
            try {
                RecipeIndex.warmUpBlocking(level);
                assertTrue(RecipeIndex.isReady(level));
                work.run(level, server, tick);
            } finally {
                RecipeIndex.invalidate();
            }
        }
    }

    @FunctionalInterface
    private interface ReadyIndexWork {
        void run(ServerLevel level, MinecraftServer server, AtomicLong tick);
    }
}
