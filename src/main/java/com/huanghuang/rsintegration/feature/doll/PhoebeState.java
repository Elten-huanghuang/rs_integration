package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.config.PhoebeSettings;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.stream.IntStream;

/** 只发给本人。未解密的目标仅参与总数，客户端与服务端共用同一套结算。 */
public record PhoebeState(boolean wearing, int unlocked, int choice, int biomes, int structures,
                          Rules rules, List<ResourceLocation> knownBiomes, List<ResourceLocation> knownStructures) {
    public static final int AUTO = -2, HIDDEN = -1, COUNT = 12;

    public record Rules(double speedRate, double speedCap, double luckRate, double luckCap,
                        int biomeThreshold, int looting, int structureThreshold, int slots, List<Integer> milestones) {
        static Rules read(PhoebeSettings s) {
            return new Rules(s.speed.get() ? s.speedPerBiome.get() : 0, s.speedCap.get(),
                    s.luck.get() ? s.luckPerStructure.get() : 0, s.luckCap.get(),
                    s.biomeThreshold.get(), s.looting.get() ? s.lootingBonus.get() : 0,
                    s.structureThreshold.get(), s.slots.get() ? s.slotBonus.get() : 0,
                    s.milestones.stream().map(value -> value.get()).toList());
        }

        void encode(FriendlyByteBuf buf) {
            buf.writeDouble(speedRate).writeDouble(speedCap).writeDouble(luckRate).writeDouble(luckCap);
            buf.writeVarInt(biomeThreshold).writeVarInt(looting).writeVarInt(structureThreshold).writeVarInt(slots);
            milestones.forEach(buf::writeVarInt);
        }

        static Rules decode(FriendlyByteBuf buf) {
            return new Rules(buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                    buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                    IntStream.range(0, 8).mapToObj(i -> buf.readVarInt()).toList());
        }
    }

    private static double limit(double value, double cap) { return cap > 0 ? Math.min(value, cap) : value; }
    public double speed() { return limit(biomes * rules.speedRate(), rules.speedCap()); }
    public double luck() { return limit(structures * rules.luckRate(), rules.luckCap()); }
    public int looting() { return biomes > rules.biomeThreshold() ? rules.looting() : 0; }
    public int slots() { return structures > rules.structureThreshold() ? rules.slots() : 0; }
    public boolean available(int index) { return index >= 0 && index < COUNT && (unlocked & (1 << index)) != 0; }
    public int shown() {
        if (!wearing || choice == HIDDEN) return HIDDEN;
        return available(choice) ? choice : 31 - Integer.numberOfLeadingZeros(unlocked);
    }

    void encode(FriendlyByteBuf buf) {
        buf.writeBoolean(wearing);
        buf.writeVarInt(unlocked).writeByte(choice);
        buf.writeVarInt(biomes).writeVarInt(structures);
        rules.encode(buf);
        buf.writeCollection(knownBiomes, FriendlyByteBuf::writeResourceLocation);
        buf.writeCollection(knownStructures, FriendlyByteBuf::writeResourceLocation);
    }

    static PhoebeState decode(FriendlyByteBuf buf) {
        return new PhoebeState(buf.readBoolean(), buf.readVarInt(), buf.readByte(), buf.readVarInt(), buf.readVarInt(),
                Rules.decode(buf), buf.readList(FriendlyByteBuf::readResourceLocation),
                buf.readList(FriendlyByteBuf::readResourceLocation));
    }
}
