package com.huanghuang.rsintegration.recipe.catalog;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.model.CanonicalNbt;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RawTagIdentity;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.recipe.CraftingRecipeSupport;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.mojang.logging.LogUtils;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.BlastingRecipe;
import net.minecraft.world.item.crafting.CampfireCookingRecipe;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.item.crafting.SmokingRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.crafting.PartialNBTIngredient;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Callable;

/** 缓存可验证的原生配方索引与纯图；运行时目录仍由各自来源采集。 */
public final class NativeRecipeCatalogCache {
    private static final Logger LOGGER = LogUtils.getLogger();
    // 仅可重建的本地目录缓存：保留原生样板点查所需的无/空标签证明。
    private static final int FORMAT = 3;
    private static final RawTagIdentity[] RAW_TAG_IDENTITIES = RawTagIdentity.values();
    private static final int SHA_BYTES = 32;
    private static final int MAX_ROWS = 65_536;
    private static final int MAX_ROW_BYTES = 256 * 1024;
    private static final int MAX_LIST = 4096;
    private static final Set<Class<?>> STATIC_RECIPES = Set.of(ShapedRecipe.class, ShapelessRecipe.class,
            SmeltingRecipe.class, BlastingRecipe.class, SmokingRecipe.class, CampfireCookingRecipe.class,
            StonecutterRecipe.class);
    private static final CatalogCacheFile IO = new CatalogCacheFile("RecipeCatalog");

    private final Path file;
    private final long generation = CatalogCacheFile.generation();
    private final CompletableFuture<Loaded> lookup;
    private FriendlyByteBuf output = buffer(4096, CatalogCacheFile.MAX_BYTES);
    private int rows;
    private int hits;
    private boolean full;
    private boolean changed;

    NativeRecipeCatalogCache(Path file, Callable<byte[]> environment) {
        this.file = file;
        long revision = generation;
        lookup = IO.submit(() -> revision == CatalogCacheFile.generation() ? read(file, environment.call()) : null);
        output.writeInt(0);
    }

    @Nullable
    public static NativeRecipeCatalogCache open(MinecraftServer server) {
        var environment = CatalogCacheFile.environment(server);
        return environment == null ? null : new NativeRecipeCatalogCache(
                CatalogCacheFile.directory().resolve("recipe-catalog.bin"), environment::fingerprint);
    }

    public record Key(ResourceLocation id, byte[] fingerprint) {}
    public record Row(List<Map.Entry<Item, RecipeCatalogEntry>> entries, List<RecipeNode> nodes) {}
    private record Slice(int offset, int length) {}
    private record Loaded(byte[] environment, byte[] payload, Map<ResourceLocation, Slice> index) {}

