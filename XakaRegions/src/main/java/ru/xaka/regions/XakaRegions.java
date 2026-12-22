package ru.xaka.regions;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.command.*;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;

public final class XakaRegions extends JavaPlugin implements Listener, CommandExecutor {
    private final Map<String, Region> regions = new LinkedHashMap<>();
    private final Map<UUID, Long> lastNotice = new HashMap<>();

    private static final class Region {
        String world;
        int x, y, z, durability, maxDurability;
        Material type;
        UUID owner;
        Set<UUID> members = new HashSet<>();
        Region(String world, int x, int y, int z, Material type, UUID owner, int durability) {
            this.world=world; this.x=x; this.y=y; this.z=z; this.type=type;
            this.owner=owner; this.durability=durability; this.maxDurability=durability;
        }
        String id() { return world+":"+x+":"+y+":"+z; }
        boolean contains(Location l) {
            if (l.getWorld()==null || !world.equals(l.getWorld().getName())) return false;
            return l.getBlockX() >= x-5 && l.getBlockX() <= x+4
                && l.getBlockZ() >= z-5 && l.getBlockZ() <= z+4;
        }
        boolean allows(UUID id) { return owner.equals(id) || members.contains(id); }
    }

    @Override public void onEnable() {
        saveDefaultConfig();
        loadRegions();
        getServer().getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("ps")).setExecutor(this);
        getLogger().info("XakaRegions enabled; loaded "+regions.size()+" regions.");
    }
    @Override public void onDisable() { saveRegions(); }

    private void loadRegions() {
        var section=getConfig().getConfigurationSection("regions");
        if(section==null) return;
        for(String key:section.getKeys(false)) {
            String p="regions."+key;
            try {
                Region r=new Region(getConfig().getString(p+".world"),getConfig().getInt(p+".x"),
                    getConfig().getInt(p+".y"),getConfig().getInt(p+".z"),
                    Material.valueOf(getConfig().getString(p+".type")),
                    UUID.fromString(getConfig().getString(p+".owner")),getConfig().getInt(p+".max"));
                r.durability=getConfig().getInt(p+".durability");
                for(String id:getConfig().getStringList(p+".members")) r.members.add(UUID.fromString(id));
                regions.put(r.id(),r);
            } catch(Exception ex) { getLogger().warning("Skipped invalid region "+key); }
        }
    }
    private void saveRegions() {
        getConfig().set("regions",null);
        for(Region r:regions.values()) {
            String p="regions."+r.id().replace(":","_");
            getConfig().set(p+".world",r.world); getConfig().set(p+".x",r.x);
            getConfig().set(p+".y",r.y); getConfig().set(p+".z",r.z);
            getConfig().set(p+".type",r.type.name()); getConfig().set(p+".owner",r.owner.toString());
            getConfig().set(p+".durability",r.durability); getConfig().set(p+".max",r.maxDurability);
            getConfig().set(p+".members",r.members.stream().map(UUID::toString).toList());
        }
        saveConfig();
    }
    private Region at(Location l) {
        for(Region r:regions.values()) if(r.contains(l)) return r;
        return null;
    }
    private boolean overlaps(Location core) {
        int minX=core.getBlockX()-5, maxX=core.getBlockX()+4;
        int minZ=core.getBlockZ()-5, maxZ=core.getBlockZ()+4;
        for(Region r:regions.values()) {
            if(!r.world.equals(core.getWorld().getName())) continue;
            if(minX<=r.x+4 && maxX>=r.x-5 && minZ<=r.z+4 && maxZ>=r.z-5) return true;
        }
        return false;
    }
    private String color(String s) { return ChatColor.translateAlternateColorCodes('&',s); }
    private void msg(Player p,String s) { p.sendMessage(color(getConfig().getString("messages.prefix","&8[&aXakaRegions&8] ")+s)); }
    private boolean deny(Player p, Location l) {
        Region r=at(l);
        if(r==null || r.allows(p.getUniqueId()) || p.hasPermission("xakaregions.admin")) return false;
        long now=System.currentTimeMillis(), prev=lastNotice.getOrDefault(p.getUniqueId(),0L);
        if(now-prev>1200) { msg(p,"&cЭта территория защищена!"); lastNotice.put(p.getUniqueId(),now); }
        return true;
    }

    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onPlace(BlockPlaceEvent e) {
        Player p=e.getPlayer(); Block b=e.getBlockPlaced(); Material t=b.getType();
        if(t==Material.EMERALD_BLOCK || t==Material.DIAMOND_BLOCK) {
            if(overlaps(b.getLocation())) { e.setCancelled(true); msg(p,"&cРегион пересекается с другим! Отойди немного и поставь блок дальше."); return; }
            int hp=t==Material.EMERALD_BLOCK?getConfig().getInt("emerald.durability",15):getConfig().getInt("diamond.durability",10);
            Region r=new Region(b.getWorld().getName(),b.getX(),b.getY(),b.getZ(),t,p.getUniqueId(),hp);
            regions.put(r.id(),r); saveRegions();
            msg(p,"&aРегион создан! Размер 10×10, прочность "+hp+" TNT. Ты владелец.");
            return;
        }
        if(deny(p,b.getLocation())) e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onBreak(BlockBreakEvent e) {
        Player p=e.getPlayer(); Block b=e.getBlock();
        Region core=null;
        for(Region r:regions.values()) if(r.world.equals(b.getWorld().getName()) && r.x==b.getX() && r.y==b.getY() && r.z==b.getZ()) { core=r; break; }
        if(core!=null) {
            if(!core.owner.equals(p.getUniqueId()) && !p.hasPermission("xakaregions.admin")) { e.setCancelled(true); msg(p,"&cТолько владелец может сломать блок региона."); return; }
            regions.remove(core.id()); saveRegions(); msg(p,"&eРегион удалён."); return;
        }
        if(deny(p,b.getLocation())) e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onInteract(PlayerInteractEvent e) {
        if(e.getClickedBlock()!=null && deny(e.getPlayer(),e.getClickedBlock().getLocation())) e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onInventoryOpen(InventoryOpenEvent e) {
        if(!(e.getPlayer() instanceof Player p)) return;
        InventoryHolder holder=e.getInventory().getHolder();
        if(holder instanceof BlockState state && deny(p,state.getLocation())) e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onBucket(PlayerBucketEmptyEvent e) { if(deny(e.getPlayer(),e.getBlock().getRelative(e.getBlockFace()).getLocation())) e.setCancelled(true); }
    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onBucketFill(PlayerBucketFillEvent e) { if(deny(e.getPlayer(),e.getBlock().getLocation())) e.setCancelled(true); }
    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onIgnite(BlockIgniteEvent e) {
        if(e.getPlayer()!=null && deny(e.getPlayer(),e.getBlock().getLocation())) e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onExplode(EntityExplodeEvent e) {
        Iterator<Block> it=e.blockList().iterator();
        while(it.hasNext()) {
            Block b=it.next(); Region r=at(b.getLocation());
            if(r==null) continue;
            if(b.getX()==r.x && b.getY()==r.y && b.getZ()==r.z) {
                if(e.getEntity() instanceof TNTPrimed) {
                    r.durability--;
                    if(r.durability<=0) {
                        regions.remove(r.id());
                        b.setType(Material.AIR);
                        getLogger().info("Region "+r.id()+" destroyed by TNT.");
                    } else {
                        getLogger().info("Region "+r.id()+" durability: "+r.durability+"/"+r.maxDurability);
                    }
                    saveRegions();
                }
            }
            it.remove();
        }
    }
    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onPiston(BlockPistonExtendEvent e) {
        for(Block b:e.getBlocks()) if(at(b.getLocation())!=null) { e.setCancelled(true); return; }
    }
    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        for(Block b:e.getBlocks()) if(at(b.getLocation())!=null) { e.setCancelled(true); return; }
    }
    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void onEntityChange(EntityChangeBlockEvent e) { if(at(e.getBlock().getLocation())!=null) e.setCancelled(true); }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if(!(sender instanceof Player p)) { sender.sendMessage("Only players."); return true; }
        Region r=at(p.getLocation());
        if(args.length==1 && args[0].equalsIgnoreCase("info")) {
            if(r==null) { msg(p,"&cТы не находишься в регионе."); return true; }
            msg(p,"&aВладелец: &f"+Bukkit.getOfflinePlayer(r.owner).getName()+" &7| &aПрочность: &f"+r.durability+"/"+r.maxDurability);
            return true;
        }
        if(args.length==2 && (args[0].equalsIgnoreCase("add") || args[0].equalsIgnoreCase("remove"))) {
            if(r==null) { msg(p,"&cТы должен находиться в своём регионе."); return true; }
            if(!r.owner.equals(p.getUniqueId()) && !p.hasPermission("xakaregions.admin")) { msg(p,"&cУправлять участниками может только владелец."); return true; }
            OfflinePlayer target=Bukkit.getOfflinePlayer(args[1]);
            if(!target.hasPlayedBefore() && !target.isOnline()) { msg(p,"&cИгрок не найден. Он должен хотя бы раз зайти на сервер."); return true; }
            if(target.getUniqueId().equals(r.owner)) { msg(p,"&cВладелец уже имеет полный доступ."); return true; }
            if(args[0].equalsIgnoreCase("add")) {
                if(r.members.add(target.getUniqueId())) msg(p,"&aИгрок "+args[1]+" добавлен в регион.");
                else msg(p,"&eЭтот игрок уже участник.");
            } else {
                if(r.members.remove(target.getUniqueId())) msg(p,"&aИгрок "+args[1]+" удалён из региона.");
                else msg(p,"&eЭтого игрока нет в участниках.");
            }
            saveRegions(); return true;
        }
        msg(p,"&eКоманды: /ps add <ник>, /ps remove <ник>, /ps info");
        return true;
    }
}