package me.ctr;

import com.destroystokyo.paper.event.player.PlayerPostRespawnEvent;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.io.File;
import org.bukkit.configuration.file.YamlConfiguration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.event.user.UserDataRecalculateEvent;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.model.user.User;
import net.luckperms.api.node.types.InheritanceNode;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

final class Ranks implements Listener {
    private final CtrPlugin plugin;
    private final LuckPerms lp;
    private final NamespacedKey heroKey;
    // Concurrent because chat is rendered off the main thread.
    private final Map<UUID, Rank> cache = new ConcurrentHashMap<>();

    Ranks(CtrPlugin plugin, LuckPerms lp) {
        this.plugin = plugin;
        this.lp = lp;
        this.heroKey = new NamespacedKey(plugin, "hero");
    }

    void start() {
        for (Rank r : Rank.values()) {
            if (r != Rank.NONE) lp.getGroupManager().createAndLoadGroup(group(r));
        }
        lp.getEventBus().subscribe(plugin, UserDataRecalculateEvent.class, e -> {
            UUID id = e.getUser().getUniqueId();
            plugin.sync(() -> {
                Player p = Bukkit.getPlayer(id);
                if (p != null) refresh(p);
            });
        });
        importRanksFile();
        Bukkit.getOnlinePlayers().forEach(this::refresh);
    }

    /** Moves ranks given while the plugin ran without LuckPerms into LuckPerms, once. */
    private void importRanksFile() {
        File file = new File(plugin.getDataFolder(), "ranks.yml");
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        var pending = new java.util.ArrayList<CompletableFuture<Void>>();
        for (String id : y.getKeys(false)) {
            for (Rank r : Rank.values()) {
                if (r != Rank.NONE && r.key.equals(y.getString(id))) pending.add(set(UUID.fromString(id), r));
            }
        }
        CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new)).thenRun(() -> {
            if (!file.renameTo(new File(plugin.getDataFolder(), "ranks.yml.imported"))) {
                plugin.getLogger().warning("Imported ranks.yml but could not rename it; please delete it.");
            }
        });
    }

    private String group(Rank r) {
        return plugin.getConfig().getString("ranks." + r.key + ".group", r.key).toLowerCase();
    }

    Rank rank(UUID id) {
        return cache.getOrDefault(id, Rank.NONE);
    }

    private int value(Player p, String field, int fallback) {
        Rank r = rank(p.getUniqueId());
        return !r.hasPerks() ? fallback : plugin.getConfig().getInt("ranks." + r.key + "." + field);
    }

    int homes(Player p) { return value(p, "homes", plugin.getConfig().getInt("homes.default", 2)); }
    int enderPages(Player p) { return value(p, "ender-pages", 0); }
    int extraSlots(Player p) { return value(p, "extra-slots", 0); }

    private Rank compute(Player p) {
        User user = lp.getPlayerAdapter(Player.class).getUser(p);
        Rank best = Rank.NONE;
        for (Group g : user.getInheritedGroups(user.getQueryOptions())) {
            for (Rank r : Rank.values()) {
                if (r.ordinal() < best.ordinal() && group(r).equalsIgnoreCase(g.getName())) best = r;
            }
        }
        return best;
    }

    void refresh(Player p) {
        if (!p.isOnline()) return;
        Rank now = compute(p);
        Rank old = cache.put(p.getUniqueId(), now);
        if (old != null && old != now) plugin.storage.closeMenu(p);
        applyTag(p, now);
        applyHero(p);
        plugin.storage.migrate(p);
    }

    private void applyTag(Player p, Rank rank) {
        Scoreboard board = Bukkit.getScoreboardManager().getMainScoreboard();
        Team current = board.getEntryTeam(p.getName());
        // Don't pull unranked players out of another plugin's team just to tag them.
        if (rank != Rank.NONE || current == null || current.getName().startsWith("ctr")) {
            String name = String.format("ctr%02d", rank.ordinal());
            Team team = board.getTeam(name);
            if (team == null) team = board.registerNewTeam(name);
            team.prefix(rank.tag());
            team.addEntry(p.getName());
        }
        p.setPlayerListOrder(rank.listOrder());
    }

    private void applyHero(Player p) {
        if (p.isDead()) return;
        int level = value(p, "hero-level", 0);
        PotionEffect cur = p.getPotionEffect(PotionEffectType.HERO_OF_THE_VILLAGE);
        boolean ours = p.getPersistentDataContainer().has(heroKey);
        if (ours && cur != null && cur.isInfinite() && cur.getAmplifier() != level - 1) {
            p.removePotionEffect(PotionEffectType.HERO_OF_THE_VILLAGE);
        }
        if (level > 0) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.HERO_OF_THE_VILLAGE,
                    PotionEffect.INFINITE_DURATION, level - 1, false, false, true));
            p.getPersistentDataContainer().set(heroKey, PersistentDataType.BYTE, (byte) 1);
        } else {
            p.getPersistentDataContainer().remove(heroKey);
        }
    }

    CompletableFuture<Void> set(UUID id, Rank rank) {
        return lp.getUserManager().modifyUser(id, user -> {
            user.data().clear(node -> node instanceof InheritanceNode in && isOurs(in.getGroupName()));
            if (rank != Rank.NONE) user.data().add(InheritanceNode.builder(group(rank)).build());
        });
    }

    private boolean isOurs(String name) {
        for (Rank r : Rank.values()) {
            if (r != Rank.NONE && group(r).equalsIgnoreCase(name)) return true;
        }
        return false;
    }

    CompletableFuture<UUID> findPlayer(String name) {
        var cached = Bukkit.getOfflinePlayerIfCached(name);
        if (cached != null) return CompletableFuture.completedFuture(cached.getUniqueId());
        return lp.getUserManager().lookupUniqueId(name);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onJoin(PlayerJoinEvent e) {
        refresh(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        cache.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onRespawn(PlayerPostRespawnEvent e) {
        applyHero(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEffect(EntityPotionEffectEvent e) {
        if (!(e.getEntity() instanceof Player p) || e.getOldEffect() == null
                || !e.getOldEffect().getType().equals(PotionEffectType.HERO_OF_THE_VILLAGE)) return;
        var cause = e.getCause();
        if (e.getAction() == EntityPotionEffectEvent.Action.ADDED
                || cause == EntityPotionEffectEvent.Cause.PLUGIN
                || cause == EntityPotionEffectEvent.Cause.DEATH) return;
        plugin.sync(() -> { if (p.isOnline()) applyHero(p); }); // milk, /effect clear, etc.
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChat(AsyncChatEvent e) {
        Rank r = rank(e.getPlayer().getUniqueId());
        ChatRenderer previous = e.renderer();
        e.renderer((source, name, message, viewer) ->
                previous.render(source, r.tag().append(name), message, viewer));
    }
}
