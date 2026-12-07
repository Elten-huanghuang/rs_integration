package com.huanghuang.rsintegration.crafting;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** 检查源码和编译后的依赖，不加载被检查的类。 */
class CraftingLayerBoundaryGuardTest {
    private static final Path MAIN_ROOT = Path.of("src/main/java");
    private static final String PROJECT_PATH = "com/huanghuang/rsintegration/";
    private static final String PROJECT = "com.huanghuang.rsintegration.";
    private static final String CRAFTING = PROJECT + "crafting.";
    private static final String MODS = PROJECT + "mods.";
    private static final String RESOLVER_FILE = "crafting/CraftingResolver.java";
    private static final Path MAIN_CLASSES = Path.of("build/classes/java/main");
    private static final String CRAFTING_BINARY = PROJECT_PATH + "crafting/";
    private static final String MOD_TYPE_BINARY = PROJECT_PATH + "ModType";
    private static final Pattern CLASS_NAME_LITERAL = Pattern.compile("(?:[A-Za-z_$][\\w$]*[./])+(?:[\\w$]+)?");

    private static final Set<String> MOD_TYPE_CLASS_NAMES = Set.of(
            "com.huanghuang.rsintegration.crafting.fluid.FluidContainerRecipe",
            "com.huanghuang.rsintegration.mods.farmingforblockheads.MarketBatchDelegate",
            "com.huanghuang.rsintegration.mods.farmingforblockheads.MarketRecipeWrapper",
            "com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipe",
            "com.va11halla.casualness_delight.recipe.DeepFryingRecipe",
            "dev.xkmc.youkaishomecoming.content.pot.cooking.",
            "net.blay09.mods.farmingforblockheads.",
            "net.satisfy.farm_and_charm.recipe.CookingPotRecipe");

    // 每行记录一个包到同一强连通分量内其他包的现有边；点号代表 crafting 根包。
    private static final String CYCLIC_PACKAGE_EDGES = """
            .: availability batch consumption endpoint external fluid graph loadbalancer plan planning progress recipe recovery
            availability: . endpoint planning
            batch: . availability consumption endpoint fluid graph monitor plan plan.server planning progress recipe
            client: plan.client progress
            consumption: . graph
            endpoint: .
            external: . batch consumption endpoint graph planning progress recovery
            fluid: . planning recipe
            graph: . batch consumption
            loadbalancer: . batch consumption endpoint graph progress
            monitor: . batch plan.client progress
            plan: . batch consumption endpoint graph plan.server
            plan.client: . batch client graph plan planning progress tree
            plan.server: . batch endpoint plan planning
            planning: . endpoint graph plan recipe
            progress: . batch client endpoint graph monitor plan plan.client planning
            recipe: . batch consumption graph
            recovery: . endpoint
            tree: . batch fluid graph plan plan.client recipe
            """;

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
    private static Map<String, Bytecode> bytecode;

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

