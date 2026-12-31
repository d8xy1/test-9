package me.ctr;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;

/** Declared in tab-list order, highest first. */
enum Rank {
    OWNER("owner", "owner", "OWNER", 0xFF0000),
    DEVELOPER("developer", "developer", "DEVELOPER", 0x156082),
    MANAGER("manager", "manager", "MANAGER", 0xD86ECC),
    ADMIN("admin", "admin", "ADMIN", 0xE97132),
    SRMOD("srmod", "srmod", "SR MOD", 0x0E2841),
    MOD("mod", "mod", "MOD", 0x83CBEB),
    HELPER("helper", "helper", "HELPER", 0xFFFF00),
    TOPSPENDER("topspender", "topspender", "TOP SPENDER", 0x4EA72E),
    FAMOUS("famous", "famous", "FAMOUS", 0xFFC000),
    PLUSPLUSPLUS("plusplusplus", "+++", "+++", 0xC00000),
    MEDIA("media", "media", "MEDIA", 0x78206E),
    PLUSPLUS("plusplus", "++", "++", 0xC00000),
    PLUS("plus", "+", "+", 0xC00000),
    NONE("none", "none", "MEMBER", 0x747474);

    final String key;
    final String commandName;
    private final String label;
    private final int color;

    Rank(String key, String commandName, String label, int color) {
        this.key = key;
        this.commandName = commandName;
        this.label = label;
        this.color = color;
    }

    Component tag() {
        return Component.text()
                .append(Component.text(label, TextColor.color(color)).decorate(TextDecoration.BOLD))
                .append(Component.space())
                .build();
    }

    /** /anvil and /enchant. Sr Mod and Mod don't get them. */
    boolean hasAnvilAndEnchant() {
        return ordinal() <= PLUSPLUSPLUS.ordinal() && this != SRMOD && this != MOD && this != HELPER;
    }

    /** Helper is a tag only, and NONE is a player with no rank (shown as Member). */
    boolean hasPerks() {
        return this != NONE && this != HELPER;
    }

    int listOrder() {
        return NONE.ordinal() - ordinal();
    }

    static Rank byCommandName(String name) {
        for (Rank r : values()) {
            if (r != NONE && r.commandName.equalsIgnoreCase(name)) return r;
        }
        return null;
    }
}
