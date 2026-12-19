package it.smp.cooldowns;

import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityEvent;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public final class SmpCooldowns extends JavaPlugin implements Listener {

    private static final String BYPASS = "smpcooldowns.bypass";

    /** UUID -> millisecondo di fine cooldown del Lunge */
    private final Map<UUID, Long> lungeExpiry = new HashMap<>();
    /** UUID -> tick dell'ultimo swing (usato per riconoscere il lunge) */
    private final Map<UUID, Integer> lastSwing = new HashMap<>();

    private boolean lungeEventAvailable = false;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
        lungeEventAvailable = tryRegisterLungeEvent();
        getLogger().info(lungeEventAvailable
                ? "EntityLungeEvent trovato: uso l'evento nativo."
                : "EntityLungeEvent non presente: uso il metodo con PlayerVelocityEvent.");
    }

    /** Su Paper recenti (26.x) esiste EntityLungeEvent: lo registriamo via reflection. */
    @SuppressWarnings("unchecked")
    private boolean tryRegisterLungeEvent() {
        try {
            Class<? extends Event> clazz = (Class<? extends Event>)
                    Class.forName("io.papermc.paper.event.entity.EntityLungeEvent");
            getServer().getPluginManager().registerEvent(clazz, this, EventPriority.HIGH, (listener, event) -> {
                if (!(event instanceof EntityEvent ee) || !(event instanceof Cancellable c)) return;
                Entity entity = ee.getEntity();
                if (!(entity instanceof Player p)) return;
                int level = lungeLevel(p.getInventory().getItemInMainHand());
                if (level <= 0) return;
                if (!tryLunge(p, level)) c.setCancelled(true);
            }, this, true);
            return true;
        } catch (ClassNotFoundException ex) {
            return false;
        }
    }

    // ───────────────────────── MACE ─────────────────────────

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMaceHit(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player p)) return;
        if (e.getCause() != DamageCause.ENTITY_ATTACK) return;
        if (p.getInventory().getItemInMainHand().getType() != Material.MACE) return;
        if (p.hasPermission(BYPASS)) return;

        int remaining = p.getCooldown(Material.MACE);
        if (remaining > 0) {
            e.setCancelled(true);
            sendMessage(p, "messages.mace-cooldown", remaining * 50L);
            return;
        }

        int ticks = (int) Math.round(getConfig().getDouble("cooldowns.mace", 10) * 20);
        if (ticks > 0) p.setCooldown(Material.MACE, ticks); // mostra anche la barra del cooldown
    }

    // ───────────────────────── LUNGE ─────────────────────────

    @EventHandler(ignoreCancelled = true)
    public void onSwing(PlayerAnimationEvent e) {
        lastSwing.put(e.getPlayer().getUniqueId(), Bukkit.getCurrentTick());
    }

    /**
     * Fallback per 1.21.11: il Lunge è una spinta in avanti subito dopo uno swing con una
     * spear incantata. Se il giocatore è in cooldown, annulliamo la velocità.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onVelocity(PlayerVelocityEvent e) {
        if (lungeEventAvailable) return;

        Player p = e.getPlayer();
        int level = lungeLevel(p.getInventory().getItemInMainHand());
        if (level <= 0) return;

        Integer swing = lastSwing.get(p.getUniqueId());
        if (swing == null || Bukkit.getCurrentTick() - swing > 2) return;

        Vector horizontal = e.getVelocity().clone().setY(0);
        Vector look = p.getLocation().getDirection().setY(0);
        if (horizontal.lengthSquared() < 0.01 || look.lengthSquared() < 1.0E-6) return;
        if (horizontal.normalize().dot(look.normalize()) < 0.8) return; // spinta non in avanti: non è un lunge

        if (!tryLunge(p, level)) e.setCancelled(true);
    }

    /** @return true se il lunge è permesso (e fa partire il cooldown), false se bloccato */
    private boolean tryLunge(Player p, int level) {
        if (p.hasPermission(BYPASS)) return true;

        long now = System.currentTimeMillis();
        Long expiry = lungeExpiry.get(p.getUniqueId());
        if (expiry != null && expiry > now) {
            sendMessage(p, "messages.lunge-cooldown", expiry - now);
            return false;
        }

        double seconds = getConfig().getDouble("cooldowns.lunge-" + Math.min(level, 3), 10);
        if (seconds > 0) lungeExpiry.put(p.getUniqueId(), now + (long) (seconds * 1000));
        return true;
    }

    private int lungeLevel(ItemStack item) {
        if (item == null || !item.getType().name().endsWith("_SPEAR")) return 0;
        return item.getEnchantmentLevel(Enchantment.LUNGE);
    }

    // ───────────────────────── Utility ─────────────────────────

    private void sendMessage(Player p, String path, long millis) {
        String raw = getConfig().getString(path, "");
        if (raw.isEmpty()) return;
        String time = String.format(Locale.US, "%.1fs", millis / 1000.0);
        p.sendActionBar(LegacyComponentSerializer.legacyAmpersand().deserialize(raw.replace("%time%", time)));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        lastSwing.remove(e.getPlayer().getUniqueId());
        // il cooldown del lunge resta salvato, così non si aggira con il relog
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            sender.sendMessage("§aSmpCooldowns: configurazione ricaricata.");
            return true;
        }
        sender.sendMessage("§eUso: /" + label + " reload");
        return true;
    }
}
