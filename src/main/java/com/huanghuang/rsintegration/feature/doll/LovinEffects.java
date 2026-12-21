package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingExperienceDropEvent;
import net.minecraftforge.event.entity.living.LootingLevelEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.Map;
import java.util.WeakHashMap;

/** Server-side effects and challenge attribution. All equipment checks use the functional head slot. */
@Mod.EventBusSubscriber(modid = RsiCore.MOD_ID)
public final class LovinEffects {
    private static final Map<ServerPlayer, Integer> LAST_DEATH = new WeakHashMap<>();

    private LovinEffects() {}

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void attack(LivingAttackEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !LovinGate.active()) return;
        var type = event.getSource().typeHolder().unwrapKey();
        if (type.isPresent() && LovinConfig.immune(type.get().location()) && LovinService.wearing(player)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void looting(LootingLevelEvent event) {
        DamageSource source = event.getDamageSource();
        if (source == null || !(source.getEntity() instanceof ServerPlayer player)
                || event.getEntity() instanceof Player || !LovinGate.active() || !LovinService.wearing(player)) return;
        int bonus = LovinConfig.looting(LovinService.awake(player));
        if (bonus > 0) event.setLootingLevel((int) Math.min(Integer.MAX_VALUE, (long) event.getLootingLevel() + bonus));
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void experience(LivingExperienceDropEvent event) {
        int current = event.getDroppedExperience();
        if (current <= 0 || event.getEntity() instanceof Player
                || !(event.getAttackingPlayer() instanceof ServerPlayer player)
                || !LovinGate.active() || !LovinService.wearing(player) || !LovinService.awake(player)) return;
        event.setDroppedExperience(boostExperience(current, LovinConfig.experienceBonus()));
    }

    static int boostExperience(int current, double bonus) {
        if (current <= 0 || !(bonus > 0)) return current;
        return (int) Math.min(Integer.MAX_VALUE, current + Math.floor(current * bonus));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void death(LivingDeathEvent event) {
        if (!LovinGate.active() || event.getEntity().level().isClientSide) return;
        Entity killer = event.getSource().getEntity();
        if (event.getEntity() instanceof ServerPlayer player) {
            // At this point health is already zero but Curios has not dropped the equipment yet.
            if (!LovinService.wearing(player)) return;
            Integer previous = LAST_DEATH.put(player, player.tickCount);
            if (previous == null || previous != player.tickCount) {
                LovinService.death(player, LovinGate.boss() && isBoss(killer));
            }
        } else if (killer instanceof ServerPlayer player && LovinGate.boss()
                && isBoss(event.getEntity()) && LovinService.wearing(player)) {
            LovinService.killBoss(player);
        }
    }

    private static boolean isBoss(Entity entity) {
        return entity != null && LovinGate.BOSS.equals(ForgeRegistries.ENTITY_TYPES.getKey(entity.getType()));
    }
}
