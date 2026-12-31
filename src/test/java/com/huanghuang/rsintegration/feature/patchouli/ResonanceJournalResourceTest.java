package com.huanghuang.rsintegration.feature.patchouli;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 《共振手札》Patchouli 资源防漂移自检：
 * 校验书本配置、双语目录/条目对称性、flag 语法、自定义模板、配方/进度/贴图/按键宏与内部链接有效性。
 */
class ResonanceJournalResourceTest {
    private static final Path RESOURCES = Path.of("src", "main", "resources");
    private static final Path ASSETS = RESOURCES.resolve("assets").resolve("rs_integration");
    private static final Path DATA = RESOURCES.resolve("data").resolve("rs_integration");
    private static final Path BOOK_ROOT = ASSETS.resolve("patchouli_books").resolve("resonance_journal");
    private static final Path BOOK_JSON = DATA.resolve("patchouli_books")
            .resolve("resonance_journal").resolve("book.json");
    private static final Path BOOK_RECIPE = DATA.resolve("recipes").resolve("resonance_journal.json");
    private static final Path TEMPLATES_DIR = BOOK_ROOT.resolve("en_us").resolve("templates");
    private static final Path MAIN_JAVA = Path.of("src", "main", "java");

    private static final Pattern KEY_MACRO = Pattern.compile("\\$\\(k:([^)]+)\\)");
    private static final Pattern LINK_MACRO = Pattern.compile("\\$\\(l:([^)]+)\\)");
    private static final Pattern PATCHOULI_MACRO = Pattern.compile("\\$\\([^)]*\\)");
    private static final int MAX_VISIBLE_ZH_SPOTLIGHT_CHARS = 92;
    private static final int MAX_VISIBLE_ZH_SECTION_CHARS = 115;
    private static final int MAX_VISIBLE_ZH_CRAFTING_CHARS = 60;
    private static final int MAX_VISIBLE_ZH_VISUAL_CHARS = 68;
    private static final int MAX_ZH_ENTRY_TITLE_PX = 94;
    private static final Set<String> DIAGRAM_PAGE_TYPES = Set.of(
            "rs_integration:recipe_switch_demo",
            "rs_integration:route_compare",
            "rs_integration:diagram_magic_network",
            "rs_integration:diagram_void_favor",
            "rs_integration:diagram_maj_compact",
            "rs_integration:diagram_bind_flow",
            "rs_integration:diagram_machine_priority",
            "rs_integration:diagram_chest_sync"
    );

    @Test
    void bookDefinitionRecipeAndAssetsAreValid() throws IOException {
        JsonObject book = readJson(BOOK_JSON);
        JsonObject zhLang = readJson(ASSETS.resolve("lang").resolve("zh_cn.json"));
        JsonObject enLang = readJson(ASSETS.resolve("lang").resolve("en_us.json"));

        for (String keyField : List.of("name", "landing_text", "subtitle")) {
            String langKey = book.get(keyField).getAsString();
            assertTrue(zhLang.has(langKey), "zh_cn.json 缺少 " + langKey);
            assertTrue(enLang.has(langKey), "en_us.json 缺少 " + langKey);
        }

        String modelId = book.get("model").getAsString();
        assertTrue(modelId.startsWith("rs_integration:"));
        Path modelPath = ASSETS.resolve("models").resolve("item")
                .resolve(modelId.substring("rs_integration:".length()) + ".json");
        assertTrue(Files.isRegularFile(modelPath), "缺少书本物品模型: " + modelPath);

        assertAssetExists(book.get("book_texture").getAsString());
        assertAssetExists(book.get("filler_texture").getAsString());
        assertAssetExists(book.get("crafting_texture").getAsString());

        JsonObject recipe = readJson(BOOK_RECIPE);
        JsonArray conditions = recipe.getAsJsonArray("conditions");
        assertNotNull(conditions);
        boolean hasPatchouliCondition = false;
        for (JsonElement element : conditions) {
            JsonObject cond = element.getAsJsonObject();
            if ("forge:mod_loaded".equals(cond.get("type").getAsString())
                    && "patchouli".equals(cond.get("modid").getAsString())) {
                hasPatchouliCondition = true;
            }
        }
        assertTrue(hasPatchouliCondition, "手札合成配方必须带 forge:mod_loaded(patchouli) 条件");

        JsonObject result = recipe.getAsJsonObject("result");
        assertEquals("patchouli:guide_book", result.get("item").getAsString());
        assertEquals(ResonanceJournalIds.BOOK_ID.toString(),
                result.getAsJsonObject("nbt").get("patchouli:book").getAsString());
    }

    @Test
    void langKeysForPatchouliAndControlCenterStayInSync() throws IOException {
        JsonObject zhLang = readJson(ASSETS.resolve("lang").resolve("zh_cn.json"));
        JsonObject enLang = readJson(ASSETS.resolve("lang").resolve("en_us.json"));

        Set<String> zhKeys = filterJournalKeys(zhLang);
        Set<String> enKeys = filterJournalKeys(enLang);
        assertFalse(zhKeys.isEmpty());
        assertEquals(zhKeys, enKeys, "zh_cn.json 与 en_us.json 的手札语言键不一致");
        assertTrue(zhLang.has("rsi.center.journal"));
        assertTrue(enLang.has("rsi.center.journal"));
    }

