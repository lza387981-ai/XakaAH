package ru.xaka.coins;

import net.milkbowl.vault.economy.*;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

@SuppressWarnings("deprecation")
public final class XakaCoins extends JavaPlugin implements Listener, CommandExecutor {
    private Connection db;
    private final Economy vaultProvider = new VaultProvider();
    private static final UUID SYSTEM_UUID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final long MAX_AMOUNT = 9_000_000_000_000_000L;

    @Override public void onEnable() {
        try {
            if (!getDataFolder().exists() && !getDataFolder().mkdirs()) throw new IllegalStateException("Cannot create data folder");
            db = DriverManager.getConnection("jdbc:sqlite:" + new File(getDataFolder(), "coins.db").getAbsolutePath());
            synchronized (this) {
                try (Statement s = db.createStatement()) {
                    s.execute("PRAGMA journal_mode=WAL");
                    s.execute("PRAGMA synchronous=FULL");
                    s.execute("PRAGMA busy_timeout=5000");
                    s.executeUpdate("CREATE TABLE IF NOT EXISTS accounts(uuid TEXT PRIMARY KEY, name TEXT NOT NULL, balance INTEGER NOT NULL DEFAULT 0 CHECK(balance >= 0))");
                    s.executeUpdate("CREATE TABLE IF NOT EXISTS transactions(id TEXT PRIMARY KEY, sender TEXT, receiver TEXT NOT NULL, amount INTEGER NOT NULL CHECK(amount > 0), kind TEXT NOT NULL, created_at INTEGER NOT NULL)");
                }
            }
        } catch (Exception e) {
            getLogger().severe("Database startup failed: " + e.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getServer().getServicesManager().register(Economy.class, vaultProvider, this, ServicePriority.Highest);
        Objects.requireNonNull(getCommand("pay")).setExecutor(this);
        Objects.requireNonNull(getCommand("mpay")).setExecutor(this);
        Objects.requireNonNull(getCommand("unpay")).setExecutor(this);
        Objects.requireNonNull(getCommand("balance")).setExecutor(this);
        getLogger().info("XakaCoins enabled. SQLite storage + Vault economy provider ready.");
    }

    @Override public void onDisable() {
        if (db != null) {
            getServer().getServicesManager().unregister(Economy.class, vaultProvider);
            synchronized (this) { try { db.close(); } catch (SQLException ignored) {} }
        }
    }

    private void ensureAccount(UUID id, String name) throws SQLException {
        try (PreparedStatement ps = db.prepareStatement("INSERT INTO accounts(uuid,name,balance) VALUES(?,?,0) ON CONFLICT(uuid) DO UPDATE SET name=excluded.name")) {
            ps.setString(1, id.toString()); ps.setString(2, name); ps.executeUpdate();
        }
    }

    private long balance(UUID id, String name) {
        synchronized (this) {
            try { ensureAccount(id, name);
                try (PreparedStatement ps = db.prepareStatement("SELECT balance FROM accounts WHERE uuid=?")) {
                    ps.setString(1,id.toString()); try (ResultSet rs=ps.executeQuery()) { return rs.next()?rs.getLong(1):0L; }
                }
            } catch (SQLException e) { getLogger().warning("Balance read failed: " + e.getMessage()); return 0L; }
        }
    }

    private boolean validAmount(double value) {
        return Double.isFinite(value) && value >= 1 && value <= MAX_AMOUNT && value == Math.rint(value);
    }

    private boolean transfer(UUID from, String fromName, UUID to, String toName, long amount, String kind) {
        if (amount < 1 || amount > MAX_AMOUNT || from.equals(to)) return false;
        synchronized (this) {
            try {
                db.setAutoCommit(false);
                ensureAccount(from, fromName);
                ensureAccount(to, toName);
                try (PreparedStatement debit = db.prepareStatement("UPDATE accounts SET balance=balance-? WHERE uuid=? AND balance>=?");
                     PreparedStatement credit = db.prepareStatement("UPDATE accounts SET balance=balance+? WHERE uuid=? AND balance<=?")) {
                    debit.setLong(1, amount); debit.setString(2, from.toString()); debit.setLong(3, amount);
                    if (debit.executeUpdate() != 1) { db.rollback(); return false; }
                    credit.setLong(1, amount); credit.setString(2, to.toString()); credit.setLong(3, MAX_AMOUNT-amount);
                    if (credit.executeUpdate() != 1) { db.rollback(); return false; }
                }
                try (PreparedStatement log = db.prepareStatement("INSERT INTO transactions(id,sender,receiver,amount,kind,created_at) VALUES(?,?,?,?,?,?)")) {
                    log.setString(1, UUID.randomUUID().toString()); log.setString(2, from.toString());
                    log.setString(3, to.toString()); log.setLong(4, amount); log.setString(5, kind);
                    log.setLong(6, System.currentTimeMillis()); log.executeUpdate();
                }
                db.commit();
                return true;
            } catch (Exception e) {
                try { db.rollback(); } catch (SQLException ignored) {}
                getLogger().warning("Atomic transfer failed: " + e.getMessage());
                return false;
            } finally { try { db.setAutoCommit(true); } catch (SQLException ignored) {} }
        }
    }

    private boolean mint(UUID target, String name, long amount) {
        if (amount < 1 || amount > MAX_AMOUNT) return false;
        synchronized (this) {
            try {
                db.setAutoCommit(false);
                ensureAccount(target, name);
                try (PreparedStatement ps = db.prepareStatement("UPDATE accounts SET balance=balance+? WHERE uuid=? AND balance<=?")) {
                    ps.setLong(1, amount); ps.setString(2,target.toString()); ps.setLong(3,MAX_AMOUNT-amount);
                    if (ps.executeUpdate()!=1) { db.rollback(); return false; }
                }
                try (PreparedStatement ps = db.prepareStatement("INSERT INTO transactions(id,sender,receiver,amount,kind,created_at) VALUES(?,NULL,?,?,?,?)")) {
                    ps.setString(1,UUID.randomUUID().toString()); ps.setString(2,target.toString());
                    ps.setLong(3,amount); ps.setString(4,"ADMIN_MINT"); ps.setLong(5,System.currentTimeMillis()); ps.executeUpdate();
                }
                db.commit(); return true;
            } catch (Exception e) {
                try { db.rollback(); } catch (SQLException ignored) {}
                getLogger().warning("Mint failed: " + e.getMessage()); return false;
            } finally { try { db.setAutoCommit(true); } catch (SQLException ignored) {} }
        }
    }

    private boolean unpay(UUID target, String name, long amount) {
        if (amount < 1 || amount > MAX_AMOUNT) return false;
        synchronized (this) {
            try {
                db.setAutoCommit(false);
                ensureAccount(target, name);
                try (PreparedStatement ps = db.prepareStatement("UPDATE accounts SET balance=balance-? WHERE uuid=? AND balance>=?")) {
                    ps.setLong(1, amount); ps.setString(2, target.toString()); ps.setLong(3, amount);
                    if (ps.executeUpdate() != 1) { db.rollback(); return false; }
                }
                try (PreparedStatement ps = db.prepareStatement("INSERT INTO transactions(id,sender,receiver,amount,kind,created_at) VALUES(?,?,?,?,?,?)")) {
                    ps.setString(1, UUID.randomUUID().toString());
                    ps.setString(2, target.toString());
                    ps.setString(3, SYSTEM_UUID.toString());
                    ps.setLong(4, amount);
                    ps.setString(5, "ADMIN_UNPAY");
                    ps.setLong(6, System.currentTimeMillis());
                    ps.executeUpdate();
                }
                db.commit();
                return true;
            } catch (Exception e) {
                try { db.rollback(); } catch (SQLException ignored) {}
                getLogger().warning("Admin withdrawal failed: " + e.getMessage());
                return false;
            } finally { try { db.setAutoCommit(true); } catch (SQLException ignored) {} }
        }
    }

    private OfflinePlayer findPlayer(String name) {
        Player online = Bukkit.getPlayerExact(name);
        return online != null ? online : Bukkit.getOfflinePlayer(name);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("balance")) {
            OfflinePlayer target = args.length == 0 && sender instanceof Player p ? p : args.length == 1 ? findPlayer(args[0]) : null;
            if (target == null) { sender.sendMessage("§cИспользование: /balance [ник]"); return true; }
            if (!(target.isOnline() || target.hasPlayedBefore()) && !target.getName().equalsIgnoreCase(args.length == 1 ? args[0] : "")) {
                sender.sendMessage("§cИгрок не найден."); return true;
            }
            sender.sendMessage("§5XakaCoins §8» §fБаланс §d" + target.getName() + "§f: §e" + balance(target.getUniqueId(), target.getName()) + " монет");
            return true;
        }
        if (args.length != 2) { sender.sendMessage("§cИспользование: /" + command.getName() + " <ник> <сумма>"); return true; }
        OfflinePlayer target = findPlayer(args[0]);
        if (target.getName() == null) { sender.sendMessage("§cИгрок не найден."); return true; }
        long amount;
        try { amount = Long.parseLong(args[1]); } catch (NumberFormatException e) { sender.sendMessage("§cСумма должна быть целым числом."); return true; }
        if (amount < 1 || amount > MAX_AMOUNT) { sender.sendMessage("§cСумма должна быть от 1 до " + MAX_AMOUNT + "."); return true; }

        if (command.getName().equalsIgnoreCase("unpay")) {
            if (!sender.hasPermission("xakacoins.admin")) { sender.sendMessage("§cНедостаточно прав."); return true; }
            if (!unpay(target.getUniqueId(), target.getName(), amount)) {
                sender.sendMessage("§cНе удалось забрать монеты: у игрока недостаточно средств или ошибка БД.");
                return true;
            }
            sender.sendMessage("§aСнято §e" + amount + " §aXakaCoins с игрока §f" + target.getName() + "§a.");
            if (target.isOnline()) target.getPlayer().sendMessage("§cАдминистратор снял с тебя §e" + amount + " §cXakaCoins.");
            return true;
        }

        if (command.getName().equalsIgnoreCase("mpay")) {
            if (!sender.hasPermission("xakacoins.admin")) { sender.sendMessage("§cНедостаточно прав."); return true; }
            if (!mint(target.getUniqueId(), target.getName(), amount)) { sender.sendMessage("§cНе удалось выдать монеты: превышен лимит баланса или ошибка БД."); return true; }
            sender.sendMessage("§aВыдано §e" + amount + " §aXakaCoins игроку §f" + target.getName() + "§a.");
            if (target.isOnline()) target.getPlayer().sendMessage("§aАдминистратор выдал тебе §e" + amount + " §aXakaCoins.");
            return true;
        }

        if (!(sender instanceof Player p)) { sender.sendMessage("§cКоманда доступна только игрокам."); return true; }
        if (p.getUniqueId().equals(target.getUniqueId())) { sender.sendMessage("§cНельзя переводить монеты самому себе."); return true; }
        if (!transfer(p.getUniqueId(), p.getName(), target.getUniqueId(), target.getName(), amount, "PLAYER_PAY")) {
            sender.sendMessage("§cПеревод не выполнен. Проверь баланс и повтори позже."); return true;
        }
        sender.sendMessage("§aТы отправил §e" + amount + " §aXakaCoins игроку §f" + target.getName() + "§a.");
        if (target.isOnline()) target.getPlayer().sendMessage("§aТебе пришло §e" + amount + " §aXakaCoins от §f" + p.getName() + "§a.");
        return true;
    }

    // Vault economy bridge: integer-only coins, same SQLite ledger as /pay and /mpay.
    private final class VaultProvider implements Economy {
    @Override public boolean isEnabled() { return XakaCoins.this.isEnabled(); }
    @Override public String getName() { return "XakaCoins"; }
    private UUID id(OfflinePlayer p) { return p.getUniqueId(); }
    @Override public boolean hasBankSupport() { return false; }
    @Override public int fractionalDigits() { return 0; }
    @Override public String format(double amount) { return String.format(Locale.US, "%.0f XakaCoins", amount); }
    @Override public String currencyNamePlural() { return "XakaCoins"; }
    @Override public String currencyNameSingular() { return "XakaCoin"; }
    @Override public boolean hasAccount(OfflinePlayer p) { return p != null && balance(id(p), Objects.toString(p.getName(),"player")) >= 0; }
    @Override public boolean hasAccount(String name) { return hasAccount(Bukkit.getOfflinePlayer(name)); }
    @Override public boolean hasAccount(OfflinePlayer p, String world) { return hasAccount(p); }
    @Override public boolean hasAccount(String name, String world) { return hasAccount(name); }
    @Override public double getBalance(OfflinePlayer p) { return balance(id(p), Objects.toString(p.getName(),"player")); }
    @Override public double getBalance(String name) { return getBalance(Bukkit.getOfflinePlayer(name)); }
    @Override public double getBalance(OfflinePlayer p, String world) { return getBalance(p); }
    @Override public double getBalance(String name, String world) { return getBalance(name); }
    @Override public boolean has(OfflinePlayer p, double amount) { return validAmount(amount) && getBalance(p) >= amount; }
    @Override public boolean has(String name, double amount) { return has(Bukkit.getOfflinePlayer(name), amount); }
    @Override public boolean has(OfflinePlayer p, String world, double amount) { return has(p, amount); }
    @Override public boolean has(String name, String world, double amount) { return has(name, amount); }
    private EconomyResponse response(double amount, OfflinePlayer p, boolean success) {
        double bal = p == null ? 0 : getBalance(p);
        return new EconomyResponse(amount, bal, success ? EconomyResponse.ResponseType.SUCCESS : EconomyResponse.ResponseType.FAILURE, success ? null : "Insufficient funds, invalid amount, or database error");
    }
    private boolean debitOnly(OfflinePlayer p, long amount) {
        if (p == null || amount < 1 || amount > MAX_AMOUNT) return false;
        synchronized (XakaCoins.this) {
            try {
                db.setAutoCommit(false);
                ensureAccount(p.getUniqueId(), Objects.toString(p.getName(),"player"));
                try (PreparedStatement ps = db.prepareStatement("UPDATE accounts SET balance=balance-? WHERE uuid=? AND balance>=?")) {
                    ps.setLong(1, amount); ps.setString(2, p.getUniqueId().toString()); ps.setLong(3, amount);
                    if (ps.executeUpdate() != 1) { db.rollback(); return false; }
                }
                try (PreparedStatement ps = db.prepareStatement("INSERT INTO transactions(id,sender,receiver,amount,kind,created_at) VALUES(?,?,?,?,'VAULT_WITHDRAW',?)")) {
                    ps.setString(1, UUID.randomUUID().toString()); ps.setString(2, p.getUniqueId().toString());
                    ps.setString(3, SYSTEM_UUID.toString()); ps.setLong(4, amount); ps.setLong(5, System.currentTimeMillis()); ps.executeUpdate();
                }
                db.commit(); return true;
            } catch (Exception e) {
                try { db.rollback(); } catch (SQLException ignored) {}
                getLogger().warning("Vault withdrawal failed: " + e.getMessage()); return false;
            } finally { try { db.setAutoCommit(true); } catch (SQLException ignored) {} }
        }
    }
    @Override public EconomyResponse withdrawPlayer(OfflinePlayer p, double amount) {
        boolean ok = p != null && validAmount(amount) && debitOnly(p, (long)amount);
        return response(amount, p, ok);
    }
    @Override public EconomyResponse withdrawPlayer(String name, double amount) { return withdrawPlayer(Bukkit.getOfflinePlayer(name), amount); }
    @Override public EconomyResponse withdrawPlayer(OfflinePlayer p, String world, double amount) { return withdrawPlayer(p, amount); }
    @Override public EconomyResponse withdrawPlayer(String name, String world, double amount) { return withdrawPlayer(name, amount); }
    @Override public EconomyResponse depositPlayer(OfflinePlayer p, double amount) {
        boolean ok = p != null && validAmount(amount) && mint(p.getUniqueId(), Objects.toString(p.getName(),"player"), (long)amount);
        return response(amount, p, ok);
    }
    @Override public EconomyResponse depositPlayer(String name, double amount) { return depositPlayer(Bukkit.getOfflinePlayer(name), amount); }
    @Override public EconomyResponse depositPlayer(OfflinePlayer p, String world, double amount) { return depositPlayer(p, amount); }
    @Override public EconomyResponse depositPlayer(String name, String world, double amount) { return depositPlayer(name, amount); }

    @Override public EconomyResponse createBank(String name, String player) { return bankUnsupported(); }
    @Override public EconomyResponse createBank(String name, OfflinePlayer player) { return bankUnsupported(); }
    @Override public EconomyResponse deleteBank(String name) { return bankUnsupported(); }
    @Override public EconomyResponse bankBalance(String name) { return bankUnsupported(); }
    @Override public EconomyResponse bankHas(String name, double amount) { return bankUnsupported(); }
    @Override public EconomyResponse bankWithdraw(String name, double amount) { return bankUnsupported(); }
    @Override public EconomyResponse bankDeposit(String name, double amount) { return bankUnsupported(); }
    @Override public EconomyResponse isBankOwner(String name, String player) { return bankUnsupported(); }
    @Override public EconomyResponse isBankOwner(String name, OfflinePlayer player) { return bankUnsupported(); }
    @Override public EconomyResponse isBankMember(String name, String player) { return bankUnsupported(); }
    @Override public EconomyResponse isBankMember(String name, OfflinePlayer player) { return bankUnsupported(); }
    @Override public List<String> getBanks() { return Collections.emptyList(); }
    private EconomyResponse bankUnsupported() { return new EconomyResponse(0,0,EconomyResponse.ResponseType.NOT_IMPLEMENTED,"Banks are not supported"); }
    @Override public boolean createPlayerAccount(OfflinePlayer p) { balance(id(p), Objects.toString(p.getName(),"player")); return true; }
    @Override public boolean createPlayerAccount(String name) { return createPlayerAccount(Bukkit.getOfflinePlayer(name)); }
    @Override public boolean createPlayerAccount(OfflinePlayer p, String world) { return createPlayerAccount(p); }
    @Override public boolean createPlayerAccount(String name, String world) { return createPlayerAccount(name); }
    }
}
