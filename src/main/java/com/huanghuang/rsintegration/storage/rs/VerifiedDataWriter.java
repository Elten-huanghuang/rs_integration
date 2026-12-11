package com.huanghuang.rsintegration.storage.rs;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.saveddata.SavedData;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.zip.GZIPInputStream;

/** 服务端同步保存：旧文件不先删除，失败不把内存数据标记成已保存。 */
public final class VerifiedDataWriter {
    private static final Logger LOGGER = LogManager.getLogger(VerifiedDataWriter.class);

    private VerifiedDataWriter() {}

    public static void save(SavedData data, File file) {
        save(data, file, VerifiedDataWriter::move);
    }

    static void save(SavedData data, File file, Replacement replacement) {
        if (!data.isDirty()) return;
        try {
            Path target = file.toPath();
            Path temporary = target.resolveSibling(target.getFileName() + ".temp");
            byte[] expectedHash = writeAndDigest(data, temporary);
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            if (!MessageDigest.isEqual(expectedHash, readAndDigest(temporary))) {
                throw new IOException("临时存储文件校验失败：" + temporary);
            }
            try {
                replacement.move(temporary, target, true);
            } catch (AtomicMoveNotSupportedException unsupported) {
                // 保留上一版；非原子文件系统无法保证替换过程的断电原子性。
                if (Files.exists(target)) {
                    Files.copy(target, target.resolveSibling(target.getFileName() + ".bak"),
                            StandardCopyOption.REPLACE_EXISTING);
                }
                replacement.move(temporary, target, false);
            }
            data.setDirty(false);
        } catch (Exception exception) {
            data.setDirty();
            LOGGER.error("[RSI] 存储数据保存失败，保留脏标记等待重试：{}；请保留 .temp/.bak 文件", file, exception);
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static byte[] writeAndDigest(SavedData data, Path file) throws IOException {
        CompoundTag root = new CompoundTag();
        root.put("data", data.save(new CompoundTag()));
        NbtUtils.addCurrentDataVersion(root);
        MessageDigest digest = sha256();
        try (var raw = Files.newOutputStream(file, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
             var output = new DigestOutputStream(new BufferedOutputStream(raw, 16384), digest)) {
            NbtIo.writeCompressed(root, output);
        }
        return digest.digest();
    }

    private static byte[] readAndDigest(Path file) throws IOException {
        MessageDigest digest = sha256();
        try (var raw = Files.newInputStream(file);
             var digestIn = new DigestInputStream(raw, digest);
             var input = new DataInputStream(new BufferedInputStream(new GZIPInputStream(digestIn, 16384), 16384))) {
            // 使用与原版 SavedData 读盘相同的 NBT 解码器，避免提交字节完好但无法读取的存档。
            CompoundTag saved = NbtIo.read(input);
            if (!saved.contains("data", Tag.TAG_COMPOUND) || input.read() != -1) {
                throw new IOException("临时存储文件不符合存档格式：" + file);
            }
            // 验证 GZIP 结束后，继续把可能未被解压器消费的压缩流尾部纳入摘要。
            digestIn.transferTo(OutputStream.nullOutputStream());
        }
        return digest.digest();
    }

    private static void move(Path source, Path target, boolean atomic) throws IOException {
        if (atomic) Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        else Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
    }

    @FunctionalInterface
    interface Replacement {
        void move(Path source, Path target, boolean atomic) throws IOException;
    }
}
