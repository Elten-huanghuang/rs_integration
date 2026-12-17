package com.huanghuang.rsintegration.crafting.ui;

import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.stream.JsonReader;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** 客户端计划界面的输出目的地、配方选择、材料选择和递归禁用偏好。 */
public final class CraftingPlanPreferences {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int MAX_ENTRIES = 4_096;

    private CraftingPlanPreferences() {}

    public record Snapshot(OutputDestination outputDestination,
                    Map<String, RecipeChoice> recipeChoices,
                    Map<String, ItemStack> ingredientChoices,
                    Set<String> excludedRecipes,
                    MaterialSourceSelection materialSources) {
        public Snapshot {            materialSources = materialSources == null ? MaterialSourceSelection.ALL : materialSources;
            outputDestination = outputDestination == null
                    ? OutputDestination.RS_NETWORK : outputDestination;
            recipeChoices = recipeChoices == null
                    ? Map.of() : Map.copyOf(recipeChoices);
            ingredientChoices = immutableItems(ingredientChoices);
            excludedRecipes = excludedRecipes == null
                    ? Set.of() : Set.copyOf(excludedRecipes);
        }

        public Snapshot(OutputDestination outputDestination, Map<String, RecipeChoice> recipeChoices,                 Map<String, ItemStack> ingredientChoices, Set<String> excludedRecipes) {
            this(outputDestination, recipeChoices, ingredientChoices, excludedRecipes,
                    MaterialSourceSelection.ALL);
        }

        public static Snapshot empty() {            return new Snapshot(OutputDestination.RS_NETWORK, Map.of(), Map.of(), Set.of());
        }

        public PlanningPreferences toPlanningPreferences() {            Set<ResourceLocation> excluded = new LinkedHashSet<>();
            for (String value : excludedRecipes) {
                ResourceLocation id = ResourceLocation.tryParse(value);
                if (id != null) excluded.add(id);
            }
            return new PlanningPreferences(recipeChoices, ingredientChoices, excluded, materialSources);
        }
    }

