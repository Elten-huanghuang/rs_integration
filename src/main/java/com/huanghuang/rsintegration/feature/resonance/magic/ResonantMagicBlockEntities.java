package com.huanghuang.rsintegration.feature.resonance.magic;

import com.huanghuang.rsintegration.magic.model.MagicResourceKind;

import com.huanghuang.rsintegration.core.RsiBlocks;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;
import net.minecraftforge.eventbus.api.IEventBus;

import javax.annotation.Nullable;
import java.util.Map;

/** 共振方块实体注册；可选模组缺失时使用通用实体。 */
public final class ResonantMagicBlockEntities {
    private static final DeferredRegister<BlockEntityType<?>> TYPES = DeferredRegister.create(
            ForgeRegistries.BLOCK_ENTITY_TYPES, RsiCore.MOD_ID);

    public static final RegistryObject<BlockEntityType<BlockEntity>> MANA_POOL =
            TYPES.register("resonant_mana_pool", () -> BlockEntityType.Builder.of(
                    ResonantMagicBlockEntities::createMana, RsiBlocks.RESONANT_MANA_POOL.get())
                    .build(null));
    public static final RegistryObject<BlockEntityType<BlockEntity>> SOURCE_TANK =
            TYPES.register("resonant_source_tank", () -> BlockEntityType.Builder.of(
                    ResonantMagicBlockEntities::createSource, RsiBlocks.RESONANT_SOURCE_TANK.get())
                    .build(null));
    public static final RegistryObject<BlockEntityType<BlockEntity>> ESSENTIA_JAR =
            TYPES.register("resonant_essentia_jar", () -> BlockEntityType.Builder.of(
                    ResonantMagicBlockEntities::createEssentiaJar, RsiBlocks.RESONANT_ESSENTIA_JAR.get())
                    .build(null));
    public static final RegistryObject<BlockEntityType<BlockEntity>> VIS_RELAY =
            TYPES.register("resonant_vis_relay", () -> BlockEntityType.Builder.of(
                    ResonantMagicBlockEntities::createVisRelay, RsiBlocks.RESONANT_VIS_RELAY.get())
                    .build(null));

    private ResonantMagicBlockEntities() {}

    public static void init(IEventBus bus) {
        TYPES.register(bus);
    }

    private static BlockEntity createMana(BlockPos pos,
                                          BlockState state) {
        if (ModList.get().isLoaded("botania")) {
            BlockEntity nativeEntity = createOptional(
                    "com.huanghuang.rsintegration.feature.resonance.magic.BotaniaResonantManaPoolBlockEntity",
                    pos, state, MANA_POOL.get());
            if (nativeEntity != null) return nativeEntity;
        }
        return new ResonantMagicBlockEntity(MANA_POOL.get(), pos, state, MagicResourceKind.MANA,
                MagicResourceKind.MANA.capacity());
    }

    private static BlockEntity createSource(BlockPos pos,
                                            BlockState state) {
        if (ModList.get().isLoaded("ars_nouveau")) {
            BlockEntity optional = createOptional(
                    "com.huanghuang.rsintegration.feature.resonance.magic.ArsResonantSourceTankBlockEntity",
                    pos, state, SOURCE_TANK.get());
            if (optional != null) return optional;
        }
        return new ResonantMagicBlockEntity(SOURCE_TANK.get(), pos, state, MagicResourceKind.SOURCE,
                MagicResourceKind.SOURCE.capacity());
    }

    private static BlockEntity createEssentiaJar(BlockPos pos,
                                                 BlockState state) {
        if (ModList.get().isLoaded(ModIds.THAUMCRAFT)) {
            BlockEntity optional = createOptional(
                    "com.huanghuang.rsintegration.mods.thaumcraft.TcResonantEssentiaJarBlockEntity",
                    pos, state, ESSENTIA_JAR.get());
            if (optional != null) return optional;
        }
        return new FallbackEssentiaBlockEntity(ESSENTIA_JAR.get(), pos, state);
    }

    private static BlockEntity createVisRelay(BlockPos pos,
                                              BlockState state) {
        if (ModList.get().isLoaded(ModIds.THAUMCRAFT)) {
            BlockEntity optional = createOptional(
                    "com.huanghuang.rsintegration.mods.thaumcraft.TcResonantVisRelayBlockEntity",
                    pos, state, VIS_RELAY.get());
            if (optional != null) return optional;
        }
        return new FallbackVisBlockEntity(VIS_RELAY.get(), pos, state);
    }

