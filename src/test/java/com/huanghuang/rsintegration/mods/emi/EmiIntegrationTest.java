package com.huanghuang.rsintegration.mods.emi;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.ClientEventBootstrap;
import com.huanghuang.rsintegration.client.recipe.FluidContainerClientCatalog;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerRecipe;
import com.huanghuang.rsintegration.feature.ftbquests.QuestItemRequirement;
import com.huanghuang.rsintegration.feature.ftbquests.QuestItemRewardPreview;
import com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionEligibility;
import com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionSnapshot;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import dev.emi.emi.api.recipe.EmiRecipeCategory;
import dev.emi.emi.api.stack.EmiStack;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/** 使用 EMI 公开配方接口验证索引，同时检查可选模组边界与客户端 Mixin 注册。 */
class EmiIntegrationTest extends BootstrapTest {
    @Test
    void questLookupIncludesHiddenAlternativesWithoutMakingTasksCraftable() {
        var requirements = new ArrayList<QuestItemRequirement>();
        for (int i = 1; i <= 6; i++) {
            requirements.add(requirement(i, List.of()));
        }
        requirements.add(requirement(7, List.of(new ItemStack(Items.OAK_LOG), new ItemStack(Items.BIRCH_LOG))));
        var reward = new QuestItemRewardPreview(8, new ItemStack(Items.DIAMOND, 3));
        var category = mock(EmiRecipeCategory.class);
        var recipe = new EmiFtbQuestSupport.FtbQuestEmiRecipe(category, quest(1, requirements, List.of(reward)));

        assertEquals(7, recipe.getInputs().size());
        assertEquals(4, recipe.getInputs().get(0).getAmount());
        for (var item : List.of(Items.IRON_INGOT, Items.OAK_LOG, Items.BIRCH_LOG)) {
            assertTrue(recipe.getInputs().stream().flatMap(i -> i.getEmiStacks().stream())
                    .anyMatch(s -> s.isEqual(EmiStack.of(item))));
            assertTrue(recipe.getOutputs().stream().anyMatch(s -> s.isEqual(EmiStack.of(item)) && s.getAmount() == 1));
        }
        assertTrue(recipe.getOutputs().stream().anyMatch(s -> s.isEqual(EmiStack.of(Items.DIAMOND)) && s.getAmount() == 3));
        assertFalse(recipe.supportsRecipeTree());
        assertTrue(recipe.hideCraftable());

        var noReward = new EmiFtbQuestSupport.FtbQuestEmiRecipe(category, quest(2, requirements, List.of()));
        assertTrue(noReward.getOutputs().stream().anyMatch(s -> s.isEqual(EmiStack.of(Items.BIRCH_LOG))));
        assertTrue(noReward.rsi$sourceRecipe() instanceof QuestSubmissionSnapshot source && source.itemRewards().isEmpty());
    }

    @Test
    void bookClickSelectsExactPendingTaskEvenBeforeEmiReindexes() {
        var session = new EmiCatalogSession();
        var first = quest(1, List.of(requirement(11, List.of())), List.of());
        var second = quest(2, List.of(requirement(22, List.of())), List.of());
        session.publish(null, List.of(first));
        session.forIndexing();
        session.publish(null, List.of(first, second));
        assertSame(second, session.submission(2, 22));
        assertNull(session.submission(2, 11));
        session.publish(null, List.of(first));
        assertNull(session.submission(2, 22));
    }

    private static QuestItemRequirement requirement(long id, List<ItemStack> alternatives) {
        return new QuestItemRequirement(id, new ItemStack(Items.IRON_INGOT), alternatives,
                6, 2, true, false, false, false);
    }

    private static QuestSubmissionSnapshot quest(long id, List<QuestItemRequirement> requirements,
                                                 List<QuestItemRewardPreview> rewards) {
        return new QuestSubmissionSnapshot(id, "quest", ItemStack.EMPTY, false, false,
                QuestSubmissionEligibility.ELIGIBLE, requirements, rewards, rewards.size(), false);
    }

