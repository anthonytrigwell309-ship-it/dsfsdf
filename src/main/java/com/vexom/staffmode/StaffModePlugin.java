package com.vexom.staffmode;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.*;

public class StaffModePlugin extends JavaPlugin implements Listener, CommandExecutor {

    private record Saved(Location location, GameMode mode) {}

    private final Map<UUID, Saved> staff = new HashMap<>();
    private final List<String> restricted = new ArrayList<>();
    private File dataFile;
    private YamlConfiguration data;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadRestricted();
        loadData();
        Objects.requireNonNull(getCommand("staff")).setExecutor(this);
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() {
        // Put everyone back where they came from so nobody is stuck in spectator
        for (UUID id : new ArrayList<>(staff.keySet())) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) exit(p, true);
        }
    }

    // ---------- setup ----------

    private void loadRestricted() {
        restricted.clear();
        for (String s : getConfig().getStringList("restricted-commands")) {
            String c = s.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
            if (c.startsWith("/")) c = c.substring(1);
            if (!c.isEmpty()) restricted.add(c);
        }
    }

    private void loadData() {
        dataFile = new File(getDataFolder(), "data.yml");
        data = YamlConfiguration.loadConfiguration(dataFile);
        // Leftovers here mean the server crashed while someone was in staff mode.
        // They get restored when they next join.
        for (String key : data.getKeys(false)) {
            ConfigurationSection sec = data.getConfigurationSection(key);
            if (sec == null) continue;
            Location loc = sec.getLocation("location");
            if (loc == null) continue;
            try {
                staff.put(UUID.fromString(key), new Saved(loc, GameMode.valueOf(sec.getString("mode", "SURVIVAL"))));
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private void saveData() {
        try {
            data.save(dataFile);
        } catch (IOException e) {
            getLogger().warning("Could not save data.yml: " + e.getMessage());
        }
    }

    // ---------- staff mode ----------

    private void enter(Player p) {
        Saved saved = new Saved(p.getLocation().clone(), p.getGameMode());
        staff.put(p.getUniqueId(), saved);
        data.set(p.getUniqueId() + ".location", saved.location());
        data.set(p.getUniqueId() + ".mode", saved.mode().name());
        saveData();
        p.setGameMode(GameMode.SPECTATOR);
        p.sendMessage(Component.text(getConfig().getString("messages.entered", "Staff mode ON."), NamedTextColor.GREEN));
    }

    private void exit(Player p, boolean silent) {
        Saved saved = staff.remove(p.getUniqueId());
        if (saved == null) return;
        data.set(p.getUniqueId().toString(), null);
        saveData();
        GameMode back = saved.mode() == GameMode.SPECTATOR ? GameMode.SURVIVAL : saved.mode();
        p.setGameMode(back);
        if (saved.location().getWorld() != null) p.teleport(saved.location());
        if (!silent) {
            p.sendMessage(Component.text(getConfig().getString("messages.left", "Staff mode OFF."), NamedTextColor.GREEN));
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Only players can use staff mode.");
            return true;
        }
        if (!p.hasPermission("staffmode.use")) {
            p.sendMessage(Component.text(getConfig().getString("messages.no-permission"), NamedTextColor.RED));
            return true;
        }
        if (staff.containsKey(p.getUniqueId())) exit(p, false);
        else enter(p);
        return true;
    }

    // ---------- events ----------

    /** Staff commands only work in staff mode. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (staff.containsKey(p.getUniqueId())) return;
        if (!p.hasPermission("staffmode.use") || p.hasPermission("staffmode.bypass")) return;

        String msg = e.getMessage().substring(1).trim().toLowerCase(Locale.ROOT);
        if (msg.isEmpty()) return;
        String[] parts = msg.split("\\s+");

        String base = parts[0];
        int colon = base.indexOf(':'); // handle /minecraft:gamemode
        if (colon >= 0) base = base.substring(colon + 1);

        Command cmd = Bukkit.getCommandMap().getCommand(base);
        String resolved = cmd != null ? cmd.getName().toLowerCase(Locale.ROOT) : base;

        String rest = parts.length > 1
                ? " " + String.join(" ", Arrays.copyOfRange(parts, 1, parts.length))
                : "";

        for (String entry : restricted) {
            if (matches(entry, base + rest) || matches(entry, resolved + rest)) {
                e.setCancelled(true);
                p.sendMessage(Component.text(
                        getConfig().getString("messages.not-in-staff-mode", "STAFF_ Must be in staff mode"),
                        NamedTextColor.RED));
                return;
            }
        }
    }

    private boolean matches(String entry, String line) {
        return line.equals(entry) || line.startsWith(entry + " ");
    }

    /** If staff switch out of spectator themselves (e.g. /gamemode survival), send them back too. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameMode(PlayerGameModeChangeEvent e) {
        Player p = e.getPlayer();
        Saved saved = staff.get(p.getUniqueId());
        if (saved == null || e.getNewGameMode() == GameMode.SPECTATOR) return;

        staff.remove(p.getUniqueId());
        data.set(p.getUniqueId().toString(), null);
        saveData();

        Bukkit.getScheduler().runTask(this, () -> {
            if (p.isOnline() && saved.location().getWorld() != null) {
                p.teleport(saved.location());
                p.sendMessage(Component.text(getConfig().getString("messages.left", "Staff mode OFF."), NamedTextColor.GREEN));
            }
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        exit(e.getPlayer(), true);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        // Crash leftovers: put them back where they entered
        if (staff.containsKey(e.getPlayer().getUniqueId())) exit(e.getPlayer(), true);
    }
}
