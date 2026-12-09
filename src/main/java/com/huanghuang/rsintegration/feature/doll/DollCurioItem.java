package com.huanghuang.rsintegration.feature.doll;

import com.google.common.collect.HashMultimap;
import com.google.common.collect.Multimap;
import com.huanghuang.rsintegration.ModItems;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.SlotContext;
import top.theillusivec4.curios.api.type.capability.ICurioItem;

import java.util.UUID;

/** Curios 已安装时，为晃晃玩偶提供头饰槽加成。 */
final class DollCurioItem implements ICurioItem {
    private static final String HEAD_SLOT = "head";

    static void register(IEventBus modBus) {
        modBus.addListener(DollCurioItem::onCommonSetup);
    }

    private static void onCommonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(() -> CuriosApi.registerCurio(ModItems.HUANG_LOVE_DOLL.get(), new DollCurioItem()));
    }

    @Override
    public boolean canEquip(SlotContext slot, ItemStack stack) {
        if (slot.cosmetic() || !(slot.entity() instanceof Player player) || !HEAD_SLOT.equals(slot.identifier())) {
            return true;
        }
        // 功能头饰槽只允许一只晃晃，避免用新增的头饰槽反复扩容。
        return CuriosApi.getCuriosInventory(player).resolve()
                .map(inventory -> inventory.findCurios(candidate -> candidate.is(stack.getItem())).stream()
                        .noneMatch(equipped -> HEAD_SLOT.equals(equipped.slotContext().identifier())
                                && equipped.slotContext().index() != slot.index()))
                .orElse(true);
    }

    @Override
    public Multimap<Attribute, AttributeModifier> getAttributeModifiers(SlotContext slot, UUID uuid, ItemStack stack) {
        Multimap<Attribute, AttributeModifier> modifiers = HashMultimap.create();
        if (HEAD_SLOT.equals(slot.identifier()) && !slot.cosmetic()) {
            CuriosApi.addSlotModifier(modifiers, HEAD_SLOT, uuid, 1.0D, AttributeModifier.Operation.ADDITION);
        }
        return modifiers;
    }
}
