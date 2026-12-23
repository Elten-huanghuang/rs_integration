package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Nameable;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** 共用玩偶名称存档；只有带 LAUGHING 属性的晃晃玩偶接入笑声和粒子。 */
public class DollBlockEntity extends BlockEntity implements Nameable {

    /** 对应 huang_love_laugh.ogg（约 4.00 秒 = 80 ticks）。 */
    public static final int LAUGH_DURATION_TICKS = 80;
    public static final int EVENT_START_LAUGH = 1;
    public static final int GOOSE_FIRST_FEED = 1;
    public static final int GOOSE_REPEAT_FEED = 2;
    public static final int GOOSE_PET = 3;

    /** 笑声传染扫描范围与合唱限制，避免多只玩偶同时爆音或无限循环。 */
    public static final int CONTAGION_HORIZONTAL_RADIUS = 5;
    public static final int CONTAGION_VERTICAL_RADIUS = 2;
    public static final int MAX_CONTAGION_DEPTH = 4;
    public static final int MAX_NEIGHBORS_PER_SPREAD = 8;
    private static final int SPREAD_TRIGGER_ELAPSED_TICKS = 6;
    private static final String CUSTOM_NAME_TAG = "CustomName";

    @Nullable
    private Component customName;

    private int laughRemainingTicks;
    private int laughDepth;
    private boolean spreadTriggered;
    private int pendingLaughDelayTicks;
    private int pendingLaughDepth;

    private long clientLaughStartTick = -1L;
    private int clientLaughDuration = LAUGH_DURATION_TICKS;
    private int clientGooseReaction;
    private long clientGooseStartTick = -1L;
    @Nullable private ResourceLocation clientGooseFedType;

    // 仅由客户端方块事件更新，动画结束后按时间自然回到静止，不持久化或单独 tick。
    private int lovinReaction;
    private long lovinStart = -1;

    void startLovinReaction(int reaction, long tick) {
        lovinReaction = reaction;
        lovinStart = tick;
    }

    public int lovinReaction() {
        return lovinReaction;
    }

    public float lovinElapsed(float partialTick) {
        return level == null || lovinStart < 0 ? -1 : level.getGameTime() - lovinStart + partialTick;
    }

    public DollBlockEntity(BlockPos pos, BlockState state) {
        this(DollBlockState.blockEntityType(), pos, state);
    }

    DollBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    public void setCustomName(@Nullable Component name) {
        this.customName = name;
        setChanged();
    }

    @Override
    public Component getName() {
        return customName != null ? customName : getBlockState().getBlock().getName();
    }

    @Nullable
    @Override
    public Component getCustomName() {
        return customName;
    }

    @Override
    protected void saveAdditional(CompoundTag tag) {
        super.saveAdditional(tag);
        if (customName != null) {
            tag.putString(CUSTOM_NAME_TAG, Component.Serializer.toJson(customName));
        }
    }

    @Override
    public void load(CompoundTag tag) {
        super.load(tag);
        if (tag.contains(CUSTOM_NAME_TAG, Tag.TAG_STRING)) {
            customName = Component.Serializer.fromJson(tag.getString(CUSTOM_NAME_TAG));
        } else {
            customName = null;
        }
    }

    @Override
    public CompoundTag getUpdateTag() {
        return saveWithoutMetadata();
    }

    @Nullable
    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public AABB getRenderBoundingBox() {
        BlockState state = getBlockState();
        if (state.hasProperty(DollBlockState.STYLE) && state.getValue(DollBlockState.STYLE) == DollDisplayStyle.BIG) {
            // 2x2x2 巨型玩偶放大超出单格，扩大视锥包围盒避免视角边缘闪烁消失。
            return new AABB(worldPosition).inflate(1.0, 1.5, 1.0);
        }
        return super.getRenderBoundingBox();
    }

    /** 临时动作只保留在客户端，时长由各款对应的动作数据决定。 */
    public void startGooseReaction(int reaction, @Nullable ResourceLocation fedType) {
        if (level == null || !level.isClientSide || !(getBlockState().getBlock() instanceof GooseDollBlock)) return;
        clientGooseReaction = reaction;
        clientGooseFedType = fedType;
        clientGooseStartTick = level.getGameTime();
    }

    public int gooseReaction() { return clientGooseReaction; }
    @Nullable public ResourceLocation gooseFedType() { return clientGooseFedType; }

    public float gooseElapsed(float partialTick) {
        return level == null || clientGooseStartTick < 0 ? -1F
                : level.getGameTime() - clientGooseStartTick + partialTick;
    }

    /** 服务端由玩家直接触发一次完整的弯腰捧腹大笑周期，大笑期间拒绝重复叠加。 */
    public boolean startLaughing(Level level, BlockPos pos, BlockState state) {
        return startLaughingInternal(level, pos, state, 0);
    }

