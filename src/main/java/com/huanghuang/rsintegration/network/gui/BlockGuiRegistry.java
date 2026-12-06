package com.huanghuang.rsintegration.network.gui;

import net.minecraft.network.chat.Component;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import com.huanghuang.rsintegration.api.machine.gui.MachineGuiOpener;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraftforge.network.NetworkHooks;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry mapping BlockEntityType to GUI opener strategies.
 * Each supported mod registers its opener during mod init.
 */
public final class BlockGuiRegistry {
    private static final Map<BlockEntityType<?>, MachineGuiOpener> OPENERS = new ConcurrentHashMap<>();

    private BlockGuiRegistry() {}

    /** Register a GUI opener for a specific BlockEntityType. */
    public static boolean register(BlockEntityType<?> type, MachineGuiOpener opener) {
        boolean registered = OPENERS.putIfAbsent(
                Objects.requireNonNull(type),
                Objects.requireNonNull(opener)) == null;
        RSIntegrationMod.LOGGER.debug("[RSI-MachineGUI] Registered opener for {}", type);
        return registered;
    }

    /** Check if a BlockEntityType has a registered GUI opener. */
    public static boolean hasGui(BlockEntityType<?> type) {
        return OPENERS.containsKey(type);
    }

    /** Open the GUI for a bound machine.
     * @return true if the GUI was successfully opened
     */
    public static boolean openGui(ServerPlayer player, ResourceKey<Level> dim, BlockPos pos) {
        var server = player.getServer();
        if (server == null) return false;
        var level = server.getLevel(dim);
        if (level == null) {
            RSIntegrationMod.LOGGER.warn("[RSI-MachineGUI] openGui failed: dimension not found {}", dim);
            return false;
        }
        // Remote requests may keep an active machine loaded after opening, but
        // must never revive an unloaded target chunk.
        if (!level.hasChunkAt(pos)) {
            RSIntegrationMod.LOGGER.warn("[RSI-MachineGUI] openGui denied: chunk not loaded at {} dim={}", pos, dim);
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.MACHINE, "rsi.error.chunk_unloaded");
            return false;
        }
        var blockState = level.getBlockState(pos);
        String blockId = ForgeRegistries.BLOCKS.getKey(blockState.getBlock()).toString();
        RSIntegrationMod.LOGGER.debug("[RSI-MachineGUI] openGui: block={} at {} dim={}", blockId, pos, dim);
        // Authorize the remote container access (no distance limit)
        RemoteGuiAuth.authorize(player, dim, pos, blockId);
        BlockEntity be = level.getBlockEntity(pos);
        boolean success = false;
        boolean clientSnapshotSent = false;
        try {
            clientSnapshotSent = sendPlaceboClientSnapshotIfNeeded(player, level, pos, be);
            success = RemoteMenuConstructionContext.withTarget(player, level,
                    () -> openAtTarget(player, dim, pos, level, be));
        } catch (RuntimeException exception) {
            RSIntegrationMod.LOGGER.warn(
                    "[RSI-MachineGUI] Menu construction failed for {} at {} dim={}",
                    blockId, pos, dim, exception);
        }
        if (!success) {
            if (clientSnapshotSent) PlaceboRemoteMenuSnapshotPacket.clear(player);
            RSIntegrationMod.LOGGER.warn("[RSI-MachineGUI] openGui failed for {} at {}: be={} beType={} isMenuProvider={}",
                    blockId, pos, be != null ? "present" : "null",
                    be != null ? be.getType().toString() : "N/A",
                    be instanceof MenuProvider);
            RemoteGuiAuth.deauthorize(player.getUUID(), null);
        } else if (!RemoteGuiAuth.bindOpenedMenu(player)) {
            RSIntegrationMod.LOGGER.warn("[RSI-MachineGUI] GUI opened without bindable remote menu at {}", pos);
            player.closeContainer();
            return false;
        }
        return success;
    }

    private static boolean sendPlaceboClientSnapshotIfNeeded(ServerPlayer player,
                                                               ServerLevel level,
                                                               BlockPos pos, BlockEntity blockEntity) {
        if (blockEntity == null || player.level().dimension().equals(level.dimension())) return false;
        MenuProvider provider = level.getBlockState(pos).getMenuProvider(level, pos);
        if (provider == null
                || !provider.getClass().getName().startsWith("dev.shadowsoffire.placebo.menu.")) {
            return false;
        }
        PlaceboRemoteMenuSnapshotPacket.send(player, pos,
                Block.getId(level.getBlockState(pos)), blockEntity.saveWithFullMetadata());
        return true;
    }

    private static boolean openAtTarget(ServerPlayer player, ResourceKey<Level> dim, BlockPos pos,
                                        ServerLevel level, BlockEntity be) {
        if (be != null) {
            MachineGuiOpener opener = OPENERS.get(be.getType());
            if (opener != null) {
                // 公共 opener 是明确的优先策略；失败后不再执行可能有副作用的原生交互。
                return openWithRegisteredOpener(player, opener, be, dim, pos);
            }
        }
        if (be == null) {
            // No BlockEntity (smithing table, market, etc.):
            // prefer state.getMenuProvider() which is the vanilla/Forge-approved
            // way to open these.  Block.use() is tried as a fallback for blocks
            // that wire their GUI through the interaction handler (e.g. Eidolon
            // worktable) without exposing a MenuProvider on the block state.
            if (openWithoutBlockEntity(player, dim, pos)) {
                return true;
            } else if (openViaBlockUse(player, level, pos)) {
                return true;
            }
        } else {
            // Has BlockEntity (furnace, TACZ, CrockPot, etc.):
            // prefer Block.use() which replicates the exact player interaction
            // (including extra data writers like TACZ's gun-id buffer).
            // Fall back to direct MenuProvider if the block doesn't respond.
            if (openViaBlockUse(player, level, pos)) {
                return true;
            } else if (openWithBlockEntity(player, be, dim, pos)) {
                return true;
            }
        }
        return false;
    }

    private static boolean openWithBlockEntity(ServerPlayer player, BlockEntity be,
                                                ResourceKey<Level> dim, BlockPos pos) {
        if (!(be instanceof MenuProvider provider)) {
            RSIntegrationMod.LOGGER.warn("[RSI-MachineGUI] No opener registered for {} at {}", be.getType(), pos);
            return false;
        }
        RSIntegrationMod.LOGGER.debug("[RSI-MachineGUI] Opening GUI for {} at {} dim={}", be.getType(), pos, dim);
        var previous = player.containerMenu;
        NetworkHooks.openScreen(player, provider, pos);
        return menuOpened(player, previous);
    }

    private static boolean openWithRegisteredOpener(ServerPlayer player, MachineGuiOpener opener,
                                                     BlockEntity blockEntity,
                                                     ResourceKey<Level> dim, BlockPos pos) {
        var previous = player.containerMenu;
        opener.open(player, blockEntity, dim, pos);
        return menuOpened(player, previous);
    }

    private static boolean menuOpened(ServerPlayer player, AbstractContainerMenu previous) {
        return player.containerMenu != null && player.containerMenu != previous
                && player.containerMenu != player.inventoryMenu;
    }

    private static boolean openWithoutBlockEntity(ServerPlayer player, ResourceKey<Level> dim, BlockPos pos) {
        var server = player.getServer();
        if (server == null) return false;
        var level = server.getLevel(dim);
        if (level == null) return false;
        var state = level.getBlockState(pos);
        MenuProvider provider = state.getMenuProvider(level, pos);
        if (provider != null) {
            RSIntegrationMod.LOGGER.debug("[RSI-MachineGUI] Opening GUI via block state for {} at {} dim={}",
                    state.getBlock(), pos, dim);
            AbstractContainerMenu previous = player.containerMenu;
            player.openMenu(provider);
            return menuOpened(player, previous);
        }
        RSIntegrationMod.LOGGER.warn("[RSI-MachineGUI] No BlockEntity and no MenuProvider at {} (block={})",
                pos, state.getBlock());
        return false;
    }

    /** Final fallback: simulate a right-click to trigger Block.use() GUI opening.
     *  Some mods (e.g. Avaritia) open their GUI through the block's use handler
     *  rather than providing a MenuProvider on the BE or block state. */
    private static boolean openViaBlockUse(ServerPlayer player, Level level, BlockPos pos) {
        var state = level.getBlockState(pos);
        // Hit the top face (Y+1.0) rather than block center (Y+0.5).
        // Some mods (e.g. FarmingForBlockheads Market) validate the hit
        // position against the face and reject interior hits as invalid.
        BlockHitResult hit = new BlockHitResult(
                new Vec3(pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5),
                Direction.UP, pos, false);
        // Temporarily empty the main hand so Block.use() doesn't consume the
        // held item (e.g. CrockPot inserting food into the pot on right-click).
        AbstractContainerMenu previous = player.containerMenu;
        ItemStack saved = player.getMainHandItem();
        player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        InteractionResult result;
        try {
            result = state.use(level, player, InteractionHand.MAIN_HAND, hit);
        } finally {
            player.setItemInHand(InteractionHand.MAIN_HAND, saved);
        }
        // 第三方方块可能已经打开菜单却返回 PASS，此时不能再次尝试打开。
        if (menuOpened(player, previous)) {
            RSIntegrationMod.LOGGER.debug("[RSI-MachineGUI] Opened via Block.use() for {} at {}",
                    state.getBlock(), pos);
            return true;
        }
        RSIntegrationMod.LOGGER.warn("[RSI-MachineGUI] Block.use() returned {} for {} at {}",
                result, state.getBlock(), pos);
        return false;
    }

    /** Get the number of registered openers (for diagnostics). */
    public static int size() {
        return OPENERS.size();
    }
}
