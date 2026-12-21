package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;

import java.util.UUID;

/** Replace only Lovin's transient contribution when equipment, progression or config changes. */
final class LovinLuck {
    private static final UUID LUCK_ID = UUID.fromString("c620ab85-8e65-43ec-875f-c0717c0bdd30");

    private LovinLuck() {}

    static void refresh(ServerPlayer player, boolean wearing, boolean awake) {
        AttributeInstance luck = player.getAttribute(Attributes.LUCK);
        if (luck != null) updateLuck(luck, wearing && LovinGate.active() ? LovinConfig.luck(awake) : 0);
    }

    static void updateLuck(AttributeInstance luck, double amount) {
        AttributeModifier old = luck.getModifier(LUCK_ID);
        if (old != null) {
            if (old.getAmount() == amount) return;
            luck.removeModifier(LUCK_ID);
        }
        if (amount > 0) {
            luck.addTransientModifier(new AttributeModifier(LUCK_ID, "Lovin doll luck", amount,
                    AttributeModifier.Operation.ADDITION));
        }
    }
}
