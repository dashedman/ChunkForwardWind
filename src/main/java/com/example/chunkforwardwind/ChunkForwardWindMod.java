package com.example.chunkforwardwind;


import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


public class ChunkForwardWindMod implements ModInitializer {
    public static final String MOD_ID = "chunkforwardwind";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {

        ChunkForwardWindHandler handler = new ChunkForwardWindHandler();
//        ServerChunkEvents.CHUNK_LOAD.register(handler);
//        ServerChunkEvents.CHUNK_UNLOAD.register(handler);
        ServerChunkEvents.FULL_CHUNK_STATUS_CHANGE.register(handler);
        ServerTickEvents.END_LEVEL_TICK.register(handler);
        LOGGER.info("Loaded");
    }

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }
}
