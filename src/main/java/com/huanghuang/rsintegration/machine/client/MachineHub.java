package com.huanghuang.rsintegration.machine.client;


import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.util.PinyinUtil;
import com.huanghuang.rsintegration.config.ClientSyncedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.huanghuang.rsintegration.machine.client.data.MachineStatusCache;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.network.binding.MachineFavoriteKey;
import net.minecraft.util.Mth;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.ModList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import java.util.ArrayList;
import java.util.List;

/**
 * Terminal Hub state machine.
 *
 * <p>When the number of bound machines exceeds {@link RSIntegrationConfig#MACHINE_TAB_THRESHOLD},
 * individual tabs collapse into a single "Hub" button.  Clicking it expands an overlay grid
 * showing all bound machines.</p>
 *
 * <p>States: {@code HIDDEN → ANIMATING_IN → VISIBLE → ANIMATING_OUT → HIDDEN}</p>
 *
 * <p>This class uses a singleton holder pattern: state is stored in instance fields rather than
 * static fields to prevent cross-server contamination when joining different worlds in succession.
 * Public static methods remain for backwards compatibility and delegate to the singleton.</p>
 */
@OnlyIn(Dist.CLIENT)
public final class MachineHub {

    public enum State { HIDDEN, ANIMATING_IN, VISIBLE, ANIMATING_OUT }

    private static final long ANIM_DURATION_MS = 200;
    static final int ROW_HEIGHT = 36;
    static final int ROW_GAP = 3;
    static final int LIST_TOP = 62;
    private static final int LIST_INSETS = LIST_TOP + 7;

    // ── Singleton holder ──────────────────────────────────────────

    private static final MachineHub INSTANCE = new MachineHub();

    /** Returns the singleton instance. Prefer this for new internal callers;
     *  existing callers may continue using the static delegation methods. */
    public static MachineHub getInstance() { return INSTANCE; }

    // ── Instance state ────────────────────────────────────────────

    private State state = State.HIDDEN;
    private long stateEnteredAt;
    private float animProgress; // 0..1
    private final List<BindingInfo> machines = new ArrayList<>();
    private final List<BindingInfo> filteredMachines = new ArrayList<>();
    /** Local fallback favorites used by non-RS storage terminals. */
    private final Set<MachineFavoriteKey> localFavorites = new HashSet<>();
    private int hoveredIndex = -1;
    private int favoriteHoveredIndex = -1;
    private boolean closeButtonHovered;
    private int closeButtonX, closeButtonY, closeButtonW, closeButtonH;
    private int stateTab;
    private boolean favoritesOnly;
    private int filterTicks;
    private final List<BindingInfo> matching = new ArrayList<>();
    private final int[] totals = new int[5];

    static int count(int i) { return INSTANCE.totals[i]; }
    static boolean selected(int i) { return i == 4 ? INSTANCE.favoritesOnly : INSTANCE.stateTab == i; }

    static boolean clickFilter(double x, double y) {
        int dx = (int)x - INSTANCE.bounds.x() - 7;
        int dy = (int)y - INSTANCE.bounds.y();
        int width = INSTANCE.bounds.w() - 14;
        if (dy < 42 || dy >= 59 || dx < 0 || dx >= width) return false;
        int tab = ((dx + 1) * 5 - 1) / width;
        if (tab == 4) INSTANCE.favoritesOnly = !INSTANCE.favoritesOnly;
        else INSTANCE.stateTab = tab;
        INSTANCE.updateMatches(true);
        return true;
    }

    private void updateMatches(boolean reset) {
        matching.clear();
        Arrays.fill(totals, 0);
        for (var info : filteredMachines) {
            boolean pinned = isFavorite(info);
            if (pinned) totals[4]++;
            if (favoritesOnly && !pinned) continue;
            int state = switch (MachineStatusCache.getInstance().get(info).state()) {
                case HAS_OUTPUT -> 1;
                case WORKING -> 2;
                case IDLE -> 3;
                default -> -1;
            };
            totals[0]++;
            if (state > 0) totals[state]++;
            if (stateTab == 0 || stateTab == state) matching.add(info);
        }
        if (reset || !matching.equals(filteredView)) {
            filteredView.clear();
            filteredView.addAll(matching);
            hoveredIndex = favoriteHoveredIndex = -1;
            if (reset) scroll.reset();
            updateScrollExtent();
        }
    }

    private final List<BindingInfo> filteredView = new ArrayList<>();
    private String filterText = "";
    private final UiScroll scroll = new UiScroll();

