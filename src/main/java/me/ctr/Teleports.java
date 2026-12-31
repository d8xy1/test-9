package me.ctr;

import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

final class Teleports implements Listener {
    private static final class Countdown {
        final Location start;
        final Supplier<CompletableFuture<Location>> destination;
        int ticks;
        CompletableFuture<Location> pending;

        Countdown(Location start, int ticks, Supplier<CompletableFuture<Location>> destination) {
            this.start = start;
            this.ticks = ticks;
            this.destination = destination;
        }
    }

    private record Request(boolean here, long expires) {}

    private final CtrPlugin plugin;
    private final Map<UUID, Countdown> countdowns = new HashMap<>();
    private final Map<UUID, LinkedHashMap<UUID, Request>> requests = new HashMap<>(); // target -> sender

    Teleports(CtrPlugin plugin) {
        this.plugin = plugin;
    }

    void request(Player sender, Player target, boolean here) {
        if (sender.equals(target)) { plugin.send(sender, "self"); return; }
        var map = requests.computeIfAbsent(target.getUniqueId(), k -> new LinkedHashMap<>());
        map.remove(sender.getUniqueId()); // newest goes last
        map.put(sender.getUniqueId(),
                new Request(here, System.currentTimeMillis() + plugin.seconds("request-expiry") * 1000L));
        plugin.send(sender, "request-sent", "player", target.getName());
        plugin.send(target, here ? "request-tpahere" : "request-tpa", "player", sender.getName());
    }

    void answer(Player target, String name, boolean accept) {
        var map = requests.get(target.getUniqueId());
        UUID from = null;
        if (map != null) {
            for (var entry : map.entrySet()) {
                Player s = Bukkit.getPlayer(entry.getKey());
                if (s != null && entry.getValue().expires() > System.currentTimeMillis()
                        && (name == null || s.getName().equalsIgnoreCase(name))) from = entry.getKey();
            }
        }
        if (from == null) { plugin.send(target, "request-none"); return; }
        Player sender = Bukkit.getPlayer(from);
        Request r = map.remove(from);
        if (!accept) { plugin.send(sender, "request-denied", "player", target.getName()); return; }
        Player mover = r.here() ? target : sender;
        Player dest = r.here() ? sender : target;
        if (plugin.combat.inCombat(mover)) {
            plugin.send(target, "request-mover-combat", "player", mover.getName());
            return;
        }
        plugin.send(sender, "request-accepted", "player", target.getName());
        UUID destId = dest.getUniqueId();
        start(mover, () -> {
            Player d = Bukkit.getPlayer(destId);
            return CompletableFuture.completedFuture(d == null || d.isDead() ? null : d.getLocation());
        });
    }

    void start(Player p, Supplier<CompletableFuture<Location>> destination) {
        if (plugin.combat.inCombat(p)) { plugin.send(p, "combat-blocked"); return; }
        countdowns.put(p.getUniqueId(),
                new Countdown(p.getLocation(), plugin.seconds("teleport-warmup") * 20, destination));
    }

    void cancel(Player p, String reason) {
        if (countdowns.remove(p.getUniqueId()) != null) {
            p.clearTitle();
            plugin.send(p, reason);
        }
    }

