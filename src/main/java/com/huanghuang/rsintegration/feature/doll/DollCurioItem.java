package com.huanghuang.rsintegration.feature.doll;

import com.google.common.collect.HashMultimap;
import com.google.common.collect.Multimap;
import com.huanghuang.rsintegration.core.RsiItems;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.items.IItemHandler;
import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.SlotContext;
import top.theillusivec4.curios.api.type.capability.ICurioItem;

import java.util.UUID;

/** 玩偶共用额外头饰槽和同款唯一佩戴规则，专属能力按物品判定。 */
public final class DollCurioItem implements ICurioItem {
    private static final String HEAD_SLOT = "head";

    static void register(IEventBus modBus) {
        modBus.addListener(DollCurioItem::onCommonSetup);
    }

    private static void onCommonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
            CuriosApi.registerCurio(RsiItems.HUANG_LOVE_DOLL.get(), new DollCurioItem());
            CuriosApi.registerCurio(RsiItems.KK_DOLL.get(), new DollCurioItem());
        });
    }

    public static boolean isWearingDoll(LivingEntity entity) {
        return !wornDoll(entity).isEmpty();
    }

    static ItemStack wornDoll(LivingEntity entity) {
        return CuriosApi.getCuriosInventory(entity).resolve()
                .map(inventory -> inventory.getCurios().get(HEAD_SLOT))
                .map(slot -> {
                    IItemHandler stacks = slot.getStacks();
                    for (int index = 0; index < stacks.getSlots(); index++) {
                        ItemStack stack = stacks.getStackInSlot(index);
                        if (stack.is(RsiItems.HUANG_LOVE_DOLL.get())) return stack;
                    }
                    return ItemStack.EMPTY;
                })
                .orElse(ItemStack.EMPTY);
    }

    private static boolean isFunctionalHead(SlotContext slot) {
        return HEAD_SLOT.equals(slot.identifier()) && !slot.cosmetic();
    }

    @Override
    public void onEquip(SlotContext slot, ItemStack previous, ItemStack stack) {
        equipmentChanged(slot);
    }

    @Override
    public void onUnequip(SlotContext slot, ItemStack next, ItemStack stack) {
        equipmentChanged(slot);
    }

    private static void equipmentChanged(SlotContext slot) {
        if (isFunctionalHead(slot) && slot.entity() instanceof ServerPlayer player) {
            // 换槽时可能先卸后装，等槽位稳定后在玩家刻末统一复核。
            DollFlight.markEquipmentChanged(player);
        }
    }

    @Override
    public void curioTick(SlotContext slot, ItemStack stack) {
        if (!isFunctionalHead(slot) || !stack.is(RsiItems.KK_DOLL.get())
                || !(slot.entity() instanceof ServerPlayer player) || !player.isAlive() || player.isSpectator()) return;
        // 首次佩戴立即生效，之后每秒续一次。摘下自然到期，不清除食物或其他饰品的饱和。
        MobEffectInstance current = player.getEffect(MobEffects.SATURATION);
        if (current == null || (current.getAmplifier() == 0 && current.endsWithin(4))) {
            player.addEffect(new MobEffectInstance(MobEffects.SATURATION, 24, 0, true, false, true));
        }
    }

    @Override
    public boolean canEquip(SlotContext slot, ItemStack stack) {
        // 功能栏与外观栏共用唯一性限制，改名或换槽也不能重复佩戴。
        return CuriosApi.getCuriosInventory(slot.entity()).resolve()
                .map(inventory -> inventory.getCurios().entrySet().stream()
                        .noneMatch(entry -> hasOtherDoll(slot, stack, entry.getKey(),
                                entry.getValue().getStacks(), false)
                                || hasOtherDoll(slot, stack, entry.getKey(),
                                entry.getValue().getCosmeticStacks(), true)))
                .orElse(true);
    }

    private static boolean hasOtherDoll(SlotContext target, ItemStack stack, String identifier,
                                       IItemHandler handler, boolean cosmetic) {
        for (int index = 0; index < handler.getSlots(); index++) {
            // 排除当前目标槽，允许已佩戴的玩偶重新校验或在原槽替换。
            if (identifier.equals(target.identifier()) && index == target.index()
                    && cosmetic == target.cosmetic()) {
                continue;
            }
            if (handler.getStackInSlot(index).is(stack.getItem())) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Multimap<Attribute, AttributeModifier> getAttributeModifiers(SlotContext slot, UUID uuid, ItemStack stack) {
        Multimap<Attribute, AttributeModifier> modifiers = HashMultimap.create();
        if (isFunctionalHead(slot)) {
            CuriosApi.addSlotModifier(modifiers, HEAD_SLOT, uuid, 1.0D, AttributeModifier.Operation.ADDITION);
        }
        return modifiers;
    }
}
