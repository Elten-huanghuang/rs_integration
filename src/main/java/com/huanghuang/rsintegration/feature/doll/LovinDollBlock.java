package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.util.RsiChatNotifier;
import com.huanghuang.rsintegration.util.RsiChatNotifier.Channel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraftforge.common.util.FakePlayer;

import java.util.Map;
import java.util.WeakHashMap;

/** 只在服务端结算，摆放者、改名和方块实体都不持有图鉴进度。 */
public final class LovinDollBlock extends DecorativeDollBlock {
    private static final String KEY = "message.rs_integration.lovin.interact.";
    private static final int ORDINARY = 0xfff;
    private static final int COSMIC = 1 << 12;
    private static final int REACTION = 2;
    public static final int WING = 16;
    private static final int LINES = 6;
    private final Map<ServerPlayer, Session> sessions = new WeakHashMap<>();

    public LovinDollBlock(BlockBehaviour.Properties properties) {
        super(properties);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.ENTITYBLOCK_ANIMATED;
    }

    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos, Player player,
                                 InteractionHand hand, BlockHitResult hit) {
        if (!LovinGate.active(player) || player.isSpectator()) return InteractionResult.PASS;
        ItemStack held = player.getItemInHand(hand);
        int index = held.isEmpty() ? -1 : LovinFood.index(held);
        ItemStack other = hand == InteractionHand.MAIN_HAND ? player.getOffhandItem() : player.getMainHandItem();
        if (!accepts(hand, held.isEmpty(), index, other.isEmpty() ? -1 : LovinFood.index(other))) {
            return InteractionResult.PASS;
        }
        if (level.isClientSide) return InteractionResult.SUCCESS;
        if (!(level instanceof ServerLevel server) || !(player instanceof ServerPlayer caller)
                || caller instanceof FakePlayer || !caller.isAlive() || caller.level() != server
                || !pos.equals(hit.getBlockPos()) || !caller.canReach(pos, 0) || !server.isLoaded(pos)
                || !server.mayInteract(caller, pos) || !server.getBlockState(pos).is(this)
                || !(server.getBlockEntity(pos) instanceof DollBlockEntity)) return InteractionResult.FAIL;

        Session session = sessions.computeIfAbsent(caller, ignored -> new Session());
        long tick = server.getGameTime();
        if (!session.begin(tick)) return InteractionResult.CONSUME;
        if (index >= 0) {
            if ((LovinGate.availableFoods() & (1 << index)) == 0) return InteractionResult.PASS;
            boolean added = LovinService.feed(caller, index);
            consume(held, added, caller.getAbilities().instabuild);
            if (session.react(tick, added)) {
                boolean wings = LovinService.awake(caller) && (index == 12 || added);
                server.blockEvent(pos, this, REACTION, index | (wings ? WING : 0));
                particles(server, pos, state.getValue(STYLE).scale(), index);
                if (LovinConfig.talkEnabled() && session.speak(tick, LovinConfig.talkCooldown())) {
                    caller.displayClientMessage(Component.translatable(KEY + "food." + index), true);
                }
            }
        } else if (caller.isShiftKeyDown()) {
            if (session.inspect(tick)) report(caller, LovinService.fed(caller), LovinGate.availableFoods());
        } else if (LovinConfig.talkEnabled() && session.speak(tick, LovinConfig.talkCooldown())) {
            int line = session.nextLine();
            caller.displayClientMessage(Component.translatable(KEY + "line." + line), true);
            if (line == LINES - 1) laughOnce(server, pos);
        }
        return InteractionResult.CONSUME;
    }

    static boolean accepts(InteractionHand hand, boolean empty, int index, int otherIndex) {
        // 双手有食物时只取主手；空主手让出副手食物的交互，不提前触发台词。
        if (hand == InteractionHand.OFF_HAND) return index >= 0 && otherIndex < 0;
        return index >= 0 || (empty && otherIndex < 0);
    }

    static void consume(ItemStack held, boolean added, boolean creative) {
        if (added && !creative) held.shrink(1);
    }

    private static void report(ServerPlayer player, int fed, int available) {
        String status = (fed & COSMIC) != 0 ? "yes" : (available & COSMIC) == 0 ? "absent" : "no";
        RsiChatNotifier.sendInfo(player, Channel.LOVIN, KEY + "progress",
                Integer.bitCount(fed & available & ORDINARY), Integer.bitCount(available & ORDINARY),
                Component.translatable(KEY + status));
        int missing = available & ~fed & (ORDINARY | COSMIC);
        int absent = ~available & (ORDINARY | COSMIC);
        if (missing != 0) RsiChatNotifier.sendInfo(player, Channel.LOVIN, KEY + "missing", names(missing));
        if (absent != 0) RsiChatNotifier.sendWarn(player, Channel.LOVIN, KEY + "unavailable", names(absent));
    }

    private static Component names(int mask) {
        MutableComponent result = Component.empty();
        for (int i = 0; i < LovinFood.IDS.size(); ++i) {
            if ((mask & (1 << i)) == 0) continue;
            if (!result.getSiblings().isEmpty()) result.append(Component.translatable(KEY + "separator"));
            result.append(Component.translatable(KEY + "name." + i));
        }
        return result;
    }

    private static void laughOnce(ServerLevel level, BlockPos pos) {
        // 只邀请一只，直接使用传播深度上限，避免引起下一轮传染。
        for (BlockPos neighbor : BlockPos.withinManhattan(pos, 5, 2, 5)) {
            if (pos.distSqr(neighbor) > 25 || !level.isLoaded(neighbor)) continue;
            BlockState state = level.getBlockState(neighbor);
            if (state.getBlock() instanceof DollBlock && level.getBlockEntity(neighbor) instanceof DollBlockEntity doll
                    && doll.scheduleContagiousLaugh(state, 4, DollBlockEntity.MAX_CONTAGION_DEPTH)) return;
        }
    }

    private static void particles(ServerLevel level, BlockPos pos, float scale, int index) {
        ParticleOptions type = switch (index) {
            case 0 -> ParticleTypes.HEART;
            case 1 -> ParticleTypes.CLOUD;
            case 2 -> ParticleTypes.SMOKE;
            case 3 -> ParticleTypes.WAX_ON;
            case 4 -> ParticleTypes.SMALL_FLAME;
            case 6 -> ParticleTypes.SNOWFLAKE;
            case 7 -> ParticleTypes.CHERRY_LEAVES;
            case 8 -> ParticleTypes.BUBBLE_POP;
            case 12 -> ParticleTypes.END_ROD;
            default -> null;
        };
        if (type != null) level.sendParticles(type, pos.getX() + .5, pos.getY() + .98 * scale, pos.getZ() + .5,
                index == 12 ? 22 : 7, .17 * scale, .09 * scale, .17 * scale, .025);
    }

    @Override
    public boolean triggerEvent(BlockState state, Level level, BlockPos pos, int id, int param) {
        if (id != REACTION) return super.triggerEvent(state, level, pos, id, param);
        if (level.isClientSide && level.getBlockEntity(pos) instanceof DollBlockEntity doll) {
            doll.startLovinReaction(param, level.getGameTime());
        }
        return true;
    }

    /** 每个在线玩家独立限流。展示冷却不得阻止新收录，也不阻止只读查询。 */
    static final class Session {
        private long nextUse, nextSpeech, nextReport, nextEffect;
        private int line;

        boolean begin(long tick) {
            if (tick < nextUse) return false;
            nextUse = tick + 1;
            return true;
        }

        boolean speak(long tick, int cooldown) {
            if (tick < nextSpeech) return false;
            nextSpeech = tick + Math.max(1, cooldown);
            return true;
        }

        boolean inspect(long tick) {
            if (tick < nextReport) return false;
            nextReport = tick + 20;
            return true;
        }

        boolean react(long tick, boolean added) {
            if (!added && tick < nextEffect) return false;
            nextEffect = tick + 8;
            return true;
        }

        int nextLine() {
            int current = line;
            line = (line + 1) % LINES;
            return current;
        }
    }
}
