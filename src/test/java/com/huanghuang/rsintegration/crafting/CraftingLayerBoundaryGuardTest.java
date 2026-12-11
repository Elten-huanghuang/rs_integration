package com.huanghuang.rsintegration.crafting;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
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
    // graph 同时含图描述和运行时，自身包名不代表层级；共享协议不得链接批处理或服务端投影。
    private static final String CYCLIC_PACKAGE_EDGES = """
            .: batch graph loadbalancer planning progress
            availability: . planning
            batch: . availability fluid graph monitor plan.server planning progress
            client: plan.client progress
            fluid: . planning
            graph: . batch
            loadbalancer: . batch graph progress
            monitor: . batch plan.client progress
            plan.client: . batch client planning progress tree
            plan.server: . batch planning
            planning: . graph
            progress: . batch client graph monitor plan.client planning
            tree: . batch fluid plan.client
            """;

    // 注释和字符串不构成 Java 类型依赖。普通、静态、通配导入和源码内全限定名共用扫描。
    private static final Pattern NON_CODE = Pattern.compile(
            "\"\"\"(?s:.*?)\"\"\"|\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'"
                    + "|//[^\\r\\n]*|/\\*(?s:.*?)\\*/");
    private static final Pattern PACKAGE_DECLARATION = Pattern.compile("\\bpackage\\s+[^;]+;");
    private static final Pattern QUALIFIED = Pattern.compile(
            "\\b(?:com|net)\\s*\\.\\s*[\\w$]+(?:\\s*\\.\\s*[\\w$]+)*(?:\\s*\\.\\s*\\*)?");
    // 退役规划轨不得通过改包名、反射或新建同名类重新出现。
    private static final Pattern RETIRED_PLANNING = Pattern.compile(
            "\\b(?:CraftingResolver|ResolutionContext|CandidateEngine|HybridBranchPlanning"
                    + "|PurePlanAdapter|StepExecutor|CheckedRecipeBranches|executeCraftingSteps"
                    + "|selectLegacyIteratorInput|supplyNextIteratorLevel)\\b");
    private static final String CRAFT_CLIENT_BRIDGE = CRAFTING_BINARY + "network/CraftClientPacketBridge";
    private static final Set<String> WORKBENCH_EXECUTION = Set.of(
            "AsyncCraftChain", "AsyncCraftManager", "FlatCraftExecutor", "StableRecipeBatch",
            "ExtractionLedger", "MaterialAccess");

    // 相对 crafting/ 的文件和相对 mods. 的完整目标逐项匹配；U1–U5 每消一条就删除一条。
    private static final String LEGACY_MOD_LINKS = """
            > AsyncCraftChain.java
            crockpot.CrockPotBatchDelegate embers.EreAlchemyDelegateMode embers.EreAlchemyInferDelegate
            ironfurnaces.IronFurnaceMachinePriority
            > ExtractionLedger.java
            goety.GoetySoulTotemCrafting
            > FlatCraftExecutor.java
            slashblade.SlashBladeRecipeHandler
            > IngredientMatcher.java
            ironsspellbooks.IronSpellBooksRecipeCatalog
            slashblade.SlashBladeRecipeHandler
            > MaterialMatcher.java
            ironsspellbooks.IronSpellBooksRecipeCatalog
            > RecipeIndex.java
            farmersdelight.MinersDelightCopperPotSupport
            ironsspellbooks.IronSpellBooksRecipe
            ironsspellbooks.IronSpellBooksRecipeCatalog
            > batch/BatchCraftNetworkHandler.java
            rs.monitor.RsMonitorCancelPacket rs.monitor.RsMonitorMaterialsPacket rs.monitor.RsMonitorScopePacket
            rs.monitor.RsNetworkMonitorSelectPacket rs.monitor.RsOpenCraftingMonitorPacket
            rs.monitor.RsReturnToCraftingTerminalPacket
            > batch/ConsumerCraftingRuntime.java
            crockpot.CrockPotCategoryPlanning crockpot.CrockPotFoodValues crockpot.CrockPotRecipeHandler
            > batch/CraftDisplayMaterials.java
            ironsspellbooks.IronSpellBooksRecipeCatalog
            > batch/CraftExecutionRequestService.java
            crockpot.CrockPotCategoryPlanning crockpot.CrockPotInventory
            crockpot.CrockPotRecipeHandler
            farmersdelight.MinersDelightCopperPotSupport goety.GoetyBatchDelegate
            goety.GoetyRecipeHandler
            summoningrituals.SummoningRitualAltarBatchDelegate vanilla.SmithingRecipeHandler
            > batch/CraftMachineBindingSupport.java
            farmersdelight.MinersDelightCopperPotSupport
            > batch/CraftMarketPlanService.java
            farmingforblockheads.MarketRecipeWrapper
            > batch/CraftPlanningApplicationService.java
            aether.AetherFurnaceBatchDelegate
            crockpot.CrockPotCategoryPlanning crockpot.CrockPotFuelPolicy crockpot.CrockPotInventory
            crockpot.CrockPotRecipeHandler embers.EmbersPlanInfo embers.EreAlchemyDelegateMode
            farmersdelight.FarmersDelightRecipeHandler farmersdelight.MinersDelightCopperPotSupport
            farmingforblockheads.MarketRecipeWrapper forbidden.FaRitualWrapper
            goety.GoetyInitialMaterials goety.GoetyRecipeHandler
            immortalersdelight.EnchantalCoolerBatchDelegate
            slashblade.SlashBladePlanning slashblade.SlashBladeRecipeHandler
            summoningrituals.SummoningRitualAltarBatchDelegate vanilla.SmithingRecipeHandler
            > batch/CraftPreviewSteps.java
            slashblade.SlashBladePlanning
            > batch/GenericBatchDelegate.java
            goety.GoetySoulTotemCrafting slashblade.SlashBladeRecipeHandler
            vanilla.SmithingRecipeHandler
            > batch/RecipeAvailabilityChecker.java
            crockpot.CrockPotRecipeHandler
            farmersdelight.MinersDelightCopperPotSupport
            goety.GoetyMaterialAvailability goety.GoetyRecipeHandler
            vanilla.SmithingRecipeHandler
            > fluid/FluidContainerCatalog.java
            ironsspellbooks.InkBottleFluidHandler
            > fluid/FluidContainerTransfer.java
            ironsspellbooks.AlchemistBottleSupport ironsspellbooks.InkBottleFluidHandler
            > loadbalancer/LoadBalancer.java
            ironfurnaces.IronFurnaceMachinePriority
            > plan/client/CraftingPlanScreen.java
            apotheosis.ApothSpawnerPlanTarget apotheosis.network.ApothSpawnerExecutePacket
            embers.EreAlchemyDelegateMode
            > planning/PlanningStateValidator.java
            lychee.LycheeVirtualCatalysts
            > progress/MonitorOpenPacket.java
            rs.monitor.RsMonitorNavigationServer
            > recipe/CraftingIngredientRoles.java
            goety.GoetySoulTotemCrafting
            > recipe/RecipeIngredients.java
            embers.EreAlchemyRecipeHandler malum.LodestoneRecipeInputs
            > recipe/ReflectiveRecipeIngredients.java
            malum.LodestoneRecipeInputs wizardsreborn.WRIngredientPolicy
            > tree/PlanTreeModel.java
            embers.EmbersMachineHints
            > tree/RecipePreviewRenderer.java
            ironsspellbooks.IronSpellBooksRecipe
            ironsspellbooks.IronSpellBooksRecipeCatalog jei.RSJeiPlugin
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
                sources.add(new Source(path, references));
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
                    literals.add((String) reader.readConst(index, buffer));
                }
                default -> { }
            }
        }
        links.remove(reader.getClassName());
        Set<String> bridgeCalls = node.methods.stream().flatMap(method -> {
            List<String> calls = new ArrayList<>();
            for (AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode call && call.owner.equals(CRAFT_CLIENT_BRIDGE)) {
                    calls.add(call.name);
                }
            }
            return calls.stream();
        }).collect(Collectors.toSet());
        Set<String> clientGuardedBridgeMethods = node.name.equals(CRAFT_CLIENT_BRIDGE)
                ? node.methods.stream()
                        .filter(method -> startsWithPhysicalClientGate(method.instructions.toArray()))
                        .map(method -> method.name).collect(Collectors.toSet())
                : Set.of();
        return new Bytecode(links, literals,
                clientOnly(node.visibleAnnotations) || clientOnly(node.invisibleAnnotations),
                bridgeCalls, clientGuardedBridgeMethods);
    }

    private static boolean startsWithPhysicalClientGate(AbstractInsnNode[] instructions) {
        var executable = Arrays.stream(instructions)
                .filter(instruction -> instruction.getOpcode() >= 0).limit(4).toList();
        if (executable.size() != 4) return false;
        return executable.get(0) instanceof FieldInsnNode environment
                && environment.getOpcode() == Opcodes.GETSTATIC
                && environment.owner.equals("net/minecraftforge/fml/loading/FMLEnvironment")
                && environment.name.equals("dist")
                && executable.get(1) instanceof FieldInsnNode side
                && side.getOpcode() == Opcodes.GETSTATIC
                && side.owner.equals("net/minecraftforge/api/distmarker/Dist")
                && side.name.equals("CLIENT")
                && executable.get(2).getOpcode() == Opcodes.IF_ACMPEQ
                && executable.get(3).getOpcode() == Opcodes.RETURN;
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
        assertNoLinks(source -> source.path().matches("crafting/plan/[^/]+\\.java"),
                ref -> ref.startsWith(CRAFTING + "batch.") || ref.startsWith(CRAFTING + "plan.server."),
                "共享计划协议不得回指批处理或服务端作业");
    }

    private static boolean planUiReference(String ref) {
        return clientReference(ref) || ref.startsWith(CRAFTING + "tree.");
    }

    @Test
    void retiredPlanningSymbolsCannotReturn() throws IOException {
        List<String> unexpected = new ArrayList<>();
        try (var files = Files.walk(Path.of("src"))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                if (file.endsWith(Path.of("crafting/CraftingLayerBoundaryGuardTest.java"))) continue;
                var names = RETIRED_PLANNING.matcher(Files.readString(file));
                if (names.find() || RETIRED_PLANNING.matcher(file.getFileName().toString()).find()) {
                    unexpected.add(file.toString());
                }
            }
        }
        bytecode.forEach((owner, type) -> {
            if (isRetiredPlanningClass(owner)) unexpected.add(owner);
            type.links().stream().filter(CraftingLayerBoundaryGuardTest::isRetiredPlanningClass)
                    .forEach(ref -> unexpected.add(new Link(owner, ref).toString()));
            type.literals().stream().filter(value -> RETIRED_PLANNING.matcher(value).find())
                    .forEach(ref -> unexpected.add(new Link(owner, ref).toString()));
        });
        assertNone(unexpected.stream().sorted().toList(), "退役规划轨不可出现在源码、字节码或反射中");
    }

    private static boolean isRetiredPlanningClass(String binaryName) {
        String outer = outerClass(binaryName);
        return RETIRED_PLANNING.matcher(outer.substring(outer.lastIndexOf('/') + 1)).matches();
    }

    @Test
    void clientBridgeIsInstalledAndDispatchedOnlyOnPhysicalClient() {
        var bridge = bytecode.get(CRAFT_CLIENT_BRIDGE);
        assertTrue(bridge != null && !bridge.clientOnly(), "公共网络需要双端可加载的桥");
        assertTrue(bridge.clientGuardedBridgeMethods().containsAll(Set.of("bind", "dispatch")),
                "桥的注册与分发必须先检查物理端别");
        List<String> binders = new ArrayList<>();
        List<String> unsafe = new ArrayList<>();
        bytecode.forEach((name, type) -> {
            if (!type.bridgeCalls().contains("bind")) return;
            binders.add(name);
            if (!type.clientOnly()) unsafe.add(name);
        });
        assertTrue(!binders.isEmpty(), "必须存在物理客户端的包处理器注册");
        assertNone(unsafe.stream().sorted().toList(), "公共或服务端代码不得安装客户端处理器");
    }

    @Test
    void craftingModLinksCanOnlyDecrease() {
        Set<Link> allowed = legacyModLinks();
        Set<Link> observed = sources.stream()
                .filter(source -> source.path().startsWith("crafting/"))
                .flatMap(source -> source.references().stream()
                        .filter(ref -> ref.startsWith(MODS))
                        .map(ref -> new Link(source.path(), ref)))
                .collect(Collectors.toSet());
        assertNone(observed.stream().filter(link -> !allowed.contains(link))
                .map(Link::toString).sorted().toList(), "禁止新增合成层对模组的直接依赖，请使用注册表或 SPI");
        assertNone(allowed.stream().filter(link -> !observed.contains(link))
                .map(Link::toString).sorted().toList(), "已经消失的模组依赖必须从基线移除");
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
    void jeiLayoutCollaboratorsAreOnlyReachableFromTheClientMixin() {
        String client = PROJECT_PATH + "mods/jei/client/";
        String mixin = PROJECT_PATH + "mixin/jei/RecipeGuiLayoutsMixin";
        Set<String> layoutTypes = bytecode.keySet().stream().filter(name -> name.startsWith(client + "JeiRecipe")
                || name.startsWith(client + "JeiForbiddenRitualIdentity")).collect(Collectors.toSet());
        var layoutMixin = bytecode.get(mixin);
        assertTrue(layoutMixin != null && layoutTypes.contains(client + "JeiRecipeLayoutButtons")
                        && layoutMixin.links().contains(client + "JeiRecipeLayoutButtons"),
                "必须从 JEI 客户端混入使用按钮协作者");
        var violations = new ArrayList<String>();
        bytecode.forEach((name, type) -> {
            if (name.equals(mixin) || layoutTypes.contains(name)) return;
            type.links().stream().filter(layoutTypes::contains)
                    .forEach(ref -> violations.add(new Link(name, ref).toString()));
        });
        assertNone(violations.stream().sorted().toList(), "JEI 布局协作者不得被其他入口加载");
    }

    @Test
    void workbenchExecutionStaysInsideTheRuntime() {
        String executor = CRAFTING_BINARY + "FlatCraftExecutor";
        Set<String> local = Set.of(executor, CRAFTING_BINARY + "AsyncCraftChain",
                CRAFTING_BINARY + "StableRecipeBatch");
        Set<String> applications = Set.of("ConsumerCraftingRuntime", "CraftPlanningApplicationService",
                "CraftExecutionRequestService", "CraftExecutionService");
        var illegal = new ArrayList<String>();
        bytecode.forEach((name, type) -> {
            String owner = outerClass(name);
            for (String ref : type.links()) {
                String target = outerClass(ref);
                if (target.equals(executor) && !local.contains(owner)
                        || workbenchRuntimeClass(owner) && (target.startsWith(CRAFTING_BINARY + "planning/")
                        || target.startsWith(CRAFTING_BINARY + "batch/")
                        && applications.contains(target.substring(target.lastIndexOf('/') + 1)))) {
                    illegal.add(new Link(name, ref).toString());
                }
            }
        });
        assertNone(illegal.stream().distinct().sorted().toList(), "工作台执行器仅供图链使用，执行运行时不得回指规划或应用编排");
    }

    private static boolean workbenchRuntimeClass(String outer) {
        return outer.startsWith(CRAFTING_BINARY)
                && WORKBENCH_EXECUTION.contains(outer.substring(CRAFTING_BINARY.length()));
    }

    @Test
    void bytecodeCyclesCanOnlyLoseEdges() {
        Set<Link> allowed = new HashSet<>();
        CYCLIC_PACKAGE_EDGES.lines().filter(line -> !line.isBlank()).forEach(line -> {
            String[] parts = line.split(": ", 2);
            for (String target : parts[1].split(" ")) allowed.add(new Link(parts[0], target));
        });
        Set<Link> observed = cyclicPackageEdges();
        var added = observed.stream().filter(edge -> !allowed.contains(edge))
                .map(Link::toString).sorted().toList();
        assertNone(added, "合成包字节码不得形成新环或扩充现有强连通分量内的边");
        assertNone(allowed.stream().filter(edge -> !observed.contains(edge))
                .map(Link::toString).sorted().toList(), "已经消失的环边必须从基线移除");
    }

    @Test
    void containerTransferContractsAndSettlementStayOutsideDependencyCycles() {
        String contract = PROJECT_PATH + "api/transfer/RSIContainerTransferProcessors";
        String settlement = PROJECT_PATH + "feature/containertransfer/ContainerTransferProcessing";
        String packet = PROJECT_PATH + "network/transfer/StoreAllPacket";
        assertTrue(bytecode.keySet().containsAll(Set.of(contract, settlement, packet)),
                "必须读取到容器转移契约、结算和数据包的字节码");

        Map<String, Set<String>> graph = new HashMap<>();
        bytecode.forEach((name, type) -> {
            String from = outerClass(name);
            type.links().stream().map(CraftingLayerBoundaryGuardTest::outerClass)
                    .filter(to -> bytecode.containsKey(to) && !from.equals(to))
                    .forEach(to -> graph.computeIfAbsent(from, ignored -> new HashSet<>()).add(to));
        });
        var cyclic = List.of(contract, settlement).stream().flatMap(from -> graph.getOrDefault(from, Set.of())
                .stream().filter(to -> reachable(graph, to).contains(from)).map(to -> new Link(from, to).toString()))
                .toList();
        assertNone(cyclic, "容器转移契约和结算不得进入强连通分量");
        var packageLinks = List.of(contract, settlement).stream()
                .map(type -> type.substring(0, type.lastIndexOf('/') + 1))
                .flatMap(pkg -> graph.keySet().stream().filter(from -> from.startsWith(pkg))
                        .flatMap(from -> graph.get(from).stream().filter(to -> !to.startsWith(pkg))
                                .map(to -> new Link(from, to).toString())))
                .sorted().toList();
        assertNone(packageLinks, "容器转移契约和结算所在包须保持单向被依赖，避免扩大已有包环");
        assertNone(bytecode.get(packet).links().stream().filter(CraftingLayerBoundaryGuardTest::isClientType)
                .sorted().toList(), "容器转移数据包不得链接客户端字节码");
    }

    @Test
    void modTypeReflectionNamesCanOnlyDecrease() {
        var added = modTypeClassNames().stream().filter(name -> !MOD_TYPE_CLASS_NAMES.contains(name))
                .sorted().toList();
        assertNone(added, "禁止在 ModType 中新增反射类名或包名前缀，请由模组接入");
    }

    private static boolean isCommonClass(String name) {
        if (name.startsWith(CRAFTING_BINARY + "model/")
                || name.startsWith(CRAFTING_BINARY + "fluid/token/")
                || name.startsWith(CRAFTING_BINARY + "planning/")
                || name.startsWith(CRAFTING_BINARY + "plan/server/")) return true;

        String outer = outerClass(name);
        if (workbenchRuntimeClass(outer)
                || outer.equals(PROJECT_PATH + "mods/forbidden/FaCraftPacket")
                || outer.equals(CRAFTING_BINARY + "batch/ImmediateWorkbenchPlanning")) return true;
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
        return outer.equals(CRAFT_CLIENT_BRIDGE)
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
        if (!name.startsWith(CRAFTING_BINARY + "plan/")) return false;
        if (reference.startsWith(CRAFTING_BINARY + "tree/")) return true;
        return name.indexOf('/', (CRAFTING_BINARY + "plan/").length()) == -1
                && (reference.startsWith(CRAFTING_BINARY + "batch/")
                || reference.startsWith(CRAFTING_BINARY + "plan/server/"));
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

    private record Source(String path, Set<String> references) {}

    private record Bytecode(Set<String> links, Set<String> literals, boolean clientOnly,
                            Set<String> bridgeCalls, Set<String> clientGuardedBridgeMethods) {}

    private record Link(String file, String target) {
        @Override
        public String toString() {
            return file + " -> " + target;
        }
    }
}