    @Test
    void templatesReferenceExistingProcessorsAssetsAndLangKeys() throws IOException {
        JsonObject zhLang = readJson(ASSETS.resolve("lang").resolve("zh_cn.json"));
        JsonObject enLang = readJson(ASSETS.resolve("lang").resolve("en_us.json"));

        Set<String> templateNames = listRelativeJsonPaths(TEMPLATES_DIR);
        assertFalse(templateNames.isEmpty(), "应至少包含一个自定义模板");

        for (String rel : templateNames) {
            JsonObject tpl = readJson(TEMPLATES_DIR.resolve(rel));
            if (tpl.has("processor")) {
                String className = tpl.get("processor").getAsString();
                Path sourceFile = MAIN_JAVA.resolve(className.replace('.', '/') + ".java");
                assertTrue(Files.isRegularFile(sourceFile), "模板处理器源码不存在: " + className);
            }
            JsonArray components = tpl.getAsJsonArray("components");
            assertNotNull(components, "模板缺少 components: " + rel);
            for (JsonElement element : components) {
                JsonObject comp = element.getAsJsonObject();
                String type = comp.get("type").getAsString();
                if ("patchouli:image".equals(type) && comp.has("image")) {
                    assertAssetExists(comp.get("image").getAsString());
                }
                if (comp.has("text")) {
                    String text = comp.get("text").getAsString();
                    if (text.startsWith("patchouli.rs_integration.")) {
                        assertTrue(zhLang.has(text), "zh_cn.json 缺少模板键: " + text);
                        assertTrue(enLang.has(text), "en_us.json 缺少模板键: " + text);
                    }
                }
            }
        }
    }

    @Test
    void machinePriorityLinksOpenLocalizedCardDiagram() throws IOException {
        JsonArray components = readJson(TEMPLATES_DIR.resolve("diagram_machine_priority.json"))
                .getAsJsonArray("components");
        JsonObject image = components.asList().stream().map(JsonElement::getAsJsonObject)
                .filter(c -> "patchouli:image".equals(c.get("type").getAsString())).findFirst().orElseThrow();
        assertEquals("#image", image.get("image").getAsString());
        double scale = image.get("scale").getAsDouble();
        assertTrue(scale > 0 && image.get("width").getAsInt() * scale <= 116);
        for (String lang : List.of("zh_cn", "en_us")) {
            Path entries = BOOK_ROOT.resolve(lang).resolve("entries");
            JsonObject control = readJson(entries.resolve("getting_started/control_center.json"));
            assertTrue(control.toString().contains("$(l:recursive_crafting/binding_basics#priority)"));
            JsonObject page = readJson(entries.resolve("recursive_crafting/binding_basics.json"))
                    .getAsJsonArray("pages").asList().stream().map(JsonElement::getAsJsonObject)
                    .filter(p -> p.has("anchor") && "priority".equals(p.get("anchor").getAsString()))
                    .findFirst().orElseThrow();
            assertEquals("rs_integration:diagram_machine_priority", page.get("type").getAsString());
            String path = "textures/gui/patchouli/machine_priority_" + lang + ".png";
            assertEquals("rs_integration:" + path, page.get("image").getAsString());
            var png = ImageIO.read(ASSETS.resolve(path).toFile());
            assertEquals(png.getWidth(), image.get("width").getAsInt());
            assertEquals(png.getHeight(), image.get("height").getAsInt());
        }
    }

