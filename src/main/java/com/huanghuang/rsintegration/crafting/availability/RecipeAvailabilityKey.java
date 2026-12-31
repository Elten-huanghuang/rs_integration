package com.huanghuang.rsintegration.crafting.availability;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.Objects;

/** 有机器位置时检查材料，无位置时只按配方 ID 点查原生样板。 */
public record RecipeAvailabilityKey(ResourceLocation recipeId, @Nullable ResourceLocation dimension,
                                    @Nullable BlockPos machinePos, CompoundTag base, CompoundTag output) {
    public RecipeAvailabilityKey {
        Objects.requireNonNull(recipeId);
        if ((dimension == null) != (machinePos == null)) throw new IllegalArgumentException("机器位置不完整");
        if (machinePos != null) machinePos = machinePos.immutable();
        else if (!base.isEmpty() || !output.isEmpty()) throw new IllegalArgumentException("样板点查不接受客户端产物");
        base = Objects.requireNonNull(base).copy();
        output = Objects.requireNonNull(output).copy();
    }

    public static RecipeAvailabilityKey pattern(ResourceLocation recipeId) {
        return new RecipeAvailabilityKey(recipeId, null, null, new CompoundTag(), new CompoundTag());
    }

    public boolean patternOnly() { return dimension == null; }

    public static RecipeAvailabilityKey of(ResourceLocation recipeId, ResourceLocation dimension,
                                            BlockPos pos, @Nullable ItemStack base,
                                            @Nullable ItemStack output) {
        return new RecipeAvailabilityKey(recipeId, dimension, pos, save(base), save(output));
    }

    private static CompoundTag save(@Nullable ItemStack stack) {
        return stack == null || stack.isEmpty() ? new CompoundTag() : stack.save(new CompoundTag());
    }

    @Override public CompoundTag base() { return base.copy(); }
    @Override public CompoundTag output() { return output.copy(); }
    public ItemStack baseStack() { return ItemStack.of(base.copy()); }
    public ItemStack outputStack() { return ItemStack.of(output.copy()); }

    public void encode(FriendlyByteBuf buf) {
        buf.writeResourceLocation(recipeId);
        buf.writeBoolean(patternOnly());
        if (patternOnly()) return;
        buf.writeResourceLocation(dimension);
        buf.writeBlockPos(machinePos);
        buf.writeNbt(base);
        buf.writeNbt(output);
    }

    public static RecipeAvailabilityKey decode(FriendlyByteBuf buf) {
        var recipeId = buf.readResourceLocation();
        if (buf.readBoolean()) return pattern(recipeId);
        return new RecipeAvailabilityKey(recipeId, buf.readResourceLocation(),
                buf.readBlockPos(), Objects.requireNonNull(buf.readNbt()),
                Objects.requireNonNull(buf.readNbt()));
    }
}
