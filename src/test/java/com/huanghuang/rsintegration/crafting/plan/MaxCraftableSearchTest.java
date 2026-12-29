package com.huanghuang.rsintegration.crafting.plan;

import org.junit.jupiter.api.Test;

import java.util.OptionalInt;
import java.util.List;
import java.util.function.IntPredicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MaxCraftableSearchTest {

    @Test
    void findsMaximumAboveCurrentCount() {
        assertEquals(37, runSearch(1024, 1, true, count -> count <= 37));
    }

    @Test
    void findsMaximumBelowCurrentCount() {
        assertEquals(12, runSearch(1024, 64, false, count -> count <= 12));
    }

    @Test
    void handlesNothingCraftableAndConfiguredLimit() {
        assertEquals(0, runSearch(1024, 1, false, count -> false));
        assertEquals(1024, runSearch(1024, 1, true, count -> true));
    }

    @Test
    void searchesWithoutOverflowAtTheLargestIntLimit() {
        assertEquals(Integer.MAX_VALUE,
                runSearch(Integer.MAX_VALUE, 1, true, count -> true));
        assertEquals(Integer.MAX_VALUE - 1,
                runSearch(Integer.MAX_VALUE, 1, true, count -> count < Integer.MAX_VALUE));
    }

    @Test
    void searchesEntireRangeWithoutAClientStartingPoint() {
        MaxCraftableSearch search = new MaxCraftableSearch(1024);
        OptionalInt probe;
        while ((probe = search.nextProbe()).isPresent()) {
            int candidate = probe.getAsInt();
            search.accept(candidate, candidate <= 73);
        }
        assertEquals(73, search.result());
    }

    @Test
    void stopsWithoutInventingMaximumWhenProbeIsUnknown() {
        MaxCraftableSearch search = new MaxCraftableSearch(1024);
        int candidate = search.nextProbe().orElseThrow();

        search.accept(candidate, MaxCraftableSearch.Verdict.UNKNOWN);

        assertTrue(search.isUnknown());
        assertTrue(search.nextProbe().isEmpty());
        assertThrows(IllegalStateException.class, search::result);
    }

    @Test
    void stockForOneItemButHigherQuantityNeedsNativePatternMakesMaximumUnknown() {
        var search = new MaxCraftableSearch(1024, 1, true);
        int higher = search.nextProbe().orElseThrow();
        assertTrue(higher > 1);
        search.accept(higher, false, List.of(
                IntegrationDiagnostic.patternPending("minecraft:iron_ingot", higher - 1L, false)));
        assertTrue(search.isUnknown());
        assertTrue(search.nextProbe().isEmpty());
        assertThrows(IllegalStateException.class, search::result);

        var unverified = new MaxCraftableSearch(8, 1, true);
        unverified.accept(unverified.nextProbe().orElseThrow(), false,
                List.of(IntegrationDiagnostic.patternUnsupported()));
        assertTrue(unverified.isUnknown());
    }

    private static int runSearch(int limit, int current, boolean currentFeasible,
                                 IntPredicate feasibility) {
        MaxCraftableSearch search = new MaxCraftableSearch(limit, current, currentFeasible);
        OptionalInt probe;
        while ((probe = search.nextProbe()).isPresent()) {
            int candidate = probe.getAsInt();
            search.accept(candidate, feasibility.test(candidate));
        }
        return search.result();
    }
}
