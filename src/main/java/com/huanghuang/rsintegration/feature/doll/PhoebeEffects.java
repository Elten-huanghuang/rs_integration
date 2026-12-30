package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.items.ItemHandlerHelper;
import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.event.CurioChangeEvent;

import java.util.UUID;
import java.util.function.Consumer;

/** 仅在装有 Curios 时加载。额外通用槽和玩偶自带的头饰槽分别管理。 */
final class PhoebeEffects {
    private static final UUID SPEED = UUID.fromString("45a3fe9a-70c1-4109-8117-314687608eef");
    private static final UUID LUCK = UUID.fromString("11d587d9-cfa4-40e1-83c8-a6497ea85929");
    private static final UUID SLOT = UUID.fromString("e755eaba-de10-4d0b-be59-3368173d2007");

    private PhoebeEffects() {}

    static void register(Consumer<ServerPlayer> markDirty) {
        MinecraftForge.EVENT_BUS.addListener((CurioChangeEvent event) -> changed(event, markDirty));
    }

    private static void changed(CurioChangeEvent event, Consumer<ServerPlayer> markDirty) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        if (PhoebeJourney.diary(event.getFrom())) {
            PhoebeJourney.merge(event.getFrom().getTagElement("LongTravail"), new PhoebeProgress(DollTitle.saved(player)));
        }
        if (PhoebeJourney.diary(event.getFrom()) || PhoebeJourney.diary(event.getTo()) || DollCurioItem.phoebe(event.getFrom())
                || DollCurioItem.phoebe(event.getTo())) markDirty.accept(player);
    }

    static void readDiaries(ServerPlayer player, PhoebeProgress progress) {
        CuriosApi.getCuriosInventory(player).ifPresent(inventory -> {
            for (var slot : inventory.findCurios(PhoebeJourney::diary)) {
                PhoebeJourney.merge(slot.stack().getTagElement("LongTravail"), progress);
            }
        });
    }

    static void apply(ServerPlayer player, PhoebeState state) {
        boolean active = state != null && state.wearing();
        update(player.getAttribute(Attributes.MOVEMENT_SPEED), SPEED, active ? state.speed() / 100 : 0,
                AttributeModifier.Operation.MULTIPLY_BASE);
        update(player.getAttribute(Attributes.LUCK), LUCK, active ? state.luck() : 0, AttributeModifier.Operation.ADDITION);
        int count = active ? state.slots() : 0;
        CuriosApi.getCuriosInventory(player).resolve().map(inv -> inv.getCurios().get("curio")).ifPresent(handler -> {
            var old = handler.getModifiers().get(SLOT);
            if (old != null && old.getAmount() == count) return;
            if (old == null && count == 0) return;
            // Curios 只自动返还功能槽物品。保留外观栈引用，按实际缩容结果仅归还被截去的部分。
            var cosmetics = handler.getCosmeticStacks();
            var before = new ItemStack[cosmetics.getSlots()];
            for (int i = 0; i < before.length; i++) before[i] = cosmetics.getStackInSlot(i);
            if (old != null) handler.removeModifier(SLOT);
            if (count > 0) handler.addTransientModifier(new AttributeModifier(SLOT, "Phoebe",
                    count, AttributeModifier.Operation.ADDITION));
            handler.update();
            for (int i = cosmetics.getSlots(); i < before.length; i++) {
                if (!before[i].isEmpty()) ItemHandlerHelper.giveItemToPlayer(player, before[i]);
            }
        });
    }

    private static void update(AttributeInstance attribute, UUID id, double amount, AttributeModifier.Operation op) {
        if (attribute == null) return;
        var previous = attribute.getModifier(id);
        if (previous != null) {
            if (previous.getAmount() == amount) return;
            attribute.removeModifier(id);
        }
        if (amount > 0) attribute.addTransientModifier(new AttributeModifier(id, "Phoebe", amount, op));
    }
}
