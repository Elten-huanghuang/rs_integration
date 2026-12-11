package com.huanghuang.rsintegration.api;

import com.huanghuang.rsintegration.api.machine.MachineIntegration;
import com.huanghuang.rsintegration.api.recipe.RecipeIntegration;
import org.jetbrains.annotations.ApiStatus;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

@ApiStatus.Internal
public final class RSIIntegrationServices {
    private static final DefaultRSIIntegrationApi API = new DefaultRSIIntegrationApi();

    private RSIIntegrationServices() {}

    public static synchronized void initialize() {
        API.beginRegistration();
        ApiServiceRegistry.install(RSIIntegrationApi.class, API);
    }

    public static void beginRegistration() {
        API.beginRegistration();
    }

    public static void freezeRegistration() {
        API.freezeRegistration();
    }

    public static void stop() {
        API.stop();
    }

    public static void resumeAfterStop() {
        API.resumeAfterStop();
    }

    public static List<RecipeRegistration> recipeRegistrations() {
        return API.registeredRecipes().stream()
                .map(entry -> new RecipeRegistration(entry.integration(), entry.options()))
                .toList();
    }

    public static List<MachineRegistration> machineRegistrations() {
        return API.registeredMachines().stream()
                .map(entry -> new MachineRegistration(entry.integration(), entry.options()))
                .toList();
    }

    public record RecipeRegistration(
            RecipeIntegration<?> integration,
            RegistrationOptions options
    ) {
        public RecipeRegistration {
            Objects.requireNonNull(integration, "integration");
            Objects.requireNonNull(options, "options");
        }
    }

    public record MachineRegistration(
            MachineIntegration integration,
            RegistrationOptions options
    ) {
        public MachineRegistration {
            Objects.requireNonNull(integration, "integration");
            Objects.requireNonNull(options, "options");
        }
    }

    static Optional<RSIIntegrationApi> current() {
        return ApiServiceRegistry.get(RSIIntegrationApi.class);
    }
}