    @Test
    void repeatedProgressUpdatesDoNotTriggerFullEmiReloads() {
        var session = new EmiCatalogSession();
        session.forIndexing();
        session.publish(null, List.of(mock(QuestSubmissionSnapshot.class)));
        for (int tick = 0; tick < 19; tick++) assertFalse(session.needsReload(true));
        assertTrue(session.needsReload(true));
        session.forIndexing();
        session.publish(null, List.of(mock(QuestSubmissionSnapshot.class)));
        for (int tick = 0; tick < 200; tick++) assertFalse(session.needsReload(true));
        session.publish(List.of(mock(FluidContainerRecipe.class)), session.latest().quests());
        for (int tick = 0; tick < 19; tick++) assertFalse(session.needsReload(true));
        assertTrue(session.needsReload(true));
    }

    @Test
    void lateCatalogsWaitForWorkerAndCoalesceWithoutLeakingIntoNextSession() {
        var session = new EmiCatalogSession();
        session.forIndexing();
        var fluids = List.of(mock(FluidContainerRecipe.class));
        var quests = List.of(mock(QuestSubmissionSnapshot.class));
        session.publish(fluids, List.of());
        assertFalse(session.needsReload(false));
        session.publish(fluids, quests);
        assertTrue(session.needsReload(true));
        assertFalse(session.needsReload(true));
        var snapshot = session.forIndexing();
        assertTrue(snapshot.fluids().containsAll(fluids));
        assertTrue(snapshot.quests().containsAll(quests));
        for (int i = 0; i < 150; i++) {
            session.publish(fluids, quests);
            assertFalse(session.needsReload(true));
        }
        var next = new EmiCatalogSession();
        next.publish(fluids, quests);
        session.forIndexing();
        assertFalse(next.needsReload(true));
        next.forIndexing();
        assertFalse(next.needsReload(true));
    }

    @Test
    void sharedClientClassesDoNotLinkEmiBytecode() throws IOException {
        for (Class<?> type : List.of(
                FluidContainerClientCatalog.class,
                ClientEventBootstrap.class,
                RecipeBrowserBridge.class)) {
            String constants = readClassConstants(type.getName());
            assertFalse(constants.contains("dev/emi/emi/"),
                    type.getSimpleName() + " must not directly link EMI bytecode");
        }
    }

    @Test
    void coreEmiAdaptersDoNotLinkOptionalRsJeiOrFtbQuestsBytecode() throws IOException {
        for (String className : List.of(
                "com.huanghuang.rsintegration.mods.emi.RSEmiPlugin",
                "com.huanghuang.rsintegration.mods.emi.EmiCustomCategories",
                "com.huanghuang.rsintegration.mods.emi.EmiStorageShortcuts")) {
            String constants = readClassConstants(className);
            assertFalse(constants.contains("com/refinedmods/refinedstorage/"),
                    className + " must not directly link Refined Storage");
            assertFalse(constants.contains("mezz/jei/"),
                    className + " must not directly link JEI");
            assertFalse(constants.contains("dev/ftb/mods/ftbquests/"),
                    className + " must not directly link FTB Quests");
        }
    }

    @Test
    void allEmiMixinsAreRegisteredUnderClientSectionOnly() throws IOException {
        JsonObject root;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("rs_integration.mixins.json")) {
            assertNotNull(in, "rs_integration.mixins.json missing");
            root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
        Set<String> common = toSet(root.getAsJsonArray("mixins"));
        Set<String> client = toSet(root.getAsJsonArray("client"));

        for (String mixin : List.of(
                "ftbquests.TaskButtonEmiMixin",
                "emi.RecipeDisplayMixin",
                "emi.EmiScreenSpaceOverlayMixin",
                "emi.RecipeDefaultButtonWidgetMixin",
                "emi.RecipeButtonWidgetMixin")) {
            assertFalse(common.contains(mixin), mixin + " must not be in common mixins");
            assertTrue(client.contains(mixin), mixin + " must be in client mixins");
        }
    }

    private static Set<String> toSet(JsonArray array) {
        Set<String> result = new HashSet<>();
        if (array == null) return result;
        for (JsonElement element : array) result.add(element.getAsString());
        return result;
    }

    private static String readClassConstants(String className) throws IOException {
        String resource = className.replace('.', '/') + ".class";
        try (InputStream in = EmiIntegrationTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(in, "Missing compiled class: " + resource);
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }
}
