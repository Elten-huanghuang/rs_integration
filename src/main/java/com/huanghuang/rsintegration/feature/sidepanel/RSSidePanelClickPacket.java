package com.huanghuang.rsintegration.feature.sidepanel;

import com.huanghuang.rsintegration.api.FingerprintCodec;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.feature.rsdrag.RSDragQueue;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelOperationResultPacket.ErrorCode;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.huanghuang.rsintegration.storage.transfer.TrackedNetworkInsertion;
import com.refinedmods.refinedstorage.RS;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.items.wrapper.PlayerMainInvWrapper;
import net.minecraftforge.network.NetworkEvent;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

public final class RSSidePanelClickPacket {
    private static final AtomicLong CLIENT_OPERATION_IDS = new AtomicLong(1L);

    private static long nextOperationId() {
        return CLIENT_OPERATION_IDS.getAndUpdate(current -> current == Long.MAX_VALUE ? 1L : current + 1L);
    }

    public static long sendClick(byte action, boolean isShift, UUID panelId, long generation) {
        if (generation <= 0 || panelId == null) return 0L;
        var packet = new RSSidePanelClickPacket(action, isShift, panelId, nextOperationId(), generation);
        PacketRegistrar.sendToServer(packet);
        return packet.operationId;
    }

    public static long sendDragDistribute(List<UUID> rows, long generation) {
        if (generation <= 0 || rows.isEmpty() || rows.size() > MAX_DRAG_ITEMS) return 0L;
        var packet = new RSSidePanelClickPacket(rows, nextOperationId(), generation);
        PacketRegistrar.sendToServer(packet);
        return packet.operationId;
    }

    public static long sendInsert(ItemStack carried, boolean isRightClick, long generation) {
        if (generation <= 0 || carried.isEmpty()) return 0L;
        var packet = new RSSidePanelClickPacket(carried, isRightClick, nextOperationId(), generation);
        PacketRegistrar.sendToServer(packet);
        return packet.operationId;
    }

    public static final byte ACTION_EXTRACT_ONE = 0;
    public static final byte ACTION_EXTRACT_STACK = 1;
    public static final byte ACTION_EXTRACT_MAX = 2;
    public static final byte ACTION_DRAG_DISTRIBUTE = 3;
    public static final byte ACTION_INSERT = 4;
    public static final int MAX_DRAG_ITEMS = RSDragQueue.MAX_ITEMS;
    private static final RSDragQueue DRAGS = new RSDragQueue();

    final byte action;
    final boolean isShift;
    final List<UUID> dragRows;
    private final CursorIdentity cursor;
    final UUID panelId;
    final long operationId;
    final long generation;

    RSSidePanelClickPacket(byte action, boolean shift, UUID row, long operationId, long generation) {
        this(action, shift, Objects.requireNonNull(row), List.of(), null, operationId, generation);
        if (action < ACTION_EXTRACT_ONE || action > ACTION_EXTRACT_MAX)
            throw new IllegalArgumentException("invalid side-panel click");
    }

    RSSidePanelClickPacket(List<UUID> rows, long operationId, long generation) {
        this(ACTION_DRAG_DISTRIBUTE, false, null, List.copyOf(rows), null, operationId, generation);
    }

    RSSidePanelClickPacket(ItemStack carried, boolean rightClick, long operationId, long generation) {
        this(ACTION_INSERT, rightClick, null, List.of(), CursorIdentity.of(carried), operationId, generation);
    }

    private RSSidePanelClickPacket(byte action, boolean shift, UUID row, List<UUID> rows,
                                  CursorIdentity cursor, long operationId, long generation) {
        if (operationId < 0 || generation <= 0) throw new IllegalArgumentException("invalid side-panel operation");
        this.action = action;
        this.isShift = shift;
        this.panelId = row;
        this.dragRows = rows;
        this.cursor = cursor;
        this.operationId = operationId;
        this.generation = generation;
    }

