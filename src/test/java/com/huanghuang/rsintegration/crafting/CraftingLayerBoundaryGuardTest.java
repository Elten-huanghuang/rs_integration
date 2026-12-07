package com.huanghuang.rsintegration.crafting;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** 静态检查源码边界，不加载 Minecraft、Forge 或第三方模组。 */
class CraftingLayerBoundaryGuardTest {
    private static final Path MAIN_ROOT = Path.of("src/main/java");
    private static final String PROJECT_PATH = "com/huanghuang/rsintegration/";
    private static final String PROJECT = "com.huanghuang.rsintegration.";
    private static final String CRAFTING = PROJECT + "crafting.";
    private static final String MODS = PROJECT + "mods.";
    private static final String RESOLVER_FILE = "crafting/CraftingResolver.java";

    // 注释和字符串不构成 Java 类型依赖。普通、静态、通配导入和源码内全限定名共用扫描。
    private static final Pattern NON_CODE = Pattern.compile(
            "\"\"\"(?s:.*?)\"\"\"|\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'"
                    + "|//[^\\r\\n]*|/\\*(?s:.*?)\\*/");
    private static final Pattern PACKAGE_DECLARATION = Pattern.compile("\\bpackage\\s+[^;]+;");
    private static final Pattern QUALIFIED = Pattern.compile(
            "\\b(?:com|net)\\s*\\.\\s*[\\w$]+(?:\\s*\\.\\s*[\\w$]+)*(?:\\s*\\.\\s*\\*)?");
    private static final Pattern LEGACY_RESOLVER = Pattern.compile("\\bCraftingResolver\\b");

    // 只允许删除条目。使用旧求解入口、结果回调或递归协作类型的实际文件。
    private static final Set<String> LEGACY_RESOLVER_CALLERS = Set.of(
            "command/DebugCommand.java",
            "crafting/AsyncCraftChain.java",
            "crafting/HybridBranchPlanning.java",
            "crafting/MaterialAccess.java",
            "crafting/StepExecutor.java",
            "crafting/batch/ConsumerCraftingRuntime.java",
            "crafting/batch/CraftExecutionRequestService.java",
            "crafting/batch/CraftPlanningApplicationService.java",
            "feature/ftbquests/FtbQuestSubmissionPlanner.java",
            "feature/goety/integration/BrewMaterialPlan.java",
            "mods/apotheosis/ApothSpawnerUpgradeService.java",
            "mods/forbidden/FaCraftPacket.java");

