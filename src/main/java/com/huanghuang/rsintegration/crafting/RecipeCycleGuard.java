package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.HashSet;
import java.util.Set;

/** Tracks recipe/output pairs that are currently being expanded by the resolver. */
final class RecipeCycleGuard {
    private final Set<RecipeBranch> branches = new HashSet<>();
    private final Set<StackKey> outputs = new HashSet<>();

    boolean containsBranch(ResourceLocation recipeId, ItemStack output) {
        return branches.contains(RecipeBranch.of(recipeId, output));
    }

    boolean containsOutput(ItemStack output) {
        return outputs.contains(StackKey.of(output, output.hasTag()));
    }

    boolean containsAnyOutput(Set<StackKey> candidates) {
        if (candidates == null || candidates.isEmpty()) return false;
        for (StackKey candidate : candidates) {
            if (outputs.contains(candidate)) return true;
        }
        return false;
    }

    void enter(ResourceLocation recipeId, ItemStack output) {
        branches.add(RecipeBranch.of(recipeId, output));
        outputs.add(StackKey.of(output, output.hasTag()));
    }

    void leave(ResourceLocation recipeId, ItemStack output) {
        branches.remove(RecipeBranch.of(recipeId, output));
        outputs.remove(StackKey.of(output, output.hasTag()));
    }

    private record RecipeBranch(ResourceLocation recipeId,
                                StackKey output) {
        private static RecipeBranch of(ResourceLocation recipeId, ItemStack output) {
            return new RecipeBranch(recipeId,
                    StackKey.of(output, output.hasTag()));
        }
    }
}
