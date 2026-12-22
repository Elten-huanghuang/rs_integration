package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import io.netty.buffer.Unpooled;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static com.huanghuang.rsintegration.api.IntegrationResourceKey.ResourceKind.*;
import static com.huanghuang.rsintegration.feature.doll.LovinProgress.*;
import static org.junit.jupiter.api.Assertions.*;

class LovinProgressTest extends BootstrapTest {
    private static final int EVERY = availableTitles(LovinFood.ALL, true, true, true);
    private static final Predicate<ResourceLocation> TAGGED = LovinFood.IDS::contains;

    private static IntegrationResourceKey key(int index) {
        return new IntegrationResourceKey(ITEM, LovinFood.IDS.get(index), null);
    }

    @Test
    void onlyPositiveProducedItemsQualifyAndPendingSurvivesRelog() {
        CompoundTag persisted = new CompoundTag();
        var p = new LovinProgress(persisted);
        var fluid = new IntegrationResourceKey(FLUID, LovinFood.IDS.get(5), null);
        assertFalse(LovinService.recordProducts(p, Map.of(key(2), 0L, key(3), -4L, fluid, 7L), TAGGED));
        assertFalse(LovinService.recordProducts(p, Map.of(key(2), 1L), id -> false));
        assertFalse(p.pending());
        assertTrue(LovinService.recordProducts(p, Map.of(key(0), 20L, key(11), 4L), TAGGED));
        assertTrue(p.pending());
        assertEquals(0, p.fed());
        var relog = new LovinProgress(persisted.copy());
        assertTrue(relog.pending());
        assertFalse(LovinService.recordProducts(relog, Map.of(key(0), 20L), TAGGED));
        relog.delivered();
        assertTrue(relog.gifted());
        assertTrue(LovinService.recordProducts(relog, Map.of(key(12), 1L), TAGGED));
        assertFalse(relog.pending());
        assertEquals(STAR_CRAFT, relog.titles());
        assertFalse(LovinService.recordProducts(relog, Map.of(key(12), 1L), TAGGED));
        assertEquals(0, relog.fed());
    }

    @Test
    void cosmicFirstOrderAwardsBothButFeedingDoesNotGrantCraftProgress() {
        var p = new LovinProgress(new CompoundTag());
        assertTrue(LovinService.recordProducts(p, Map.of(key(12), 1L), TAGGED));
        assertTrue(p.pending());
        assertEquals(STAR_CRAFT, p.titles());
        var friend = new LovinProgress(new CompoundTag());
        assertTrue(friend.feed(12, LovinFood.ALL));
        assertFalse(friend.feed(12, LovinFood.ALL));
        assertFalse(friend.feed(-1, LovinFood.ALL));
        assertFalse(friend.feed(32, LovinFood.ALL));
        assertFalse(friend.feed(7, LovinFood.ALL ^ 128));
        friend.reconcile(EVERY, 24, 100, 100);
        assertEquals(0, friend.titles());
        assertFalse(friend.gifted());
        assertFalse(friend.pending());
        assertEquals(0, p.fed());
    }

    @Test
    void allThirteenAreRequiredEvenWhenCurrentSetIsSmaller() {
        for (int missing = 0; missing < 13; missing++) {
            var saved = new CompoundTag();
            var p = new LovinProgress(saved);
            int available = LovinFood.ALL ^ (1 << missing);
            for (int i = 12; i >= 0; i--) assertEquals(i != missing, p.feed(i, available));
            p.reconcile(availableTitles(available, false, false, false), 24, 100, 100);
            assertFalse(p.awake());
            assertTrue((p.titles() & FAMILY) != 0);
            assertEquals(missing != 12, (p.titles() & COSMIC_TITLE) != 0);
            assertTrue(p.feed(missing, LovinFood.ALL));
            p.reconcile(EVERY, 24, 100, 100);
            assertTrue(p.awake());
            var clone = new LovinProgress(saved.copy());
            clone.reconcile(availableTitles(0, false, false, false), 24, 100, 100);
            assertTrue(clone.awake());
            assertEquals(LovinFood.ORDINARY | COSMIC_TITLE | FAMILY, clone.titles());
        }
    }

    @Test
    void graduationRequiresAllAvailableBranchesExceptTheCraftEasterEgg() {
        var p = new LovinProgress(new CompoundTag());
        for (int i = 0; i < 13; i++) p.feed(i, LovinFood.ALL);
        p.openBook();
        p.death(true);
        p.killBoss();
        for (int t = 1; t < HOUR; t++) assertFalse(p.tick());
        p.reconcile(EVERY, 1, 1, 1);
        assertEquals(0, p.titles() & (PATIENCE | ANCESTOR));
        assertTrue(p.tick());
        p.reconcile(EVERY, 1, 1, 1);
        assertEquals(EVERY ^ STAR_CRAFT, p.titles());
        assertFalse(p.pending());
        assertFalse(p.gifted());
        assertEquals(19, Integer.bitCount(EVERY & ~(STAR_CRAFT | ANCESTOR)));
        assertFalse(p.select(14));
        assertFalse(p.select(32));
        assertTrue(p.select(20));
        assertEquals(20, p.choice());
        assertTrue(p.select(LovinState.HIDDEN));
        assertEquals(LovinState.HIDDEN, p.choice());
        assertTrue(p.select(LovinState.AUTO));
        assertEquals(LovinState.AUTO, p.choice());
        p.reconcile(EVERY, 2000, 2000, 2000);
        assertEquals(EVERY ^ STAR_CRAFT, p.titles());
    }

    @Test
    void noCuriosNoFinalAndNoFreeCollectionWhenOnlyCosmicExists() {
        var p = new LovinProgress(new CompoundTag());
        p.feed(12, LovinFood.COSMIC);
        int available = availableTitles(LovinFood.COSMIC, false, false, false);
        p.reconcile(available, 1, 1, 1);
        assertEquals(STAR_CRAFT, available);
        assertEquals(0, p.titles());
        assertFalse(p.awake());
        assertFalse(p.takeReflection());
        p.reflect();
        assertTrue(p.takeReflection());
        assertFalse(p.takeReflection());
    }

    @Test
    void syncRoundTripPreservesOrderThresholdsAndHiddenChoice() {
        for (int pick : new int[]{LovinState.AUTO, LovinState.HIDDEN, 12}) {
            var original = new LovinState(true, true, LovinFood.ALL, LovinFood.ALL, FAMILY | COSMIC_TITLE,
                    EVERY, pick, HOUR * 200, 1, 2, 3, 4, 5.5, 0.5, List.of(ResourceLocation.fromNamespaceAndPath("minecraft", "fall")), true);
            assertEquals(pick == LovinState.AUTO ? 13 : pick, original.shown());
            assertTrue(original.awake());
            assertEquals(original, roundTrip(original));
        }
        assertEquals(LovinState.OFF, roundTrip(LovinState.OFF));
        assertEquals(LovinState.HIDDEN, LovinState.OFF.shown());
    }

    private static LovinState roundTrip(LovinState state) {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            state.encode(buffer);
            LovinState copy = LovinState.decode(buffer);
            assertEquals(0, buffer.readableBytes());
            return copy;
        } finally {
            buffer.release();
        }
    }
}
