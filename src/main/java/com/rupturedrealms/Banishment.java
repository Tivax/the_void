package com.rupturedrealms;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.core.particles.ParticleTypes;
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

import java.util.ArrayList;
import java.util.Set;

/**
 * Stage 1 rules:
 *  - Carrying the Void Lantern anywhere in the inventory: +20 max health (40 HP total).
 *  - Right-clicking a player with the lantern in hand banishes them to the Void.
 *  - Banished players keep their inventory, can't use ender pearls / chorus fruit, and are pulled back
 *    into the Void if they somehow leave it.
 *  - Walking into the hidden portal region (config) sends them back to where they were banished from.
 */
public final class Banishment {
    private static final String TAG_BANISHED = "rr_banished";
    private static final String TAG_FROM = "rr_from|";
    private static final Identifier HEALTH_ID = Identifier.fromNamespaceAndPath(RupturedRealmsMod.MOD_ID, "void_lantern_health");

    private static final double MAX_RANGE = 40.0;
    private static final double AIM_TOLERANCE = 1.3;
    // +20 HP (10 hearts) on top of the normal 20 HP base = 40 HP = 20 hearts total.
    // If your server script already changes base max health, adjust this number.
    private static final double LANTERN_BONUS_HEALTH = 20.0;
    private static long ticks = 0;

    private Banishment() {}

    // ---------------------------------------------------------------- state helpers
    public static boolean isBanished(Player p) { return p.getTags().contains(TAG_BANISHED); }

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

    // ---------------------------------------------------------------- banish
    public static boolean tryBanish(ServerLevel level, ServerPlayer banisher) {
        Vec3 eye = banisher.getEyePosition();
        Vec3 look = banisher.getLookAngle();
        ServerPlayer best = null;
        double bestDist = Double.MAX_VALUE;
        for (ServerPlayer other : level.players()) {
            if (other == banisher || !other.isAlive() || other.isSpectator() || isBanished(other)) continue;
            Vec3 to = other.getBoundingBox().getCenter().subtract(eye);
            double along = to.dot(look);
            if (along < 0 || along > MAX_RANGE) continue;
            if (to.subtract(look.scale(along)).length() > AIM_TOLERANCE) continue;
            if (!banisher.hasLineOfSight(other)) continue;
            if (along < bestDist) { bestDist = along; best = other; }
        }
        if (best == null) return false;

        MinecraftServer server = level.getServer();
        ServerLevel voidLevel = server.getLevel(RupturedRealmsMod.THE_VOID);
        if (voidLevel == null) {
            tell(banisher, "[Ruptured Realms] The Void dimension is not loaded (is the mod's data present?).");
            return false;
        }

        // remember where they came from, then flag them
        for (String t : new ArrayList<>(best.getTags())) if (t.startsWith(TAG_FROM)) best.removeTag(t);
        best.addTag(TAG_FROM + dimName(best.level().dimension()) + "|" + best.getX() + "|" + best.getY() + "|" + best.getZ());
        best.addTag(TAG_BANISHED);

        level.sendParticles(ParticleTypes.REVERSE_PORTAL, best.getX(), best.getY(1.0), best.getZ(), 60, 0.4, 0.9, 0.4, 0.2);
        level.playSound(null, best.getX(), best.getY(), best.getZ(), SoundEvents.WITHER_SPAWN, SoundSource.PLAYERS, 1.0f, 0.6f);

        RRConfig.Pos s = RRConfig.get().voidSpawn;
        teleport(best, voidLevel, s.x, s.y, s.z);
        tell(best, "You have been banished to the Void.");
        tell(banisher, "Banished " + best.getName().getString() + " to the Void.");
        return true;
    }

    // ---------------------------------------------------------------- return
    private static void returnFromVoid(MinecraftServer server, ServerPlayer p) {
        String from = null;
        for (String t : p.getTags()) if (t.startsWith(TAG_FROM)) { from = t; break; }

        ServerLevel target = null; double x = 0, y = 0, z = 0;
        if (from != null) {
            try {
                String[] parts = from.substring(TAG_FROM.length()).split("\\|");
                target = server.getLevel(ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, Identifier.parse(parts[0])));
                x = Double.parseDouble(parts[1]); y = Double.parseDouble(parts[2]); z = Double.parseDouble(parts[3]);
            } catch (Exception e) { target = null; }
        }
        if (target == null) {
            RRConfig.Fallback f = RRConfig.get().fallbackReturn;
            target = server.getLevel(ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, Identifier.parse(f.dimension)));
            x = f.x; y = f.y; z = f.z;
        }
        if (target == null) { tell(p, "[Ruptured Realms] Could not find a place to return you to; ask an admin."); return; }

        // clear the flags FIRST so the "pull them back" check doesn't fire
        p.removeTag(TAG_BANISHED);
        for (String t : new ArrayList<>(p.getTags())) if (t.startsWith(TAG_FROM)) p.removeTag(t);

        ServerLevel from0 = (ServerLevel) p.level();
        from0.sendParticles(ParticleTypes.REVERSE_PORTAL, p.getX(), p.getY(1.0), p.getZ(), 60, 0.4, 0.9, 0.4, 0.2);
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

    private static boolean inPortal(ServerPlayer p) {
        RRConfig.Box b = RRConfig.get().portal;
        double x = p.getX(), y = p.getY(), z = p.getZ();
        return x >= Math.min(b.x1, b.x2) && x < Math.max(b.x1, b.x2) + 1
            && y >= Math.min(b.y1, b.y2) && y < Math.max(b.y1, b.y2) + 1
            && z >= Math.min(b.z1, b.z2) && z < Math.max(b.z1, b.z2) + 1;
    }

    public static void register() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            ticks++;
            if (ticks % 20 == 0) {
                for (ServerPlayer p : server.getPlayerList().getPlayers()) updateHealth(p);
            }
            if (ticks % 5 == 0) {
                for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                    if (!isBanished(p) || !p.isAlive()) continue;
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
