package com.huanghuang.rsintegration.network.sync.client;

import com.huanghuang.rsintegration.client.storage.StorageSearchClient;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/** Dist-isolated bridge for the terminal search packet. */
@OnlyIn(Dist.CLIENT)
public final class StorageSearchClientPacketHandler {
    private StorageSearchClientPacketHandler() {}

    public static void apply(int containerId, String text) {
        StorageSearchClient.applyServerSearchText(containerId, text);
    }
}
