package com.huanghuang.rsintegration.feature.sidepanel.client;


import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.recipe.IFocusFactory;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.world.item.ItemStack;

/** 侧栏的 JEI 集成桥接：搜索文本推送/拉取以及配方/用途展示。 */
public final class SidePanelJeiBridge {

    private SidePanelJeiBridge() {}

    /** 判断 JEI 运行时是否可用。 */
    public static boolean isJeiAvailable() {
        return RecipeBrowserBridge.jeiRuntime() != null;
    }

    /** 获取 JEI 运行时，可能为 null。 */
    public static IJeiRuntime getRuntime() {
        return RecipeBrowserBridge.jeiRuntime();
    }

    /** 将当前搜索文本推送到 JEI 材料过滤器；仅 searchMode >= 2 时生效。 */
    public static void pushFilter(int searchMode, String searchText) {
        if (searchMode < 2) return;
        try {
            RecipeBrowserBridge.setSearchText(searchText);
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI-SidePanel] JEI push failed", e);
        }
    }

    /**
     * 从 JEI 拉取当前过滤文本；仅 searchMode >= 2 时生效。
     *
     * @param searchMode        当前搜索模式
     * @param currentSearchText 面板当前搜索文本
     * @param lastJeiFilterText 上次已知的 JEI 过滤文本，用于避免重复更新
     * @return 指示搜索文本是否变化的 {@link PullResult}
     */
    public static PullResult pullFilter(int searchMode, String currentSearchText,
                                         String lastJeiFilterText) {
        if (searchMode < 2) return PullResult.NO_CHANGE;
        try {
            String t = RecipeBrowserBridge.getSearchText();
            if (t == null) return PullResult.NO_CHANGE;
            if (t.equals(lastJeiFilterText)) return PullResult.NO_CHANGE;
            if (!t.equals(currentSearchText)) {
                return new PullResult(t, t, true);
            }
            // t 与 lastJeiFilterText 不同但与 currentSearchText 相同：
            // 只更新跟踪字段，不触发重建。
            return new PullResult(currentSearchText, t, false);
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI-SidePanel] JEI pull failed", e);
            return PullResult.NO_CHANGE;
        }
    }

    /** 清空 JEI 材料过滤器文本。 */
    public static void clearFilter() {
        try {
            RecipeBrowserBridge.setSearchText("");
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI-SidePanel] JEI clear failed", e);
        }
    }

    /**
     * 为指定物品栈展示 JEI 配方或用途。
     *
     * @param usage true 表示展示用途（U 键），false 表示展示配方（R 键）
     * @param stack 要查询的物品栈
     */
    public static void showJeiForItem(boolean usage, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        try {
            if (RecipeBrowserBridge.showRecipesOrUses(stack, usage)) return;
            IJeiRuntime runtime = RecipeBrowserBridge.jeiRuntime();
            if (runtime == null) return;
            IFocusFactory ff = runtime.getJeiHelpers().getFocusFactory();
            var focus = ff.createFocus(
                    usage ? RecipeIngredientRole.INPUT : RecipeIngredientRole.OUTPUT,
                    VanillaTypes.ITEM_STACK, stack);
            runtime.getRecipesGui().show(focus);
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI-SidePanel] JEI {} failed", usage ? "showUses" : "showRecipes", e);
        }
    }

    // ── 结果类型 ──────────────────────────────────────────────

    /** {@link #pullFilter} 的结果。 */
    public static final class PullResult {
        /** 表示没有变化的哨兵值。 */
        public static final PullResult NO_CHANGE = new PullResult(null, null, false);

        /** 要采用的新搜索文本，未变化时为 null。 */
        public final String newSearchText;
        /** 更新后的 JEI 过滤文本跟踪值。 */
        public final String newLastJeiFilterText;
        /** 搜索变化是否需要重建显示列表。 */
        public final boolean searchChanged;

        PullResult(String newSearchText, String newLastJeiFilterText, boolean searchChanged) {
            this.newSearchText = newSearchText;
            this.newLastJeiFilterText = newLastJeiFilterText;
            this.searchChanged = searchChanged;
        }

        public boolean changed() { return newSearchText != null; }
    }
}