    // 相对 crafting/ 的文件和相对 mods. 的完整目标逐项匹配；U1–U5 每消一条就删除一条。
    private static final String LEGACY_MOD_LINKS = """
            > AsyncCraftChain.java
            crockpot.CrockPotBatchDelegate embers.EreAlchemyDelegateMode embers.EreAlchemyInferDelegate
            ironfurnaces.IronFurnaceMachinePriority ironsspellbooks.InkFluidSupport
            ironsspellbooks.IronSpellBooksRecipeCatalog pmmo.PmmoSalvageCatalog
            vanilla.brewing.VanillaBrewingCatalog
            > CandidateEngine.java
            farmersdelight.MinersDelightCopperPotSupport goety.GoetyDynamicRitualRecipe
            historystages.HistoryStagesCompat ironsspellbooks.IronSpellBooksRecipeCatalog
            slashblade.SlashBladeRecipeHandler vanilla.SmithingRecipeHandler vanilla.VanillaMachineRecipeHandler
            > CraftProductionHistory.java
            ironsspellbooks.InkFluidSupport
            > CraftingResolver.java
            farmersdelight.MinersDelightCopperPotSupport ironsspellbooks.InkFluidSupport
            slashblade.SlashBladeRecipeHandler
            > ExtractionLedger.java
            goety.GoetySoulTotemCrafting ironsspellbooks.InkFluidSupport
            > FlatCraftExecutor.java
            historystages.HistoryStagesCompat slashblade.SlashBladeRecipeHandler vanilla.SmithingRecipeHandler
            > HybridBranchPlanning.java
            vanilla.VanillaMachineRecipeHandler
            > IngredientMatcher.java
            ironsspellbooks.InkFluidSupport ironsspellbooks.IronSpellBooksRecipeCatalog
            slashblade.SlashBladeRecipeHandler
            > MaterialMatcher.java
            ironsspellbooks.InkFluidSupport ironsspellbooks.IronSpellBooksRecipeCatalog
            > RecipeIndex.java
            apotheosis.ApotheosisGemCuttingCatalog distantworlds.LithumAltarRecipeDefinition
            distantworlds.LithumAltarRecipeResolver distantworlds.LithumAltarRecipeWrapper
            farmersdelight.MinersDelightCopperPotSupport farmingforblockheads.MarketRecipeWrapper
            forbidden.FaRitualWrapper ironsspellbooks.IronSpellBooksRecipe
            ironsspellbooks.IronSpellBooksRecipeCatalog ironsspellbooks.IronSpellBooksRecipeHandler
            pmmo.PmmoRSModule pmmo.PmmoSalvageCatalog vanilla.brewing.VanillaBrewingCatalog
            > ResolutionContext.java
            goety.GoetySoulTotemCrafting
            > RuntimeMaterialAccount.java
            ironsspellbooks.InkFluidSupport
            > SpellScrollSelection.java
            ironsspellbooks.IronSpellBooksRecipeCatalog
            > StepExecutor.java
            crockpot.CrockPotCategoryPlanning crockpot.CrockPotRecipeHandler
            farmersdelight.FarmersDelightRecipeHandler farmersdelight.MinersDelightCopperPotSupport
            goety.GoetyDynamicRitualRecipe slashblade.SlashBladePlanning slashblade.SlashBladeRecipeHandler
            vanilla.SmithingRecipeHandler
            > TaskOutputReception.java
            ironsspellbooks.InkFluidSupport
            > batch/BatchCraftNetworkHandler.java
            rs.monitor.RsMonitorCancelPacket rs.monitor.RsMonitorMaterialsPacket rs.monitor.RsMonitorScopePacket
            rs.monitor.RsNetworkMonitorSelectPacket rs.monitor.RsOpenCraftingMonitorPacket
            rs.monitor.RsReturnToCraftingTerminalPacket
            > batch/ConsumerCraftingRuntime.java
            crockpot.CrockPotCategoryPlanning crockpot.CrockPotFoodValues crockpot.CrockPotRecipeHandler
            farmersdelight.FarmersDelightRecipeHandler ironsspellbooks.InkFluidSupport
            > batch/CraftConfirmationTarget.java
            ironsspellbooks.InkFluidSupport
            > batch/CraftDisplayMaterials.java
            ironsspellbooks.IronSpellBooksRecipeCatalog
            > batch/CraftExecutionRequestService.java
            arsnouveau.ArsDynamicApparatusRecipe crockpot.CrockPotCategoryPlanning crockpot.CrockPotInventory
            crockpot.CrockPotRecipeHandler farmersdelight.FarmersDelightRecipeHandler
            farmersdelight.MinersDelightCopperPotSupport goety.GoetyBatchDelegate goety.GoetyDynamicRitualRecipe
            goety.GoetyRecipeHandler historystages.HistoryStagesCompat
            summoningrituals.SummoningRitualAltarBatchDelegate vanilla.SmithingRecipeHandler
            > batch/CraftMachineBindingSupport.java
            farmersdelight.MinersDelightCopperPotSupport
            > batch/CraftMarketPlanService.java
            farmingforblockheads.MarketBatchDelegate farmingforblockheads.MarketRecipeWrapper
            > batch/CraftPlanDecisionRules.java
            ironsspellbooks.InkFluidSupport
            > batch/CraftPlanPrerequisiteInspector.java
            goety.GoetyBatchDelegate goety.GoetySoulTotemCrafting goety.magic.SoulPlanPreview
            goety.magic.SoulPlanWarnings summoningrituals.SummoningRitualAltarBatchDelegate
            > batch/CraftPlanningApplicationService.java
            aether.AetherFurnaceBatchDelegate arsnouveau.ArsDynamicApparatusRecipe
            crockpot.CrockPotCategoryPlanning crockpot.CrockPotFuelPolicy crockpot.CrockPotInventory
            crockpot.CrockPotRecipeHandler embers.EmbersPlanInfo embers.EreAlchemyDelegateMode
            farmersdelight.FarmersDelightRecipeHandler farmersdelight.MinersDelightCopperPotSupport
            farmingforblockheads.MarketRecipeWrapper forbidden.FaRitualWrapper goety.GoetyBatchDelegate
            goety.GoetyDynamicRitualRecipe goety.GoetyInitialMaterials goety.GoetyRecipeHandler
            historystages.HistoryStagesCompat immortalersdelight.EnchantalCoolerBatchDelegate
            slashblade.SlashBladePlanning slashblade.SlashBladeRecipeHandler
            summoningrituals.SummoningRitualAltarBatchDelegate vanilla.SmithingRecipeHandler
            wizardsreborn.WRRecipeHandler
            > batch/CraftPreviewSteps.java
            slashblade.SlashBladePlanning
            > batch/CraftProgressDeltaPacket.java
            ironsspellbooks.InkFluidSupport
            > batch/CraftProgressPacket.java
            ironsspellbooks.InkFluidSupport
            > batch/CraftRecipeResolver.java
            apotheosis.ApotheosisGemCuttingCatalog biomancy.BiomancyDigestingRecipeResolver
            crabbersdelight.CrabTrapRecipeResolver crockpot.BirdcageEggCatalog
            distantworlds.LithumAltarRecipeResolver distantworlds.LithumAltarRecipeWrapper
            farmersdelight.CosmopolitanTisaneRecipeResolver farmingforblockheads.MarketBatchDelegate
            forbidden.FaRitualHelper ironsspellbooks.IronSpellBooksRecipeCatalog pmmo.PmmoSalvageCatalog
            vanilla.brewing.VanillaBrewingCatalog
            > batch/CraftStartedPacket.java
            ironsspellbooks.InkFluidSupport
            > batch/CraftTerminalSteps.java
            ironsspellbooks.InkFluidSupport
            > batch/GenericBatchDelegate.java
            goety.GoetySoulTotemCrafting historystages.HistoryStagesCompat slashblade.SlashBladeRecipeHandler
            vanilla.SmithingRecipeHandler
            > batch/GenericCraftPacketCodec.java
            ironsspellbooks.InkFluidSupport
            > batch/HandlerVirtualExchangeBatchDelegate.java
            historystages.HistoryStagesCompat
            > batch/RecipeAvailabilityChecker.java
            arsnouveau.ArsDynamicApparatusRecipe crockpot.CrockPotRecipeHandler
            farmersdelight.MinersDelightCopperPotSupport goety.GoetyDynamicRitualRecipe
            goety.GoetyMaterialAvailability goety.GoetyRecipeHandler historystages.HistoryStagesCompat
            vanilla.SmithingRecipeHandler wizardsreborn.WRRecipeHandler
            > client/MachineManagementScreen.java
            ironsspellbooks.client.InkFluidRenderer
            > client/MachineRenameScreen.java
            ironsspellbooks.client.InkFluidRenderer
            > external/ExternalIntegrationBatchDelegate.java
            ironsspellbooks.InkFluidSupport
            > fluid/FluidContainerCatalog.java
            ironsspellbooks.InkBottleFluidHandler ironsspellbooks.InkFluidSupport
            > fluid/FluidContainerTransfer.java
            ironsspellbooks.AlchemistBottleSupport ironsspellbooks.InkBottleFluidHandler
            > graph/NodeOutputAccumulator.java
            ironsspellbooks.InkFluidSupport
            > loadbalancer/LoadBalancer.java
            ironfurnaces.IronFurnaceMachinePriority
            > monitor/MonitorDependencyDetails.java
            ironsspellbooks.InkFluidSupport
            > monitor/MonitorDetailsPanel.java
            ironsspellbooks.client.InkFluidRenderer
            > monitor/MonitorExecution.java
            ironsspellbooks.client.InkFluidRenderer
            > monitor/MonitorMaterialCell.java
            ironsspellbooks.InkFluidSupport ironsspellbooks.client.InkFluidRenderer
            > monitor/MonitorMaterialCodec.java
            ironsspellbooks.InkFluidSupport
            > plan/ParallelPlanEstimator.java
            embers.EreAlchemyDelegateMode embers.KnownCodeSavedData
            > plan/PlanResponsePacket.java
            ironsspellbooks.InkFluidSupport
            > plan/PlanWarnings.java
            aether.AetherFurnaceBatchDelegate aetherworks.AetherworksBatchDelegate
            aetherworks.AetherworksMetalFormerBatchDelegate aetherworks.AetherworksToolStationBatchDelegate
            arsnouveau.ArsPlanWarnings crockpot.CrockPotBatchDelegate dungeonsdelight.MonsterPotBatchDelegate
            eidolon.EidolonBatchDelegate embers.EreAlchemyBatchDelegate farmersdelight.CookingPotBatchDelegate
            farmersdelight.CuttingBoardBatchDelegate farmersdelight.MinersDelightCopperPotSupport
            farmersdelight.SkilletBatchDelegate farmersrespite.kettle.FRKettleBatchDelegate
            farmingforblockheads.MarketBatchDelegate forbidden.ClibanoBatchDelegate forbidden.FaBatchDelegate
            goety.GoetyBatchDelegate goety.GoetySoulTotemCrafting immortalersdelight.EnchantalCoolerBatchDelegate
            malum.MalumBatchDelegate pmmo.PmmoSalvageRecipeWrapper pmmo.PmmoSalvageRuntime
            touhoulittlemaid.TlmAltarBatchDelegate wizardsreborn.WRBatchDelegate
            youkaishomecoming.ferment.FermentationTankBatchDelegate youkaishomecoming.moka.MokaPotBatchDelegate
            youkaishomecoming.steamer.SteamerBatchDelegate
            > plan/client/CraftingPlanScreen.java
            apotheosis.ApothSpawnerPlanTarget apotheosis.network.ApothSpawnerExecutePacket
            embers.EreAlchemyDelegateMode ironsspellbooks.InkFluidSupport ironsspellbooks.client.InkFluidRenderer
            > plan/client/PlanDetailsPanel.java
            ironsspellbooks.InkFluidSupport ironsspellbooks.client.InkFluidRenderer
            > plan/client/PlanExtensionViewState.java
            ironsspellbooks.InkFluidSupport
            > plan/client/PlanMaterialTable.java
            ironsspellbooks.InkFluidSupport ironsspellbooks.client.InkFluidRenderer
            > plan/client/PlanPopovers.java
            ironsspellbooks.client.InkFluidRenderer
            > plan/client/PlanRenderEngine.java
            ironsspellbooks.InkFluidSupport ironsspellbooks.client.InkFluidRenderer
            > plan/client/PlanTreeSearchPanel.java
            ironsspellbooks.client.InkFluidRenderer
            > plan/client/PlanningTasksScreen.java
            ironsspellbooks.client.InkFluidRenderer
            > plan/client/RecipeCandidatePanel.java
            ironsspellbooks.InkFluidSupport
            > plan/server/PreviewInventorySyncManager.java
            ironsspellbooks.InkFluidSupport
            > planning/ImmutableRecipeGraphProjector.java
            slashblade.SlashBladePlanning slashblade.SlashBladeRecipeHandler
            > planning/PlanningLookupCache.java
            slashblade.SlashBladePlanning
            > planning/PlanningStateValidator.java
            lychee.LycheeVirtualCatalysts
            > planning/PurePlanGraphAdapter.java
            ironsspellbooks.InkFluidSupport
            > progress/CraftProgressOverlay.java
            ironsspellbooks.InkFluidSupport ironsspellbooks.client.InkFluidRenderer
            > progress/MonitorOpenPacket.java
            rs.monitor.RsMonitorNavigationServer
            > recipe/CraftingIngredientRoles.java
            goety.GoetySoulTotemCrafting
            > recipe/RecipeIngredients.java
            embers.EreAlchemyRecipeHandler malum.LodestoneRecipeInputs
            > recipe/ReflectiveRecipeIngredients.java
            malum.LodestoneRecipeInputs wizardsreborn.WRIngredientPolicy
            > support/ProductionTargetDisplay.java
            ironsspellbooks.InkFluidSupport
            > tree/PlanTreeModel.java
            embers.EmbersMachineHints
            > tree/PlanTreeRenderer.java
            ironsspellbooks.InkFluidSupport ironsspellbooks.client.InkFluidRenderer
            > tree/RecipePreviewRenderer.java
            ironsspellbooks.InkFluidSupport ironsspellbooks.IronSpellBooksRecipe
            ironsspellbooks.IronSpellBooksRecipeCatalog ironsspellbooks.client.InkFluidRenderer jei.RSJeiPlugin
            pmmo.PmmoRSModule pmmo.PmmoSalvageCatalog pmmo.client.PmmoSalvageAccess
            vanilla.brewing.VanillaBrewingCatalog
            """;