    @Test
    void bilingualCategoriesEntriesReferencesAndFlagsAreConsistent() throws IOException {
        JsonObject zhLang = readJson(ASSETS.resolve("lang").resolve("zh_cn.json"));
        JsonObject enLang = readJson(ASSETS.resolve("lang").resolve("en_us.json"));

        Set<String> zhCats = listRelativeJsonPaths(BOOK_ROOT.resolve("zh_cn").resolve("categories"));
        Set<String> enCats = listRelativeJsonPaths(BOOK_ROOT.resolve("en_us").resolve("categories"));
        assertEquals(zhCats, enCats, "中英文分类文件集合不一致");

        Set<String> zhEntries = listRelativeJsonPaths(BOOK_ROOT.resolve("zh_cn").resolve("entries"));
        Set<String> enEntries = listRelativeJsonPaths(BOOK_ROOT.resolve("en_us").resolve("entries"));
        assertEquals(zhEntries, enEntries, "中英文条目文件集合不一致");

        Set<String> validCategoryIds = new HashSet<>();
        for (String rel : zhCats) {
            validCategoryIds.add("rs_integration:" + stripJson(rel));
        }
        Set<String> validEntryIds = new HashSet<>();
        for (String rel : zhEntries) {
            validEntryIds.add(stripJson(rel));
        }

        assertFalse(validEntryIds.contains("secrets/skip_life"), "不应收录纯进度彩蛋 skip_life");
        assertTrue(validEntryIds.contains("getting_started/troubleshooting_faq"), "应包含常见问题排错条目");
        assertTrue(validEntryIds.contains("getting_started/storage_network_setup"), "应包含 RS / 超越维度搭建入门条目");
        assertFalse(validEntryIds.contains("world_compendium/loaded_mods_overview"), "不应保留纯文本重复总览条目");
        assertTrue(validEntryIds.contains("secrets/huang_love_doll"));
        assertTrue(validEntryIds.contains("secrets/goose_doll"));
        assertTrue(validEntryIds.contains("secrets/lovin_doll"));
        assertTrue(validEntryIds.contains("secrets/kk_doll"));
        assertTrue(validEntryIds.contains("secrets/phoebe_doll"));

        // 校验欢迎页与 LiveStatusProcessor 中的内部跳转链接均真实存在。
        for (JsonObject langObj : List.of(zhLang, enLang)) {
            Matcher landingLinks = LINK_MACRO.matcher(langObj.get("patchouli.rs_integration.journal.landing").getAsString());
            while (landingLinks.find()) {
                String id = normalizeEntryLink(landingLinks.group(1));
                assertTrue(validEntryIds.contains(id), "欢迎页内链指向不存在的条目: " + id);
            }
        }
        String liveSrc = Files.readString(MAIN_JAVA.resolve(
                "com/huanghuang/rsintegration/feature/patchouli/client/LiveStatusProcessor.java"), StandardCharsets.UTF_8);
        Matcher liveLinkMatcher = Pattern.compile("\"([a-z0-9_]+/[a-z0-9_]+)\"").matcher(liveSrc);
        while (liveLinkMatcher.find()) {
            String id = liveLinkMatcher.group(1);
            assertTrue(validEntryIds.contains(id), "LiveStatusProcessor 指向不存在的条目: " + id);
        }

        Map<String, Map<String, Integer>> templateTagMaxWidths = loadTemplateTagMaxWidths();
        Set<String> referencedRsiFlags = new HashSet<>();

        for (String lang : List.of("zh_cn", "en_us")) {
            Path catDir = BOOK_ROOT.resolve(lang).resolve("categories");
            for (String rel : zhCats) {
                JsonObject cat = readJson(catDir.resolve(rel));
                assertNotRawLangKey(cat.get("name").getAsString(), lang + "/categories/" + rel);
                assertValidIcon(cat.get("icon").getAsString(), lang + "/categories/" + rel);
                if (cat.has("flag")) {
                    assertValidPatchouliFlag(cat.get("flag").getAsString(), lang + "/categories/" + rel);
                }
                if (cat.has("parent")) {
                    String parentId = cat.get("parent").getAsString();
                    assertTrue(validCategoryIds.contains(parentId),
                            "子分类指向不存在的父分类 " + parentId + " (" + lang + "/categories/" + rel + ")");
                    assertNotEquals("rs_integration:" + stripJson(rel), parentId,
                            "分类不能把自己设为父分类: " + parentId);
                }
                if ("secrets.json".equals(rel)) {
                    assertTrue(cat.has("secret") && cat.get("secret").getAsBoolean(),
                            "彩蛋分类必须标记 secret=true: " + lang);
                }
            }

            Path entryDir = BOOK_ROOT.resolve(lang).resolve("entries");
            for (String rel : zhEntries) {
                String context = lang + "/entries/" + rel;
                JsonObject entry = readJson(entryDir.resolve(rel));
                String entryName = entry.get("name").getAsString();
                assertNotRawLangKey(entryName, context);
                assertValidIcon(entry.get("icon").getAsString(), context);
                if ("zh_cn".equals(lang)) {
                    boolean italic = entry.has("priority") && entry.get("priority").getAsBoolean();
                    int px = estimateTitlePxWidth(entryName, italic);
                    assertTrue(px <= MAX_ZH_ENTRY_TITLE_PX,
                            "中文条目名过长会冲出书页右边框（" + px + "px > " + MAX_ZH_ENTRY_TITLE_PX
                                    + "px）：" + entryName + " (" + context + ")");
                }

                String catId = entry.get("category").getAsString();
                assertTrue(validCategoryIds.contains(catId), "条目引用了不存在的分类 " + catId + " (" + context + ")");

                if ("world_compendium/create.json".equals(rel)) {
                    assertEquals(ResonanceJournalIds.FLAG_CREATE, entry.get("flag").getAsString(), context);
                    assertEquals("rs_integration:world_tech", catId, context);
                }
                if (rel.startsWith("secrets/")) {
                    assertEquals("rs_integration:secrets", catId, context);
                    assertTrue(entry.has("secret") && entry.get("secret").getAsBoolean(),
                            "彩蛋条目必须标记 secret=true: " + context);
                    assertFalse(entry.has("read_by_default") && entry.get("read_by_default").getAsBoolean(),
                            "彩蛋条目解锁后应保留未读提示: " + context);
                } else {
                    assertTrue(entry.has("read_by_default") && entry.get("read_by_default").getAsBoolean(),
                            "常规条目应设为 read_by_default=true，避免满屏未读感叹号: " + context);
                }
                if (entry.has("flag")) {
                    String f = entry.get("flag").getAsString();
                    assertValidPatchouliFlag(f, context);
                    collectRsiFlags(f, referencedRsiFlags);
                }
                if (entry.has("advancement")) {
                    assertAdvancementExists(entry.get("advancement").getAsString(), context);
                }

                JsonArray pages = entry.getAsJsonArray("pages");
                assertNotNull(pages, "条目缺少 pages: " + context);
                assertFalse(pages.isEmpty(), "条目 pages 为空: " + context);
                assertEquals(0, pages.size() % 2, "条目页数应为偶数以保持双页对称: " + context);

                if (entry.has("extra_recipe_mappings")) {
                    JsonObject mappings = entry.getAsJsonObject("extra_recipe_mappings");
                    for (String mapKey : mappings.keySet()) {
                        int mappedPage = mappings.get(mapKey).getAsInt();
                        assertTrue(mappedPage >= 0 && mappedPage < pages.size(),
                                "extra_recipe_mappings 页码越界 " + mapKey + "=" + mappedPage + " (" + context + ")");
                    }
                }

                for (int pageIndex = 0; pageIndex < pages.size(); pageIndex++) {
                    JsonObject page = pages.get(pageIndex).getAsJsonObject();
                    if (page.has("flag")) {
                        String f = page.get("flag").getAsString();
                        assertValidPatchouliFlag(f, context);
                        collectRsiFlags(f, referencedRsiFlags);
                    }
                    if (page.has("advancement")) {
                        assertAdvancementExists(page.get("advancement").getAsString(), context);
                    }

                    String type = page.get("type").getAsString();
                    if ("patchouli:text".equals(type) && pageIndex > 0) {
                        assertFalse(page.has("title"),
                                "非首页禁止使用无分割线的 patchouli:text title，请改用 spotlight 或模板 (" + context + ")");
                    }
                    if ("zh_cn".equals(lang) && page.has("text")) {
                        String visible = PATCHOULI_MACRO.matcher(page.get("text").getAsString()).replaceAll("");
                        int limit;
                        if ("patchouli:spotlight".equals(type)) {
                            limit = MAX_VISIBLE_ZH_SPOTLIGHT_CHARS;
                        } else if ("patchouli:crafting".equals(type)) {
                            limit = MAX_VISIBLE_ZH_CRAFTING_CHARS;
                        } else if ("patchouli:multiblock".equals(type) || DIAGRAM_PAGE_TYPES.contains(type)) {
                            limit = MAX_VISIBLE_ZH_VISUAL_CHARS;
                        } else {
                            limit = MAX_VISIBLE_ZH_SECTION_CHARS;
                        }
                        assertTrue(visible.length() <= limit,
                                "中文单页正文过长（" + visible.length() + " > " + limit
                                        + " 字），避免阅读疲劳与溢出 (" + context + " p" + pageIndex + ")");
                    }
                    if ("patchouli:multiblock".equals(type)) {
                        assertValidMultiblockPage(page, context + " p" + pageIndex);
                    }
                    if (type.startsWith("rs_integration:")) {
                        String tplName = type.substring("rs_integration:".length()) + ".json";
                        assertTrue(Files.isRegularFile(TEMPLATES_DIR.resolve(tplName)),
                                "引用了不存在的自定义模板 " + type + " (" + context + ")");
                        Map<String, Integer> tagLimits = templateTagMaxWidths.get(type);
                        if (tagLimits != null) {
                            for (Map.Entry<String, Integer> e : tagLimits.entrySet()) {
                                if (page.has(e.getKey())) {
                                    String val = page.get(e.getKey()).getAsString();
                                    int px = estimateTitlePxWidth(val, false);
                                    assertTrue(px <= e.getValue(),
                                            "图解模板标签 " + e.getKey() + "=\"" + val + "\" 宽度 " + px
                                                    + "px 超过单行上限 " + e.getValue() + "px，会换行压框 ("
                                                    + context + " p" + pageIndex + ")");
                                }
                            }
                        }
                    }
                    if ("patchouli:crafting".equals(type)) {
                        if (page.has("recipe")) assertRecipeExists(page.get("recipe").getAsString(), context);
                        if (page.has("recipe2")) assertRecipeExists(page.get("recipe2").getAsString(), context);
                    }
                    if ("patchouli:image".equals(type) && page.has("images")) {
                        for (JsonElement img : page.getAsJsonArray("images")) {
                            assertAssetExists(img.getAsString());
                        }
                    }
                    if ("patchouli:relations".equals(type) && page.has("entries")) {
                        for (JsonElement target : page.getAsJsonArray("entries")) {
                            String id = normalizeEntryLink(target.getAsString());
                            assertTrue(validEntryIds.contains(id),
                                    "relations 指向不存在的条目 " + id + " (" + context + ")");
                        }
                    }

                    for (String text : collectStringFields(page)) {
                        assertFalse(text.contains("$$"),
                                "Patchouli 正文不应出现 $$，单 $ 即可直接显示 (" + context + ")");
                        Matcher km = KEY_MACRO.matcher(text);
                        while (km.find()) {
                            String keyName = km.group(1);
                            assertTrue(zhLang.has(keyName), "zh_cn.json 缺少按键宏键 " + keyName + " (" + context + ")");
                            assertTrue(enLang.has(keyName), "en_us.json 缺少按键宏键 " + keyName + " (" + context + ")");
                        }
                        Matcher lm = LINK_MACRO.matcher(text);
                        while (lm.find()) {
                            String target = lm.group(1);
                            if (target.startsWith("http://") || target.startsWith("https://")) continue;
                            String id = normalizeEntryLink(target);
                            assertTrue(validEntryIds.contains(id),
                                    "内部链接 $(l:" + target + ") 未匹配到条目 (" + context + ")");
                        }
                    }
                }
            }
        }

        // 校验 PatchouliFlagSync 同步的每一个本模组动态标志均在手札中被真实引用，防止死标志漂移。
        for (String flag : List.of(
                ResonanceJournalIds.FLAG_UNIFIED_DISK,
                ResonanceJournalIds.FLAG_NATIVE_PATTERN,
                ResonanceJournalIds.FLAG_PATTERN_BUTTON,
                ResonanceJournalIds.FLAG_GOETY_CAULDRON,
                ResonanceJournalIds.FLAG_CREATE,
                ResonanceJournalIds.FLAG_BINDING,
                ResonanceJournalIds.FLAG_FOOD_ORDER,
                ResonanceJournalIds.FLAG_AUTO_EAT,
                ResonanceJournalIds.FLAG_CONTAINER_TRANSFER,
                ResonanceJournalIds.FLAG_DISK_MANIPULATOR,
                ResonanceJournalIds.FLAG_JEI_INTEGRATION,
                ResonanceJournalIds.FLAG_UPDATE_CHECK,
                ResonanceJournalIds.FLAG_STORAGE_BACKENDS,
                ResonanceJournalIds.FLAG_PHOEBE,
                ResonanceJournalIds.FLAG_LOVIN_ACTIVE
        )) {
            assertTrue(referencedRsiFlags.contains(flag),
                    "PatchouliFlagSync 同步了动态标志 " + flag + "，但手札中没有任何条目或页面引用它");
        }
    }

