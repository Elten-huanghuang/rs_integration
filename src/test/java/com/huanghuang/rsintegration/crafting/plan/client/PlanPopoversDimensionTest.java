package com.huanghuang.rsintegration.crafting.plan.client;

import org.junit.jupiter.api.Test;
import net.minecraft.network.chat.contents.TranslatableContents;

import static org.junit.jupiter.api.Assertions.*;

class PlanPopoversDimensionTest {
    @Test
    void translatesVanillaDimensionIds() {
        var overworld = PlanPopovers.displayDimension("minecraft:overworld");
        assertInstanceOf(TranslatableContents.class, overworld.getContents());
        assertEquals("dimension.minecraft.overworld", ((TranslatableContents) overworld.getContents()).getKey());
        assertEquals("dimension.minecraft.the_nether",
                ((TranslatableContents) PlanPopovers.displayDimension("minecraft:the_nether").getContents()).getKey());
        assertTrue(PlanPopovers.displayDimension("").getString().isEmpty());
        assertEquals("minecraft:unknown-dimension", PlanPopovers.displayDimension("unknown-dimension").getString());
        assertEquals("nonsense:", PlanPopovers.displayDimension("nonsense:").getString());
    }
}
