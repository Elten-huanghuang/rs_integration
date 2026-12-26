package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.client.gui.style.ListScrollBar;
import com.huanghuang.rsintegration.client.gui.style.ListScrollState;
import com.huanghuang.rsintegration.client.gui.style.ScrollBarStyle;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.ui.UiTextMatch;
import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.feature.doll.GooseBook;
import com.huanghuang.rsintegration.feature.doll.GooseState;
import com.huanghuang.rsintegration.feature.doll.MobModelDollItem;
import com.huanghuang.rsintegration.feature.doll.mob.client.MobModelDollRenderer;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;
import org.lwjgl.glfw.GLFW;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Unified RSI PlanSurface searchable mob-model bestiary for the Goose Doll. */
public final class GooseBookScreen extends GoosePlanScreen {
    private static final int LIST_Y = 76, ROW_H = 26, STRIDE = 29, VISIBLE_ROWS = 8;
    private static final int GALLERY_Y = 76, GALLERY_H = 212;
    private static final float INITIAL_YAW = -25F;

    private static volatile GooseBook latest = new GooseBook(Map.of());
    private static GooseBookScreen opened;

    private final Map<ResourceLocation, ItemStack> stackCache = new HashMap<>();
    private final ListScrollState scroll = new ListScrollState();
    private final Row[] rows = new Row[VISIBLE_ROWS];
    private EditBox search;
    private int filter;
    private ResourceLocation preview;
    private Component countLabel = Component.empty();
    private String previewName = "", previewIdText = "";
    private List<ResourceLocation> filtered = List.of();

    private final Runnable closeParent;

    private GooseBookScreen(Runnable closeParent) {
        super(Component.translatable("screen.rs_integration.goose.book.title"), INITIAL_YAW);
        this.closeParent = closeParent;
    }

    public static void accept(GooseBook book) {
        latest = book == null ? new GooseBook(Map.of()) : book;
        if (opened != null) opened.refresh();
    }

    static void clear() {
        latest = new GooseBook(Map.of());
        opened = null;
    }

