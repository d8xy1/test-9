package me.ctr;

import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Function;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

final class Commands {
    private final CtrPlugin plugin;

    Commands(CtrPlugin plugin) {
        this.plugin = plugin;
    }

    @SuppressWarnings("deprecation")
    void register() {
        plugin.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
            var r = event.registrar();
            Function<String[], Collection<String>> none = a -> List.of();
            Function<String[], Collection<String>> players = a -> a.length <= 1
                    ? filter(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), a) : List.of();

            r.register("tpa", "Ask to teleport to a player", player("tpa", (p, a) -> request(p, a, false), players));
            r.register("tpahere", "Ask a player to come", player("tpahere", (p, a) -> request(p, a, true), players));
            r.register("tpaccept", "Accept a request",
                    player("tpaccept", (p, a) -> plugin.teleports.answer(p, a.length > 0 ? a[0] : null, true), players));
            r.register("tpdeny", "Deny a request",
                    player("tpdeny", (p, a) -> plugin.teleports.answer(p, a.length > 0 ? a[0] : null, false), players));
            r.register("spawn", "Random spawn",
                    player("spawn", (p, a) -> plugin.teleports.start(p, plugin.teleports::randomSpawn), none));
            r.register("sethome", "Set a home", player("sethome", this::setHome, none));
            r.register("home", "Go home", player("home", this::home, none, true));
            r.register("delhome", "Delete a home", player("delhome", this::delHome, none, true));

