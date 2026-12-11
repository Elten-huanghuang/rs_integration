package com.huanghuang.rsintegration.crafting.recovery;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

import javax.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 与恢复队列一起持久化的原始退款决定账本，不反向依赖审计台账模型。 */
public final class RefundDecisionStore {
    private final Map<UUID, CompoundTag> decisions = new LinkedHashMap<>();

    RefundDecisionStore() {}

    RefundDecisionStore(CompoundTag tag) {
        for (Tag value : tag.getList("refundDecisions", Tag.TAG_COMPOUND)) {
            CompoundTag entry = (CompoundTag) value;
            if (!"REFUND".equals(entry.getString("resolution"))) continue;
            if (!entry.contains("attempt", Tag.TAG_COMPOUND)) continue;
            CompoundTag attempt = entry.getCompound("attempt");
            if (!attempt.hasUUID("attemptId")) continue;
            decisions.putIfAbsent(attempt.getUUID("attemptId"), entry.copy());
        }
    }

    @Nullable
    CompoundTag decisionTag(UUID attemptId) {
        CompoundTag tag = decisions.get(attemptId);
        return tag == null ? null : tag.copy();
    }

    List<CompoundTag> decisionTags() {
        return decisions.values().stream().map(CompoundTag::copy).toList();
    }

    boolean hasLegacyRefund(UUID attemptId, Set<UUID> processedIds) {
        return !decisions.containsKey(attemptId) && processedIds.contains(partId(attemptId, 0));
    }

    boolean lock(UUID attemptId, CompoundTag serializedDecision, Set<UUID> processedIds) {
        CompoundTag previous = decisions.get(attemptId);
        if (previous != null) return previous.equals(serializedDecision);
        if (!"REFUND".equals(serializedDecision.getString("resolution"))
                || hasLegacyRefund(attemptId, processedIds)) {
            return false;
        }
        decisions.put(attemptId, serializedDecision.copy());
        return true;
    }

    void save(CompoundTag tag) {
        ListTag entries = new ListTag();
        decisions.values().forEach(decision -> entries.add(decision.copy()));
        tag.put("refundDecisions", entries);
    }

    static UUID partId(UUID attemptId, int partIndex) {
        return UUID.nameUUIDFromBytes((attemptId + ":" + partIndex).getBytes(StandardCharsets.US_ASCII));
    }
}
