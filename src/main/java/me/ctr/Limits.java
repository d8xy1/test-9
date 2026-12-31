package me.ctr;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;

/** Maximum carried amounts, counted across the inventory and the unlocked extra inventory. */
final class Limits implements Listener {
    private final CtrPlugin plugin;
    private final Map<String, Integer> max = new HashMap<>();

    Limits(CtrPlugin plugin) {
        this.plugin = plugin;
        // Add any missing limits to an older config.yml so they can be edited there.
        ConfigurationSection defaults = plugin.getConfig().getDefaults().getConfigurationSection("item-limits");
        boolean added = false;
        for (String key : defaults.getKeys(false)) {
            if (!plugin.getConfig().isSet("item-limits." + key)) {
                plugin.getConfig().set("item-limits." + key, defaults.getInt(key));
                added = true;
            }
        }
        if (added) plugin.saveConfig();
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("item-limits");
        for (String key : section.getKeys(false)) {
            int amount = section.getInt(key, -1);
            if (amount >= 0) max.put(key.toUpperCase(Locale.ROOT), amount);
        }
        Bukkit.getScheduler().runTaskTimer(plugin, () -> Bukkit.getOnlinePlayers().forEach(this::check), 5L, 5L);
    }

    /** The config key that limits this item, or null if it is unlimited. */
    private String key(ItemStack item) {
        if (item == null || item.isEmpty()) return null;
        Material type = item.getType();
        String key = type.name();
        if ((type == Material.POTION || type == Material.SPLASH_POTION || type == Material.LINGERING_POTION)
                && item.getItemMeta() instanceof PotionMeta potion
                && (potion.getBasePotionType() == PotionType.HEALING
                || potion.getBasePotionType() == PotionType.STRONG_HEALING)) {
            key = "HEALTH_POTION";
        }
        return max.containsKey(key) ? key : null;
    }

    private boolean exempt(Player p) {
        return p.isDead() || CtrPlugin.isNpc(p)
                || p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR;
    }

    /** Runs every carried stack through the operator. What it sees first is what the player keeps first. */
    private boolean visit(Player p, UnaryOperator<ItemStack> op) {
        boolean changed = false;
        PlayerInventory inv = p.getInventory();
        changed |= slot(inv, 40, op); // off hand
        for (int i = 36; i < 40; i++) changed |= slot(inv, i, op); // armour
        for (int i = 0; i < 36; i++) changed |= slot(inv, i, op);
        plugin.storage.editExtra(p, op);
        Inventory top = p.getOpenInventory().getTopInventory();
        if (top.getType() == InventoryType.CRAFTING) {
            for (int i = 1; i <= 4; i++) changed |= slot(top, i, op);
        }
        ItemStack cursor = p.getItemOnCursor();
        if (!cursor.isEmpty()) {
            ItemStack after = op.apply(cursor);
            if (after != cursor) {
                p.setItemOnCursor(after);
                changed = true;
            }
        }
        return changed;
    }

    private boolean slot(Inventory inv, int index, UnaryOperator<ItemStack> op) {
        ItemStack before = inv.getItem(index);
        if (before == null || before.isEmpty()) return false;
        ItemStack after = op.apply(before);
        if (after == before) return false;
        inv.setItem(index, after);
        return true;
    }

    private void check(Player p) {
        if (max.isEmpty() || exempt(p)) return;
        Map<String, Integer> kept = new HashMap<>();
        boolean[] dropped = {false};
        try {
            visit(p, item -> {
                String key = key(item);
                if (key == null) return item;
                int used = kept.getOrDefault(key, 0);
                int keep = Math.min(item.getAmount(), Math.max(0, max.get(key) - used));
                kept.put(key, used + keep);
                if (keep == item.getAmount()) return item;
                Item entity = p.getWorld().dropItemNaturally(p.getLocation(), item.asQuantity(item.getAmount() - keep));
                entity.setPickupDelay(40);
                dropped[0] = true;
                return keep == 0 ? null : item.asQuantity(keep);
            });
        } catch (IllegalStateException ex) {
            plugin.getLogger().severe(ex.getMessage()); // unreadable player data
        }
        if (dropped[0]) {
            p.saveData();
            plugin.send(p, "item-limit");
        }
    }

    /** Stops dropped items being picked straight back up. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent e) {
        if (!(e.getEntity() instanceof Player p) || exempt(p)) return;
        ItemStack stack = e.getItem().getItemStack();
        String key = key(stack);
        if (key == null) return;
        int[] carried = {0};
        visit(p, item -> {
            if (key.equals(key(item))) carried[0] += item.getAmount();
            return item;
        });
        int room = max.get(key) - carried[0];
        if (stack.getAmount() <= room) return;
        e.setCancelled(true);
        if (room <= 0) return;
        int taken = room;
        for (ItemStack left : p.getInventory().addItem(stack.asQuantity(room)).values()) taken -= left.getAmount();
        if (taken > 0) e.getItem().setItemStack(stack.asQuantity(stack.getAmount() - taken));
    }
}