    void encode(FriendlyByteBuf buf) {
        buf.writeByte(action);
        buf.writeVarLong(operationId);
        buf.writeVarLong(generation);
        if (action == ACTION_DRAG_DISTRIBUTE) {
            if (dragRows.size() > MAX_DRAG_ITEMS) throw new IllegalArgumentException("too many drag rows");
            buf.writeVarInt(dragRows.size());
            for (UUID row : dragRows) buf.writeUUID(row);
        } else if (action == ACTION_INSERT) {
            buf.writeBoolean(isShift);
            cursor.write(buf);
        } else {
            buf.writeBoolean(isShift);
            buf.writeUUID(panelId);
        }
    }

    static RSSidePanelClickPacket decode(FriendlyByteBuf buf) {
        byte action = buf.readByte();
        long operationId = buf.readVarLong();
        long generation = buf.readVarLong();
        RSSidePanelClickPacket packet;
        if (action == ACTION_DRAG_DISTRIBUTE) {
            int count = buf.readVarInt();
            if (count < 0 || count > MAX_DRAG_ITEMS || buf.readableBytes() != 16 * count)
                throw new IllegalArgumentException("invalid drag rows");
            List<UUID> rows = new ArrayList<>(count);
            for (int i = 0; i < count; i++) rows.add(buf.readUUID());
            packet = new RSSidePanelClickPacket(rows, operationId, generation);
        } else if (action == ACTION_INSERT) {
            boolean rightClick = buf.readBoolean();
            packet = new RSSidePanelClickPacket(action, rightClick, null, List.of(),
                    CursorIdentity.read(buf), operationId, generation);
        } else if (action >= ACTION_EXTRACT_ONE && action <= ACTION_EXTRACT_MAX) {
            boolean shift = buf.readBoolean();
            packet = new RSSidePanelClickPacket(action, shift, buf.readUUID(), operationId, generation);
        } else {
            throw new IllegalArgumentException("invalid side-panel action: " + action);
        }
        if (buf.readableBytes() != 0) throw new IllegalArgumentException("trailing side-panel bytes");
        return packet;
    }

    /** 仅用于拒绝过时光标，不是权限或取物凭据。数量和服务端私有数据始终以真实光标为准。 */
    private record CursorIdentity(int itemId, byte[] publicTag) {
        static CursorIdentity of(ItemStack stack) {
            if (stack.isEmpty()) throw new IllegalArgumentException("empty side-panel cursor");
            int id = Item.getId(stack.getItem());
            // getShareTag 可改写传入的栈，只在独立副本上执行。与 Forge writeItem 一样过滤非共享数据。
            var unit = stack.copyWithCount(1);
            if (!unit.getItem().isDamageable(unit) && !unit.getItem().shouldOverrideMultiplayerNbt())
                return new CursorIdentity(id, null);
            var tag = unit.getShareTag();
            if (tag == null || tag.isEmpty()) return new CursorIdentity(id, null);
            var encoded = new StringBuilder();
            FingerprintCodec.appendTag(encoded, tag);
            try {
                var hash = MessageDigest.getInstance("SHA-256");
                // 按 Java 原始 UTF-16 码元编码，不能用有替换字符的文本编码丢失标签内容。
                int used = 0;
                byte[] bytes = new byte[Math.min(encoded.length(), 512) * 2];
                for (int i = 0; i < encoded.length(); i++) {
                    char c = encoded.charAt(i);
                    bytes[used++] = (byte) (c >>> 8);
                    bytes[used++] = (byte) c;
                    if (used == bytes.length) {
                        hash.update(bytes);
                        used = 0;
                    }
                }
                if (used > 0) hash.update(bytes, 0, used);
                return new CursorIdentity(id, hash.digest());
            } catch (NoSuchAlgorithmException ex) {
                throw new IllegalStateException("SHA-256 unavailable", ex);
            }
        }

        boolean matches(ItemStack actual) {
            return !actual.isEmpty() && itemId == Item.getId(actual.getItem())
                    && Arrays.equals(publicTag, of(actual).publicTag);
        }

