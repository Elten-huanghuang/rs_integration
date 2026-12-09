package com.huanghuang.rsintegration.feature.advancement;

import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.api.execution.RecursiveCraftSucceededEvent;
import net.minecraft.advancements.Advancement;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.entity.player.AdvancementEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = RSIntegrationMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class RecursiveCraftAdvancement {
    private static final ResourceLocation SKIP_LIFE =
            ResourceLocation.fromNamespaceAndPath(RSIntegrationMod.MOD_ID, "skip_life");
    private static final String DOLL_REWARDED = RSIntegrationMod.MOD_ID + ":skip_life_doll_rewarded";

    private RecursiveCraftAdvancement() {}

    @SubscribeEvent
    public static void onCraftSucceeded(RecursiveCraftSucceededEvent event) {
        if (event.producedItems().isEmpty()) return;

        ServerPlayer player = event.player();
        Advancement advancement = player.server.getAdvancements().getAdvancement(SKIP_LIFE);
        if (advancement != null) {
            player.getAdvancements().award(advancement, "crafted_item");
        }
    }

    @SubscribeEvent
    public static void onAdvancementEarned(AdvancementEvent.AdvancementEarnEvent event) {
        if (SKIP_LIFE.equals(event.getAdvancement().getId()) && event.getEntity() instanceof ServerPlayer player) {
            giveDollOnce(player);
        }
    }

    @SubscribeEvent
    public static void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;

        // 兼顾更新前已经达成「跳过人生」的存档。
        Advancement advancement = player.server.getAdvancements().getAdvancement(SKIP_LIFE);
        if (advancement != null && player.getAdvancements().getOrStartProgress(advancement).isDone()) {
            giveDollOnce(player);
        }
    }

    private static void giveDollOnce(ServerPlayer player) {
        CompoundTag data = player.getPersistentData();
        CompoundTag persisted = data.getCompound(ServerPlayer.PERSISTED_NBT_TAG);
        if (persisted.getBoolean(DOLL_REWARDED)) return;

        player.getInventory().placeItemBackInInventory(new ItemStack(ModItems.HUANG_LOVE_DOLL.get()));
        persisted.putBoolean(DOLL_REWARDED, true);
        data.put(ServerPlayer.PERSISTED_NBT_TAG, persisted);
    }
}
