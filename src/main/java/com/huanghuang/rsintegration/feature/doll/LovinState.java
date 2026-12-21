package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.UUID;

/** Owner-only view of progress and effective server settings. */
public record LovinState(boolean active, boolean wearing, int fed, int availableFoods,
                         int unlocked, int availableTitles, int choice, long ticks,
                         int hoursRequired, int booksRequired, int deathsRequired,
                         int looting, double luck, double experienceBonus,
                         List<ResourceLocation> immunities, boolean wingEnabled) {
    public static final int AUTO = -2;
    public static final int HIDDEN = -1;
    public static final int COUNT = 21;
    public static final LovinState OFF = new LovinState(false, false, 0, 0, 0, 0,
            AUTO, 0L, 24, 100, 100, 0, 0, 0, List.of(), false);

    public record Wing(int entityId, UUID owner, boolean visible) {
        Wing(ServerPlayer player, boolean visible) {
            this(player.getId(), player.getUUID(), visible);
        }
    }

    public LovinState {
        immunities = List.copyOf(immunities);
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
        buf.writeCollection(immunities, FriendlyByteBuf::writeResourceLocation);
        buf.writeBoolean(wingEnabled);
    }

    static LovinState decode(FriendlyByteBuf buf) {
        if (!buf.readBoolean()) return OFF;
        return new LovinState(true, buf.readBoolean(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                buf.readVarInt(), buf.readByte(), buf.readVarLong(), buf.readVarInt(), buf.readVarInt(),
                buf.readVarInt(), buf.readVarInt(), buf.readDouble(), buf.readDouble(),
                buf.readList(FriendlyByteBuf::readResourceLocation), buf.readBoolean());
    }
}
