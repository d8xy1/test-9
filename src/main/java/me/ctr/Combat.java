package me.ctr;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.command.Command;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

final class Combat implements Listener {
    private static final class State {
        long until;
        UUID hitBy, opponent;
        String hitByName, opponentName;
        BossBar bar;
    }

    private final CtrPlugin plugin;
    private final Map<UUID, State> tagged = new HashMap<>();
    private final Set<UUID> logoutKills = new HashSet<>();

    Combat(CtrPlugin plugin) {
        this.plugin = plugin;
    }

    boolean inCombat(Player p) {
        State s = tagged.get(p.getUniqueId());
        return s != null && s.until > System.currentTimeMillis();
    }

    boolean isLogoutKill(Player p) {
        return logoutKills.contains(p.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim) || e.getDamage() <= 0) return;
        if (!(e.getDamageSource().getCausingEntity() instanceof Player attacker) || attacker.equals(victim)) return;
        if (!(e.getDamager().equals(attacker) || e.getDamager() instanceof Projectile)) return;
        if (CtrPlugin.isNpc(victim) || CtrPlugin.isNpc(attacker) || exempt(victim) || exempt(attacker)) return;
        State v = tag(victim);
        v.hitBy = v.opponent = attacker.getUniqueId();
        v.hitByName = v.opponentName = attacker.getName();
        State a = tag(attacker);
        a.opponent = victim.getUniqueId();
        a.opponentName = victim.getName();
    }

    private boolean exempt(Player p) {
        return p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR;
    }

    private State tag(Player p) {
        State s = tagged.computeIfAbsent(p.getUniqueId(), k -> new State());
        s.until = System.currentTimeMillis() + plugin.seconds("combat") * 1000L;
        if (s.bar == null) {
            s.bar = BossBar.bossBar(plugin.text("combat-bar", "seconds", plugin.seconds("combat")), 1f,
                    BossBar.Color.RED, BossBar.Overlay.PROGRESS);
            p.showBossBar(s.bar);
        }
        plugin.teleports.cancel(p, "teleport-combat");
        plugin.storage.closeCommandEnderChest(p);
        return s;
    }

    private void clear(Player p) {
        State s = tagged.remove(p.getUniqueId());
        if (s != null) p.hideBossBar(s.bar);
    }

    void tick() {
        long now = System.currentTimeMillis();
        for (UUID id : tagged.keySet().toArray(UUID[]::new)) {
            State s = tagged.get(id);
            Player p = Bukkit.getPlayer(id);
            long left = s.until - now;
            if (p == null || left <= 0) {
                tagged.remove(id);
                if (p != null) p.hideBossBar(s.bar);
                continue;
            }
            s.bar.name(plugin.text("combat-bar", "seconds", (left + 999) / 1000));
            s.bar.progress(Math.min(1f, left / (plugin.seconds("combat") * 1000f)));
        }
    }

    void shutdown() {
        for (Player p : Bukkit.getOnlinePlayers()) clear(p);
    }

    // LOWEST: runs before any other quit handling so the player is still fully present.
    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        boolean kick = e.getReason() == PlayerQuitEvent.QuitReason.KICKED;
        if (inCombat(p) && !p.isDead() && !Bukkit.isStopping()
                && (!kick || plugin.getConfig().getBoolean("combat.punish-kicks", true))) {
            logoutKills.add(p.getUniqueId());
            try {
                p.closeInventory();
                p.setHealth(0);
            } finally {
                logoutKills.remove(p.getUniqueId());
            }
        }
        clear(p);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent e) {
        Player p = e.getPlayer();
        State s = tagged.get(p.getUniqueId());
        if (s != null && isLogoutKill(p)) {
            UUID killerId = s.hitBy != null ? s.hitBy : s.opponent;
            String killerName = s.hitBy != null ? s.hitByName : s.opponentName;
            Player killer = Bukkit.getPlayer(killerId);
            if (killer != null) p.setKiller(killer);
            if (e.getKeepInventory()) {
                e.setKeepInventory(false);
                e.getDrops().clear();
                for (ItemStack it : p.getInventory().getContents()) {
                    if (it != null && !it.isEmpty() && !it.containsEnchantment(Enchantment.VANISHING_CURSE)) {
                        e.getDrops().add(it.clone());
                    }
                }
            }
            e.deathMessage(null);
            Bukkit.broadcast(plugin.text("combat-logout", "victim", p.getName(), "attacker", killerName));
        }
        clear(p);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        if (!inCombat(e.getPlayer())) return;
        if (isBlocked(e.getMessage().substring(1))) {
            e.setCancelled(true);
            plugin.send(e.getPlayer(), "combat-blocked");
        }
    }

    boolean isBlocked(String line) {
        String[] parts = line.trim().toLowerCase(Locale.ROOT).split("\\s+");
        Set<String> typed = names(parts[0]);
        for (String entry : new ArrayList<>(plugin.getConfig().getStringList("combat.blocked-commands"))) {
            String[] want = entry.toLowerCase(Locale.ROOT).split("\\s+");
            if (parts.length < want.length) continue;
            Set<String> wanted = names(want[0]);
            wanted.retainAll(typed);
            if (wanted.isEmpty()) continue;
            boolean argsMatch = true;
            for (int i = 1; i < want.length; i++) argsMatch &= parts[i].equals(want[i]);
            if (argsMatch) return true;
        }
        return false;
    }

    /** The label without its plugin prefix, plus the real command's name and aliases. */
    private Set<String> names(String label) {
        Set<String> out = new HashSet<>();
        out.add(strip(label));
        Command c = Bukkit.getCommandMap().getCommand(label);
        if (c != null) {
            out.add(strip(c.getName()));
            c.getAliases().forEach(a -> out.add(strip(a)));
        }
        return out;
    }

    private static String strip(String s) {
        return s.substring(s.indexOf(':') + 1).toLowerCase(Locale.ROOT);
    }
}
