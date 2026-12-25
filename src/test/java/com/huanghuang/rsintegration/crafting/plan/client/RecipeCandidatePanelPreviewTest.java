package com.huanghuang.rsintegration.crafting.plan.client;
import com.huanghuang.rsintegration.crafting.ui.CraftingPlanPreferences;

import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.tree.RecipePreviewRenderer;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class RecipeCandidatePanelPreviewTest extends BootstrapTest {
    private static final ResourceLocation CURRENT = id("current");
    private static final ResourceLocation FIRST_ALTERNATIVE = id("first_alternative");

    @TempDir
    Path tempDir;

    @Test
    void bindingStepControlsDoesNotBuildJeiPreviewsOrPersistStockOnlyDraft() {
        Font font = mock(Font.class);
        when(font.plainSubstrByWidth(anyString(), anyInt()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        RecipePreviewRenderer preview = mock(RecipePreviewRenderer.class);
        Path preferences = tempDir.resolve("lazy.json");
        AtomicReference<PlanTreeNode> changed = new AtomicReference<>();
        RecipeCandidatePanel panel = new RecipeCandidatePanel(font, preview,
                (node, recipe) -> changed.set(node), (node, recipe) -> {}, node -> {}, node -> {},
                preferences, () -> {}, () -> true);
        ItemStack diamond = new ItemStack(Items.DIAMOND);
        PlanStep step = new PlanStep(CURRENT, diamond, 1, List.of(),
                List.of(FIRST_ALTERNATIVE), null, 0, true);
        PlanTreeNode node = new PlanTreeNode(IngredientKey.of(diamond), diamond, 1, 1, step);

        panel.bind(node, Set.of());
        assertEquals(2, panel.visibleCandidates().size());
        assertFalse(panel.stockOnlySelected());
        panel.selectNoRecipe();
        assertEquals(node, changed.get());
        assertTrue(panel.stockOnlySelected());
        assertTrue(CraftingPlanPreferences.load(preferences).recipeChoices().isEmpty());
        verifyNoInteractions(preview);
    }

    @Test
    void candidateCardsExposePerExecutionOutputCounts() {
        Font font = mock(Font.class);
        RecipePreviewRenderer preview = mock(RecipePreviewRenderer.class);
        when(font.width(anyString())).thenReturn(0);
        when(font.plainSubstrByWidth(anyString(), anyInt()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(preview.candidateDetails(any(), any()))
                .thenAnswer(invocation -> {
                    ResourceLocation id = invocation.getArgument(0);
                    return CURRENT.equals(id)
                            ? new RecipePreviewRenderer.CandidateDetails("two", "", 2)
                            : new RecipePreviewRenderer.CandidateDetails("four", "", 4);
                });
        when(preview.categoryTitle(any())).thenReturn(
                Optional.of(Component.literal("machine")));
        when(preview.previewWidthHint(any())).thenReturn(80);
        when(preview.previewBounds(any()))
                .thenReturn(new RecipePreviewRenderer.PreviewBounds(80, 40));

        RecipeCandidatePanel panel = new RecipeCandidatePanel(font, preview,
                (node, recipe) -> {}, (node, recipe) -> {}, node -> {}, node -> {},
                tempDir.resolve("candidate_outputs.json"), () -> {}, () -> true);
        PlanStep step = new PlanStep(CURRENT, new ItemStack(Items.DIAMOND), 1, List.of(),
                List.of(FIRST_ALTERNATIVE), null, 0, true);
        PlanTreeNode node = new PlanTreeNode(
                IngredientKey.of(new ItemStack(Items.DIAMOND)),
                new ItemStack(Items.DIAMOND), 1, 0, step);

        panel.open(node, Set.of());
        Map<ResourceLocation, Integer> outputs = panel.visibleCandidates().stream()
                .collect(Collectors.toMap(
                        RecipeCandidatePickerModel.Candidate::recipeId,
                        RecipeCandidatePickerModel.Candidate::outputCount));

        assertEquals(Map.of(CURRENT, 2, FIRST_ALTERNATIVE, 4), outputs);
    }

    @Test
    void selectingThePlanCurrentRecipeStillNotifiesTheScreenAndDoesNotCommitEarly() {
        Font font = mock(Font.class);
        RecipePreviewRenderer preview = mock(RecipePreviewRenderer.class);
        when(font.width(anyString())).thenReturn(0);
        when(font.plainSubstrByWidth(anyString(), anyInt()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(preview.candidateDetails(any(), any()))
                .thenAnswer(invocation -> new RecipePreviewRenderer.CandidateDetails(
                        invocation.<ResourceLocation>getArgument(0).getPath(), ""));
        when(preview.categoryTitle(any())).thenReturn(
                Optional.of(Component.literal("machine")));
        when(preview.previewWidthHint(any())).thenReturn(80);
        when(preview.previewBounds(any()))
                .thenReturn(new RecipePreviewRenderer.PreviewBounds(80, 40));
        Path preferences = tempDir.resolve("node_preferences.json");
        AtomicReference<ResourceLocation> selected = new AtomicReference<>();
        RecipeCandidatePanel panel = new RecipeCandidatePanel(font, preview,
                (node, recipe) -> selected.set(recipe), (node, recipe) -> {},
                node -> {}, node -> {}, preferences, () -> {}, () -> true);
        PlanStep step = new PlanStep(CURRENT, new ItemStack(Items.DIAMOND), 1, List.of(),
                List.of(FIRST_ALTERNATIVE), null, 0, true);
        PlanTreeNode node = new PlanTreeNode(
                IngredientKey.of(
                        new ItemStack(Items.DIAMOND)),
                new ItemStack(Items.DIAMOND), 1, 0, step);

        panel.open(node, Set.of());
        panel.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);

        assertEquals(CURRENT, selected.get());
        assertNull(CraftingPlanPreferences.load(preferences).recipeChoices()
                .get(PlanningPreferences.preferenceKey(node.key.stack(1)).toString()));
    }

    @Test
    void stockOnlyCanBeCancelledByClickingItAgain() {
        Font font = mock(Font.class);
        RecipePreviewRenderer preview = mock(RecipePreviewRenderer.class);
        when(font.width(anyString())).thenReturn(0);
        when(font.plainSubstrByWidth(anyString(), anyInt()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(preview.candidateDetails(any(), any()))
                .thenAnswer(invocation -> new RecipePreviewRenderer.CandidateDetails(
                        invocation.<ResourceLocation>getArgument(0).getPath(), ""));
        when(preview.categoryTitle(any())).thenReturn(
                Optional.of(Component.literal("machine")));
        when(preview.previewWidthHint(any())).thenReturn(80);
        when(preview.previewBounds(any()))
                .thenReturn(new RecipePreviewRenderer.PreviewBounds(80, 40));
        Path preferences = tempDir.resolve("stock_only_toggle.json");
        AtomicReference<ResourceLocation> cancelledTo = new AtomicReference<>();
        RecipeCandidatePanel panel = new RecipeCandidatePanel(font, preview,
                (node, recipe) -> {}, (node, recipe) -> cancelledTo.set(recipe),
                node -> {}, node -> {},
                preferences, () -> {}, () -> true);
        PlanStep step = new PlanStep(CURRENT, new ItemStack(Items.DIAMOND), 1, List.of(),
                List.of(FIRST_ALTERNATIVE), null, 1, true);
        PlanTreeNode node = new PlanTreeNode(
                IngredientKey.of(
                        new ItemStack(Items.DIAMOND)),
                new ItemStack(Items.DIAMOND), 1, 1, step);
        String preferenceKey = PlanningPreferences.preferenceKey(node.key.stack(1)).toString();

        panel.open(node, Set.of());
        panel.selectNoRecipe();

        assertFalse(panel.isOpen());
        assertEquals(RecipeChoice.NoRecipe.INSTANCE,
                CraftingPlanPreferences.load(preferences).recipeChoices().get(preferenceKey));

        panel.open(node, Set.of());
        assertTrue(panel.stockOnlySelected());
        panel.selectNoRecipe();

        assertFalse(panel.isOpen());
        assertNull(CraftingPlanPreferences.load(preferences).recipeChoices().get(preferenceKey));
        assertEquals(CURRENT, cancelledTo.get());
        panel.open(node, Set.of());
        assertFalse(panel.stockOnlySelected());
    }

    @Test
    void stockOnlyCanBeSelectedForARecursiveLeafWithoutCandidates() {
        Font font = mock(Font.class);
        RecipePreviewRenderer preview = mock(RecipePreviewRenderer.class);
        when(font.width(anyString())).thenReturn(0);
        when(font.plainSubstrByWidth(anyString(), anyInt()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Path preferences = tempDir.resolve("no_candidate_leaf.json");
        AtomicReference<ResourceLocation> selected = new AtomicReference<>(CURRENT);
        RecipeCandidatePanel panel = new RecipeCandidatePanel(font, preview,
                (node, recipe) -> selected.set(recipe), (node, recipe) -> {},
                node -> {}, node -> {}, preferences, () -> {}, () -> true);
        PlanTreeNode leaf = new PlanTreeNode(
                IngredientKey.of(new ItemStack(Items.DIAMOND)),
                new ItemStack(Items.DIAMOND), 1, 1, null);
        String preferenceKey = PlanningPreferences.preferenceKey(leaf.key.stack(1)).toString();

        panel.open(leaf, Set.of());

        assertTrue(panel.isOpen());
        assertTrue(panel.visibleCandidates().isEmpty());
        panel.selectNoRecipe();

        assertFalse(panel.isOpen());
        assertNull(selected.get());
        assertEquals(RecipeChoice.NoRecipe.INSTANCE,
                CraftingPlanPreferences.load(preferences).recipeChoices().get(preferenceKey));
    }

    private static ResourceLocation id(String path) {
        return new ResourceLocation("test", path);
    }

    @Test
    void unresolvedVisiblePreviewRetriesAfterCatalogBecomesReady() {
        RecipePreviewRenderer preview = mock(RecipePreviewRenderer.class);
        when(preview.previewBounds(CURRENT)).thenReturn(
                new RecipePreviewRenderer.PreviewBounds(1, 1),
                new RecipePreviewRenderer.PreviewBounds(100, 100));
        RecipeCandidatePanel panel = new RecipeCandidatePanel(mock(Font.class), preview,
                (node, recipe) -> {}, (node, recipe) -> {}, node -> {}, node -> {},
                tempDir.resolve("delayed-preview.json"), () -> {}, () -> false);
        var candidate = new RecipeCandidatePickerModel.Candidate(CURRENT, "generic", "current", "", "");

        assertFalse(panel.measureVisibleCard(candidate, 0));
        assertFalse(panel.measureVisibleCard(candidate, 500_000_000L));
        verify(preview, times(1)).previewBounds(CURRENT);
        assertTrue(panel.measureVisibleCard(candidate, 1_000_000_000L));
        assertFalse(panel.measureVisibleCard(candidate, 2_000_000_000L));
        verify(preview, times(2)).previewBounds(CURRENT);

        panel.close();
        assertTrue(panel.measureVisibleCard(candidate, 3_000_000_000L));
        verify(preview, times(3)).previewBounds(CURRENT);
    }

    @Test
    void embeddedStockOnlyAndResumeKeepTheInspectorAvailable() {
        AtomicReference<ResourceLocation> selected = new AtomicReference<>();
        RecipeCandidatePanel panel = embeddedPanel(selected);
        panel.selectNoRecipe();
        assertTrue(panel.isOpen());
        assertTrue(panel.stockOnlySelected());
        assertTrue(CraftingPlanPreferences.load(tempDir.resolve("embedded.json")).recipeChoices().isEmpty());
        assertTrue(panel.draftPreferences().recipeChoices().containsValue(RecipeChoice.NoRecipe.INSTANCE));
        panel.resumeCrafting();
        assertTrue(panel.isOpen());
        assertFalse(panel.stockOnlySelected());
        assertTrue(panel.draftPreferences().recipeChoices().isEmpty());
        assertEquals(CURRENT, selected.get());
    }

    @Test
    void embeddedRecipeChoiceWaitsForServerAndKeepsCandidatesVisible() {
        AtomicReference<ResourceLocation> selected = new AtomicReference<>();
        RecipeCandidatePanel panel = embeddedPanel(selected);
        panel.keyPressed(GLFW.GLFW_KEY_DOWN, 0, 0);
        panel.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
        assertEquals(FIRST_ALTERNATIVE, selected.get());
        assertTrue(panel.isOpen());
        assertEquals(2, panel.visibleCandidates().size());
        assertTrue(CraftingPlanPreferences.load(tempDir.resolve("embedded.json")).recipeChoices().isEmpty());
    }

    @Test
    void embeddedScrollbarCanBeDraggedWithoutChoosingARecipe() {
        AtomicReference<ResourceLocation> selected = new AtomicReference<>();
        RecipeCandidatePanel panel = embeddedPanel(selected);
        panel.layoutEmbedded(300, 100, 270, 100);
        panel.layoutCards();
        assertTrue(panel.mouseClicked(563, 165, 0));
        assertTrue(panel.dragScrollbar(1000, 0));
        assertTrue(panel.cardScroll() > 0);
        assertNull(selected.get());
        panel.releaseScrollbar();
        int offset = panel.cardScroll();
        assertFalse(panel.dragScrollbar(100, 0));
        assertEquals(offset, panel.cardScroll());
    }

    @Test
    void wideEmbeddedRecipesUseFullWidthAndScrollToTheSecondRow() {
        AtomicReference<ResourceLocation> selected = new AtomicReference<>();
        RecipeCandidatePanel panel = embeddedPanel(selected);
        panel.layoutEmbedded(300, 100, 270, 150);
        panel.layoutCards();
        assertTrue(panel.mouseScrolled(530, 170, -4));
        assertTrue(panel.cardScroll() > 0);
        assertTrue(panel.mouseClicked(320, 220, 0));
        assertEquals(FIRST_ALTERNATIVE, selected.get());
    }

    @Test
    void switchingRoutePreservesCandidateCardOrderInsteadOfMovingSelectionToTop() {
        AtomicReference<ResourceLocation> selected = new AtomicReference<>();
        RecipeCandidatePanel panel = embeddedPanel(selected);
        assertEquals(List.of(CURRENT, FIRST_ALTERNATIVE),
                panel.visibleCandidates().stream().map(RecipeCandidatePickerModel.Candidate::recipeId).toList());
        assertEquals(CURRENT, panel.displayedActiveRecipeId());

        // 点击/确认切换替代路线后，即时展示切换中的目标配方，等待服务端确认
        panel.keyPressed(GLFW.GLFW_KEY_DOWN, 0, 0);
        panel.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
        assertEquals(FIRST_ALTERNATIVE, selected.get());
        assertEquals(FIRST_ALTERNATIVE, panel.displayedActiveRecipeId());

        // 服务端返回新计划后，列表顺序保持不变，且选中态准确落在目标配方上
        ItemStack output = new ItemStack(Items.OAK_PLANKS);
        PlanStep switched = new PlanStep(FIRST_ALTERNATIVE, output, 1, List.of(), List.of(CURRENT), null, 1, true);
        panel.open(new PlanTreeNode(IngredientKey.of(output), output, 1, 1, switched), Set.of());

        assertEquals(List.of(CURRENT, FIRST_ALTERNATIVE),
                panel.visibleCandidates().stream().map(RecipeCandidatePickerModel.Candidate::recipeId).toList());
        assertEquals(FIRST_ALTERNATIVE, panel.displayedActiveRecipeId());
    }

    @Test
    void switchingSameNodePreservesSearchFilterWithoutFalseFirstCardSelection() {
        AtomicReference<ResourceLocation> selected = new AtomicReference<>();
        RecipeCandidatePanel panel = embeddedPanel(selected);
        panel.searchBox().setValue("first_alternative");
        assertEquals(List.of(FIRST_ALTERNATIVE),
                panel.visibleCandidates().stream().map(RecipeCandidatePickerModel.Candidate::recipeId).toList());
        // 当前服务端生效配方为 CURRENT，筛选列表里只有 FIRST_ALTERNATIVE 时，不应误标首项为当前选中
        assertEquals(CURRENT, panel.displayedActiveRecipeId());

        // 同一产物重开后应保留筛选结果，不会突然变回未筛选全表
        ItemStack output = new ItemStack(Items.OAK_PLANKS);
        PlanStep switched = new PlanStep(FIRST_ALTERNATIVE, output, 1, List.of(), List.of(CURRENT), null, 1, true);
        panel.open(new PlanTreeNode(IngredientKey.of(output), output, 1, 1, switched), Set.of());
        assertEquals(List.of(FIRST_ALTERNATIVE),
                panel.visibleCandidates().stream().map(RecipeCandidatePickerModel.Candidate::recipeId).toList());
        assertEquals(FIRST_ALTERNATIVE, panel.displayedActiveRecipeId());
    }

    private RecipeCandidatePanel embeddedPanel(AtomicReference<ResourceLocation> selected) {
        Font font = mock(Font.class);
        when(font.plainSubstrByWidth(anyString(), anyInt()))
                .thenAnswer(call -> call.getArgument(0));
        when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean()))
                .thenAnswer(call -> call.getArgument(0));
        RecipePreviewRenderer preview = mock(RecipePreviewRenderer.class);
        when(preview.candidateDetails(any(), any())).thenAnswer(call -> {
            ResourceLocation rid = call.getArgument(0);
            return new RecipePreviewRenderer.CandidateDetails(rid.getPath(), rid.getPath());
        });
        when(preview.categoryTitle(any())).thenReturn(Optional.of(Component.literal("machine")));
        when(preview.previewBounds(any())).thenReturn(new RecipePreviewRenderer.PreviewBounds(80, 40));
        RecipeCandidatePanel panel = new RecipeCandidatePanel(font, preview,
                (node, recipe) -> selected.set(recipe), (node, recipe) -> selected.set(recipe),
                node -> {}, node -> {}, tempDir.resolve("embedded.json"), () -> {}, () -> true);
        ItemStack output = new ItemStack(Items.OAK_PLANKS);
        PlanStep step = new PlanStep(CURRENT, output, 1, List.of(), List.of(FIRST_ALTERNATIVE), null, 1, true);
        panel.open(new PlanTreeNode(IngredientKey.of(output), output, 1, 1, step), Set.of());
        panel.layoutEmbedded(300, 100, 250, 200);
        return panel;
    }
}