    // ── Drag state ─────────────────────────────────────────────────
    private int dragOffsetX, dragOffsetY;
    private boolean isDragging;
    private int dragStartMouseX, dragStartMouseY;
    private int dragStartOffsetX, dragStartOffsetY;

    private UiRect bounds = UiRect.EMPTY;

    // Tooltip bleed guard — set while the Hub is rendering its own tooltips.
    // Kept static because it is cross-cutting (per-frame ephemeral, accessed
    // from RSSidePanelClient and GridScreenTooltipMixin for tooltip suppression).
    private MachineHub() {}

    static {
        MinecraftForge.EVENT_BUS.register(INSTANCE);
    }

    // ── State queries ─────────────────────────────────────────────

    public static State getState() { return INSTANCE.state; }
    public static float getAnimProgress() { return INSTANCE.animProgress; }
    public static boolean isVisible() {
        return INSTANCE.state == State.VISIBLE
                || INSTANCE.state == State.ANIMATING_IN
                || INSTANCE.state == State.ANIMATING_OUT;
    }
    public static int getHoveredIndex() { return INSTANCE.hoveredIndex; }
    public static void setHoveredIndex(int idx) { INSTANCE.hoveredIndex = idx; }
    public static int getFavoriteHoveredIndex() { return INSTANCE.favoriteHoveredIndex; }
    public static void setFavoriteHoveredIndex(int idx) { INSTANCE.favoriteHoveredIndex = idx; }
    public static boolean isCloseButtonHovered() { return INSTANCE.closeButtonHovered; }
    public static void setCloseButtonHovered(boolean v) { INSTANCE.closeButtonHovered = v; }
    public static void setCloseButtonBounds(int x, int y, int w, int h) {
        INSTANCE.closeButtonX = x;
        INSTANCE.closeButtonY = y;
        INSTANCE.closeButtonW = w;
        INSTANCE.closeButtonH = h;
    }
    public static boolean isCloseButtonAt(double mouseX, double mouseY) {
        return mouseX >= INSTANCE.closeButtonX
                && mouseX < INSTANCE.closeButtonX + INSTANCE.closeButtonW
                && mouseY >= INSTANCE.closeButtonY
                && mouseY < INSTANCE.closeButtonY + INSTANCE.closeButtonH;
    }
    public static List<BindingInfo> getMachines() { return INSTANCE.filteredView; }
    public static List<BindingInfo> getAllMachines() { return INSTANCE.machines; }
    static boolean isFavorite(BindingInfo info) {
        return ModList.get().isLoaded("refinedstorage")
                ? MachinePreferenceClient.isFavorite(info) : isLocalFavorite(info);
    }

    public static boolean isLocalFavorite(BindingInfo info) {
        return info != null
                && INSTANCE.localFavorites.contains(MachineFavoriteKey.from(info));
    }
    public static void toggleLocalFavorite(BindingInfo info) {
        if (info == null) return;
        MachineFavoriteKey key = MachineFavoriteKey.from(info);
        if (!INSTANCE.localFavorites.add(key)) INSTANCE.localFavorites.remove(key);
    }
    /** Local favorites used by the BD terminal quick-open strip. */
    public static List<BindingInfo> getLocalFavoriteMachines() {
        List<BindingInfo> result = new ArrayList<>();
        for (BindingInfo info : INSTANCE.machines) {
            if (isLocalFavorite(info)) result.add(info);
        }
        return List.copyOf(result);
    }
    public static String getFilterText() { return INSTANCE.filterText; }
    public static int getScrollOffset() { return INSTANCE.scroll.offset(); }
    static UiScroll scroll() { return INSTANCE.scroll; }

    private void updateScrollExtent() {
        scroll.setExtent(filteredView.size() * ROW_HEIGHT - ROW_GAP, bounds.h() - LIST_INSETS);
    }

    /** JEI 在面板绘制前查询布局，不能依赖上一帧记录的命中区域。 */
    static UiRect layout(int sw, int sh, int gridX, int gridY, int gridW) {
        int right = sw - gridX - gridW;
        int width = Math.min(Math.max(0, sw - 4), Mth.clamp(Math.max(gridX, right) - 8, 164, 242));
        int rows = Mth.clamp((sh - LIST_INSETS - ROW_GAP) / ROW_HEIGHT, 1, 9);
        int height = Math.min(Math.max(0, sh - 4), rows * ROW_HEIGHT - ROW_GAP + LIST_INSETS);
        int x = right >= width + 6 ? gridX + gridW + 4 : gridX - width - 4;
        return new UiRect(Mth.clamp(x + INSTANCE.dragOffsetX, 2, sw - width - 2),
                Mth.clamp(gridY + INSTANCE.dragOffsetY, 2, sh - height - 2), width, height);
    }

