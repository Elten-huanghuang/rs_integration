package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.LiteralContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.FastColor;

import java.util.List;

/** 选择与解锁分开保存；持久化用稳定的名称和位标志，不依赖枚举顺序。 */
public enum DollTitle {
    AUTO("auto", 0, 0xffdb8a), HIDDEN("hidden", 0, 0xffdb8a),
    FAMILY("family", 1, 0xeac68a), TRAVELER("traveler", 2, 0xffae53),
    WATCH("watch", 4, 0x7de1da), COLLECTOR("collector", 8, 0xfa9997),
    LEADER("leader", 16, 0xffd448);

    public static final List<DollTitle> TIERS = List.of(FAMILY, TRAVELER, WATCH, COLLECTOR, LEADER);
    public static final String KEY = "doll.rs_integration.title.";
    private static final String CHOICE = RsiCore.MOD_ID + ":doll_title";
    static final String STYLES = RsiCore.MOD_ID + ":doll_styles";
    static final String NOTIFIED = RsiCore.MOD_ID + ":doll_title_notified";
    private static final int ALL_STYLES = (1 << DollDisplayStyle.values().length) - 1;
    private final String id;
    final int bit;
    public final int accent;
    private final ResourceLocation font;

    DollTitle(String id, int bit, int accent) {
        this.id = id;
        this.bit = bit;
        this.accent = accent;
        this.font = ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "doll_title/" + id);
    }

    public String key() {
        return KEY + id;
    }

    ResourceLocation advancementId() {
        return ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "doll/" + id);
    }

    public Component label() {
        if (bit == 0) return Component.translatable(key());
        return Component.translatable(key()).withStyle(s -> s.withFont(font).withColor(0xffffff)
                .withBold(false).withItalic(false).withObfuscated(false));
    }

    public boolean available(int mask) {
        return bit == 0 || (mask & bit) != 0;
    }

    static int unlocks(boolean elytra, boolean vision, int styles) {
        int mask = FAMILY.bit | (elytra ? TRAVELER.bit : 0)
                | (vision ? WATCH.bit : 0) | ((styles & ALL_STYLES) == ALL_STYLES ? COLLECTOR.bit : 0);
        return elytra && vision && COLLECTOR.available(mask) ? mask | LEADER.bit : mask;
    }

    public DollTitle resolve(int mask) {
        if (this != AUTO && available(mask)) return this;
        for (int i = TIERS.size() - 1; i >= 0; i--) {
            if (TIERS.get(i).available(mask)) return TIERS.get(i);
        }
        return HIDDEN;
    }

    static DollTitle choice(CompoundTag saved) {
        String id = saved.getString(CHOICE);
        if (id.isEmpty()) return AUTO;
        for (DollTitle title : values()) if (title.id.equals(id)) return title;
        return AUTO;
    }

    boolean select(CompoundTag saved, int mask) {
        if (!available(mask)) return false;
        if (this == AUTO) saved.remove(CHOICE);
        else saved.putString(CHOICE, id);
        return true;
    }

    static CompoundTag saved(ServerPlayer player) {
        CompoundTag data = player.getPersistentData();
        if (!data.contains(ServerPlayer.PERSISTED_NBT_TAG, CompoundTag.TAG_COMPOUND)) {
            data.put(ServerPlayer.PERSISTED_NBT_TAG, new CompoundTag());
        }
        return data.getCompound(ServerPlayer.PERSISTED_NBT_TAG);
    }

    /** 原版会在显示名外再包队伍和交互组件，只识别本模组的五种头衔。 */
    public static DollTitle displayedIn(Component name) {
        if (name.getContents() instanceof TranslatableContents tr) {
            for (DollTitle tier : TIERS) {
                if (tier.key().equals(tr.getKey()) && tier.font.equals(name.getStyle().getFont())) return tier;
            }
        }
        for (Component child : name.getSiblings()) {
            DollTitle tier = displayedIn(child);
            if (tier != HIDDEN) return tier;
        }
        return HIDDEN;
    }

    public Component prefix(Component name, String username) {
        if (bit == 0 || displayedIn(name) != HIDDEN) return name;
        Component styled = tintName(name, username, accent);
        if (styled == name) styled = name.copy().withStyle(s -> s.withColor(accent));
        return Component.empty().append(label()).append(" ").append(styled);
    }

    // 只给名字本身做渐变，保留队伍前后缀、点击、悬停以及原字体。
    static Component tintName(Component part, String username, int accent) {
        if (part.getContents() instanceof LiteralContents text && text.text().equals(username)
                && !username.isEmpty()) {
            MutableComponent result = Component.empty().setStyle(part.getStyle());
            int count = username.codePointCount(0, username.length());
            for (int i = 0, offset = 0; i < count; i++) {
                int next = username.offsetByCodePoints(offset, 1);
                float t = count == 1 ? 0 : (float) i / (count - 1);
                int color = FastColor.ARGB32.lerp(t * 0.72f, accent, 0xfff9e6);
                result.append(Component.literal(username.substring(offset, next)).withStyle(s -> s.withColor(color)));
                offset = next;
            }
            part.getSiblings().forEach(result::append);
            return result;
        }
        for (int i = 0; i < part.getSiblings().size(); i++) {
            Component child = part.getSiblings().get(i);
            Component tinted = tintName(child, username, accent);
            if (tinted != child) {
                MutableComponent copy = part.copy();
                copy.getSiblings().set(i, tinted);
                return copy;
            }
        }
        return part;
    }

    public MutableComponent chatName(Component sender) {
        return chatName(sender, accent);
    }

    static MutableComponent chatName(Component sender, int accent) {
        return Component.empty().append(Component.literal("<").withStyle(s -> s.withColor(accent)))
                .append(sender).append(Component.literal(">").withStyle(s -> s.withColor(accent)));
    }
}
