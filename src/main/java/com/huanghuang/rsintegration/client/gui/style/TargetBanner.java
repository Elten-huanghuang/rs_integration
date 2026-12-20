package com.huanghuang.rsintegration.client.gui.style;

import com.google.gson.Gson;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundStore.LoadedTexture;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.feature.uibackground.client.UiBackgroundTemplate;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.math.Axis;
import com.mojang.logging.LogUtils;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.EnumMap;
import java.util.Locale;

/** Independent client-side banner preferences. Resolve images on first use, never in the steady frame path. */
public final class TargetBanner {
    public enum Mode { AUTO, PLAIN, GRADIENT, PICTURE }
    public record Style(Mode mode, int art, String custom, int shade, int crop) {
        public Style {
            if (mode == null) mode = Mode.AUTO;
            custom = custom == null ? "" : custom;
            art = Mth.clamp(art, 0, custom.isBlank() ? 3 : 4);
            shade = Mth.clamp(shade, 0, 90);
            crop = Mth.clamp(crop, 0, 100);
        }
    }
    public static final Style DEFAULT = new Style(Mode.AUTO, 0, "", 32, 50);
    private static final EnumMap<UiBackgroundTarget, TargetBanner> CACHE = new EnumMap<>(UiBackgroundTarget.class);
    private static final Gson JSON = new Gson();
    private static final LoadedTexture[] BUILTIN = {
            art("plan/moon_banner", 816, 176),
            art("disk_tooltip/water_disk_story", 384, 216),
            art("disk_tooltip/lava_disk_story", 384, 216),
            art("disk_tooltip/kk_doll_story", 384, 216)
    };
    private final Path file;
    private Style saved = DEFAULT;
    private long textureRevision;
    private String imageKey;
    private LoadedTexture image;

    private static LoadedTexture art(String name, int w, int h) {
        return new LoadedTexture(ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "textures/gui/" + name + ".png"), w, h);
    }

    public static TargetBanner forTarget(UiBackgroundTarget target) {
        TargetBanner result = CACHE.get(target);
        if (result == null) {
            result = new TargetBanner(target);
            CACHE.put(target, result);
        }
        return result;
    }

    private TargetBanner(UiBackgroundTarget target) {
        file = UiBackgroundStore.instance().imagesDirectory().resolveSibling("banner_" + target.name().toLowerCase(Locale.ROOT) + ".json");
        try {
            if (Files.isRegularFile(file)) {
                Style found = JSON.fromJson(Files.readString(file), Style.class);
                if (found != null) saved = found;
            }
        } catch (IOException | RuntimeException e) {
            LogUtils.getLogger().warn("Failed to read banner {}", file, e);
        }
    }

    public Style saved() { return saved; }

    public void save(Style s) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, JSON.toJson(s));
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        saved = s;
    }

    public void invalidate() { imageKey = null; image = null; }

    private LoadedTexture texture(Style s) {
        if (s.art < BUILTIN.length) return BUILTIN[s.art];
        var store = UiBackgroundStore.instance();
        if (textureRevision != store.textureRevision() || !s.custom.equals(imageKey)) {
            textureRevision = store.textureRevision();
            imageKey = s.custom;
            image = null;
            try {
                image = store.textureFor(
                        UiBackgroundTemplate.createDefault("", "banner").withImageFile(imageKey));
            } catch (RuntimeException failure) {
                LogUtils.getLogger().warn("Failed to load banner image", failure);
            }
        }
        return image;
    }

    public void draw(GuiGraphics g, int x, int y, int w, int h, Style style) {
        if (w <= 0 || h <= 0) return;
        switch (style.mode) {
            case PLAIN -> g.fill(x, y, x + w, y + h, tone(.22f));
            case GRADIENT -> g.fillGradient(x, y, x + w, y + h, tone(.48f), tone(.07f));
            case PICTURE, AUTO -> {
                if (style.mode == Mode.AUTO && CraftingUiTheme.current() != CraftingUiTheme.MOONLIGHT) {
                    g.fillGradient(x, y, x + w, y + h, tone(.36f), tone(.10f));
                    return;
                }
                LoadedTexture art = style.mode == Mode.AUTO ? BUILTIN[0] : texture(style);
                if (art == null) art = BUILTIN[0];
                drawImage(g, x, y, w, h, art, style.crop);
                if (style.mode == Mode.PICTURE) {
                    // Horizontal veil keeps the white title readable even on a bright imported photo.
                    int alpha = 255 * style.shade / 100;
                    int tint = CraftingUiTheme.blend(tone(.08f), 0xFF000000, 80) & 0xFFFFFF;
                    g.pose().pushPose();
                    g.pose().translate(x, y + h, 0);
                    g.pose().mulPose(Axis.ZN.rotationDegrees(90));
                    g.fillGradient(0, 0, h, w, (Math.max(205, alpha) << 24) | tint, (alpha << 24) | tint);
                    g.pose().popPose();
                }
            }
        }
    }

    // The title is white even with light palettes. Limit the luminance, retaining the hue.
    private static int tone(float amount) {
        int rgb = CraftingUiTheme.blend(Color.PANEL.value(), Color.ACCENT.value(), Math.round(amount * 100));
        int light = ((rgb >> 16 & 255) * 3 + (rgb >> 8 & 255) * 6 + (rgb & 255)) / 10;
        int limit = Math.round(54 + 74 * amount);
        return 0xFF000000 | (light <= limit ? rgb : CraftingUiTheme.blend(rgb, 0xFF000000, 100 - limit * 100 / light));
    }

    public static void thumbnail(GuiGraphics g, int x, int y, int w, int h, int index) {
        drawImage(g, x, y, w, h, BUILTIN[index], 50);
    }

    private static void drawImage(GuiGraphics g, int x, int y, int w, int h, LoadedTexture art, int crop) {
        int tw = art.width(), th = art.height();
        float ratio = Math.min((float) tw / w, (float) th / h);
        int sw = Math.max(1, Math.round(w * ratio)), sh = Math.max(1, Math.round(h * ratio));
        float u = art == BUILTIN[0] ? tw - sw : (tw - sw) * .5f;
        g.flush();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        try {
            g.blit(art.location(), x, y, w, h, u, (th - sh) * crop * .01f, sw, sh, tw, th);
        } finally {
            RenderSystem.disableBlend();
        }
    }
}
