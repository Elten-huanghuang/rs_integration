package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningProgressServer;
import com.huanghuang.rsintegration.crafting.PreviewRateLimiter;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.Collections;
import java.util.function.Supplier;
import java.util.Map;
import java.util.Objects;
import javax.annotation.Nullable;

public final class GenericCraftPacket {
    private ResourceLocation recipeId;
    private final boolean preview;
    /** 仅预览使用：物品注册键到指定配方 ID 的覆盖表。 */
    private final Map<String, String> forcedRecipes;
    private Map<String, ItemStack> materialLocks = Map.of();
    private PlanningPreferences planningPreferences = PlanningPreferences.empty();
    private final ResourceLocation dim;
    private final BlockPos pos;
    private final int repeatCount;
    private final boolean inferMode;
    /** JEI 提供的底材，用于修饰锻造预填。 */
    private final ItemStack baseItem;
    /** JEI 中点击的具体产物，用于区分共用配方 ID 的 NBT 变体；未传时为 null。 */
    private final ItemStack targetOutput;
    /** 客户端关联预览请求和响应的编号；0 沿用旧请求语义。 */
    private long requestId;
    private long confirmedPreviewRequestId;
    private OutputDestination outputDestination = OutputDestination.RS_NETWORK;
    /** 计划界面显式指定的后端与机器目标；null 由服务端选择。 */
    @Nullable
    private StorageReference storageReference;
    private boolean maximize;
    /** 只执行可独立合成的中间材料。 */
    private boolean partialPreparation;
    private MachineSelectionMode machineSelectionMode = MachineSelectionMode.AUTO;

    public GenericCraftPacket(ResourceLocation recipeId, boolean preview) {
        this(recipeId, preview, Collections.emptyMap(), null, null, 1);
    }

    public GenericCraftPacket(ResourceLocation recipeId, boolean preview,
                              Map<String, String> forcedRecipes) {
        this(recipeId, preview, forcedRecipes, null, null, 1);
    }

    public GenericCraftPacket(ResourceLocation recipeId, boolean preview,
                              Map<String, String> forcedRecipes,
                              @Nullable ResourceLocation dim,
                              @Nullable BlockPos pos) {
        this(recipeId, preview, forcedRecipes, dim, pos, 1);
    }

    public GenericCraftPacket(ResourceLocation recipeId, boolean preview,
                              Map<String, String> forcedRecipes,
                              @Nullable ResourceLocation dim,
                              @Nullable BlockPos pos,
                              int repeatCount) {
        this(recipeId, preview, forcedRecipes, dim, pos, repeatCount, false);
    }

    public GenericCraftPacket(ResourceLocation recipeId, boolean preview,
                              Map<String, String> forcedRecipes,
                              @Nullable ResourceLocation dim,
                              @Nullable BlockPos pos,
                              int repeatCount, boolean inferMode) {
        this(recipeId, preview, forcedRecipes, dim, pos, repeatCount, inferMode, null);
    }

    public GenericCraftPacket(ResourceLocation recipeId, boolean preview,
                              Map<String, String> forcedRecipes,
                              @Nullable ResourceLocation dim,
                              @Nullable BlockPos pos,
                              int repeatCount, boolean inferMode,
                              @Nullable ItemStack baseItem) {
        this(recipeId, preview, forcedRecipes, dim, pos, repeatCount, inferMode, baseItem, null);
    }

    public GenericCraftPacket(ResourceLocation recipeId, boolean preview,
                              Map<String, String> forcedRecipes,
                              @Nullable ResourceLocation dim,
                              @Nullable BlockPos pos,
                              int repeatCount, boolean inferMode,
                              @Nullable ItemStack baseItem,
                              @Nullable ItemStack targetOutput) {
        this.recipeId = recipeId;
        this.preview = preview;
        this.forcedRecipes = forcedRecipes != null ? forcedRecipes : Collections.emptyMap();
        this.dim = dim;
        this.pos = pos;
        // 发包时保留客户端按同步值选择的次数；接收端按服务端配置校验。
        this.repeatCount = Math.max(1, repeatCount);
        this.inferMode = inferMode;
        this.baseItem = baseItem != null ? baseItem.copy() : null;
        this.targetOutput = targetOutput != null && !targetOutput.isEmpty() ? targetOutput.copy() : null;
        this.requestId = 0L;
        this.storageReference = null;
    }

    public GenericCraftPacket(ResourceLocation recipeId, boolean preview,
                              Map<String, String> forcedRecipes,
                              @Nullable ResourceLocation dim,
                              @Nullable BlockPos pos,
                              int repeatCount, boolean inferMode,
                              @Nullable ItemStack baseItem,
                              @Nullable ItemStack targetOutput,
                              long requestId) {
        this(recipeId, preview, forcedRecipes, dim, pos, repeatCount, inferMode, baseItem, targetOutput);
        if (requestId < 0 || requestId > 0x7FFF_FFFF_FFFF_FFFFL) {
            throw new IllegalArgumentException("requestId out of range");
        }
        this.requestId = requestId;
    }