    private static void collectRsiFlags(String flagExpr, Set<String> out) {
        String body = (flagExpr.startsWith("&") || flagExpr.startsWith("|")) ? flagExpr.substring(1) : flagExpr;
        for (String part : body.split(",")) {
            String trimmed = part.startsWith("!") ? part.substring(1) : part;
            if (trimmed.startsWith("rs_integration:")) {
                out.add(trimmed);
            }
        }
    }

    @Test
    void relationsPagesHideWheneverAnyLinkedEntryIsHidden() throws IOException {
        // Patchouli 在构建 patchouli:relations 页时会直接索引目标条目；目标被 flag 隐藏时
        // 若关联页仍然可见，整本书会构建失败并退化成空内容。这里按 Patchouli 的布尔
        // flag 语义做一次穷举，保证“关联页可见 => 每个目标条目都可见”。
        for (String lang : List.of("zh_cn", "en_us")) {
            Path entryDir = BOOK_ROOT.resolve(lang).resolve("entries");
            Map<String, JsonObject> entries = new HashMap<>();
            for (String rel : listRelativeJsonPaths(entryDir)) {
                entries.put(stripJson(rel), readJson(entryDir.resolve(rel)));
            }
            for (Map.Entry<String, JsonObject> entry : entries.entrySet()) {
                JsonArray pages = entry.getValue().getAsJsonArray("pages");
                for (int pageIndex = 0; pageIndex < pages.size(); pageIndex++) {
                    JsonObject page = pages.get(pageIndex).getAsJsonObject();
                    if (!"patchouli:relations".equals(page.get("type").getAsString())
                            || !page.has("entries")) {
                        continue;
                    }
                    String pageFlag = page.has("flag") ? page.get("flag").getAsString() : "";
                    List<String> targetFlags = new ArrayList<>();
                    for (JsonElement targetEl : page.getAsJsonArray("entries")) {
                        String targetId = normalizeEntryLink(targetEl.getAsString());
                        JsonObject target = entries.get(targetId);
                        assertNotNull(target, "relations 指向不存在的条目 " + targetId
                                + " (" + lang + "/rs_integration:" + entry.getKey() + ")");
                        if (target.has("flag")) {
                            targetFlags.add(target.get("flag").getAsString());
                        }
                    }
                    if (targetFlags.isEmpty()) {
                        continue;
                    }
                    Set<String> atoms = new TreeSet<>();
                    collectFlagAtoms(pageFlag, atoms);
                    targetFlags.forEach(flag -> collectFlagAtoms(flag, atoms));
                    List<String> atomList = new ArrayList<>(atoms);
                    int combinations = 1 << atomList.size();
                    for (int mask = 0; mask < combinations; mask++) {
                        Map<String, Boolean> values = new HashMap<>();
                        for (int i = 0; i < atomList.size(); i++) {
                            values.put(atomList.get(i), (mask & (1 << i)) != 0);
                        }
                        if (!pageFlag.isEmpty() && !evaluateFlag(pageFlag, values)) {
                            continue;
                        }
                        for (String targetFlag : targetFlags) {
                            assertTrue(evaluateFlag(targetFlag, values),
                                    "relations 页缺少目标条目的显示条件，目标隐藏时会导致整本书加载失败: "
                                            + lang + "/rs_integration:" + entry.getKey() + " p" + pageIndex);
                        }
                    }
                }
            }
        }
    }

