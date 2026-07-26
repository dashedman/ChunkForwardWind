package com.example.chunkforwardwind;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.gamerules.GameRules;
import org.jspecify.annotations.NonNull;
import oshi.util.tuples.Triplet;

import java.util.*;


public class ChunkForwardWindHandler implements ServerChunkEvents.Load, ServerChunkEvents.Unload, ServerChunkEvents.FullChunkStatusChange, ServerTickEvents.EndLevelTick {
    HashMap<ResourceKey<Level>, HashMap<ChunkPos, Long>> unloadTimeRegistry;
    HashMap<ResourceKey<Level>, PriorityQueue<Triplet<ChunkPos, Integer, Integer>>> scheduledWindTicks;
    HashMap<ResourceKey<Level>, HashMap<SectionPos, ArrayList<BlockPos>>> tickingBlocksBySection;

    final int AVG_TICKS_BATCh = 1;
    final long CHUNKS_WIND_FOR_ONE_TICK = 10;

    public ChunkForwardWindHandler() {
        this.unloadTimeRegistry = new HashMap<>();
        this.scheduledWindTicks = new HashMap<>();
        this.tickingBlocksBySection = new HashMap<>();
    }

    @Override
    public void onChunkLoad(@NonNull ServerLevel level, @NonNull LevelChunk chunk, boolean generated) {
        if (generated) {
            return;
        }

        ChunkPos chunkPos = chunk.getPos();

        var levelRegistry = this.unloadTimeRegistry.get(level.dimension());
        Long wasUnloadAt;
        if (levelRegistry == null) {
            return;
        } else {
            wasUnloadAt = levelRegistry.remove(chunkPos);
            if (wasUnloadAt == null) {
                return;
            }
        }

        int randomTickSpeed = level.getGameRules().get(GameRules.RANDOM_TICK_SPEED);
        long currentTime = level.getDefaultClockTime();
        long ticksPassed = currentTime - wasUnloadAt;
        // 16 * 16 * 16 = 4096 blocks in section
        long averageTicksPerBlock = (ticksPassed / 4096) * randomTickSpeed;
        if (averageTicksPerBlock == 0) {
            return;
        }

        // get nearest player to chunk
        Optional<Integer> player_dist_opt = level.players().stream()
                // get distances to chunk
                .map(
                        p -> Math.max(Math.abs(p.getBlockX() / 16 - chunkPos.x()), Math.abs(p.getBlockZ() / 16 - chunkPos.z()))
                )
                // filter force loaded chunks
                .filter(player_dist -> player_dist < 16)
                // get nearest distance
                .min(Comparator.comparing(player_dist -> player_dist));
        if (player_dist_opt.isEmpty()) {
            return;
        }

        if (!this.scheduledWindTicks.containsKey(level.dimension())) {
            this.scheduledWindTicks.put(level.dimension(), new PriorityQueue<>(
                    // compare distances to chunk holder, first nearest
                    Comparator.comparing(Triplet::getC)
            ));
        }
        this.scheduledWindTicks.get(level.dimension()).add(
                new Triplet<>(chunkPos, (int) averageTicksPerBlock, player_dist_opt.get())
        );
    }

    @Override
    public void onChunkUnload(ServerLevel level, @NonNull LevelChunk chunk) {
        if (!this.unloadTimeRegistry.containsKey(level.dimension())) {
            this.unloadTimeRegistry.put(level.dimension(), new HashMap<>());
        }
        this.unloadTimeRegistry.get(level.dimension()).put(chunk.getPos(), level.getDefaultClockTime());
    }


    @Override
    public void onEndTick(ServerLevel level) {
        if (this.scheduledWindTicks.containsKey(level.dimension())) {
            PriorityQueue<Triplet<ChunkPos, Integer, Integer>> scheduledForLevel = this.scheduledWindTicks.get(level.dimension());
            if (scheduledForLevel.isEmpty()) {
                return;
            }
            HashMap<ChunkPos, Long> unloadedAt = this.unloadTimeRegistry.get(level.dimension());

            ArrayList<Triplet<ChunkPos, Integer, Integer>> toReschedule = new ArrayList<>((int) CHUNKS_WIND_FOR_ONE_TICK);

            int processedSchedules = 0;
            while (processedSchedules < CHUNKS_WIND_FOR_ONE_TICK && !scheduledForLevel.isEmpty()) {
                Triplet<ChunkPos, Integer, Integer> schedule = scheduledForLevel.remove();

                ChunkPos chunkPos = schedule.getA();
                LevelChunk chunk = level.getChunk(chunkPos.x(), chunkPos.z());

                if (unloadedAt != null && unloadedAt.containsKey(chunkPos)) {
                    // if chunk in unloaded - ignore
                    this.clearTickingBlocksForChunk(level, chunk);
                    continue;
                }
                processedSchedules++;

                this.forwardWindChunkTicks(level, chunk);

                if (schedule.getB() > 1) {
                    toReschedule.add(new Triplet<>(
                            schedule.getA(),
                            schedule.getB() - 1,
                            schedule.getC()
                    ));
                } else {
                    // was last schedule
                    // clean
                    this.clearTickingBlocksForChunk(level, chunk);
                }
            }

            scheduledForLevel.addAll(toReschedule);
        }
    }

