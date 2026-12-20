package com.rupturedrealms;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;

/** config/ruptured_realms.json — edit this to place the hidden portal and the Void landing spot. */
public final class RRConfig {
    public static class Pos { public double x = 0.5, y = 1.0, z = 0.5; }
    /** Any two opposite corners; a banished player who walks into this box is returned. */
    public static class Box { public int x1 = -2, y1 = 0, z1 = 20, x2 = 2, y2 = 4, z2 = 24; }
    public static class Fallback { public String dimension = "minecraft:overworld"; public double x = 0.5, y = 100.0, z = 0.5; }

    /** TEST AID: shows white particles around the portal box to banished players. Set to false once your HQ portal is built. */
    public boolean showPortalParticles = true;

    public Pos voidSpawn = new Pos();
    public Box portal = new Box();
    /** Used only if a banished player has no saved "banished from" location. */
    public Fallback fallbackReturn = new Fallback();

    private static RRConfig instance = new RRConfig();
    public static RRConfig get() { return instance; }

    public static void load() {
        Path path = FabricLoader.getInstance().getConfigDir().resolve("ruptured_realms.json");
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        try {
            if (Files.exists(path)) {
                try (Reader r = Files.newBufferedReader(path)) {
                    RRConfig loaded = gson.fromJson(r, RRConfig.class);
                    if (loaded != null) {
                        if (loaded.voidSpawn == null) loaded.voidSpawn = new Pos();
                        if (loaded.portal == null) loaded.portal = new Box();
                        if (loaded.fallbackReturn == null) loaded.fallbackReturn = new Fallback();
                        instance = loaded;
                    }
                }
            } else {
                try (Writer w = Files.newBufferedWriter(path)) { gson.toJson(instance, w); }
            }
        } catch (Exception e) {
            System.err.println("[ruptured_realms] Could not read config, using defaults: " + e);
        }
    }
}