    private static void collectFlagAtoms(String flag, Set<String> atoms) {
        if (flag == null || flag.isBlank()) {
            return;
        }
        String value = flag.trim();
        if (value.startsWith("&") || value.startsWith("|")) {
            String rest = value.substring(1).replace("&", "").replace("|", "");
            for (String part : rest.split(",")) {
                collectFlagAtoms(part, atoms);
            }
            return;
        }
        if (value.startsWith("!")) {
            value = value.substring(1);
        }
        if (!value.isBlank()) {
            atoms.add(value.trim().toLowerCase(Locale.ROOT));
        }
    }

    private static boolean evaluateFlag(String flag, Map<String, Boolean> values) {
        String value = flag.trim();
        if (value.startsWith("&")) {
            String rest = value.substring(1).replace("&", "").replace("|", "");
            for (String part : rest.split(",")) {
                if (!evaluateFlag(part, values)) {
                    return false;
                }
            }
            return true;
        }
        if (value.startsWith("|")) {
            String rest = value.substring(1).replace("&", "").replace("|", "");
            for (String part : rest.split(",")) {
                if (evaluateFlag(part, values)) {
                    return true;
                }
            }
            return false;
        }
        boolean expected = true;
        if (value.startsWith("!")) {
            expected = false;
            value = value.substring(1);
        }
        return values.getOrDefault(value.trim().toLowerCase(Locale.ROOT), false) == expected;
    }

