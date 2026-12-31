package com.huanghuang.rsintegration.feature.resonance.magic;

import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.network.binding.AltarBinding;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.network.binding.MachineFavoritesSavedData;
import com.huanghuang.rsintegration.network.binding.RSBindingHook;
import com.huanghuang.rsintegration.util.ModIds;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.item.NetworkItem;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.Optional;

/** 共振魔法方块的右键绑定处理器，从 BindingEventHandler 解耦。 */
public final class ResonantMagicBindingHandler {
    private ResonantMagicBindingHandler() {}

    public static void register() {
        BindingEventHandler.registerSpecialInteractHandler(ResonantMagicBindingHandler::tryHandle);
    }

    private static boolean tryHandle(PlayerInteractEvent.RightClickBlock event, ServerPlayer player) {
        Block block = event.getLevel().getBlockState(event.getPos()).getBlock();
        if (!(block instanceof ResonantMagicBlockMarker)) return false;

        ItemStack held = player.getItemInHand(event.getHand());
        if (!(held.getItem() instanceof NetworkItem)) return true;

        event.setCancellationResult(InteractionResult.CONSUME);
        event.setCanceled(true);
        Optional<AltarBinding> selected = RSBindingHook.INSTANCE.createBinding(held);
        if (selected.isEmpty()) {
            player.displayClientMessage(Component.translatable(
                    "block.rs_integration.resonant_magic.connect_network"), true);
            return true;
        }
        BlockEntity raw = event.getLevel().getBlockEntity(event.getPos());
        if (!(raw instanceof ResonantNetworkBindable entity)) {
            player.displayClientMessage(Component.translatable(
                    "block.rs_integration.resonant_magic.unavailable"), true);
            return true;
        }
        INetwork network = RSIntegrationNetwork.resolveNetworkForBindingData(
                player.server, selected.get().data());
        if (network == null) {
            player.displayClientMessage(Component.translatable(
                    "block.rs_integration.resonant_magic.unreachable"), true);
            return true;
        }
        AltarBinding selectedBinding = selected.orElseThrow();
        BlockPos bindingPos = event.getPos().immutable();
        BindingEventHandler.runUnderBindingLock(player, () -> {
            if (entity.isBoundTo(selectedBinding.data())) {
                entity.clearBinding();
                removeResonantMachineBinding(player, event.getLevel(), held, bindingPos,
                        selectedBinding.type());
                player.displayClientMessage(Component.translatable(
                        "block.rs_integration.resonant_magic.unbound"), true);
            } else {
                entity.setBinding(selectedBinding.data());
                updateResonantMachineBinding(player, event.getLevel(), held,
                        bindingPos, selectedBinding);
                player.displayClientMessage(Component.translatable(
                        "block.rs_integration.resonant_magic.bound"), true);
            }
        });
        return true;
    }

    private static void updateResonantMachineBinding(ServerPlayer player, Level level,
                                                     ItemStack held, BlockPos pos,
                                                     AltarBinding binding) {
        removeResonantMachineBinding(player, level, held, pos, binding.type());
        if (!isBotaniaManaPoolBinding(pos, level)) return;

        Block block = level.getBlockState(pos).getBlock();
        ResourceLocation blockId = ForgeRegistries.BLOCKS.getKey(block);
        if (blockId == null) return;
        String blockKey = "mana_pool||" + block.getDescriptionId();
        ItemStack displayStack = new ItemStack(block.asItem());
        AltarBindingRegistry.bind(player.getUUID(), level.dimension(), pos, binding);
        BindingStorage.addBinding(player.server, held, level.dimension().location(), pos,
                blockKey, blockId.toString(), displayStack, player.getUUID());
        AltarBindingRegistry.invalidateScanCache();
        RSIntegrationNetwork.invalidateNetworkResolution(player.getUUID());
    }

    private static void removeResonantMachineBinding(ServerPlayer player, Level level,
                                                     ItemStack held, BlockPos pos,
                                                     ResourceLocation bindingType) {
        if (!isBotaniaManaPoolBinding(pos, level)
                || !BindingStorage.hasBinding(player.server, held, level.dimension().location(), pos)) {
            return;
        }
        BindingStorage.removeBinding(player.server, held, level.dimension().location(), pos);
        AltarBindingRegistry.unbind(player.getUUID(), level.dimension(), pos, bindingType);
        MachineFavoritesSavedData.get(player.server).removeAt(
                player.getUUID(), level.dimension().location(), pos);
        AltarBindingRegistry.invalidateScanCache();
        RSIntegrationNetwork.invalidateNetworkResolution(player.getUUID());
    }

    private static boolean isBotaniaManaPoolBinding(BlockPos pos, Level level) {
        if (!ModList.get().isLoaded(ModIds.BOTANIA)) return false;
        return level.getBlockEntity(pos) instanceof ResonantMagicStorage entity
                && entity.resourceKind() == MagicResourceKind.MANA;
    }
}
