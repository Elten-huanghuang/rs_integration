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
    private long structureRevision = -1;
    private Options lastOptions;
    private ArrayList<PanelStack> orderedProjection = new ArrayList<>();
    private List<PanelStack> projection = List.of();
    private final Map<UUID, Integer> indexById = new HashMap<>();

    private record Options(String search, int view, int sort, boolean ascending) {}

    public List<PanelStack> project(PanelDataModel model, String search, int view, int sort, boolean ascending, boolean canSort) {
        // Ctrl 拖选从已经显示的槽位开始；整个手势沿用该快照，避免增删、数量排序
        // 或 JEI 搜索同步把另一个物品移到指针下。释放时鼠标处理器按当前 UUID 取货。
        if (!canSort && lastOptions != null) return projection;
        Options options = new Options(search, view, sort, ascending);
        if (revision == model.revision() && options.equals(lastOptions)) {
            return projection;
        }
        // 结构未变、筛选排序未变、不按数量/时间戳排序时，
        // 仅替换变动槽位再发布新的不可变快照，跳过全量筛选与 O(N log N) 重排。
        boolean orderIndependentOfQuantity = sort == 0 || sort == 2;
        if (structureRevision == model.structureRevision() && options.equals(lastOptions)
                && orderIndependentOfQuantity
                && !indexById.isEmpty() && tryInPlaceQuantityUpdate(model)) {
            projection = List.copyOf(orderedProjection);
            revision = model.revision();
            return projection;
        }
        List<PanelStack> list = refilterCollection(model.entryValues(), search, view);
        resort(list, sort, ascending);
        orderedProjection = list instanceof ArrayList<PanelStack> arrayList ? arrayList : new ArrayList<>(list);
        projection = List.copyOf(orderedProjection);
        rebuildIndex();
        revision = model.revision();
        structureRevision = model.structureRevision();
        lastOptions = options;
        model.clearDirtyQuantities();
        return projection;
    }

    private boolean tryInPlaceQuantityUpdate(PanelDataModel model) {
        Collection<UUID> dirty = model.dirtyQuantityIds();
        if (dirty.isEmpty()) return true;
        if (dirty.size() > orderedProjection.size() / 2 + 16) return false;
        int[] positions = new int[dirty.size()];
        PanelStack[] replacements = new PanelStack[dirty.size()];
        int count = 0;
        for (UUID id : dirty) {
            PanelStack next = model.getById(id);
            if (next == null) return false;
            Integer pos = indexById.get(id);
            // 数量可能改变名称或 Tooltip，已隐藏的条目也必须重新判断是否进入当前筛选。
            boolean matches = !refilterCollection(List.of(next), lastOptions.search(), lastOptions.view()).isEmpty();
            if (pos == null) {
                if (matches) return false;
                continue;
            }
            if (!matches) return false;
            PanelStack prev = orderedProjection.get(pos);
            // 若自定义物品随数量改名，保守退回完整重排以保证顺序与搜索匹配 100% 准确。
            if (!prev.getName().equals(next.getName())) return false;
            positions[count] = pos;
            replacements[count] = next;
            count++;
        }
        for (int i = 0; i < count; i++) {
            orderedProjection.set(positions[i], replacements[i]);
        }
        model.clearDirtyQuantities();
        return true;
    }

    private void rebuildIndex() {
        indexById.clear();
        for (int i = 0, n = orderedProjection.size(); i < n; i++) {
            indexById.put(orderedProjection.get(i).getId(), i);
        }
    }

    public void clear() {
        lastOptions = null;
        revision = -1;
        structureRevision = -1;
        orderedProjection = new ArrayList<>();
        projection = List.of();
        indexById.clear();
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
    private static void resort(List<PanelStack> list, int sm, boolean asc) {

        // 名称比较器：忽略大小写，再用原始名称保证结果稳定
        Comparator<PanelStack> nameCmp = Comparator
                .comparing(PanelStack::getName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(PanelStack::getName);

        switch (sm) {
            case 0 -> {
                // 按名称
                if (asc) list.sort(nameCmp);
                else list.sort(nameCmp.reversed());
            }
            case 1 -> {
                // 按数量（数量为主，名称为辅）
                Comparator<PanelStack> qtyCmp = Comparator.comparingInt(PanelStack::getCount);
                if (asc) list.sort(qtyCmp.thenComparing(nameCmp));
                else list.sort(qtyCmp.reversed().thenComparing(nameCmp.reversed()));
            }
            case 2 -> {
                // 按注册键排序（与历史侧栏和“ID”标签一致），名称为辅
                Comparator<PanelStack> idCmp = Comparator
                        .comparing(PanelStack::getRegistryId, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(PanelStack::getRegistryId);
                if (asc) list.sort(idCmp.thenComparing(nameCmp));
                else list.sort(idCmp.reversed().thenComparing(nameCmp.reversed()));
            }
            case 3 -> {
                // 按最后修改时间（时间为主，名称为辅）
                Comparator<PanelStack> tsCmp = Comparator.comparingLong(ps -> ps.timestamp);
                if (asc) list.sort(tsCmp.thenComparing(nameCmp));
                else list.sort(tsCmp.reversed().thenComparing(nameCmp.reversed()));
            }
        }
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
