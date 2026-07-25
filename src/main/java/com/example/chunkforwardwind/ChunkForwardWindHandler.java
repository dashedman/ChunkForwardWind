package com.example.chunkforwardwind;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import oshi.util.tuples.Pair;
import oshi.util.tuples.Triplet;

import java.util.*;


public class ChunkForwardWindHandler implements ServerChunkEvents.Load, ServerChunkEvents.Unload, ServerTickEvents.EndWorldTick {
    HashMap<ResourceKey<Level>, HashMap<Long, Long>> unloadTimeRegistry;
    HashMap<ResourceKey<Level>, PriorityQueue<Triplet<Long, Integer, Integer>>> scheduledWindTicks;
    int AVG_TICKS_BATCh = 15;
    long CHUNKS_WIND_FOR_ONE_TICK = 15;

    public ChunkForwardWindHandler() {
        this.unloadTimeRegistry = new HashMap<>();
        this.scheduledWindTicks = new HashMap<>();

    }

    @Override
    public void onChunkLoad(ServerLevel level, LevelChunk chunk) {
        ChunkPos chunkPos = chunk.getPos();
        long key = chunkPos.toLong();
        var levelRegistry = this.unloadTimeRegistry.get(level.dimension());
        Long wasUnloadAt;
        if (levelRegistry == null) {
            return;
        } else {
            wasUnloadAt = levelRegistry.remove(key);
            if (wasUnloadAt == null) {
                return;
            }
        }

        int randomTickSpeed = level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING);
        long currentTime = level.getDayTime();
        long ticksPassed = currentTime - wasUnloadAt;
        // 16 * 16 * 16 = 4096 blocks in section
        long averageTicksPerBlock = (ticksPassed / 4096) * randomTickSpeed;
        if (averageTicksPerBlock == 0) {
            return;
        }

        if (!this.scheduledWindTicks.containsKey(level.dimension())) {
            this.scheduledWindTicks.put(level.dimension(), new PriorityQueue<>(
                    // compare distances to chunk holder, first nearest
                    Comparator.comparing(Triplet::getC)
            ));
        }

        // get nearest player to chunk
        Optional<Integer> player_dist_opt = level.players().stream()
                // get distances to chunk
                .map(
                        p -> Math.max(Math.abs(p.getBlockX() / 16 - chunkPos.x), Math.abs(p.getBlockZ() / 16 - chunkPos.z))
                )
                // filter force loaded chunks
                .filter(player_dist -> player_dist < 16)
                // get nearest distance
                .min(Comparator.comparing(player_dist -> player_dist));
        if (player_dist_opt.isEmpty()) {
            return;
        }

        this.scheduledWindTicks.get(level.dimension()).add(
                new Triplet<>(key, (int) averageTicksPerBlock, player_dist_opt.get())
        );
    }

    @Override
    public void onChunkUnload(ServerLevel level, LevelChunk chunk) {
        long key = chunk.getPos().toLong();
        if (!this.unloadTimeRegistry.containsKey(level.dimension())) {
            this.unloadTimeRegistry.put(level.dimension(), new HashMap<>());
        }
        this.unloadTimeRegistry.get(level.dimension()).put(key, level.getDayTime());
    }


    @Override
    public void onEndTick(ServerLevel level) {
        if (this.scheduledWindTicks.containsKey(level.dimension())) {
            PriorityQueue<Triplet<Long, Integer, Integer>> scheduledForLevel = this.scheduledWindTicks.get(level.dimension());
            if (scheduledForLevel.isEmpty()) {
                return;
            }
            HashMap<Long, Long> unloadedAt = this.unloadTimeRegistry.get(level.dimension());

            Vector<Triplet<Long, Integer, Integer>> toReschedule = new Vector<>((int) CHUNKS_WIND_FOR_ONE_TICK);

            int processedSchedules = 0;
            while (processedSchedules < CHUNKS_WIND_FOR_ONE_TICK && !scheduledForLevel.isEmpty()) {
                Triplet<Long, Integer, Integer> schedule = scheduledForLevel.remove();
                if (unloadedAt != null && unloadedAt.containsKey(schedule.getA())) {
                    // if chunk in unloaded - ignore
                    continue;
                }
                processedSchedules++;

                int shouldBeTicked;
                ChunkPos chunkPos = new ChunkPos(schedule.getA());

                if (schedule.getB() <= AVG_TICKS_BATCh) {
                    // remove
                    shouldBeTicked = schedule.getB();
                } else {
                    // decrease and reschedule
                    shouldBeTicked = AVG_TICKS_BATCh;
                    toReschedule.add(new Triplet<>(
                            schedule.getA(),
                            schedule.getB() - shouldBeTicked,
                            schedule.getC()
                    ));
                }

                LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
                this.forwardWindChunkTicks(level, chunk, shouldBeTicked);
            }

            scheduledForLevel.addAll(toReschedule);
        }
    }

    void forwardWindChunkTicks(ServerLevel level, LevelChunk chunk, int shouldBeTicked) {
        ChunkPos chunkPos = chunk.getPos();
        RandomSource randomSource = level.getRandom();

        int minX = chunkPos.getMinBlockX();
        int minZ = chunkPos.getMinBlockZ();

        LevelChunkSection[] sections = chunk.getSections();

        for(int sectionIndex = 0; sectionIndex < sections.length; ++sectionIndex) {
            LevelChunkSection section = sections[sectionIndex];

            if (section.isRandomlyTickingBlocks()) {
                int sectionY = chunk.getSectionYFromSectionIndex(sectionIndex);
                int minYInSection = SectionPos.sectionToBlockCoord(sectionY);

                Vector<Pair<BlockPos, BlockState>> tickingBlocks = this.collectTickingBlocksFromSection(section, minX, minYInSection, minZ);

                for (Pair<BlockPos, BlockState> blockPosNSate : tickingBlocks) {
                    BlockPos pos = blockPosNSate.getA();
                    BlockState state = blockPosNSate.getB();
                    for (int i = 0; i < shouldBeTicked; i++) {
                        state.randomTick(level, pos, randomSource);
                    }
                }
            }
        }
    }

    Vector<Pair<BlockPos, BlockState>> collectTickingBlocksFromSection(LevelChunkSection section, int chunkMinBlockX, int minYInSection, int chunkMinBlockZ) {
        Vector<Pair<BlockPos, BlockState>> tickingBlocks = new Vector<>();

        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    BlockState blockState = section.getBlockState(x, y, z);
                    if (blockState.isRandomlyTicking()) {
                        BlockPos blockPos = new BlockPos(
                            chunkMinBlockX + x,
                            minYInSection + y,
                            chunkMinBlockZ + z
                        );
                        tickingBlocks.add(new Pair<>(blockPos, blockState));
                    }
                }
            }
        }
        return tickingBlocks;
    }
}
