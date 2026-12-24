package com.huanghuang.rsintegration.network.machine;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.batch.CraftExecutionPolicy;
import com.huanghuang.rsintegration.machine.bd.BeyondDimensionsMachineOperations;
import com.huanghuang.rsintegration.mods.apotheosis.service.ApotheosisLibraryBinding;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.gui.BlockGuiRegistry;
import com.huanghuang.rsintegration.network.gui.GuiOpenRateLimiter;
import com.huanghuang.rsintegration.network.gui.MachineInteractionAccess;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.List;
import java.util.function.Supplier;

/**
 * 统一的绑定机器远程界面打开请求（RS 与 Beyond Dimensions 共用）；
 * 从配方打开 BD 绑定时只打开界面；其余配方入口可从 RS 预填料。
 */
public final class OpenBoundMachineGuiPacket {
    private final ResourceLocation dim;
    private final BlockPos pos;
    private final String itemKey;
    @Nullable
    private final ResourceLocation recipeId;
    @Nullable
    private final ItemStack baseItem;

    public OpenBoundMachineGuiPacket(ResourceLocation dim, BlockPos pos, String itemKey,
                                     @Nullable ResourceLocation recipeId) {
        this(dim, pos, itemKey, recipeId, null);
    }

    public OpenBoundMachineGuiPacket(ResourceLocation dim, BlockPos pos, String itemKey,
                                     @Nullable ResourceLocation recipeId,
                                     @Nullable ItemStack baseItem) {
        this.dim = dim;
        this.pos = pos;
        this.itemKey = itemKey == null ? "" : itemKey;
        this.recipeId = recipeId;
        this.baseItem = baseItem != null ? baseItem.copy() : null;
    }

    public OpenBoundMachineGuiPacket(ResourceLocation dim, BlockPos pos, String itemKey) {
        this(dim, pos, itemKey, null, null);
    }

    public void encode(FriendlyByteBuf buf) {
        buf.writeResourceLocation(dim);
        buf.writeBlockPos(pos);
        buf.writeUtf(itemKey, 256);
        buf.writeBoolean(recipeId != null);
        if (recipeId != null) buf.writeResourceLocation(recipeId);
        buf.writeBoolean(baseItem != null);
        if (baseItem != null) buf.writeItem(baseItem);
    }

    public static OpenBoundMachineGuiPacket decode(FriendlyByteBuf buf) {
        ResourceLocation dim = buf.readResourceLocation();
        BlockPos pos = buf.readBlockPos();
        String key = buf.readUtf(256);
        ResourceLocation rid = buf.readBoolean() ? buf.readResourceLocation() : null;
        ItemStack base = buf.readBoolean() ? buf.readItem() : null;
        return new OpenBoundMachineGuiPacket(dim, pos, key, rid, base);
    }

    public static void handle(OpenBoundMachineGuiPacket packet, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null || player instanceof FakePlayer) return;

            if (GuiOpenRateLimiter.isRateLimited(player.getUUID())) return;

            if (!RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS.get()) {
                CraftChatNotifier.sendError(player, "rsi.generic.machine_gui_failed");
                return;
            }

            ResourceKey<Level> dimKey = ResourceKey.create(
                    Registries.DIMENSION, packet.dim);

            MachineInteractionAccess.Result access =
                    MachineInteractionAccess.resolve(
                            player, packet.dim, packet.pos,
                            RSIntegrationConfig.REQUIRE_MACHINE_BINDING_FOR_GUI.get(),
                            true);
            if (!access.success()) {
                MachineInteractionAccess.sendError(player, access.error());
                return;
            }
            var bindingEntry = access.target().bindingEntry();

            ResourceLocation requestedBlock = bindingEntry == null ? null
                    : bindingEntry.blockRegKey() != null
                    ? ResourceLocation.tryParse(bindingEntry.blockRegKey())
                    : blockIdFromBindingKey(bindingEntry.blockKey());
            if (requestedBlock != null
                    && "apotheosis".equals(requestedBlock.getNamespace())
                    && !ModList.get().isLoaded("apotheosis")) {
                CraftChatNotifier.sendError(player,
                        "rsi.machine.error.required_mod_missing", "Apotheosis");
                return;
            }

