package me.ctr;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Paged ender chest and extra inventory. Only the owner can open them, one menu at a time. */
final class Storage implements Listener {
    enum Kind { ENDER, EXTRA }

    static final class Menu implements InventoryHolder {
        final UUID owner;
        final Kind kind;
        final int page, pages, unlocked;
        final boolean viaCommand;
        Inventory inv;

        Menu(UUID owner, Kind kind, int page, int pages, int unlocked, boolean viaCommand) {
            this.owner = owner;
            this.kind = kind;
            this.page = page;
            this.pages = pages;
            this.unlocked = unlocked;
            this.viaCommand = viaCommand;
        }

        @Override
        public Inventory getInventory() { return inv; }
    }

    private final CtrPlugin plugin;
    private final NamespacedKey fillerKey;
    private final Map<UUID, Menu> open = new HashMap<>();
    private final Set<UUID> pendingSave = new HashSet<>();

    Storage(CtrPlugin plugin) {
        this.plugin = plugin;
        this.fillerKey = new NamespacedKey(plugin, "filler");
    }

    private boolean usesEnderStorage(Player p) {
        return plugin.ranks.enderPages(p) > 0 || plugin.data.get(p.getUniqueId()).migrated;
    }

    /** Moves vanilla ender chest items into page 1. Items that don't fit stay in vanilla. */
    void migrate(Player p) {
        if (p.isDead() || !usesEnderStorage(p)) return;
        Inventory vanilla = p.getEnderChest();
        if (p.getOpenInventory().getTopInventory().equals(vanilla)) p.closeInventory();
        var d = plugin.data.get(p.getUniqueId());
        Menu m = open.get(p.getUniqueId());
        if (m != null) flush(m);
        ItemStack[] before = vanilla.getContents();
        ItemStack[] after = before.clone();
        var oldEnder = new TreeMap<>(d.ender);
        boolean moved = false;
        for (int i = 0; i < after.length; i++) {
            if (after[i] == null || after[i].isEmpty()) continue;
            int slot = !d.ender.containsKey(i) ? i : 0;
            while (slot < 54 && d.ender.containsKey(slot)) slot++;
            if (slot >= 54) continue;
            d.ender.put(slot, after[i].clone());
            after[i] = null;
            moved = true;
        }
        if (!moved && d.migrated) return;
        if (m != null) p.closeInventory();
        boolean wasMigrated = d.migrated;
        d.migrated = true;
        if (!plugin.data.save(p.getUniqueId())) { // never clear vanilla unless our copy is on disk
            d.ender.clear();
            d.ender.putAll(oldEnder);
            d.migrated = wasMigrated;
            return;
        }
        vanilla.setContents(after);
        p.saveData();
    }

    void open(Player p, Kind kind, int page, boolean viaCommand) {
        if (!p.isOnline() || p.isDead()) return;
        if (kind == Kind.ENDER) migrate(p);
        closeMenu(p);
        var d = plugin.data.get(p.getUniqueId());
        TreeMap<Integer, ItemStack> items = kind == Kind.ENDER ? d.ender : d.extra;
        int limit, pages, size;
        if (kind == Kind.ENDER) {
            int rankPages = plugin.ranks.enderPages(p);
            limit = rankPages == 0 ? 27 : rankPages * 54;
            pages = Math.max(1, rankPages);
            size = rankPages == 0 ? 27 : 54;
        } else {
            limit = plugin.ranks.extraSlots(p);
            int shown = Math.max(limit, items.isEmpty() ? 0 : items.lastKey() + 1);
            if (shown == 0) { plugin.send(p, "extra-empty"); return; }
            pages = (shown + 53) / 54;
            page = Math.max(0, Math.min(page, pages - 1));
            size = page < pages - 1 ? 54 : (shown - page * 54 + 8) / 9 * 9;
        }
        page = Math.max(0, Math.min(page, pages - 1));
        int offset = page * 54;
        int unlocked = Math.max(0, Math.min(size, limit - offset));
        Menu m = new Menu(p.getUniqueId(), kind, page, pages, unlocked, viaCommand);
        m.inv = Bukkit.createInventory(m, size, plugin.text(kind == Kind.ENDER ? "ender-title" : "extra-title",
                "page", page + 1, "pages", pages));
        for (int i = 0; i < size; i++) {
            ItemStack it = items.get(offset + i);
            if (it != null) m.inv.setItem(i, it.clone());
            else if (i >= unlocked) m.inv.setItem(i, filler());
        }
        open.put(p.getUniqueId(), m);
        p.openInventory(m.inv);
    }

