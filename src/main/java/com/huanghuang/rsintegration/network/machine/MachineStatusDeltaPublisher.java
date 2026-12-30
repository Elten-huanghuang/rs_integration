package com.huanghuang.rsintegration.network.machine;

import com.huanghuang.rsintegration.machine.MachineStatus;
import com.huanghuang.rsintegration.machine.MachineStatusKey;
import com.huanghuang.rsintegration.network.machine.MachineStatusDeltaPacket.Entry;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** 服务端按玩家保存已发状态。中途发送失败时，下次扫描只需补发尚未成功的差异。 */
final class MachineStatusDeltaPublisher {
    private final Map<MachineStatusKey, MachineStatus> lastSent = new HashMap<>();

    void invalidateDimension(ResourceLocation dimension) {
        // 只让旧值失效，保留键以便下一次扫描仍能通知客户端移除已解绑的机器。
        lastSent.replaceAll((key, status) -> key.dimension().equals(dimension) ? null : status);
    }

    void publish(Map<MachineStatusKey, MachineStatus> current, LongSupplier nextSequence,
                 Consumer<MachineStatusDeltaPacket> sender) {
        List<Entry> changed = new ArrayList<>();
        current.forEach((key, status) -> {
            if (!status.equals(lastSent.get(key))) {
                changed.add(new Entry(key.dimension(), key.pos(), status));
            }
        });
        for (MachineStatusKey key : lastSent.keySet()) {
            if (!current.containsKey(key)) changed.add(Entry.removed(key.dimension(), key.pos()));
        }

        for (int from = 0; from < changed.size(); from += MachineStatusDeltaPacket.MAX_ENTRIES) {
            int to = Math.min(from + MachineStatusDeltaPacket.MAX_ENTRIES, changed.size());
            var packet = new MachineStatusDeltaPacket(changed.subList(from, to), nextSequence.getAsLong());
            sender.accept(packet);
            for (Entry entry : packet.entries()) {
                var key = new MachineStatusKey(entry.dim(), entry.pos());
                if (entry.removed()) lastSent.remove(key);
                else lastSent.put(key, entry.status());
            }
        }
    }
}