            ServerLevel level = access.target().level();
            boolean isFurnace = false;
            boolean isStonecutter = false;
            boolean isSmithing = false;
            if (level != null) {
                ResourceLocation currentBlock = ForgeRegistries.BLOCKS.getKey(
                        level.getBlockState(packet.pos).getBlock());
                if (bindingEntry != null
                        && ApotheosisLibraryBinding.isLibrary(bindingEntry.blockRegKey())
                        && !ApotheosisLibraryBinding.matchesSavedBlock(
                                bindingEntry.blockRegKey(), currentBlock)) {
                    CraftChatNotifier.sendError(player,
                            "rsi.machine.error.binding_block_changed");
                    return;
                }
                BlockEntity be = level.getBlockEntity(packet.pos);
                if (be instanceof AbstractFurnaceBlockEntity) {
                    isFurnace = true;
                } else if (be == null) {
                    String blockId = ForgeRegistries.BLOCKS
                            .getKey(level.getBlockState(packet.pos).getBlock()).toString();
                    isStonecutter = blockId.contains("stonecutter");
                    isSmithing = blockId.contains("smithing_table");
                    RsiCore.LOGGER.debug("[RSI-Prefill] Block={} stonecutter={} smithing={}",
                            blockId, isStonecutter, isSmithing);
                } else {
                    RsiCore.LOGGER.debug("[RSI-Prefill] BE present but not furnace: {}",
                            be.getClass().getSimpleName());
                }
            }

            boolean prefillFromRs = packet.recipeId != null
                    && allowsRsPrefill(player, packet.dim, packet.pos);
            if (prefillFromRs && isFurnace) {
                OpenBoundMachineGuiRsPrefill.prefillMachine(player, dimKey, packet.pos, packet.recipeId);
            }

            boolean success = BlockGuiRegistry.openGui(player, dimKey, packet.pos);

            if (prefillFromRs && success && level != null) {
                if (isStonecutter) {
                    OpenBoundMachineGuiRsPrefill.prefillStonecutterMenu(player, level, packet.recipeId);
                } else if (isSmithing) {
                    OpenBoundMachineGuiRsPrefill.prefillSmithingTable(player, level, packet.recipeId, packet.baseItem);
                }
            }

            if (success) {
                CraftChatNotifier.sendSuccess(player, "rsi.generic.machine_gui_opened");
            } else {
                CraftChatNotifier.sendError(player, "rsi.generic.machine_gui_failed");
            }
        });
        ctx.get().setPacketHandled(true);
    }

    static boolean allowsRsPrefill(ServerPlayer player, ResourceLocation dim, BlockPos pos) {
        ModList mods = ModList.get();
        // 配方入口只有机器坐标。沿用旧路径：该坐标有 BD 绑定时，只打开界面。
        return mods.isLoaded(ModIds.REFINED_STORAGE)
                && !(mods.isLoaded(ModIds.BEYOND_DIMENSIONS)
                        && BeyondDimensionsMachineOperations.hasBinding(player, dim, pos));
    }

    static ResourceLocation blockIdFromBindingKey(@Nullable String blockKey) {
        if (blockKey == null || blockKey.isBlank()) return null;
        int separator = blockKey.indexOf("||");
        if (separator >= 0 && separator + 2 < blockKey.length()) {
            String descriptionId = blockKey.substring(separator + 2);
            if (descriptionId.startsWith("block.")) {
                String body = descriptionId.substring("block.".length());
                int namespaceEnd = body.indexOf('.');
                if (namespaceEnd > 0 && namespaceEnd < body.length() - 1) {
                    return ResourceLocation.tryParse(body.substring(0, namespaceEnd)
                            + ":" + body.substring(namespaceEnd + 1));
                }
            }
        }
        return ResourceLocation.tryParse(blockKey);
    }

    public static void prefillSmithingTable(ServerPlayer player, ServerLevel level,
                                            ResourceLocation recipeId,
                                            @Nullable ItemStack baseItem) {
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            OpenBoundMachineGuiRsPrefill.prefillSmithingTable(player, level, recipeId, baseItem);
        }
    }

    public static boolean isFaApplyModifier(Recipe<?> recipe) {
        return CraftExecutionPolicy.isFaApplyModifier(recipe);
    }

    public static void openSmithingForFaModifier(ServerPlayer player, ResourceLocation recipeId,
                                                 @Nullable ItemStack baseItem) {
        if (!RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS.get()) {
            CraftChatNotifier.sendError(player, "rsi.generic.machine_gui_failed");
            return;
        }
        ModType smithing = ModType.byId("smithing");

        List<AltarBindingRegistry.BoundMachine> machines =
                AltarBindingRegistry.getBoundMachinesForType(player, smithing);
        if (machines.isEmpty()) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.no_bound_machine",
                    SharedText.machineTypeName("smithing"));
            return;
        }

        var m = machines.get(0);
        ResourceKey<Level> dimKey = ResourceKey.create(
                Registries.DIMENSION, m.dim());
        ServerLevel level = player.server.getLevel(dimKey);
        if (level == null) return;

        boolean success = BlockGuiRegistry.openGui(player, dimKey, m.pos());
        if (!success) {
            CraftChatNotifier.sendError(player, "rsi.generic.machine_gui_failed");
            return;
        }

        if (allowsRsPrefill(player, m.dim(), m.pos())) {
            prefillSmithingTable(player, level, recipeId, baseItem);
        }
    }
}
