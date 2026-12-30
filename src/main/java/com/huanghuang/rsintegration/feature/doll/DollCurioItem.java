package com.huanghuang.rsintegration.feature.doll;

import com.google.common.collect.HashMultimap;
import com.google.common.collect.Multimap;
import com.huanghuang.rsintegration.core.RsiItems;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.items.IItemHandler;
import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.SlotContext;
import top.theillusivec4.curios.api.type.capability.ICurioItem;
import top.theillusivec4.curios.api.type.inventory.ICurioStacksHandler;
import top.theillusivec4.curios.common.inventory.CurioSlot;

import java.util.List;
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
            CuriosApi.registerCurio(RsiItems.LOVIN_DOLL.get(), new DollCurioItem());
            CuriosApi.registerCurio(RsiItems.GOOSE_DOLL.get(), new DollCurioItem());
            CuriosApi.registerCurio(RsiItems.PHOEBE_DOLL.get(), new DollCurioItem());
        });
    }

    public static boolean isWearingDoll(LivingEntity entity) {
        return !wornDoll(entity).isEmpty();
    }

    // 这些玩偶的 Alt 段已经使用本服的实际状态说明栏位和佩戴效果，隐藏 Curios 默认灰色槽位行以保持版面整洁（不影响佩戴）。
    @Override
    public List<Component> getSlotsTooltip(List<Component> tooltip, ItemStack stack) {
        return phoebe(stack) || stack.is(RsiItems.LOVIN_DOLL.get()) || (RsiItems.GOOSE_DOLL.isPresent() && stack.is(RsiItems.GOOSE_DOLL.get()))
                ? List.of() : ICurioItem.super.getSlotsTooltip(tooltip, stack);
    }

    @Override
    public List<Component> getAttributesTooltip(List<Component> tooltip, ItemStack stack) {
        return phoebe(stack) || stack.is(RsiItems.LOVIN_DOLL.get()) || (RsiItems.GOOSE_DOLL.isPresent() && stack.is(RsiItems.GOOSE_DOLL.get()))
                ? List.of() : ICurioItem.super.getAttributesTooltip(tooltip, stack);
    }

    static ItemStack wornDoll(LivingEntity entity) {
        return functionalHead(entity, RsiItems.HUANG_LOVE_DOLL.get());
    }

    public static boolean phoebe(ItemStack stack) {
        return RsiItems.PHOEBE_DOLL.isPresent() && stack.is(RsiItems.PHOEBE_DOLL.get());
    }

    static boolean wearingPhoebe(LivingEntity player) {
        return !functionalHead(player, RsiItems.PHOEBE_DOLL.get()).isEmpty();
    }

    public static boolean wearingGoose(LivingEntity entity) {
        return RsiItems.GOOSE_DOLL.isPresent()
                && !functionalHead(entity, RsiItems.GOOSE_DOLL.get()).isEmpty();
    }

    static boolean isGooseSlot(Slot slot) {
        return slot instanceof CurioSlot curio && HEAD_SLOT.equals(curio.getIdentifier())
                && !curio.isCosmetic() && slot.getItem().is(RsiItems.GOOSE_DOLL.get());
    }

    public static boolean wearingLovin(LivingEntity entity) {
        return !functionalHead(entity, RsiItems.LOVIN_DOLL.get()).isEmpty();
    }

    private static ItemStack functionalHead(LivingEntity entity, Item item) {
        return CuriosApi.getCuriosInventory(entity).resolve()
                .map(inventory -> inventory.getCurios().get(HEAD_SLOT))
                .map(slot -> {
                    IItemHandler stacks = slot.getStacks();
                    for (int index = 0; index < stacks.getSlots(); index++) {
                        ItemStack stack = stacks.getStackInSlot(index);
                        if (stack.is(item)) return stack;
                    }
                    return ItemStack.EMPTY;
                })
                .orElse(ItemStack.EMPTY);
    }

    public static ItemStack visibleHead(ICurioStacksHandler head, int index) {
        ItemStack cosmetic = head.getCosmeticStacks().getStackInSlot(index);
        if (!cosmetic.isEmpty()) return cosmetic;
        var renders = head.getRenders();
        return index < renders.size() && renders.get(index)
                ? head.getStacks().getStackInSlot(index) : ItemStack.EMPTY;
    }

    public static boolean lovinFirst(LivingEntity entity) {
        var head = CuriosApi.getCuriosInventory(entity).resolve()
                .map(inventory -> inventory.getCurios().get(HEAD_SLOT)).orElse(null);
        if (head == null) return false;
        for (int i = 0; i < head.getStacks().getSlots(); i++) {
            ItemStack visible = visibleHead(head, i);
            if (visible.is(RsiItems.LOVIN_DOLL.get())) return true;
            if (phoebe(visible) || visible.is(RsiItems.HUANG_LOVE_DOLL.get())
                    || RsiItems.GOOSE_DOLL.isPresent() && visible.is(RsiItems.GOOSE_DOLL.get())) return false;
        }
        return false;
    }

    /** 重载不会触发换装，用 Curios 原槽 UUID 核对已穿戴的 Lovin。 */
    public static void refreshLovinSlot(ServerPlayer player) {
        var head = CuriosApi.getCuriosInventory(player).resolve()
                .map(inventory -> inventory.getCurios().get(HEAD_SLOT)).orElse(null);
        if (head == null) return;
        for (int i = 0; i < head.getStacks().getSlots(); i++) {
            if (!head.getStacks().getStackInSlot(i).is(RsiItems.LOVIN_DOLL.get())) continue;
            UUID uuid = CuriosApi.getSlotUuid(new SlotContext(HEAD_SLOT, player, i, false, true));
            if (!LovinGate.active()) {
                head.removeModifier(uuid);
            } else if (!head.getModifiers().containsKey(uuid)) {
                head.addTransientModifier(new AttributeModifier(uuid, HEAD_SLOT, 1D, AttributeModifier.Operation.ADDITION));
            }
            return;
        }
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
        if (phoebe(stack) && !PhoebeJourney.loaded()) return false;
        if (stack.is(RsiItems.LOVIN_DOLL.get()) && !LovinGate.active(slot.entity())) return false;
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
        if (isFunctionalHead(slot) && (!phoebe(stack) || PhoebeJourney.loaded()) && (!stack.is(RsiItems.LOVIN_DOLL.get())
                || (slot.entity() != null && LovinGate.active(slot.entity())))) {
            CuriosApi.addSlotModifier(modifiers, HEAD_SLOT, uuid, 1.0D, AttributeModifier.Operation.ADDITION);
        }
        return modifiers;
    }
}
