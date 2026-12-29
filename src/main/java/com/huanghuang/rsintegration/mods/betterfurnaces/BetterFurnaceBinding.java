package com.huanghuang.rsintegration.mods.betterfurnaces;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.MachineBindingSavedData;
import com.huanghuang.rsintegration.network.binding.MachineBindingSyncBridge;
import com.huanghuang.rsintegration.network.binding.MachineFavoritesSavedData;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.entity.BlockEntity;

public final class BetterFurnaceBinding {
    private BetterFurnaceBinding() {}

    // 发电机仍可远程打开，不能再作为烹饪配方的候选机器。
    public static String prefix(int mode) {
        return switch (mode) {
            case 0 -> "vanilla_furnace";
            case 1 -> "vanilla_blast_furnace";
            case 2 -> "vanilla_smoker";
            default -> "custom_gui";
        };
    }

    static boolean supports(int mode, RecipeType<?> type) {
        return switch (mode) {
            case 0 -> type == RecipeType.SMELTING;
            case 1 -> type == RecipeType.BLASTING;
            case 2 -> type == RecipeType.SMOKING;
            default -> false;
        };
    }

    public static void refresh(BlockEntity furnace, int mode) {
        if (!(furnace.getLevel() instanceof ServerLevel level) || !level.getServer().isSameThread()
                || !RSIntegrationConfig.ENABLE_VANILLA_MACHINES.get()) return;
        var data = MachineBindingSavedData.get(level.getServer());
        var block = furnace.getBlockState().getBlock();
        var blockKey = ForgeRegistries.BLOCKS.getKey(block);
        if (blockKey == null) return;
        if (data.updateMachinePrefix(level.dimension().location(), furnace.getBlockPos(),
                block.getDescriptionId(), blockKey.toString(), prefix(mode),
                MachineFavoritesSavedData.get(level.getServer()))) {
            AltarBindingRegistry.invalidateScanCache();
            level.getServer().getPlayerList().getPlayers().forEach(MachineBindingSyncBridge::send);
        }
    }
}
