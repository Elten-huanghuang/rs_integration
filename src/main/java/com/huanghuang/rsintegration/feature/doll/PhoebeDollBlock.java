package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.util.RsiChatNotifier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraftforge.common.util.FakePlayer;

final class PhoebeDollBlock extends DecorativeDollBlock {
    PhoebeDollBlock(Properties properties) { super(properties); }

    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos, Player player,
                                 InteractionHand hand, BlockHitResult hit) {
        if (!PhoebeJourney.loaded() || player.isSpectator() || player instanceof FakePlayer) return InteractionResult.PASS;
        var stack = player.getItemInHand(hand);
        if (stack.isEmpty()) {
            var offhand = player.getOffhandItem();
            if (hand != InteractionHand.MAIN_HAND || offhand.is(Items.MAP) || PhoebeJourney.diary(offhand)) {
                return InteractionResult.PASS;
            }
        }
        if (!stack.isEmpty() && !stack.is(Items.MAP) && !PhoebeJourney.diary(stack)) return InteractionResult.PASS;
        if (player instanceof ServerPlayer caller && PhoebeService.canTalk(caller)) {
            String key = "message.rs_integration.phoebe.";
            if (stack.isEmpty() && player.isShiftKeyDown()) {
                var progress = new PhoebeProgress(DollTitle.saved(caller));
                RsiChatNotifier.sendInfo(caller, RsiChatNotifier.Channel.PHOEBE, key + "report",
                        progress.biomes().size(), progress.structures().size());
            } else {
                String line = stack.is(Items.MAP) ? "map" : !stack.isEmpty() ? "diary" : "line." + level.random.nextInt(4);
                RsiChatNotifier.sendInfo(caller, RsiChatNotifier.Channel.PHOEBE, key + line);
            }
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
