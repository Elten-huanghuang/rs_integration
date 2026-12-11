package com.huanghuang.rsintegration.client.gui.style;
import com.huanghuang.rsintegration.feature.uibackground.client.UiBackgroundTemplate;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.huanghuang.rsintegration.core.RsiCore;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * 负责管理自定义背景模板（共享模板库 JSON 读写）、分界面独立绑定状态、图片目录复制及纹理缓存。
 */
public final class UiBackgroundStore {
    public static final int MAX_TEXTURE_SIDE = 2048;
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String STATE_FILE = "_state.json";

    public record LoadedTexture(ResourceLocation location, int width, int height) {}

    private record TargetBinding(String templateId, boolean enabled) {}

    private record StoreState(
            @Nullable Map<String, TargetBinding> bindings,
            @Nullable String activeId,
            boolean enabled
    ) {}

    @Nullable
    private static UiBackgroundStore instance;

    private final Path templatesDir;
    private final Path imagesDir;
    private final Map<String, UiBackgroundTemplate> templates = new LinkedHashMap<>();
    private final Map<UiBackgroundTarget, TargetBinding> bindings = new EnumMap<>(UiBackgroundTarget.class);
    private final Map<String, CachedTexture> textureCache = new HashMap<>();
    private boolean loaded;
    @Nullable private UiBackgroundTarget previewTarget;
    @Nullable private UiBackgroundTemplate previewTemplate;
    @Nullable private Boolean previewEnabled;

    private static final class CachedTexture {
        @Nullable public DynamicTexture texture;        @Nullable public ResourceLocation location;        public int width;        public int height;        public long modifiedMillis;        public boolean failed;    }

    public UiBackgroundStore(Path templatesDir, Path imagesDir) {        this.templatesDir = Objects.requireNonNull(templatesDir);
        this.imagesDir = Objects.requireNonNull(imagesDir);
    }

    public static synchronized UiBackgroundStore instance() {
        if (instance == null) {
            Path configDir = FMLPaths.CONFIGDIR.get();
            Path base = (configDir != null ? configDir : Path.of("config")).resolve(RsiCore.MOD_ID);
            instance = new UiBackgroundStore(
                    base.resolve("background_templates"),
                    base.resolve("backgrounds"));
        }
        return instance;
    }

    public synchronized void ensureLoaded() {
        if (loaded) return;
        reload();
    }

