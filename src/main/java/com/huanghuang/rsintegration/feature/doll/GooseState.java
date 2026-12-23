package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.network.FriendlyByteBuf;

/** Owner-only snapshot of Goose collection and title state. */
public record GooseState(boolean active, boolean wearing, int collected, int total,
                         int unlocked, int choice, double healthPerModel,
                         double luckPerModel, double dropChance, double awakeningRatio) {
    public static final int AUTO = -2, HIDDEN = -1, TITLE_COUNT = 22;
    public static final GooseState OFF = new GooseState(false, false, 0, 0, 0, AUTO, 0, 0, 0, 0.5);

    public boolean awake() { return active && total > 0 && collected >= (int) Math.ceil(total * awakeningRatio); }
    public boolean complete() { return active && total > 0 && collected >= total; }
    public static boolean selectable(int choice, int unlocked) {
        return choice == AUTO || choice == HIDDEN || (choice >= 0 && choice < TITLE_COUNT && (unlocked & (1 << choice)) != 0);
    }
    public int shown() {
        if (!wearing || choice == HIDDEN) return HIDDEN;
        int valid = unlocked & ((1 << TITLE_COUNT) - 1);
        if (choice >= 0 && choice < TITLE_COUNT && (valid & (1 << choice)) != 0) return choice;
        return valid == 0 ? HIDDEN : 31 - Integer.numberOfLeadingZeros(valid);
    }
    void encode(FriendlyByteBuf b) {
        b.writeBoolean(active);
        if (!active) return;
        b.writeBoolean(wearing);
        b.writeVarInt(collected);
        b.writeVarInt(total);
        b.writeVarInt(unlocked);
        b.writeByte(choice);
        b.writeDouble(healthPerModel);
        b.writeDouble(luckPerModel);
        b.writeDouble(dropChance);
        b.writeDouble(awakeningRatio);
    }
    static GooseState decode(FriendlyByteBuf b) {
        if (!b.readBoolean()) return OFF;
        return new GooseState(true, b.readBoolean(), b.readVarInt(), b.readVarInt(), b.readVarInt(),
                b.readByte(), b.readDouble(), b.readDouble(), b.readDouble(), b.readDouble());
    }
}
