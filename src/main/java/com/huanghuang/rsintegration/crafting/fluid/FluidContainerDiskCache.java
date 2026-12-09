package com.huanghuang.rsintegration.crafting.fluid;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.CanonicalNbt;
import com.huanghuang.rsintegration.recipe.catalog.CatalogCacheFile;
import io.netty.buffer.Unpooled;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import javax.annotation.Nullable;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Callable;

/** 只保存转换定义的 NBT 与注册名；加载时由当前注册表重建配方。 */
final class FluidContainerDiskCache {
    private static final int FORMAT = 1;
    private static final int MAX_RECIPES = 262_144;
    private static final int MAX_INPUTS = 262_144;
    private static final int MAX_INPUT_CHARS = 4 * 1024 * 1024;
    private static final CatalogCacheFile IO = new CatalogCacheFile("FluidContainerCatalog");

    private final Set<CompoundTag> items = new LinkedHashSet<>();
    private final Set<CompoundTag> fluids = new LinkedHashSet<>();
    private final MessageDigest inputDigest = CatalogCacheFile.digest();
    private final long generation = CatalogCacheFile.generation();
    private final Path file;
    private final CompletableFuture<Lookup> lookup;
    private int inputChars;
    private boolean disabled;

    FluidContainerDiskCache(Path file, Callable<byte[]> environment) {
        this.file = file;
        long revision = generation;
        lookup = IO.submit(() -> revision == CatalogCacheFile.generation()
                ? new Lookup(environment.call(), CatalogCacheFile.read(file, FORMAT)) : null);
    }

    @Nullable static FluidContainerDiskCache open(MinecraftServer server) {
        var environment = CatalogCacheFile.environment(server);
        return environment == null ? null : new FluidContainerDiskCache(file(), environment::fingerprint);
    }

    void add(ItemStack stack) {
        if (!disabled && !stack.isEmpty()) {
            var tag = stack.save(new CompoundTag());
            tag.putByte("Count", (byte) 1);
            add(items, "item:", tag);
        }
    }

    void add(FluidStack fluid) {
        if (!disabled && !fluid.isEmpty()) {
            var tag = fluid.writeToNBT(new CompoundTag());
            tag.putInt("Amount", 1);
            add(fluids, "fluid:", tag);
        }
    }

    private void add(Set<CompoundTag> known, String prefix, CompoundTag tag) {
        if (!known.add(tag)) return;
        String value = CanonicalNbt.exactSnbt(tag);
        inputChars += value.length();
        if (items.size() + fluids.size() > MAX_INPUTS || inputChars > MAX_INPUT_CHARS) {
            disabled = true;
            items.clear();
            fluids.clear();
            return;
        }
        // 同一空桶和流体有多种候选时，原有探测流程按首次出现的样本选择。
        CatalogCacheFile.hash(inputDigest, prefix + value);
    }

    CompletableFuture<?> loading() {
        return lookup;
    }

    @Nullable Match match() {
        items.clear();
        fluids.clear();
        Lookup loaded = lookup.getNow(null);
        if (disabled || loaded == null || generation != CatalogCacheFile.generation()) return null;
        MessageDigest digest = CatalogCacheFile.digest();
        digest.update(loaded.environment());
        digest.update(inputDigest.digest());
        byte[] key = digest.digest();
        var snapshot = loaded.snapshot();
        return new Match(file, key, generation, snapshot != null && Arrays.equals(key, snapshot.key())
                ? snapshot.payload() : null);
    }

    static CompletableFuture<Boolean> write(Match match, Encoder encoder) {
        byte[] key = match.key();
        long generation = match.generation();
        Path file = match.file();
        return IO.submit(() -> {
            if (generation != CatalogCacheFile.generation()) return false;
            byte[] payload = Arrays.copyOf(encoder.buffer.array(), encoder.buffer.writerIndex());
            CatalogCacheFile.write(file, FORMAT, key, payload, generation);
            return true;
        });
    }

    static final class Encoder {
        private final FriendlyByteBuf buffer = new FriendlyByteBuf(
                Unpooled.unreleasableBuffer(Unpooled.buffer(4096, CatalogCacheFile.MAX_BYTES)));

        Encoder(int count) {
            if (count > MAX_RECIPES) throw new IllegalArgumentException("流体目录条目过多");
            buffer.writeVarInt(count);
        }

        void add(FluidContainerRecipe recipe) {
            buffer.writeResourceLocation(recipe.getId());
            buffer.writeBoolean(recipe.filling());
            buffer.writeNbt(recipe.emptyContainer().save(new CompoundTag()));
            buffer.writeNbt(recipe.filledContainer().save(new CompoundTag()));
            buffer.writeNbt(recipe.fluid().writeToNBT(new CompoundTag()));
        }
    }

    private record Lookup(byte[] environment, @Nullable CatalogCacheFile.Snapshot snapshot) {}
    record Match(Path file, byte[] key, long generation, @Nullable byte[] payload) {}

    /** 每次恢复一条，避免在一个服务端 tick 重建整份目录。 */
    static final class Decoder {
        private final FriendlyByteBuf buffer;
        private final int count;
        private final List<FluidContainerRecipe> recipes = new ArrayList<>();
        private final Set<ResourceLocation> ids = new LinkedHashSet<>();

        Decoder(byte[] payload) {
            buffer = new FriendlyByteBuf(Unpooled.unreleasableBuffer(Unpooled.wrappedBuffer(payload)));
            count = buffer.readVarInt();
            if (count < 0 || count > MAX_RECIPES) throw new IllegalArgumentException("流体目录条目数无效");
        }

        boolean advance() {
            if (recipes.size() == count) {
                if (buffer.isReadable()) throw new IllegalArgumentException("流体目录存在额外数据");
                return true;
            }
            ResourceLocation id = buffer.readResourceLocation();
            boolean filling = buffer.readBoolean();
            ItemStack empty = ItemStack.of(buffer.readNbt());
            ItemStack filled = ItemStack.of(buffer.readNbt());
            FluidStack fluid = FluidStack.loadFluidStackFromNBT(buffer.readNbt());
            String prefix = filling ? "fluid_container/fill/" : "fluid_container/drain/";
            if (!"rs_integration".equals(id.getNamespace()) || !id.getPath().startsWith(prefix)
                    || !ids.add(id) || empty.isEmpty() || filled.isEmpty() || fluid.isEmpty()) {
                throw new IllegalArgumentException("流体目录存在无效的转换：" + id);
            }
            recipes.add(new FluidContainerRecipe(id, filling, empty, filled, fluid, FluidTokenItem.token(fluid)));
            return false;
        }

        List<FluidContainerRecipe> recipes() {
            return Collections.unmodifiableList(recipes);
        }
    }

    private static Path file() {
        return CatalogCacheFile.directory().resolve("fluid-container-catalog.bin");
    }
}