    @Test
    void optionalModPagesAreGuardedAgainstMissingModCrashes() throws IOException {
        Set<String> alwaysPresentNamespaces = Set.of("minecraft", "rs_integration", "patchouli");
        for (String lang : List.of("zh_cn", "en_us")) {
            Path entryDir = BOOK_ROOT.resolve(lang).resolve("entries");
            for (String rel : listRelativeJsonPaths(entryDir)) {
                JsonObject entry = readJson(entryDir.resolve(rel));
                String entryFlag = entry.has("flag") ? entry.get("flag").getAsString() : "";
                JsonArray pages = entry.getAsJsonArray("pages");
                for (int i = 0; i < pages.size(); i++) {
                    JsonObject page = pages.get(i).getAsJsonObject();
                    String pageFlag = page.has("flag") ? page.get("flag").getAsString() : "";
                    String type = page.get("type").getAsString();
                    List<String> referencedIds = new ArrayList<>();
                    if ("patchouli:multiblock".equals(type) && page.has("multiblock")) {
                        JsonObject mapping = page.getAsJsonObject("multiblock").getAsJsonObject("mapping");
                        for (String key : mapping.keySet()) {
                            referencedIds.add(mapping.get(key).getAsString());
                        }
                    } else if ("patchouli:spotlight".equals(type) && page.has("item")) {
                        referencedIds.add(page.get("item").getAsString());
                    }
                    for (String rawId : referencedIds) {
                        int colon = rawId.indexOf(':');
                        if (colon <= 0) continue;
                        String ns = rawId.substring(0, colon).toLowerCase(Locale.ROOT);
                        if (alwaysPresentNamespaces.contains(ns)) continue;
                        // 要求当 mod:<ns> 为 false 时，条目或页面至少有一方被隐藏，防止缺模组时 Patchouli 构建崩溃。
                        String modAtom = "mod:" + ns;
                        Set<String> atoms = new TreeSet<>();
                        collectFlagAtoms(entryFlag, atoms);
                        collectFlagAtoms(pageFlag, atoms);
                        assertTrue(atoms.contains(modAtom),
                                "页面引用了可选模组 " + rawId + " 但缺少 " + modAtom + " 保护，缺模组会导致书本崩溃: "
                                        + lang + "/" + rel + " p" + i);
                        Map<String, Boolean> withoutMod = new HashMap<>();
                        for (String atom : atoms) {
                            withoutMod.put(atom, !atom.equals(modAtom));
                        }
                        boolean visibleWithoutMod = (entryFlag.isEmpty() || evaluateFlag(entryFlag, withoutMod))
                                && (pageFlag.isEmpty() || evaluateFlag(pageFlag, withoutMod));
                        assertFalse(visibleWithoutMod,
                                "缺少可选模组 " + ns + " 时页面仍会构建，可能导致书本崩溃: "
                                        + lang + "/" + rel + " p" + i);
                    }
                }
            }

            // 穷举后端安装与归墟盘开关：可见页数保持偶数，且只有启用时推荐归墟盘。
            JsonObject setup = readJson(entryDir.resolve("getting_started/storage_network_setup.json"));
            JsonArray setupPages = setup.getAsJsonArray("pages");
            // 同一 RS 3D 示意与升级页按正/反条件成对，原始页数也是偶数；
            // 两个示意除 flag 外必须完全相同，不允许为了布局增加另一份事实。
            var diagrams = new ArrayList<JsonObject>();
            for (JsonElement el : setupPages) {
                JsonObject page = el.getAsJsonObject();
                if ("patchouli:multiblock".equals(page.get("type").getAsString())) {
                    JsonObject diagram = page.deepCopy();
                    diagram.remove("flag");
                    diagrams.add(diagram);
                }
            }
            assertEquals(2, diagrams.size());
            assertEquals(diagrams.get(0), diagrams.get(1));
            for (boolean hasRs : new boolean[]{false, true}) {
                for (boolean hasBd : new boolean[]{false, true}) {
                    for (boolean diskEnabled : new boolean[]{false, true}) {
                        Map<String, Boolean> env = Map.of(
                                "mod:refinedstorage", hasRs,
                                "mod:beyonddimensions", hasBd,
                                ResonanceJournalIds.FLAG_UNIFIED_DISK, hasRs && diskEnabled);
                        int visible = 0;
                        int diskRecommendations = 0;
                        int visibleDiagrams = 0;
                        for (JsonElement el : setupPages) {
                            JsonObject page = el.getAsJsonObject();
                            if (!page.has("flag") || evaluateFlag(page.get("flag").getAsString(), env)) {
                                visible++;
                                if ("patchouli:multiblock".equals(page.get("type").getAsString())) visibleDiagrams++;
                                if (page.has("text") && page.get("text").getAsString()
                                        .contains("$(l:resonance_artifacts/unified_storage_disk)")) {
                                    diskRecommendations++;
                                }
                            }
                        }
                        assertTrue(visible >= 2 && visible % 2 == 0,
                                "storage_network_setup 可见页数应为非零偶数，实际=" + visible);
                        assertEquals(hasRs ? 1 : 0, visibleDiagrams);
                        assertEquals(hasRs && diskEnabled ? 1 : 0, diskRecommendations);
                    }
                }
            }
        }
    }

