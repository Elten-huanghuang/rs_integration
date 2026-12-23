package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.feature.doll.mob.MobModelDollItem;
import com.huanghuang.rsintegration.util.PlayerRateLimiter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraftforge.common.util.FakePlayer;

import java.util.UUID;

/** Placeable Goose doll. Right-click with a mob model doll to feed it. */
public final class GooseDollBlock extends DecorativeDollBlock {
    private static final PlayerRateLimiter INTERACT_LIMITER = new PlayerRateLimiter();

    public GooseDollBlock(BlockBehaviour.Properties properties) { super(properties); }

    static void clearPlayer(UUID playerId) { INTERACT_LIMITER.remove(playerId); }
    static void clearRateLimits() { INTERACT_LIMITER.clear(); }

    @Override
    public RenderShape getRenderShape(BlockState state) { return RenderShape.ENTITYBLOCK_ANIMATED; }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return GooseDollShapes.get(state.getValue(STYLE), state.getValue(FACING));
    }

    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos, Player player,
                                 InteractionHand hand, BlockHitResult hit) {
        if (hand != InteractionHand.MAIN_HAND || player.isSpectator()) return InteractionResult.PASS;
        if (!GooseService.active(player)) return InteractionResult.PASS;

        ItemStack held = player.getItemInHand(hand);
        if (held.isEmpty()) {
            if (level.isClientSide) return InteractionResult.SUCCESS;
            if (!canInteract(level, pos, player, hit)) return InteractionResult.PASS;
            ServerLevel server = (ServerLevel) level;
            if (INTERACT_LIMITER.isRateLimited(player.getUUID(), 250)) return InteractionResult.CONSUME;
            GooseRegistry.react(server, new GooseRegistry.Reaction(pos, DollBlockEntity.GOOSE_PET, null));
            float scale = state.getValue(STYLE).scale();
            server.sendParticles(ParticleTypes.HEART, pos.getX() + 0.5, pos.getY() + 0.72 * scale,
                    pos.getZ() + 0.5, 3, 0.18 * scale, 0.12 * scale, 0.18 * scale, 0.02);
            server.playSound(null, pos, SoundEvents.CHICKEN_AMBIENT, SoundSource.BLOCKS, 0.55F, 0.78F);
            return InteractionResult.CONSUME;
        }

        if (held.is(RsiItems.GOOSE_DOLL.get())) {
            if (level.isClientSide) return InteractionResult.SUCCESS;
            if (!canInteract(level, pos, player, hit)) return InteractionResult.PASS;
            ServerLevel server = (ServerLevel) level;
            ServerPlayer serverPlayer = (ServerPlayer) player;
            if (INTERACT_LIMITER.isRateLimited(serverPlayer.getUUID(), 400)) return InteractionResult.CONSUME;
            GooseService.recordGooseSelfFeed(serverPlayer);
            GooseRegistry.react(server, new GooseRegistry.Reaction(pos, DollBlockEntity.GOOSE_PET, null));
            float scale = state.getValue(STYLE).scale();
            server.sendParticles(ParticleTypes.ANGRY_VILLAGER, pos.getX() + 0.5, pos.getY() + 0.85 * scale,
                    pos.getZ() + 0.5, 4, 0.2 * scale, 0.12 * scale, 0.2 * scale, 0.02);
            server.playSound(null, pos, SoundEvents.VILLAGER_NO, SoundSource.BLOCKS, 0.5F, 1.25F);
            serverPlayer.displayClientMessage(Component.translatable("message.rs_integration.goose.self_feed"), true);
            return InteractionResult.CONSUME;
        }

        if (!held.is(RsiItems.MOB_MODEL_DOLL.get()) || MobModelDollItem.typeId(held) == null) {
            return InteractionResult.PASS;
        }
        if (level.isClientSide) return InteractionResult.SUCCESS;
        if (!canInteract(level, pos, player, hit) || !GooseService.validModel(held)) return InteractionResult.PASS;

        ResourceLocation fedType = MobModelDollItem.typeId(held);
        if (fedType == null) return InteractionResult.PASS;

        ServerLevel server = (ServerLevel) level;
        ServerPlayer serverPlayer = (ServerPlayer) player;
        GooseService.FeedResult result = GooseService.recordFeed(serverPlayer, held);
        if (result == GooseService.FeedResult.REJECTED) return InteractionResult.PASS;

        if (!serverPlayer.getAbilities().instabuild) {
            held.shrink(1);
        }
        boolean first = result == GooseService.FeedResult.FIRST;
        GooseRegistry.react(server, new GooseRegistry.Reaction(pos,
                first ? DollBlockEntity.GOOSE_FIRST_FEED : DollBlockEntity.GOOSE_REPEAT_FEED, fedType));
        float scale = state.getValue(STYLE).scale();
        if (first) {
            server.sendParticles(ParticleTypes.HAPPY_VILLAGER, pos.getX() + 0.5, pos.getY() + 0.78 * scale,
                    pos.getZ() + 0.5, 8, 0.25 * scale, 0.16 * scale, 0.25 * scale, 0.04);
            server.playSound(null, pos, SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.BLOCKS, 0.65F, 1.2F);
        } else {
            server.sendParticles(ParticleTypes.HEART, pos.getX() + 0.5, pos.getY() + 0.72 * scale,
                    pos.getZ() + 0.5, 4, 0.2 * scale, 0.12 * scale, 0.2 * scale, 0.02);
        }
        server.playSound(null, pos, SoundEvents.GENERIC_EAT, SoundSource.BLOCKS, 0.75F, 1.05F);
        return InteractionResult.CONSUME;
    }

    private boolean canInteract(Level level, BlockPos pos, Player player, BlockHitResult hit) {
        return level instanceof ServerLevel server
                && player instanceof ServerPlayer serverPlayer
                && !(serverPlayer instanceof FakePlayer)
                && serverPlayer.isAlive()
                && serverPlayer.level() == server
                && pos.equals(hit.getBlockPos())
                && server.isLoaded(pos)
                && server.mayInteract(serverPlayer, pos)
                && server.getBlockState(pos).is(this);
    }
}
