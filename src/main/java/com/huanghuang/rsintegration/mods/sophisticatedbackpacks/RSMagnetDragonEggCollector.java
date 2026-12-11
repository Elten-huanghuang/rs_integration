package com.huanghuang.rsintegration.mods.sophisticatedbackpacks;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.level.BlockEvent;
import net.p3pp3rf1y.sophisticatedcore.upgrades.ContentsFilterLogic;

import java.util.function.Predicate;

/** 分批扫描原版龙蛋，通过权限检查后按原版掉落表生成物品。 */
public final class RSMagnetDragonEggCollector {
    private static final int SCAN_LIMIT = 512;
    private static final Predicate<BlockState> IS_DRAGON_EGG = state -> state.is(Blocks.DRAGON_EGG);
    private final Predicate<BlockEvent.BreakEvent> breakCanceled;
    private long cursor;

    public RSMagnetDragonEggCollector() {
        this(event -> MinecraftForge.EVENT_BUS.post(event));
    }

    RSMagnetDragonEggCollector(Predicate<BlockEvent.BreakEvent> breakCanceled) {
        this.breakCanceled = breakCanceled;
    }

    public void collect(ServerLevel level, BlockPos center, int radius, ServerPlayer player,
                        ContentsFilterLogic filter) {
        if (player.serverLevel() != level || player.isSpectator() || !player.mayBuild()
                || !filter.matchesFilter(new ItemStack(Items.DRAGON_EGG))
                || !level.getGameRules().getBoolean(GameRules.RULE_DOBLOCKDROPS)) return;

        int range = Math.max(0, radius);
        // 真实服务端先用 16x16x16 区块段调色板 O(1) 排除不含龙蛋的区域，零延迟且省去 512 次 getBlockState。
        ServerChunkCache chunkSource = level.getChunkSource();
        if (chunkSource != null && !anySectionMayHaveDragonEgg(level, chunkSource, center, range)) {
            return;
        }

        long width = 2L * range + 1;
        long volume = width * width * width;
        BlockPos.MutableBlockPos mutable = new BlockPos.MutableBlockPos();
        int cx = center.getX();
        int cy = center.getY();
        int cz = center.getZ();
        for (int checked = 0; checked < Math.min(SCAN_LIMIT, volume); checked++) {
            long index = cursor % volume;
            cursor = (index + 1) % volume;
            mutable.set(cx + offset(index % width), cy + offset((index / width) % width),
                    cz + offset(index / (width * width)));
            if (level.isOutsideBuildHeight(mutable) || !level.hasChunkAt(mutable)) continue;
            BlockState state = level.getBlockState(mutable);
            if (!state.is(Blocks.DRAGON_EGG)) continue;
            BlockPos pos = mutable.immutable();
            if (!level.mayInteract(player, pos)
                    || breakCanceled.test(new BlockEvent.BreakEvent(level, pos, state, player))
                    || level.getBlockState(pos) != state) continue;

            // 先确认方块已移除，再按原版战利品表掉落，且不调用手持工具的挖掘逻辑。
            if (!level.destroyBlock(pos, false, player)) continue;
            Block.dropResources(state, level, pos, null, player, ItemStack.EMPTY);
            return;
        }
    }

    private static boolean anySectionMayHaveDragonEgg(ServerLevel level, ServerChunkCache chunkSource,
                                                      BlockPos center, int range) {
        int minChunkX = SectionPos.blockToSectionCoord(center.getX() - range);
        int maxChunkX = SectionPos.blockToSectionCoord(center.getX() + range);
        int minChunkZ = SectionPos.blockToSectionCoord(center.getZ() - range);
        int maxChunkZ = SectionPos.blockToSectionCoord(center.getZ() + range);
        int minSecIdx = Math.max(0, level.getSectionIndex(center.getY() - range));
        int maxSecIdx = Math.min(level.getSectionsCount() - 1, level.getSectionIndex(center.getY() + range));
        if (minSecIdx > maxSecIdx) return false;
        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                LevelChunk chunk = chunkSource.getChunkNow(chunkX, chunkZ);
                if (chunk == null) continue;
                LevelChunkSection[] sections = chunk.getSections();
                int upper = Math.min(maxSecIdx, sections.length - 1);
                for (int secIdx = minSecIdx; secIdx <= upper; secIdx++) {
                    LevelChunkSection section = sections[secIdx];
                    if (section != null && !section.hasOnlyAir() && section.maybeHas(IS_DRAGON_EGG)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static int offset(long index) {
        return (int) ((index + 1) / 2) * (index % 2 == 0 ? -1 : 1);
    }
}
