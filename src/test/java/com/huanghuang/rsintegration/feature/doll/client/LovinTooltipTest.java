package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.feature.doll.LovinRegistry;
import com.huanghuang.rsintegration.feature.doll.LovinState;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.Input;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.entity.player.Abilities;
import net.minecraftforge.client.event.MovementInputUpdateEvent;
import net.minecraftforge.event.TickEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LovinTooltipTest extends BootstrapTest {
    private static final String KEY = "item.rs_integration.lovin_doll.";
    private static final String ALT = "item.rs_integration.huang_love_doll.ability.expand";
    private static final String SHIFT = "item.rs_integration.huang_love_doll.lore.expand";
    private static final String HEAD = "doll.rs_integration.title.hint";

    private static LovinState state(boolean awake) {
        return new LovinState(true, awake, awake ? 0x1FFF : 0x1FF, 0x1FFF, 1, 1, -2, 0,
                24, 100, 100, awake ? 3 : 2, awake ? 5 : 3, awake ? 0.5 : 0,
                1, 13, true);
    }

    private static String key(Component line) {
        return ((TranslatableContents) line.getContents()).getKey();
    }

    @Test
    void onlyFreshAirbornePressesWithoutFlightSendRequests() {
        var client = mock(Minecraft.class);
        var player = mock(LocalPlayer.class);
        client.player = player;
        var abilities = new Abilities();
        when(player.getAbilities()).thenReturn(abilities);
        when(player.isAlive()).thenReturn(true);
        var input = new Input();
        var movement = new MovementInputUpdateEvent(player, input);
        var end = new TickEvent.PlayerTickEvent(TickEvent.Phase.END, player);
        try (var minecraft = mockStatic(Minecraft.class); var network = mockStatic(PacketRegistrar.class)) {
            minecraft.when(Minecraft::getInstance).thenReturn(client);
            LovinClient.accept(state(true));
            when(player.onGround()).thenReturn(true);
            input.jumping = true;
            LovinClient.input(movement);
            LovinClient.afterMovement(end);
            when(player.onGround()).thenReturn(false);
            LovinClient.input(movement);
            LovinClient.afterMovement(end);
            network.verifyNoInteractions();
            input.jumping = false;
            LovinClient.input(movement);
            input.jumping = true;
            LovinClient.input(movement);
            LovinClient.afterMovement(end);
            LovinClient.input(movement);
            LovinClient.afterMovement(end);
            input.jumping = false;
            LovinClient.input(movement);
            input.jumping = true;
            LovinClient.input(movement);
            abilities.flying = true;
            LovinClient.afterMovement(end);
            network.verify(() -> PacketRegistrar.sendToServer(new LovinRegistry.AirJump()));
            input.jumping = false;
            LovinClient.input(movement);
        } finally {
            LovinClient.accept(LovinState.OFF);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3})
    void keepsOneNameAndOnlyOffersTheOtherKey(int mask) {
        boolean shift = (mask & 1) != 0;
        boolean alt = (mask & 2) != 0;
        List<Component> lines = new ArrayList<>();
        lines.add(Component.literal("Custom name"));
        LovinTooltip.append(lines, state(false), true, shift, alt, true);
        assertEquals("Custom name", lines.get(0).getString());
        var keys = lines.stream().skip(1).map(LovinTooltipTest::key).toList();
        assertEquals(!shift, keys.contains(SHIFT));
        assertEquals(!alt, keys.contains(ALT));
        assertEquals(alt, keys.contains(KEY + "ability.equip"));
        assertEquals(alt, keys.contains(KEY + "ability.collect"));
        assertEquals(shift, keys.contains(KEY + "lore.title"));
        assertEquals(HEAD, keys.get(keys.size() - 1));
        if (shift) {
            int story = keys.indexOf(KEY + "lore.title");
            if (alt) assertTrue(keys.indexOf(KEY + "ability.awakening") < story);
            for (int i = 1; i <= 7; i++) assertEquals(KEY + "lore." + i, keys.get(story + i));
        }
    }

    @Test
    void missingCuriosKeepsTheStoryAndPersonalCountOnly() {
        var lines = new ArrayList<Component>();
        LovinTooltip.append(lines, LovinState.OFF, true, true, true, true);
        assertTrue(lines.isEmpty());
        LovinTooltip.append(lines, state(false), false, false, false, true);
        assertEquals(List.of(SHIFT, KEY + "collection.expand"), lines.stream().map(LovinTooltipTest::key).toList());
        lines.clear();
        LovinTooltip.append(lines, state(false), false, true, true, true);
        assertEquals(9, lines.size());
        assertEquals(KEY + "collection.count", key(lines.get(0)));
        assertEquals(9, ((TranslatableContents) lines.get(0).getContents()).getArgs()[0]);
        assertEquals(KEY + "lore.title", key(lines.get(1)));
        lines.clear();
        LovinTooltip.append(lines, state(true), true, false, true, false);
        assertEquals(List.of(SHIFT, HEAD), lines.stream().map(LovinTooltipTest::key).toList());
    }

    @Test
    void tooltipShowsUnlockedAirJumpsAndHidesDisabledBonuses() {
        var lines = new ArrayList<Component>();
        LovinTooltip.append(lines, state(true), true, false, true, true);
        var active = lines.stream().map(LovinTooltipTest::key).toList();
        assertEquals(2, active.stream().filter((KEY + "ability.stats")::equals).count());
        int jump = active.indexOf(KEY + "ability.air_jump");
        assertEquals(13, ((TranslatableContents) lines.get(jump).getContents()).getArgs()[0]);
        assertTrue(active.contains(KEY + "ability.jump_hint"));
        assertFalse(active.contains(KEY + "ability.equip"));
        assertFalse(active.contains(KEY + "ability.collect"));

        lines.clear();
        var disabled = new LovinState(true, true, 0x1FFF, 0x1FFF, 1, 1, -2, 0, 24, 100, 100,
                0, 0, 0, 0, 13, false);
        LovinTooltip.append(lines, disabled, true, false, true, true);
        var keys = lines.stream().map(LovinTooltipTest::key).toList();
        assertTrue(keys.contains(KEY + "ability.awakening"));
        assertFalse(keys.contains(KEY + "ability.stats"));
        assertFalse(keys.contains(KEY + "ability.loot"));
        assertFalse(keys.contains(KEY + "ability.air_jump"));
        assertFalse(keys.contains(KEY + "ability.jump_hint"));
    }
}
