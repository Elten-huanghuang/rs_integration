package com.huanghuang.rsintegration.mods.thaumcraft;

import com.huanghuang.rsintegration.feature.resonance.magic.ResonantMagicBlockEntities;
import com.huanghuang.rsintegration.feature.resonance.magic.ResonantMagicBlockMarker;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import com.refinedmods.refinedstorage.item.NetworkItem;
import dev.tc4port.thaumcraft.api.aspect.AspectAmounts;
import dev.tc4port.thaumcraft.api.aspect.AspectApi;
import dev.tc4port.thaumcraft.api.aspect.AspectId;
import dev.tc4port.thaumcraft.api.essentia.EssentiaContainerApi;
import dev.tc4port.thaumcraft.item.EssencePhialItem;
import dev.tc4port.thaumcraft.registry.TCItems;
import dev.tc4port.thaumcraft.registry.TCSounds;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 神秘时代共振要素罐方块。
 *
 * <p>不向 TC4 {@link EssentiaContainerApi} 注册方块物品，避免与 Thaumic Storage 流体网格产生同步冲突；
 * 支持原版要素标签贴标/揭标与玻璃瓶存取源质。</p>
 */
public final class TcResonantEssentiaJarBlock extends BaseEntityBlock
        implements ResonantMagicBlockMarker {
    private static final VoxelShape SHAPE = Block.box(3.0, 0.0, 3.0, 13.0, 14.0, 13.0);

    public TcResonantEssentiaJarBlock(BlockBehaviour.Properties properties) {
        super(properties);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos,
                               CollisionContext context) {
        return SHAPE;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new TcResonantEssentiaJarBlockEntity(
                ResonantMagicBlockEntities.ESSENTIA_JAR.get(), pos, state);
    }

    @Override
    @Nullable
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(
            Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide || type != ResonantMagicBlockEntities.ESSENTIA_JAR.get()) return null;
        return (tickLevel, pos, tickState, entity) -> {
            if (entity instanceof TcResonantEssentiaJarBlockEntity jar) jar.serverTick();
        };
    }

    @Override
    public List<ItemStack> getDrops(BlockState state, LootParams.Builder builder) {
        List<ItemStack> base = ResonantMagicBlockMarker.selfDrop(state, builder);
        if (base.isEmpty()) return base;
        BlockEntity be = builder.getOptionalParameter(LootContextParams.BLOCK_ENTITY);
        if (be instanceof TcResonantEssentiaJarBlockEntity jar) {
            AspectId filter = jar.filterAspectId();
            if (filter != null) {
                List<ItemStack> drops = new ArrayList<>(base.size() + 1);
                drops.addAll(base);
                drops.add(createLabeledTagItem(filter));
                return drops;
            }
        }
        return base;
    }

    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos,
                                 Player player, InteractionHand hand, BlockHitResult hit) {
        ItemStack held = player.getItemInHand(hand);
        if (held.getItem() instanceof NetworkItem) {
            return InteractionResult.PASS;
        }
        if (!(level.getBlockEntity(pos) instanceof TcResonantEssentiaJarBlockEntity jar)) {
            return InteractionResult.PASS;
        }

        if (EssentiaContainerApi.isLabel(held)) {
            return handleLabelApply(level, pos, player, held, jar);
        }
        if (player.isShiftKeyDown() && held.isEmpty() && hand == InteractionHand.MAIN_HAND) {
            return handleLabelRemove(level, pos, player, jar);
        }
        if (held.getItem() instanceof EssencePhialItem) {
            return handlePhialUse(level, pos, player, hand, held, jar);
        }
        return InteractionResult.PASS;
    }

    private static InteractionResult handleLabelApply(Level level, BlockPos pos, Player player,
                                                      ItemStack held,
                                                      TcResonantEssentiaJarBlockEntity jar) {
        Optional<AspectId> labelAspect = EssentiaContainerApi.labelAspect(held);
        AspectId target = labelAspect.orElse(null);
        if (target == null && jar.filterAspectId() == null) {
            target = singleStoredAspect(jar);
        }
        if (target == null) {
            return InteractionResult.PASS;
        }
        AspectId existing = jar.filterAspectId();
        if (target.equals(existing)) {
            return InteractionResult.sidedSuccess(level.isClientSide);
        }
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        if (existing != null && !player.getAbilities().instabuild) {
            giveOrDrop(player, createLabeledTagItem(existing));
        }
        jar.setFilterAspect(target);
        if (!player.getAbilities().instabuild) {
            held.shrink(1);
        }
        level.playSound(null, pos, TCSounds.JAR.get(), SoundSource.BLOCKS, 0.5F, 1.0F);
        if (player instanceof ServerPlayer serverPlayer) {
            RsiChatNotifier.sendInfo(
                    serverPlayer, RsiChatNotifier.Channel.STORAGE,
                    "message.rs_integration.thaumcraft.jar.filter_set",
                    AspectApi.tooltipName(target));
        }
        return InteractionResult.CONSUME;
    }

    private static InteractionResult handleLabelRemove(Level level, BlockPos pos, Player player,
                                                       TcResonantEssentiaJarBlockEntity jar) {
        AspectId existing = jar.filterAspectId();
        if (existing == null) {
            return InteractionResult.PASS;
        }
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        jar.setFilterAspect(null);
        if (!player.getAbilities().instabuild) {
            giveOrDrop(player, createLabeledTagItem(existing));
        }
        level.playSound(null, pos, TCSounds.PAGE.get(), SoundSource.BLOCKS, 0.5F, 1.0F);
        if (player instanceof ServerPlayer serverPlayer) {
            RsiChatNotifier.sendInfo(
                    serverPlayer, RsiChatNotifier.Channel.STORAGE,
                    "message.rs_integration.thaumcraft.jar.filter_cleared");
        }
        return InteractionResult.CONSUME;
    }

    private static InteractionResult handlePhialUse(Level level, BlockPos pos, Player player,
                                                    InteractionHand hand, ItemStack held,
                                                    TcResonantEssentiaJarBlockEntity jar) {
        if (!jar.isBound() || !jar.reachable()) {
            if (player instanceof ServerPlayer serverPlayer) {
                RsiChatNotifier.sendWarn(
                        serverPlayer, RsiChatNotifier.Channel.STORAGE,
                        "message.rs_integration.thaumcraft.jar.unbound");
            }
            return InteractionResult.sidedSuccess(level.isClientSide);
        }

        int phialAmount = Math.max(1, EssencePhialItem.capacity(level.isClientSide));
        AspectAmounts contents = EssentiaContainerApi.contents(held);
        if (contents.amounts().isEmpty()) {
            return handleEmptyPhialFill(level, pos, player, hand, held, jar, phialAmount);
        }
        return handleFilledPhialPour(level, pos, player, hand, held, jar, contents);
    }

    private static InteractionResult handleEmptyPhialFill(Level level, BlockPos pos, Player player,
                                                          InteractionHand hand, ItemStack held,
                                                          TcResonantEssentiaJarBlockEntity jar,
                                                          int phialAmount) {
        AspectId target = selectPhialFillAspect(jar, phialAmount);
        if (target == null) {
            return InteractionResult.sidedSuccess(level.isClientSide);
        }
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        if (jar.extractEssentia(target.value(), phialAmount, true) < phialAmount) {
            return InteractionResult.CONSUME;
        }
        long taken = jar.extractEssentia(target.value(), phialAmount, false);
        if (taken < phialAmount) {
            return InteractionResult.CONSUME;
        }
        ItemStack filled = EssencePhialItem.forAspect(TCItems.ESSENCE_PHIAL.get(), target);
        replaceOrGive(player, hand, held, filled);
        level.playSound(null, pos, TCSounds.ESSENTIA_POUR.get(), SoundSource.PLAYERS, 0.25F, 1.0F);
        return InteractionResult.CONSUME;
    }

    private static InteractionResult handleFilledPhialPour(Level level, BlockPos pos, Player player,
                                                           InteractionHand hand, ItemStack held,
                                                           TcResonantEssentiaJarBlockEntity jar,
                                                           AspectAmounts contents) {
        Map.Entry<AspectId, Integer> entry = firstPositiveAspect(contents);
        if (entry == null) {
            return InteractionResult.PASS;
        }
        AspectId aspect = entry.getKey();
        int amount = entry.getValue();
        AspectId filter = jar.filterAspectId();
        if (filter != null && !filter.equals(aspect)) {
            return InteractionResult.sidedSuccess(level.isClientSide);
        }
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        if (jar.insertEssentia(aspect.value(), amount, true) < amount) {
            return InteractionResult.CONSUME;
        }
        long accepted = jar.insertEssentia(aspect.value(), amount, false);
        if (accepted < amount) {
            return InteractionResult.CONSUME;
        }
        if (!player.getAbilities().instabuild) {
            replaceOrGive(player, hand, held, new ItemStack(TCItems.ESSENCE_PHIAL.get()));
        }
        level.playSound(null, pos, TCSounds.ESSENTIA_POUR.get(), SoundSource.PLAYERS, 0.25F, 1.0F);
        return InteractionResult.CONSUME;
    }

    @Nullable
    private static AspectId singleStoredAspect(TcResonantEssentiaJarBlockEntity jar) {
        if (!jar.isBound() || !jar.reachable()) return null;
        Map<ResourceLocation, Long> snapshot = jar.storedAspectsSnapshot();
        AspectId single = null;
        for (Map.Entry<ResourceLocation, Long> entry : snapshot.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0L) continue;
            if (single != null) return null;
            single = AspectId.of(entry.getKey());
        }
        return single;
    }

    @Nullable
    private static AspectId selectPhialFillAspect(TcResonantEssentiaJarBlockEntity jar, int minAmount) {
        AspectId filter = jar.filterAspectId();
        if (filter != null) {
            return jar.storedAmount(filter.value()) >= minAmount ? filter : null;
        }
        for (Map.Entry<ResourceLocation, Long> entry : jar.storedAspectsSnapshot().entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && entry.getValue() >= minAmount) {
                return AspectId.of(entry.getKey());
            }
        }
        return null;
    }

    @Nullable
    private static Map.Entry<AspectId, Integer> firstPositiveAspect(AspectAmounts amounts) {
        for (Map.Entry<AspectId, Integer> entry : amounts.amounts().entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                return entry;
            }
        }
        return null;
    }

    private static ItemStack createLabeledTagItem(AspectId aspect) {
        return EssentiaContainerApi.withFilter(new ItemStack(TCItems.JAR_LABEL.get()), aspect);
    }

    private static void replaceOrGive(Player player, InteractionHand hand,
                                      ItemStack held, ItemStack result) {
        if (player.getAbilities().instabuild) {
            giveOrDrop(player, result);
            return;
        }
        held.shrink(1);
        if (held.isEmpty()) {
            player.setItemInHand(hand, result);
        } else {
            giveOrDrop(player, result);
        }
    }

    private static void giveOrDrop(Player player, ItemStack stack) {
        if (stack.isEmpty()) return;
        if (!player.getInventory().add(stack)) {
            player.drop(stack, false);
        }
    }
}