    @BeforeAll
    static void readMainBytecode() throws IOException {
        bytecode = new HashMap<>();
        try (var files = Files.walk(MAIN_CLASSES.resolve(PROJECT_PATH))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".class")).toList()) {
                try (var input = Files.newInputStream(file)) {
                    ClassReader reader = new ClassReader(input);
                    bytecode.put(reader.getClassName(), inspect(reader));
                }
            }
        }
        for (String required : List.of("crafting/model/IngredientKey", "crafting/plan/PlanResponse",
                "crafting/plan/server/PreviewInventorySyncManager", "crafting/planning/ImmutableRecipeGraphProjector",
                "crafting/monitor/MonitorMaterialsResponse", "crafting/progress/MonitorNavigationResultPacket",
                "crafting/batch/BatchCraftNetworkHandler", "ModType")) {
            assertTrue(bytecode.containsKey(PROJECT_PATH + required), "未读取到字节码：" + required);
        }
    }

    private static Bytecode inspect(ClassReader reader) {
        Set<String> links = new HashSet<>();
        Set<String> literals = new HashSet<>();
        var node = new ClassNode();
        var collector = new Remapper() {
            @Override
            public String map(String name) {
                links.add(name);
                return name;
            }
        };
        // 描述符、泛型签名、注解和 invokedynamic 的方法句柄不一定都有单独的类常量。
        reader.accept(new ClassRemapper(node, collector), ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        char[] buffer = new char[reader.getMaxStringLength()];
        for (int index = 1; index < reader.getItemCount(); index++) {
            int item = reader.getItem(index);
            if (item == 0) continue; // long / double 占两个槽。
            switch (reader.readByte(item - 1)) {
                case 7 -> {
                    Type type = (Type) reader.readConst(index, buffer);
                    while (type.getSort() == Type.ARRAY) type = type.getElementType();
                    if (type.getSort() == Type.OBJECT) links.add(type.getInternalName());
                }
                case 8 -> {
                    if (outerClass(reader.getClassName()).equals(MOD_TYPE_BINARY)) {
                        literals.add((String) reader.readConst(index, buffer));
                    }
                }
                default -> { }
            }
        }
        links.remove(reader.getClassName());
        return new Bytecode(links, literals,
                clientOnly(node.visibleAnnotations) || clientOnly(node.invisibleAnnotations));
    }

    private static boolean clientOnly(List<AnnotationNode> annotations) {
        if (annotations == null) return false;
        for (var annotation : annotations) {
            if (!annotation.desc.equals("Lnet/minecraftforge/api/distmarker/OnlyIn;")) continue;
            for (Object value : annotation.values) {
                if (value instanceof String[] enumeration
                        && enumeration[0].equals("Lnet/minecraftforge/api/distmarker/Dist;")
                        && enumeration[1].equals("CLIENT")) return true;
            }
        }
        return false;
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

    @Test
    void sharedBytecodeDoesNotLinkClientTypes() {
        List<String> violations = new ArrayList<>();
        bytecode.forEach((name, type) -> {
            if (!isCommonClass(name)) return;
            for (String ref : type.links()) {
                if (isClientType(ref) || disallowedLayer(name, ref)) {
                    violations.add(new Link(name, ref).toString());
                }
            }
        });
        assertNone(violations.stream().sorted().toList(), "公共网络、模型或规划字节码越过端别或分层边界");
    }

    @Test
    void bytecodeCyclesCanOnlyLoseEdges() {
        Set<Link> allowed = new HashSet<>();
        CYCLIC_PACKAGE_EDGES.lines().filter(line -> !line.isBlank()).forEach(line -> {
            String[] parts = line.split(": ", 2);
            for (String target : parts[1].split(" ")) allowed.add(new Link(parts[0], target));
        });
        var added = cyclicPackageEdges().stream().filter(edge -> !allowed.contains(edge))
                .map(Link::toString).sorted().toList();
        assertNone(added, "合成包字节码不得形成新环或扩充现有强连通分量内的边");
    }

    @Test
    void modTypeReflectionNamesCanOnlyDecrease() {
        var added = modTypeClassNames().stream().filter(name -> !MOD_TYPE_CLASS_NAMES.contains(name))
                .sorted().toList();
        assertNone(added, "禁止在 ModType 中新增反射类名或包名前缀，请由模组接入");
    }

    private static boolean isCommonClass(String name) {
        if (name.startsWith(CRAFTING_BINARY + "model/")
                || name.startsWith(CRAFTING_BINARY + "planning/")
                || name.startsWith(CRAFTING_BINARY + "plan/server/")) return true;

        String outer = outerClass(name);
        String owner = outer.substring(0, outer.lastIndexOf('/') + 1);
        String simple = outer.substring(owner.length());
        if (owner.equals(CRAFTING_BINARY + "plan/")) return true;
        if (owner.equals(CRAFTING_BINARY + "batch/")) {
            return simple.endsWith("Packet") || simple.equals("BatchCraftNetworkHandler");
        }
        if (owner.equals(CRAFTING_BINARY + "monitor/")) {
            return simple.endsWith("Packet") || simple.endsWith("Request") || simple.endsWith("Response")
                    || simple.equals("MonitorMaterialCodec");
        }
        if (owner.equals(CRAFTING_BINARY + "progress/")) {
            return simple.endsWith("Packet") || simple.equals("CraftMaterialView");
        }
        if (owner.equals(PROJECT_PATH + "mods/rs/monitor/")) return simple.endsWith("Packet");
        return outer.equals(CRAFTING_BINARY + "network/CraftClientPacketBridge")
                || outer.equals(PROJECT_PATH + "feature/ftbquests/QuestMissingBookmarkPacket");
    }

    private static boolean isClientType(String name) {
        if (platformClientType(name) || name.contains("/client/")) return true;
        Bytecode target = bytecode.get(name);
        // 旧监控类仍有未迁包的客户端类，例如 CraftProgressScreen、RsMonitorClient。
        return target != null && (target.clientOnly() || target.links().stream().anyMatch(
                CraftingLayerBoundaryGuardTest::platformClientType));
    }

    private static boolean platformClientType(String name) {
        return name.startsWith("net/minecraft/client/") || name.startsWith("com/mojang/blaze3d/");
    }

    private static boolean disallowedLayer(String name, String reference) {
        if (name.startsWith(CRAFTING_BINARY + "model/")) {
            return reference.startsWith(CRAFTING_BINARY) && !reference.startsWith(CRAFTING_BINARY + "model/");
        }
        if (name.startsWith(CRAFTING_BINARY + "planning/")) {
            return reference.startsWith(CRAFTING_BINARY + "batch/") || reference.startsWith(CRAFTING_BINARY + "tree/");
        }
        return name.startsWith(CRAFTING_BINARY + "plan/") && reference.startsWith(CRAFTING_BINARY + "tree/");
    }

    private static Set<Link> cyclicPackageEdges() {
        Map<String, Set<String>> graph = new HashMap<>();
        bytecode.forEach((name, type) -> {
            if (!name.startsWith(CRAFTING_BINARY)) return;
            String from = craftingPackage(name);
            Set<String> destinations = graph.computeIfAbsent(from, ignored -> new HashSet<>());
            type.links().stream().filter(ref -> ref.startsWith(CRAFTING_BINARY))
                    .map(CraftingLayerBoundaryGuardTest::craftingPackage)
                    .filter(to -> !from.equals(to)).forEach(destinations::add);
        });
        Map<String, Set<String>> reachability = new HashMap<>();
        Set<Link> cyclic = new HashSet<>();
        graph.forEach((from, outgoing) -> {
            for (String to : outgoing) {
                // 一条边处在同一强连通分量，当且仅当终点能回到起点。
                if (reachability.computeIfAbsent(to, start -> reachable(graph, start)).contains(from)) {
                    cyclic.add(new Link(from, to));
                }
            }
        });
        return cyclic;
    }

    private static Set<String> reachable(Map<String, Set<String>> graph, String from) {
        Set<String> visited = new HashSet<>();
        var pending = new ArrayDeque<String>();
        pending.add(from);
        while (!pending.isEmpty()) {
            String current = pending.removeFirst();
            if (visited.add(current)) pending.addAll(graph.getOrDefault(current, Set.of()));
        }
        return visited;
    }

    private static String craftingPackage(String name) {
        String relative = name.substring(CRAFTING_BINARY.length());
        int separator = relative.lastIndexOf('/');
        return separator < 0 ? "." : relative.substring(0, separator).replace('/', '.');
    }

    private static Set<String> modTypeClassNames() {
        return bytecode.entrySet().stream().filter(entry -> outerClass(entry.getKey()).equals(MOD_TYPE_BINARY))
                .flatMap(entry -> entry.getValue().literals().stream())
                // 唯一已有的 GUI 语言键不是类名；拼接类名时也检查常量前缀。
                .filter(value -> !value.equals("gui.rs_integration.jei.fluid_container_craft"))
                .filter(value -> CLASS_NAME_LITERAL.matcher(value.split("[\\x01\\x02]", 2)[0]).matches()
                        || value.contains("com.huanghuang.rsintegration.mods.")
                        || value.contains("com/huanghuang/rsintegration/mods/"))
                .collect(Collectors.toSet());
    }

    private static String outerClass(String name) {
        int nested = name.indexOf('$');
        return nested < 0 ? name : name.substring(0, nested);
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

    private record Bytecode(Set<String> links, Set<String> literals, boolean clientOnly) {}

    private record Link(String file, String target) {
        @Override
        public String toString() {
            return file + " -> " + target;
        }
    }
}
