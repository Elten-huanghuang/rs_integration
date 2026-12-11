package com.huanghuang.rsintegration.recipe;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.TreeScanner;
import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.batch.HandlerVirtualExchangeBatchDelegate;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.mods.malum.MalumRecipeHandler;
import com.huanghuang.rsintegration.mods.touhoulittlemaid.TlmAltarRecipeHandler;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CampfireCookingRecipe;
import net.minecraft.world.item.crafting.CookingBookCategory;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import javax.tools.ToolProvider;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockingDetails;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class RecipeConsolidatedTest {
    @Nested
    class HandlerContractCheck {
        @Test
        void registeredHandlersAndOptionalIntegrationSourcesRespectPlanningContracts() throws Exception {
            var sources = readHandlerSources();
            var registered = ModRecipeHandlers.registeredHandlers();
            assertFalse(registered.isEmpty());
            var errors = new ArrayList<String>();
            var productCode = ModRecipeHandler.class.getProtectionDomain().getCodeSource();
            for (var handler : registered) {
                // 单测可注册替身；可选模组源码由下方 AST 扫描覆盖。
                var type = handler.getClass();
                if (!mockingDetails(handler).isMock() && productCode.equals(type.getProtectionDomain().getCodeSource())
                        && !type.isAnonymousClass() && !type.isLocalClass() && !sources.containsKey(type.getSimpleName())) {
                    errors.add(type.getName() + "：已注册，但契约检查没有对应源码");
                }
            }
            for (var type : sources.values()) {
                if (!handlerType(type, sources, new HashSet<>())) continue;
                Map<String, MethodTree> methods = methodsOf(type);
                var claim = methods.get("canHandle");
                if (readsRecipeInstance(claim, methods, new HashSet<>())
                        && !declares(type, "cacheByRecipeClass", sources)) {
                    errors.add(type.getSimpleName() + "：按配方实例认领，需要关闭按类缓存");
                }
                var projection = methods.get("supportsBackgroundPlanning");
                if (projection != null && !samePredicate(projection, claim)
                        && !projection.getBody().toString().contains("super.supportsBackgroundPlanning(")
                        && !declaresAny(type, sources, Set.of("terminalMode", "usesFrozenTerminalPrefix",
                                "requiresFrozenPlanningRoot", "projectImmutableRecipes", "getDeclaredOutputs",
                                "hasStructuredOutputContract"))) {
                    errors.add(type.getSimpleName() + "：投影条件窄于认领条件，需要声明终端或冻结能力");
                }
                var runtime = methods.get("hasRuntimeDependentPrimaryNbt");
                if (runtime != null && !"false".equals(singleReturn(runtime))
                        && !declaresAny(type, sources, Set.of("getPrimaryOutputNbtSourceInput",
                                "getDeclaredOutputs", "hasStructuredOutputContract"))) {
                    errors.add(type.getSimpleName() + "：运行时 NBT 需要来源槽或结构化产物声明");
                }
            }
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors.stream().sorted().toList()));
        }

        private Map<String, ClassTree> readHandlerSources() throws Exception {
            var compiler = ToolProvider.getSystemJavaCompiler();
            try (var files = Files.walk(Path.of("src/main/java"));
                 var manager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
                var paths = new ArrayList<Path>();
                for (Path path : files.filter(file -> file.toString().endsWith(".java")).toList()) {
                    String source = Files.readString(path);
                    if (source.contains("canHandle(") || source.contains("extends AbstractRecipeHandler")
                            || source.contains("implements ModRecipeHandler")) paths.add(path);
                }
                var task = (JavacTask) compiler.getTask(null, manager, null, List.of("-proc:none"), null,
                        manager.getJavaFileObjectsFromPaths(paths));
                var sources = new HashMap<String, ClassTree>();
                var scan = new TreePathScanner<Void, Void>() {
                    @Override public Void visitClass(ClassTree type, Void unused) {
                        if (!type.getSimpleName().isEmpty()) sources.put(type.getSimpleName().toString(), type);
                        return super.visitClass(type, unused);
                    }
                };
                for (CompilationUnitTree source : task.parse()) scan.scan(source, null);
                return sources;
            }
        }

        private boolean handlerType(ClassTree type, Map<String, ClassTree> sources, Set<ClassTree> chain) {
            if (!chain.add(type)) return false;
            if (type.getImplementsClause().stream().anyMatch(expr -> expr.toString().equals("ModRecipeHandler"))) return true;
            ClassTree parent = parentOf(type, sources);
            return parent != null && handlerType(parent, sources, chain);
        }

        private Map<String, MethodTree> methodsOf(ClassTree type) {
            var methods = new HashMap<String, MethodTree>();
            for (var member : type.getMembers()) {
                if (member instanceof MethodTree method && method.getBody() != null) {
                    methods.putIfAbsent(method.getName().toString(), method);
                }
            }
            return methods;
        }

        private ClassTree parentOf(ClassTree type, Map<String, ClassTree> sources) {
            return type.getExtendsClause() == null ? null : sources.get(type.getExtendsClause().toString());
        }

        private boolean declares(ClassTree type, String name, Map<String, ClassTree> sources) {
            return declaresAny(type, sources, Set.of(name));
        }

        private boolean declaresAny(ClassTree type, Map<String, ClassTree> sources, Set<String> names) {
            var seen = new HashSet<ClassTree>();
            for (ClassTree current = type; current != null && seen.add(current); current = parentOf(current, sources)) {
                if (methodsOf(current).keySet().stream().anyMatch(names::contains)) return true;
            }
            return false;
        }

        private boolean samePredicate(MethodTree projection, MethodTree claim) {
            String body = singleReturn(projection);
            if (body.isEmpty() || projection.getParameters().size() != 1) return false;
            // 仅相同表达式或直接调用认领方法能证明没有额外的投影白名单。
            return body.equals("canHandle(" + projection.getParameters().get(0).getName() + ")")
                    || body.equals(singleReturn(claim));
        }

        private String singleReturn(MethodTree method) {
            if (method == null || method.getBody().getStatements().size() != 1
                    || !(method.getBody().getStatements().get(0) instanceof ReturnTree result)) return "";
            return result.getExpression() == null ? "" : result.getExpression().toString();
        }

        private boolean readsRecipeInstance(MethodTree method, Map<String, MethodTree> methods, Set<MethodTree> seen) {
            if (method == null || method.getParameters().isEmpty() || !seen.add(method)) return false;
            String recipe = method.getParameters().get(0).getName().toString();
            boolean[] reads = {false};
            new TreeScanner<Void, Void>() {
                @Override public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
                    var select = call.getMethodSelect();
                    if (select instanceof MemberSelectTree member) {
                        if (member.getExpression().toString().equals(recipe) && !member.getIdentifier().contentEquals("getClass")) {
                            reads[0] = true;
                        }
                        if (member.getExpression().toString().equals("Reflect") && member.getIdentifier().contentEquals("invoke")
                                && !call.getArguments().isEmpty() && call.getArguments().get(0).toString().equals(recipe)) {
                            reads[0] = true;
                        }
                    } else if (!call.getArguments().isEmpty() && call.getArguments().get(0).toString().equals(recipe)) {
                        reads[0] |= readsRecipeInstance(methods.get(select.toString()), methods, seen);
                    }
                    return super.visitMethodInvocation(call, unused);
                }
            }.scan(method.getBody(), null);
            return reads[0];
        }
    }

    @Nested
    class CampfireRecipeSupportTest extends BootstrapTest {

        @Test
        void resolvesDeclaredCampfireOutputForEveryMachineExecutor() {
            CampfireCookingRecipe recipe = new CampfireCookingRecipe(
                    new ResourceLocation("test", "cooked_food"), "",
                    CookingBookCategory.FOOD, Ingredient.of(Items.BEEF),
                    new ItemStack(Items.COOKED_BEEF), 0.35F, 600);

            ItemStack output = CampfireRecipeSupport.resolveOutput(recipe, RegistryAccess.EMPTY);

            assertTrue(ItemStack.isSameItemSameTags(new ItemStack(Items.COOKED_BEEF), output));
        }
    }

    @Nested
    class GenericRecipeHandlerTest extends BootstrapTest {
        @Test
        void preservesCraftingRemainderSemantics() {
            ShapelessRecipe recipe = new ShapelessRecipe(
                    new ResourceLocation("test", "generic_handler_remainder"), "",
                    CraftingBookCategory.MISC, new ItemStack(Items.CLAY_BALL),
                    NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.WATER_BUCKET)));

            IngredientSpec spec = new GenericRecipeHandler().getIngredients(recipe).stream()
                    .filter(candidate -> !candidate.isEmpty()).findFirst().orElseThrow();

            assertEquals(DemandRole.CONTAINER_RETURNING, spec.role());
            assertEquals(65, RecipeConsumption.requiredCount(spec, 65));
        }
    }

    @Nested
    class InstantRecipePolicyTest extends BootstrapTest {

        @Test
        void noneKeepsTheExistingSingleOperationPath() {
            InstantRecipePolicy policy = InstantRecipePolicy.none();

            assertFalse(policy.enabled());
            assertEquals(1, policy.limit(1000));
        }

        @Test
        void directLedgerTransactionUsesTheWholeRemainingStepByDefault() {
            InstantRecipePolicy policy = InstantRecipePolicy.ledgerTransactionPolicy();

            assertTrue(policy.enabled());
            assertTrue(policy.ledgerTransaction());
            assertEquals(1000, policy.limit(1000));
        }

        @Test
        void simulatedAssemblyKeepsItsExplicitMemoryBound() {
            InstantRecipePolicy policy = InstantRecipePolicy.simulatedAssembly(64);

            assertTrue(policy.simulatedAssembly());
            assertEquals(64, policy.limit(1000));
            assertEquals(17, policy.limit(17));
        }

        @Test
        void fluidContainerUsesTheSharedHandlerExchangeRoute() {
            assertInstanceOf(HandlerVirtualExchangeBatchDelegate.class,
                    com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.createDelegate(ModType.FLUID_CONTAINER));
        }
    }

    @Nested
    class RuntimeDependentNbtRecipeHandlerTest extends BootstrapTest {

        @Test
        void malumRecognizesOnlyRecipesThatCopyNbtFromInput() {
            MalumRecipeHandler handler = new MalumRecipeHandler();

            assertTrue(handler.hasRuntimeDependentPrimaryNbt(new MalumLikeRecipe(true)));
            assertFalse(handler.hasRuntimeDependentPrimaryNbt(new MalumLikeRecipe(false)));
            assertEquals(0, handler.getPrimaryOutputNbtSourceInput(new MalumLikeRecipe(true)));
            assertNull(handler.getPrimaryOutputNbtSourceInput(new MalumLikeRecipe(false)));
        }

        @Test
        void malumHandlerIsPreferredForMachineRecipesThatImplementCraftingRecipe() {
            assertTrue(new MalumRecipeHandler().preferHandlerIngredients());
        }

        @Test
        void maidAltarRecognizesOnlyNonEmptyCopyInputs() {
            TlmAltarRecipeHandler handler = new TlmAltarRecipeHandler();

            assertTrue(handler.hasRuntimeDependentPrimaryNbt(
                    new TlmLikeRecipe(Ingredient.of(Items.IRON_SWORD))));
            assertFalse(handler.hasRuntimeDependentPrimaryNbt(
                    new TlmLikeRecipe(Ingredient.EMPTY)));
        }

        private static class BaseRecipe extends ShapelessRecipe {
            BaseRecipe(String path) {
                super(new ResourceLocation("test", path), "", CraftingBookCategory.MISC,
                        new ItemStack(Items.DIAMOND),
                        NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.IRON_INGOT)));
            }
        }

        private static final class MalumLikeRecipe extends BaseRecipe {
            @SuppressWarnings("unused")
            private final boolean useNbtFromInput;

            MalumLikeRecipe(boolean useNbtFromInput) {
                super("malum_like");
                this.useNbtFromInput = useNbtFromInput;
            }
        }

        private static final class TlmLikeRecipe extends BaseRecipe {
            @SuppressWarnings("unused")
            private final Ingredient copyInput;

            TlmLikeRecipe(Ingredient copyInput) {
                super("tlm_like");
                this.copyInput = copyInput;
            }
        }
    }

}
