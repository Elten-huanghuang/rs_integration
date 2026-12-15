package com.huanghuang.rsintegration.feature.sidepanel;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.rsdrag.RSDragQueue;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelOperationResultPacket.ErrorCode;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.storage.transfer.TrackedNetworkInsertion;
import com.refinedmods.refinedstorage.RS;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.items.wrapper.PlayerMainInvWrapper;
import net.minecraftforge.network.NetworkEvent;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

public final class RSSidePanelClickPacket {
    private static final AtomicLong CLIENT_OPERATION_IDS = new AtomicLong(1L);

    private static long nextOperationId() {
        return CLIENT_OPERATION_IDS.getAndUpdate(current -> current == Long.MAX_VALUE ? 1L : current + 1L);
    }

    public static long sendClick(ItemStack targetItem, byte action, boolean isShift, UUID panelId) {
        long operationId = nextOperationId();
        RSSidePanelClickPacket packet = new RSSidePanelClickPacket(
                targetItem, action, isShift, panelId, operationId);
        PacketRegistrar.sendToServer(packet);
        return packet.operationId;
    }

    public static long sendDragDistribute(List<ItemStack> items) {
        long operationId = nextOperationId();
        RSSidePanelClickPacket packet = new RSSidePanelClickPacket(items, operationId);
        PacketRegistrar.sendToServer(packet);
        return packet.operationId;
    }

    public static long sendInsert(ItemStack carried, boolean isRightClick) {
        RSSidePanelClickPacket packet = new RSSidePanelClickPacket(carried, isRightClick, nextOperationId());
        PacketRegistrar.sendToServer(packet);
        return packet.operationId;
    }

    public static final byte ACTION_EXTRACT_ONE = 0;
    public static final byte ACTION_EXTRACT_STACK = 1;
    public static final byte ACTION_EXTRACT_MAX = 2;
    public static final byte ACTION_DRAG_DISTRIBUTE = 3;
    public static final byte ACTION_INSERT = 4;
    static final int MAX_DRAG_ITEMS = RSDragQueue.MAX_ITEMS;
    private static final RSDragQueue DRAGS = new RSDragQueue();

    final byte action;
    final boolean isShift;
    final ItemStack targetItem;
    final List<ItemStack> dragItems;
    final ItemStack carriedItem;
    final UUID panelId; // 对应 RS onExtract(player, UUID id, ...)
    final long operationId;

    public RSSidePanelClickPacket(ItemStack targetItem, byte action, boolean isShift,
                                  UUID panelId, long operationId) {
        if (operationId < 0) throw new IllegalArgumentException("operationId must be non-negative");
        this.action = action;
        this.isShift = isShift;
        this.targetItem = targetItem.copy();
        this.dragItems = Collections.emptyList();
        this.carriedItem = ItemStack.EMPTY;
        this.panelId = panelId;
        this.operationId = operationId;
    }

    public RSSidePanelClickPacket(ItemStack targetItem, byte action, boolean isShift, UUID panelId) {
        this(targetItem, action, isShift, panelId, 0L);
    }

    public RSSidePanelClickPacket(List<ItemStack> dragItems, long operationId) {
        if (operationId < 0) throw new IllegalArgumentException("operationId must be non-negative");
        this.action = ACTION_DRAG_DISTRIBUTE;
        this.isShift = false;
        this.targetItem = ItemStack.EMPTY;
        this.dragItems = new ArrayList<>(dragItems);
        this.carriedItem = ItemStack.EMPTY;
        this.panelId = null;
        this.operationId = operationId;
    }

    public RSSidePanelClickPacket(List<ItemStack> dragItems) { this(dragItems, 0L); }

    public RSSidePanelClickPacket(ItemStack carriedItem, boolean isRightClick, long operationId) {
        if (operationId < 0) throw new IllegalArgumentException("operationId must be non-negative");
        this.action = ACTION_INSERT;
        this.isShift = isRightClick;
        this.targetItem = ItemStack.EMPTY;
        this.dragItems = Collections.emptyList();
        this.carriedItem = carriedItem.copy();
        this.panelId = null;
        this.operationId = operationId;
    }