    static int listHeight() { return Math.max(0, INSTANCE.bounds.h() - LIST_INSETS); }

    // ── Drag ───────────────────────────────────────────────────────

    public static boolean isDragging() { return INSTANCE.isDragging; }
    static void setHubBounds(UiRect bounds) {
        INSTANCE.bounds = bounds;
        INSTANCE.updateScrollExtent();
    }
    public static boolean isWithinBounds(double mouseX, double mouseY) {
        return INSTANCE.bounds.contains(mouseX, mouseY);
    }

    /** Start a drag from the title bar. */
    public static boolean tryStartDrag(double mouseX, double mouseY) {
        if (INSTANCE.bounds.top(20).contains(mouseX, mouseY)) {
            INSTANCE.isDragging = true;
            INSTANCE.dragStartMouseX = (int) mouseX;
            INSTANCE.dragStartMouseY = (int) mouseY;
            INSTANCE.dragStartOffsetX = INSTANCE.dragOffsetX;
            INSTANCE.dragStartOffsetY = INSTANCE.dragOffsetY;
            return true;
        }
        return false;
    }

    public static void endDrag() { INSTANCE.isDragging = false; }

    public static void updateDrag(int mouseX, int mouseY) {
        if (!INSTANCE.isDragging) return;
        INSTANCE.dragOffsetX = INSTANCE.dragStartOffsetX + (mouseX - INSTANCE.dragStartMouseX);
        INSTANCE.dragOffsetY = INSTANCE.dragStartOffsetY + (mouseY - INSTANCE.dragStartMouseY);
    }

    public static void appendFilterChar(char c) {
        INSTANCE.filterText += c;
        INSTANCE.refilter(true);
    }

    public static void backspaceFilter() {
        if (INSTANCE.filterText.isEmpty()) return;
        INSTANCE.filterText = INSTANCE.filterText.substring(0, INSTANCE.filterText.length() - 1);
        INSTANCE.refilter(true);
    }

    public static void clearFilter() {
        INSTANCE.stateTab = 0;
        INSTANCE.favoritesOnly = false;
        INSTANCE.filterText = "";
        INSTANCE.refilter(true);
    }

    private void refilter(boolean resetScroll) {
        filteredMachines.clear();
        if (filterText.isEmpty()) {
            filteredMachines.addAll(machines);
        } else {
            String lower = filterText.toLowerCase(Locale.ROOT);
            for (var m : machines) {
                String localized = MachineDisplayNameResolver.displayText(m)
                        .toLowerCase(Locale.ROOT);
                if (localized.contains(lower)
                        || (m.dim() != null && m.dim().toString().toLowerCase(Locale.ROOT).contains(lower))
                        || m.pos().toShortString().contains(lower)
                        || m.displayName().toLowerCase(Locale.ROOT).contains(lower)) {
                    filteredMachines.add(m);
                    continue;
                }
                // Pinyin search (same as side panel DisplayListManager)
                if (matchesPinyin(localized, lower)) {
                    filteredMachines.add(m);
                }
            }
        }
        // 收藏和绑定同步只刷新数据；主动更换搜索条件或切页才回到列表开头。
        updateMatches(resetScroll);
    }

