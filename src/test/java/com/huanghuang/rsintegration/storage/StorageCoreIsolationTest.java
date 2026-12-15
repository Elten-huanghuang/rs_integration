package com.huanghuang.rsintegration.storage;

import com.huanghuang.rsintegration.RSIntegrationMod;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;

class StorageCoreIsolationTest {
    @Test
    void coreStorageClassesDoNotLinkOptionalBackendTypes() throws IOException {
        List<Class<?>> coreTypes = List.of(
                StorageBackend.class,
                StorageBackendDiscovery.class,
                StorageBackendDescriptors.class,
                StorageBackendLoader.class,
                StorageBackendRegistry.class,
                StorageBackendRuntime.class,
                StorageCapability.class,
                StorageDiagnosticCode.class,
                StorageDiscoveryStatus.class,
                StorageDiscoveryResult.class,
                StorageIdentityBytes.class,
                StorageInsertObserver.class,
                StorageItemKey.class,
                StorageNetworkDescriptor.class,
                StorageOperationResult.class,
                StorageOperationMode.class,
                StorageOperationStatus.class,
                StoragePermission.class,
                StoragePermissionResult.class,
                StoragePermissionStatus.class,
                StorageReference.class,
                StorageResolutionResult.class,
                StorageResolutionStatus.class,
                StorageSession.class,
                StorageSnapshot.class,
                StorageSnapshot.MatchResult.class,
                StorageSnapshot.MatchStatus.class,
                StorageSnapshotResult.class,
                StorageSnapshotStatus.class,
                StorageThreadGuard.class,
                StoredItem.class);

        for (Class<?> type : coreTypes) {
            String constants = new String(classBytes(type), StandardCharsets.ISO_8859_1);
            assertFalse(constants.contains("com/refinedmods/refinedstorage"),
                    type.getSimpleName() + " links Refined Storage");
            assertFalse(constants.contains("com/wintercogs/beyonddimensions"),
                    type.getSimpleName() + " links BeyondDimensions");
        }
    }

    @Nested
    class WithoutRefinedStorageStartupIsolation {
        @Test
        void modEntryClassDoesNotLinkRefinedStorage() throws IOException {
            String constants = new String(classBytes(RSIntegrationMod.class), StandardCharsets.ISO_8859_1);
            assertFalse(constants.contains("com/refinedmods/refinedstorage"),
                    "RSIntegrationMod must not directly reference Refined Storage classes");
        }

        @Test
        void startupHooksInitializeWithoutRefinedStorageOnClasspath() {
            ClassLoader withoutRs = new BlockingPackageClassLoader(
                    StorageCoreIsolationTest.class.getClassLoader(), "com.refinedmods.refinedstorage.");
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            MethodType voidNoArgs = MethodType.methodType(void.class);
            assertDoesNotThrow(() -> {
                Class.forName("com.huanghuang.rsintegration.storage.transfer.PlayerUtils", true, withoutRs);
                Class<?> fluidRecovery = Class.forName(
                        "com.huanghuang.rsintegration.crafting.CraftFluidRecovery", true, withoutRs);
                lookup.findStatic(fluidRecovery, "registerDeliveryHook", voidNoArgs).invokeExact();

                Class<?> endpoints = Class.forName(
                        "com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints", true, withoutRs);
                lookup.findStatic(endpoints, "registerRuntimeHooks", voidNoArgs).invokeExact();

                Class.forName("com.huanghuang.rsintegration.network.RSIntegrationNetwork", true, withoutRs);

                Class<?> voucher = Class.forName(
                        "com.huanghuang.rsintegration.crafting.recovery.delivery.FluidVoucherRecovery", true, withoutRs);
                lookup.findStatic(voucher, "install", voidNoArgs).invokeExact();

                Class.forName(
                        "com.huanghuang.rsintegration.feature.resonance.backpack.ResonanceBackpackContainer", true, withoutRs);

                Class<?> resonanceSource = Class.forName(
                        "com.huanghuang.rsintegration.feature.resonance.bridge.ResonanceCraftingSource", true, withoutRs);
                lookup.findStatic(resonanceSource, "registerHook", voidNoArgs).invokeExact();

                Class.forName(
                        "com.huanghuang.rsintegration.feature.resonance.client.ResonantMagicClientEvents", true, withoutRs);
            });
        }

        @Test
        void recipeBrowserBridgeInitializesWithoutJeiOnClasspath() {
            ClassLoader withoutJei = new BlockingPackageClassLoader(
                    StorageCoreIsolationTest.class.getClassLoader(), "mezz.jei.");
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            assertDoesNotThrow(() -> {
                Class<?> bridge = Class.forName(
                        "com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge", true, withoutJei);
                bridge.getMethods();
                Class.forName("com.huanghuang.rsintegration.feature.sidepanel.client.SidePanelJeiBridge",
                        true, withoutJei).getMethods();
                Class<?> emiProvider = Class.forName(
                        "com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge$EmiProvider", true, withoutJei);
                lookup.findStatic(bridge, "registerEmiProvider",
                        MethodType.methodType(void.class, emiProvider)).invokeWithArguments(new Object[]{null});
                Class.forName("com.huanghuang.rsintegration.client.storage.StorageSearchClient",
                        true, withoutJei);
                // 模拟 Forge 注册事件类时枚举方法签名。
                Class.forName("com.huanghuang.rsintegration.mods.tetra.client.TetraWorkbenchMaterialState",
                        true, withoutJei).getMethods();
                Class.forName("com.huanghuang.rsintegration.feature.ftbquests.client.QuestRecipeRefreshState",
                        true, withoutJei).getMethods();
            });
        }
    }

    /** 屏蔽指定可选模组包并自加载本模组类，模拟缺省可选依赖的启动环境。 */
    private static final class BlockingPackageClassLoader extends ClassLoader {
        private final String blockedPrefix;

        private BlockingPackageClassLoader(ClassLoader parent, String blockedPrefix) {
            super(parent);
            this.blockedPrefix = blockedPrefix;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                if (name.startsWith(blockedPrefix)) {
                    throw new ClassNotFoundException("Blocked in isolation test: " + name);
                }
                Class<?> loaded = findLoadedClass(name);
                if (loaded != null) return loaded;
                if (name.startsWith("com.huanghuang.rsintegration.")) {
                    byte[] bytes = readBytes(name);
                    if (bytes != null) {
                        Class<?> defined = defineClass(name, bytes, 0, bytes.length);
                        if (resolve) resolveClass(defined);
                        return defined;
                    }
                }
                return super.loadClass(name, resolve);
            }
        }

        private byte[] readBytes(String name) {
            String path = name.replace('.', '/') + ".class";
            try (InputStream input = getParent().getResourceAsStream(path)) {
                return input == null ? null : input.readAllBytes();
            } catch (IOException e) {
                return null;
            }
        }
    }

    private static byte[] classBytes(Class<?> type) throws IOException {
        String name = "/" + type.getName().replace('.', '/') + ".class";
        try (InputStream input = type.getResourceAsStream(name)) {
            if (input == null) throw new IOException("missing class resource: " + name);
            return input.readAllBytes();
        }
    }
}