        void write(FriendlyByteBuf buf) {
            buf.writeVarInt(itemId);
            buf.writeBoolean(publicTag != null);
            if (publicTag != null) buf.writeBytes(publicTag);
        }

        static CursorIdentity read(FriendlyByteBuf buf) {
            int id = buf.readVarInt();
            if (!buf.readBoolean()) return new CursorIdentity(id, null);
            var digest = new byte[32];
            buf.readBytes(digest);
            return new CursorIdentity(id, digest);
        }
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
                INetwork network = resolveSubscribedNetwork(player, packet.generation,
                        !packet.isShift && (packet.action == ACTION_EXTRACT_ONE || packet.action == ACTION_EXTRACT_STACK)
                                ? packet.panelId : null);
                if (network == null) {
                    syncCursorSlot(player);
                    result = OperationResult.failure(packet.panelId, ErrorCode.NO_NETWORK);
                } else if (packet.action == ACTION_INSERT) {
                    result = executeInsert(network, player, packet.isShift, packet.cursor);
                } else {
                    result = executeSingleClick(network, player, packet.action,
                            packet.isShift, packet.panelId);
                }
            } catch (Exception e) {
                RsiCore.LOGGER.warn("[RSI] Side-panel operation failed for {}",
                        player.getGameProfile().getName(), e);
                result = OperationResult.failure(packet.panelId,
                        RSSidePanelOperationResultPacket.ErrorCode.INTERNAL_ERROR);
            }
            var remaining = result.success() && result.stackId() != null
                    ? RSSidePanelNetworkHandler.shelfCount(player, packet.generation, result.stackId()) : null;
            if (remaining != null)
                RSSidePanelOperationResultPacket.sendShelf(player, packet.operationId, result.stackId(), result.actualCount(), remaining);
            else RSSidePanelOperationResultPacket.send(player, packet.operationId,
                    result.success(), result.stackId(), result.actualCount(), result.errorCode());
        });
        context.setPacketHandled(true);
    }

    /** 订阅标识正在看的快照；每次操作仍须有当前的真实访问路径。 */
    private static INetwork resolveSubscribedNetwork(ServerPlayer player, long generation) {
        return resolveSubscribedNetwork(player, generation, null);
    }

    private static INetwork resolveSubscribedNetwork(ServerPlayer player, long generation, UUID single) {
        if (generation <= 0) return null;
        INetwork network = RSIntegrationNetwork.resolveSidePanelAccess(player);
        return network != null && (RSSidePanelNetworkHandler.matchesSubscription(player.getUUID(), network, generation)
                || single != null && RSSidePanelNetworkHandler.matchesSingle(player.getUUID(), network, generation, single))
                ? network : null;
    }

    /** 服务端仍须核对光标空间、权限和实际提取结果。 */
    public static int plannedExtraction(byte action, int available, int maxStack) {
        if (available <= 0 || maxStack <= 0) return 0;
        return switch (action) {
            case ACTION_EXTRACT_ONE -> 1;
            case ACTION_EXTRACT_STACK -> Math.max(1, Math.min(available / 2, maxStack / 2));
            case ACTION_EXTRACT_MAX -> Math.min(available, maxStack);
            default -> 0;
        };
    }

    private static OperationResult executeSingleClick(INetwork network, ServerPlayer player,
                                                       byte action, boolean isShift, UUID panelId) {
        ItemStack extracted = handleSingleClick(network, player, action, isShift, panelId);
        return !extracted.isEmpty()
                ? OperationResult.success(panelId, extracted.getCount())
                : OperationResult.failure(panelId, ErrorCode.NOTHING_TRANSFERRED);
    }

    private static OperationResult executeInsert(INetwork network, ServerPlayer player, boolean rightClick, CursorIdentity carried) {
        int before = player.containerMenu.getCarried().getCount();
        handleInsert(network, player, rightClick, carried);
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
        DRAGS.submitRows(player, packet.dragRows, current -> RSSidePanelFeatureFlag.isEnabled()
                ? resolveSubscribedNetwork(current, packet.generation) : null, (current, result) -> {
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

    private static ItemStack handleSingleClick(INetwork network, ServerPlayer player,
                                                byte action, boolean isShift, UUID panelId) {
        try {
            return handleSingleClickImpl(network, player, action, isShift, panelId);
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI] handleSingleClick failed for {}", player.getGameProfile().getName(), e);
            return ItemStack.EMPTY;
        } finally {
            syncCursorSlot(player);
        }
    }

    private static ItemStack handleSingleClickImpl(INetwork network, ServerPlayer player,
                                                    byte action, boolean isShift, UUID panelId) {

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

        // 侧栏只发送当前代际中的原生行 UUID，不回传物品、更不接受客户端指定模板。
        UUID stackId = panelId;
        ItemStack stored = list.get(stackId);
        if (stored == null || stored.isEmpty()) {
            RSSidePanelNetworkHandler.sendDeltaImmediate(player, stackId, ItemStack.EMPTY,
                    System.currentTimeMillis(), false);
            return ItemStack.EMPTY;
        }
        int count = plannedExtraction(action, stored.getCount(), stored.getMaxStackSize());
        if (count <= 0) return ItemStack.EMPTY;

        // 光标合并检查，与 RS ItemGridHandler.onExtract 一致。
        // 创造模式下 Mojang 的 ClientPacketListener.handleContainerSetSlot 会在
        // CreativeModeInventoryScreen 中丢弃 containerId=-1 的
        // ClientboundContainerSetSlotPacket，服务端光标无法同步到客户端。
        // 因此创造模式取物始终直接送入玩家背包（即 isShift 路径）。
        ItemStack cursor = player.containerMenu.getCarried();
        boolean toInventory = isShift || player.isCreative();
        if (!toInventory) {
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
        // 存储中可见但此刻不可提取（例如只进不出），不等于库存已清零。
        if (simulated.isEmpty()) return ItemStack.EMPTY;

        // 提取前记录修改时间，与 RS 在 extract 前调用 tracker.changed() 一致
        var tracker = network.getItemStorageTracker();
        if (tracker != null) {
            tracker.changed(player, stored.copy());
        }

        // 真正执行提取
        ItemStack extracted = extractExact(network, player, extractTemplate, count, false);
        if (extracted.isEmpty()) return ItemStack.EMPTY;

        if (toInventory) {
            ItemStack remainder = ItemHandlerHelper.insertItemStacked(
                    playerFullInv(player), extracted, false);
            if (!remainder.isEmpty()) player.drop(remainder, false);
        } else {
            if (cursor.isEmpty()) {
                player.containerMenu.setCarried(extracted);
            } else {
                cursor.grow(extracted.getCount());
            }
        }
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

    private static void handleInsert(INetwork network, ServerPlayer player, boolean isRightClick, CursorIdentity clientCarried) {
        try {

            // 权限检查，与 RS ItemGridHandler.onInsert 一致
            if (network.getSecurityManager() != null
                    && !network.getSecurityManager().hasPermission(Permission.INSERT, player)) {
                RsiCore.LOGGER.debug("[RSI] Insert blocked by security manager for {}", player.getGameProfile().getName());
                return;
            }
            if (!network.canRun()) return;

            ItemStack serverCarried = player.containerMenu.getCarried();

            // 到包时光标上的物品可能已换成另一种，必须拒绝而不是存入新物品。
            if (!clientCarried.matches(serverCarried)) return;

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

    /** Shift / 创造取物投递到主背包，不触碰护甲、副手或现有光标。 */
    private static IItemHandler playerFullInv(ServerPlayer player) {
        return new PlayerMainInvWrapper(player.getInventory());
    }

    /** 向客户端同步光标槽位。客户端在插入/取物前会乐观清空，
     *  因此服务端所有路径（包括提前返回）都必须发送光标同步，避免客户端物品丢失。 */
    private static void syncCursorSlot(ServerPlayer player) {
        player.connection.send(new ClientboundContainerSetSlotPacket(
                -1, player.containerMenu.getStateId(), -1, player.containerMenu.getCarried()));
    }
}