    private boolean startLaughingInternal(Level level, BlockPos pos, BlockState state, int depth) {
        if (!state.hasProperty(DollBlockState.LAUGHING) || level.isClientSide
                || laughRemainingTicks > 0 || state.getValue(DollBlockState.LAUGHING)) {
            return false;
        }
        pendingLaughDelayTicks = 0;
        pendingLaughDepth = 0;
        laughRemainingTicks = LAUGH_DURATION_TICKS;
        laughDepth = depth;
        spreadTriggered = false;
        setChanged();

        level.setBlock(pos, state.setValue(DollBlockState.LAUGHING, true), Block.UPDATE_ALL);
        level.blockEvent(pos, state.getBlock(), EVENT_START_LAUGH, LAUGH_DURATION_TICKS);

        float pitch = depth == 0 ? 1.0F : computeContagionPitch(level.random);
        float volume = computeLaughVolume(depth);
        level.playSound(null, pos, DollBlockState.laughSound(), SoundSource.BLOCKS, volume, pitch);
        return true;
    }

    /** 预约一次被邻居感染的延迟大笑，若当前已在笑或已排队则忽略。 */
    public boolean scheduleContagiousLaugh(BlockState state, int delayTicks, int nextDepth) {
        if (!state.hasProperty(DollBlockState.LAUGHING) || nextDepth <= 0 || nextDepth > MAX_CONTAGION_DEPTH) {
            return false;
        }
        if (laughRemainingTicks > 0 || pendingLaughDelayTicks > 0 || state.getValue(DollBlockState.LAUGHING)) {
            return false;
        }
        pendingLaughDelayTicks = Math.max(1, delayTicks);
        pendingLaughDepth = nextDepth;
        return true;
    }

    public int getLaughRemainingTicks() {
        return laughRemainingTicks;
    }

    public int getPendingLaughDelayTicks() {
        return pendingLaughDelayTicks;
    }

    /** 按距离计算被传染起笑的错峰延迟，形成波纹状多米诺合唱效果。 */
    static int computeContagionDelayTicks(double distance, RandomSource random) {
        int distanceDelay = (int) Math.round(Math.max(0.0, distance) * 2.0);
        return 4 + distanceDelay + random.nextInt(5);
    }

    /** 被传染玩偶的音高在 0.90~1.12 之间随机微偏，营造合唱层次并防同频刺耳。 */
    static float computeContagionPitch(RandomSource random) {
        return 0.90F + random.nextFloat() * 0.22F;
    }

    /** 随传染跳数略微衰减音量，保证多只合唱自然柔和。 */
    static float computeLaughVolume(int depth) {
        if (depth <= 0) {
            return 1.0F;
        }
        return Math.max(0.65F, 0.90F - 0.06F * depth);
    }

    /** 返回当前大笑已持续的连续 tick 数（含帧间插值），未大笑时返回 -1。 */
    public float getClientLaughElapsedTicks(float partialTick) {
        if (level == null || !getBlockState().getOptionalValue(DollBlockState.LAUGHING).orElse(false)) {
            return -1.0F;
        }
        if (clientLaughStartTick < 0L) {
            clientLaughStartTick = level.getGameTime();
        }
        float elapsed = (float) (level.getGameTime() - clientLaughStartTick) + partialTick;
        return Math.max(0.0F, Math.min(elapsed, clientLaughDuration));
    }

    public int getClientLaughDuration() {
        return clientLaughDuration;
    }

    @Override
    public boolean triggerEvent(int id, int param) {
        if (id == EVENT_START_LAUGH && getBlockState().hasProperty(DollBlockState.LAUGHING)) {
            if (level != null && level.isClientSide) {
                clientLaughStartTick = level.getGameTime();
                clientLaughDuration = param > 0 ? param : LAUGH_DURATION_TICKS;
                spawnBurstParticles(level, worldPosition, getBlockState());
            }
            return true;
        }
        return super.triggerEvent(id, param);
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, DollBlockEntity entity) {
        if (entity.laughRemainingTicks > 0) {
            entity.laughRemainingTicks--;
            int elapsed = LAUGH_DURATION_TICKS - entity.laughRemainingTicks;
            if (!entity.spreadTriggered
                    && elapsed >= SPREAD_TRIGGER_ELAPSED_TICKS
                    && entity.laughDepth < MAX_CONTAGION_DEPTH) {
                entity.spreadTriggered = true;
                spreadLaughToNeighbors(level, pos, entity.laughDepth + 1);
            }
            if (entity.laughRemainingTicks == 0 && state.getValue(DollBlockState.LAUGHING)) {
                level.setBlock(pos, state.setValue(DollBlockState.LAUGHING, false), Block.UPDATE_ALL);
            }
            return;
        }

        if (entity.pendingLaughDelayTicks > 0) {
            entity.pendingLaughDelayTicks--;
            if (entity.pendingLaughDelayTicks == 0) {
                int depth = entity.pendingLaughDepth;
                entity.pendingLaughDepth = 0;
                entity.startLaughingInternal(level, pos, state, depth);
            }
            return;
        }

        if (state.getValue(DollBlockState.LAUGHING)) {
            // 存档重载后若处于残留的笑姿状态，自动恢复为静止状态。
            level.setBlock(pos, state.setValue(DollBlockState.LAUGHING, false), Block.UPDATE_ALL);
        }
    }