    public RSSidePanelClickPacket(ItemStack carriedItem, boolean isRightClick) {
        this(carriedItem, isRightClick, 0L);
    }

    void encode(FriendlyByteBuf buf) {
        buf.writeByte(action);
        buf.writeVarLong(operationId);
        if (action == ACTION_DRAG_DISTRIBUTE) {
            if (dragItems.size() > MAX_DRAG_ITEMS) {
                throw new IllegalArgumentException("too many drag items");
            }
            buf.writeVarInt(dragItems.size());
            for (ItemStack stack : dragItems) writeStack(buf, stack);
        } else if (action == ACTION_INSERT) {
            writeStack(buf, carriedItem);
            buf.writeBoolean(isShift);
        } else {
            writeStack(buf, targetItem);
            buf.writeBoolean(isShift);
            buf.writeBoolean(panelId != null);
            if (panelId != null) buf.writeUUID(panelId);
        }
    }

    static RSSidePanelClickPacket decode(FriendlyByteBuf buf) {
        byte action = buf.readByte();
        long operationId = buf.readVarLong();
        if (operationId < 0) throw new IllegalArgumentException("negative operationId");
        if (action == ACTION_DRAG_DISTRIBUTE) {
            int count = buf.readVarInt();
            if (count < 0 || count > MAX_DRAG_ITEMS) throw new IllegalArgumentException("invalid drag item count");
            List<ItemStack> items = new ArrayList<>(count);
            for (int i = 0; i < count; i++) items.add(readStack(buf));
            if (buf.readableBytes() != 0) throw new IllegalArgumentException("trailing side-panel drag bytes");
            return new RSSidePanelClickPacket(items, operationId);
        }
        if (action == ACTION_INSERT) {
            RSSidePanelClickPacket packet = new RSSidePanelClickPacket(readStack(buf), buf.readBoolean(), operationId);
            if (buf.readableBytes() != 0) throw new IllegalArgumentException("trailing side-panel insert bytes");
            return packet;
        }
        if (action < ACTION_EXTRACT_ONE || action > ACTION_EXTRACT_MAX)
            throw new IllegalArgumentException("invalid side-panel action: " + action);
        ItemStack item = readStack(buf);
        boolean shift = buf.readBoolean();
        UUID id = buf.readBoolean() ? buf.readUUID() : null;
        if (buf.readableBytes() != 0) throw new IllegalArgumentException("trailing side-panel click bytes");
        return new RSSidePanelClickPacket(item, action, shift, id, operationId);
    }

    private static void writeStack(FriendlyByteBuf buf, ItemStack stack) {
        buf.writeItem(stack);
    }

    private static ItemStack readStack(FriendlyByteBuf buf) {
        return buf.readItem();
    }

    static void handle(RSSidePanelClickPacket packet, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        ServerPlayer player = context.getSender();
        if (player == null) {
            context.setPacketHandled(true);
            return;
        }
        if (player instanceof FakePlayer) {
            context.setPacketHandled(true);
            return;
        }
        context.enqueueWork(() -> {
            if (!RSSidePanelFeatureFlag.isEnabled()) return;
            if (packet.action == ACTION_DRAG_DISTRIBUTE) {
                startDrag(player, packet);
                return;
            }
            OperationResult result;
            try {
                if (packet.action == ACTION_INSERT) {
                    result = executeInsert(player, packet.isShift, packet.carriedItem);
                } else {
                    result = executeSingleClick(player, packet.targetItem, packet.action,
                            packet.isShift, packet.panelId);
                }
            } catch (Exception e) {
                RsiCore.LOGGER.warn("[RSI] Side-panel operation failed for {}",
                        player.getGameProfile().getName(), e);
                result = OperationResult.failure(packet.panelId,
                        RSSidePanelOperationResultPacket.ErrorCode.INTERNAL_ERROR);
            }
            RSSidePanelOperationResultPacket.send(player, packet.operationId,
                    result.success(), result.stackId(), result.actualCount(), result.errorCode());
        });
        context.setPacketHandled(true);
    }

    // ── 与 RS IItemGridHandler 对齐的取物标志 ──────────────
    private static final int EXTRACT_HALF  = 1;
    private static final int EXTRACT_SHIFT = 4;

