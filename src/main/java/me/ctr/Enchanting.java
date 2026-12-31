package me.ctr;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.keys.tags.EnchantmentTagKeys;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.enchantments.EnchantmentOffer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.enchantment.EnchantItemEvent;
import org.bukkit.event.enchantment.PrepareItemEnchantEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;

/** A virtual table has no bookshelves, so its three offers are rebuilt here at 15-bookshelf strength. */
final class Enchanting implements Listener {
    private static final class Session {
        final Inventory table;
        final Map<Integer, Map<Enchantment, Integer>> previews = new HashMap<>();
        Session(Inventory table) { this.table = table; }
    }

    private static final Map<UUID, Session> SESSIONS = new HashMap<>();

    Enchanting(CtrPlugin plugin) {}

    @SuppressWarnings("deprecation")
    static void open(Player p) {
        InventoryView view = p.openEnchanting(null, true);
        if (view != null) SESSIONS.put(p.getUniqueId(), new Session(view.getTopInventory()));
    }

    private Session session(Player p, Inventory top) {
        Session s = SESSIONS.get(p.getUniqueId());
        return s != null && s.table.equals(top) ? s : null;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPrepare(PrepareItemEnchantEvent e) {
        Session s = session(e.getEnchanter(), e.getView().getTopInventory());
        if (s == null) return;
        ItemStack item = e.getItem();
        int seed = e.getEnchanter().getEnchantmentSeed(); // stable until they actually enchant
        Random r = new Random(seed);
        int base = 1 + r.nextInt(8) + 7 + r.nextInt(16); // vanilla formula for 15 bookshelves
        int[] costs = {Math.max(base / 3, 1), base * 2 / 3 + 1, Math.max(base, 30)};
        var pool = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT)
                .getTag(EnchantmentTagKeys.IN_ENCHANTING_TABLE);
        s.previews.clear();
        for (int i = 0; i < 3; i++) {
            ItemStack result = item.enchantWithLevels(costs[i], pool,
                    new Random(31L * seed + i + item.getType().getKey().hashCode()));
            Map<Enchantment, Integer> found = result.getItemMeta() instanceof EnchantmentStorageMeta book
                    ? book.getStoredEnchants() : result.getEnchantments();
            if (found.isEmpty()) { e.getOffers()[i] = null; continue; }
            var first = found.entrySet().iterator().next();
            s.previews.put(i, new HashMap<>(found));
            e.getOffers()[i] = new EnchantmentOffer(first.getKey(), first.getValue(), costs[i]);
        }
        e.setCancelled(false);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEnchant(EnchantItemEvent e) {
        Session s = session(e.getEnchanter(), e.getView().getTopInventory());
        if (s == null) return;
        var preview = s.previews.get(e.whichButton());
        if (preview == null) return;
        e.getEnchantsToAdd().clear();
        e.getEnchantsToAdd().putAll(preview);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        Session s = SESSIONS.get(e.getPlayer().getUniqueId());
        if (s != null && s.table.equals(e.getInventory())) SESSIONS.remove(e.getPlayer().getUniqueId());
    }
}