    public GenericCraftPacket(ResourceLocation recipeId, boolean preview,
                              Map<String, String> forcedRecipes,
                              @Nullable ResourceLocation dim,
                              @Nullable BlockPos pos,
                              int repeatCount, boolean inferMode,
                              @Nullable ItemStack baseItem,
                              @Nullable ItemStack targetOutput,
                              long requestId, OutputDestination outputDestination) {
        this(recipeId, preview, forcedRecipes, dim, pos, repeatCount, inferMode,
                baseItem, targetOutput, requestId);
        this.outputDestination = outputDestination == null
                ? OutputDestination.RS_NETWORK : outputDestination;
    }

    public GenericCraftPacket(ResourceLocation recipeId, boolean preview,
                              Map<String, String> forcedRecipes,
                              @Nullable ResourceLocation dim,
                              @Nullable BlockPos pos,
                              int repeatCount, boolean inferMode,
                              @Nullable ItemStack baseItem,
                              @Nullable ItemStack targetOutput,
                              long requestId, OutputDestination outputDestination,
                              @Nullable StorageReference storageReference) {
        this(recipeId, preview, forcedRecipes, dim, pos, repeatCount, inferMode,
                baseItem, targetOutput, requestId, outputDestination);
        this.storageReference = storageReference;
    }

    public static GenericCraftPacket maxPreview(ResourceLocation recipeId,
                                                 Map<String, String> forcedRecipes,
                                                 @Nullable ResourceLocation dim,
                                                 @Nullable BlockPos pos,
                                                 @Nullable ItemStack baseItem,
                                                 @Nullable ItemStack targetOutput,
                                                 long requestId) {
        GenericCraftPacket packet = new GenericCraftPacket(recipeId, true, forcedRecipes,
                dim, pos, 1, false, baseItem, targetOutput, requestId,
                OutputDestination.RS_NETWORK);
        packet.maximize = true;
        return packet;
    }

    public GenericCraftPacket(ResourceLocation recipeId) {
        this(recipeId, false, Collections.emptyMap(), null, null, 1);
    }

    public GenericCraftPacket(ResourceLocation recipeId, boolean preview,
                              @Nullable ResourceLocation dim,
                              @Nullable BlockPos pos) {
        this(recipeId, preview, Collections.emptyMap(), dim, pos, 1);
    }

    public GenericCraftPacket(ResourceLocation recipeId, boolean preview,
                              @Nullable ResourceLocation dim,
                              @Nullable BlockPos pos,
                              int repeatCount, boolean inferMode,
                              @Nullable ItemStack baseItem) {
        this(recipeId, preview, Collections.emptyMap(), dim, pos, repeatCount, inferMode, baseItem);
    }

    public GenericCraftPacket(ResourceLocation recipeId, boolean preview,
                              @Nullable ResourceLocation dim,
                              @Nullable BlockPos pos,
                              int repeatCount, boolean inferMode,
                              @Nullable ItemStack baseItem,
                              @Nullable ItemStack targetOutput) {
        this(recipeId, preview, Collections.emptyMap(), dim, pos, repeatCount, inferMode, baseItem, targetOutput);
    }

    public void encode(FriendlyByteBuf buf) {
        GenericCraftPacketCodec.write(buf, wireData());
    }

    public static GenericCraftPacket decode(FriendlyByteBuf buf) {
        return fromWireData(GenericCraftPacketCodec.read(buf));
    }

    private GenericCraftPacketCodec.WireData wireData() {
        return new GenericCraftPacketCodec.WireData(
                recipeId, preview, forcedRecipes, dim, pos, repeatCount, inferMode,
                baseItem, targetOutput, requestId, outputDestination, storageReference,
                maximize, machineSelectionMode, materialLocks, partialPreparation,
                planningPreferences, confirmedPreviewRequestId);
    }

    private static GenericCraftPacket fromWireData(GenericCraftPacketCodec.WireData data) {
        GenericCraftPacket packet = new GenericCraftPacket(
                data.recipeId(), data.preview(), data.forcedRecipes(), data.dimension(),
                data.position(), data.repeatCount(), data.inferMode(), data.baseItem(),
                data.targetOutput(), data.requestId(), data.outputDestination(),
                data.storageReference());
        packet.maximize = data.maximize();
        packet.machineSelectionMode = data.machineSelectionMode();
        packet.materialLocks = data.materialLocks();
        packet.planningPreferences = data.planningPreferences();
        packet.partialPreparation = data.partialPreparation();
        packet.confirmedPreviewRequestId = data.confirmedPreviewRequestId();
        return packet;
    }

    /** 确认哪一份已展示计划；缺失或过期时拒绝执行，不能悄悄搜索另一条路线。 */
    public GenericCraftPacket withConfirmedPreview(long previewRequestId) {
        if (previewRequestId < 0L || preview || partialPreparation) {
            throw new IllegalArgumentException("invalid confirmed preview request");
        }
        confirmedPreviewRequestId = previewRequestId;
        return this;
    }

