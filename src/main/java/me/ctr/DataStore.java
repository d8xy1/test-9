package me.ctr;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.logging.Level;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

/** One YAML file per player, written atomically. Main thread only. */
final class DataStore {
    record Home(String world, double x, double y, double z, float yaw, float pitch) {}

    static final class PlayerData {
        final Map<String, Home> homes = new LinkedHashMap<>(); // creation order
        final TreeMap<Integer, ItemStack> ender = new TreeMap<>();
        final TreeMap<Integer, ItemStack> extra = new TreeMap<>();
        boolean migrated;
    }

    private final CtrPlugin plugin;
    private final Map<UUID, PlayerData> cache = new HashMap<>();

    DataStore(CtrPlugin plugin) {
        this.plugin = plugin;
    }

    private Path file(UUID id) {
        return plugin.getDataFolder().toPath().resolve("players").resolve(id + ".yml");
    }

    /** Throws if an existing file is unreadable, so it can never be overwritten with empty data. */
    PlayerData get(UUID id) {
        PlayerData cached = cache.get(id);
        if (cached != null) return cached;
        PlayerData d = new PlayerData();
        File f = file(id).toFile();
        if (f.exists()) {
            YamlConfiguration y = new YamlConfiguration();
            try {
                y.load(f);
            } catch (IOException | InvalidConfigurationException ex) {
                throw new IllegalStateException("Cannot read " + f, ex);
            }
            d.migrated = y.getBoolean("migrated");
            ConfigurationSection homes = y.getConfigurationSection("homes");
            if (homes != null) {
                for (String n : homes.getKeys(false)) {
                    ConfigurationSection h = homes.getConfigurationSection(n);
                    d.homes.put(n, new Home(h.getString("world"), h.getDouble("x"), h.getDouble("y"),
                            h.getDouble("z"), (float) h.getDouble("yaw"), (float) h.getDouble("pitch")));
                }
            }
            readItems(y.getConfigurationSection("ender"), d.ender);
            readItems(y.getConfigurationSection("extra"), d.extra);
        }
        cache.put(id, d);
        return d;
    }

    private void readItems(ConfigurationSection s, Map<Integer, ItemStack> into) {
        if (s == null) return;
        for (String k : s.getKeys(false)) {
            into.put(Integer.parseInt(k), ItemStack.deserializeBytes(Base64.getDecoder().decode(s.getString(k))));
        }
    }

    boolean save(UUID id) {
        PlayerData d = cache.get(id);
        if (d == null) return false;
        YamlConfiguration y = new YamlConfiguration();
        y.set("migrated", d.migrated);
        d.homes.forEach((n, h) -> {
            String k = "homes." + n + ".";
            y.set(k + "world", h.world());
            y.set(k + "x", h.x());
            y.set(k + "y", h.y());
            y.set(k + "z", h.z());
            y.set(k + "yaw", h.yaw());
            y.set(k + "pitch", h.pitch());
        });
        d.ender.forEach((i, it) -> y.set("ender." + i, Base64.getEncoder().encodeToString(it.serializeAsBytes())));
        d.extra.forEach((i, it) -> y.set("extra." + i, Base64.getEncoder().encodeToString(it.serializeAsBytes())));
        Path target = file(id);
        Path tmp = target.resolveSibling(id + ".tmp");
        try {
            Files.createDirectories(target.getParent());
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buf = ByteBuffer.wrap(y.saveToString().getBytes(StandardCharsets.UTF_8));
                while (buf.hasRemaining()) ch.write(buf);
                ch.force(true);
            }
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return true;
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "Could not save data for " + id, ex);
            return false;
        }
    }
}
