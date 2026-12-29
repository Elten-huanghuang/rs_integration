package com.huanghuang.rsintegration.feature.patchouli.client;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.world.level.Level;
import vazkii.patchouli.api.IComponentProcessor;
import vazkii.patchouli.api.IVariable;
import vazkii.patchouli.api.IVariableProvider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 动态读取所有归属 {@code key.categories.rsi} 的已注册按键并按使用场景分组排版。
 * 无论默认键位调整、新增/删减按键还是玩家自定义改键，手札内都会自动同步。
 */
public final class KeybindOverviewProcessor implements IComponentProcessor {
    private static final String RSI_CATEGORY = "key.categories.rsi";
    private static final int DEFAULT_PAGE_SIZE = 6;

    private static final List<String> GROUP_CORE = List.of(
            "key.rsi.toggle_progress",
            "key.rsi.bind_machine",
            "key.rsi.bind_nearby",
            "key.rsi.transfer_recipe"
    );
    private static final List<String> GROUP_TERMINAL = List.of(
            "key.rsi.store_all",
            "key.rsi.toggle_mode",
            "key.rsi.fill_storage_search",
            "key.rsi.side_panel",
            "key.rsi.swipe_extract",
            "key.rsi.rs_bulk_transfer"
    );
    private static final List<String> GROUP_JEI = List.of(
            "key.rsi.mod_filter",
            "key.rsi.clear_search",
            "key.rsi.jei_pull_storage",
            "key.rsi.search_curio_slot",
            "key.rsi.jei_give_one",
            "key.rsi.jei_give_stack",
            "key.rsi.jei_drop"
    );
    private static final Set<String> KNOWN_KEYS = collectKnownKeys();

    private String title = "";
    private String body = "";

    @Override
    public void setup(Level level, IVariableProvider variables) {
        String titleKey = variables.has("title")
                ? variables.get("title").asString("patchouli.rs_integration.template.keybinds.title")
                : "patchouli.rs_integration.template.keybinds.title";
        this.title = I18n.exists(titleKey) ? I18n.get(titleKey) : titleKey;

        String intro = variables.has("intro") ? variables.get("intro").asString("") : "";
        String group = variables.has("group") ? variables.get("group").asString("") : "";

        List<KeyMapping> entries;
        if (!group.isEmpty()) {
            entries = collectByGroup(group);
        } else {
            int page = variables.has("page") ? Math.max(0, variables.get("page").asNumber(0).intValue()) : 0;
            int pageSize = variables.has("page_size")
                    ? Math.max(1, variables.get("page_size").asNumber(DEFAULT_PAGE_SIZE).intValue())
                    : DEFAULT_PAGE_SIZE;
            List<KeyMapping> all = collectAllRsiKeyMappings();
            int start = page * pageSize;
            int end = Math.min(all.size(), start + pageSize);
            entries = start < end ? all.subList(start, end) : List.of();
        }

        if (entries.isEmpty()) {
            this.body = I18n.get("patchouli.rs_integration.template.keybinds.empty");
            return;
        }

        StringBuilder sb = new StringBuilder();
        if (!intro.isEmpty()) {
            sb.append(intro).append("$(br2)");
        }
        for (int i = 0; i < entries.size(); i++) {
            KeyMapping mapping = entries.get(i);
            String keyLabel = mapping.isUnbound()
                    ? I18n.get("patchouli.rs_integration.template.keybinds.unbound")
                    : mapping.getTranslatedKeyMessage().getString();
            String desc = I18n.get(mapping.getName());
            sb.append("$(li)$(key)[").append(sanitizeText(keyLabel)).append("]$() ")
                    .append(sanitizeText(desc));
        }
        this.body = sb.toString();
    }

    @Override
    public IVariable process(Level level, String key) {
        return switch (key) {
            case "title" -> IVariable.wrap(title);
            case "body" -> IVariable.wrap(body);
            default -> IVariable.empty();
        };
    }

    private static List<KeyMapping> collectByGroup(String group) {
        Map<String, KeyMapping> byName = new LinkedHashMap<>();
        for (KeyMapping mapping : collectAllRsiKeyMappings()) {
            byName.putIfAbsent(mapping.getName(), mapping);
        }
        List<KeyMapping> result = new ArrayList<>();
        List<String> order = switch (group) {
            case "core" -> GROUP_CORE;
            case "terminal" -> GROUP_TERMINAL;
            case "jei" -> GROUP_JEI;
            default -> List.of();
        };
        for (String name : order) {
            KeyMapping mapping = byName.get(name);
            if (mapping != null) result.add(mapping);
        }
        // 将未来新增、尚未归入固定分组的 RSI 按键自动追加到 JEI/扩展页，避免遗漏。
        if ("jei".equals(group) || "extra".equals(group)) {
            for (Map.Entry<String, KeyMapping> entry : byName.entrySet()) {
                if (!KNOWN_KEYS.contains(entry.getKey())) {
                    result.add(entry.getValue());
                }
            }
        }
        return result;
    }

    private static List<KeyMapping> collectAllRsiKeyMappings() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.options == null || mc.options.keyMappings == null) return List.of();
        List<KeyMapping> result = new ArrayList<>();
        for (KeyMapping mapping : mc.options.keyMappings) {
            if (mapping != null && RSI_CATEGORY.equals(mapping.getCategory())) {
                result.add(mapping);
            }
        }
        return result;
    }

    private static Set<String> collectKnownKeys() {
        Set<String> all = new LinkedHashSet<>();
        all.addAll(GROUP_CORE);
        all.addAll(GROUP_TERMINAL);
        all.addAll(GROUP_JEI);
        return Set.copyOf(all);
    }

    private static String sanitizeText(String raw) {
        if (raw == null) return "";
        return raw.replace("$(", "$ (");
    }
}