    @Test
    void controlCenterJournalButtonClearsTabsDividerAndReturnButton() {
        for (int width = 510; width <= 2400; width++) {
            var nav = ControlCenterChrome.centerHeader(17, 9, width);
            int journalX = nav.returnX() - 28;
            assertTrue(journalX >= nav.wellX() + nav.wellW() + 6, "手札按钮与页签重叠，width=" + width);
            assertTrue(journalX + 18 <= nav.returnX() - 6, "手札按钮与分割线/返回键重叠，width=" + width);
        }
    }

    private static Map<String, Map<String, Integer>> loadTemplateTagMaxWidths() throws IOException {
        Map<String, Map<String, Integer>> result = new HashMap<>();
        for (String rel : listRelativeJsonPaths(TEMPLATES_DIR)) {
            JsonObject tpl = readJson(TEMPLATES_DIR.resolve(rel));
            Map<String, Integer> limits = new HashMap<>();
            for (JsonElement el : tpl.getAsJsonArray("components")) {
                JsonObject comp = el.getAsJsonObject();
                if ("patchouli:text".equals(comp.get("type").getAsString())
                        && comp.has("text") && comp.has("max_width")) {
                    String var = comp.get("text").getAsString();
                    if (var.startsWith("#")) {
                        limits.put(var.substring(1), comp.get("max_width").getAsInt());
                    }
                }
            }
            if (!limits.isEmpty()) {
                result.put("rs_integration:" + stripJson(rel), limits);
            }
        }
        return result;
    }

    private static int estimateTitlePxWidth(String name, boolean italic) {
        int width = 0;
        for (int i = 0; i < name.length(); i++) {
            width += name.charAt(i) > 127 ? 10 : 6;
        }
        return width + (italic ? 4 : 0);
    }

    private static void assertValidIcon(String icon, String context) {
        assertFalse(icon.isBlank(), "icon 不能为空: " + context);
        assertNotEquals("rs_integration:resonance_journal", icon,
                "手札本体不是普通物品 ID，不能直接作为 icon，请使用 patchouli:guide_book NBT 或有效物品: " + context);
        String itemId = icon.contains("{") ? icon.substring(0, icon.indexOf('{')) : icon;
        if (itemId.endsWith(".png")) {
            assertAssetExists(itemId);
            return;
        }
        if (itemId.startsWith("rs_integration:")) {
            String path = itemId.substring("rs_integration:".length());
            Path modelPath = ASSETS.resolve("models").resolve("item").resolve(path + ".json");
            assertTrue(Files.isRegularFile(modelPath),
                    "icon 引用了不存在的本模组物品模型 " + itemId + " (" + context + ")");
        }
    }

