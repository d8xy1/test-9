package me.ctr;

import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.luckperms.api.LuckPerms;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class CtrPlugin extends JavaPlugin {
    DataStore data;
    Ranks ranks;
    Storage storage;
    Teleports teleports;
    Combat combat;
    Abilities abilities;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        LuckPerms lp = Bukkit.getServicesManager().load(LuckPerms.class);
        if (lp == null) {
            getLogger().severe("LuckPerms API not available");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        data = new DataStore(this);
        ranks = new Ranks(this, lp);
        storage = new Storage(this);
        teleports = new Teleports(this);
        combat = new Combat(this);
        abilities = new Abilities(this);
        for (var listener : new org.bukkit.event.Listener[]{ranks, storage, teleports, combat, abilities,
                new Enchanting(this), new Pearls(this), new Limits(this)}) {
            getServer().getPluginManager().registerEvents(listener, this);
        }
        new Commands(this).register();
        ranks.start();
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            teleports.tick();
            combat.tick();
            abilities.tick();
        }, 1L, 1L);
    }

    @Override
    public void onDisable() {
        // No combat punishment here: shutdowns and restarts are exempt.
        if (abilities != null) abilities.restoreEveryone();
        if (storage != null) storage.shutdown();
        if (combat != null) combat.shutdown();
    }

    int seconds(String key) {
        return getConfig().getInt("timers." + key);
    }

    Component text(String key, Object... pairs) {
        String s = getConfig().getString("messages." + key); // falls back to the jar's config
        if (s == null) s = key;
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            s = s.replace("{" + pairs[i] + "}", String.valueOf(pairs[i + 1]));
        }
        return MiniMessage.miniMessage().deserialize(s);
    }

    void send(CommandSender to, String key, Object... pairs) {
        to.sendMessage(text(key, pairs));
    }

    void sync(Runnable task) {
        if (isEnabled()) Bukkit.getScheduler().runTask(this, task);
    }

    static boolean isNpc(Player p) {
        return p.hasMetadata("NPC");
    }
}