    private ItemStack filler() {
        ItemStack it = new ItemStack(Material.BARRIER);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(plugin.text("locked-slot"));
        meta.getPersistentDataContainer().set(fillerKey, PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(meta);
        return it;
    }

    private boolean isFiller(ItemStack it) {
        return it != null && it.hasItemMeta() && it.getItemMeta().getPersistentDataContainer().has(fillerKey);
    }

    private void flush(Menu m) {
        var d = plugin.data.get(m.owner);
        var items = m.kind == Kind.ENDER ? d.ender : d.extra;
        for (int i = 0; i < m.inv.getSize(); i++) {
            ItemStack it = m.inv.getItem(i);
            if (it == null || it.isEmpty() || isFiller(it)) items.remove(m.page * 54 + i);
            else items.put(m.page * 54 + i, it.clone());
        }
    }

    /** Saves our file and the player's vanilla data together, which closes the crash-duplication gap. */
    private void saveSoon(Player p) {
        if (!pendingSave.add(p.getUniqueId())) return;
        plugin.sync(() -> {
            pendingSave.remove(p.getUniqueId());
            Menu m = open.get(p.getUniqueId());
            if (m != null) flush(m);
            plugin.data.save(p.getUniqueId());
            if (p.isOnline()) p.saveData();
        });
    }

    /** Applies the operator to every unlocked extra-inventory stack, open or not. */
    void editExtra(Player p, java.util.function.UnaryOperator<ItemStack> op) {
        Menu m = open.get(p.getUniqueId());
        if (m != null && m.kind != Kind.EXTRA) m = null;
        if (m != null) flush(m);
        var items = plugin.data.get(p.getUniqueId()).extra;
        int limit = plugin.ranks.extraSlots(p);
        boolean changed = false;
        for (Integer slot : new java.util.ArrayList<>(items.keySet())) {
            if (slot >= limit) continue; // locked items can't be used, so they don't count
            ItemStack before = items.get(slot);
            ItemStack after = op.apply(before);
            if (after == before) continue;
            if (after == null) items.remove(slot);
            else items.put(slot, after);
            int shown = m == null ? -1 : slot - m.page * 54;
            if (shown >= 0 && shown < m.inv.getSize()) m.inv.setItem(shown, after);
            changed = true;
        }
        if (changed) saveSoon(p);
    }

    void closeMenu(Player p) {
        if (open.containsKey(p.getUniqueId())) p.closeInventory();
    }

    void closeCommandEnderChest(Player p) {
        Menu m = open.get(p.getUniqueId());
        if (m != null && m.kind == Kind.ENDER && m.viaCommand) p.closeInventory();
    }

    void shutdown() {
        for (var entry : new HashMap<>(open).entrySet()) {
            Player p = Bukkit.getPlayer(entry.getKey());
            if (p != null) { p.closeInventory(); p.saveData(); }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder(false) instanceof Menu m) || !(e.getWhoClicked() instanceof Player p)) return;
        if (p.isDead() || open.get(p.getUniqueId()) != m) { e.setCancelled(true); return; }
        int raw = e.getRawSlot();
        int size = m.inv.getSize();
        if (raw == -999) { // clicking outside the window turns the page
            ItemStack cursor = e.getCursor();
            if (cursor.isEmpty() && (e.getClick() == ClickType.LEFT || e.getClick() == ClickType.RIGHT)) {
                e.setCancelled(true);
                int next = m.page + (e.getClick() == ClickType.LEFT ? 1 : -1);
                if (next >= 0 && next < m.pages) {
                    plugin.sync(() -> { if (open.get(p.getUniqueId()) == m) open(p, m.kind, next, m.viaCommand); });
                }
            }
            return;
        }
        if (e.getClick() == ClickType.DOUBLE_CLICK || (raw >= 0 && raw < size && raw >= m.unlocked)) {
            e.setCancelled(true);
            return;
        }
        if (raw >= size && e.isShiftClick()) { // vanilla could stack into locked slots, so do it ourselves
            e.setCancelled(true);
            ItemStack moving = e.getCurrentItem();
            if (moving == null || moving.isEmpty()) return;
            int left = moving.getAmount();
            for (int pass = 0; pass < 2 && left > 0; pass++) {
                for (int i = 0; i < m.unlocked && left > 0; i++) {
                    ItemStack there = m.inv.getItem(i);
                    boolean empty = there == null || there.isEmpty();
                    if (pass == 0 ? empty || !there.isSimilar(moving) : !empty) continue;
                    int add = Math.min(left, moving.getMaxStackSize() - (empty ? 0 : there.getAmount()));
                    if (add <= 0) continue;
                    m.inv.setItem(i, moving.asQuantity((empty ? 0 : there.getAmount()) + add));
                    left -= add;
                }
            }
            e.setCurrentItem(left == 0 ? null : moving.asQuantity(left));
        }
        saveSoon(p);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent e) {
        if (!(e.getInventory().getHolder(false) instanceof Menu m) || !(e.getWhoClicked() instanceof Player p)) return;
        if (p.isDead() || open.get(p.getUniqueId()) != m
                || e.getRawSlots().stream().anyMatch(s -> s < m.inv.getSize() && s >= m.unlocked)) {
            e.setCancelled(true);
            return;
        }
        saveSoon(p);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder(false) instanceof Menu m) || open.get(m.owner) != m) return;
        flush(m);
        open.remove(m.owner);
        if (e.getPlayer() instanceof Player p) saveSoon(p);
    }

    /** Covers placed ender chests and any other way of opening the vanilla one. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent e) {
        if (!(e.getPlayer() instanceof Player p) || !e.getInventory().equals(p.getEnderChest())
                || !usesEnderStorage(p)) return;
        e.setCancelled(true);
        plugin.sync(() -> open(p, Kind.ENDER, 0, false));
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent e) {
        Player p = e.getPlayer();
        Menu m = open.remove(p.getUniqueId());
        if (m != null) {
            flush(m);
            plugin.sync(p::closeInventory);
        }
        if (!e.getKeepInventory()) {
            var d = plugin.data.get(p.getUniqueId());
            int limit = plugin.ranks.extraSlots(p);
            boolean dropLocked = plugin.getConfig().getBoolean("combat.drop-locked-extra-on-death", true);
            var it = d.extra.entrySet().iterator();
            while (it.hasNext()) {
                var entry = it.next();
                if (!dropLocked && entry.getKey() >= limit) continue;
                if (!entry.getValue().containsEnchantment(Enchantment.VANISHING_CURSE)) {
                    e.getDrops().add(entry.getValue());
                }
                it.remove();
            }
            if (m != null && m.kind == Kind.EXTRA) m.inv.clear();
        }
        plugin.data.save(p.getUniqueId());
        saveSoon(p);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        Menu m = open.remove(e.getPlayer().getUniqueId());
        if (m != null) {
            flush(m);
            plugin.data.save(m.owner);
        }
    }
}