            r.register("ec", "Ender chest", ranked("ec", Rank::hasPerks,
                    (p, a) -> plugin.storage.open(p, Storage.Kind.ENDER, page(a), true)));
            r.register("extrainventory", "Extra inventory", ranked("extrainventory", Rank::hasPerks,
                    (p, a) -> plugin.storage.open(p, Storage.Kind.EXTRA, page(a), true)));
            r.register("smithing", "Smithing table", ranked("smithing", Rank::hasPerks, (p, a) -> p.openSmithingTable(null, true)));
            r.register("grindstone", "Grindstone", ranked("grindstone", Rank::hasPerks, (p, a) -> p.openGrindstone(null, true)));
            r.register("craft", "Crafting table", ranked("craft", Rank::hasPerks, (p, a) -> p.openWorkbench(null, true)));
            r.register("anvil", "Anvil", ranked("anvil", Rank::hasAnvilAndEnchant, (p, a) -> p.openAnvil(null, true)));
            r.register("enchant", "Enchanting table", ranked("enchant", Rank::hasAnvilAndEnchant, (p, a) -> Enchanting.open(p)));
            r.register("rank", "Manage ranks", rankCommand());
        });
    }

    private void request(Player p, String[] a, boolean here) {
        if (a.length != 1) { plugin.send(p, "usage", "usage", (here ? "/tpahere" : "/tpa") + " (player)"); return; }
        Player target = Bukkit.getPlayerExact(a[0]);
        if (target == null || !p.canSee(target)) { plugin.send(p, "not-online"); return; }
        plugin.teleports.request(p, target, here);
    }

    private String homeName(Player p, String[] a) {
        String n = a.length == 0 ? "" : a[0].toLowerCase(Locale.ROOT);
        if (n.matches("[a-z0-9_-]{1,32}")) return n;
        plugin.send(p, "home-name");
        return null;
    }

    /** The oldest homes, up to the limit, are usable. Newer ones are locked. */
    private boolean unlocked(Player p, String name) {
        return plugin.data.get(p.getUniqueId()).homes.keySet().stream()
                .limit(plugin.ranks.homes(p)).anyMatch(name::equals);
    }

    private void setHome(Player p, String[] a) {
        String n = homeName(p, a);
        if (n == null) return;
        var d = plugin.data.get(p.getUniqueId());
        if (d.homes.containsKey(n)) {
            if (!unlocked(p, n)) { plugin.send(p, "home-locked"); return; }
        } else if (d.homes.size() >= plugin.ranks.homes(p)) {
            plugin.send(p, "home-limit", "limit", plugin.ranks.homes(p));
            return;
        }
        Location l = p.getLocation();
        d.homes.put(n, new DataStore.Home(l.getWorld().getName(), l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch()));
        if (plugin.data.save(p.getUniqueId())) plugin.send(p, "home-set", "name", n);
        else plugin.send(p, "data-error");
    }

    private final java.util.Map<java.util.UUID, BossBar> homeBars = new java.util.HashMap<>();

    private void showHomes(Player p, String chosen) {
        var line = Component.text().append(Component.text("Homes: ", NamedTextColor.GRAY));
        boolean first = true;
        for (String n : plugin.data.get(p.getUniqueId()).homes.keySet()) {
            if (!first) line.append(Component.text(" | ", NamedTextColor.DARK_GRAY));
            first = false;
            if (!unlocked(p, n)) {
                line.append(Component.text(n, NamedTextColor.DARK_GRAY).decorate(TextDecoration.STRIKETHROUGH));
            } else if (n.equals(chosen)) {
                line.append(Component.text("[" + n + "]", NamedTextColor.GREEN).decorate(TextDecoration.BOLD));
            } else {
                line.append(Component.text(n, NamedTextColor.WHITE));
            }
        }
        if (first) line.append(Component.text("none yet", NamedTextColor.WHITE));
        BossBar old = homeBars.remove(p.getUniqueId());
        if (old != null) p.hideBossBar(old);
        BossBar bar = BossBar.bossBar(line.build(), 1f, BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
        homeBars.put(p.getUniqueId(), bar);
        p.showBossBar(bar);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (homeBars.remove(p.getUniqueId(), bar)) p.hideBossBar(bar);
        }, (plugin.seconds("teleport-warmup") + 1) * 20L);
    }

    private void home(Player p, String[] a) {
        if (a.length == 0) { showHomes(p, null); return; }
        String n = homeName(p, a);
        if (n == null) return;
        var h = plugin.data.get(p.getUniqueId()).homes.get(n);
        if (h == null) { plugin.send(p, "home-missing", "name", n); return; }
        if (!unlocked(p, n)) { plugin.send(p, "home-locked"); return; }
        showHomes(p, n);
        plugin.teleports.start(p, () -> {
            World w = Bukkit.getWorld(h.world());
            return java.util.concurrent.CompletableFuture.completedFuture(
                    w == null ? null : new Location(w, h.x(), h.y(), h.z(), h.yaw(), h.pitch()));
        });
    }

    private void delHome(Player p, String[] a) {
        String n = homeName(p, a);
        if (n == null) return;
        if (plugin.data.get(p.getUniqueId()).homes.remove(n) == null) {
            plugin.send(p, "home-missing", "name", n);
            return;
        }
        plugin.data.save(p.getUniqueId());
        plugin.send(p, "home-deleted", "name", n);
    }

    private static int page(String[] a) {
        try {
            return a.length == 0 ? 0 : Math.max(0, Integer.parseInt(a[0]) - 1);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static List<String> filter(List<String> options, String[] a) {
        String start = a.length == 0 ? "" : a[a.length - 1].toLowerCase(Locale.ROOT);
        return options.stream().filter(s -> s.toLowerCase(Locale.ROOT).startsWith(start)).toList();
    }

    private BasicCommand player(String name, BiConsumer<Player, String[]> run,
                                Function<String[], Collection<String>> suggest) {
        return player(name, run, suggest, false);
    }

    private BasicCommand player(String name, BiConsumer<Player, String[]> run,
                                Function<String[], Collection<String>> suggest, boolean homeNames) {
        return new BasicCommand() {
            @Override
            public void execute(CommandSourceStack source, String[] args) {
                if (!(source.getSender() instanceof Player p)) {
                    plugin.send(source.getSender(), "players-only");
                    return;
                }
                if (p.isDead()) return;
                // Second check for commands run by other plugins, which skip the preprocess event.
                if (plugin.combat.inCombat(p) && plugin.combat.isBlocked(name + " " + String.join(" ", args))) {
                    plugin.send(p, "combat-blocked");
                    return;
                }
                try {
                    run.accept(p, args);
                } catch (IllegalStateException ex) {
                    plugin.getLogger().severe(ex.getMessage());
                    plugin.send(p, "data-error");
                }
            }

            @Override
            public Collection<String> suggest(CommandSourceStack source, String[] args) {
                if (homeNames && args.length <= 1 && source.getSender() instanceof Player p) {
                    return filter(List.copyOf(plugin.data.get(p.getUniqueId()).homes.keySet()), args);
                }
                return suggest.apply(args);
            }
        };
    }

    private BasicCommand ranked(String name, java.util.function.Predicate<Rank> allowed,
                                BiConsumer<Player, String[]> run) {
        return player(name, (p, a) -> {
            if (!allowed.test(plugin.ranks.rank(p.getUniqueId()))) plugin.send(p, "no-rank");
            else run.accept(p, a);
        }, a -> List.of());
    }

    private BasicCommand rankCommand() {
        return new BasicCommand() {
            @Override
            public String permission() {
                return "combatranks.admin";
            }

            @Override
            public void execute(CommandSourceStack source, String[] a) {
                CommandSender sender = source.getSender();
                boolean give = a.length == 3 && a[0].equalsIgnoreCase("give");
                boolean remove = a.length == 2 && a[0].equalsIgnoreCase("remove");
                if (!give && !remove) {
                    plugin.send(sender, "usage", "usage", "/rank give (player) (rank) | /rank remove (player)");
                    return;
                }
                Rank rank = give ? Rank.byCommandName(a[2]) : Rank.NONE;
                if (rank == null) { plugin.send(sender, "rank-unknown"); return; }
                plugin.ranks.findPlayer(a[1]).thenAccept(id -> {
                    if (id == null) {
                        plugin.sync(() -> plugin.send(sender, "rank-unknown"));
                        return;
                    }
                    plugin.ranks.set(id, rank).thenRun(() -> plugin.sync(() -> plugin.send(sender,
                            give ? "rank-given" : "rank-removed", "player", a[1], "rank", rank.commandName)));
                });
            }

            @Override
            public Collection<String> suggest(CommandSourceStack source, String[] a) {
                if (a.length <= 1) return filter(List.of("give", "remove"), a);
                if (a.length == 2) return filter(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), a);
                if (a.length == 3 && a[0].equalsIgnoreCase("give")) {
                    return filter(java.util.Arrays.stream(Rank.values()).filter(r -> r != Rank.NONE)
                            .map(r -> r.commandName).toList(), a);
                }
                return List.of();
            }
        };
    }
}
