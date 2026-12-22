package ru.xaka.hud;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Statistic;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;
import java.util.UUID;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class XakaHUD extends JavaPlugin implements Listener {
    private final Map<UUID, Scoreboard> boards = new ConcurrentHashMap<>();
    private Economy economy;
    private int taskId = -1;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
        setupEconomy();
        long interval = Math.max(20L, getConfig().getLong("update-interval-ticks", 40L));
        taskId = Bukkit.getScheduler().scheduleSyncRepeatingTask(this, this::updateAll, 1L, interval);
        for (Player player : Bukkit.getOnlinePlayers()) {
            createBoard(player);
            updateBoard(player);
        }
        if (getCommand("xakahud") != null) {
            getCommand("xakahud").setExecutor((sender, command, label, args) -> {
                if (!sender.hasPermission("xakahud.admin")) {
                    sender.sendMessage(ChatColor.RED + "Недостаточно прав.");
                    return true;
                }
                if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
                    reloadConfig();
                    setupEconomy();
                    updateAll();
                    sender.sendMessage(ChatColor.GREEN + "XakaHUD: конфигурация перезагружена.");
                } else {
                    sender.sendMessage(ChatColor.YELLOW + "Использование: /xakahud reload");
                }
                return true;
            });
        }
        getLogger().info("XakaHUD включён.");
    }

    @Override
    public void onDisable() {
        if (taskId != -1) Bukkit.getScheduler().cancelTask(taskId);
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.setScoreboard(Bukkit.getScoreboardManager().getMainScoreboard());
        }
        boards.clear();
    }

    private void setupEconomy() {
        economy = null;
        if (!getConfig().getBoolean("show-coins", true)) return;
        RegisteredServiceProvider<Economy> registration =
                getServer().getServicesManager().getRegistration(Economy.class);
        if (registration != null) economy = registration.getProvider();
        if (economy == null) getLogger().warning("Vault-экономика не найдена. Строка монет будет показывать «нет».");
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        createBoard(event.getPlayer());
        updateBoard(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        boards.remove(event.getPlayer().getUniqueId());
    }

    private void createBoard(Player player) {
        Scoreboard scoreboard = Bukkit.getScoreboardManager().getNewScoreboard();
        Objective objective = scoreboard.registerNewObjective("xakahud", "dummy",
                ChatColor.LIGHT_PURPLE + "" + ChatColor.BOLD + getConfig().getString("server-name", "XakaWorld"));
        objective.setDisplaySlot(DisplaySlot.SIDEBAR);
        objective.setDisplayName(ChatColor.LIGHT_PURPLE + "" + ChatColor.BOLD +
                getConfig().getString("server-name", "XakaWorld"));

        addLine(scoreboard, objective, "§7Ник: §f" + trim(player.getName(), 28), 4, "nick");
        addLine(scoreboard, objective, "§cУбийства: §f0", 3, "kills");
        addLine(scoreboard, objective, "§6Монеты: §f0", 2, "coins");
        addLine(scoreboard, objective, "§aОнлайн: §f0/0", 1, "online");
        player.setScoreboard(scoreboard);
        boards.put(player.getUniqueId(), scoreboard);
    }

    private void addLine(Scoreboard scoreboard, Objective objective, String text, int score, String key) {
        String entry = ChatColor.values()[score + 1].toString() + ChatColor.RESET;
        Team team = scoreboard.registerNewTeam(key);
        team.addEntry(entry);
        team.setPrefix(text);
        objective.getScore(entry).setScore(score);
    }

    private void updateAll() {
        for (Player player : Bukkit.getOnlinePlayers()) updateBoard(player);
    }

    private void updateBoard(Player player) {
        Scoreboard scoreboard = boards.get(player.getUniqueId());
        if (scoreboard == null) {
            createBoard(player);
            scoreboard = boards.get(player.getUniqueId());
        }
        setLine(scoreboard, "nick", "§7Ник: §f" + trim(player.getName(), 28));
        int kills = player.getStatistic(Statistic.PLAYER_KILLS);
        setLine(scoreboard, "kills", "§cУбийства: §f" + kills);
        String balance = "нет";
        if (economy != null) {
            try {
                double amount = economy.getBalance(player);
                DecimalFormat format = new DecimalFormat(
                        getConfig().getString("coins-format", "#,##0"),
                        DecimalFormatSymbols.getInstance(Locale.US));
                balance = format.format(amount);
            } catch (Exception ex) {
                getLogger().warning("Не удалось получить баланс " + player.getName() + ": " + ex.getMessage());
            }
        }
        setLine(scoreboard, "coins", "§6Монеты: §f" + balance);
        setLine(scoreboard, "online", "§aОнлайн: §f" +
                Bukkit.getOnlinePlayers().size() + "/" + Bukkit.getMaxPlayers());
    }

    private void setLine(Scoreboard scoreboard, String teamName, String text) {
        Team team = scoreboard.getTeam(teamName);
        if (team != null) team.setPrefix(trim(text, 64));
    }

    private String trim(String value, int maxLength) {
        if (value == null) return "";
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
