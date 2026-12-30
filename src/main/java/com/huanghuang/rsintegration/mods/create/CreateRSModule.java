package com.huanghuang.rsintegration.mods.create;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.mods.create.assembly.CreateAssemblyRegistration;
import com.huanghuang.rsintegration.mods.create.basin.CreateBasinRegistration;
import com.huanghuang.rsintegration.mods.create.client.CreateClientBootstrap;
import com.huanghuang.rsintegration.mods.create.common.CreateMachineHints;
import com.huanghuang.rsintegration.mods.create.common.CreateMultiMachineLifecycle;
import com.huanghuang.rsintegration.mods.create.deploy.CreateDeployRegistration;
import com.huanghuang.rsintegration.mods.create.fluid.CreateFluidRegistration;
import com.huanghuang.rsintegration.mods.create.kinetic.CreateKineticRegistration;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.fml.DistExecutor;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Top-level optional Create 6.0.8 integration module.
 *
 * <p>Intentionally has zero direct {@code com.simibubi.create.*} imports so referencing
 * {@link #INSTANCE} during {@code RSIntegrationMod} startup remains 100% classload-safe
 * when Create is not installed.</p>
 */
public final class CreateRSModule implements IModIntegration {
    public static final CreateRSModule INSTANCE = new CreateRSModule();

    private static final AtomicBoolean STOP_LISTENER_REGISTERED = new AtomicBoolean(false);

    private CreateRSModule() {}

    @Override
    public ForgeConfigSpec.BooleanValue configFlag() {
        return RSIntegrationConfig.ENABLE_CREATE;
    }

    @Override
    public String modId() {
        return ModIds.CREATE;
    }

    @Override
    public void registerModType() {
        CreateKineticRegistration.registerModTypes();
        CreateBasinRegistration.registerModTypes();
        CreateFluidRegistration.registerModTypes();
        CreateDeployRegistration.registerModTypes();
        CreateAssemblyRegistration.registerModTypes();
        CreateAssemblyRegistration.registerExclusions();
    }

    @Override
    public void registerBindingTargets() {
        CreateKineticRegistration.registerBindings();
        CreateBasinRegistration.registerBindings();
        CreateFluidRegistration.registerBindings();
        CreateDeployRegistration.registerBindings();
        CreateAssemblyRegistration.registerBindings();
    }

    @Override
    public void registerRecipeHandler() {
        CreateKineticRegistration.registerHandlers();
        CreateBasinRegistration.registerHandlers();
        CreateFluidRegistration.registerHandlers();
        CreateDeployRegistration.registerHandlers();
        CreateAssemblyRegistration.registerHandlers();
    }

    @Override
    public void initCommon() {
        CreateBasinRegistration.registerVirtualRecipes();
        CreateFluidRegistration.registerVirtualRecipes();

        CreateKineticRegistration.registerStateRules();
        CreateBasinRegistration.registerStateRules();
        CreateFluidRegistration.registerStateRules();
        CreateDeployRegistration.registerStateRules();
        CreateAssemblyRegistration.registerStateRules();

        CreateKineticRegistration.registerPrerequisiteChecks();
        CreateBasinRegistration.registerPrerequisiteChecks();
        CreateFluidRegistration.registerPrerequisiteChecks();
        CreateDeployRegistration.registerPrerequisiteChecks();
        CreateAssemblyRegistration.registerPrerequisiteChecks();

        CreateMachineHints.register();
        CreateKineticRegistration.registerHints();
        CreateBasinRegistration.registerHints();
        CreateFluidRegistration.registerHints();
        CreateDeployRegistration.registerHints();
        CreateAssemblyRegistration.registerHints();

        if (STOP_LISTENER_REGISTERED.compareAndSet(false, true)) {
            MinecraftForge.EVENT_BUS.addListener((ServerStoppingEvent event) ->
                    CreateMultiMachineLifecycle.clearAllOnServerStop());
        }
    }

    @Override
    public Supplier<DistExecutor.SafeRunnable> clientInitSupplier() {
        return () -> () -> CreateClientBootstrap.init();
    }
}
