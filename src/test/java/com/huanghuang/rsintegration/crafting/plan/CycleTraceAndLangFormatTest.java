package com.huanghuang.rsintegration.crafting.plan;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CycleTraceAndLangFormatTest extends BootstrapTest {

    @Test
    void purePlannerRecordsConcreteCycleChainAndRecipes() {
        MaterialRef ingot = new MaterialRef(new ResourceLocation("minecraft", "iron_ingot"), "");
        MaterialRef block = new MaterialRef(new ResourceLocation("minecraft", "iron_block"), "");

        RecipeNode blockToIngot = new RecipeNode(
                new ResourceLocation("test", "block_to_ingot"),
                ingot, 9, List.of(new IngredientRef(List.of(block), 1)));
        RecipeNode ingotToBlock = new RecipeNode(
                new ResourceLocation("test", "ingot_to_block"),
                block, 1, List.of(new IngredientRef(List.of(ingot), 9)));

        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                ingot, List.of(blockToIngot),
                block, List.of(ingotToBlock)
        ));

        PureRecipePlanner.Result result = PureRecipePlanner.resolveConfigured(
                graph, Map.of(), List.of(new IngredientRef(List.of(block), 1)),
                64, 1000, 1000, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());

        assertEquals(PureRecipePlanner.Feasibility.INFEASIBLE, result.feasibility());
        assertEquals(PureRecipePlanner.FailureReason.CYCLE, result.failureReason());
        assertNotNull(result.cycleTrace(), "Cycle failure must include concrete CycleTrace");
        assertNotNull(result.cycleTrace().blockedMaterial());
        assertTrue(result.cycleTrace().materialChain().size() >= 2,
                "Expected closed cycle chain, got: " + result.cycleTrace().materialChain());
        assertEquals(result.cycleTrace().materialChain().get(0),
                result.cycleTrace().materialChain().get(result.cycleTrace().materialChain().size() - 1),
                "Cycle chain should start and end on the same looping material");
        assertTrue(result.cycleTrace().materialChain().contains(block));
        assertTrue(result.cycleTrace().materialChain().contains(ingot));
        assertFalse(result.cycleTrace().involvedRecipes().isEmpty());
    }

    @Test
    void allPlanTooltipLangEntriesFormatWithoutPercentErrors() throws IOException {
        for (String locale : List.of("zh_cn", "en_us")) {
            try (var reader = Files.newBufferedReader(Path.of(
                    "src/main/resources/assets/rs_integration/lang", locale + ".json"))) {
                JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
                String treeHelp = json.get("rsi.plan.tree_help").getAsString();
                String formattedHelp = String.format(treeHelp);
                assertTrue(formattedHelp.contains("65%"), locale + " tree_help should render 65%");
                assertFalse(formattedHelp.contains("65%%"), locale + " tree_help should not leave double %%");

                String treeLod = json.get("rsi.plan.tooltip.tree_lod").getAsString();
                String formattedLod = String.format(treeLod);
                assertTrue(formattedLod.contains("65%"), locale + " tree_lod should render 65%");
                assertFalse(formattedLod.contains("65%%"), locale + " tree_lod should not leave double %%");

                // Ensure no zero-arg rsi.plan.* or rsi.theme.* translation key throws UnknownFormatConversionException
                for (Map.Entry<String, JsonElement> entry : json.entrySet()) {
                    String key = entry.getKey();
                    if (!key.startsWith("rsi.plan.") && !key.startsWith("rsi.theme.")) continue;
                    String val = entry.getValue().getAsString();
                    if (!val.contains("%s") && !val.contains("%d") && !val.contains("%1$s")) {
                        String rendered = String.format(val);
                        assertFalse(rendered.startsWith("Format error:"), locale + " key failed format: " + key);
                    }
                }
            }
        }
        try (var zhReader = Files.newBufferedReader(Path.of("src/main/resources/assets/rs_integration/lang/zh_cn.json"));
             var enReader = Files.newBufferedReader(Path.of("src/main/resources/assets/rs_integration/lang/en_us.json"))) {
            Set<String> zhKeys = JsonParser.parseReader(zhReader).getAsJsonObject().keySet().stream()
                    .filter(k -> k.startsWith("rsi.plan.") || k.startsWith("rsi.theme."))
                    .collect(Collectors.toSet());
            Set<String> enKeys = JsonParser.parseReader(enReader).getAsJsonObject().keySet().stream()
                    .filter(k -> k.startsWith("rsi.plan.") || k.startsWith("rsi.theme."))
                    .collect(Collectors.toSet());
            assertEquals(zhKeys, enKeys, "zh_cn and en_us must keep identical rsi.plan.* / rsi.theme.* keys");
        }
    }

    @Test
    void unifiedTooltipsPreserveTitleBodyAndReadableHintHierarchy() {
        List<Component> lines = PlanTooltips.action(
                "rsi.plan.details.stock",
                "rsi.plan.tooltip.policy_stock",
                "rsi.plan.tooltip.policy_stock_hint");
        assertEquals(3, lines.size());
        assertEquals(ChatFormatting.AQUA.getColor(), lines.get(0).getStyle().getColor().getValue());
        assertEquals(ChatFormatting.GRAY.getColor(), lines.get(1).getStyle().getColor().getValue());
        assertEquals(PlanTooltips.HINT_COLOR, lines.get(2).getStyle().getColor().getValue());
        assertEquals("#93C5FD", lines.get(2).getStyle().getColor().serialize());
        assertNotNull(PlanTooltips.toWidgetTooltip(lines));
    }
}
