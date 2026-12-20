package com.rupturedrealms;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Stage 1 rules:
 *  - Carrying the Void Lantern anywhere in the inventory: +20 max health (40 HP total).
 *  - Right-clicking a player with the lantern in hand banishes them to the Void.
 *  - Sneak + right-click a banished player with the lantern pardons them (sends them back).
 *  - Banished players keep their inventory, can't use ender pearls / chorus fruit, and are pulled back
 *    into the Void if they somehow leave it.
 *  - Walking into the hidden portal region (config) sends them back to where they were banished from.
 * Who is banished is saved in config/ruptured_realms_state.json, so it survives restarts.
 */
public final class Banishment {
    private static final Identifier HEALTH_ID = Identifier.fromNamespaceAndPath(RupturedRealmsMod.MOD_ID, "void_lantern_health");

    private static final double MAX_RANGE = 40.0;
    private static final double AIM_TOLERANCE = 1.3;
    // +20 HP (10 hearts) on top of the normal 20 HP base = 40 HP = 20 hearts total.
    // If your server script already changes base max health, adjust this number.
    private static final double LANTERN_BONUS_HEALTH = 20.0;
    private static long ticks = 0;

    /** Where a banished player was banished from. */
    public static class From { public String dim = "minecraft:overworld"; public double x, y, z; }
    private static final Map<UUID, From> BANISHED = new HashMap<>();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private Banishment() {}

    // ---------------------------------------------------------------- saved state
    private static Path stateFile() { return FabricLoader.getInstance().getConfigDir().resolve("ruptured_realms_state.json"); }

    private static void loadState() {
        try {
            Path p = stateFile();
            if (!Files.exists(p)) return;
            Type type = new TypeToken<Map<String, From>>() {}.getType();
            try (Reader r = Files.newBufferedReader(p)) {
                Map<String, From> raw = GSON.fromJson(r, type);
                if (raw == null) return;
                for (var e : raw.entrySet()) BANISHED.put(UUID.fromString(e.getKey()), e.getValue());
            }
        } catch (Exception e) {
            System.err.println("[ruptured_realms] Could not read banished list: " + e);
        }
    }

    private static void saveState() {
        try {
            Map<String, From> raw = new HashMap<>();
            for (var e : BANISHED.entrySet()) raw.put(e.getKey().toString(), e.getValue());
            try (Writer w = Files.newBufferedWriter(stateFile())) { GSON.toJson(raw, w); }
        } catch (Exception e) {
            System.err.println("[ruptured_realms] Could not save banished list: " + e);
        }
    }

    // ---------------------------------------------------------------- helpers
    public static boolean isBanished(Player p) { return BANISHED.containsKey(p.getUUID()); }

    private static String dimName(ResourceKey<Level> key) {
        // ResourceKey#toString looks like: ResourceKey[minecraft:dimension / minecraft:overworld]
        String s = key.toString();
        int i = s.lastIndexOf(" / ");
        return (i >= 0 && s.endsWith("]")) ? s.substring(i + 3, s.length() - 1) : s;
    }

    private static boolean inVoid(Player p) { return p.level().dimension().equals(RupturedRealmsMod.THE_VOID); }