    public GenericCraftPacket withMachineSelectionMode(MachineSelectionMode mode) {
        machineSelectionMode = mode == null ? MachineSelectionMode.AUTO : mode;
        return this;
    }

    public GenericCraftPacket withMaterialLocks(Map<String, ItemStack> locks) {
        materialLocks = MaterialLocks.immutableCopy(locks);
        return this;
    }

    public GenericCraftPacket withPlanningPreferences(@Nullable PlanningPreferences preferences) {
        planningPreferences = preferences == null
                ? PlanningPreferences.empty() : preferences;
        return this;
    }

    public GenericCraftPacket withPartialPreparation(boolean enabled) {
        partialPreparation = enabled;
        return this;
    }

    public boolean isPartialPreparation() {
        return partialPreparation;
    }

    public boolean isPreviewRequest() {
        return preview;
    }

    public ResourceLocation recipeId() {
        return recipeId;
    }

    public GenericCraftPacket withRecipeId(ResourceLocation value) {
        recipeId = Objects.requireNonNull(value, "recipeId");
        return this;
    }

    public Map<String, ItemStack> materialLocks() {
        return materialLocks;
    }

    public Map<String, String> forcedRecipes() {
        return forcedRecipes;
    }

    public PlanningPreferences planningPreferences() {
        return planningPreferences;
    }

    public GenericCraftPacket withStorageReference(@Nullable StorageReference reference) {
        this.storageReference = reference;
        return this;
    }

    @Nullable
    public StorageReference storageReference() {
        return storageReference;
    }

    public boolean isMaximizeRequest() {
        return maximize;
    }

    public MachineSelectionMode machineSelectionMode() {
        return machineSelectionMode;
    }

    public OutputDestination outputDestination() {
        return outputDestination;
    }

    public static void handle(GenericCraftPacket packet, Supplier<NetworkEvent.Context> contextSupplier) {
        handle(packet, contextSupplier, packet.partialPreparation);
    }

    public static void handlePreparation(GenericCraftPacket packet,
                                  Supplier<NetworkEvent.Context> contextSupplier) {
        handle(packet, contextSupplier, true);
    }

    private static void handle(GenericCraftPacket packet,
                               Supplier<NetworkEvent.Context> contextSupplier,
                               boolean preparationRequest) {
        RsiCore.debug("[RSI-Generic] handle() ENTRY: recipeId={} preview={} dim={} pos={} repeat={} storage={}",
                packet.recipeId, packet.preview, packet.dim, packet.pos, packet.repeatCount,
                packet.storageReference == null ? "default" : packet.storageReference);
        NetworkEvent.Context context = contextSupplier.get();
        ServerPlayer player = context.getSender();
        if (player == null) {
            RsiCore.LOGGER.warn("[RSI-Generic] handle() DROP: player is null, recipeId={}", packet.recipeId);
            context.setPacketHandled(true);
            return;
        }
        if (player instanceof FakePlayer) {
            RsiCore.LOGGER.warn("[RSI-Generic] handle() DROP: FakePlayer, recipeId={}", packet.recipeId);
            context.setPacketHandled(true);
            return;
        }
        // 拦截未实现 FakePlayer 但直接继承 ServerPlayer 的假人。
        if (player.getServer() != null
                && player.getServer().getPlayerList().getPlayer(player.getUUID()) != player) {
            RsiCore.LOGGER.warn("[RSI-Generic] handle() DROP: not in player list (fake?), recipeId={}", packet.recipeId);
            context.setPacketHandled(true);
            return;
        }
        if (packet.preview && PreviewRateLimiter.isRateLimited(player.getUUID())) {
            RsiCore.debug("[RSI-Generic] handle() DROP: rate-limited, recipeId={} player={}",
                    packet.recipeId, player.getGameProfile().getName());
            Component message = Component.translatable("rsi.plan.failure.request_pending");
            CraftChatNotifier.sendWarn(player, message);
            context.enqueueWork(() -> PlanningProgressServer.failDirect(
                    player, packet.requestId, packet.recipeId, message));
            context.setPacketHandled(true);
            return;
        }
        CraftRequestCoordinator.Request request = new CraftRequestCoordinator.Request(
                packet.recipeId, packet.preview, packet.forcedRecipes, packet.dim, packet.pos,
                packet.repeatCount, packet.inferMode, packet.baseItem, packet.targetOutput,
                packet.requestId, packet.confirmedPreviewRequestId, packet.outputDestination,
                packet.storageReference, packet.maximize, packet.machineSelectionMode,
                packet.materialLocks, packet.planningPreferences);
        RsiCore.debug("[RSI-Generic] handle() enqueueWork: recipeId={} preview={}",
                packet.recipeId, packet.preview);
        context.enqueueWork(() -> CraftRequestCoordinator.accept(player, request, preparationRequest));
        context.setPacketHandled(true);
    }
}