    private static BlockEntity createOptional(String className,
                                              BlockPos pos,
                                              BlockState state,
                                              BlockEntityType<?> type) {
        try {
            Class<?> clazz = Class.forName(className, true,
                    ResonantMagicBlockEntities.class.getClassLoader());
            return (BlockEntity) clazz
                    .getConstructor(BlockEntityType.class, BlockPos.class,
                            BlockState.class)
                    .newInstance(type, pos, state);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    public static BlockEntityType<?> typeFor(Block block) {
        if (block == RsiBlocks.RESONANT_MANA_POOL.get()) return MANA_POOL.get();
        if (block == RsiBlocks.RESONANT_SOURCE_TANK.get()) return SOURCE_TANK.get();
        if (block == RsiBlocks.RESONANT_ESSENTIA_JAR.get()) return ESSENTIA_JAR.get();
        if (block == RsiBlocks.RESONANT_VIS_RELAY.get()) return VIS_RELAY.get();
        return null;
    }

    private static final class FallbackEssentiaBlockEntity extends BlockEntity implements ResonantEssentiaStorage {
        private final ResonantEssentiaStorageData storage;

        FallbackEssentiaBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
            super(type, pos, state);
            storage = new ResonantEssentiaStorageData(this);
        }

        @Override public boolean isBound() { return storage.isBound(); }
        @Override @Nullable public CompoundTag binding() { return storage.binding(); }
        @Override public void setBinding(@Nullable CompoundTag next) { storage.setBinding(next); }
        @Override public void clearBinding() { storage.clearBinding(); }
        @Override public boolean isBoundTo(@Nullable CompoundTag next) { return storage.isBoundTo(next); }
        @Override public boolean reachable() { return storage.reachable(); }
        @Override public void serverTick() { storage.serverTick(); }
        @Override public long essentiaCapacity() { return storage.essentiaCapacity(); }
        @Override public long totalStoredEssentia() { return storage.totalStoredEssentia(); }
        @Override public int storedAspectCount() { return storage.storedAspectCount(); }
        @Override @Nullable public ResourceLocation filterAspect() { return storage.filterAspect(); }
        @Override public long storedAmount(ResourceLocation aspectId) { return storage.storedAmount(aspectId); }
        @Override public Map<ResourceLocation, Long> storedAspectsSnapshot() { return storage.storedAspectsSnapshot(); }
        @Override public long insertEssentia(ResourceLocation aspectId, long amount, boolean simulate) {
            return storage.insertEssentia(aspectId, amount, simulate);
        }
        @Override public long extractEssentia(ResourceLocation aspectId, long amount, boolean simulate) {
            return storage.extractEssentia(aspectId, amount, simulate);
        }
        @Override protected void saveAdditional(CompoundTag tag) { super.saveAdditional(tag); storage.save(tag); }
        @Override public void load(CompoundTag tag) { super.load(tag); storage.load(tag); }
        @Override public CompoundTag getUpdateTag() { return saveWithoutMetadata(); }
        @Override public ClientboundBlockEntityDataPacket getUpdatePacket() {
            return ClientboundBlockEntityDataPacket.create(this);
        }
    }

    private static final class FallbackVisBlockEntity extends BlockEntity implements ResonantVisStorage {
        private final ResonantVisStorageData storage;

        FallbackVisBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
            super(type, pos, state);
            storage = new ResonantVisStorageData(this);
        }

        @Override public boolean isBound() { return storage.isBound(); }
        @Override @Nullable public CompoundTag binding() { return storage.binding(); }
        @Override public void setBinding(@Nullable CompoundTag next) { storage.setBinding(next); }
        @Override public void clearBinding() { storage.clearBinding(); }
        @Override public boolean isBoundTo(@Nullable CompoundTag next) { return storage.isBoundTo(next); }
        @Override public boolean reachable() { return storage.reachable(); }
        @Override public void serverTick() { storage.serverTick(); }
        @Override public int visBufferCapacityPerPrimal() { return storage.visBufferCapacityPerPrimal(); }
        @Override public int totalBufferedCentivis() { return storage.totalBufferedCentivis(); }
        @Override public Map<ResourceLocation, Integer> bufferedCentivisSnapshot() {
            return storage.bufferedCentivisSnapshot();
        }
        @Override protected void saveAdditional(CompoundTag tag) { super.saveAdditional(tag); storage.save(tag); }
        @Override public void load(CompoundTag tag) { super.load(tag); storage.load(tag); }
        @Override public CompoundTag getUpdateTag() { return saveWithoutMetadata(); }
        @Override public ClientboundBlockEntityDataPacket getUpdatePacket() {
            return ClientboundBlockEntityDataPacket.create(this);
        }
    }
}
