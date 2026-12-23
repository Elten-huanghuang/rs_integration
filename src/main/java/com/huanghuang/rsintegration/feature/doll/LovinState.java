package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/** 仅向本人同步进度和生效的服务端配置。 */
public record LovinState(boolean active, boolean wearing, int fed, int availableFoods,
                         int unlocked, int availableTitles, int choice, long ticks,
                         int hoursRequired, int booksRequired, int deathsRequired,
                         int looting, double luck, double experienceBonus,
                         int jumpsPerFood, int maxAirJumps, boolean wingEnabled) {
    public static final int AUTO = -2;
    public static final int HIDDEN = -1;
    public static final int COUNT = 21;
    public static final LovinState OFF = new LovinState(false, false, 0, 0, 0, 0,
            AUTO, 0L, 24, 100, 100, 0, 0, 0, 0, 0, false);

    public record Wing(int entityId, UUID owner, boolean visible) {
        Wing(ServerPlayer player, boolean visible) {
            this(player.getId(), player.getUUID(), visible);
        }
    }

    public int fedCount() {
        return Integer.bitCount(fed & LovinFood.ALL);
    }

    public int airJumps() {
        return Math.min(maxAirJumps, fedCount() * jumpsPerFood);
    }

    public boolean awake() {
        return (fed & LovinFood.ALL) == LovinFood.ALL;
    }

    public int shown() {
        if (choice == HIDDEN) return HIDDEN;
        if (choice >= 0 && selectable(choice, unlocked)) return choice;
        return 31 - Integer.numberOfLeadingZeros(unlocked);
    }

    public static boolean selectable(int choice, int unlocked) {
        return choice == AUTO || choice == HIDDEN
                || (choice >= 0 && choice < COUNT && (unlocked & (1 << choice)) != 0);
    }

    void encode(FriendlyByteBuf buf) {
        buf.writeBoolean(active);
        if (!active) return;
        buf.writeBoolean(wearing);
        buf.writeVarInt(fed).writeVarInt(availableFoods).writeVarInt(unlocked).writeVarInt(availableTitles);
        buf.writeByte(choice);
        buf.writeVarLong(ticks).writeVarInt(hoursRequired).writeVarInt(booksRequired).writeVarInt(deathsRequired);
        buf.writeVarInt(looting).writeDouble(luck).writeDouble(experienceBonus);
        buf.writeVarInt(jumpsPerFood).writeVarInt(maxAirJumps);
        buf.writeBoolean(wingEnabled);
    }

    static LovinState decode(FriendlyByteBuf buf) {
        if (!buf.readBoolean()) return OFF;
        return new LovinState(true, buf.readBoolean(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                buf.readVarInt(), buf.readByte(), buf.readVarLong(), buf.readVarInt(), buf.readVarInt(),
                buf.readVarInt(), buf.readVarInt(), buf.readDouble(), buf.readDouble(),
                buf.readVarInt(), buf.readVarInt(), buf.readBoolean());
    }
}
