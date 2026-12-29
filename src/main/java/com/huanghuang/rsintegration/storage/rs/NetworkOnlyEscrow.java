package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageReferenceCodec;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;

import java.util.Objects;
import java.util.UUID;

/** 父图已真实拥有的公库余料；仅封存原网身份，绝不由个人退款入口领取。 */
public final class NetworkOnlyEscrow {
    private NetworkOnlyEscrow() {}

    /** 已知实际未被接收的余物，所有权由调用方一次性移交；不可重复调用同一实物。 */
    public static boolean retain(MinecraftServer server, StorageReference originalNetwork,
                                 UUID parent, ItemStack actual) {
        if (actual == null || actual.isEmpty()) return false;
        record(server, originalNetwork, parent, actual, false, "");
        return true;
    }

    /** 外部真实写入未知时只保留证据，不生成可兑付资产。 */
    public static void unknown(MinecraftServer server, StorageReference originalNetwork,
                               UUID parent, ItemStack attempted, String reason) {
        record(server, originalNetwork, parent, attempted == null ? ItemStack.EMPTY : attempted, true, reason);
    }

    private static void record(MinecraftServer server, StorageReference originalNetwork,
                               UUID parent, ItemStack actual, boolean unknown, String reason) {
        Objects.requireNonNull(server); Objects.requireNonNull(originalNetwork); Objects.requireNonNull(parent);
        if (!server.isSameThread()) throw new IllegalStateException("原网托管只能由服务器线程记录");
        CompoundTag receipt = new CompoundTag();
        receipt.putUUID("receipt", UUID.randomUUID());
        receipt.putUUID("parent", parent);
        receipt.put("network", StorageReferenceCodec.encode(originalNetwork));
        OwnedPatternTasks.EscrowOrigin origin = OwnedPatternTasks.escrowOrigin(server, originalNetwork, parent);
        if (origin != null) {
            receipt.putUUID("owner", origin.owner());
            if (!unknown && origin.verified()) {
                receipt.putUUID("anchor", origin.anchor());
                receipt.putUUID("runtime", origin.runtime());
            } else if (!unknown) receipt.putBoolean("manual", true);
        }
        if (!actual.isEmpty()) {
            CompoundTag raw = actual.copyWithCount(1).save(new CompoundTag());
            if (actual.getTag() != null) raw.put("tag", actual.getTag().copy()); else raw.remove("tag");
            receipt.put("stack", raw);
        }
        receipt.putInt("amount", actual.getCount());
        receipt.putBoolean("unknown", unknown);
        receipt.putString("detail", reason == null ? "" : reason);
        OwnedPatternJournal journal = OwnedPatternJournal.get(server);
        journal.retainNetworkOnly(receipt);
        // 有唯一实物归属后即使存档失败也保持脏记录，不允许调用方再次生成退款。
        if (!journal.persist(server)) RsiCore.LOGGER.warn("[RSI-Pattern] 原网托管记录存档待重试: {}", parent);
    }
}