    public static synchronized Snapshot load(Path path) {        if (path == null || !Files.isRegularFile(path)) return Snapshot.empty();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            JsonObject root = GSON.fromJson(reader, JsonObject.class);
            if (root == null) return Snapshot.empty();
            OutputDestination destination = OutputDestination.RS_NETWORK;
            if (root.has("outputDestination")) {
                try {
                    destination = OutputDestination.valueOf(
                            root.get("outputDestination").getAsString());
                } catch (RuntimeException ignored) {
                    destination = OutputDestination.RS_NETWORK;
                }
            }
            return new Snapshot(destination,
                    readRecipeChoices(root.get("recipeChoices")),
                    readIngredientChoices(root.get("ingredientChoices")),
                    readStringSet(root.get("excludedRecipes")),
                    readMaterialSources(root.get("materialSources")));
        } catch (Exception ignored) {
            return Snapshot.empty();
        }
    }

    /** 任务快捷提交只用来源开关，避免为一次点击反序列化其他配方和物品 NBT。 */
    public static synchronized MaterialSourceSelection loadMaterialSources(Path path) {
        if (path == null || !Files.isRegularFile(path)) return MaterialSourceSelection.ALL;
        try (JsonReader reader = GSON.newJsonReader(Files.newBufferedReader(path, StandardCharsets.UTF_8))) {
            reader.beginObject();
            while (reader.hasNext()) {
                if ("materialSources".equals(reader.nextName())) {
                    return readMaterialSources(GSON.fromJson(reader, JsonElement.class));
                }
                reader.skipValue();
            }
        } catch (Exception ignored) {
            return MaterialSourceSelection.ALL;
        }
        return MaterialSourceSelection.ALL;
    }

    public static synchronized boolean save(Path path, Snapshot snapshot) {        if (path == null || snapshot == null) return false;
        try {
            JsonObject root = new JsonObject();
            root.addProperty("version", 1);
            root.addProperty("outputDestination", snapshot.outputDestination().name());
            JsonObject sources = new JsonObject();
            sources.addProperty("inventory", snapshot.materialSources().inventory());
            sources.addProperty("storageNetwork", snapshot.materialSources().storageNetwork());
            sources.addProperty("backpacks", snapshot.materialSources().backpacks());
            root.add("materialSources", sources);
            root.add("recipeChoices", writeRecipeChoices(snapshot.recipeChoices()));
            root.add("ingredientChoices", writeIngredientChoices(snapshot.ingredientChoices()));
            root.add("excludedRecipes", writeStringSet(snapshot.excludedRecipes()));
            return write(path, root);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean write(Path path, JsonObject root) {
        Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
        try {
            Path parent = path.getParent();
            if (parent != null) Files.createDirectories(parent);
            try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                GSON.toJson(root, writer);
                writer.flush();
            }
            try {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    public static OutputDestination loadOutputDestination(Path path) {        return load(path).outputDestination();
    }

    // 只更新去向，避免在登录或资源重载期间重新解析、序列化所有材料和配方。
    public static synchronized boolean saveOutputDestination(Path path, OutputDestination destination) {
        if (path == null) return false;
        JsonObject root = new JsonObject();
        if (Files.isRegularFile(path)) {
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                JsonObject stored = GSON.fromJson(reader, JsonObject.class);
                if (stored != null) root = stored;
            } catch (Exception ignored) {
                return false;
            }
        }
        if (!root.has("version")) root.addProperty("version", 1);
        root.addProperty("outputDestination", (destination == null ? OutputDestination.RS_NETWORK : destination).name());
        return write(path, root);
    }

    public static boolean saveRecipeChoice(Path path, String key, @Nullable RecipeChoice choice) {        if (key == null || key.isBlank()) return false;
        Snapshot current = load(path);
        Map<String, RecipeChoice> choices = new LinkedHashMap<>(current.recipeChoices());
        if (choice == null) choices.remove(key);
        else choices.put(key, choice);
        return save(path, new Snapshot(current.outputDestination(), choices,
                current.ingredientChoices(), current.excludedRecipes(), current.materialSources()));
    }

    public static boolean saveRecipeChoice(Path path, String key, @Nullable String recipeId) {        return saveRecipeChoice(path, key, RecipeChoice.parse(recipeId));
    }

    public static boolean saveIngredientChoice(Path path, String key, @Nullable ItemStack stack) {        if (key == null || key.isBlank()) return false;
        Snapshot current = load(path);
        Map<String, ItemStack> choices = new LinkedHashMap<>(current.ingredientChoices());
        if (stack == null || stack.isEmpty()) choices.remove(key);
        else choices.put(key, stack.copyWithCount(1));
        return save(path, new Snapshot(current.outputDestination(), current.recipeChoices(),
                choices, current.excludedRecipes(), current.materialSources()));
    }

    private static volatile Runnable onExcludedChanged = () -> {};

    public static void setOnExcludedChanged(Runnable listener) {        onExcludedChanged = listener == null ? () -> {} : listener;
    }

    public static boolean setExcluded(Path path, String recipeId, boolean excluded) {        if (recipeId == null || recipeId.isBlank()) return false;
        Snapshot current = load(path);
        Set<String> values = new LinkedHashSet<>(current.excludedRecipes());
        if (excluded) values.add(recipeId);
        else values.remove(recipeId);
        boolean saved = save(path, new Snapshot(current.outputDestination(),
                current.recipeChoices(), current.ingredientChoices(), values, current.materialSources()));
        if (saved) onExcludedChanged.run();
        return saved;
    }

    public static boolean saveMaterialSources(Path path, MaterialSourceSelection sources) {        Snapshot current = load(path);
        return save(path, new Snapshot(current.outputDestination(), current.recipeChoices(),
                current.ingredientChoices(), current.excludedRecipes(), sources));
    }

    private static MaterialSourceSelection readMaterialSources(@Nullable JsonElement value) {
        if (value == null || !value.isJsonObject()) return MaterialSourceSelection.ALL;
        JsonObject sources = value.getAsJsonObject();
        return new MaterialSourceSelection(readSource(sources, "inventory"),
                readSource(sources, "storageNetwork"), readSource(sources, "backpacks"));
    }

    private static boolean readSource(JsonObject sources, String key) {
        JsonElement value = sources.get(key);
        return value == null || !value.isJsonPrimitive()
                || !value.getAsJsonPrimitive().isBoolean() || value.getAsBoolean();
    }

    private static Map<String, RecipeChoice> readRecipeChoices(@Nullable JsonElement value) {
        if (value == null || !value.isJsonObject()) return Map.of();
        JsonObject object = value.getAsJsonObject();
        Map<String, RecipeChoice> result = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            if (result.size() >= MAX_ENTRIES) break;
            if (!entry.getValue().isJsonPrimitive()
                    || ResourceLocation.tryParse(entry.getKey()) == null) continue;
            RecipeChoice choice = RecipeChoice.parse(entry.getValue().getAsString());
            if (choice != null) result.put(entry.getKey(), choice);
        }
        return result;
    }

    private static Map<String, ItemStack> readIngredientChoices(@Nullable JsonElement value) {
        if (value == null || !value.isJsonObject()) return Map.of();
        JsonObject object = value.getAsJsonObject();
        Map<String, ItemStack> result = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            if (result.size() >= MAX_ENTRIES) break;
            if (!entry.getValue().isJsonObject()) continue;
            try {
                ItemStack stack = readIngredientChoice(entry.getValue().getAsJsonObject());
                if (stack != null && !stack.isEmpty()) result.put(entry.getKey(), stack);
            } catch (RuntimeException ignored) {
                // 换整合包后个别材料可能无法还原，保留其余偏好。
            }
        }
        return result;
    }

    @Nullable
    private static ItemStack readIngredientChoice(JsonObject object) {
        JsonElement itemValue = object.get("item");
        if (itemValue == null || !itemValue.isJsonPrimitive()) return null;
        ResourceLocation itemId = ResourceLocation.tryParse(itemValue.getAsString());
        Item item = itemId == null ? null : BuiltInRegistries.ITEM.get(itemId);
        if (item == null) return null;
        ItemStack stack = new ItemStack(item);
        JsonElement nbtValue = object.get("nbt");
        if (nbtValue != null && nbtValue.isJsonPrimitive()) {
            String nbt = nbtValue.getAsString();
            if (!nbt.isBlank()) {
                try {
                    stack.setTag(TagParser.parseTag(nbt));
                } catch (Exception ignored) {
                    return null;
                }
            }
        }
        return stack;
    }

    private static Set<String> readStringSet(@Nullable JsonElement value) {
        if (value == null || !value.isJsonArray()) return Set.of();
        Set<String> result = new LinkedHashSet<>();
        for (JsonElement element : value.getAsJsonArray()) {
            if (result.size() >= MAX_ENTRIES) break;
            if (element.isJsonPrimitive()) result.add(element.getAsString());
        }
        return result;
    }

    private static JsonObject writeRecipeChoices(Map<String, RecipeChoice> values) {
        JsonObject result = new JsonObject();
        values.entrySet().stream().limit(MAX_ENTRIES)
                .forEach(entry -> result.addProperty(
                        entry.getKey(), entry.getValue().serialize()));
        return result;
    }

    private static JsonObject writeIngredientChoices(Map<String, ItemStack> values) {
        JsonObject result = new JsonObject();
        values.entrySet().stream().limit(MAX_ENTRIES).forEach(entry -> {
            ItemStack stack = entry.getValue();
            ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (itemId == null) return;
            JsonObject value = new JsonObject();
            value.addProperty("item", itemId.toString());
            value.addProperty("nbt", stack.getTag() == null ? "" : stack.getTag().toString());
            result.add(entry.getKey(), value);
        });
        return result;
    }

    private static JsonArray writeStringSet(Set<String> values) {
        JsonArray result = new JsonArray();
        values.stream().limit(MAX_ENTRIES).forEach(result::add);
        return result;
    }

    private static Map<String, ItemStack> immutableItems(
            @Nullable Map<String, ItemStack> values) {
        if (values == null || values.isEmpty()) return Map.of();
        Map<String, ItemStack> copy = new LinkedHashMap<>();
        values.forEach((key, stack) -> {
            if (key != null && !key.isBlank() && stack != null && !stack.isEmpty()) {
                copy.put(key, stack.copyWithCount(1));
            }
        });
        return Map.copyOf(copy);
    }
}
