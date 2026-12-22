package ru.xaka.auth;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.File;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class XakaAuth extends JavaPlugin implements Listener, CommandExecutor {
    private static final int TIMEOUT_SECONDS = 60;
    private static final int MAX_ATTEMPTS = 2;
    private static final int HASH_ITERATIONS = 160_000;
    private static final int HASH_BITS = 256;
    private static final int MIN_PASSWORD_LENGTH = 6;
    private final SecureRandom random = new SecureRandom();
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, String> passwordHashes = new HashMap<>();
    private File usersFile;
    private YamlConfiguration users;
    private File locationsFile;
    private YamlConfiguration locations;
    private Location authSpawn;

    @Override public void onEnable() {
        saveDefaultConfig();
        usersFile = new File(getDataFolder(), "users.yml");
        locationsFile = new File(getDataFolder(), "locations.yml");
        users = YamlConfiguration.loadConfiguration(usersFile);
        locations = YamlConfiguration.loadConfiguration(locationsFile);
        for (String key : users.getKeys(false)) {
            String hash = users.getString(key + ".hash");
            if (hash != null) passwordHashes.put(UUID.fromString(key), hash);
        }
        authSpawn = loadLocation(getConfig().getConfigurationSection("spawn"));
        Objects.requireNonNull(getCommand("reg")).setExecutor(this);
        Objects.requireNonNull(getCommand("login")).setExecutor(this);
        Objects.requireNonNull(getCommand("regspawn")).setExecutor(this);
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("XakaAuth enabled. Registered accounts: " + passwordHashes.size());
    }

    @Override public void onDisable() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            Session session = sessions.get(player.getUniqueId());
            if (session != null && session.returnLocation != null)
                saveLastLocation(player.getUniqueId(), session.returnLocation);
        }
        saveUsers();
        saveLocations();
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if (name.equals("regspawn")) {
            if (!(sender instanceof Player player)) { sender.sendMessage("Эту команду может выполнить только игрок."); return true; }
            if (!player.hasPermission("xakaauth.admin")) { player.sendMessage("§cНет прав."); return true; }
            authSpawn = player.getLocation().clone();
            getConfig().set("spawn.world", authSpawn.getWorld().getName());
            getConfig().set("spawn.x", authSpawn.getX());
            getConfig().set("spawn.y", authSpawn.getY());
            getConfig().set("spawn.z", authSpawn.getZ());
            getConfig().set("spawn.yaw", authSpawn.getYaw());
            getConfig().set("spawn.pitch", authSpawn.getPitch());
            saveConfig();
            player.sendMessage("§aТочка авторизации установлена.");
            return true;
        }
        if (!(sender instanceof Player player)) { sender.sendMessage("Команда доступна только игроку."); return true; }
        Session session = sessions.get(player.getUniqueId());
        if (session == null) { player.sendMessage("§aВы уже авторизованы."); return true; }

        if (name.equals("reg")) {
            if (passwordHashes.containsKey(player.getUniqueId())) { player.sendMessage("§cАккаунт уже зарегистрирован. Используйте /login."); return true; }
            if (args.length != 2) { player.sendMessage("§eИспользование: /reg <пароль> <пароль>"); return true; }
            if (!args[0].equals(args[1])) { player.sendMessage("§cПароли не совпадают."); return true; }
            if (args[0].length() < MIN_PASSWORD_LENGTH || args[0].length() > 64) { player.sendMessage("§cПароль должен содержать от 6 до 64 символов."); return true; }
            passwordHashes.put(player.getUniqueId(), hashPassword(args[0]));
            users.set(player.getUniqueId() + ".name", player.getName());
            users.set(player.getUniqueId() + ".hash", passwordHashes.get(player.getUniqueId()));
            saveUsers();
            finishAuthentication(player, session);
            player.sendMessage("§aРегистрация успешна!");
            return true;
        }
        if (name.equals("login")) {
            if (!passwordHashes.containsKey(player.getUniqueId())) { player.sendMessage("§cСначала зарегистрируйтесь: /reg пароль пароль"); return true; }
            if (args.length != 1) { player.sendMessage("§eИспользование: /login <пароль>"); return true; }
            if (!verifyPassword(args[0], passwordHashes.get(player.getUniqueId()))) {
                session.attempts++;
                player.sendMessage("§cНеверный пароль. Осталось попыток: " + Math.max(0, MAX_ATTEMPTS - session.attempts));
                if (session.attempts >= MAX_ATTEMPTS) {
                    player.kickPlayer("§cДве неверные попытки входа.");
                }
                return true;
            }
            finishAuthentication(player, session);
            player.sendMessage("§aВы успешно вошли!");
            return true;
        }
        return true;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (sessions.containsKey(player.getUniqueId())) return;
        Location back = loadLastLocation(player.getUniqueId());
        if (back == null || back.getWorld() == null) back = player.getLocation().clone();
        Session session = new Session(back);
        sessions.put(player.getUniqueId(), session);
        if (authSpawn != null && authSpawn.getWorld() != null) player.teleport(authSpawn);
        player.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, 20 * 60 * 10, 0, false, false, false));
        player.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, 20 * 60 * 10, 0, false, false, false));
        player.sendMessage("§6Добро пожаловать! " + (passwordHashes.containsKey(player.getUniqueId())
                ? "Введите §e/login <пароль>" : "Зарегистрируйтесь: §e/reg <пароль> <пароль>"));
        session.timeoutTask = Bukkit.getScheduler().runTaskLater(this, () -> {
            if (sessions.containsKey(player.getUniqueId()) && player.isOnline())
                player.kickPlayer("§cВремя на авторизацию истекло (1 минута).");
        }, 20L * TIMEOUT_SECONDS);
    }

    @EventHandler public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        Session session = sessions.remove(id);
        if (session != null) {
            if (session.timeoutTask != null) session.timeoutTask.cancel();
            saveLastLocation(id, session.returnLocation);
        } else saveLastLocation(id, event.getPlayer().getLocation());
        saveLocations();
    }

    private void finishAuthentication(Player player, Session session) {
        sessions.remove(player.getUniqueId());
        if (session.timeoutTask != null) session.timeoutTask.cancel();
        player.removePotionEffect(PotionEffectType.INVISIBILITY);
        player.removePotionEffect(PotionEffectType.DARKNESS);
        if (session.returnLocation != null && session.returnLocation.getWorld() != null)
            player.teleport(session.returnLocation);
        player.setFallDistance(0);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onMove(PlayerMoveEvent event) {
        if (!isLocked(event.getPlayer()) || event.getTo() == null) return;
        Location from = event.getFrom(), to = event.getTo();
        if (from.getX() != to.getX() || from.getY() != to.getY() || from.getZ() != to.getZ())
            event.setTo(from);
    }
    @EventHandler(priority = EventPriority.HIGHEST) public void onInteract(PlayerInteractEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onInteractEntity(PlayerInteractEntityEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onInteractAt(PlayerInteractAtEntityEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onInventoryOpen(InventoryOpenEvent e) { if (e.getPlayer() instanceof Player p && isLocked(p)) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onInventory(InventoryClickEvent e) { if (e.getWhoClicked() instanceof Player p && isLocked(p)) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onInventoryDrag(InventoryDragEvent e) { if (e.getWhoClicked() instanceof Player p && isLocked(p)) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onDrop(PlayerDropItemEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onSwap(PlayerSwapHandItemsEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onHeld(PlayerItemHeldEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onSneak(PlayerToggleSneakEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onSprint(PlayerToggleSprintEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onBreak(BlockBreakEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onPlace(BlockPlaceEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onDamage(EntityDamageEvent e) { if (e.getEntity() instanceof Player p && isLocked(p)) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onAttack(EntityDamageByEntityEvent e) { if (e.getDamager() instanceof Player p && isLocked(p)) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onConsume(PlayerItemConsumeEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onFish(PlayerFishEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onVehicleEnter(VehicleEnterEvent e) { if (e.getEntered() instanceof Player p && isLocked(p)) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onRespawn(PlayerRespawnEvent e) {
        if (isLocked(e.getPlayer()) && authSpawn != null && authSpawn.getWorld() != null) e.setRespawnLocation(authSpawn);
    }
    @EventHandler(priority = EventPriority.HIGHEST) public void onPickup(EntityPickupItemEvent e) { if (e.getEntity() instanceof Player p && isLocked(p)) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onCommand(PlayerCommandPreprocessEvent e) {
        if (!isLocked(e.getPlayer())) return;
        String cmd = e.getMessage().split(" ")[0].toLowerCase(Locale.ROOT);
        if (!cmd.equals("/reg") && !cmd.equals("/login") && !cmd.equals("/l")) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) public void onChat(AsyncPlayerChatEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void onPaperChat(AsyncChatEvent e) { if (isLocked(e.getPlayer())) e.setCancelled(true); }

    private boolean isLocked(Player p) { return sessions.containsKey(p.getUniqueId()); }
    private String hashPassword(String password) {
        byte[] salt = new byte[16]; random.nextBytes(salt);
        byte[] hash = pbkdf2(password.toCharArray(), salt);
        return "pbkdf2$" + HASH_ITERATIONS + "$" + Base64.getEncoder().encodeToString(salt) + "$" + Base64.getEncoder().encodeToString(hash);
    }
    private boolean verifyPassword(String password, String encoded) {
        try {
            String[] parts = encoded.split("\\$");
            if (parts.length != 4 || !parts[0].equals("pbkdf2")) return false;
            int iterations = Integer.parseInt(parts[1]);
            byte[] salt = Base64.getDecoder().decode(parts[2]);
            byte[] expected = Base64.getDecoder().decode(parts[3]);
            return MessageDigest.isEqual(expected, pbkdf2(password.toCharArray(), salt, iterations));
        } catch (Exception ex) { return false; }
    }
    private byte[] pbkdf2(char[] password, byte[] salt) { return pbkdf2(password, salt, HASH_ITERATIONS); }
    private byte[] pbkdf2(char[] password, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, HASH_BITS);
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(); }
        catch (Exception ex) { throw new IllegalStateException("Password hashing unavailable", ex); }
        finally { spec.clearPassword(); Arrays.fill(password, '\0'); }
    }
    private void saveUsers() {
        for (Map.Entry<UUID, String> entry : passwordHashes.entrySet()) users.set(entry.getKey() + ".hash", entry.getValue());
        try { users.save(usersFile); } catch (IOException e) { getLogger().severe("Could not save users.yml: " + e.getMessage()); }
    }
    private void saveLastLocation(UUID id, Location loc) {
        if (loc == null || loc.getWorld() == null) return;
        String path = id.toString();
        locations.set(path + ".world", loc.getWorld().getName());
        locations.set(path + ".x", loc.getX()); locations.set(path + ".y", loc.getY()); locations.set(path + ".z", loc.getZ());
        locations.set(path + ".yaw", loc.getYaw()); locations.set(path + ".pitch", loc.getPitch());
    }
    private Location loadLastLocation(UUID id) { return loadLocation(locations.getConfigurationSection(id.toString())); }
    private void saveLocations() { try { locations.save(locationsFile); } catch (IOException e) { getLogger().severe("Could not save locations.yml: " + e.getMessage()); } }
    private Location loadLocation(org.bukkit.configuration.ConfigurationSection section) {
        if (section == null) return null;
        World world = Bukkit.getWorld(section.getString("world", ""));
        if (world == null) return null;
        return new Location(world, section.getDouble("x"), section.getDouble("y"), section.getDouble("z"),
                (float)section.getDouble("yaw"), (float)section.getDouble("pitch"));
    }
    private static final class Session {
        final Location returnLocation; int attempts; BukkitTask timeoutTask;
        Session(Location returnLocation) { this.returnLocation = returnLocation.clone(); }
    }
}