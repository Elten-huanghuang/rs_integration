package com.huanghuang.rsintegration.crafting.graph;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;

import com.huanghuang.rsintegration.crafting.model.OutputKind;

import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.recipe.OutputSemantics;
import javax.annotation.Nullable;
import java.util.Objects;

public record OutputDeclaration(
        OutputPortId id,
        MaterialKey material,
        long quantity,
        OutputKind kind,
        long minimumQuantity,
        long maximumQuantity,
        OutputProbability probability,
        boolean dynamicIdentity,
        @Nullable InputPortId sourceInput,
        IntegrationResourceKey resource,
        boolean targetProducing
) implements OutputSemantics {
    public OutputDeclaration(
            OutputPortId id, MaterialKey material, long quantity, OutputKind kind,
            long minimumQuantity, long maximumQuantity, OutputProbability probability,
            boolean dynamicIdentity, @Nullable InputPortId sourceInput,
            IntegrationResourceKey resource) {
        this(id, material, quantity, kind, minimumQuantity, maximumQuantity,
                probability, dynamicIdentity, sourceInput, resource, false);
    }

    public OutputDeclaration withTargetProducing(boolean enabled) {
        return new OutputDeclaration(id, material, quantity, kind, minimumQuantity,
                maximumQuantity, probability, dynamicIdentity, sourceInput, resource, enabled);
    }

    @Override
    public long guaranteedMinimum() {
        return probability.isGuaranteed() ? minimumQuantity : 0L;
    }

    @Override
    public long maximumAmount() {
        return maximumQuantity;
    }

    @Override
    public boolean isPrimary() {
        return kind == OutputKind.PRIMARY;
    }

    public static OutputDeclaration item(
            OutputPortId id,
            MaterialKey material,
            long quantity,
            OutputKind kind
    ) {
        return item(id, material, quantity, kind, quantity, quantity,
                OutputProbability.guaranteed(), false, null);
    }

    public static OutputDeclaration item(
            OutputPortId id,
            MaterialKey material,
            long quantity,
            OutputKind kind,
            long minimumQuantity,
            long maximumQuantity,
            OutputProbability probability,
            boolean dynamicIdentity,
            @Nullable InputPortId sourceInput
    ) {
        return new OutputDeclaration(id, material, quantity, kind, minimumQuantity,
                maximumQuantity, probability, dynamicIdentity,
                sourceInput, itemResource(material));
    }

    public OutputDeclaration {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(material, "material");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(probability, "probability");
        Objects.requireNonNull(resource, "resource");
        if (quantity < 0L) throw new IllegalArgumentException("output quantity must be non-negative");
        if (minimumQuantity < 0L || maximumQuantity < minimumQuantity || maximumQuantity == 0L) {
            throw new IllegalArgumentException("invalid output quantity range");
        }
        if (quantity < minimumQuantity || quantity > maximumQuantity) {
            throw new IllegalArgumentException("guaranteed output quantity must be in its range");
        }
        if ((kind == OutputKind.CONTAINER
                || kind == OutputKind.TRANSFORMED
                || kind == OutputKind.CATALYST_RETURN
                || kind == OutputKind.DURABILITY_RETURN)
                && sourceInput == null) {
            throw new IllegalArgumentException(kind + " requires a source input");
        }
    }

    private static IntegrationResourceKey itemResource(
            MaterialKey material
    ) {
        return IntegrationResourceKey.item(
                material.toStack(1));
    }
}
