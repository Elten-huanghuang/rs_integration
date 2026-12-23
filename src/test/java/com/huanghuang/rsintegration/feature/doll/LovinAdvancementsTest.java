package com.huanghuang.rsintegration.feature.doll;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import io.netty.buffer.Unpooled;
import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.advancements.critereon.DeserializationContext;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.ServerAdvancementManager;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.loot.LootDataManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LovinAdvancementsTest extends BootstrapTest {
    private static final String ASSETS = "assets/rs_integration/";
    private static final String MODEL = "item/advancement/lovin/";
    // 顺序对应图标清单中的 CustomModelData，不等同于玩家存档位序。
    private static final List<String> ICONS = List.of(
            "first_grub", "star_craft", "family", "recognition", "patience", "quest_book",
            "corpse", "steamed", "smoked", "fried", "braised", "secret",
            "frozen", "sakura", "fermented", "dried", "drunk", "chaos_fly",
            "reflection", "difficulty", "outdo", "awakened", "ancestor");
    private static final Set<String> WEAR = Set.of("patience", "quest_book", "reflection", "difficulty", "outdo", "ancestor");
    private static final Map<String, Advancement> NODES = new HashMap<>();
    private static final Map<Advancement, LovinCondition> CONDITIONS = new HashMap<>();

    @BeforeAll static void loadTree() throws IOException {
        DollBlockTest.createDollInstances();
        var root = ResourceLocation.fromNamespaceAndPath("rs_integration", "skip_life");
        var loot = new LootDataManager();
        Map<ResourceLocation, Advancement> tree = new HashMap<>();
        tree.put(root, Advancement.Builder.advancement().build(root));
        for (String key : ICONS) {
            var id = ResourceLocation.fromNamespaceAndPath("rs_integration", "doll/lovin/" + key);
            var data = json("data/rs_integration/advancements/" + id.getPath() + ".json");
            assertFalse(data.has("rewards"), key);
            assertEquals("minecraft:impossible", data.getAsJsonObject("criteria")
                    .getAsJsonObject("unlocked").get("trigger").getAsString());
            // 单测没有 FML 模组列表。先校验条件，再交原版进度解析器构建真实节点。
            var conditions = data.remove("conditions").getAsJsonArray();
            assertEquals(WEAR.contains(key) ? 3 : 2, conditions.size(), key);
            for (int i = 0; i < conditions.size() - 1; i++) {
                var mod = conditions.get(i).getAsJsonObject();
                assertEquals("forge:mod_loaded", mod.get("type").getAsString());
                assertEquals(i == 0 ? "yuusha" : "curios", mod.get("modid").getAsString());
            }
            var gate = conditions.get(conditions.size() - 1).getAsJsonObject();
            assertEquals("rs_integration:lovin_active", gate.get("type").getAsString());
            var builder = Advancement.Builder.fromJson(data, new DeserializationContext(id, loot));
            assertTrue(builder.canBuild(tree::get), key);
            var node = builder.build(id);
            assertEquals(root, node.getRoot().getId());
            tree.put(id, node);
            NODES.put(key, node);
            CONDITIONS.put(node, new LovinCondition.Serializer().read(gate));
        }
    }

    @Test void optionalBranchesNeverLeaveOrphans() {
        for (String key : ICONS) {
            var node = NODES.get(key);
            var gate = CONDITIONS.get(node);
            int food = switch (key) {
                case "family" -> -2;
                case "recognition" -> -3;
                case "awakened" -> -4;
                case "star_craft" -> 12;
                default -> ICONS.subList(6, 18).indexOf(key);
            };
            assertEquals(food, gate.food(), key);
            assertEquals(key.equals("quest_book"), gate.quests(), key);
            assertEquals(key.equals("difficulty") || key.equals("outdo"), gate.boss(), key);
            var parent = CONDITIONS.get(node.getParent());
            if (parent == null) continue; // 跳过人生
            assertFalse(parent.boss() || parent.quests(), key);
            if (!WEAR.contains(key)) {
                for (String optional : WEAR) assertNotSame(NODES.get(optional), node.getParent(), key);
            }
            for (int foods = 0; foods <= 0x1fff; foods++) {
                if (gate.hasFood(foods) && !parent.hasFood(foods)) fail(key + " orphaned by mask " + foods);
            }
        }
    }

    @Test void displayedTitleBranchesMatchThePlayerGoalInEveryPack() {
        var titles = LovinAdvancements.TITLES;
        var gates = titles.stream().map(NODES::get).map(CONDITIONS::get).toList();
        for (int options = 0; options < 8; options++) {
            boolean curios = (options & 1) != 0;
            boolean quests = (options & 2) != 0;
            boolean boss = (options & 4) != 0;
            int enabled = 0;
            for (int i = 0; i < titles.size(); i++) {
                var gate = gates.get(i);
                if ((!WEAR.contains(titles.get(i)) || curios) && (!gate.quests() || quests)
                        && (!gate.boss() || boss)) enabled |= 1 << i;
            }
            for (int foods = 0; foods <= 0x1fff; foods++) {
                int shown = enabled;
                for (int i = 0; i < gates.size(); i++) {
                    if (!gates.get(i).hasFood(foods)) shown &= ~(1 << i);
                }
                assertEquals(LovinProgress.availableTitles(foods, curios, quests, boss), shown);
            }
        }
    }

    @Test void iconsSurviveNetworkAndOnlyOverrideReservedStacks() throws IOException {
        var item = json(ASSETS + "models/item/lovin_doll.json");
        assertEquals("rs_integration:block/lovin_doll", item.get("parent").getAsString());
        var overrides = item.getAsJsonArray("overrides");
        assertEquals(24, overrides.size());
        var hidden = Set.of("first_grub", "star_craft", "awakened", "difficulty", "ancestor");
        var goals = Set.of("first_grub", "family", "patience", "quest_book", "reflection");
        for (int i = 0; i < overrides.size(); i++) {
            var override = overrides.get(i).getAsJsonObject();
            assertEquals(71001 + i, override.getAsJsonObject("predicate").get("custom_model_data").getAsInt());
            if (i == ICONS.size()) {
                assertEquals(item.get("parent"), override.get("model"));
                continue;
            }
            String key = ICONS.get(i);
            var display = NODES.get(key).getDisplay();
            assertTrue(display.shouldShowToast());
            assertFalse(display.shouldAnnounceChat());
            assertEquals(hidden.contains(key), display.isHidden(), key);
            String frame = goals.contains(key) ? "goal"
                    : (ICONS.subList(6, 18).contains(key) || key.equals("difficulty")) ? "task" : "challenge";
            assertEquals(frame, display.getFrame().getName(), key);
            var buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                display.serializeToNetwork(buffer);
                var stack = DisplayInfo.fromNetwork(buffer).getIcon();
                assertTrue(stack.is(RsiItems.LOVIN_DOLL.get()));
                assertEquals(71001 + i, stack.getTag().getInt("CustomModelData"), key);
            } finally {
                buffer.release();
            }
            assertEquals("rs_integration:" + MODEL + key, override.get("model").getAsString());
            var model = json(ASSETS + "models/" + MODEL + key + ".json");
            assertEquals("minecraft:item/generated", model.get("parent").getAsString());
            assertEquals(override.get("model"), model.getAsJsonObject("textures").get("layer0"));
            try (var png = getClass().getResourceAsStream("/" + ASSETS + "textures/" + MODEL + key + ".png")) {
                assertNotNull(png, key);
                var icon = ImageIO.read(png);
                assertEquals(16, icon.getWidth());
                assertEquals(16, icon.getHeight());
                assertTrue(icon.getColorModel().hasAlpha(), key);
            }
        }
    }

    @Test void restoreHonorsEachSavedBitWithoutGrantingParentsOrDuplicatingAwards() {
        var player = mock(ServerPlayer.class);
        var server = mock(MinecraftServer.class);
        var manager = mock(ServerAdvancementManager.class);
        var awards = mock(PlayerAdvancements.class);
        RsiTestKit.setField(player, "server", server);
        when(server.getAdvancements()).thenReturn(manager);
        when(player.getAdvancements()).thenReturn(awards);
        for (var node : NODES.values()) {
            when(manager.getAdvancement(node.getId())).thenReturn(node);
            var state = new AdvancementProgress();
            state.update(node.getCriteria(), node.getRequirements());
            when(awards.getOrStartProgress(node)).thenReturn(state);
            when(awards.award(eq(node), anyString())).thenAnswer(call -> state.grantProgress(call.getArgument(1)));
        }
        int[] titleIcons = {6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 3, 2, 1, 4, 5, 18, 19, 20, 22};
        assertEquals(titleIcons.length, LovinAdvancements.TITLES.size());
        for (int i = 0; i < titleIcons.length; i++) {
            String key = ICONS.get(titleIcons[i]);
            assertEquals(key, LovinAdvancements.TITLES.get(i));
            LovinAdvancements.restore(player, false, false, 1 << i);
            verify(awards).award(NODES.get(key), "unlocked");
        }
        verify(awards, times(21)).award(any(), anyString());
        var awakened = NODES.get("awakened");
        when(manager.getAdvancement(awakened.getId())).thenReturn(null, awakened);
        LovinAdvancements.restore(player, false, true, 0);
        verify(awards, never()).award(awakened, "unlocked");
        LovinAdvancements.restore(player, false, true, 0);
        verify(awards).award(awakened, "unlocked");
        verify(awards, never()).award(NODES.get("first_grub"), "unlocked");
        LovinAdvancements.restore(player, true, true, 0x1fffff);
        LovinAdvancements.restore(player, true, true, 0x1fffff);
        verify(awards, times(23)).award(any(), anyString());
        verify(player, never()).getPersistentData();
        verify(player, never()).getInventory();
    }

    private static JsonObject json(String path) throws IOException {
        try (var stream = LovinAdvancementsTest.class.getResourceAsStream("/" + path)) {
            assertNotNull(stream, path);
            return JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
}