    private static void assertValidMultiblockPage(JsonObject page, String context) {
        assertTrue(page.has("multiblock") && page.get("multiblock").isJsonObject(),
                "multiblock 页缺少 multiblock 定义: " + context);
        JsonObject mb = page.getAsJsonObject("multiblock");
        JsonArray pattern = mb.getAsJsonArray("pattern");
        JsonObject mapping = mb.getAsJsonObject("mapping");
        assertNotNull(pattern, "multiblock 缺少 pattern: " + context);
        assertNotNull(mapping, "multiblock 缺少 mapping: " + context);
        assertFalse(pattern.isEmpty(), "multiblock pattern 为空: " + context);
        boolean hasOrigin = false;
        for (JsonElement layerEl : pattern) {
            JsonArray layer = layerEl.getAsJsonArray();
            assertTrue(layer.size() >= 3,
                    "multiblock 每层至少需 3 行水平留白，避免 Patchouli 过度放大压住正文: " + context);
            for (JsonElement rowEl : layer) {
                String row = rowEl.getAsString();
                assertTrue(row.length() >= 3,
                        "multiblock 每行至少需 3 列水平留白，避免 Patchouli 过度放大压住正文: " + context);
                for (int i = 0; i < row.length(); i++) {
                    char c = row.charAt(i);
                    if (c == '0') hasOrigin = true;
                    if (c == ' ' || c == '_') continue;
                    assertTrue(mapping.has(String.valueOf(c)),
                            "multiblock mapping 缺少符号 '" + c + "' (" + context + ")");
                }
            }
        }
        assertTrue(hasOrigin, "multiblock pattern 必须包含中心锚点 '0': " + context);
    }

    private static void assertNotRawLangKey(String name, String context) {
        assertFalse(name.isBlank(), "名称不能为空: " + context);
        assertFalse(name.startsWith("item.") || name.startsWith("block.")
                        || name.startsWith("advancement.") || name.startsWith("patchouli."),
                "条目/分类名不得裸露未翻译语言键: " + name + " (" + context + ")");
    }

    private static void assertValidPatchouliFlag(String flag, String context) {
        assertFalse(flag.isBlank(), "flag 不能为空: " + context);
        if (flag.startsWith("&") || flag.startsWith("|")) {
            String rest = flag.substring(1);
            assertFalse(rest.contains("&") || rest.contains("|"),
                    "Patchouli 复合 flag 必须使用前缀 &/| + 逗号分隔，发现中缀运算符: " + flag + " (" + context + ")");
            for (String part : rest.split(",")) {
                assertFalse(part.isBlank(), "复合 flag 中存在空项: " + flag + " (" + context + ")");
            }
        } else {
            assertFalse(flag.contains("&") || flag.contains("|") || flag.contains(","),
                    "Patchouli 复合 flag 必须以 & 或 | 开头: " + flag + " (" + context + ")");
        }
    }

    private static void assertAssetExists(String resourceLocation) {
        if (!resourceLocation.startsWith("rs_integration:")) return;
        Path path = ASSETS.resolve(resourceLocation.substring("rs_integration:".length()));
        assertTrue(Files.isRegularFile(path), "缺少资源文件: " + path);
    }

    private static void assertRecipeExists(String recipeId, String context) {
        if (!recipeId.startsWith("rs_integration:")) return;
        Path path = DATA.resolve("recipes")
                .resolve(recipeId.substring("rs_integration:".length()) + ".json");
        assertTrue(Files.isRegularFile(path), "缺少配方文件 " + recipeId + " (" + context + ")");
    }

    private static void assertAdvancementExists(String advId, String context) {
        if (!advId.startsWith("rs_integration:")) return;
        Path path = DATA.resolve("advancements")
                .resolve(advId.substring("rs_integration:".length()) + ".json");
        assertTrue(Files.isRegularFile(path), "缺少进度文件 " + advId + " (" + context + ")");
    }

    private static String normalizeEntryLink(String raw) {
        String id = raw.startsWith("rs_integration:") ? raw.substring("rs_integration:".length()) : raw;
        int anchor = id.indexOf('#');
        return anchor >= 0 ? id.substring(0, anchor) : id;
    }

    private static List<String> collectStringFields(JsonObject obj) {
        List<String> texts = new ArrayList<>();
        for (String key : obj.keySet()) {
            JsonElement val = obj.get(key);
            if (val.isJsonPrimitive() && val.getAsJsonPrimitive().isString()) {
                texts.add(val.getAsString());
            }
        }
        return texts;
    }

    private static Set<String> filterJournalKeys(JsonObject lang) {
        Set<String> keys = new TreeSet<>();
        for (String key : lang.keySet()) {
            if (key.startsWith("patchouli.rs_integration.")) {
                keys.add(key);
            }
        }
        return keys;
    }

    private static Set<String> listRelativeJsonPaths(Path root) throws IOException {
        Set<String> paths = new TreeSet<>();
        try (Stream<Path> stream = Files.walk(root)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".json"))
                    .forEach(p -> paths.add(root.relativize(p).toString().replace('\\', '/')));
        }
        return paths;
    }

    private static String stripJson(String relPath) {
        return relPath.endsWith(".json") ? relPath.substring(0, relPath.length() - 5) : relPath;
    }

    private static JsonObject readJson(Path path) throws IOException {
        assertTrue(Files.isRegularFile(path), "缺少 JSON 文件: " + path);
        String content = Files.readString(path, StandardCharsets.UTF_8);
        return JsonParser.parseString(content).getAsJsonObject();
    }
}
