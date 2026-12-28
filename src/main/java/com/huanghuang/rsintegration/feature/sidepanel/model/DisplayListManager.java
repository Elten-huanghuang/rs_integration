package com.huanghuang.rsintegration.feature.sidepanel.model;

import com.huanghuang.rsintegration.util.PinyinUtil;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.TooltipFlag;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** 显示列表的筛选、排序与增量投影逻辑。 */
@OnlyIn(Dist.CLIENT)
public final class DisplayListManager {

    private long revision = -1;
    private PanelDataModel source;
    private Options lastOptions;
    private List<PanelStack> projection = List.of();
    private final Map<UUID, IndexedRow> index = new HashMap<>();
    private long nextOrder;

    // 排序键和名称都相等时沿用模型插入顺序，降序也不翻转同键的先后次序。
    private record IndexedRow(long order, PanelStack visible) {}
    private record Options(String search, int view, int sort, boolean ascending) {}

    public List<PanelStack> project(PanelDataModel model, String search, int view, int sort, boolean ascending, boolean canSort) {
        // Ctrl 拖选从已经显示的槽位开始；整个手势沿用该快照，避免增删、数量排序
        // 或 JEI 搜索同步把另一个物品移到指针下。释放时鼠标处理器按当前 UUID 取货。
        if (model.suspended()) return List.of();
        if (!canSort && lastOptions != null) return projection;
        Options options = new Options(search, view, sort, ascending);
        boolean sameView = source == model && options.equals(lastOptions);
        if (sameView && revision == model.revision()) return projection;
        var order = comparator(sort, ascending);
        if (sameView && model.canPatch(revision)) {
            patch(model, options, order.thenComparingLong(row -> index.get(row.getId()).order()));
        } else {
            var list = refilterCollection(model.entryValues(), search, view);
            index.clear();
            nextOrder = 0;
            // 筛选保留原顺序，隐藏行也保留其在模型中的位置。
            int visible = 0;
            for (var row : model.entryValues()) {
                boolean shown = visible < list.size() && list.get(visible) == row;
                if (shown) visible++;
                index.put(row.getId(), new IndexedRow(nextOrder++, shown ? row : null));
            }
            list.sort(order);
            projection = Collections.unmodifiableList(list);
        }
        source = model;
        revision = model.revision();
        lastOptions = options;
        model.projected();
        return projection;
    }

    private void patch(PanelDataModel model, Options options, Comparator<PanelStack> order) {
        var dirty = model.dirtyRows();
        var replacements = new ArrayList<PanelStack>(dirty.size());
        // 小批次用二分查找定位旧行和插入点。大批次一次移除、排序变更行并归并，避免反复移动长数组。
        boolean merge = dirty.size() > 64;
        var kept = new ArrayList<>(projection);
        if (merge) kept.removeIf(row -> dirty.containsKey(row.getId()));
        for (var change : dirty.entrySet()) {
            UUID id = change.getKey();
            var previous = index.get(id);
            if (!merge && previous != null && previous.visible() != null) {
                kept.remove(Collections.binarySearch(kept, previous.visible(), order));
            }
            PanelStack next = model.getById(id);
            if (next == null) {
                index.remove(id);
                continue;
            }
            long rank = previous == null || change.getValue() ? nextOrder++ : previous.order();
            index.put(id, new IndexedRow(rank, null));
            replacements.add(next);
        }
        var changed = refilterCollection(replacements, options.search(), options.view());
        for (var row : changed) {
            UUID id = row.getId();
            index.put(id, new IndexedRow(index.get(id).order(), row));
        }
        if (merge) {
            changed.sort(order);
            var combined = new ArrayList<PanelStack>(kept.size() + changed.size());
            int pos = 0;
            for (var row : changed) {
                while (pos < kept.size() && order.compare(kept.get(pos), row) < 0) combined.add(kept.get(pos++));
                combined.add(row);
            }
            combined.addAll(kept.subList(pos, kept.size()));
            projection = Collections.unmodifiableList(combined);
        } else {
            for (var row : changed) kept.add(-1 - Collections.binarySearch(kept, row, order), row);
            projection = Collections.unmodifiableList(kept);
        }
    }

    public void clear() {
        source = null;
        lastOptions = null;
        revision = -1;
        projection = List.of();
        index.clear();
    }

