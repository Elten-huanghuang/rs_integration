package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import static net.minecraft.world.InteractionHand.MAIN_HAND;
import static net.minecraft.world.InteractionHand.OFF_HAND;
import static org.junit.jupiter.api.Assertions.*;

class LovinDollBlockTest extends BootstrapTest {
    @Test void foodUsesOneHandAndEmptyMainDefersToOffhandFood() {
        assertTrue(LovinDollBlock.accepts(MAIN_HAND, false, 0, 12));
        assertFalse(LovinDollBlock.accepts(OFF_HAND, false, 12, 0));
        assertFalse(LovinDollBlock.accepts(MAIN_HAND, true, -1, 12));
        assertTrue(LovinDollBlock.accepts(OFF_HAND, false, 12, -1));
        assertTrue(LovinDollBlock.accepts(MAIN_HAND, true, -1, -1));
        assertFalse(LovinDollBlock.accepts(OFF_HAND, true, -1, -1));
        assertFalse(LovinDollBlock.accepts(MAIN_HAND, false, -1, -1));
    }

    @Test void onlyFirstSurvivalFeedingConsumesOne() {
        ItemStack held = new ItemStack(Items.APPLE, 3);
        LovinDollBlock.consume(held, true, false);
        assertEquals(2, held.getCount());
        LovinDollBlock.consume(held, false, false);
        LovinDollBlock.consume(held, true, true);
        assertEquals(2, held.getCount());
    }

    @Test void feedbackThrottlesDoNotBlockNewFoodOrAnotherPlayer() {
        var first = new LovinDollBlock.Session();
        var second = new LovinDollBlock.Session();
        assertTrue(first.begin(30));
        assertFalse(first.begin(30));
        assertTrue(second.begin(30));
        assertTrue(first.speak(30, 80));
        assertTrue(first.react(30, true));
        assertTrue(first.begin(31));
        assertFalse(first.react(31, false));
        assertTrue(first.react(31, true));
        assertTrue(first.inspect(31));
        assertFalse(first.inspect(32));
        assertFalse(first.speak(109, 80));
        assertTrue(first.speak(110, 80));
        assertTrue(second.speak(30, 80));
    }

    @Test void storyLoopsIndependentlyForEachPlayer() {
        var first = new LovinDollBlock.Session();
        for (int i = 0; i < 15; i++) assertEquals(i % 6, first.nextLine());
        assertEquals(0, new LovinDollBlock.Session().nextLine());
    }
}
