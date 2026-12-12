package dev.admingui;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.WitherSkull;
import org.bukkit.entity.Wolf;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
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
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class AdminGui extends JavaPlugin implements Listener {

    enum MenuType { MAIN, PICK, PERMS, ITEMS }
    enum Mode { PERMS, PUMPKIN, EXPLODE }

    static class Menu implements InventoryHolder {
        final MenuType type;
        final Mode mode;
        final UUID target;
        final List<UUID> players = new ArrayList<>();
        final List<String> perms = new ArrayList<>();
        int page = 0;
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
    private final List<Material> allItems = new ArrayList<>();
    // set only while one of our explosions is being created, so we can scale its damage
    private Double explosionMult = null;
    private final Map<String, Long> cooldowns = new HashMap<>();

    // ------------------------------------------------------------ lifecycle

    @Override
    public void onEnable() {
        saveDefaultConfig();
        KEY = new NamespacedKey(this, "item");
        dataFile = new File(getDataFolder(), "data.yml");
        data = YamlConfiguration.loadConfiguration(dataFile);

        for (Material m : Material.values()) {
            if (m.name().startsWith("LEGACY_") || m.isAir() || !m.isItem()) continue;
            allItems.add(m);
        }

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

    private void later(Runnable r) {
        Bukkit.getScheduler().runTask(this, r);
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

    private ItemStack tpStick() {
        ItemStack it = item(Material.STICK, "§d§lTeleport Stick",
                "§7Right click to teleport to", "§7the block you're looking at.");
        return tag(it, "tpstick");
    }

    private ItemStack stabShot() {
        ItemStack it = item(Material.BOW, "§c§lStab Shot",
                "§7Fast arrows that pierce through", "§7everything in a line.");
        return tag(it, "stabshot");
    }

    private ItemStack orbitalRod() {
        ItemStack it = item(Material.LIGHTNING_ROD, "§b§lOrbital Strike Rod",
                "§7Right click a spot to call down", "§7an orbital strike.");
        return tag(it, "orbital");
    }

    private ItemStack dogRod() {
        ItemStack it = item(Material.BONE, "§6§lDog Rod",
                "§7Right click: teleport your dogs to you", "§7(spawns up to 100)",
                "§7Sneak + right click: dismiss rod dogs");
        return tag(it, "dogrod");
    }

    // ------------------------------------------------------------ menus

    private void openMain(Player p) {
        Menu m = new Menu(MenuType.MAIN, null, null);
        m.inv = Bukkit.createInventory(m, 36, "§8Admin Menu");
        m.inv.setItem(10, item(Material.CHEST, "§aDupe Held Item",
                "§7Left click: duplicate item in hand", "§7Right click: duplicate as a full stack"));
        m.inv.setItem(11, item(Material.NAME_TAG, "§bGive Permissions",
                "§7Pick a player, toggle perms"));
        m.inv.setItem(12, item(Material.ENDER_CHEST, "§eCreative Items",
                "§7Browse every item in the game", "§7and take what you need"));
        m.inv.setItem(13, item(Material.BOW, "§4Get: Nuke Shot",
                "§7Bow that nukes whatever it hits"));
        m.inv.setItem(14, item(Material.BLAZE_ROD, "§8Get: Withershot",
                "§7Fires wither skulls"));
        m.inv.setItem(15, item(Material.JACK_O_LANTERN, "§6Pumpkin Head",
                "§7Put a jack o' lantern on someone"));
        m.inv.setItem(16, item(Material.TNT, "§cTroll: Explode Player",
                "§7Blow someone up (and launch them)"));
        m.inv.setItem(19, item(Material.STICK, "§dGet: Teleport Stick",
                "§7Right click to teleport where you look"));
        m.inv.setItem(20, item(Material.BOW, "§cGet: Stab Shot",
                "§7Piercing, fast, hard-hitting arrows"));
        m.inv.setItem(21, item(Material.LIGHTNING_ROD, "§bGet: Orbital Strike Rod",
                "§7Call down an orbital strike"));
        m.inv.setItem(22, item(Material.BONE, "§6Get: Dog Rod",
                "§7Teleports 100 dogs to you"));
        m.inv.setItem(31, item(Material.BARRIER, "§cClose"));
        p.openInventory(m.inv);
    }

    private void openPicker(Player p, Mode mode) {
        Menu m = new Menu(MenuType.PICK, mode, null);
        String title = mode == Mode.PERMS ? "§8Pick player: Perms"
                : mode == Mode.PUMPKIN ? "§8Pick player: Pumpkin" : "§8Pick player: EXPLODE";
        m.inv = Bukkit.createInventory(m, 54, title);
        int slot = 0;
        for (Player t : Bukkit.getOnlinePlayers()) {
            if (slot >= 45) break;
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta sm = (SkullMeta) head.getItemMeta();
            sm.setOwningPlayer(t);
            sm.setDisplayName("§e" + t.getName());
            if (mode == Mode.PUMPKIN) {
                sm.setLore(Arrays.asList("§7Left click: pumpkin on", "§7Right click: pumpkin off"));
            } else if (mode == Mode.EXPLODE) {
                sm.setLore(Arrays.asList("§cClick to blow them up"));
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
        } else if (mode == Mode.EXPLODE) {
            m.inv.setItem(49, item(Material.TNT, "§c§lEXPLODE EVERYONE",
                    "§7Blows up every player except you"));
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

    private int totalPages() {
        return Math.max(1, (allItems.size() + 44) / 45);
    }

    private void openItems(Player p, int page) {
        Menu m = new Menu(MenuType.ITEMS, null, null);
        m.page = page;
        m.inv = Bukkit.createInventory(m, 54, "§8Creative Items " + (page + 1) + "/" + totalPages());
        int start = page * 45;
        for (int i = 0; i < 45 && start + i < allItems.size(); i++) {
            ItemStack it = new ItemStack(allItems.get(start + i));
            ItemMeta meta = it.getItemMeta();
            if (meta != null) {
                meta.setLore(Arrays.asList("§7Click: take 1", "§7Right / shift click: full stack"));
                it.setItemMeta(meta);
            }
            m.inv.setItem(i, it);
        }
        if (page > 0) m.inv.setItem(45, item(Material.ARROW, "§7Previous page"));
        m.inv.setItem(49, item(Material.BARRIER, "§cBack to menu"));
        if (page < totalPages() - 1) m.inv.setItem(53, item(Material.ARROW, "§7Next page"));
        p.openInventory(m.inv);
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
                    case 12: later(() -> openItems(p, 0)); break;
                    case 13: give(p, nukeBow(), new ItemStack(Material.ARROW, 64));
                             p.sendMessage("§4☢ §7You got the Nuke Shot."); break;
                    case 14: give(p, witherShot());
                             p.sendMessage("§8☠ §7You got the Withershot."); break;
                    case 15: later(() -> openPicker(p, Mode.PUMPKIN)); break;
                    case 16: later(() -> openPicker(p, Mode.EXPLODE)); break;
                    case 19: give(p, tpStick());
                             p.sendMessage("§dYou got the Teleport Stick."); break;
                    case 20: give(p, stabShot(), new ItemStack(Material.ARROW, 64));
                             p.sendMessage("§cYou got the Stab Shot."); break;
                    case 21: give(p, orbitalRod());
                             p.sendMessage("§bYou got the Orbital Strike Rod."); break;
                    case 22: give(p, dogRod());
                             p.sendMessage("§6You got the Dog Rod."); break;
                    case 31: later(p::closeInventory); break;
                    default: break;
                }
                break;

            case ITEMS:
                if (slot == 49) { later(() -> openMain(p)); break; }
                if (slot == 45 && m.page > 0) {
                    int prev = m.page - 1;
                    later(() -> openItems(p, prev));
                    break;
                }
                if (slot == 53 && m.page < totalPages() - 1) {
                    int next = m.page + 1;
                    later(() -> openItems(p, next));
                    break;
                }
                if (slot >= 0 && slot < 45) {
                    int idx = m.page * 45 + slot;
                    if (idx < allItems.size()) {
                        Material mat = allItems.get(idx);
                        int amount = (right || e.isShiftClick()) ? mat.getMaxStackSize() : 1;
                        give(p, new ItemStack(mat, amount));
                    }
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
                if (slot == 49 && m.mode == Mode.EXPLODE) {
                    for (Player t : Bukkit.getOnlinePlayers()) {
                        if (!t.equals(p)) explode(t);
                    }
                    p.sendMessage("§cBOOM. Everyone else exploded.");
                    break;
                }
                if (slot >= 0 && slot < m.players.size()) {
                    Player t = Bukkit.getPlayer(m.players.get(slot));
                    if (t == null) { p.sendMessage("§cThat player left."); break; }
                    if (m.mode == Mode.PERMS) {
                        later(() -> openPerms(p, t));
                    } else if (m.mode == Mode.EXPLODE) {
                        explode(t);
                        p.sendMessage("§c" + t.getName() + " went boom.");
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

    private double mult(String name) {
        return getConfig().getDouble("damage-multipliers." + name, 1.0);
    }

    private void boom(Location loc, float power, boolean fire, boolean blocks, Entity source, double multiplier) {
        explosionMult = multiplier;
        try {
            loc.getWorld().createExplosion(loc, power, fire, blocks, source);
        } finally {
            explosionMult = null;
        }
    }

    private void explode(Player t) {
        Location loc = t.getLocation();
        World w = loc.getWorld();
        float power = (float) getConfig().getDouble("troll-power", 3.0);
        boolean blocks = getConfig().getBoolean("troll-breaks-blocks", false);
        w.strikeLightningEffect(loc);
        boom(loc, power, false, blocks, null, mult("troll"));
        t.setVelocity(new Vector(0, 1.2, 0));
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
        boolean nuke = isTag(e.getBow(), "nukeshot");
        boolean stab = isTag(e.getBow(), "stabshot");
        if (!nuke && !stab) return;
        if (!p.hasPermission("adminmenu.use")) {
            e.setCancelled(true);
            return;
        }
        Entity proj = e.getProjectile();
        if (nuke) {
            proj.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, "nuke");
            proj.setGlowing(true);
            proj.setFireTicks(200);
        } else {
            proj.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, "stab");
            proj.setVelocity(proj.getVelocity().multiply(getConfig().getDouble("stab-speed", 1.5)));
            if (proj instanceof AbstractArrow) {
                AbstractArrow a = (AbstractArrow) proj;
                a.setPierceLevel(getConfig().getInt("stab-pierce", 5));
                a.setDamage(getConfig().getDouble("stab-damage", 6.0));
                a.setCritical(true);
                a.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
            }
        }
    }

    @EventHandler
    public void onHit(ProjectileHitEvent e) {
        Projectile proj = e.getEntity();
        String tag = proj.getPersistentDataContainer().get(KEY, PersistentDataType.STRING);
        if ("stab".equals(tag)) {
            if (e.getHitBlock() != null) proj.remove();
            return;
        }
        if (!"nuke".equals(tag)) return;

        Location loc = proj.getLocation();
        World w = loc.getWorld();
        Entity shooter = proj.getShooter() instanceof Entity ? (Entity) proj.getShooter() : null;
        float power = (float) getConfig().getDouble("nuke-power", 12.0);
        boolean fire = getConfig().getBoolean("nuke-fire", false);
        boolean blocks = getConfig().getBoolean("nuke-breaks-blocks", true);

        w.strikeLightningEffect(loc);
        w.playSound(loc, Sound.ENTITY_GENERIC_EXPLODE, 4f, 0.5f);
        boom(loc, power, fire, blocks, shooter, mult("nuke"));
        proj.remove();
    }

    // ------------------------------------------------------------ damage multipliers

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        double multiplier = 1.0;
        boolean apply = false;

        if (e instanceof EntityDamageByEntityEvent) {
            Entity d = ((EntityDamageByEntityEvent) e).getDamager();
            String tag = d.getPersistentDataContainer().get(KEY, PersistentDataType.STRING);
            if ("nuke".equals(tag)) {
                multiplier = mult("nuke");
                apply = true;
            } else if ("withershot".equals(tag)) {
                multiplier = mult("withershot");
                apply = true;
            } else if ("stab".equals(tag)) {
                multiplier = mult("stab");
                apply = true;
            }
        }
        if (!apply && explosionMult != null
                && (e.getCause() == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION
                || e.getCause() == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION)) {
            multiplier = explosionMult;
            apply = true;
        }
        if (!apply || multiplier == 1.0) return;

        if (multiplier <= 0) {
            e.setCancelled(true);
        } else {
            e.setDamage(e.getDamage() * multiplier);
        }
    }

    // ------------------------------------------------------------ Withershot + Teleport Stick

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (!e.getAction().name().startsWith("RIGHT_CLICK")) return;
        Player p = e.getPlayer();
        ItemStack hand = p.getInventory().getItemInMainHand();
        boolean wither = isTag(hand, "withershot");
        boolean tp = isTag(hand, "tpstick");
        boolean orbital = isTag(hand, "orbital");
        boolean dogs = isTag(hand, "dogrod");
        if (!wither && !tp && !orbital && !dogs) return;

        e.setCancelled(true);
        if (!p.hasPermission("adminmenu.use")) return;

        if (wither) {
            double speed = getConfig().getDouble("wither-speed", 2.0);
            WitherSkull skull = p.launchProjectile(WitherSkull.class,
                    p.getEyeLocation().getDirection().multiply(speed));
            skull.setCharged(getConfig().getBoolean("wither-charged", false));
            skull.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, "withershot");
            p.getWorld().playSound(p.getLocation(), Sound.ENTITY_WITHER_SHOOT, 1f, 1f);
            return;
        }

        if (dogs) {
            if (!cooling(p, "dogs", getConfig().getDouble("cooldown-dogs", 3.0))) useDogRod(p);
            return;
        }

        double range = orbital ? getConfig().getDouble("orbital-range", 200.0)
                : getConfig().getDouble("tp-range", 120.0);
        RayTraceResult r = p.rayTraceBlocks(range);
        if (r == null || r.getHitBlock() == null) {
            p.sendMessage("§cNo block in range.");
            return;
        }

        if (orbital) {
            if (cooling(p, "orbital", getConfig().getDouble("cooldown-orbital", 10.0))) return;
            orbitalStrike(p, r.getHitPosition().toLocation(p.getWorld()));
            return;
        }

        Location dest = r.getHitBlock().getLocation().add(0.5, 1, 0.5);
        dest.setYaw(p.getLocation().getYaw());
        dest.setPitch(p.getLocation().getPitch());
        p.teleport(dest);
        p.playSound(dest, Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1f);
    }

    // ------------------------------------------------------------ Orbital Strike + Dog Rod

    private boolean cooling(Player p, String key, double seconds) {
        String k = p.getUniqueId() + ":" + key;
        long now = System.currentTimeMillis();
        Long until = cooldowns.get(k);
        if (until != null && now < until) {
            p.sendMessage("§cCooldown: " + String.format("%.1f", (until - now) / 1000.0) + "s");
            return true;
        }
        cooldowns.put(k, now + (long) (seconds * 1000));
        return false;
    }

    private void orbitalStrike(Player p, Location target) {
        World w = target.getWorld();
        double radius = getConfig().getDouble("orbital-radius", 8.0);
        int waves = getConfig().getInt("orbital-waves", 30);
        int charge = getConfig().getInt("orbital-charge-ticks", 40);
        float power = (float) getConfig().getDouble("orbital-power", 4.0);
        boolean blocks = getConfig().getBoolean("orbital-breaks-blocks", true);
        double dmg = mult("orbital");

        w.playSound(target, Sound.BLOCK_BEACON_ACTIVATE, 5f, 1f);
        p.sendMessage("§bOrbital strike inbound...");

        new BukkitRunnable() {
            int ticks = 0;
            int fired = 0;

            @Override
            public void run() {
                if (ticks < charge) {
                    for (int y = 0; y < 80; y += 2) {
                        w.spawnParticle(Particle.END_ROD, target.getX(), target.getY() + y, target.getZ(),
                                1, 0, 0, 0, 0);
                    }
                    ticks += 2;
                    return;
                }
                if (fired < waves) {
                    double ang = Math.random() * Math.PI * 2;
                    double r = Math.random() * radius;
                    Location l = target.clone().add(Math.cos(ang) * r, 0, Math.sin(ang) * r);
                    w.strikeLightningEffect(l);
                    boom(l, power, false, blocks, p, dmg);
                    fired++;
                    return;
                }
                w.playSound(target, Sound.ENTITY_GENERIC_EXPLODE, 5f, 0.5f);
                boom(target, power * 2.5f, false, blocks, p, dmg);
                cancel();
            }
        }.runTaskTimer(this, 0L, 2L);
    }

    private Location scatter(Location base) {
        double ang = Math.random() * Math.PI * 2;
        double r = 1.5 + Math.random() * 4;
        return base.clone().add(Math.cos(ang) * r, 0, Math.sin(ang) * r);
    }

    private void useDogRod(Player p) {
        // sneak + right click: remove the dogs this rod spawned
        if (p.isSneaking()) {
            int removed = 0;
            for (World w : Bukkit.getWorlds()) {
                for (Wolf wolf : w.getEntitiesByClass(Wolf.class)) {
                    String t = wolf.getPersistentDataContainer().get(KEY, PersistentDataType.STRING);
                    if ("dog".equals(t) && p.getUniqueId().equals(wolf.getOwnerUniqueId())) {
                        wolf.remove();
                        removed++;
                    }
                }
            }
            p.sendMessage("§6Dismissed " + removed + " dogs.");
            return;
        }

        int count = getConfig().getInt("dog-count", 100);
        Location base = p.getLocation();

        List<Wolf> mine = new ArrayList<>();
        for (World w : Bukkit.getWorlds()) {
            for (Wolf wolf : w.getEntitiesByClass(Wolf.class)) {
                if (wolf.isTamed() && p.getUniqueId().equals(wolf.getOwnerUniqueId())) mine.add(wolf);
            }
        }

        int moved = 0;
        for (Wolf wolf : mine) {
            if (moved >= count) break;
            wolf.setSitting(false);
            wolf.teleport(scatter(base));
            moved++;
        }

        int spawned = 0;
        while (moved + spawned < count) {
            p.getWorld().spawn(scatter(base), Wolf.class, dog -> {
                dog.setTamed(true);
                dog.setOwner(p);
                dog.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, "dog");
            });
            spawned++;
        }
        p.sendMessage("§6Woof! " + moved + " teleported, " + spawned + " spawned.");
    }
}