    private static void spreadLaughToNeighbors(Level level, BlockPos origin, int nextDepth) {
        List<NeighborDoll> candidates = new ArrayList<>();
        double maxDistSq = CONTAGION_HORIZONTAL_RADIUS * CONTAGION_HORIZONTAL_RADIUS;
        BlockPos min = origin.offset(-CONTAGION_HORIZONTAL_RADIUS, -CONTAGION_VERTICAL_RADIUS, -CONTAGION_HORIZONTAL_RADIUS);
        BlockPos max = origin.offset(CONTAGION_HORIZONTAL_RADIUS, CONTAGION_VERTICAL_RADIUS, CONTAGION_HORIZONTAL_RADIUS);

        for (BlockPos cursor : BlockPos.betweenClosed(min, max)) {
            if (cursor.equals(origin) || !level.isLoaded(cursor)) {
                continue;
            }
            double distSq = origin.distSqr(cursor);
            if (distSq > maxDistSq) {
                continue;
            }
            BlockState neighborState = level.getBlockState(cursor);
            if (!neighborState.hasProperty(DollBlockState.LAUGHING) || neighborState.getValue(DollBlockState.LAUGHING)) {
                continue;
            }
            BlockEntity neighborEntity = level.getBlockEntity(cursor);
            if (neighborEntity instanceof DollBlockEntity neighborDoll
                    && neighborDoll.laughRemainingTicks == 0
                    && neighborDoll.pendingLaughDelayTicks == 0) {
                candidates.add(new NeighborDoll(neighborDoll, neighborState, Math.sqrt(distSq)));
            }
        }

        candidates.sort(Comparator.comparingDouble(NeighborDoll::distance));
        int limit = Math.min(candidates.size(), MAX_NEIGHBORS_PER_SPREAD);
        for (int i = 0; i < limit; i++) {
            NeighborDoll target = candidates.get(i);
            int delay = computeContagionDelayTicks(target.distance(), level.random);
            target.entity().scheduleContagiousLaugh(target.state(), delay, nextDepth);
        }
    }

    private record NeighborDoll(DollBlockEntity entity, BlockState state, double distance) {}

    public static void clientTick(Level level, BlockPos pos, BlockState state, DollBlockEntity entity) {
        if (!state.getValue(DollBlockState.LAUGHING)) {
            entity.clientLaughStartTick = -1L;
            return;
        }
        if (entity.clientLaughStartTick < 0L) {
            entity.clientLaughStartTick = level.getGameTime();
        }
        long elapsed = level.getGameTime() - entity.clientLaughStartTick;
        if (elapsed >= 4L && elapsed <= entity.clientLaughDuration - 8L && elapsed % 6L == 0L) {
            spawnLaughParticle(level, pos, state, level.random);
        }
    }

    private static void spawnBurstParticles(Level level, BlockPos pos, BlockState state) {
        RandomSource random = level.random;
        for (int i = 0; i < 3; i++) {
            spawnLaughParticle(level, pos, state, random);
        }
    }

    private static void spawnLaughParticle(Level level, BlockPos pos, BlockState state, RandomSource random) {
        Direction facing = state.getValue(DollBlockState.FACING);
        DollDisplayStyle style = state.hasProperty(DollBlockState.STYLE)
                ? state.getValue(DollBlockState.STYLE) : DollDisplayStyle.NORMAL;
        float scale = style.scale();
        double x = pos.getX() + 0.5 + facing.getStepX() * 0.12 * scale + (random.nextDouble() - 0.5) * 0.45 * scale;
        double y = pos.getY() + 0.78 * scale + random.nextDouble() * 0.25 * scale;
        double z = pos.getZ() + 0.5 + facing.getStepZ() * 0.12 * scale + (random.nextDouble() - 0.5) * 0.45 * scale;
        if (random.nextInt(3) == 0) {
            level.addParticle(ParticleTypes.HEART, x, y, z, 0.0, 0.04, 0.0);
        } else {
            double noteColor = random.nextInt(24) / 24.0;
            level.addParticle(ParticleTypes.NOTE, x, y, z, noteColor, 0.0, 0.0);
        }
    }
}
