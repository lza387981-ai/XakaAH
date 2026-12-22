package ru.xaka.tnt;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;

public final class XakaTNT extends JavaPlugin implements Listener {
    private NamespacedKey itemKey;
    private NamespacedKey entityKey;

    private static final class TNTMenu implements InventoryHolder {
        private final Inventory inventory;
        TNTMenu(JavaPlugin plugin, String title) {
            inventory = Bukkit.createInventory(this, 27, title);
        }
        @Override public Inventory getInventory() { return inventory; }
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        itemKey = new NamespacedKey(this, "custom_tnt");
        entityKey = new NamespacedKey(this, "custom_tnt_entity");
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("XakaTNT включён.");
    }

    private String color(String text) {
        return ChatColor.translateAlternateColorCodes('&', text == null ? "" : text);
    }

    private ItemStack createTntItem(int amount) {
        ItemStack item = new ItemStack(Material.TNT, Math.max(1, Math.min(64, amount)));
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(color(getConfig().getString("tnt-name", "&d&lXaka TNT")));
        List<String> lore = new ArrayList<>();
        lore.add(color("&7Особое взрывчатое вещество XakaWorld"));
        lore.add(color("&7Разрушает обычный и плачущий обсидиан."));
        lore.add(color("&eУстанови блок, чтобы активировать."));
        meta.setLore(lore);
        meta.getPersistentDataContainer().set(itemKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private boolean isCustomTnt(ItemStack item) {
        if (item == null || item.getType() != Material.TNT || !item.hasItemMeta()) return false;
        Byte tag = item.getItemMeta().getPersistentDataContainer().get(itemKey, PersistentDataType.BYTE);
        return tag != null && tag == (byte) 1;
    }

    private void openMenu(Player player) {
        TNTMenu menu = new TNTMenu(this, color(getConfig().getString("menu-title", "&8XakaWorld &d| &fКастомное ТНТ")));
        menu.getInventory().setItem(13, createTntItem(1));
        player.openInventory(menu.getInventory());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equalsIgnoreCase("mtnt")) return false;
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Эту команду может использовать только игрок.");
            return true;
        }
        if (!player.hasPermission("xakatnt.moderator")) {
            player.sendMessage(color("&cУ тебя нет прав на эту команду."));
            return true;
        }
        openMenu(player);
        return true;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (event.getBlockPlaced().getType() != Material.TNT || !isCustomTnt(event.getItemInHand())) return;

        event.setCancelled(true);
        Player player = event.getPlayer();
        if (event.getHand() == EquipmentSlot.HAND) {
            ItemStack hand = player.getInventory().getItemInMainHand();
            if (hand.getAmount() <= 1) player.getInventory().setItemInMainHand(null);
            else hand.setAmount(hand.getAmount() - 1);
        } else {
            ItemStack hand = player.getInventory().getItemInOffHand();
            if (hand.getAmount() <= 1) player.getInventory().setItemInOffHand(null);
            else hand.setAmount(hand.getAmount() - 1);
        }

        TNTPrimed tnt = event.getBlock().getWorld().spawn(
                event.getBlock().getLocation().add(0.5, 0.0, 0.5), TNTPrimed.class);
        tnt.setFuseTicks(Math.max(1, getConfig().getInt("fuse-ticks", 60)));
        tnt.setSource(player);
        tnt.getPersistentDataContainer().set(entityKey, PersistentDataType.BYTE, (byte) 1);
        player.sendMessage(color("&dXaka TNT &7активировано!"));
    }

    // Add obsidian blocks at LOWEST priority. Protection plugins can still remove
    // protected blocks later in the event pipeline (for example XakaRegions at HIGHEST).
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCustomExplosion(EntityExplodeEvent event) {
        Entity entity = event.getEntity();
        Byte tag = entity.getPersistentDataContainer().get(entityKey, PersistentDataType.BYTE);
        if (!(entity instanceof TNTPrimed) || tag == null || tag != (byte) 1) return;

        double radius = Math.max(0.0, Math.min(8.0,
                getConfig().getDouble("obsidian-break-radius", 4.0)));
        double radiusSquared = radius * radius;
        var center = entity.getLocation();

        int minX = (int) Math.floor(center.getX() - radius);
        int maxX = (int) Math.ceil(center.getX() + radius);
        int minY = (int) Math.floor(center.getY() - radius);
        int maxY = (int) Math.ceil(center.getY() + radius);
        int minZ = (int) Math.floor(center.getZ() - radius);
        int maxZ = (int) Math.ceil(center.getZ() + radius);

        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    double dx = (x + 0.5) - center.getX();
                    double dy = (y + 0.5) - center.getY();
                    double dz = (z + 0.5) - center.getZ();
                    if (dx * dx + dy * dy + dz * dz > radiusSquared) continue;
                    Block block = center.getWorld().getBlockAt(x, y, z);
                    Material type = block.getType();
                    if (type == Material.OBSIDIAN || type == Material.CRYING_OBSIDIAN) {
                        if (!event.blockList().contains(block)) event.blockList().add(block);
                    }
                }
            }
        }
        event.setYield((float) Math.max(0.0, Math.min(1.0,
                getConfig().getDouble("block-drop-chance", 1.0))));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onMenuClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof TNTMenu)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (event.getRawSlot() != 13 || !player.hasPermission("xakatnt.moderator")) return;

        int amount = Math.max(1, Math.min(64, getConfig().getInt("give-amount", 16)));
        player.getInventory().addItem(createTntItem(amount)).values()
                .forEach(leftover -> player.getWorld().dropItemNaturally(player.getLocation(), leftover));
        player.sendMessage(color("&aТы получил &d" + amount + " Xaka TNT&a."));
        player.closeInventory();
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onMenuDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof TNTMenu) event.setCancelled(true);
    }
}
