package com.huanghuang.rsintegration.recipe.catalog;

import com.huanghuang.rsintegration.core.RsiCore;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** 每种目录使用一个固定文件和一个固定临时文件；最多等待一个后台读写。 */
public final class CatalogCacheFile {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int MAGIC = 0x52534943;
    private static final int SHA_BYTES = 32;
    private static final int HEADER_BYTES = Integer.BYTES * 2 + SHA_BYTES * 2;
    public static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final AtomicLong GENERATION = new AtomicLong();
    private final String name;
    private final ThreadPoolExecutor io;

    public CatalogCacheFile(String name) {
        this.name = name;
        io = new ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS, new ArrayBlockingQueue<>(1), task -> {
            var thread = new Thread(task, "RSI-Cache-" + name);
            thread.setDaemon(true);
            return thread;
        });
    }

    public static long generation() {
        return GENERATION.get();
    }

    public static void invalidate() {
        GENERATION.incrementAndGet();
    }

    public static Path directory() {
        return directory(FMLPaths.GAMEDIR.get());
    }

    static Path directory(Path gameDirectory) {
        // 旧 rsi/cache 中仅有可重建数据，切换目录后按需重建。
        return gameDirectory.resolve(RsiCore.MOD_ID).resolve("cache");
    }

    public <T> CompletableFuture<T> submit(Callable<T> work) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return work.call();
                } catch (Exception | LinkageError failure) {
                    LOGGER.debug("[{}] 目录缓存不可用", name, failure);
                    return null;
                }
            }, io);
        } catch (RejectedExecutionException busy) {
            return CompletableFuture.completedFuture(null);
        }
    }

    public static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }

    public static void hash(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        int count = bytes.length;
        digest.update((byte) (count >>> 24));
        digest.update((byte) (count >>> 16));
        digest.update((byte) (count >>> 8));
        digest.update((byte) count);
        digest.update(bytes);
    }

    private record InstalledMod(String id, String version, Path path) {}

    /** 只把路径和值交给后台，不让缓存任务持有服务器或存档。 */
    @Nullable
    public static Environment environment(MinecraftServer server) {
        Path world = server.getWorldPath(LevelResource.ROOT);
        if (world == null || ModList.get() == null) return null;
        Path game = FMLPaths.GAMEDIR.get();
        var mods = ModList.get().getMods().stream().sorted(Comparator.comparing(mod -> mod.getModId()))
                .map(mod -> new InstalledMod(mod.getModId(), mod.getVersion().toString(),
                        mod.getOwningFile().getFile().getFilePath())).toList();
        return new Environment(world.toAbsolutePath().normalize(), mods, FMLPaths.CONFIGDIR.get(), List.of(
                world.resolve("serverconfig"),
                game.resolve("kubejs").resolve("startup_scripts"),
                game.resolve("kubejs").resolve("server_scripts"), game.resolve("scripts")));
    }

    public static final class Environment {
        private final Path world;
        private final List<InstalledMod> mods;
        private final Path config;
        private final List<Path> roots;

        private Environment(Path world, List<InstalledMod> mods, Path config, List<Path> roots) {
            this.world = world;
            this.mods = mods;
            this.config = config;
            this.roots = roots;
        }

        public byte[] fingerprint() throws IOException {
            MessageDigest digest = digest();
            for (var mod : mods) {
                hash(digest, mod.id());
                hash(digest, mod.version());
                Path jar = mod.path();
                if (Files.isRegularFile(jar)) {
                    hash(digest, Long.toString(Files.size(jar)));
                    hash(digest, Files.getLastModifiedTime(jar).toString());
                } else {
                    hash(digest, jar.toAbsolutePath().normalize().toString());
                }
            }
            hash(digest, world.toString());
            hashConfig(digest, config);
            for (Path root : roots) {
                hashFiles(digest, root);
            }
            return digest.digest();
        }
    }

    static void hashConfig(MessageDigest digest, Path config) throws IOException {
        // 主题和 HUD 布局不改变配方。仅跳过本模组明确注册的两个客户端配置。
        Path own = config.resolve(RsiCore.MOD_ID);
        hashFiles(digest, config, Set.of(own.resolve("client.toml"), own.resolve("plan_ui.toml")));
    }

    static void hashFiles(MessageDigest digest, Path root) throws IOException {
        hashFiles(digest, root, Set.of());
    }

    private static void hashFiles(MessageDigest digest, Path root, Set<Path> excluded) throws IOException {
        hash(digest, root.toAbsolutePath().normalize().toString());
        if (!Files.isDirectory(root)) return;
        try (var files = Files.walk(root)) {
            var paths = files.filter(path -> !excluded.contains(path) && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .sorted().toList();
            // 输入逐块校验，大整合包的配置体积不应导致整个目录缓存失效。
            byte[] buffer = new byte[8192];
            for (Path path : paths) {
                hash(digest, root.relativize(path).toString());
                MessageDigest content = digest();
                try (var input = Files.newInputStream(path)) {
                    for (int read; (read = input.read(buffer)) != -1; ) {
                        content.update(buffer, 0, read);
                    }
                }
                digest.update(content.digest());
            }
        }
    }

    @Nullable
    public static byte[] read(Path file, int schema, byte[] key) throws IOException {
        var snapshot = read(file, schema);
        return snapshot != null && Arrays.equals(key, snapshot.key()) ? snapshot.payload() : null;
    }

    public record Snapshot(byte[] key, byte[] payload) {}

    @Nullable
    public static Snapshot read(Path file, int schema) throws IOException {
        Files.deleteIfExists(temporary(file));
        if (!Files.isRegularFile(file)) return null;
        try (var input = Files.newInputStream(file)) {
            var header = input.readNBytes(HEADER_BYTES);
            if (header.length == HEADER_BYTES) {
                var fields = ByteBuffer.wrap(header);
                if (fields.getInt() == MAGIC && fields.getInt() == schema) {
                    var found = new byte[SHA_BYTES];
                    fields.get(found);
                    var checksum = new byte[SHA_BYTES];
                    fields.get(checksum);
                    var payload = input.readNBytes(MAX_BYTES + 1);
                    if (payload.length <= MAX_BYTES && Arrays.equals(checksum, digest().digest(payload))) {
                        return new Snapshot(found, payload);
                    }
                }
            }
        }
        Files.deleteIfExists(file);
        return null;
    }

    public static void write(Path file, int schema, byte[] key, byte[] payload) throws IOException {
        write(file, schema, key, payload, generation());
    }

    public static void write(Path file, int schema, byte[] key, byte[] payload, long generation) throws IOException {
        if (payload.length > MAX_BYTES || generation != generation()) return;
        if (key.length != SHA_BYTES) throw new IllegalArgumentException("目录缓存指纹长度无效");
        Files.createDirectories(file.getParent());
        Path temporary = temporary(file);
        try {
            try (var output = Files.newOutputStream(temporary)) {
                output.write(ByteBuffer.allocate(HEADER_BYTES).putInt(MAGIC).putInt(schema)
                        .put(key).put(digest().digest(payload)).array());
                output.write(payload);
            }
            if (generation != generation()) return;
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Path temporary(Path file) {
        return file.resolveSibling(file.getFileName() + ".tmp");
    }
}