    private static OperationResult executeSingleClick(ServerPlayer player, ItemStack targetItem,
                                                       byte action, boolean isShift, UUID panelId) {
        ItemStack extracted = handleSingleClick(player, targetItem, action, isShift, panelId);
        return !extracted.isEmpty()
                ? OperationResult.success(panelId, extracted.getCount())
                : OperationResult.failure(panelId, ErrorCode.NOTHING_TRANSFERRED);
    }

    private static OperationResult executeInsert(ServerPlayer player, boolean rightClick, ItemStack carried) {
        int before = player.containerMenu.getCarried().getCount();
        handleInsert(player, rightClick, carried);
        int actual = Math.max(0, before - player.containerMenu.getCarried().getCount());
        return actual > 0
                ? OperationResult.success(null, actual)
                : OperationResult.failure(null, RSSidePanelOperationResultPacket.ErrorCode.NOTHING_TRANSFERRED);
    }

    private static void startDrag(ServerPlayer player, RSSidePanelClickPacket packet) {
        long id = packet.operationId;
        if (SidePanelRequestRateLimiter.isDragRateLimited(player.getUUID())) {
            RSSidePanelOperationResultPacket.send(player, id, false, null, 0, ErrorCode.INVALID_REQUEST);
            return;
        }
        DRAGS.submit(player, packet.dragItems, current -> RSSidePanelFeatureFlag.isEnabled()
                ? RSIntegrationNetwork.resolveNetworkFromPlayer(current) : null, (current, result) -> {
            ErrorCode code = switch (result.outcome()) {
                case COMPLETE -> ErrorCode.NONE;
                case PARTIAL -> ErrorCode.PARTIAL_TRANSFER;
                case BUSY -> ErrorCode.INVALID_REQUEST;
                case DENIED -> ErrorCode.NO_PERMISSION;
                case EMPTY -> ErrorCode.NOTHING_TRANSFERRED;
                case FAILED -> ErrorCode.INTERNAL_ERROR;
            };
            RSSidePanelOperationResultPacket.send(current, id, code == ErrorCode.NONE, null, result.actual(), code);
        });
    }

    static record OperationResult(boolean success, UUID stackId, int actualCount,
                                   RSSidePanelOperationResultPacket.ErrorCode errorCode) {
        static OperationResult success(UUID stackId, int count) {
            return new OperationResult(true, stackId, count,
                    RSSidePanelOperationResultPacket.ErrorCode.NONE);
        }

        static OperationResult failure(UUID stackId,
                                       RSSidePanelOperationResultPacket.ErrorCode code) {
            return new OperationResult(false, stackId, 0, code);
        }
    }

