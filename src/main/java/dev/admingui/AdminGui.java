package dev.admingui;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.WitherSkull;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.NamespacedKey;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class AdminGui extends JavaPlugin implements Listener {

    enum MenuType { MAIN, PICK, PERMS }
    enum Mode { PERMS, PUMPKIN }

    static class Menu implements InventoryHolder {
        final MenuType type;
        final Mode mode;
        final UUID target;
        final List<UUID> players = new ArrayList<>();
        final List<String> perms = new ArrayList<>();
        Inventory inv;

        Menu(MenuType type, Mode mode, UUID target) {
            this.type = type;
            this.mode = mode;
            this.target = target;
        }

        @Override
        public Inventory getInventory() { return inv; }
    }

    private NamespacedKey KEY;
    private File dataFile;
    private YamlConfiguration data;
    private final Map<UUID, PermissionAttachment> attachments = new HashMap<>();

    // ------------------------------------------------------------ lifecycle

    @Override
    public void onEnable() {
        saveDefaultConfig();
        KEY = new NamespacedKey(this, "item");
        dataFile = new File(getDataFolder(), "data.yml");
        data = YamlConfiguration.loadConfiguration(dataFile);
        Bukkit.getPluginManager().registerEvents(this, this);
        for (Player p : Bukkit.getOnlinePlayers()) applyPerms(p);
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) removeAttachment(p);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("Players only.");
            return true;
        }
        Player p = (Player) sender;
        if (!p.hasPermission("adminmenu.use")) {
            p.sendMessage("§cNo permission.");
            return true;
        }
        openMain(p);
        return true;
    }

    // ------------------------------------------------------------ helpers

    private ItemStack item(Material m, String name, String... lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.setDisplayName(name);
        if (lore.length > 0) meta.setLore(Arrays.asList(lore));
        it.setItemMeta(meta);
        return it;
    }

    private ItemStack tag(ItemStack it, String id) {
        ItemMeta meta = it.getItemMeta();
        meta.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, id);
        it.setItemMeta(meta);
        return it;
    }

    private boolean isTag(ItemStack it, String id) {
        if (it == null || !it.hasItemMeta()) return false;
        String v = it.getItemMeta().getPersistentDataContainer().get(KEY, PersistentDataType.STRING);
        return id.equals(v);
    }

    private void give(Player p, ItemStack... items) {
        for (ItemStack left : p.getInventory().addItem(items).values()) {
            p.getWorld().dropItemNaturally(p.getLocation(), left);
        }
    }

    // ------------------------------------------------------------ item factories

    private ItemStack nukeBow() {
        ItemStack it = item(Material.BOW, "§4§l☢ Nuke Shot",
                "§7Arrows detonate like a tactical nuke.", "§8Admin toy. Don't aim at spawn.");
        return tag(it, "nukeshot");
    }

    private ItemStack witherShot() {
        ItemStack it = item(Material.BLAZE_ROD, "§8§lWithershot",
                "§7Right click to fire wither skulls.");
        return tag(it, "withershot");
    }

    // ------------------------------------------------------------ menus

    private void openMain(Player p) {
        Menu m = new Menu(MenuType.MAIN, null, null);
        m.inv = Bukkit.createInventory(m, 27, "§8Admin Menu");
        m.inv.setItem(10, item(Material.CHEST, "§aDupe Held Item",
                "§7Left click: duplicate item in hand", "§7Right click: duplicate as a full stack"));
        m.inv.setItem(11, item(Material.NAME_TAG, "§bGive Permissions",
                "§7Pick a player, toggle perms"));
        m.inv.setItem(13, item(Material.BOW, "§4Get: Nuke Shot",
                "§7Bow that nukes whatever it hits"));
        m.inv.setItem(14, item(Material.BLAZE_ROD, "§8Get: Withershot",
                "§7Fires wither skulls"));
        m.inv.setItem(15, item(Material.JACK_O_LANTERN, "§6Pumpkin Head",
                "§7Put a jack o' lantern on someone"));
        m.inv.setItem(22, item(Material.BARRIER, "§cClose"));
        p.openInventory(m.inv);
    }

    private void openPicker(Player p, Mode mode) {
        Menu m = new Menu(MenuType.PICK, mode, null);
        m.inv = Bukkit.createInventory(m, 54, mode == Mode.PERMS ? "§8Pick player: Perms" : "§8Pick player: Pumpkin");
        int slot = 0;
        for (Player t : Bukkit.getOnlinePlayers()) {
            if (slot >= 45) break;
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta sm = (SkullMeta) head.getItemMeta();
            sm.setOwningPlayer(t);
            sm.setDisplayName("§e" + t.getName());
            if (mode == Mode.PUMPKIN) {
                sm.setLore(Arrays.asList("§7Left click: pumpkin on", "§7Right click: pumpkin off"));
            } else {
                sm.setLore(Arrays.asList("§7Click to edit permissions"));
            }
            head.setItemMeta(sm);
            m.inv.setItem(slot, head);
            m.players.add(t.getUniqueId());
            slot++;
        }
        m.inv.setItem(45, item(Material.ARROW, "§7Back"));
        if (mode == Mode.PUMPKIN) {
            m.inv.setItem(49, item(Material.JACK_O_LANTERN, "§6§lPUMPKIN EVERYONE",
                    "§7Left click: everyone gets one", "§7Right click: take them all off"));
        }
        p.openInventory(m.inv);
    }

    private void openPerms(Player admin, Player target) {
        Menu m = new Menu(MenuType.PERMS, Mode.PERMS, target.getUniqueId());
        m.inv = Bukkit.createInventory(m, 54, "§8Perms: " + target.getName());
        for (String s : getConfig().getStringList("grantable-permissions")) {
            if (m.perms.size() >= 45) break;
            m.perms.add(s);
        }
        fillPerms(m);
        admin.openInventory(m.inv);
    }

    private void fillPerms(Menu m) {
        m.inv.clear();
        List<String> have = data.getStringList(m.target.toString());
        for (int i = 0; i < m.perms.size(); i++) {
            String perm = m.perms.get(i);
            boolean on = have.contains(perm);
            m.inv.setItem(i, item(on ? Material.LIME_DYE : Material.GRAY_DYE,
                    (on ? "§a" : "§7") + perm,
                    on ? "§aGRANTED §7- click to revoke" : "§cNOT GRANTED §7- click to grant"));
        }
        m.inv.setItem(45, item(Material.ARROW, "§7Back"));
    }

    // ------------------------------------------------------------ click handling

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof Menu)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player)) return;
        if (e.getClickedInventory() == null || e.getClickedInventory() != e.getInventory()) return;

        Player p = (Player) e.getWhoClicked();
        if (!p.hasPermission("adminmenu.use")) {
            p.closeInventory();
            return;
        }
        Menu m = (Menu) e.getInventory().getHolder();
        int slot = e.getRawSlot();
        boolean right = e.getClick().isRightClick();

        switch (m.type) {
            case MAIN:
                switch (slot) {
                    case 10: dupe(p, right); break;
                    case 11: later(() -> openPicker(p, Mode.PERMS)); break;
                    case 13: give(p, nukeBow(), new ItemStack(Material.ARROW, 64));
                             p.sendMessage("§4☢ §7You got the Nuke Shot."); break;
                    case 14: give(p, witherShot());
                             p.sendMessage("§8☠ §7You got the Withershot."); break;
                    case 15: later(() -> openPicker(p, Mode.PUMPKIN)); break;
                    case 22: later(p::closeInventory); break;
                    default: break;
                }
                break;

            case PICK:
                if (slot == 45) { later(() -> openMain(p)); break; }
                if (slot == 49 && m.mode == Mode.PUMPKIN) {
                    for (Player t : Bukkit.getOnlinePlayers()) {
                        if (right) removePumpkin(t); else putPumpkin(t);
                    }
                    p.sendMessage(right ? "§6Pumpkins removed from everyone." : "§6EVERYONE IS A PUMPKIN.");
                    break;
                }
                if (slot >= 0 && slot < m.players.size()) {
                    Player t = Bukkit.getPlayer(m.players.get(slot));
                    if (t == null) { p.sendMessage("§cThat player left."); break; }
                    if (m.mode == Mode.PERMS) {
                        later(() -> openPerms(p, t));
                    } else if (right) {
                        removePumpkin(t);
                        p.sendMessage("§6Pumpkin removed from " + t.getName() + ".");
                    } else {
                        putPumpkin(t);
                        p.sendMessage("§6" + t.getName() + " is now a pumpkin.");
                    }
                }
                break;

            case PERMS:
                if (slot == 45) { later(() -> openPicker(p, Mode.PERMS)); break; }
                if (slot >= 0 && slot < m.perms.size()) {
                    Player t = Bukkit.getPlayer(m.target);
                    if (t == null) { p.sendMessage("§cThat player left."); break; }
                    String perm = m.perms.get(slot);
                    boolean has = data.getStringList(m.target.toString()).contains(perm);
                    setPerm(t, perm, !has);
                    fillPerms(m);
                    p.sendMessage((has ? "§cRevoked " : "§aGranted ") + "§f" + perm + " §7for " + t.getName());
                }
                break;
        }
    }

    private void later(Runnable r) {
        Bukkit.getScheduler().runTask(this, r);
    }

    // ------------------------------------------------------------ features

    private void dupe(Player p, boolean fullStack) {
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand == null || hand.getType() == Material.AIR) {
            p.sendMessage("§cHold an item first.");
            return;
        }
        ItemStack copy = hand.clone();
        if (fullStack) copy.setAmount(copy.getMaxStackSize());
        give(p, copy);
        p.sendMessage("§aDuped §f" + copy.getAmount() + "x " + copy.getType().name().toLowerCase().replace('_', ' '));
    }

    private void putPumpkin(Player t) {
        ItemStack old = t.getInventory().getHelmet();
        if (old != null && old.getType() != Material.AIR && !isTag(old, "pumpkin")) {
            give(t, old);
        }
        ItemStack pk = item(Material.JACK_O_LANTERN, "§6Spooky Pumpkin");
        if (getConfig().getBoolean("pumpkin-curse", true)) {
            pk.addUnsafeEnchantment(Enchantment.BINDING_CURSE, 1);
        }
        tag(pk, "pumpkin");
        t.getInventory().setHelmet(pk);
    }

    private void removePumpkin(Player t) {
        if (isTag(t.getInventory().getHelmet(), "pumpkin")) {
            t.getInventory().setHelmet(null);
        }
    }

    // ------------------------------------------------------------ permissions

    private void setPerm(Player t, String perm, boolean grant) {
        List<String> list = new ArrayList<>(data.getStringList(t.getUniqueId().toString()));
        if (grant) {
            if (!list.contains(perm)) list.add(perm);
        } else {
            list.remove(perm);
        }
        data.set(t.getUniqueId().toString(), list);
        try {
            data.save(dataFile);
        } catch (IOException ex) {
            getLogger().warning("Could not save data.yml: " + ex.getMessage());
        }
        if (getConfig().getString("perm-mode", "attachment").equalsIgnoreCase("luckperms")) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(),
                    "lp user " + t.getName() + " permission " + (grant ? "set " : "unset ") + perm);
        }
        applyPerms(t);
    }

    private void applyPerms(Player p) {
        removeAttachment(p);
        PermissionAttachment att = p.addAttachment(this);
        for (String perm : data.getStringList(p.getUniqueId().toString())) {
            att.setPermission(perm, true);
        }
        attachments.put(p.getUniqueId(), att);
        p.recalculatePermissions();
    }

    private void removeAttachment(Player p) {
        PermissionAttachment old = attachments.remove(p.getUniqueId());
        if (old != null) {
            try { p.removeAttachment(old); } catch (IllegalArgumentException ignored) { }
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) { applyPerms(e.getPlayer()); }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) { removeAttachment(e.getPlayer()); }

    // ------------------------------------------------------------ Nuke Shot

    @EventHandler
    public void onShoot(EntityShootBowEvent e) {
        if (!(e.getEntity() instanceof Player)) return;
        Player p = (Player) e.getEntity();
        if (!isTag(e.getBow(), "nukeshot")) return;
        if (!p.hasPermission("adminmenu.use")) {
            e.setCancelled(true);
            return;
        }
        e.getProjectile().getPersistentDataContainer().set(KEY, PersistentDataType.STRING, "nuke");
        e.getProjectile().setGlowing(true);
        e.getProjectile().setFireTicks(200);
    }

    @EventHandler
    public void onHit(ProjectileHitEvent e) {
        Projectile proj = e.getEntity();
        String tag = proj.getPersistentDataContainer().get(KEY, PersistentDataType.STRING);
        if (!"nuke".equals(tag)) return;

        Location loc = proj.getLocation();
        World w = loc.getWorld();
        Entity shooter = proj.getShooter() instanceof Entity ? (Entity) proj.getShooter() : null;
        float power = (float) getConfig().getDouble("nuke-power", 12.0);
        boolean fire = getConfig().getBoolean("nuke-fire", false);
        boolean blocks = getConfig().getBoolean("nuke-breaks-blocks", true);

        w.strikeLightningEffect(loc);
        w.playSound(loc, Sound.ENTITY_GENERIC_EXPLODE, 4f, 0.5f);
        w.createExplosion(loc, power, fire, blocks, shooter);
        proj.remove();
    }

    // ------------------------------------------------------------ Withershot

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (!e.getAction().name().startsWith("RIGHT_CLICK")) return;
        Player p = e.getPlayer();
        if (!isTag(p.getInventory().getItemInMainHand(), "withershot")) return;
        e.setCancelled(true);
        if (!p.hasPermission("adminmenu.use")) return;

        double speed = getConfig().getDouble("wither-speed", 2.0);
        WitherSkull skull = p.launchProjectile(WitherSkull.class,
                p.getEyeLocation().getDirection().multiply(speed));
        skull.setCharged(getConfig().getBoolean("wither-charged", false));
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_WITHER_SHOOT, 1f, 1f);
    }
}