    private static boolean matchesPinyin(String text, String lowerQuery) {
        try {
            if (PinyinUtil.toPinyin(text).contains(lowerQuery)) return true;
            if (PinyinUtil.toPinyinInitials(text).contains(lowerQuery)) return true;
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    // ── State transitions ─────────────────────────────────────────

    /** Set the machine list and transition to ANIMATING_IN (or VISIBLE if already animating). */
    public static void show(List<BindingInfo> list) {
        INSTANCE.machines.clear();
        INSTANCE.machines.addAll(list);
        if (INSTANCE.state == State.VISIBLE || INSTANCE.state == State.ANIMATING_IN) {
            INSTANCE.refilter(false);
            return;
        }
        INSTANCE.stateTab = 0;
        INSTANCE.favoritesOnly = false;
        INSTANCE.filterText = "";
        INSTANCE.refilter(true);
        INSTANCE.state = State.ANIMATING_IN;
        INSTANCE.stateEnteredAt = System.currentTimeMillis();
        INSTANCE.animProgress = 0.001f;
    }

    /**
     * Refresh machine list from BindingCache without animation.
     *
     * <p>The server sends a full binding sync immediately after bind/unbind.
     * That packet can arrive while the hub is animating closed (the unbind
     * action starts that animation before the packet round-trip completes), so
     * this method must not discard refreshes based on the current animation
     * state. Otherwise the overlay renders stale entries until it is opened
     * again.</p>
     */
    public static void refreshMachines() {
        INSTANCE.machines.clear();
        INSTANCE.machines.addAll(MachineEntryPolicy.selectableMachines());
        INSTANCE.refilter(false);
        if (INSTANCE.machines.isEmpty() && INSTANCE.state != State.HIDDEN) {
            // There is no valid hub content left. Clear it now so the side
            // button and overlay stop rendering the removed machine during a
            // close animation.
            hideImmediate();
        }
    }

    /**
     * Optimistically remove an entry after the client sends an unbind request.
     * The authoritative full sync sent by the server will either confirm this
     * state or restore the entry when the request is rejected.
     */
    public static void removeMachine(BindingInfo removed) {
        if (removed == null) return;
        INSTANCE.machines.removeIf(info -> info != null
                && info.dim().equals(removed.dim())
                && info.pos().equals(removed.pos()));
        INSTANCE.refilter(false);
        if (INSTANCE.machines.isEmpty()) {
            hideImmediate();
        }
    }

    /** Start hide animation. */
    public static void hide() {
        if (INSTANCE.state == State.HIDDEN) return;
        INSTANCE.state = State.ANIMATING_OUT;
        INSTANCE.stateEnteredAt = System.currentTimeMillis();
        INSTANCE.animProgress = 1f;
    }

    /** Force immediate hide (no animation). */
    public static void hideImmediate() {
        INSTANCE.state = State.HIDDEN;
        INSTANCE.animProgress = 0f;
        INSTANCE.machines.clear();
        INSTANCE.filteredMachines.clear();
        INSTANCE.filteredView.clear();
        INSTANCE.matching.clear();
        INSTANCE.stateTab = 0;
        INSTANCE.favoritesOnly = false;
        INSTANCE.filterText = "";
        INSTANCE.scroll.reset();
        INSTANCE.bounds = UiRect.EMPTY;
        INSTANCE.hoveredIndex = -1;
        INSTANCE.favoriteHoveredIndex = -1;
        INSTANCE.closeButtonHovered = false;
        INSTANCE.closeButtonW = 0;
        INSTANCE.closeButtonH = 0;
        INSTANCE.isDragging = false;
    }

    /** Clear all state on logout to prevent cross-server contamination. */
    @SubscribeEvent
    public void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        BindingSyncChunkAccumulator.clear();
        BindingCache.getInstance().clear();
        MachineStatusCache.getInstance().clear();
        MachinePreferenceClient.clear();
        hideImmediate();
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.END) tick();
    }

    /** Toggle visibility with animation. */
    public static void toggle(List<BindingInfo> list) {
        if (INSTANCE.state == State.VISIBLE || INSTANCE.state == State.ANIMATING_IN) {
            hide();
        } else {
            show(list);
        }
    }

    // ── Per-tick animation update ─────────────────────────────────

    /** Call once per client tick. Advances animation progress. */
    public static void tick() {
        if (isVisible() && ++INSTANCE.filterTicks % 5 == 0) INSTANCE.updateMatches(false);
        switch (INSTANCE.state) {
            case ANIMATING_IN -> {
                long elapsed = System.currentTimeMillis() - INSTANCE.stateEnteredAt;
                INSTANCE.animProgress = Mth.clamp((float) elapsed / ANIM_DURATION_MS, 0f, 1f);
                if (INSTANCE.animProgress >= 1f) {
                    INSTANCE.state = State.VISIBLE;
                    INSTANCE.animProgress = 1f;
                }
            }
            case ANIMATING_OUT -> {
                long elapsed = System.currentTimeMillis() - INSTANCE.stateEnteredAt;
                INSTANCE.animProgress = Mth.clamp(1f - (float) elapsed / ANIM_DURATION_MS, 0f, 1f);
                if (INSTANCE.animProgress <= 0f) {
                    hideImmediate();
                }
            }
            default -> {}
        }
    }

    /** Check whether the Hub should be used instead of individual tabs. */
    public static boolean shouldUseHub(int machineCount) {
        if (machineCount == 0) return false;
        int threshold = ClientSyncedConfig.isSynced()
                ? ClientSyncedConfig.MACHINE_TAB_THRESHOLD
                : RSIntegrationConfig.MACHINE_TAB_THRESHOLD.get();
        if (threshold == 0) return true;
        return machineCount > threshold;
    }
}
