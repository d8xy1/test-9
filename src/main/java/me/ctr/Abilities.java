package me.ctr;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityExhaustionEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRiptideEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Lunge and Riptide cooldowns. 1.21.11 has no lunge event, so while locked the Lunge enchantment is
 * moved off every carried spear (its level is stored on the item) and put back afterwards.
 */
final class Abilities implements Listener {
    private final CtrPlugin plugin;
    private final NamespacedKey lungeKey;
    private final Map<UUID, Long> lunge = new HashMap<>();
    private final Map<UUID, Long> riptide = new HashMap<>();

    Abilities(CtrPlugin plugin) {
        this.plugin = plugin;
        this.lungeKey = new NamespacedKey(plugin, "lunge");
    }

    private static boolean locked(Map<UUID, Long> map, Player p) {
        return map.getOrDefault(p.getUniqueId(), 0L) > System.currentTimeMillis();
    }

    private static long left(Map<UUID, Long> map, Player p) {
        return Math.max(0, (map.getOrDefault(p.getUniqueId(), 0L) - System.currentTimeMillis() + 999) / 1000);
    }

    private static boolean isSpear(ItemStack it) {
        return it != null && !it.isEmpty() && it.getType().name().endsWith("_SPEAR");
    }

    private boolean strip(ItemStack it) {
        if (!isSpear(it)) return false;
        int level = it.getEnchantmentLevel(Enchantment.LUNGE);
        if (level == 0) return false;
        ItemMeta meta = it.getItemMeta();
        meta.getPersistentDataContainer().set(lungeKey, PersistentDataType.INTEGER, level);
        meta.removeEnchant(Enchantment.LUNGE);
        it.setItemMeta(meta);
        return true;
    }

    private boolean restore(ItemStack it) {
        if (it == null || it.isEmpty() || !it.hasItemMeta()) return false;
        ItemMeta meta = it.getItemMeta();
        Integer level = meta.getPersistentDataContainer().get(lungeKey, PersistentDataType.INTEGER);
        if (level == null) return false;
        meta.getPersistentDataContainer().remove(lungeKey);
        meta.addEnchant(Enchantment.LUNGE, level, true);
        it.setItemMeta(meta);
        return true;
    }

    private void apply(Inventory inv, boolean remove) {
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack it = inv.getItem(i);
            if (remove ? strip(it) : restore(it)) inv.setItem(i, it);
        }
    }

    private void sync(Player p) {
        boolean remove = locked(lunge, p);
        apply(p.getInventory(), remove);
        ItemStack cursor = p.getItemOnCursor();
        if (remove ? strip(cursor) : restore(cursor)) p.setItemOnCursor(cursor);
        apply(p.getOpenInventory().getTopInventory(), false); // never leave stripped spears in containers
    }

    void tick() {
        long now = System.currentTimeMillis();
        for (UUID id : lunge.keySet().toArray(UUID[]::new)) {
            Player p = Bukkit.getPlayer(id);
            boolean over = lunge.get(id) <= now;
            if (over) lunge.remove(id);
            if (p != null && !p.isDead()) sync(p);
        }
        riptide.values().removeIf(until -> until <= now);
    }

    void restoreEveryone() {
        lunge.clear();
        Bukkit.getOnlinePlayers().forEach(this::sync);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExhaust(EntityExhaustionEvent e) {
        // A successful lunge costs exhaustion with reason UNKNOWN.
        if (!(e.getEntity() instanceof Player p) || !plugin.combat.inCombat(p)
                || e.getExhaustionReason() != EntityExhaustionEvent.ExhaustionReason.UNKNOWN) return;
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (!isSpear(hand) || hand.getEnchantmentLevel(Enchantment.LUNGE) == 0) return;
        lunge.put(p.getUniqueId(), System.currentTimeMillis() + plugin.seconds("lunge-cooldown") * 1000L);
        plugin.send(p, "lunge-locked", "seconds", plugin.seconds("lunge-cooldown"));
        // tick() strips the enchantment; we must not edit the item while the game is still reading it.
    }

    // Riptide movement is client-side, so an item cooldown (which the client obeys) does the blocking.
    private void cooldown(Player p) {
        int ticks = (int) left(riptide, p) * 20;
        if (ticks <= 0) return;
        p.setCooldown(Material.TRIDENT, ticks);
        for (ItemStack it : p.getInventory().getContents()) {
            if (it != null && it.getType() == Material.TRIDENT) p.setCooldown(it, ticks);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRiptide(PlayerRiptideEvent e) {
        Player p = e.getPlayer();
        if (e.isCancelled() || !plugin.combat.inCombat(p)) return;
        riptide.put(p.getUniqueId(), System.currentTimeMillis() + plugin.seconds("riptide-cooldown") * 1000L);
        plugin.send(p, "riptide-locked", "seconds", plugin.seconds("riptide-cooldown"));
        plugin.sync(() -> cooldown(p));
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack it = e.getItem();
        if (it == null || it.getType() != Material.TRIDENT || !it.containsEnchantment(Enchantment.RIPTIDE)
                || !locked(riptide, e.getPlayer())) return;
        e.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
        cooldown(e.getPlayer());
    }

    @EventHandler
    public void onHeld(PlayerItemHeldEvent e) {
        Player p = e.getPlayer();
        if (locked(riptide, p)) plugin.sync(() -> cooldown(p));
        if (locked(lunge, p)) sync(p);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (e.getWhoClicked() instanceof Player p) plugin.sync(() -> sync(p));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClose(InventoryCloseEvent e) {
        apply(e.getView().getTopInventory(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent e) {
        ItemStack it = e.getItemDrop().getItemStack();
        if (restore(it)) e.getItemDrop().setItemStack(it);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent e) {
        e.getDrops().forEach(this::restore);
        UUID id = e.getPlayer().getUniqueId();
        lunge.remove(id);
        riptide.remove(id);
        e.getPlayer().setCooldown(Material.TRIDENT, 0);
        plugin.sync(() -> { if (e.getPlayer().isOnline()) sync(e.getPlayer()); });
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        sync(e.getPlayer()); // heals items left stripped by a crash
        cooldown(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onQuit(PlayerQuitEvent e) {
        apply(e.getPlayer().getInventory(), false);
    }
}