    private static List<Source> sources;

    @BeforeAll
    static void readMainSources() throws IOException {
        try (var files = Files.walk(MAIN_ROOT)) {
            sources = new ArrayList<>();
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).sorted().toList()) {
                String path = MAIN_ROOT.relativize(file).toString().replace('\\', '/');
                if (path.startsWith(PROJECT_PATH)) path = path.substring(PROJECT_PATH.length());
                String code = NON_CODE.matcher(Files.readString(file)).replaceAll(" ");
                code = PACKAGE_DECLARATION.matcher(code).replaceFirst(" ");
                Set<String> references = QUALIFIED.matcher(code).results()
                        .map(match -> match.group().replaceAll("\\s+", ""))
                        .collect(Collectors.toSet());
                sources.add(new Source(path, references, LEGACY_RESOLVER.matcher(code).find()));
            }
        }
        assertTrue(sources.stream().anyMatch(source -> source.path().startsWith("crafting/model/")),
                "未读取到 crafting/model 源码");
    }

    @Test
    void modelDoesNotDependOnOtherCraftingPackages() {
        assertNoLinks(source -> source.path().startsWith("crafting/model/"),
                ref -> ref.startsWith(CRAFTING) && !ref.startsWith(CRAFTING + "model."),
                "模型不得回指其他合成包");
    }

    @Test
    void planningDoesNotDependOnBatchOrClient() {
        assertNoLinks(source -> source.path().startsWith("crafting/planning/"),
                ref -> ref.startsWith(CRAFTING + "batch.") || planUiReference(ref),
                "规划层不得引用批处理、树展示或客户端");
    }

    @Test
    void planServerAndSharedProtocolDoNotDependOnClient() {
        assertNoLinks(source -> source.path().startsWith("crafting/plan/server/")
                        || source.path().matches("crafting/plan/[^/]+\\.java"),
                CraftingLayerBoundaryGuardTest::planUiReference,
                "计划协议和服务端不得引用树展示或客户端");
    }

    private static boolean planUiReference(String ref) {
        return clientReference(ref) || ref.startsWith(CRAFTING + "tree.");
    }

    @Test
    void legacyResolverCallersCanOnlyDecrease() {
        List<String> unexpected = sources.stream()
                .filter(Source::linksLegacyResolver)
                .map(Source::path)
                .filter(path -> !path.equals(RESOLVER_FILE) && !LEGACY_RESOLVER_CALLERS.contains(path))
                .sorted().toList();
        assertNone(unexpected, "禁止新增旧求解器调用方");
    }

    @Test
    void craftingModLinksCanOnlyDecrease() {
        Set<Link> allowed = legacyModLinks();
        List<String> unexpected = sources.stream()
                .filter(source -> source.path().startsWith("crafting/"))
                .flatMap(source -> source.references().stream()
                        .filter(ref -> ref.startsWith(MODS))
                        .map(ref -> new Link(source.path(), ref)))
                .filter(link -> !allowed.contains(link))
                .map(Link::toString).sorted().toList();
        assertNone(unexpected, "禁止新增合成层对模组的直接依赖，请使用注册表或 SPI");
    }

    private static Set<Link> legacyModLinks() {
        Set<Link> links = new HashSet<>();
        String file = null;
        for (String line : LEGACY_MOD_LINKS.lines().map(String::strip).toList()) {
            if (line.startsWith("> ")) {
                file = "crafting/" + line.substring(2);
            } else if (!line.isEmpty()) {
                if (file == null) throw new IllegalStateException("模组依赖基线缺少文件名");
                for (String ref : line.split("\\s+")) {
                    if (!links.add(new Link(file, MODS + ref))) {
                        throw new IllegalStateException("模组依赖基线有重复项：" + file + " -> " + ref);
                    }
                }
            }
        }
        return links;
    }

    private static boolean clientReference(String ref) {
        return ref.startsWith("net.minecraft.client.") || ref.startsWith("com.mojang.blaze3d.")
                || ref.startsWith(PROJECT) && ref.contains(".client.");
    }

    private static void assertNoLinks(Predicate<Source> scope, Predicate<String> forbidden, String message) {
        List<String> links = sources.stream().filter(scope)
                .flatMap(source -> source.references().stream().filter(forbidden)
                        .map(ref -> new Link(source.path(), ref).toString()))
                .sorted().toList();
        assertNone(links, message);
    }

    private static void assertNone(List<String> violations, String message) {
        assertTrue(violations.isEmpty(), () -> message + "：\n" + String.join("\n", violations));
    }

    private record Source(String path, Set<String> references, boolean linksLegacyResolver) {}

    private record Link(String file, String target) {
        @Override
        public String toString() {
            return file + " -> " + target;
        }
    }
}