    public synchronized void reload() {
        templates.clear();
        bindings.clear();
        loaded = true;
        try {
            Files.createDirectories(templatesDir);
            Files.createDirectories(imagesDir);
        } catch (IOException failure) {
            LOGGER.warn("[RSI] 无法创建自定义背景目录", failure);
            return;
        }
        StoreState state = readState();
        List<UiBackgroundTemplate> list = new ArrayList<>();
        try (Stream<Path> stream = Files.list(templatesDir)) {
            stream.filter(Files::isRegularFile)
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.endsWith(".json") && !name.equalsIgnoreCase(STATE_FILE);
                    })
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .forEach(path -> {
                        UiBackgroundTemplate template = readTemplate(path);
                        if (template != null && !template.id().isEmpty()) {
                            list.add(template);
                        }
                    });
        } catch (IOException failure) {
            LOGGER.warn("[RSI] 读取背景模板列表失败", failure);
        }
        for (UiBackgroundTemplate template : list) {
            templates.put(template.id(), template);
        }
        if (state != null && state.bindings() != null) {
            for (UiBackgroundTarget target : UiBackgroundTarget.values()) {
                TargetBinding raw = state.bindings().get(target.name());
                if (raw == null && target == UiBackgroundTarget.CONTROL_CENTER) {
                    // 兼容此前拆分的控制中心三键（MONITOR / PLANS / MACHINES）
                    for (String legacyKey : List.of("MONITOR", "PLANS", "MACHINES")) {
                        TargetBinding candidate = state.bindings().get(legacyKey);
                        if (candidate != null) {
                            raw = candidate;
                            if (candidate.enabled()) break;
                        }
                    }
                }
                if (raw != null && raw.templateId() != null && templates.containsKey(raw.templateId())) {
                    bindings.put(target, new TargetBinding(raw.templateId(), raw.enabled()));
                }
            }
        } else if (state != null && state.activeId() != null && templates.containsKey(state.activeId())) {
            // 兼容旧版单一配置：仅迁移到递归合成界面，其他界面保持默认独立关闭
            bindings.put(UiBackgroundTarget.PLAN, new TargetBinding(state.activeId(), state.enabled()));
        }
    }

    public synchronized List<UiBackgroundTemplate> templates() {
        ensureLoaded();
        return List.copyOf(templates.values());
    }

    public synchronized boolean isEnabled(UiBackgroundTarget target) {
        ensureLoaded();
        if (previewTarget == target && previewEnabled != null) {
            return previewEnabled && activeTemplate(target) != null;
        }
        TargetBinding binding = bindings.get(target);
        return binding != null && binding.enabled() && savedActiveTemplate(target) != null;
    }

    public synchronized boolean isSavedEnabled(UiBackgroundTarget target) {
        ensureLoaded();
        TargetBinding binding = bindings.get(target);
        return binding != null && binding.enabled();
    }

    public synchronized void setEnabled(UiBackgroundTarget target, boolean enabled) {
        ensureLoaded();
        TargetBinding current = bindings.get(target);
        if (current == null) {
            if (templates.isEmpty()) return;
            String firstId = templates.keySet().iterator().next();
            bindings.put(target, new TargetBinding(firstId, enabled));
        } else {
            bindings.put(target, new TargetBinding(current.templateId(), enabled));
        }
        saveState();
    }

    @Nullable
    public synchronized UiBackgroundTemplate activeTemplate(UiBackgroundTarget target) {
        ensureLoaded();
        if (previewTarget == target && previewTemplate != null) return previewTemplate;
        return savedActiveTemplate(target);
    }

    @Nullable
    public synchronized UiBackgroundTemplate savedActiveTemplate(UiBackgroundTarget target) {
        ensureLoaded();
        TargetBinding binding = bindings.get(target);
        if (binding == null || binding.templateId().isEmpty()) return null;
        return templates.get(binding.templateId());
    }

    public synchronized void setPreview(UiBackgroundTarget target,
                                        @Nullable UiBackgroundTemplate template,
                                        @Nullable Boolean enabledOverride) {
        this.previewTarget = target;
        this.previewTemplate = template;
        this.previewEnabled = enabledOverride;
    }

    public synchronized void clearPreview() {
        this.previewTarget = null;
        this.previewTemplate = null;
        this.previewEnabled = null;
    }

    public synchronized void selectTemplate(UiBackgroundTarget target, @Nullable String id) {
        ensureLoaded();
        if (id == null || !templates.containsKey(id)) return;
        bindings.put(target, new TargetBinding(id, true));
        saveState();
    }

    public synchronized UiBackgroundTemplate createTemplate(UiBackgroundTarget target, @Nullable String preferredName) {
        ensureLoaded();
        int seq = 1;
        while (templates.containsKey("template_" + seq)) {
            seq++;
        }
        String id = "template_" + seq;
        String name = (preferredName == null || preferredName.isBlank())
                ? "模板 " + seq
                : preferredName.trim();
        UiBackgroundTemplate created = UiBackgroundTemplate.createDefault(id, name);
        saveTemplate(created);
        bindings.put(target, new TargetBinding(id, true));
        saveState();
        return created;
    }

    public synchronized UiBackgroundTemplate saveAsTemplate(UiBackgroundTarget target,
                                                          UiBackgroundTemplate source,
                                                          @Nullable String newName) {
        ensureLoaded();
        int seq = 1;
        while (templates.containsKey("template_" + seq)) {
            seq++;
        }
        String id = "template_" + seq;
        String name = (newName == null || newName.isBlank())
                ? source.name() + " 副本"
                : newName.trim();
        UiBackgroundTemplate copy = new UiBackgroundTemplate(
                id, name, source.imageFile(), source.scope(), source.fitMode(),
                source.scale(), source.offsetX(), source.offsetY(),
                source.imageAlpha(), source.scrimAlpha());
        saveTemplate(copy);
        bindings.put(target, new TargetBinding(id, true));
        saveState();
        return copy;
    }

    public synchronized void saveTemplate(UiBackgroundTemplate template) {
        ensureLoaded();
        if (template.id().isEmpty()) return;
        templates.put(template.id(), template);
        writeTemplate(template);
    }

    public synchronized void deleteTemplate(String id) {
        ensureLoaded();
        if (id == null || !templates.containsKey(id)) return;
        templates.remove(id);
        try {
            Files.deleteIfExists(templatesDir.resolve(safeId(id) + ".json"));
        } catch (IOException failure) {
            LOGGER.warn("[RSI] 删除背景模板失败: {}", id, failure);
        }
        boolean changed = false;
        for (UiBackgroundTarget target : UiBackgroundTarget.values()) {
            TargetBinding binding = bindings.get(target);
            if (binding != null && id.equals(binding.templateId())) {
                bindings.remove(target);
                changed = true;
            }
        }
        if (changed) saveState();
    }

    /**
     * 将玩家选中的静态 PNG/JPG 文件复制到 mod 专属图片目录，并返回安全的相对文件名。
     */
    @Nullable
    public synchronized String importImage(Path sourcePath) throws IOException {
        ensureLoaded();
        if (sourcePath == null || !Files.isRegularFile(sourcePath)) {
            throw new IOException("图片文件不存在");
        }
        String rawName = sourcePath.getFileName().toString();
        String lower = rawName.toLowerCase(Locale.ROOT);
        String ext;
        if (lower.endsWith(".png")) ext = ".png";
        else if (lower.endsWith(".jpg")) ext = ".jpg";
        else if (lower.endsWith(".jpeg")) ext = ".jpeg";
        else throw new IOException("仅支持 PNG 或 JPG 图片");

        // 预先校验图片可解码，避免把损坏或不支持的文件引入模板。
        try (NativeImage probe = decodeImage(sourcePath)) {
            if (probe.getWidth() <= 0 || probe.getHeight() <= 0) {
                throw new IOException("无效图片尺寸");
            }
        }

        Files.createDirectories(imagesDir);
        String base = rawName.substring(0, rawName.length() - ext.length())
                .replaceAll("[^a-zA-Z0-9_\\-\\u4e00-\\u9fa5]+", "_");
        if (base.isBlank()) base = "bg";
        Path target = imagesDir.resolve(base + ext);
        if (Files.exists(target) && !isSameFileQuietly(sourcePath, target)) {
            int suffix = 2;
            while (Files.exists(imagesDir.resolve(base + "_" + suffix + ext))) {
                suffix++;
            }
            target = imagesDir.resolve(base + "_" + suffix + ext);
        }
        if (!isSameFileQuietly(sourcePath, target)) {
            Files.copy(sourcePath, target, StandardCopyOption.REPLACE_EXISTING);
        }
        String fileName = target.getFileName().toString();
        evictTexture(fileName);
        return fileName;
    }

    public Path imagesDirectory() {
        ensureLoaded();
        return imagesDir;
    }

    @Nullable
    public synchronized Path resolveImagePath(@Nullable String imageFile) {
        if (imageFile == null || imageFile.isBlank()) return null;
        String fileName = Path.of(imageFile).getFileName().toString();
        Path resolved = imagesDir.resolve(fileName).normalize();
        if (!resolved.startsWith(imagesDir.normalize())) return null;
        return resolved;
    }

    /**
     * 判断指定界面与范围当前是否有可实际绘制的自定义背景（用于决定窗体底板是否退让透明度）。
     */
    public synchronized boolean hasActiveBackground(UiBackgroundTarget target, UiBackgroundTemplate.Scope scope) {
        if (!isEnabled(target)) return false;
        UiBackgroundTemplate current = activeTemplate(target);
        if (current == null || current.scope() != scope || !current.hasImage()
                || current.imageAlpha() <= 0.005f) {
            return false;
        }
        Path resolved = resolveImagePath(current.imageFile());
        return resolved != null && Files.isRegularFile(resolved);
    }

    public synchronized boolean hasAnyActiveBackground(UiBackgroundTarget target) {
        return hasActiveBackground(target, UiBackgroundTemplate.Scope.FRAME)
                || hasActiveBackground(target, UiBackgroundTemplate.Scope.FULLSCREEN);
    }

    @Nullable
    public synchronized LoadedTexture textureFor(@Nullable UiBackgroundTemplate template) {
        if (template == null || !template.hasImage()) return null;
        Path path = resolveImagePath(template.imageFile());
        if (path == null || !Files.isRegularFile(path)) return null;
        String key = path.getFileName().toString();
        long modified = readModifiedMillis(path);
        CachedTexture cached = textureCache.get(key);
        if (cached != null && cached.modifiedMillis == modified) {
            if (cached.failed || cached.location == null) return null;
            return new LoadedTexture(cached.location, cached.width, cached.height);
        }
        closeEntry(cached);
        CachedTexture next = new CachedTexture();
        next.modifiedMillis = modified;
        if (!RenderSystem.isOnRenderThread()) return null;
        try {
            NativeImage image = decodeImage(path);
            DynamicTexture dynamic = new DynamicTexture(image);
            ResourceLocation location = Minecraft.getInstance().getTextureManager()
                    .register("rsi_bg_" + safeSlug(key), dynamic);
            next.texture = dynamic;
            next.location = location;
            next.width = image.getWidth();
            next.height = image.getHeight();
        } catch (Exception failure) {
            next.failed = true;
            LOGGER.warn("[RSI] 加载自定义背景图片失败: {}", path, failure);
        }
        textureCache.put(key, next);
        return next.location == null ? null : new LoadedTexture(next.location, next.width, next.height);
    }

    public synchronized void clearTextures() {
        for (CachedTexture cached : textureCache.values()) {
            closeEntry(cached);
        }
        textureCache.clear();
    }

    private synchronized void evictTexture(String key) {
        closeEntry(textureCache.remove(key));
    }

    private static void closeEntry(@Nullable CachedTexture cached) {
        if (cached != null && cached.texture != null) {
            DynamicTexture tex = cached.texture;
            if (RenderSystem.isOnRenderThread()) tex.close();
            else RenderSystem.recordRenderCall(tex::close);
        }
    }

    public static NativeImage decodeImage(Path path) throws IOException {        String lower = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) {
            try (InputStream stream = Files.newInputStream(path)) {
                NativeImage image = NativeImage.read(stream);
                if (image.getWidth() <= MAX_TEXTURE_SIDE && image.getHeight() <= MAX_TEXTURE_SIDE) {
                    return image;
                }
                image.close();
            } catch (IOException ignored) {
                // 回退到 ImageIO 解码非标准 PNG。
            }
        }
        BufferedImage buffered;
        try (InputStream stream = Files.newInputStream(path)) {
            buffered = ImageIO.read(stream);
        }
        if (buffered == null || buffered.getWidth() <= 0 || buffered.getHeight() <= 0) {
            throw new IOException("无法解码图片文件: " + path.getFileName());
        }
        BufferedImage scaled = scaleIfTooLarge(buffered);
        int width = scaled.getWidth();
        int height = scaled.getHeight();
        NativeImage out = new NativeImage(width, height, true);
        int[] pixels = scaled.getRGB(0, 0, width, height, null, 0, width);
        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 0; x < width; x++) {
                int argb = pixels[row + x];
                int a = (argb >>> 24) & 0xFF;
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                out.setPixelRGBA(x, y, (a << 24) | (b << 16) | (g << 8) | r);
            }
        }
        return out;
    }

    private static BufferedImage scaleIfTooLarge(BufferedImage source) {
        int width = source.getWidth();
        int height = source.getHeight();
        int longest = Math.max(width, height);
        if (longest <= MAX_TEXTURE_SIDE) return source;
        double ratio = (double) MAX_TEXTURE_SIDE / longest;
        int targetW = Math.max(1, (int) Math.round(width * ratio));
        int targetH = Math.max(1, (int) Math.round(height * ratio));
        BufferedImage resized = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2d = resized.createGraphics();
        try {
            g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2d.drawImage(source, 0, 0, targetW, targetH, null);
        } finally {
            g2d.dispose();
        }
        return resized;
    }

    @Nullable
    private StoreState readState() {
        Path path = templatesDir.resolve(STATE_FILE);
        if (!Files.isRegularFile(path)) return null;
        try {
            String json = Files.readString(path, StandardCharsets.UTF_8);
            return GSON.fromJson(json, StoreState.class);
        } catch (IOException | JsonParseException failure) {
            LOGGER.warn("[RSI] 读取背景模板状态失败", failure);
            return null;
        }
    }

    private void saveState() {
        try {
            Files.createDirectories(templatesDir);
            Map<String, TargetBinding> persisted = new LinkedHashMap<>();
            for (UiBackgroundTarget target : UiBackgroundTarget.values()) {
                TargetBinding binding = bindings.get(target);
                if (binding != null) {
                    persisted.put(target.name(), binding);
                }
            }
            Files.writeString(templatesDir.resolve(STATE_FILE),
                    GSON.toJson(new StoreState(persisted, null, false)), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            LOGGER.warn("[RSI] 保存背景模板状态失败", failure);
        }
    }

    @Nullable
    private UiBackgroundTemplate readTemplate(Path path) {
        try {
            String json = Files.readString(path, StandardCharsets.UTF_8);
            UiBackgroundTemplate raw = GSON.fromJson(json, UiBackgroundTemplate.class);
            if (raw == null) return null;
            String id = raw.id().isEmpty()
                    ? path.getFileName().toString().replaceFirst("\\.json$", "")
                    : raw.id();
            return new UiBackgroundTemplate(
                    safeId(id), raw.name(), raw.imageFile(), raw.scope(), raw.fitMode(),
                    raw.scale(), raw.offsetX(), raw.offsetY(), raw.imageAlpha(), raw.scrimAlpha());
        } catch (IOException | JsonParseException failure) {
            LOGGER.warn("[RSI] 读取背景模板失败: {}", path.getFileName(), failure);
            return null;
        }
    }

    private void writeTemplate(UiBackgroundTemplate template) {
        try {
            Files.createDirectories(templatesDir);
            Path path = templatesDir.resolve(safeId(template.id()) + ".json");
            Files.writeString(path, GSON.toJson(template), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            LOGGER.warn("[RSI] 保存背景模板失败: {}", template.id(), failure);
        }
    }

    private static String safeId(String id) {
        String clean = id.replaceAll("[^a-zA-Z0-9_\\-]", "_");
        return clean.isEmpty() ? "template" : clean;
    }

    private static String safeSlug(String name) {
        String clean = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        return clean.isEmpty() ? "image" : clean;
    }

    private static long readModifiedMillis(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException ignored) {
            return 0L;
        }
    }

    private static boolean isSameFileQuietly(Path a, Path b) {
        try {
            return Files.isSameFile(a, b);
        } catch (IOException ignored) {
            return false;
        }
    }
}