    private static boolean hasLantern(Player p) {
        var inv = p.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (inv.getItem(i).is(RupturedRealmsMod.VOID_LANTERN)) return true;
        }
        return false;
    }

    private static void tell(ServerPlayer p, String msg) { p.sendSystemMessage(Component.literal(msg)); }

    private static void teleport(ServerPlayer p, ServerLevel level, double x, double y, double z) {
        p.teleportTo(level, x, y, z, Set.<Relative>of(), p.getYRot(), p.getXRot(), true);
        p.resetFallDistance();
    }

    /** The closest player you're looking at (within range, with line of sight) that passes the filter. */
    private static ServerPlayer findAimed(ServerLevel level, ServerPlayer looker, Predicate<ServerPlayer> filter) {
        Vec3 eye = looker.getEyePosition();
        Vec3 look = looker.getLookAngle();
        ServerPlayer best = null;
        double bestDist = Double.MAX_VALUE;
        for (ServerPlayer other : level.players()) {
            if (other == looker || !other.isAlive() || other.isSpectator() || !filter.test(other)) continue;
            Vec3 to = other.getBoundingBox().getCenter().subtract(eye);
            double along = to.dot(look);
            if (along < 0 || along > MAX_RANGE) continue;
            if (to.subtract(look.scale(along)).length() > AIM_TOLERANCE) continue;
            if (!looker.hasLineOfSight(other)) continue;
            if (along < bestDist) { bestDist = along; best = other; }
        }
        return best;
    }

    // ---------------------------------------------------------------- banish / pardon
    public static boolean tryBanish(ServerLevel level, ServerPlayer banisher) {
        ServerPlayer best = findAimed(level, banisher, p -> !isBanished(p));
        if (best == null) return false;

        MinecraftServer server = level.getServer();
        ServerLevel voidLevel = server.getLevel(RupturedRealmsMod.THE_VOID);
        if (voidLevel == null) {
            tell(banisher, "[Ruptured Realms] The Void dimension is not loaded (is the mod's data present?).");
            return false;
        }

        From from = new From();
        from.dim = dimName(best.level().dimension());
        from.x = best.getX(); from.y = best.getY(); from.z = best.getZ();
        BANISHED.put(best.getUUID(), from);
        saveState();

        level.sendParticles(ParticleTypes.REVERSE_PORTAL, best.getX(), best.getY(1.0), best.getZ(), 60, 0.4, 0.9, 0.4, 0.2);
        level.playSound(null, best.getX(), best.getY(), best.getZ(), SoundEvents.WITHER_SPAWN, SoundSource.PLAYERS, 1.0f, 0.6f);

        RRConfig.Pos s = RRConfig.get().voidSpawn;
        teleport(best, voidLevel, s.x, s.y, s.z);
        tell(best, "You have been banished to the Void.");
        tell(banisher, "Banished " + best.getName().getString() + " to the Void.");
        return true;
    }

    /** Sneak + right-click on a banished player (you must be able to see them). */
    public static boolean tryPardon(ServerLevel level, ServerPlayer pardoner) {
        ServerPlayer best = findAimed(level, pardoner, Banishment::isBanished);
        if (best == null) return false;
        returnFromVoid(level.getServer(), best);
        tell(pardoner, "Pardoned " + best.getName().getString() + ".");
        return true;
    }

    // ---------------------------------------------------------------- return
    private static void returnFromVoid(MinecraftServer server, ServerPlayer p) {
        From from = BANISHED.get(p.getUUID());

        ServerLevel target = null; double x = 0, y = 0, z = 0;
        if (from != null) {
            try {
                target = server.getLevel(ResourceKey.create(Registries.DIMENSION, Identifier.parse(from.dim)));
                x = from.x; y = from.y; z = from.z;
            } catch (Exception e) { target = null; }
        }
        if (target == null) {
            RRConfig.Fallback f = RRConfig.get().fallbackReturn;
            target = server.getLevel(ResourceKey.create(Registries.DIMENSION, Identifier.parse(f.dimension)));
            x = f.x; y = f.y; z = f.z;
        }
        if (target == null) { tell(p, "[Ruptured Realms] Could not find a place to return you to; ask an admin."); return; }

        // clear the flag FIRST so the "pull them back" check doesn't fire
        BANISHED.remove(p.getUUID());
        saveState();

        ServerLevel here = (ServerLevel) p.level();
        here.sendParticles(ParticleTypes.REVERSE_PORTAL, p.getX(), p.getY(1.0), p.getZ(), 60, 0.4, 0.9, 0.4, 0.2);
        teleport(p, target, x, y, z);
        tell(p, "You escaped the Void.");
    }

    // ---------------------------------------------------------------- per-tick upkeep
    private static void updateHealth(ServerPlayer p) {
        AttributeInstance inst = p.getAttribute(Attributes.MAX_HEALTH);
        if (inst == null) return;
        boolean has = hasLantern(p);
        boolean applied = inst.getModifier(HEALTH_ID) != null;
        if (has && !applied) {
            inst.addTransientModifier(new AttributeModifier(HEALTH_ID, LANTERN_BONUS_HEALTH, AttributeModifier.Operation.ADD_VALUE));
        } else if (!has && applied) {
            inst.removeModifier(HEALTH_ID);
        }
    }

    /** White particles along the portal box's corner columns and a ring at its base, for testing. */
    private static void showPortalMarker(ServerPlayer viewer) {
        if (!(viewer.level() instanceof ServerLevel level)) return;
        RRConfig.Box b = RRConfig.get().portal;
        double x0 = Math.min(b.x1, b.x2), x1 = Math.max(b.x1, b.x2) + 1;
        double y0 = Math.min(b.y1, b.y2), y1 = Math.max(b.y1, b.y2) + 1;
        double z0 = Math.min(b.z1, b.z2), z1 = Math.max(b.z1, b.z2) + 1;
        for (double y = y0; y <= y1; y += 1.0) {
            for (double[] c : new double[][] {{x0, z0}, {x1, z0}, {x0, z1}, {x1, z1}}) {
                level.sendParticles(ParticleTypes.END_ROD, c[0], y, c[1], 1, 0, 0, 0, 0);
            }
        }
        for (double x = x0; x <= x1; x += 1.0) {
            level.sendParticles(ParticleTypes.END_ROD, x, y0 + 0.1, z0, 1, 0, 0, 0, 0);
            level.sendParticles(ParticleTypes.END_ROD, x, y0 + 0.1, z1, 1, 0, 0, 0, 0);
        }
        for (double z = z0; z <= z1; z += 1.0) {
            level.sendParticles(ParticleTypes.END_ROD, x0, y0 + 0.1, z, 1, 0, 0, 0, 0);
            level.sendParticles(ParticleTypes.END_ROD, x1, y0 + 0.1, z, 1, 0, 0, 0, 0);
        }
    }

    private static boolean inPortal(ServerPlayer p) {
        RRConfig.Box b = RRConfig.get().portal;
        double x = p.getX(), y = p.getY(), z = p.getZ();
        return x >= Math.min(b.x1, b.x2) && x < Math.max(b.x1, b.x2) + 1
            && y >= Math.min(b.y1, b.y2) && y < Math.max(b.y1, b.y2) + 1
            && z >= Math.min(b.z1, b.z2) && z < Math.max(b.z1, b.z2) + 1;
    }

    public static void register() {
        loadState();

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            ticks++;
            if (ticks % 20 == 0) {
                for (ServerPlayer p : server.getPlayerList().getPlayers()) updateHealth(p);
            }
            if (ticks % 5 == 0) {
                for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                    if (!isBanished(p) || !p.isAlive()) continue;
                    if (ticks % 20 == 0 && RRConfig.get().showPortalParticles && inVoid(p)) showPortalMarker(p);
                    if (!inVoid(p)) {
                        // they left the Void (nether portal, respawn, join...): put them back
                        ServerLevel voidLevel = server.getLevel(RupturedRealmsMod.THE_VOID);
                        if (voidLevel != null) {
                            RRConfig.Pos s = RRConfig.get().voidSpawn;
                            teleport(p, voidLevel, s.x, s.y, s.z);
                            tell(p, "There is no leaving the Void that way.");
                        }
                    } else if (inPortal(p)) {
                        returnFromVoid(server, p);
                    }
                }
            }
        });

        // No ender pearls / chorus fruit while banished
        UseItemCallback.EVENT.register((player, world, hand) -> {
            if (isBanished(player)) {
                ItemStack s = player.getItemInHand(hand);
                if (s.is(Items.ENDER_PEARL) || s.is(Items.CHORUS_FRUIT)) return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });
    }
}
