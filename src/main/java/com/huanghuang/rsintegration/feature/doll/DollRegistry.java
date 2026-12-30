package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.util.CuriosAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/** 彩蛋玩偶模块的方块、方块实体与自定义音效注册表（不依赖可选模组）。 */
public final class DollRegistry {

    private static final DeferredRegister<Block> BLOCKS =
            DeferredRegister.create(ForgeRegistries.BLOCKS, RsiCore.MOD_ID);

    private static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
            DeferredRegister.create(ForgeRegistries.BLOCK_ENTITY_TYPES, RsiCore.MOD_ID);

    private static final DeferredRegister<SoundEvent> SOUNDS =
            DeferredRegister.create(ForgeRegistries.SOUND_EVENTS, RsiCore.MOD_ID);

    public static final RegistryObject<Block> HUANG_LOVE_DOLL = BLOCKS.register(
            "huang_love_doll",
            () -> new DollBlock(BlockBehaviour.Properties.copy(Blocks.WHITE_WOOL).noOcclusion()));

    public static final RegistryObject<Block> KK_DOLL = BLOCKS.register(
            "kk_doll",
            () -> new DecorativeDollBlock(BlockBehaviour.Properties.copy(Blocks.WHITE_WOOL).noOcclusion()));

    public static final RegistryObject<Block> LOVIN_DOLL = BLOCKS.register(
            "lovin_doll",
            () -> new LovinDollBlock(BlockBehaviour.Properties.copy(Blocks.WHITE_WOOL).noOcclusion()));

    public static final RegistryObject<Block> PHOEBE_DOLL = BLOCKS.register(
            "phoebe_doll",
            () -> new PhoebeDollBlock(BlockBehaviour.Properties.copy(Blocks.WHITE_WOOL).noOcclusion()));

    public static final RegistryObject<Block> GOOSE_DOLL = BLOCKS.register(
            "goose_doll",
            () -> new GooseDollBlock(BlockBehaviour.Properties.copy(Blocks.WHITE_WOOL).noOcclusion()));

    public static final RegistryObject<Block> MOB_MODEL_DOLL = BLOCKS.register(
            "mob_model_doll",
            () -> new MobModelDollBlock(
                    BlockBehaviour.Properties.copy(Blocks.DARK_OAK_PLANKS).strength(0.5F).noOcclusion(),
                    DollRegistry::mobModelDollBlockEntity));

    public static final RegistryObject<BlockEntityType<DollBlockEntity>> DOLL_BLOCK_ENTITY = BLOCK_ENTITIES.register(
            "huang_love_doll",
            () -> BlockEntityType.Builder.of(DollBlockEntity::new, HUANG_LOVE_DOLL.get(), KK_DOLL.get(),
                    LOVIN_DOLL.get(), GOOSE_DOLL.get(), PHOEBE_DOLL.get()).build(null));

    public static final RegistryObject<BlockEntityType<MobModelDollBlockEntity>> MOB_MODEL_DOLL_BLOCK_ENTITY = BLOCK_ENTITIES.register(
            "mob_model_doll",
            () -> BlockEntityType.Builder.of((pos, state) -> new MobModelDollBlockEntity(
                    DollRegistry.MOB_MODEL_DOLL_BLOCK_ENTITY.get(), pos, state), MOB_MODEL_DOLL.get()).build(null));

    public static final RegistryObject<SoundEvent> HUANG_LOVE_LAUGH = SOUNDS.register(
            "doll.huang_love_laugh",
            () -> SoundEvent.createVariableRangeEvent(
                    new ResourceLocation(RsiCore.MOD_ID, "doll.huang_love_laugh")));

    static {
        DollBlockState.bind(DOLL_BLOCK_ENTITY, HUANG_LOVE_LAUGH);
    }

    private DollRegistry() {}

    private static BlockEntityType<MobModelDollBlockEntity> mobModelDollBlockEntity() {
        return MOB_MODEL_DOLL_BLOCK_ENTITY.get();
    }

    public static void register(IEventBus modBus) {
        BLOCKS.register(modBus);
        BLOCK_ENTITIES.register(modBus);
        SOUNDS.register(modBus);
        DollFlightSync.register();
        DollVisionSync.register();
        DollTitles.register();
        PhoebeService.register();
        GooseRegistry.register(modBus);
        GooseCopyRecipe.register(modBus);
        LovinRegistry.register(modBus);
        if (CuriosAccess.isPresent()) {
            DollCurioItem.register(modBus);
        }
    }
}
