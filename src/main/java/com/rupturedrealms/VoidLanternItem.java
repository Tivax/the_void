package com.rupturedrealms;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

/** Right-click (while held) on the player you're looking at to banish them; sneak + right-click pardons a banished player. */
public class VoidLanternItem extends Item {
    private static final int COOLDOWN_TICKS = 20 * 3;

    public VoidLanternItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        if (level instanceof ServerLevel serverLevel && player instanceof ServerPlayer sp) {
            boolean done = sp.isShiftKeyDown() ? Banishment.tryPardon(serverLevel, sp) : Banishment.tryBanish(serverLevel, sp);
            if (done) {
                ItemStack stack = player.getItemInHand(hand);
                player.getCooldowns().addCooldown(stack, COOLDOWN_TICKS);
                return InteractionResult.SUCCESS;
            }
            return InteractionResult.FAIL;
        }
        return InteractionResult.SUCCESS;
    }
}