    public static List<PanelStack> refilter(List<PanelStack> source, String searchText, int viewType) {
        return refilterCollection(source, searchText, viewType);
    }

    @SuppressWarnings("resource")
    private static List<PanelStack> refilterCollection(Collection<PanelStack> source, String searchText, int viewType) {
        List<PanelStack> list = new ArrayList<>(source.size());
        if (viewType == 0) {
            list.addAll(source);
        } else {
            boolean wantCraftable = viewType != 1;
            for (PanelStack ps : source) {
                if (ps.craftable == wantCraftable) list.add(ps);
            }
        }

        if (!searchText.isEmpty()) {
            String query = searchText.trim();
            if (query.startsWith("@")) {
                String mq = query.substring(1).toLowerCase(Locale.ROOT);
                list.removeIf(ps -> !ps.getModId().toLowerCase(Locale.ROOT).contains(mq)
                        && !ps.getModName().toLowerCase(Locale.ROOT).contains(mq));
            } else if (query.startsWith("#")) {
                String tq = query.substring(1).toLowerCase(Locale.ROOT);
                var mc = Minecraft.getInstance();
                boolean advanced = mc != null && mc.options != null && mc.options.advancedItemTooltips;
                TooltipFlag flag = advanced ? TooltipFlag.Default.ADVANCED : TooltipFlag.Default.NORMAL;
                var player = mc == null ? null : mc.player;
                list.removeIf(ps -> !matchesTooltip(ps, player, flag, tq));
            } else {
                String lower = query.toLowerCase(Locale.ROOT);
                try {
                    Pattern p = Pattern.compile(query, Pattern.CASE_INSENSITIVE);
                    if (lower.indexOf(':') >= 0) {
                        // 命名空间注册名不依赖当前语言或物品的自定义显示名。
                        list.removeIf(ps -> !ps.getRegistryId().contains(lower)
                                && !p.matcher(ps.getName()).find() && !matchesPinyin(ps.getName(), lower));
                    } else {
                        list.removeIf(ps -> {
                            if (p.matcher(ps.getName()).find()) return false;
                            return !matchesPinyin(ps.getName(), lower);
                        });
                    }
                } catch (PatternSyntaxException e) {
                    list.removeIf(ps -> {
                        if (ps.getName().toLowerCase(Locale.ROOT).contains(lower)) return false;
                        if (matchesPinyin(ps.getName(), lower)) return false;
                        var key = ForgeRegistries.ITEMS.getKey(ps.getStackView().getItem());
                        return key == null || !key.getPath().contains(lower);
                    });
                }
            }
        }
        return list;
    }

    private static boolean matchesTooltip(PanelStack ps, Player player, TooltipFlag flag, String query) {
        // Tooltip 可依赖数量、玩家、语言和模组事件，按当前上下文生成并用副本隔离第三方回调。
        // 库存增量只重新检查 dirty 条目，无需为整张列表缓存可能过期的文本。
        for (Component line : ps.getStack().getTooltipLines(player, flag)) {
            String text = ChatFormatting.stripFormatting(line.getString());
            if (text != null && text.toLowerCase(Locale.ROOT).contains(query)) return true;
        }
        return false;
    }

    // 反向排序时 .thenComparing 的顺序也要反转，并用空安全的比较器保证排序稳定
    private static Comparator<PanelStack> comparator(int sort, boolean ascending) {
        Comparator<PanelStack> name = Comparator.comparing(PanelStack::getName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(PanelStack::getName);
        Comparator<PanelStack> order = switch (sort) {
            case 1 -> Comparator.comparingInt(PanelStack::getCount).thenComparing(name);
            case 2 -> Comparator.comparing(PanelStack::getRegistryId, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(PanelStack::getRegistryId).thenComparing(name);
            case 3 -> Comparator.comparingLong((PanelStack row) -> row.timestamp).thenComparing(name);
            default -> name;
        };
        return ascending ? order : order.reversed();
    }

    public static boolean matchesPinyin(String itemName, String query) {
        try {
            String lowerQuery = query.toLowerCase(Locale.ROOT);
            PinyinUtil.SearchForms forms = PinyinUtil.searchForms(itemName);
            return forms.full().contains(lowerQuery) || forms.initials().contains(lowerQuery);
        } catch (Exception e) {
            return false;
        }
    }
}
