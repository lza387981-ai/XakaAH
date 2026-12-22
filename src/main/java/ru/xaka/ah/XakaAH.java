package ru.xaka.ah;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.io.BukkitObjectInputStream;
import org.bukkit.util.io.BukkitObjectOutputStream;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class XakaAH extends JavaPlugin implements Listener, CommandExecutor {
    private Connection db;
    private NamespacedKey listingKey;
    private final Map<UUID, MenuState> menus = new ConcurrentHashMap<>();
    private Economy vault;
    private XakaEconomy customEconomy;

    private record MenuState(boolean mine, int page) {}
    private record Listing(long id, UUID seller, String sellerName, double price, ItemStack item) {}

    @Override public void onEnable() {
        listingKey = new NamespacedKey(this, "listing_id");
        try {
            if (!getDataFolder().exists() && !getDataFolder().mkdirs()) throw new IOException("Cannot create plugin folder");
            db = DriverManager.getConnection("jdbc:sqlite:" + new File(getDataFolder(), "auction.db").getAbsolutePath());
            try (Statement s = db.createStatement()) {
                s.executeUpdate("PRAGMA journal_mode=WAL");
                s.executeUpdate("PRAGMA foreign_keys=ON");
                s.executeUpdate("CREATE TABLE IF NOT EXISTS listings(id INTEGER PRIMARY KEY AUTOINCREMENT, seller TEXT NOT NULL, seller_name TEXT NOT NULL, price REAL NOT NULL, item TEXT NOT NULL, status TEXT NOT NULL DEFAULT 'ACTIVE', created_at INTEGER NOT NULL)");
                s.executeUpdate("CREATE TABLE IF NOT EXISTS pending_items(id INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL, item TEXT NOT NULL)");
            }
        } catch (Exception e) { getLogger().severe("Database startup failed: " + e.getMessage()); getServer().getPluginManager().disablePlugin(this); return; }

        if (getServer().getPluginManager().getPlugin("Vault") != null) {
            RegisteredServiceProvider<Economy> rsp = getServer().getServicesManager().getRegistration(Economy.class);
            if (rsp != null) vault = rsp.getProvider();
        }
        customEconomy = getServer().getServicesManager().load(XakaEconomy.class);
        getCommand("ah").setExecutor(this);
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("XakaAH enabled. Economy: " + (customEconomy != null ? "XakaEconomy API" : vault != null ? "Vault" : "not connected"));
    }

    @Override public void onDisable() {
        try { if (db != null && !db.isClosed()) db.close(); } catch (SQLException ignored) {}
    }

    private String color(String s) { return ChatColor.translateAlternateColorCodes('&', s); }
    private void msg(Player p, String s) { p.sendMessage(color("&8[&5XakaAH&8] &f" + s)); }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) { sender.sendMessage("Only players can use this command."); return true; }
        if (args.length == 0) { openMenu(p, false, 0); return true; }
        if (args[0].equalsIgnoreCase("sell")) {
            if (args.length != 2) { msg(p, "&cИспользование: /ah sell <цена>"); return true; }
            double price;
            try { price = Double.parseDouble(args[1]); } catch (NumberFormatException e) { msg(p, "&cУкажи корректную цену."); return true; }
            if (!Double.isFinite(price) || price <= 0 || price > 1_000_000_000) { msg(p, "&cЦена должна быть больше 0 и не выше 1 000 000 000."); return true; }
            ItemStack hand = p.getInventory().getItemInMainHand();
            if (hand.getType().isAir()) { msg(p, "&cВозьми предмет в основную руку."); return true; }
            ItemStack listed = hand.clone();
            try {
                long id = insertListing(p, price, listed);
                hand.setAmount(hand.getAmount() - 1);
                msg(p, "&aПредмет выставлен! &7ID: &f#" + id + " &7Цена: &f" + money(price));
            } catch (Exception e) { getLogger().warning("Could not list item: " + e.getMessage()); msg(p, "&cНе удалось выставить предмет. Он остался у тебя."); }
            return true;
        }
        if (args[0].equalsIgnoreCase("reload") && p.hasPermission("xakaah.admin")) {
            customEconomy = getServer().getServicesManager().load(XakaEconomy.class);
            RegisteredServiceProvider<Economy> rsp = getServer().getServicesManager().getRegistration(Economy.class);
            vault = rsp == null ? null : rsp.getProvider();
            msg(p, "&aЭкономика обновлена."); return true;
        }
        msg(p, "&7Команды: &f/ah &7и &f/ah sell <цена>"); return true;
    }

    private long insertListing(Player p, double price, ItemStack item) throws Exception {
        synchronized (db) {
            try (PreparedStatement ps = db.prepareStatement("INSERT INTO listings(seller,seller_name,price,item,status,created_at) VALUES(?,?,?,?, 'ACTIVE',?)", Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, p.getUniqueId().toString()); ps.setString(2, p.getName()); ps.setDouble(3, price);
                ps.setString(4, encode(item)); ps.setLong(5, System.currentTimeMillis()); ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) { if (rs.next()) return rs.getLong(1); }
            }
        }
        throw new SQLException("No listing ID returned");
    }

    private String money(double amount) {
        if (customEconomy != null) return customEconomy.format(amount);
        return vault != null ? vault.format(amount) : String.format(Locale.US, "%.2f", amount);
    }

    private boolean hasMoney(Player p, double amount) {
        if (customEconomy != null) return customEconomy.has(p.getUniqueId(), amount);
        return vault != null && vault.has(p, amount);
    }
    private boolean takeMoney(Player p, double amount) {
        if (customEconomy != null) return customEconomy.withdraw(p.getUniqueId(), amount);
        return vault != null && vault.withdrawPlayer(p, amount).transactionSuccess();
    }
    private boolean giveMoney(UUID id, double amount) {
        if (customEconomy != null) return customEconomy.deposit(id, amount);
        if (vault != null) return vault.depositPlayer(Bukkit.getOfflinePlayer(id), amount).transactionSuccess();
        return false;
    }

    private void openMenu(Player p, boolean mine, int page) {
        String title = color(mine ? "&0XakaAH &8| &dМои товары" : "&0XakaAH &8| &dАукцион");
        Inventory inv = Bukkit.createInventory(null, 54, title);
        ItemStack pane = named(Material.GRAY_STAINED_GLASS_PANE, " ");
        for (int i = 45; i < 54; i++) inv.setItem(i, pane);
        inv.setItem(45, named(Material.ARROW, "&e← Назад"));
        inv.setItem(49, named(mine ? Material.CHEST : Material.PLAYER_HEAD, mine ? "&dАукцион" : "&dМои товары"));
        inv.setItem(53, named(Material.ARROW, "&eВперёд →"));
        List<Listing> all = loadListings(mine ? p.getUniqueId() : null);
        int start = page * 45;
        for (int i = 0; i < 45 && start + i < all.size(); i++) {
            Listing l = all.get(start + i);
            ItemStack display = l.item().clone();
            ItemMeta meta = display.getItemMeta();
            List<String> lore = meta.hasLore() && meta.getLore() != null ? new ArrayList<>(meta.getLore()) : new ArrayList<>();
            lore.add(color("&8&m----------------"));
            lore.add(color("&7Продавец: &f" + l.sellerName()));
            lore.add(color("&7Цена: &a" + money(l.price())));
            lore.add(color(mine ? "&eНажми, чтобы снять с продажи" : l.seller().equals(p.getUniqueId()) ? "&cЭто твой товар" : "&aНажми, чтобы купить"));
            meta.setLore(lore);
            meta.getPersistentDataContainer().set(listingKey, PersistentDataType.LONG, l.id());
            display.setItemMeta(meta);
            inv.setItem(i, display);
        }
        if (all.isEmpty()) inv.setItem(22, named(Material.BARRIER, mine ? "&7У тебя пока нет товаров" : "&7Аукцион пока пуст"));
        p.openInventory(inv);
        menus.put(p.getUniqueId(), new MenuState(mine, page));
    }

    private List<Listing> loadListings(UUID owner) {
        List<Listing> out = new ArrayList<>();
        String sql = owner == null ? "SELECT * FROM listings WHERE status='ACTIVE' ORDER BY created_at DESC" : "SELECT * FROM listings WHERE status='ACTIVE' AND seller=? ORDER BY created_at DESC";
        synchronized (db) {
            try (PreparedStatement ps = db.prepareStatement(sql)) {
                if (owner != null) ps.setString(1, owner.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) out.add(new Listing(rs.getLong("id"), UUID.fromString(rs.getString("seller")), rs.getString("seller_name"), rs.getDouble("price"), decode(rs.getString("item"))));
                }
            } catch (Exception e) { getLogger().warning("Listing read failed: " + e.getMessage()); }
        }
        return out;
    }

    @EventHandler public void onClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p) || !menus.containsKey(p.getUniqueId())) return;
        e.setCancelled(true);
        if (e.getClickedInventory() == null || e.getClickedInventory() != e.getView().getTopInventory()) return;
        int slot = e.getRawSlot(); MenuState state = menus.get(p.getUniqueId());
        if (slot == 45) { openMenu(p, state.mine(), Math.max(0, state.page() - 1)); return; }
        if (slot == 53) { openMenu(p, state.mine(), state.page() + 1); return; }
        if (slot == 49) { openMenu(p, !state.mine(), 0); return; }
        if (slot < 0 || slot >= 45) return;
        ItemStack clicked = e.getCurrentItem();
        if (clicked == null || !clicked.hasItemMeta()) return;
        Long id = clicked.getItemMeta().getPersistentDataContainer().get(listingKey, PersistentDataType.LONG);
        if (id == null) return;
        Listing listing = findListing(id);
        if (listing == null) { msg(p, "&cЭтот лот уже недоступен."); openMenu(p, state.mine(), state.page()); return; }
        if (listing.seller().equals(p.getUniqueId())) {
            if (withdrawListing(listing, p)) { msg(p, "&aЛот снят. Предмет возвращён."); openMenu(p, true, state.page()); }
            else msg(p, "&cНе удалось снять лот. Попробуй ещё раз.");
        } else if (state.mine()) {
            msg(p, "&cЭто не твой лот.");
        } else buyListing(p, listing, state);
    }

    private Listing findListing(long id) {
        synchronized (db) {
            try (PreparedStatement ps = db.prepareStatement("SELECT * FROM listings WHERE id=? AND status='ACTIVE'")) {
                ps.setLong(1, id); try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) return new Listing(id, UUID.fromString(rs.getString("seller")), rs.getString("seller_name"), rs.getDouble("price"), decode(rs.getString("item")));
                }
            } catch (Exception e) { getLogger().warning("Listing lookup failed: " + e.getMessage()); }
        }
        return null;
    }

    private boolean withdrawListing(Listing l, Player p) {
        synchronized (db) {
            try {
                db.setAutoCommit(false);
                try (PreparedStatement ps = db.prepareStatement("UPDATE listings SET status='WITHDRAWN' WHERE id=? AND seller=? AND status='ACTIVE'")) {
                    ps.setLong(1, l.id()); ps.setString(2, p.getUniqueId().toString());
                    if (ps.executeUpdate() != 1) { db.rollback(); return false; }
                }
                db.commit();
            } catch (Exception e) { try { db.rollback(); } catch (SQLException ignored) {} return false; }
            finally { try { db.setAutoCommit(true); } catch (SQLException ignored) {} }
        }
        deliver(p.getUniqueId(), l.item());
        return true;
    }

    private void buyListing(Player buyer, Listing l, MenuState state) {
        if (customEconomy == null && vault == null) { msg(buyer, "&cЭкономика не подключена. Подключи Vault или XakaCoins."); return; }
        if (!hasMoney(buyer, l.price())) { msg(buyer, "&cНедостаточно средств. Цена: &f" + money(l.price())); return; }
        synchronized (db) {
            try (PreparedStatement ps = db.prepareStatement("UPDATE listings SET status='SOLD' WHERE id=? AND status='ACTIVE'")) {
                ps.setLong(1, l.id());
                if (ps.executeUpdate() != 1) { msg(buyer, "&cЛот уже купили или сняли."); openMenu(buyer, state.mine(), state.page()); return; }
            } catch (SQLException ex) { msg(buyer, "&cОшибка базы данных."); return; }
        }
        if (!takeMoney(buyer, l.price())) {
            setActive(l.id()); msg(buyer, "&cОплата не прошла, лот возвращён в аукцион."); return;
        }
        if (!giveMoney(l.seller(), l.price())) {
            giveMoney(buyer.getUniqueId(), l.price()); setActive(l.id());
            msg(buyer, "&cНе удалось перечислить оплату продавцу. Покупка отменена."); return;
        }
        deliver(buyer.getUniqueId(), l.item());
        msg(buyer, "&aПокупка успешна! &7Предмет доставлен или сохранён для выдачи.");
        Player seller = Bukkit.getPlayer(l.seller());
        if (seller != null) msg(seller, "&aТвой товар купили за &f" + money(l.price()) + "&a.");
        openMenu(buyer, state.mine(), state.page());
    }

    private void setActive(long id) {
        synchronized (db) { try (PreparedStatement ps = db.prepareStatement("UPDATE listings SET status='ACTIVE' WHERE id=? AND status='SOLD'")) { ps.setLong(1,id); ps.executeUpdate(); } catch (SQLException ignored) {} }
    }

    private void deliver(UUID owner, ItemStack item) {
        Player online = Bukkit.getPlayer(owner);
        if (online != null) {
            Map<Integer, ItemStack> overflow = online.getInventory().addItem(item.clone());
            if (overflow.isEmpty()) return;
            overflow.values().forEach(x -> savePending(owner, x));
            msg(online, "&eИнвентарь заполнен: остаток сохранён и будет выдан при следующем входе.");
        } else savePending(owner, item);
    }

    private void savePending(UUID owner, ItemStack item) {
        synchronized (db) { try (PreparedStatement ps = db.prepareStatement("INSERT INTO pending_items(owner,item) VALUES(?,?)")) { ps.setString(1, owner.toString()); ps.setString(2, encode(item)); ps.executeUpdate(); } catch (Exception e) { getLogger().severe("Could not persist pending item: " + e.getMessage()); } }
    }

    @EventHandler public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(this, () -> {
            List<Map.Entry<Long, ItemStack>> pending = new ArrayList<>();
            synchronized (db) {
                try (PreparedStatement ps = db.prepareStatement("SELECT id,item FROM pending_items WHERE owner=? ORDER BY id")) {
                    ps.setString(1,p.getUniqueId().toString()); try (ResultSet rs = ps.executeQuery()) { while (rs.next()) pending.add(Map.entry(rs.getLong(1), decode(rs.getString(2)))); }
                } catch (Exception ex) { getLogger().warning("Pending item read failed: " + ex.getMessage()); }
            }
            for (var entry : pending) {
                Map<Integer, ItemStack> overflow = p.getInventory().addItem(entry.getValue().clone());
                synchronized (db) {
                    try {
                        db.setAutoCommit(false);
                        if (overflow.isEmpty()) {
                            try (PreparedStatement ps = db.prepareStatement("DELETE FROM pending_items WHERE id=?")) {
                                ps.setLong(1, entry.getKey());
                                ps.executeUpdate();
                            }
                        } else {
                            Iterator<ItemStack> remaining = overflow.values().iterator();
                            ItemStack first = remaining.next();
                            try (PreparedStatement ps = db.prepareStatement("UPDATE pending_items SET item=? WHERE id=?")) {
                                ps.setString(1, encode(first));
                                ps.setLong(2, entry.getKey());
                                ps.executeUpdate();
                            }
                            while (remaining.hasNext()) {
                                try (PreparedStatement ps = db.prepareStatement("INSERT INTO pending_items(owner,item) VALUES(?,?)")) {
                                    ps.setString(1, p.getUniqueId().toString());
                                    ps.setString(2, encode(remaining.next()));
                                    ps.executeUpdate();
                                }
                            }
                        }
                        db.commit();
                    } catch (Exception ex) {
                        try { db.rollback(); } catch (SQLException ignored) {}
                        getLogger().severe("Could not update pending delivery for " + p.getName() + ": " + ex.getMessage());
                        break;
                    } finally {
                        try { db.setAutoCommit(true); } catch (SQLException ignored) {}
                    }
                }
                if (!overflow.isEmpty()) break;
            }
        }, 20L);
    }

    @EventHandler public void onClose(InventoryCloseEvent e) { if (e.getPlayer() instanceof Player p) menus.remove(p.getUniqueId()); }

    private ItemStack named(Material material, String name) {
        ItemStack item = new ItemStack(material); ItemMeta meta = item.getItemMeta(); meta.setDisplayName(color(name)); item.setItemMeta(meta); return item;
    }

    private String encode(ItemStack item) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (BukkitObjectOutputStream out = new BukkitObjectOutputStream(bytes)) { out.writeObject(item); }
        return Base64.getEncoder().encodeToString(bytes.toByteArray());
    }
    private ItemStack decode(String data) throws IOException, ClassNotFoundException {
        byte[] bytes = Base64.getDecoder().decode(data);
        try (BukkitObjectInputStream in = new BukkitObjectInputStream(new ByteArrayInputStream(bytes))) {
            Object value = in.readObject();
            if (!(value instanceof ItemStack item)) throw new IOException("Invalid item data");
            return item;
        }
    }
}