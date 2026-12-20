package com.dtteam.dynamictrees.tree;

import com.dtteam.dynamictrees.DynamicTrees;
import com.dtteam.dynamictrees.block.leaves.DynamicLeavesBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;

/**
 * Removes the leaves of a freshly generated chunk that cannot survive, before players see them.
 *
 * <p>Trees are placed before light exists, so world generation skips the light check and neighbouring trees shade
 * each other too much. Random ticks would then remove those leaves one by one for minutes, and every removal makes
 * the clients rebuild a chunk section.</p>
 */
public final class NewChunkLeafSettler {

    private static final int SECTION_SIZE = 16;

    /** No further chunk is started in a tick after this time. A dense forest chunk takes about 1 to 10 ms. */
    private static final long TICK_BUDGET_NANOS = 5_000_000L;

    /** New chunks per dimension that still wait for their neighbours. Only touched on the server thread. */
    private static final Map<ResourceKey<Level>, LinkedHashSet<Long>> QUEUES = new HashMap<>();

    private NewChunkLeafSettler() {
    }

    public static void enqueue(ServerLevel level, ChunkPos chunkPos) {
        QUEUES.computeIfAbsent(level.dimension(), key -> new LinkedHashSet<>()).add(chunkPos.pack());
    }

    public static void unload(Level level) {
        QUEUES.remove(level.dimension());
    }

    /** Call at the start of a level tick: chunks are sent to players at its end. */
    public static void process(Level level) {
        final LinkedHashSet<Long> queue = QUEUES.get(level.dimension());
        if (queue == null || queue.isEmpty() || !(level instanceof ServerLevel serverLevel)) {
            return;
        }

        final long start = System.nanoTime();
        while (System.nanoTime() - start < TICK_BUDGET_NANOS) {
            final LevelChunk chunk = nextReady(serverLevel, queue);
            if (chunk == null) {
                return;
            }
            settle(serverLevel, chunk);
        }
    }

    /** Takes the oldest chunk whose neighbours are all generated. Never loads or generates a chunk. */
    private static @Nullable LevelChunk nextReady(ServerLevel level, LinkedHashSet<Long> queue) {
        for (Iterator<Long> it = queue.iterator(); it.hasNext(); ) {
            final ChunkPos pos = ChunkPos.unpack(it.next());
            final LevelChunk chunk = level.getChunkSource().getChunkNow(pos.x(), pos.z());
            if (chunk == null) {
                it.remove(); // Unloaded while waiting. Its leaves fall back to random ticks.
            } else if (neighboursLoaded(level, pos)) {
                it.remove();
                return chunk;
            }
        }
        return null;
    }

    /** With all neighbours generated, no tree can reach into this chunk any more and its light is final. */
    private static boolean neighboursLoaded(ServerLevel level, ChunkPos pos) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (level.getChunkSource().getChunkNow(pos.x() + dx, pos.z() + dz) == null) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void settle(ServerLevel level, LevelChunk chunk) {
        final long start = System.nanoTime();
        final LevelChunkSection[] sections = chunk.getSections();
        final ArrayDeque<BlockPos> removed = new ArrayDeque<>();

        for (int index = 0; index < sections.length; index++) {
            final LevelChunkSection section = sections[index];
            if (section.hasOnlyAir() || !section.maybeHas(state -> state.getBlock() instanceof DynamicLeavesBlock)) {
                continue;
            }

            final int baseY = SectionPos.sectionToBlockCoord(chunk.getSectionYFromSectionIndex(index));
            for (int y = 0; y < SECTION_SIZE; y++) { // Bottom up, like smothering works.
                for (int z = 0; z < SECTION_SIZE; z++) {
                    for (int x = 0; x < SECTION_SIZE; x++) {
                        final BlockState state = section.getBlockState(x, y, z);
                        if (state.getBlock() instanceof DynamicLeavesBlock leaves) {
                            final BlockPos pos = chunk.getPos().getBlockAt(x, baseY + y, z);
                            if (leaves.removeIfInvalid(state, level, pos, level.getRandom())) {
                                removed.add(pos);
                            }
                        }
                    }
                }
            }
        }

        if (removed.isEmpty()) {
            return;
        }

        final int invalid = removed.size();
        final int dried = dryOut(level, removed);
        DynamicTrees.LOG.debug("Settled chunk {}: {} invalid leaves, {} dried out, {} us",
                chunk.getPos(), invalid, dried, (System.nanoTime() - start) / 1000);
    }

    /**
     * Passes the lost hydration on to the surrounding leaves.
     *
     * @return how many of them died
     */
    private static int dryOut(ServerLevel level, ArrayDeque<BlockPos> changed) {
        int dried = 0;
        while (!changed.isEmpty()) {
            final BlockPos pos = changed.remove();
            for (Direction dir : Direction.values()) {
                final BlockPos side = pos.relative(dir);
                final BlockState state = level.getBlockState(side);
                if (!(state.getBlock() instanceof DynamicLeavesBlock leaves)) {
                    continue;
                }
                // Follow only falling values: that always ends. Does nothing next to a chunk that is not loaded.
                final int hydro = leaves.updateHydro(level, side, state, true);
                if (hydro < state.getValue(BlockStateProperties.DISTANCE)) {
                    changed.add(side);
                    if (hydro == 0) {
                        dried++;
                    }
                }
            }
        }
        return dried;
    }

}