    @Nullable
    public Key key(Recipe<?> recipe, RegistryAccess registries) {
        if (!STATIC_RECIPES.contains(recipe.getClass()) || lookup.isDone() && lookup.getNow(null) == null) return null;
        try {
            if (!ModRecipeHandlers.usesStaticVanillaHandler(recipe)) return null;
            return fingerprint(recipe, registries);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    @Nullable
    static Key fingerprint(Recipe<?> recipe, RegistryAccess registries) {
        MessageDigest digest = CatalogCacheFile.digest();
        hash(digest, recipe.getClass().getName());
        hash(digest, recipe.getGroup());
        if (recipe instanceof ShapedRecipe shaped) {
            hash(digest, Integer.toString(shaped.getWidth()));
            hash(digest, Integer.toString(shaped.getHeight()));
        }
        if (recipe instanceof AbstractCookingRecipe cooking) {
            hash(digest, Integer.toString(cooking.getCookingTime()));
            hash(digest, Float.toString(cooking.getExperience()));
        }
        if (!hashStack(digest, recipe.getResultItem(registries))) return null;
        if (recipe instanceof CraftingRecipe crafting) {
            var specs = CraftingRecipeSupport.extractRawCraftingIngredientSpecs(crafting);
            hash(digest, Integer.toString(specs.size()));
            for (var spec : specs) {
                hash(digest, spec.role().name());
                hash(digest, Integer.toString(spec.count()));
                // 催化剂路线持有自定义实物谓词；保留在线提取。
                if (spec.role() == DemandRole.CATALYST || !hashIngredient(digest, spec.ingredient())) return null;
            }
        } else {
            var ingredients = recipe.getIngredients();
            hash(digest, Integer.toString(ingredients.size()));
            for (var ingredient : ingredients) if (!hashIngredient(digest, ingredient)) return null;
        }
        return new Key(recipe.getId(), digest.digest());
    }

    private static boolean hashIngredient(MessageDigest digest, Ingredient ingredient) {
        Class<?> type = ingredient.getClass();
        hash(digest, type.getName());
        if (type == CompoundIngredient.class) {
            var children = ((CompoundIngredient) ingredient).getChildren();
            hash(digest, Integer.toString(children.size()));
            for (var child : children) if (!hashIngredient(digest, child)) return false;
            return true;
        }
        if (type != Ingredient.class && type != StrictNBTIngredient.class && type != PartialNBTIngredient.class) {
            return false;
        }
        ItemStack[] candidates = ingredient.getItems();
        if (candidates.length > MAX_LIST) return false;
        hash(digest, Integer.toString(candidates.length));
        for (ItemStack stack : candidates) if (!hashStack(digest, stack)) return false;
        return true;
    }

    private static boolean hashStack(MessageDigest digest, ItemStack stack) {
        hash(digest, BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        hash(digest, Integer.toString(stack.getCount()));
        String nbt = CanonicalNbt.exactSnbt(stack.getTag());
        if (nbt != null && nbt.length() > 32_767) return false;
        hash(digest, nbt == null ? stack.getTag() == null ? "" : "{}" : nbt);
        return true;
    }

    private static void hash(MessageDigest digest, String value) {
        CatalogCacheFile.hash(digest, value);
    }

    @Nullable
    public Row restore(Key key, Recipe<?> recipe) {
        Loaded loaded = lookup.getNow(null);
        if (loaded == null) return null;
        Slice slice = loaded.index().get(key.id());
        if (slice == null) return null;
        var buffer = wrap(loaded.payload(), slice.offset(), slice.length());
        byte[] found = new byte[SHA_BYTES];
        buffer.readBytes(found);
        if (!Arrays.equals(found, key.fingerprint())) return null;
        try {
            Row row = readRow(buffer, recipe);
            if (buffer.isReadable()) return null;
            hits++;
            save(key.id(), loaded.payload(), slice.offset(), slice.length());
            return row;
        } catch (RuntimeException | LinkageError invalid) {
            LOGGER.debug("[RecipeCatalog] 无法恢复 {} 的缓存", key.id(), invalid);
            return null;
        }
    }

    public void remember(Key key, List<Map.Entry<Item, RecipeCatalogEntry>> entries, List<RecipeNode> nodes) {
        if (output == null || full || entries.isEmpty() && nodes.isEmpty()) return;
        try {
            var row = buffer(512, MAX_ROW_BYTES);
            row.writeBytes(key.fingerprint());
            if (!writeRow(row, entries, nodes)) return;
            changed |= save(key.id(), row.array(), 0, row.writerIndex());
        } catch (RuntimeException | LinkageError unavailable) {
            LOGGER.debug("[RecipeCatalog] 无法保存 {} 的缓存", key.id(), unavailable);
        }
    }

    private boolean save(ResourceLocation id, byte[] data, int offset, int length) {
        if (output == null || full) return false;
        // 为 ID 和长度留出空间；超出上限时保留已经装下的记录。
        String name = id.toString();
        if (name.length() > 32_767) return false;
        if (rows == MAX_ROWS || length + name.length() + 10 > output.maxWritableBytes()) {
            full = true;
            return false;
        }
        output.writeUtf(name);
        output.writeVarInt(length);
        output.writeBytes(data, offset, length);
        rows++;
        return true;
    }

    CompletableFuture<?> loading() {
        return lookup;
    }

    public CompletableFuture<Boolean> finish() {
        Loaded loaded = lookup.getNow(null);
        FriendlyByteBuf ready = output;
        output = null;
        if (ready == null || loaded == null) return CompletableFuture.completedFuture(false);
        LOGGER.info("[RecipeCatalog] 原生配方缓存：命中 {} 条，记录 {} 条", hits, rows);
        if (!changed && rows == loaded.index().size()) {
            return CompletableFuture.completedFuture(false);
        }
        ready.setInt(0, rows);
        Path path = file;
        long revision = generation;
        byte[] environment = loaded.environment();
        return IO.submit(() -> {
            CatalogCacheFile.write(path, FORMAT, environment,
                    Arrays.copyOf(ready.array(), ready.writerIndex()), revision);
            return true;
        });
    }

    private static Loaded read(Path file, byte[] environment) throws IOException {
        byte[] payload = CatalogCacheFile.read(file, FORMAT, environment);
        if (payload == null) return new Loaded(environment, new byte[0], Map.of());
        try {
            var data = wrap(payload, 0, payload.length);
            int count = data.readInt();
            if (count < 0 || count > MAX_ROWS) throw new IllegalArgumentException("配方缓存数量无效");
            Map<ResourceLocation, Slice> index = new HashMap<>();
            for (int i = 0; i < count; i++) {
                ResourceLocation id = data.readResourceLocation();
                int bytes = data.readVarInt();
                if (bytes < SHA_BYTES || bytes > MAX_ROW_BYTES || bytes > data.readableBytes()
                        || index.putIfAbsent(id, new Slice(data.readerIndex(), bytes)) != null) {
                    throw new IllegalArgumentException("配方缓存记录无效");
                }
                data.skipBytes(bytes);
            }
            if (data.isReadable()) throw new IllegalArgumentException("配方缓存存在多余数据");
            return new Loaded(environment, payload, index);
        } catch (RuntimeException invalid) {
            LOGGER.debug("[RecipeCatalog] 重新构建损坏的配方缓存", invalid);
            return new Loaded(environment, new byte[0], Map.of());
        }
    }

    static boolean writeRow(FriendlyByteBuf buffer, List<Map.Entry<Item, RecipeCatalogEntry>> entries, List<RecipeNode> nodes) {
        writeSize(buffer, entries.size());
        for (var pair : entries) {
            buffer.writeResourceLocation(BuiltInRegistries.ITEM.getKey(pair.getKey()));
            RecipeCatalogEntry entry = pair.getValue();
            buffer.writeUtf(entry.modType().id());
            buffer.writeResourceLocation(entry.recipeTypeId());
            buffer.writeBoolean(entry.nbtSensitive());
        }
        writeSize(buffer, nodes.size());
        for (RecipeNode node : nodes) {
            // 超出当前静态配方子集的节点必须重建，不能只保存部分语义。
            if (node.inputs().isEmpty() || node.hasInputTransitions() || node.outputNbtCopy() != null
                    || node.boundExecutionOutput() || !node.magicCosts().isEmpty() || node.hasFluidOutputs()
                    || node.dynamicIdentityTargetable() || node.guaranteedOutputs().size() != 1) return false;
            writeMaterial(buffer, node.output());
            buffer.writeVarLong(node.outputCount());
            buffer.writeUtf(node.modTypeId());
            buffer.writeResourceLocation(node.recipeTypeId());
            writeSize(buffer, node.inputs().size());
            for (IngredientRef input : node.inputs()) {
                if (input.patternBoundary() != null) return false; // 请求的只读委托不可写入公共目录。
                var identity = input.rawTagIdentity();
                buffer.writeByte(identity == null ? 0 : identity.ordinal() + 1);
                buffer.writeVarLong(input.count());
                buffer.writeEnum(input.nbtMatchMode());
                buffer.writeEnum(input.role());
                buffer.writeBoolean(input.recursive());
                buffer.writeBoolean(input.slotBinding() != null);
                if (input.slotBinding() != null) buffer.writeEnum(input.slotBinding());
                buffer.writeBoolean(input.mixedModes());
                writeSize(buffer, input.alternatives().size());
                for (int i = 0; i < input.alternatives().size(); i++) {
                    writeMaterial(buffer, input.alternatives().get(i));
                    if (input.mixedModes()) buffer.writeEnum(input.modeAt(i));
                }
            }
        }
        return true;
    }

    static Row readRow(FriendlyByteBuf buffer, Recipe<?> recipe) {
        int entryCount = readSize(buffer);
        List<Map.Entry<Item, RecipeCatalogEntry>> entries = new ArrayList<>(entryCount);
        for (int i = 0; i < entryCount; i++) {
            Item output = BuiltInRegistries.ITEM.getOptional(buffer.readResourceLocation()).orElseThrow();
            ModType type = ModType.findById(buffer.readUtf());
            if (type == null) throw new IllegalArgumentException("未知的配方缓存类型");
            entries.add(Map.entry(output, new RecipeCatalogEntry(recipe, type, buffer.readResourceLocation(), buffer.readBoolean())));
        }
        int nodeCount = readSize(buffer);
        List<RecipeNode> nodes = new ArrayList<>(nodeCount);
        for (int i = 0; i < nodeCount; i++) {
            MaterialRef output = readMaterial(buffer);
            long quantity = buffer.readVarLong();
            String mod = buffer.readUtf();
            ResourceLocation type = buffer.readResourceLocation();
            int inputCount = readSize(buffer);
            if (inputCount <= 0) throw new IllegalArgumentException("配方缓存节点缺少输入");
            List<IngredientRef> inputs = new ArrayList<>(inputCount);
            for (int j = 0; j < inputCount; j++) {
                int rawTag = buffer.readUnsignedByte();
                if (rawTag > RAW_TAG_IDENTITIES.length) throw new IllegalArgumentException("缓存原始标签身份无效");
                RawTagIdentity identity = rawTag == 0 ? null : RAW_TAG_IDENTITIES[rawTag - 1];
                long count = buffer.readVarLong();
                var match = buffer.readEnum(NbtMatchMode.class);
                var role = buffer.readEnum(DemandRole.class);
                boolean recursive = buffer.readBoolean();
                var binding = buffer.readBoolean() ? buffer.readEnum(MachineSlotBinding.class) : null;
                boolean mixed = buffer.readBoolean();
                int alternativesCount = readSize(buffer);
                var alternatives = new ArrayList<MaterialRef>(alternativesCount);
                List<NbtMatchMode> modes = mixed ? new ArrayList<>(alternativesCount) : List.of();
                for (int k = 0; k < alternativesCount; k++) {
                    alternatives.add(readMaterial(buffer));
                    if (mixed) modes.add(buffer.readEnum(NbtMatchMode.class));
                }
                inputs.add(new IngredientRef(alternatives, count, match, role, recursive, binding, modes, null, identity, null));
            }
            nodes.add(new RecipeNode(recipe.getId(), output, quantity, inputs, mod, type));
        }
        return new Row(entries, nodes);
    }

    private static void writeMaterial(FriendlyByteBuf buffer, MaterialRef material) {
        if (!material.isItem()) throw new IllegalArgumentException("原生缓存仅接受物品");
        buffer.writeResourceLocation(material.resourceId());
        buffer.writeUtf(material.nbt());
        buffer.writeBoolean(material.runtimeNbt());
        buffer.writeBoolean(material.constrainedNbt());
    }

    private static MaterialRef readMaterial(FriendlyByteBuf buffer) {
        return new MaterialRef(buffer.readResourceLocation(), buffer.readUtf(), buffer.readBoolean(), buffer.readBoolean());
    }

    private static int readSize(FriendlyByteBuf buffer) {
        int size = buffer.readVarInt();
        if (size < 0 || size > MAX_LIST || size > buffer.readableBytes()) {
            throw new IllegalArgumentException("配方缓存列表过大");
        }
        return size;
    }

    private static void writeSize(FriendlyByteBuf buffer, int size) {
        if (size > MAX_LIST) throw new IllegalArgumentException("配方缓存列表过大");
        buffer.writeVarInt(size);
    }

    private static FriendlyByteBuf buffer(int size, int limit) {
        return new FriendlyByteBuf(Unpooled.unreleasableBuffer(Unpooled.buffer(size, limit)));
    }

    private static FriendlyByteBuf wrap(byte[] bytes, int offset, int length) {
        return new FriendlyByteBuf(Unpooled.unreleasableBuffer(Unpooled.wrappedBuffer(bytes, offset, length)));
    }
}