    private static ItemStack handleSingleClick(ServerPlayer player, ItemStack targetItem,
                                                byte action, boolean isShift, UUID panelId) {
        try {
            return handleSingleClickImpl(player, targetItem, action, isShift, panelId);
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI] handleSingleClick failed for {}", player.getGameProfile().getName(), e);
            return ItemStack.EMPTY;
        } finally {
            syncCursorSlot(player);
        }
    }

    private static ItemStack handleSingleClickImpl(ServerPlayer player, ItemStack targetItem,
                                                    byte action, boolean isShift, UUID panelId) {
        if (targetItem.isEmpty()) return ItemStack.EMPTY;
        INetwork network = RSIntegrationNetwork.resolveNetworkFromPlayer(player);
        if (network == null) return ItemStack.EMPTY;

        if (network.getSecurityManager() != null
                && !network.getSecurityManager().hasPermission(Permission.EXTRACT, player)) {
            RsiCore.LOGGER.debug("[RSI] Extract blocked by security manager for {}", player.getGameProfile().getName());
            return ItemStack.EMPTY;
        }
        if (!network.canRun()) return ItemStack.EMPTY;

        var cache = network.getItemStorageCache();
        if (cache == null) return ItemStack.EMPTY;
        var list = cache.getList();
        if (list == null) return ItemStack.EMPTY;

        // 优先使用客户端提供的 UUID（对应 RS onExtract(player, UUID, ...)），
        // 旧客户端或未知条目再回退到 ItemStack 查找。
        UUID stackId = panelId;
        ItemStack stored;
        if (stackId != null) {
            stored = list.get(stackId);
            if (stored == null || stored.isEmpty()) stackId = null;
        } else {
            stored = null;
        }
        if (stackId == null) {
            var entry = list.getEntry(targetItem, 1);
            if (entry == null) {
                forceSyncZero(player, targetItem, panelId);
                return ItemStack.EMPTY;
            }
            stackId = entry.getId();
            stored = list.get(stackId);
        }
        if (stored == null || stored.isEmpty()) {
            forceSyncZero(player, targetItem, stackId);
            return ItemStack.EMPTY;
        }

        int available = stored.getCount();
        int maxStack = stored.getMaxStackSize();

        int count;
        switch (action) {
            case ACTION_EXTRACT_ONE:
                count = 1;
                break;
            case ACTION_EXTRACT_STACK:
                count = available / 2;
                if (maxStack > 1 && count > maxStack / 2) count = maxStack / 2;
                if (count < 1) count = 1;
                break;
            case ACTION_EXTRACT_MAX:
                count = maxStack;
                break;
            default:
                return ItemStack.EMPTY;
        }
        count = Math.min(count, available);
        if (count <= 0) return ItemStack.EMPTY;

        // 光标合并检查，与 RS ItemGridHandler.onExtract 一致。
        // 创造模式下 Mojang 的 ClientPacketListener.handleContainerSetSlot 会在
        // CreativeModeInventoryScreen 中丢弃 containerId=-1 的
        // ClientboundContainerSetSlotPacket，服务端光标无法同步到客户端。
        // 因此创造模式取物始终直接送入玩家背包（即 isShift 路径）。
        ItemStack cursor = player.containerMenu.getCarried();
        if (!isShift && !player.isCreative()) {
            if (!cursor.isEmpty()) {
                if (!ItemHandlerHelper.canItemStacksStack(cursor, stored)) {
                    return ItemStack.EMPTY; // 光标上是不同物品，拒绝取出
                }
                int room = cursor.getMaxStackSize() - cursor.getCount();
                if (room <= 0) return ItemStack.EMPTY; // 光标已满
                count = Math.min(count, room);
            }
        }

        ItemStack extractTemplate = stored.copy();
        extractTemplate.setCount(1);

        // 先模拟提取，与 RS ItemGridHandler.onExtract 一致
        ItemStack simulated = extractExact(network, player, extractTemplate, count, true);
        if (simulated.isEmpty()) {
            forceSyncZero(player, targetItem, stackId);
            return ItemStack.EMPTY;
        }

        // 提取前记录修改时间，与 RS 在 extract 前调用 tracker.changed() 一致
        var tracker = network.getItemStorageTracker();
        if (tracker != null) {
            tracker.changed(player, stored.copy());
        }

        // 真正执行提取
        ItemStack extracted = extractExact(network, player, extractTemplate, count, false);
        if (extracted.isEmpty()) return ItemStack.EMPTY;

        if (isShift || (player.isCreative() && action == ACTION_EXTRACT_MAX)) {
            ItemStack remainder = ItemHandlerHelper.insertItemStacked(
                    playerFullInv(player), extracted, false);
            if (!remainder.isEmpty()) player.drop(remainder, false);
            if (player.isCreative()) {
                player.containerMenu.setCarried(ItemStack.EMPTY);
            }
        } else {
            if (cursor.isEmpty()) {
                player.containerMenu.setCarried(extracted);
            } else {
                cursor.grow(extracted.getCount());
            }
        }
        syncCursorSlot(player);

        // 无线网格取物扣能，与 RS onExtract 一致
        try {
            var nim = network.getNetworkItemManager();
            if (nim != null) {
                int extractCost = RS.SERVER_CONFIG.getWirelessGrid().getExtractUsage();
                nim.drainEnergy(player, extractCost);
            }
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI] Energy drain failed after extraction", e);
        }

        // 增量由存储缓存监听器负责发送；
        // 与 RS 原生模式一致，由监听器而不是处理函数发送 GridItemDeltaMessage。
        return extracted;
    }

    private static ItemStack extractExact(INetwork network, ServerPlayer player,
                                          ItemStack template, int amount, boolean simulate) {
        return CraftStorageEndpoints.extractExact(
                CraftStorageEndpoints.fromResolvedNetwork(network),
                player, template, amount, simulate);
    }

    private static void handleInsert(ServerPlayer player, boolean isRightClick, ItemStack clientCarried) {
        try {
            INetwork network = RSIntegrationNetwork.resolveNetworkFromPlayer(player);
            if (network == null) return;

            // 权限检查，与 RS ItemGridHandler.onInsert 一致
            if (network.getSecurityManager() != null
                    && !network.getSecurityManager().hasPermission(Permission.INSERT, player)) {
                RsiCore.LOGGER.debug("[RSI] Insert blocked by security manager for {}", player.getGameProfile().getName());
                return;
            }
            if (!network.canRun()) return;

            ItemStack serverCarried = player.containerMenu.getCarried();

            if (serverCarried.isEmpty()) {
                // 光标不同步：服务端没有手持物品，客户端却声称有。
                // 不信任客户端，同步服务端状态并拒绝。
                syncCursorSlot(player, ItemStack.EMPTY);
                return;
            }

            ItemStack template = serverCarried.copy();

            if (isRightClick) {
                // 右键：插入单个物品，与 RS onInsert 的单物品路径一致
                template.setCount(1);
                ItemStack remainder = TrackedNetworkInsertion.insert(network, player, template);
                if (remainder.isEmpty()) serverCarried.shrink(1);
            } else {
                // 左键：插入整组物品，与 RS onInsert 的整组路径一致
                int count = serverCarried.getCount();
                ItemStack remainder = TrackedNetworkInsertion.insert(network, player, template);
                int inserted = count - remainder.getCount();
                if (inserted > 0) serverCarried.shrink(inserted);
            }
            if (serverCarried.isEmpty()) {
                player.containerMenu.setCarried(ItemStack.EMPTY);
            }

            // 为无线网格使用者扣除插入能量，与 RS ItemGridHandler.onInsert 一致
            try {
                var nim = network.getNetworkItemManager();
                if (nim != null) {
                    int insertCost = RS.SERVER_CONFIG.getWirelessGrid().getInsertUsage();
                    nim.drainEnergy(player, insertCost);
                }
            } catch (Exception e) {
                RsiCore.LOGGER.warn("[RSI] Energy drain failed after insertion", e);
            }

            // 增量由存储缓存监听器负责发送，与 RS 原生模式一致。
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI] handleInsert failed for {}", player.getGameProfile().getName(), e);
        } finally {
            // 始终同步光标：客户端在插入/取物前会乐观清空，
            // 服务端任何分支（成功、提前返回或异常）都必须恢复或确认空光标，
            // 否则客户端会丢失物品。
            syncCursorSlot(player);
        }
    }

    /** 玩家完整背包：主背包（36 格）、护甲（4 格）和副手（1 格）。
     *  与 RS 原生 {@code ItemGridHandler} 的 Shift 取物行为一致。 */
    private static IItemHandler playerFullInv(ServerPlayer player) {
        return new PlayerMainInvWrapper(player.getInventory());
    }

    private static void forceSyncZero(ServerPlayer player, ItemStack targetItem, UUID panelId) {
        ItemStack zeroStack = targetItem.copy();
        zeroStack.setCount(0);
        RSSidePanelNetworkHandler.sendDeltaImmediate(player,
                panelId != null ? panelId : UUID.randomUUID(),
                zeroStack, System.currentTimeMillis(), false);
    }

    /** 向客户端同步光标槽位。客户端在插入/取物前会乐观清空，
     *  因此服务端所有路径（包括提前返回）都必须发送光标同步，避免客户端物品丢失。 */
    private static void syncCursorSlot(ServerPlayer player) {
        syncCursorSlot(player, player.containerMenu.getCarried());
    }

    private static void syncCursorSlot(ServerPlayer player, ItemStack stack) {
        player.connection.send(new ClientboundContainerSetSlotPacket(
                -1, player.containerMenu.getStateId(), -1, stack));
    }
}
