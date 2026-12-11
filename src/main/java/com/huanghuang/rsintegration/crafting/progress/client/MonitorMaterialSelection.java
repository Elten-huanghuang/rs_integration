package com.huanghuang.rsintegration.crafting.progress.client;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;

import com.huanghuang.rsintegration.crafting.monitor.protocol.MonitorMaterialsRequest;
import com.huanghuang.rsintegration.crafting.monitor.protocol.MonitorMaterialsResponse;

import javax.annotation.Nullable;
import java.util.Objects;
import java.util.UUID;

public final class MonitorMaterialSelection {
    private static final long REFRESH_MS = 500;
    private static final long RETRY_MS = 2_000;
    private static long nextRequest;

    private UUID craft;
    private long pending;
    private long nextPoll;
    private long retryAt;
    private int revision = -1;

    public void select(@Nullable UUID next) {
        if (Objects.equals(craft, next)) return;
        craft = next;
        pending = 0;
        revision = -1;
    }

    @Nullable public MonitorMaterialsRequest poll(CraftProgressSnapshot snapshot, long now) {
        if (!snapshot.craftId().equals(craft) || snapshot.isTerminal() || revision >= snapshot.sequence()
                || now < nextPoll || pending != 0 && now < retryAt) return null;
        pending = ++nextRequest;
        nextPoll = now + REFRESH_MS;
        retryAt = now + RETRY_MS;
        return new MonitorMaterialsRequest(pending, craft, revision);
    }

    public boolean accept(MonitorMaterialsResponse response) {
        if (pending == 0 || response.request() != pending || !response.craft().equals(craft)
                || response.revision() <= revision) return false;
        pending = 0;
        revision = response.revision();
        return true;
    }
}
