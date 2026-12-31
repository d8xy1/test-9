package me.ctr;

import com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent;
import org.bukkit.entity.EnderPearl;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

final class Pearls implements Listener {
    private final CtrPlugin plugin;

    Pearls(CtrPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onLaunch(PlayerLaunchProjectileEvent e) {
        if (!(e.getProjectile() instanceof EnderPearl)) return;
        e.setShouldConsume(false);
        e.setCancelled(true);
        plugin.send(e.getPlayer(), "pearl-blocked");
    }

    /** Pearls already in flight, in stasis chambers, or from dispensers vanish on impact. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onHit(ProjectileHitEvent e) {
        if (!(e.getEntity() instanceof EnderPearl pearl)) return;
        e.setCancelled(true);
        pearl.remove();
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onTeleport(PlayerTeleportEvent e) {
        if (e.getCause() == PlayerTeleportEvent.TeleportCause.ENDER_PEARL) e.setCancelled(true);
    }
}
