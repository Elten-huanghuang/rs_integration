package com.huanghuang.rsintegration.mods.rs;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import com.refinedmods.refinedstorage.screen.grid.view.IGridView;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class ModsRsConsolidatedTest {
    @Nested
    class VerifiedGridSortAbiTest {
        @Test
        void sortsUsingTheActualSelectedNativeEntryAndDoesNotRefreshWhileLegacyDragging() {
            String version = System.getProperty("rsintegration.refinedstorage.compatibilityVersion", "1.12.4");
            var view = mock(IGridView.class);
            boolean legacy = "1.12.3".equals(version);
            assertEquals(!legacy, RSGridSortCompat.canRefresh(false, version));
            assertTrue(RSGridSortCompat.canRefresh(true, version));
            RSGridSortCompat.refresh(view, version);
            assertEquals(List.of(legacy ? "sort" : "forceSort"),
                    mockingDetails(view).getInvocations().stream()
                            .map(call -> call.getMethod().getName()).toList());
            if (legacy) {
                assertThrows(IllegalStateException.class, () -> RSGridSortCompat.canRefresh(true, "1.12.2"));
            }
        }
    }

    @Nested
    class GridSearchQueryTest {
        @Test
        void parsesAllSpecialPrefixesAcrossAndOrBranches() {
            GridSearchQuery query = GridSearchQuery.parse(
                    "stone @Create | #Energy $forge:ingots/iron");

            assertEquals(GridSearchQuery.MOD | GridSearchQuery.TOOLTIP | GridSearchQuery.TAG,
                    query.requiredModes());
            assertEquals(List.of(
                    new GridSearchQuery.Term(GridSearchQuery.MOD, "create"),
                    new GridSearchQuery.Term(GridSearchQuery.TOOLTIP, "energy"),
                    new GridSearchQuery.Term(GridSearchQuery.TAG, "forge:ingots/iron")
            ), query.terms());
        }

        @Test
        void ignoresOrdinaryAndEmptyPrefixTokens() {
            GridSearchQuery query = GridSearchQuery.parse("iron @ # | ordinary");

            assertEquals(0, query.requiredModes());
            assertEquals(List.of(), query.terms());
        }

        @Test
        void removesDuplicateTermsWithoutChangingOrder() {
            GridSearchQuery query = GridSearchQuery.parse("@mekanism | @mekanism #gas #gas");

            assertEquals(List.of(
                    new GridSearchQuery.Term(GridSearchQuery.MOD, "mekanism"),
                    new GridSearchQuery.Term(GridSearchQuery.TOOLTIP, "gas")
            ), query.terms());
        }
    }

    @Nested
    class ProgressiveSearchResultsTest {
        @Test
        void partialScanAddsToAlreadyPublishedSeed() {
            assertEquals(Set.of("seed", "scanned"), ProgressiveSearchResults.merge(
                    Set.of("seed"), 4L, Set.of("scanned"), 4L, false));
        }

        @Test
        void completedScanReplacesSeedWithAuthoritativeResults() {
            assertEquals(Set.of("scanned"), ProgressiveSearchResults.merge(
                    Set.of("seed"), 4L, Set.of("scanned"), 4L, true));
        }

        @Test
        void newIndexVersionDoesNotReuseStalePartialResults() {
            assertEquals(Set.of("fresh"), ProgressiveSearchResults.merge(
                    Set.of("stale"), 3L, Set.of("fresh"), 4L, false));
        }
    }

    @Nested
    class SolCarrotSearchStatusTest {
        @Test
        void positiveStatusWinsSharedSubstring() {
            assertEquals(SolCarrotSearchStatus.Query.EATEN,
                    SolCarrotSearchStatus.classifyText(
                            "eaten", "eaten: assisted in adding hearts",
                            "not yet eaten! what does it taste like?"));
            assertEquals(SolCarrotSearchStatus.Query.EATEN,
                    SolCarrotSearchStatus.classifyText(
                            "尝过", "已经尝过", "还没尝过"));
        }

        @Test
        void explicitNegativePhraseRemainsNegative() {
            assertEquals(SolCarrotSearchStatus.Query.NOT_EATEN,
                    SolCarrotSearchStatus.classifyText(
                            "not yet", "eaten: assisted in adding hearts",
                            "not yet eaten! what does it taste like?"));
            assertEquals(SolCarrotSearchStatus.Query.NOT_EATEN,
                    SolCarrotSearchStatus.classifyText(
                            "还没尝过", "已经尝过", "还没尝过"));
        }

        @Test
        void onlyPlayerOwnedTooltipLinesAreDynamic() {
            assertTrue(SolCarrotSearchStatus.isDynamicTooltip(
                    Component.translatable("tooltip.solcarrot.hearty.not_eaten")));
            assertTrue(SolCarrotSearchStatus.isDynamicTooltip(
                    Component.literal("prefix").append(
                            Component.translatable("tooltip.solcarrot.cheap.eaten"))));
            assertFalse(SolCarrotSearchStatus.isDynamicTooltip(
                    Component.translatable("tooltip.solcarrot.disabled.blacklist")));
            assertFalse(SolCarrotSearchStatus.isDynamicTooltip(
                    Component.translatable("tooltip.solcarrot.cheap")));
        }
    }

    @Nested
    class StableCandidateBindingsTest {

        @Test
        void replacingEveryTransientIdKeepsStableKeysAlive() {
            StableCandidateBindings bindings = new StableCandidateBindings();
            String apple = "item|minecraft:apple|-";
            String wool = "item|minecraft:white_wool|-";
            bindings.replace(Map.of(UUID.randomUUID(), apple, UUID.randomUUID(), wool));

            StableCandidateBindings.Replacement replacement = bindings.replace(Map.of(
                    UUID.randomUUID(), apple, UUID.randomUUID(), wool));

            assertEquals(Set.of(), replacement.removedKeys());
            assertEquals(2, replacement.oldKeys());
            assertEquals(2, replacement.newKeys());
            assertEquals(2, replacement.retainedKeys());
            assertEquals(Set.of(), replacement.addedKeys());
        }

        @Test
        void replacementReportsDisjointStableKeySets() {
            StableCandidateBindings bindings = new StableCandidateBindings();
            bindings.replace(Map.of(UUID.randomUUID(), "item|example:old|-"));

            StableCandidateBindings.Replacement replacement = bindings.replace(
                    Map.of(UUID.randomUUID(), "item|example:new|-"));

            assertEquals(Set.of("item|example:old|-"), replacement.removedKeys());
            assertEquals(Set.of("item|example:new|-"), replacement.addedKeys());
            assertEquals(1, replacement.oldKeys());
            assertEquals(1, replacement.newKeys());
            assertEquals(0, replacement.retainedKeys());
        }

        @Test
        void duplicateStableKeysRemainUntilTheirLastTransientIdLeaves() {
            StableCandidateBindings bindings = new StableCandidateBindings();
            String key = "item|minecraft:enchanted_book|abc";
            UUID first = UUID.randomUUID();
            UUID second = UUID.randomUUID();
            bindings.put(first, key);
            bindings.put(second, key);

            assertNull(bindings.remove(first));
            assertEquals(Set.of(second), bindings.ids(key));
            assertEquals(key, bindings.remove(second));
            assertEquals(Set.of(), bindings.ids(key));
        }

        @Test
        void changingOneIdReturnsOnlyItsOrphanedPreviousKey() {
            StableCandidateBindings bindings = new StableCandidateBindings();
            UUID id = UUID.randomUUID();
            String oldKey = "item|example:old|-";
            String newKey = "item|example:new|-";
            bindings.put(id, oldKey);

            assertEquals(oldKey, bindings.put(id, newKey));
            assertEquals(newKey, bindings.key(id));
        }
    }

    @Nested
    class TransientEmptySnapshotGuardTest {
        @Test
        void retainsPopulatedSnapshotOnlyDuringGraceWindow() {
            TransientEmptySnapshotGuard guard = new TransientEmptySnapshotGuard();
            Object view = new Object();

            assertTrue(guard.shouldRetain(view, true, true, 1_000L, 250L));
            assertTrue(guard.shouldRetain(view, true, true, 1_249L, 250L));
            assertFalse(guard.shouldRetain(view, true, true, 1_250L, 250L));
        }

        @Test
        void nonEmptyReplacementClearsPendingWindow() {
            TransientEmptySnapshotGuard guard = new TransientEmptySnapshotGuard();
            Object view = new Object();

            assertTrue(guard.shouldRetain(view, true, true, 1_000L, 250L));
            assertFalse(guard.shouldRetain(view, false, true, 1_050L, 250L));
            assertTrue(guard.shouldRetain(view, true, true, 2_000L, 250L));
        }

        @Test
        void replacementViewGetsItsOwnGraceWindow() {
            TransientEmptySnapshotGuard guard = new TransientEmptySnapshotGuard();
            Object firstView = new Object();
            Object secondView = new Object();

            assertTrue(guard.shouldRetain(firstView, true, true, 1_000L, 250L));
            assertTrue(guard.shouldRetain(secondView, true, true, 1_300L, 250L));
        }

        @Test
        void emptyOrDisabledStateDoesNotRetainAnything() {
            TransientEmptySnapshotGuard guard = new TransientEmptySnapshotGuard();
            Object view = new Object();

            assertFalse(guard.shouldRetain(view, true, false, 1_000L, 250L));
            assertFalse(guard.shouldRetain(view, true, true, 1_000L, 0L));
        }
    }

}
