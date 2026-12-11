package com.huanghuang.rsintegration.mods.distantworlds.client;
import com.huanghuang.rsintegration.mods.distantworlds.LithumAltarStatusSnapshot;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public final class LithumAltarClientPacketHandler {
    private LithumAltarClientPacketHandler() {}

    public static void handle(LithumAltarStatusSnapshot snapshot) {        LithumAltarStatusCache.update(snapshot);
    }
}