    public static void open(Runnable closeParent) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || !GooseClient.state().active() || !GooseClient.state().wearing()) return;
        PacketRegistrar.sendToServer(new GooseBook.Request());
        opened = new GooseBookScreen(closeParent);
        mc.pushGuiLayer(opened);
    }

    @Override protected int galleryY() { return GALLERY_Y; }
    @Override protected int galleryH() { return GALLERY_H; }

    @Override
    protected void init() {
        initViewport();

        button(W - PAD - 19, 6, 19, 18, Component.literal("×"), this::onClose, null)
                .setTooltip(Tooltip.create(common("close")));

        search = new EditBox(font, left + PAD, top + 39, 196, 18,
                Component.translatable("screen.rs_integration.goose.search"));
        search.setHint(Component.translatable("screen.rs_integration.goose.search"));
        search.setResponder(s -> { scroll.offset(0); refresh(); });
        addRenderableWidget(search);

        int fx = PAD + 202;
        for (int i = 0; i < 3; i++) {
            int f = i;
            Component label = Component.translatable("screen.rs_integration.goose.filter." + i);
            int bw = Math.max(38, font.width(label) + 12);
            button(fx, 39, bw, 18, label, () -> {
                filter = f;
                scroll.offset(0);
                refresh();
            }, () -> filter == f);
            fx += bw + 3;
        }
        button(W - PAD - 50, 39, 50, 18, Component.translatable("screen.rs_integration.goose.refresh"),
                () -> PacketRegistrar.sendToServer(new GooseBook.Request()), null);

        for (int i = 0; i < rows.length; i++) rows[i] = addRenderableWidget(new Row(i));
        int barWidth = ScrollBarStyle.COMPACT_WIDTH;
        bar = addRenderableWidget(new ListScrollBar(left + PAD + LIST_W - barWidth, top + LIST_Y, barWidth,
                (rows.length - 1) * STRIDE + ROW_H, scroll, this::bindRows));

        button(W - PAD - 21, GALLERY_Y + 4, 17, 17, Component.literal("↺"), () -> yaw = INITIAL_YAW, null)
                .setTooltip(Tooltip.create(common("reset")));

        button(PAD, H - 22, 68, 17, Component.translatable("screen.rs_integration.goose.book.back"),
                this::onClose, null);
        button(W - PAD - 56, H - 22, 56, 17, CommonComponents.GUI_DONE, this::closeAll, null);

        refresh();
    }

    private void closeAll() {
        onClose();
        closeParent.run();
    }

    private void refresh() {
        String query = search == null ? "" : search.getValue();
        List<String> terms = UiTextMatch.splitTerms(query);
        filtered = latest.counts().keySet().stream().filter(id -> {
            long count = latest.counts().getOrDefault(id, 0L);
            if (filter == 1 && count == 0 || filter == 2 && count > 0) return false;
            return UiTextMatch.matchesAllTerms(terms, id.toString(), entityName(id));
        }).sorted(Comparator.comparing(GooseBookScreen::entityName)).toList();

        long collected = 0;
        for (long c : latest.counts().values()) {
            if (c > 0) collected++;
        }
        countLabel = Component.translatable("screen.rs_integration.goose.book.count",
                collected, latest.counts().size());

        scroll.range(filtered.size(), rows.length);
        if (bar != null) bar.visible = scroll.maximum() > 0;
        if (!filtered.contains(preview)) selectPreview(filtered.isEmpty() ? null : filtered.get(0));
        else selectPreview(preview);
        bindRows();
    }

    private void selectPreview(ResourceLocation id) {
        preview = id;
        if (id == null || font == null) {
            previewName = "";
            previewIdText = "";
        } else {
            previewName = UiDraw.ellipsize(font, entityName(id), GALLERY_W - 6);
            previewIdText = UiDraw.ellipsize(font, id.toString(), GALLERY_W - 6);
        }
    }

    private void bindRows() {
        for (int i = 0; i < rows.length; i++) {
            int idx = scroll.offset() + i;
            rows[i].bind(idx < filtered.size() ? filtered.get(idx) : null);
        }
    }

    private ItemStack cachedStack(ResourceLocation id) {
        return stackCache.computeIfAbsent(id, MobModelDollItem::create);
    }

    private static String entityName(ResourceLocation id) {
        EntityType<?> type = ForgeRegistries.ENTITY_TYPES.getValue(id);
        return type == null ? id.toString() : Component.translatable(type.getDescriptionId()).getString();
    }

    @Override public void tick() {
        if (search != null) search.tick();
        GooseState state = GooseClient.state();
        if (!state.active() || !state.wearing()) onClose();
    }

    @Override public void removed() {
        if (opened == this) opened = null;
        super.removed();
    }

    @Override public void onClose() {
        if (opened == this) opened = null;
        super.onClose();
    }

    @Override
    protected void drawPanel(GuiGraphics g, int mx, int my, float partial) {
        int x = left + PAD;
        int ink = Color.TEXT.value(), muted = Color.MUTED.value();

        drawFrameShell(g);
        g.drawString(font, countLabel, x, top + 64, muted, false);

        LovinTitleArt.stage(g, left + GALLERY_X, top + GALLERY_Y, GALLERY_W, GALLERY_H);

        if (filtered.isEmpty()) {
            g.drawString(font, Component.translatable("screen.rs_integration.goose.book.empty"),
                    x + 6, top + LIST_Y + 8, muted, false);
        }

        if (preview != null) {
            int cx = left + GALLERY_X + GALLERY_W / 2;
            g.drawString(font, previewName, cx - font.width(previewName) / 2, top + GALLERY_Y + GALLERY_H + 8, ink, false);
            g.drawString(font, previewIdText, cx - font.width(previewIdText) / 2, top + GALLERY_Y + GALLERY_H + 20, muted, false);
        }

        renderWidgets(g, mx, my, partial);

        if (preview != null) {
            int px0 = left + GALLERY_X + 2, py0 = top + GALLERY_Y + 2;
            int px1 = left + GALLERY_X + GALLERY_W - 2, py1 = top + GALLERY_Y + GALLERY_H - 2;
            Lighting.setupFor3DItems();
            PoseStack pose = g.pose();
            pose.pushPose();
            try {
                pose.translate((px0 + px1) * 0.5F, (py0 + py1) * 0.5F, 150F);
                pose.scale(96F, -96F, 96F);
                pose.mulPose(Axis.YP.rotationDegrees(yaw));
                Minecraft mc = Minecraft.getInstance();
                MobModelDollRenderer.pushLiveItemPreview();
                try {
                    mc.getItemRenderer().renderStatic(cachedStack(preview), ItemDisplayContext.GUI,
                            0xF000F0, OverlayTexture.NO_OVERLAY, pose, g.bufferSource(), mc.level, 0);
                    g.flush();
                } finally {
                    MobModelDollRenderer.popLiveItemPreview();
                }
            } finally {
                pose.popPose();
            }
        }
    }

    private final class Row extends Button {
        private ResourceLocation id;
        private String displayName = "";

        Row(int row) {
            super(left + PAD, top + LIST_Y + STRIDE * row, LIST_W - ScrollBarStyle.COMPACT_WIDTH - 2,
                    ROW_H, Component.empty(), ignored -> {}, DEFAULT_NARRATION);
        }

        void bind(ResourceLocation entityId) {
            this.id = entityId;
            this.visible = this.active = entityId != null;
            if (entityId != null) displayName = entityName(entityId);
        }

        @Override
        public void onPress() {
            if (id != null) selectPreview(id);
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mx, int my, float partial) {
            if (id == null) return;
            long count = latest.counts().getOrDefault(id, 0L);
            boolean hot = WidgetHighlight.visible(this);
            boolean selected = id.equals(preview);
            int fill = selected ? Color.SELECTED.value() : hot ? Color.HOVER.value() : Color.SURFACE.value();
            int edge = selected || hot ? Color.ACCENT.value() : Color.BORDER.value();
            PlanSurface.button(g, getX(), getY(), width, height, fill, edge);
            g.renderItem(cachedStack(id), getX() + 5, getY() + 5);

            Component status = count > 0
                    ? Component.translatable("screen.rs_integration.goose.book.fed", count)
                    : Component.translatable("screen.rs_integration.goose.book.missing");
            int statusW = font.width(status);
            int maxNameW = Math.max(40, width - 34 - statusW - 8);
            String shownName = UiDraw.ellipsize(font, displayName, maxNameW);
            g.drawString(font, shownName, getX() + 26, getY() + 9,
                    count > 0 ? Color.TEXT.value() : Color.MUTED.value(), false);
            g.drawString(font, status, getX() + width - 7 - statusW, getY() + 9,
                    count > 0 ? Color.READY.value() : Color.MUTED.value(), false);
        }
    }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        double mx = map(x, true) - left, my = map(y, false) - top;
        if (mx >= PAD && mx < PAD + LIST_W && my >= LIST_Y && my < LIST_Y + rows.length * STRIDE) {
            scroll.scroll(-(int) Math.signum(delta));
            bindRows();
            return true;
        }
        return super.mouseScrolled(mx + left, my + top, delta);
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (search != null && search.isFocused()) return super.keyPressed(key, scanCode, modifiers);
        int step = switch (key) {
            case GLFW.GLFW_KEY_PAGE_UP -> -rows.length;
            case GLFW.GLFW_KEY_PAGE_DOWN -> rows.length;
            default -> 0;
        };
        if (step != 0) {
            int previous = scroll.offset();
            scroll.scroll(step);
            if (previous != scroll.offset()) {
                bindRows();
                return true;
            }
        }
        return super.keyPressed(key, scanCode, modifiers);
    }
}
