package com.example.chunkforwardwind;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.jspecify.annotations.NonNull;
import oshi.util.tuples.Pair;

import java.util.HashMap;
import java.util.Map;
import java.util.Vector;
import java.util.stream.Collectors;

import static net.minecraft.world.level.gamerules.GameRules.RANDOM_TICK_SPEED;

public class ChunkForwardWindHandler implements ServerChunkEvents.Load, ServerChunkEvents.Unload, ServerTickEvents.EndLevelTick {
    HashMap<ResourceKey<Level>, HashMap<Long, Long>> unloadTimeRegistry;
    HashMap<ResourceKey<Level>, HashMap<Long, Integer>> scheduledWindTicks;
    int AVG_TICKS_BATCh = 15;
    long CHUNKS_WIND_FOR_ONE_TICK = 15;

    public ChunkForwardWindHandler() {
        this.unloadTimeRegistry = new HashMap<>();
        this.scheduledWindTicks = new HashMap<>();

    }

    @Override
    public void onChunkLoad(@NonNull ServerLevel level, @NonNull LevelChunk chunk, boolean generated) {
        if (generated) {
            return;
        }

        ChunkPos chunkPos = chunk.getPos();
        long key = chunkPos.pack();
        var levelRegistry = this.unloadTimeRegistry.get(level.dimension());
        Long wasUnloadAt;
        if (levelRegistry == null) {
            return;
        } else {
            wasUnloadAt = levelRegistry.get(key);
            if (wasUnloadAt == null) {
                return;
            }
        }

        int randomTickSpeed = level.getGameRules().get(RANDOM_TICK_SPEED);
        long currentTime = level.getDefaultClockTime();
        long ticksPassed = currentTime - wasUnloadAt;
        // 16 * 16 * 16 = 4096 blocks in section
        long averageTicksPerBlock = (ticksPassed / 4096) * randomTickSpeed;
        if (averageTicksPerBlock == 0) {
            return;
        }

        if (!this.scheduledWindTicks.containsKey(level.dimension())) {
            this.scheduledWindTicks.put(level.dimension(), new HashMap<>());
        }
        this.scheduledWindTicks.get(level.dimension()).put(key, (int) averageTicksPerBlock);
    }

    @Override
    public void onChunkUnload(ServerLevel level, LevelChunk chunk) {
        long key = chunk.getPos().pack();
        if (!this.unloadTimeRegistry.containsKey(level.dimension())) {
            this.unloadTimeRegistry.put(level.dimension(), new HashMap<>());
        }
        this.unloadTimeRegistry.get(level.dimension()).put(key, level.getDefaultClockTime());

        if (this.scheduledWindTicks.containsKey(level.dimension())) {
            this.scheduledWindTicks.get(level.dimension()).remove(key);
        }
    }


    @Override
    public void onEndTick(ServerLevel level) {
        if (this.scheduledWindTicks.containsKey(level.dimension())) {
            HashMap<Long, Integer> scheduledForLevel = this.scheduledWindTicks.get(level.dimension());

            HashMap<Long, Integer> copy = scheduledForLevel.entrySet().stream()
                    .limit(CHUNKS_WIND_FOR_ONE_TICK)
                    .collect(
                            Collectors.toMap(
                                Map.Entry::getKey,
                                Map.Entry::getValue,
                                (prev, next) -> next,
                                HashMap::new
                            )
                    );

            for (Map.Entry<Long, Integer> e : copy.entrySet()) {
                int shouldBeTicked;
                ChunkPos chunkPos = ChunkPos.unpack(e.getKey());
                // decrease
                if (e.getValue() <= AVG_TICKS_BATCh) {
                    shouldBeTicked = e.getValue();
                    scheduledForLevel.remove(e.getKey());
                } else {
                    shouldBeTicked = AVG_TICKS_BATCh;
                    scheduledForLevel.put(e.getKey(), e.getValue() - shouldBeTicked);
                }

                LevelChunk chunk = level.getChunk(chunkPos.x(), chunkPos.z());
                this.forwardWindChunkTicks(level, chunk, shouldBeTicked);
            }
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
