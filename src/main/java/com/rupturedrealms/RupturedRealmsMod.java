package com.rupturedrealms;

import net.fabricmc.api.ModInitializer;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.Level;

import java.util.List;

public class RupturedRealmsMod implements ModInitializer {
    public static final String MOD_ID = "ruptured_realms";

    public static final ResourceKey<Item> LANTERN_KEY =
            ResourceKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath(MOD_ID, "void_lantern"));
    /** The Void dimension (defined in data/ruptured_realms/dimension/the_void.json). */
    public static final ResourceKey<Level> THE_VOID =
            ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath(MOD_ID, "the_void"));

    public static Item VOID_LANTERN;

    @Override
    public void onInitialize() {
        RRConfig.load();

        Item.Properties props = new Item.Properties()
                .setId(LANTERN_KEY)
                .stacksTo(1)
                .rarity(Rarity.EPIC)
                .component(DataComponents.LORE, new ItemLore(List.of(
                        Component.literal("Carried: 20 hearts.").withStyle(ChatFormatting.GRAY),
                        Component.literal("Held: right-click a player to banish them.").withStyle(ChatFormatting.DARK_PURPLE),
                        Component.literal("Sneak + right-click a banished player to pardon them.").withStyle(ChatFormatting.DARK_GRAY)
                )));
        VOID_LANTERN = Registry.register(BuiltInRegistries.ITEM, LANTERN_KEY, new VoidLanternItem(props));

        Banishment.register();
    }
}