    void tick() {
        for (UUID id : countdowns.keySet().toArray(UUID[]::new)) {
            Countdown c = countdowns.get(id);
            Player p = Bukkit.getPlayer(id);
            if (p == null || p.isDead()) { countdowns.remove(id); continue; }
            Location now = p.getLocation();
            if (!now.getWorld().equals(c.start.getWorld()) || now.distanceSquared(c.start) > 0.01) {
                cancel(p, "teleport-moved");
                continue;
            }
            if (c.ticks > 0) {
                if (c.ticks % 20 == 0) {
                    p.showTitle(Title.title(plugin.text("countdown-title", "seconds", c.ticks / 20),
                            plugin.text("countdown-subtitle"),
                            Title.Times.times(Duration.ZERO, Duration.ofMillis(1100), Duration.ofMillis(200))));
                }
                c.ticks--;
                continue;
            }
            if (c.pending == null) c.pending = c.destination.get();
            if (!c.pending.isDone()) continue;
            countdowns.remove(id);
            Location to = c.pending.isCompletedExceptionally() ? null : c.pending.join();
            if (to == null) { plugin.send(p, "teleport-failed"); continue; }
            p.leaveVehicle();
            p.teleportAsync(to, PlayerTeleportEvent.TeleportCause.PLUGIN)
                    .thenAccept(ok -> plugin.send(p, ok ? "teleported" : "teleport-cancelled"));
        }
        long time = System.currentTimeMillis();
        requests.forEach((target, map) -> map.entrySet().removeIf(entry -> {
            if (entry.getValue().expires() > time) return false;
            Player s = Bukkit.getPlayer(entry.getKey());
            Player t = Bukkit.getPlayer(target);
            if (s != null && t != null) plugin.send(s, "request-expired", "player", t.getName());
            return true;
        }));
        requests.values().removeIf(Map::isEmpty);
    }

    CompletableFuture<Location> randomSpawn() {
        String name = plugin.getConfig().getString("spawn.world", "world");
        World w = Bukkit.getWorld(name);
        if (w == null || w.getEnvironment() != World.Environment.NORMAL) {
            w = Bukkit.getWorlds().stream().filter(x -> x.getEnvironment() == World.Environment.NORMAL)
                    .findFirst().orElse(null);
            if (w == null) {
                plugin.getLogger().warning("/spawn: no Overworld found");
                return CompletableFuture.completedFuture(null);
            }
        }
        int attempts = Math.max(100, plugin.getConfig().getInt("spawn.attempts", 40));
        return attempt(w, attempts, null);
    }

    private CompletableFuture<Location> attempt(World w, int left, Location water) {
        if (left <= 0) {
            if (water != null && plugin.getConfig().getBoolean("spawn.water-fallback", true)) {
                return CompletableFuture.completedFuture(water);
            }
            plugin.getLogger().warning("/spawn: no safe spot in " + w.getName()
                    + " near 0,0. Check spawn.radius and the world border.");
            return CompletableFuture.completedFuture(null);
        }
        int radius = plugin.getConfig().getInt("spawn.radius", 100);
        var random = ThreadLocalRandom.current();
        int x, z;
        do {
            x = random.nextInt(-radius, radius + 1);
            z = random.nextInt(-radius, radius + 1);
        } while (x * x + z * z > radius * radius);
        int fx = x, fz = z;
        return w.getChunkAtAsync(fx >> 4, fz >> 4).thenCompose(chunk -> {
            // Includes treetops, so forests work too.
            Block ground = w.getHighestBlockAt(fx, fz, HeightMap.MOTION_BLOCKING);
            Location loc = ground.getLocation().add(0.5, 1, 0.5);
            Block feet = ground.getRelative(BlockFace.UP);
            Location fallback = water;
            if (safeSpace(feet) && safeSpace(feet.getRelative(BlockFace.UP)) && w.getWorldBorder().isInside(loc)) {
                if (safeGround(ground)) return CompletableFuture.completedFuture(loc);
                if (ground.getType() == Material.WATER) fallback = loc;
            }
            return attempt(w, left - 1, fallback);
        });
    }

    private boolean safeGround(Block b) {
        Material m = b.getType();
        return (m.isSolid() || Tag.LEAVES.isTagged(m)) && !b.isLiquid() && m != Material.MAGMA_BLOCK
                && m != Material.CACTUS && m != Material.CAMPFIRE && m != Material.SOUL_CAMPFIRE;
    }

    private boolean safeSpace(Block b) {
        Material m = b.getType();
        return b.isPassable() && !b.isLiquid() && m != Material.FIRE && m != Material.SOUL_FIRE
                && m != Material.POWDER_SNOW && m != Material.SWEET_BERRY_BUSH
                && m != Material.WITHER_ROSE && m != Material.COBWEB;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent e) {
        cancel(e.getPlayer(), "teleport-cancelled");
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        countdowns.remove(id);
        requests.remove(id);
        requests.values().forEach(m -> m.remove(id));
    }
}
