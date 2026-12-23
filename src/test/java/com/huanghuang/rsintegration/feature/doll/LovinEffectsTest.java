package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.CuriosAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingExperienceDropEvent;
import net.minecraftforge.event.entity.living.LootingLevelEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LovinEffectsTest extends BootstrapTest {
    @Test
    void transientLuckReplacesOnlyItsOwnContribution() {
        var attribute = new AttributeInstance(Attributes.LUCK, ignored -> {});
        var other = new AttributeModifier(UUID.randomUUID(), "other", 2, AttributeModifier.Operation.ADDITION);
        attribute.addTransientModifier(other);
        LovinLuck.updateLuck(attribute, 3);
        LovinLuck.updateLuck(attribute, 3);
        assertEquals(5, attribute.getValue());
        LovinLuck.updateLuck(attribute, 5);
        assertEquals(7, attribute.getValue());
        assertFalse(attribute.save().contains("Modifiers"));
        LovinLuck.updateLuck(attribute, 0);
        assertEquals(2, attribute.getValue());
        assertEquals(other, attribute.getModifier(other.getId()));
    }

    @Test
    void experienceRoundsDownAndSaturates() {
        assertEquals(0, LovinEffects.boostExperience(0, .5));
        assertEquals(7, LovinEffects.boostExperience(5, .5));
        assertEquals(15, LovinEffects.boostExperience(10, .5));
        assertEquals(10, LovinEffects.boostExperience(10, 0));
        assertEquals(Integer.MAX_VALUE, LovinEffects.boostExperience(Integer.MAX_VALUE, .5));
    }

    @Test
    void dropsUseCurrentValuesAndRequireAnAttributedMobKill() {
        var player = mock(ServerPlayer.class);
        var mob = mock(LivingEntity.class);
        var source = mock(DamageSource.class);
        when(source.getEntity()).thenReturn(player);
        try (var gate = mockStatic(LovinGate.class);
             var service = mockStatic(LovinService.class);
             var config = mockStatic(LovinConfig.class)) {
            gate.when(LovinGate::active).thenReturn(true);
            service.when(() -> LovinService.wearing(player)).thenReturn(true);
            config.when(() -> LovinConfig.looting(false)).thenReturn(2);
            config.when(() -> LovinConfig.looting(true)).thenReturn(3);
            config.when(LovinConfig::experienceBonus).thenReturn(.5);
            var normal = new LootingLevelEvent(mob, source, 3);
            LovinEffects.looting(normal);
            assertEquals(5, normal.getLootingLevel());
            var xp = new LivingExperienceDropEvent(mob, player, 10);
            xp.setDroppedExperience(5);
            LovinEffects.experience(xp);
            assertEquals(5, xp.getDroppedExperience());
            service.when(() -> LovinService.awake(player)).thenReturn(true);
            var awake = new LootingLevelEvent(mob, source, 3);
            LovinEffects.looting(awake);
            assertEquals(6, awake.getLootingLevel());
            LovinEffects.experience(xp);
            assertEquals(7, xp.getDroppedExperience());
            var unattributed = new LootingLevelEvent(mob, null, 3);
            LovinEffects.looting(unattributed);
            assertEquals(3, unattributed.getLootingLevel());
            var pvp = new LivingExperienceDropEvent(player, player, 10);
            LovinEffects.experience(pvp);
            assertEquals(10, pvp.getDroppedExperience());
        }
    }

    @Test
    void feedingUnlocksAirJumpsAndOnlyLandingRestoresSpentJumps() {
        var player = mock(ServerPlayer.class);
        when(player.getPersistentData()).thenReturn(new CompoundTag());
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        when(player.isAlive()).thenReturn(true);
        when(player.getAbilities()).thenReturn(new Abilities());
        when(player.getDeltaMovement()).thenReturn(new Vec3(.2, -.8, -.1));
        try (var gate = mockStatic(LovinGate.class);
             var access = mockStatic(CuriosAccess.class);
             var doll = mockStatic(DollCurioItem.class);
             var awards = mockStatic(LovinAdvancements.class);
             var network = mockStatic(PacketRegistrar.class)) {
            gate.when(LovinGate::active).thenReturn(true);
            gate.when(LovinGate::availableFoods).thenReturn(LovinFood.ALL);
            access.when(CuriosAccess::isPresent).thenReturn(true);
            doll.when(() -> DollCurioItem.wearingLovin(player)).thenReturn(true);
            LovinService.login(new PlayerEvent.PlayerLoggedInEvent(player));
            LovinService.airJump(player);
            assertTrue(LovinService.feed(player, 12));
            assertFalse(LovinService.feed(player, 12));
            player.tickCount++;
            LovinService.airJump(player);
            player.tickCount++;
            LovinService.airJump(player);
            verify(player).setDeltaMovement(.2, .42, -.1);
            assertTrue(LovinService.feed(player, 1));
            player.tickCount++;
            LovinService.airJump(player);
            doll.when(() -> DollCurioItem.wearingLovin(player)).thenReturn(false);
            LovinService.tick(player, true);
            doll.when(() -> DollCurioItem.wearingLovin(player)).thenReturn(true);
            LovinService.tick(player, true);
            player.tickCount++;
            LovinService.airJump(player);
            verify(player, times(2)).setDeltaMovement(.2, .42, -.1);
            when(player.onGround()).thenReturn(true);
            LovinService.tick(player, false);
            player.tickCount++;
            LovinService.airJump(player);
            when(player.onGround()).thenReturn(false);
            doll.when(() -> DollCurioItem.wearingLovin(player)).thenReturn(false);
            player.tickCount++;
            LovinService.airJump(player);
            verify(player, times(2)).setDeltaMovement(.2, .42, -.1);
            doll.when(() -> DollCurioItem.wearingLovin(player)).thenReturn(true);
            player.tickCount++;
            LovinService.airJump(player);
            LovinService.airJump(player);
            network.verify(() -> PacketRegistrar.sendToPlayer(player, new LovinJump.Granted(.42)), times(3));
        } finally {
            LovinService.logout(new PlayerEvent.PlayerLoggedOutEvent(player));
        }
    }

    @Test
    void flyingRidingAndSwimmingDoNotTriggerAirJumps() {
        var player = mock(ServerPlayer.class);
        var abilities = new Abilities();
        when(player.isAlive()).thenReturn(true);
        when(player.getAbilities()).thenReturn(abilities);
        assertTrue(LovinJump.canJump(player));
        abilities.flying = true;
        assertFalse(LovinJump.canJump(player));
        abilities.flying = false;
        when(player.isFallFlying()).thenReturn(true);
        assertFalse(LovinJump.canJump(player));
        when(player.isFallFlying()).thenReturn(false);
        when(player.isPassenger()).thenReturn(true);
        assertFalse(LovinJump.canJump(player));
        when(player.isPassenger()).thenReturn(false);
        when(player.isSwimming()).thenReturn(true);
        assertFalse(LovinJump.canJump(player));
    }

    @Test
    void duplicateDeathForTheSamePlayerTickCountsOnce() {
        var player = mock(ServerPlayer.class);
        var level = mock(ServerLevel.class);
        when(player.level()).thenReturn(level);
        var death = new LivingDeathEvent(player, mock(DamageSource.class));
        try (var gate = mockStatic(LovinGate.class); var service = mockStatic(LovinService.class)) {
            gate.when(LovinGate::active).thenReturn(true);
            service.when(() -> LovinService.wearing(player)).thenReturn(true);
            LovinEffects.death(death);
            LovinEffects.death(death);
            service.verify(() -> LovinService.death(player, false));
        }
    }
}