    void forwardWindChunkTicks(ServerLevel level, LevelChunk chunk) {
        ChunkPos chunkPos = chunk.getPos();
        RandomSource randomSource = level.getRandom();

        LevelChunkSection[] sections = chunk.getSections();
        HashSet<BlockPos> visitedBlocks = new HashSet<>();

        for (int sectionIndex = 0; sectionIndex < sections.length; ++sectionIndex) {
            LevelChunkSection section = sections[sectionIndex];

            if (section.isRandomlyTickingBlocks()) {
                int sectionY = chunk.getSectionYFromSectionIndex(sectionIndex);
                ArrayList<BlockPos> tickingBlocks =
                        this.getTickingBlocksForSection(level, SectionPos.of(chunkPos, sectionY));
                for (int tbi = 0; tbi < tickingBlocks.size(); tbi++) {
                    BlockPos blockPos = tickingBlocks.get(tbi);
                    visitedBlocks.add(blockPos);

                    BlockState state = section.getBlockState(blockPos.getX() & 15, blockPos.getY() & 15, blockPos.getZ() & 15);
                    // DO TICK
                    state.randomTick(level, blockPos, randomSource);
                    // check for changes around block
                    BlockPos[] blocksToCheck = {
                            blockPos.above(),
                            blockPos.below(),
                            blockPos.east(),
                            blockPos.west(),
                            blockPos.north(),
                            blockPos.south()
                    };

                    for (BlockPos blockCheckPos : blocksToCheck) {
                        if (visitedBlocks.contains(blockCheckPos)) {
                            continue;
                        }
                        visitedBlocks.add(blockCheckPos);

                        BlockState blockCheckState = level.getBlockState(blockCheckPos);
                        if (blockCheckState.isRandomlyTicking()) {
                            this.addTickingBlock(level, blockCheckPos, blockCheckState);
                        }
                    }
                }
            }
        }
    }

    ArrayList<BlockPos> getTickingBlocksForSection(ServerLevel level, SectionPos sectionPos) {
        if (!this.tickingBlocksBySection.containsKey(level.dimension())) {
            this.tickingBlocksBySection.put(level.dimension(), new HashMap<>());
        }

        HashMap<SectionPos, ArrayList<BlockPos>> tickingBlocksBySectionOnLevel =
                this.tickingBlocksBySection.get(level.dimension());

        if (!tickingBlocksBySectionOnLevel.containsKey(sectionPos)) {
            // fill new
            int sectionIndex = level.getSectionIndexFromSectionY(sectionPos.y());
            LevelChunkSection section = level.getChunk(sectionPos.x(), sectionPos.z()).getSection(sectionIndex);

            ArrayList<BlockPos> tickingBlocks = this.collectTickingBlocksFromSection(section, sectionPos);
            tickingBlocksBySectionOnLevel.put(sectionPos, tickingBlocks);
        }
        return tickingBlocksBySectionOnLevel.get(sectionPos);
    }

    void clearTickingBlocksForChunk(ServerLevel level, LevelChunk chunk) {
        if (!this.tickingBlocksBySection.containsKey(level.dimension())) {
            return;
        }

        HashMap<SectionPos, ArrayList<BlockPos>> tickingBlocksBySectionOnLevel =
                this.tickingBlocksBySection.get(level.dimension());

        ChunkPos chunkPos = chunk.getPos();
        int sectionsSize = chunk.getSections().length;
        for (int sectionIndex = 0; sectionIndex < sectionsSize; sectionIndex++) {
            int sectionY = level.getSectionYFromSectionIndex(sectionIndex);
            SectionPos sectionPos = SectionPos.of(chunkPos, sectionY);
            tickingBlocksBySectionOnLevel.remove(sectionPos);
        }
    }

    void addTickingBlock(ServerLevel level, BlockPos blockPos, BlockState blockState) {
        if (!this.tickingBlocksBySection.containsKey(level.dimension())) {
            return;
        }

        HashMap<SectionPos, ArrayList<BlockPos>> tickingBlocksBySectionOnLevel =
                this.tickingBlocksBySection.get(level.dimension());

        SectionPos sectionPos = SectionPos.of(blockPos);
        if (tickingBlocksBySectionOnLevel.containsKey(sectionPos)) {
            tickingBlocksBySectionOnLevel.get(sectionPos).add(blockPos);
        }
    }

    ArrayList<BlockPos> collectTickingBlocksFromSection(LevelChunkSection section, SectionPos sectionPos) {
        ArrayList<BlockPos> tickingBlocks = new ArrayList<>();

        BlockPos minBlockPos = new BlockPos(
                sectionPos.minBlockX(),
                sectionPos.minBlockY(),
                sectionPos.minBlockZ()
        );

        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    BlockState blockState = section.getBlockState(x, y, z);
                    if (blockState.isRandomlyTicking()) {
                        BlockPos blockPos = new BlockPos(
                                minBlockPos.getX() + x,
                                minBlockPos.getY() + y,
                                minBlockPos.getZ() + z
                        );
                        tickingBlocks.add(blockPos);
                    }
                }
            }
        }
        return tickingBlocks;
    }

    @Override
    public void onFullChunkStatusChange(@NonNull ServerLevel level, @NonNull LevelChunk chunk, @NonNull FullChunkStatus oldChunkStatus, @NonNull FullChunkStatus newChunkStatus) {
        if (newChunkStatus == FullChunkStatus.ENTITY_TICKING) {
            this.onChunkLoad(level, chunk, false);
        } else if (oldChunkStatus == FullChunkStatus.ENTITY_TICKING) {
            this.onChunkUnload(level, chunk);
        }
    }
}
