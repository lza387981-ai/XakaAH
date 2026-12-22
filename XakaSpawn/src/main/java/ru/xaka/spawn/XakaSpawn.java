package ru.xaka.spawn;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

public final class XakaSpawn extends JavaPlugin {
    private final Map<java.util.UUID, Long> rtpCooldowns = new HashMap<>();
    private World spawnWorld;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        createVoidWorld();
        getLogger().info("XakaSpawn включён.");
    }

    private void createVoidWorld() {
        String name = getConfig().getString("spawn-world.name", "XakaSpawn");
        World existing = Bukkit.getWorld(name);
        if (existing != null) {
            spawnWorld = existing;
        } else {
            WorldCreator creator = new WorldCreator(name);
            creator.environment(World.Environment.NORMAL);
            creator.generator(new VoidGenerator());
            spawnWorld = creator.createWorld();
        }
        if (spawnWorld != null) {
            spawnWorld.setGameRule(GameRule.DO_MOB_SPAWNING, false);
            spawnWorld.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
            spawnWorld.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
            spawnWorld.setTime(6000);
            spawnWorld.setStorm(false);
            spawnWorld.setSpawnLocation(0, 100, 0);
        } else {
            getLogger().severe("Не удалось создать пустой мир " + name);
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String cmd = command.getName().toLowerCase();
        if (cmd.equals("crtspawn")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(color("&cКоманду может выполнить только игрок."));
                return true;
            }
            if (!player.hasPermission("xakaspawn.setspawn")) {
                player.sendMessage(color("&cНедостаточно прав."));
                return true;
            }
            Location loc = player.getLocation();
            getConfig().set("spawn.world", loc.getWorld().getName());
            getConfig().set("spawn.x", loc.getX());
            getConfig().set("spawn.y", loc.getY());
            getConfig().set("spawn.z", loc.getZ());
            getConfig().set("spawn.yaw", loc.getYaw());
            getConfig().set("spawn.pitch", loc.getPitch());
            saveConfig();
            player.sendMessage(message("messages.spawn-set"));
            return true;
        }

        if (cmd.equals("spawn")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(color("&cКоманду может выполнить только игрок."));
                return true;
            }
            String worldName = getConfig().getString("spawn.world", "");
            World world = worldName.isBlank() ? null : Bukkit.getWorld(worldName);
            if (world == null) {
                player.sendMessage(message("messages.spawn-not-set"));
                return true;
            }
            Location target = new Location(world,
                    getConfig().getDouble("spawn.x"), getConfig().getDouble("spawn.y"),
                    getConfig().getDouble("spawn.z"),
                    (float) getConfig().getDouble("spawn.yaw"),
                    (float) getConfig().getDouble("spawn.pitch"));
            player.teleportAsync(target);
            return true;
        }

        if (cmd.equals("spawnworld")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(color("&cКоманду может выполнить только игрок."));
                return true;
            }
            if (!player.hasPermission("xakaspawn.setspawn")) {
                player.sendMessage(color("&cНедостаточно прав."));
                return true;
            }
            if (spawnWorld == null) createVoidWorld();
            if (spawnWorld == null) {
                player.sendMessage(color("&cПустой мир не удалось создать. Проверь консоль."));
                return true;
            }
            player.teleportAsync(new Location(spawnWorld, 0.5, 101, 0.5));
            player.sendMessage(message("messages.spawn-world-ready"));
            return true;
        }

        if (cmd.equals("rtp")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(color("&cКоманду может выполнить только игрок."));
                return true;
            }
            long now = System.currentTimeMillis();
            long until = rtpCooldowns.getOrDefault(player.getUniqueId(), 0L);
            if (until > now) {
                long seconds = (until - now + 999) / 1000;
                player.sendMessage(message("messages.rtp-cooldown").replace("%seconds%", String.valueOf(seconds)));
                return true;
            }
            World world = getRtpWorld();
            if (world == null) {
                player.sendMessage(color("&cНе найден основной обычный мир для RTP."));
                return true;
            }
            player.sendMessage(message("messages.rtp-search"));
            int size = Math.max(100, getConfig().getInt("rtp.area-size", 1000));
            int half = size / 2;
            int attempts = Math.max(1, getConfig().getInt("rtp.attempts", 40));
            int minDistance = Math.max(0, getConfig().getInt("rtp.min-distance-from-spawn", 100));
            Location center = world.getSpawnLocation();
            Random random = new Random();
            for (int i = 0; i < attempts; i++) {
                int x = center.getBlockX() + random.nextInt(size) - half;
                int z = center.getBlockZ() + random.nextInt(size) - half;
                if (Math.hypot(x - center.getX(), z - center.getZ()) < minDistance) continue;
                int y = world.getHighestBlockYAt(x, z) + 1;
                if (y <= world.getMinHeight() || y >= world.getMaxHeight() - 2) continue;
                Block floor = world.getBlockAt(x, y - 1, z);
                Block feet = world.getBlockAt(x, y, z);
                Block head = world.getBlockAt(x, y + 1, z);
                if (!floor.getType().isSolid() || isHazard(floor.getType())
                        || !feet.isPassable() || !head.isPassable()) continue;
                Location destination = new Location(world, x + 0.5, y, z + 0.5);
                rtpCooldowns.put(player.getUniqueId(), now + getConfig().getInt("rtp.cooldown-seconds", 30) * 1000L);
                player.teleportAsync(destination).thenAccept(success -> {
                    if (success && player.isOnline()) player.sendMessage(message("messages.rtp-success"));
                });
                return true;
            }
            player.sendMessage(message("messages.rtp-failed"));
            return true;
        }
        return false;
    }

    private World getRtpWorld() {
        for (World world : Bukkit.getWorlds()) {
            if (world.getEnvironment() == World.Environment.NORMAL
                    && !getConfig().getStringList("rtp.worlds-blacklist").contains(world.getName())) {
                return world;
            }
        }
        return null;
    }

    private boolean isHazard(Material material) {
        return material == Material.LAVA || material == Material.MAGMA_BLOCK
                || material == Material.CACTUS || material == Material.FIRE
                || material == Material.SOUL_FIRE || material == Material.CAMPFIRE
                || material == Material.SOUL_CAMPFIRE || material == Material.SWEET_BERRY_BUSH
                || material == Material.POWDER_SNOW;
    }

    private String message(String path) {
        return color(getConfig().getString("messages.prefix", "") + getConfig().getString(path, ""));
    }

    private String color(String input) {
        return ChatColor.translateAlternateColorCodes('&', input == null ? "" : input);
    }

    private static final class VoidGenerator extends ChunkGenerator {
        @Override
        public ChunkData generateChunkData(World world, Random random, int x, int z, BiomeGrid biome) {
            return createChunkData(world);
        }
    }
}
