package com.huanghuang.rsintegration.crafting.plan.client;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MaterialSearchMatcherTest {

    @Test
    void matchesChineseDisplayNameAndPartialText() {
        assertTrue(MaterialSearchMatcher.matches("橡木木板", "minecraft:oak_planks", "木木"));
    }

    @Test
    void matchesRegistryNameIgnoringCase() {
        assertTrue(MaterialSearchMatcher.matches("橡木木板", "minecraft:oak_planks", "OAK_PLAN"));
    }

    @Test
    void matchesFullPinyinAndInitials() {
        assertTrue(MaterialSearchMatcher.matches("橡木木板", "minecraft:oak_planks", "xiangmumu"));
        assertTrue(MaterialSearchMatcher.matches("橡木木板", "minecraft:oak_planks", "xmmb"));
    }

    @Test
    void trimsQueryAndRejectsUnrelatedText() {
        assertTrue(MaterialSearchMatcher.matches("橡木木板", "minecraft:oak_planks", "  oak  "));
        assertFalse(MaterialSearchMatcher.matches("橡木木板", "minecraft:oak_planks", "birch"));
    }

    @Test
    void recipeCandidatePickerSupportsFullPinyinInitialsAndMultiTermSearch() {
        var pool = new RecipeCandidatePickerModel.Candidate(
                new ResourceLocation("botania", "mana_infusion/spirit"),
                "botania:mana_infusion",
                "奥术精魂 → 邪术精魂",
                "永恒魔力池",
                "奥术精魂 邪术精魂",
                1);
        var table = new RecipeCandidatePickerModel.Candidate(
                new ResourceLocation("minecraft", "emerald_from_block"),
                "generic",
                "绿宝石块 → 绿宝石",
                "工作台",
                "绿宝石块 绿宝石",
                9);
        RecipeCandidatePickerModel model = new RecipeCandidatePickerModel(List.of(pool, table), null);

        model.search("molichi");
        assertEquals(List.of(pool.recipeId()), model.filtered().stream().map(RecipeCandidatePickerModel.Candidate::recipeId).toList());

        model.search("yhmlc asjh");
        assertEquals(List.of(pool.recipeId()), model.filtered().stream().map(RecipeCandidatePickerModel.Candidate::recipeId).toList());

        model.search("gzt lbs");
        assertEquals(List.of(table.recipeId()), model.filtered().stream().map(RecipeCandidatePickerModel.Candidate::recipeId).toList());

        model.search("x9");
        assertEquals(List.of(table.recipeId()), model.filtered().stream().map(RecipeCandidatePickerModel.Candidate::recipeId).toList());

        model.search("");
        assertEquals(2, model.filtered().size());
    }
}
