package com.huanghuang.rsintegration.testutil;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import net.minecraft.SharedConstants;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.CapabilityManager;
import net.minecraftforge.common.capabilities.CapabilityToken;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import org.junit.jupiter.api.BeforeAll;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

/**
 * 需要真实 {@link net.minecraft.world.item.ItemStack}、{@link net.minecraft.world.item.Item}
 * 与 NBT，但不需要启动服务器的二层测试基类。
 *
 * <p>{@link Bootstrap#bootStrap()} 会在进程内初始化原版注册表（物品、方块等）；
 * 首次调用后幂等且开销很低，二层测试可安全继承。</p>
 *
 * <p><b>范围限制：</b>这里只装配原版内容，不加载 Forge、RS API 或任何模组模块；
 * 触达 {@code RSIntegrationMod}（其 RS API 依赖为 {@code compileOnly}）的测试
 * 会因 {@code NoClassDefFoundError} 失败，二层测试应保持不依赖这些内容。</p>
 */
public abstract class BootstrapTest {
    private static boolean forgeCapabilitiesInitialized;

    protected static MockedStatic<VirtualRecipeCatalogs> publishVirtualRecipes(ServerLevel level,
            List<? extends Recipe<?>> recipes, Item output) {
        var fixture = new VirtualRecipeCatalogs();
        fixture.register("test", 0, capture -> budget -> {
            var entries = new ArrayList<RecipeCatalogEntry>();
            for (var recipe : recipes) {
                entries.add(new RecipeCatalogEntry(recipe, ModType.GENERIC, ResourceLocation.tryParse("test:fixture")));
            }
            capture.entries().put(output, entries);
            return true;
        });
        var staged = fixture.collect(level, new HashMap<>(), new HashSet<>(), new HashMap<>(), () -> true);
        while (!staged.advance(() -> false)) { }
        assertTrue(staged.publish(level.getRecipeManager(), CraftPlanningRevision.current()));
        var registry = mockStatic(VirtualRecipeCatalogs.class);
        registry.when(VirtualRecipeCatalogs::server).thenReturn(fixture);
        return registry;
    }

    @BeforeAll
    protected static void bootstrapMinecraft() {
        // 必须在 Bootstrap 触碰注册表前写入版本元数据。
        SharedConstants.tryDetectVersion();
        try {
            Bootstrap.bootStrap();
        } catch (ExceptionInInitializerError failure) {
            if (!isForgeNetworkBootstrapFailure(failure)) throw failure;
            // Forge 47.4 在没有 FML 启动器的纯测试进程里会在 NetworkHooks
            // 初始化阶段反射 NetworkEvent 无参构造器失败；此时原版注册表已
            // 完成引导，当前测试不使用 Forge 网络通道。
        }
        initializeForgeCapabilities();
        VirtualRecipeCatalogs.registerCatalogProjector(RecipeIndex::projectCatalogRecipe);
        com.huanghuang.rsintegration.recipe.ModRecipeHandlers.registerIfAbsent(
                new com.huanghuang.rsintegration.mods.vanilla.VanillaMachineRecipeHandler());
        com.huanghuang.rsintegration.recipe.ModRecipeHandlers.registerIfAbsent(
                new com.huanghuang.rsintegration.mods.vanilla.SmithingRecipeHandler());
        com.huanghuang.rsintegration.mods.vanilla.SmithingRecipeHandler.registerTrimTargets();
        com.huanghuang.rsintegration.recipe.ModRecipeHandlers.registerIfAbsent(
                new com.huanghuang.rsintegration.mods.vanilla.brewing.VanillaBrewingRecipeHandler());
        com.huanghuang.rsintegration.recipe.ModRecipeHandlers.registerIfAbsent(
                new com.huanghuang.rsintegration.crafting.fluid.FluidContainerRecipeHandler());
        com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.registerCompatibilityCheck(
                (recipe, type, blockKey) -> {
                    var handler = com.huanghuang.rsintegration.recipe.ModRecipeHandlers.claimFor(recipe).winner();
                    if (handler == null || handler.modType(recipe) == com.huanghuang.rsintegration.registry.ModType.GENERIC) {
                        handler = com.huanghuang.rsintegration.recipe.ModRecipeHandlers.handlerFor(type);
                    }
                    return handler == null || handler.isCompatibleBinding(recipe, blockKey);
                });
        com.huanghuang.rsintegration.network.binding.MachineBindingService.registerStorageDelegate();
        com.huanghuang.rsintegration.network.binding.RSAltarBindingResolver.registerFallback();
        com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints.registerRuntimeHooks();
    }

    private static boolean isForgeNetworkBootstrapFailure(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof NoSuchMethodException
                    && current.getMessage() != null
                    && current.getMessage().contains("NetworkEvent.<init>")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 单测没有 Forge 转换器，用模拟令牌注册一次 {@link ForgeCapabilities}。
     *
     * <p>该类的静态初始化失败后会被 JVM 永久缓存，因此测试必须在加载
     * {@code RSIntegrationMod} 或其他会间接接触能力令牌的生产类之前初始化它。</p>
     */
    protected static synchronized void initializeForgeCapabilities() {
        if (forgeCapabilitiesInitialized) return;
        try (MockedStatic<CapabilityManager> manager = mockStatic(CapabilityManager.class)) {
            manager.when(() -> CapabilityManager.get(any(CapabilityToken.class)))
                    .thenAnswer(call -> mock(Capability.class));
            Class.forName(ForgeCapabilities.class.getName());
            forgeCapabilitiesInitialized = true;
        } catch (ClassNotFoundException exception) {
            throw new IllegalStateException("无法初始化测试用 ForgeCapabilities", exception);
        }
    }
}
