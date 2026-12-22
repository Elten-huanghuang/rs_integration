package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingExperienceDropEvent;
import net.minecraftforge.event.entity.living.LootingLevelEvent;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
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
    @SuppressWarnings("unchecked")
    void immunityUsesTheExactDamageKeyAndRequiresFunctionalWear() {
        var player = mock(ServerPlayer.class);
        var attack = mock(LivingAttackEvent.class);
        var source = mock(DamageSource.class);
        Holder<DamageType> holder = mock(Holder.class);
        when(attack.getEntity()).thenReturn(player);
        when(attack.getSource()).thenReturn(source);
        when(source.typeHolder()).thenReturn(holder);
        when(holder.unwrapKey()).thenReturn(Optional.of(DamageTypes.FALL));
        try (var gate = mockStatic(LovinGate.class);
             var service = mockStatic(LovinService.class);
             var config = mockStatic(LovinConfig.class)) {
            gate.when(LovinGate::active).thenReturn(true);
            config.when(() -> LovinConfig.immune(DamageTypes.FALL.location())).thenReturn(true);
            LovinEffects.attack(attack);
            service.when(() -> LovinService.wearing(player)).thenReturn(true);
            LovinEffects.attack(attack);
            when(holder.unwrapKey()).thenReturn(Optional.of(DamageTypes.STALAGMITE));
            LovinEffects.attack(attack);
            verify(attack).setCanceled(true);
        }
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
