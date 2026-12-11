package com.huanghuang.rsintegration.api;

import com.huanghuang.rsintegration.api.machine.MachineDescriptor;
import com.huanghuang.rsintegration.api.recipe.RecipeView;
import org.jetbrains.annotations.ApiStatus;

@ApiStatus.AvailableSince("1.0.0")
public final class IntegrationFingerprints {
    private IntegrationFingerprints() {}

    public static String recipeDefinition(RecipeView recipe) {
        if (recipe == null) throw new IllegalArgumentException("recipe is required");
        return recipe.definitionFingerprint();
    }

    public static String resourceIdentity(IntegrationResourceKey resource) {
        if (resource == null) throw new IllegalArgumentException("resource is required");
        StringBuilder canonical = new StringBuilder("resource|");
        FingerprintCodec.appendResourceKey(canonical, resource);
        return FingerprintCodec.digest(canonical.toString());
    }

    public static String machineDescriptor(MachineDescriptor descriptor) {
        if (descriptor == null) {
            throw new IllegalArgumentException("descriptor is required");
        }
        return descriptor.descriptorFingerprint();
    }
}
