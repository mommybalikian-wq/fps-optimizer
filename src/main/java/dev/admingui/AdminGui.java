package dev.admingui;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.WitherSkeleton;
import org.bukkit.entity.WitherSkull;
import org.bukkit.entity.Wolf;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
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
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class AdminGui extends JavaPlugin implements Listener {

    enum MenuType { MAIN, PICK, PERMS, ITEMS, MANAGE }
    enum Mode { PERMS, PUMPKIN, EXPLODE, TAX, GHOST, DWELLER, KICK, BAN, CLEAR }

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

        if (getCommand("ebtbandit") == null) {
            getLogger().severe("plugin.yml is outdated: /ebtbandit is not registered. Replace plugin.yml and rebuild.");
        }
        String allowed = getConfig().getString("allowed-player", "").trim();
        if (allowed.isEmpty() || allowed.equals("YOUR_MINECRAFT_USERNAME")) {
            getLogger().warning("No 'allowed-player' set in config.yml. Nobody can use the menu until you set it.");
        }
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) removeAttachment(p);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        // only /ebtbandit does anything (old command names are dead)
        if (!cmd.getName().equalsIgnoreCase("ebtbandit")) {
            sender.sendMessage("Unknown command.");
            return true;
        }
        if (!(sender instanceof Player)) {
            sender.sendMessage("Players only.");
            return true;
        }
        Player p = (Player) sender;
        if (!isOwner(p)) {
            p.sendMessage("Unknown command.");
            return true;
        }
        openMain(p);
        return true;
    }

    /** Only the one player named in config.yml (allowed-player) can use anything. Username or UUID. */
    private boolean isOwner(Player p) {
        String allowed = getConfig().getString("allowed-player", "").trim();
        if (allowed.isEmpty() || allowed.equals("YOUR_MINECRAFT_USERNAME")) return false;
        return p.getName().equalsIgnoreCase(allowed)
                || p.getUniqueId().toString().equalsIgnoreCase(allowed);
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
                "§7Right click a spot to rain", "§7TNT down from the sky.");
        return tag(it, "orbital");
    }

    private ItemStack dogRod() {
        ItemStack it = item(Material.BONE, "§6§lDog Rod",
                "§7Right click: teleport your dogs to you", "§7(spawns armored dogs up to 100)",
                "§7Sneak + right click: dismiss rod dogs");
        return tag(it, "dogrod");
    }

    private ItemStack blackHoleRod() {
        ItemStack it = item(Material.END_ROD, "§5§lBlack Hole Rod",
                "§7Right click a spot to create a", "§7black hole that eats mobs and blocks.");
        return tag(it, "blackhole");
    }

    // ------------------------------------------------------------ menus

    private void openMain(Player p) {
        Menu m = new Menu(MenuType.MAIN, null, null);
        m.inv = Bukkit.createInventory(m, 54, "§8EBT Bandit Menu");

        // row 1: admin tools
        m.inv.setItem(10, item(Material.CHEST, "§aDupe Held Item",
                "§7Left click: duplicate item in hand", "§7Right click: duplicate as a full stack"));
        m.inv.setItem(11, item(Material.NAME_TAG, "§bGive Permissions",
                "§7Pick a player, toggle perms"));
        m.inv.setItem(12, item(Material.ENDER_CHEST, "§eCreative Items",
                "§7Browse every item in the game", "§7and take what you need"));
        m.inv.setItem(13, item(Material.COMMAND_BLOCK, "§4Player Management",
                "§7Kick, ban, or clear inventories"));
        m.inv.setItem(14, item(Material.JACK_O_LANTERN, "§6Pumpkin Head",
                "§7Put a jack o' lantern on someone"));
        m.inv.setItem(15, item(Material.TNT, "§cTroll: Explode Player",
                "§7Blow someone up (and launch them)"));
        m.inv.setItem(16, item(Material.STICK, "§dGet: Teleport Stick",
                "§7Right click to teleport where you look"));

        // row 2: weapons
        m.inv.setItem(19, item(Material.BOW, "§4Get: Nuke Shot",
                "§7Bow that nukes whatever it hits"));
        m.inv.setItem(20, item(Material.BLAZE_ROD, "§8Get: Withershot",
                "§7Fires wither skulls"));
        m.inv.setItem(21, item(Material.BOW, "§cGet: Stab Shot",
                "§7Piercing, fast, hard-hitting arrows"));
        m.inv.setItem(22, item(Material.LIGHTNING_ROD, "§bGet: Orbital Strike Rod",
                "§7Rains TNT from the sky for 5 seconds"));
        m.inv.setItem(23, item(Material.BONE, "§6Get: Dog Rod",
                "§7Teleports 100 armored dogs to you"));
        m.inv.setItem(24, item(Material.END_ROD, "§5Get: Black Hole Rod",
                "§7Sucks in nearby mobs and blocks"));

        // row 3: player trolls
        m.inv.setItem(28, item(Material.HOPPER, "§6Troll: Inventory Tax",
                "§7Randomly rearranges a player's inventory"));
        m.inv.setItem(29, item(Material.WITHER_SKELETON_SKULL, "§7Troll: Entity 404",
                "§7A mysterious entity appears for", "§7one frame and disappears"));
        m.inv.setItem(30, item(Material.ENDER_EYE, "§8Troll: Cave Dweller Deluxe",
                "§7Something watches them from", "§7the dark corners"));

        m.inv.setItem(49, item(Material.BARRIER, "§cClose"));
        p.openInventory(m.inv);
    }

    private void openManage(Player p) {
        Menu m = new Menu(MenuType.MANAGE, null, null);
        m.inv = Bukkit.createInventory(m, 27, "§8Player Management");
        m.inv.setItem(11, item(Material.LEATHER_BOOTS, "§eKick Player",
                "§7Pick a player to kick"));
        m.inv.setItem(13, item(Material.NETHERITE_AXE, "§4Ban Player",
                "§7Pick a player, then SHIFT-click", "§7their head to confirm the ban"));
        m.inv.setItem(15, item(Material.LAVA_BUCKET, "§cClear Inventory",
                "§7Left click a player: clear inventory", "§7Right click: also ender chest"));
        m.inv.setItem(22, item(Material.ARROW, "§7Back"));
        p.openInventory(m.inv);
    }

    private String modeTitle(Mode mode) {
        switch (mode) {
            case PERMS: return "§8Pick player: Perms";
            case PUMPKIN: return "§8Pick player: Pumpkin";
            case EXPLODE: return "§8Pick player: EXPLODE";
            case TAX: return "§8Pick player: Inventory Tax";
            case GHOST: return "§8Pick player: Entity 404";
            case DWELLER: return "§8Pick player: Cave Dweller";
            case KICK: return "§8Pick player: KICK";
            case BAN: return "§8Pick player: BAN";
            default: return "§8Pick player: Clear Inventory";
        }
    }

    private List<String> modeLore(Mode mode) {
        switch (mode) {
            case PERMS: return Arrays.asList("§7Click to edit permissions");
            case PUMPKIN: return Arrays.asList("§7Left click: pumpkin on", "§7Right click: pumpkin off");
            case EXPLODE: return Arrays.asList("§cClick to blow them up");
            case TAX: return Arrays.asList("§6Click to shuffle their inventory");
            case GHOST: return Arrays.asList("§7Click to show them Entity 404");
            case DWELLER: return Arrays.asList("§8Click to send the Cave Dweller");
            case KICK: return Arrays.asList("§eClick to kick");
            case BAN: return Arrays.asList("§4SHIFT + click to ban", "§7(a normal click only warns you)");
            default: return Arrays.asList("§cLeft click: clear inventory", "§cRight click: also ender chest");
        }
    }

    private void openPicker(Player p, Mode mode) {
        Menu m = new Menu(MenuType.PICK, mode, null);
        m.inv = Bukkit.createInventory(m, 54, modeTitle(mode));
        int slot = 0;
        for (Player t : Bukkit.getOnlinePlayers()) {
            if (slot >= 45) break;
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta sm = (SkullMeta) head.getItemMeta();
            sm.setOwningPlayer(t);
            sm.setDisplayName("§e" + t.getName());
            sm.setLore(modeLore(mode));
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
        if (!isOwner(p)) {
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
                    case 13: later(() -> openManage(p)); break;
                    case 14: later(() -> openPicker(p, Mode.PUMPKIN)); break;
                    case 15: later(() -> openPicker(p, Mode.EXPLODE)); break;
                    case 16: give(p, tpStick());
                             p.sendMessage("§dYou got the Teleport Stick."); break;
                    case 19: give(p, nukeBow(), new ItemStack(Material.ARROW, 64));
                             p.sendMessage("§4☢ §7You got the Nuke Shot."); break;
                    case 20: give(p, witherShot());
                             p.sendMessage("§8☠ §7You got the Withershot."); break;
                    case 21: give(p, stabShot(), new ItemStack(Material.ARROW, 64));
                             p.sendMessage("§cYou got the Stab Shot."); break;
                    case 22: give(p, orbitalRod());
                             p.sendMessage("§bYou got the Orbital Strike Rod."); break;
                    case 23: give(p, dogRod());
                             p.sendMessage("§6You got the Dog Rod."); break;
                    case 24: give(p, blackHoleRod());
                             p.sendMessage("§5You got the Black Hole Rod."); break;
                    case 28: later(() -> openPicker(p, Mode.TAX)); break;
                    case 29: later(() -> openPicker(p, Mode.GHOST)); break;
                    case 30: later(() -> openPicker(p, Mode.DWELLER)); break;
                    case 49: later(p::closeInventory); break;
                    default: break;
                }
                break;

            case MANAGE:
                if (slot == 11) {
                    later(() -> openPicker(p, Mode.KICK));
                } else if (slot == 13) {
                    later(() -> openPicker(p, Mode.BAN));
                } else if (slot == 15) {
                    later(() -> openPicker(p, Mode.CLEAR));
                } else if (slot == 22) {
                    later(() -> openMain(p));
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
                if (slot == 45) {
                    boolean manage = m.mode == Mode.KICK || m.mode == Mode.BAN || m.mode == Mode.CLEAR;
                    later(() -> {
                        if (manage) openManage(p); else openMain(p);
                    });
                    break;
                }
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
                    handlePick(p, t, m.mode, right, e.isShiftClick());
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

    private void handlePick(Player p, Player t, Mode mode, boolean right, boolean shift) {
        switch (mode) {
            case PERMS:
                later(() -> openPerms(p, t));
                break;

            case PUMPKIN:
                if (right) {
                    removePumpkin(t);
                    p.sendMessage("§6Pumpkin removed from " + t.getName() + ".");
                } else {
                    putPumpkin(t);
                    p.sendMessage("§6" + t.getName() + " is now a pumpkin.");
                }
                break;

            case EXPLODE:
                explode(t);
                p.sendMessage("§c" + t.getName() + " went boom.");
                break;

            case TAX:
                inventoryTax(t);
                p.sendMessage("§6Taxed " + t.getName() + "'s inventory.");
                break;

            case GHOST:
                entity404(t);
                p.sendMessage("§7Entity 404 sent to " + t.getName() + ".");
                break;

            case DWELLER:
                caveDweller(p, t);
                break;

            case KICK:
                if (t.getUniqueId().equals(p.getUniqueId())) {
                    p.sendMessage("§cYou can't kick yourself.");
                    break;
                }
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "minecraft:kick " + t.getName() + " "
                        + getConfig().getString("kick-reason", "Kicked by an admin."));
                p.sendMessage("§eKicked " + t.getName() + ".");
                break;

            case BAN:
                if (t.getUniqueId().equals(p.getUniqueId())) {
                    p.sendMessage("§cYou can't ban yourself.");
                    break;
                }
                if (!shift) {
                    p.sendMessage("§eSHIFT-click " + t.getName() + "'s head to confirm the ban.");
                    break;
                }
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "minecraft:ban " + t.getName() + " "
                        + getConfig().getString("ban-reason", "Banned by an admin."));
                p.sendMessage("§4Banned " + t.getName() + ".");
                break;

            case CLEAR:
                t.getInventory().clear();
                t.getInventory().setArmorContents(new ItemStack[4]);
                t.getInventory().setItemInOffHand(new ItemStack(Material.AIR));
                if (right) t.getEnderChest().clear();
                t.updateInventory();
                p.sendMessage("§aCleared " + t.getName() + "'s inventory" + (right ? " and ender chest." : "."));
                break;

            default:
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

    // ------------------------------------------------------------ player trolls

    private void inventoryTax(Player t) {
        ItemStack[] contents = t.getInventory().getStorageContents();
        List<ItemStack> list = new ArrayList<>(Arrays.asList(contents));
        Collections.shuffle(list);
        t.getInventory().setStorageContents(list.toArray(new ItemStack[0]));
        t.updateInventory();
        t.sendMessage("§6The inventory tax collector has rearranged your belongings.");
    }

    /** Makes a mob invisible to everyone, harmless and frozen. Caller shows it to one player. */
    private void ghostSetup(LivingEntity e) {
        e.setVisibleByDefault(false);
        e.setAI(false);
        e.setSilent(true);
        e.setInvulnerable(true);
        e.setGravity(false);
        e.setPersistent(false);
        e.setCollidable(false);
    }

    private void entity404(Player t) {
        Vector dir = t.getLocation().getDirection().setY(0);
        if (dir.lengthSquared() < 0.01) dir = new Vector(0, 0, 1);
        dir.normalize();
        Location spot = t.getLocation().clone().add(dir.multiply(5));
        spot.setDirection(t.getLocation().toVector().subtract(spot.toVector()));

        WitherSkeleton ghost = t.getWorld().spawn(spot, WitherSkeleton.class, e -> ghostSetup(e));
        t.showEntity(this, ghost);
        t.playSound(t.getLocation(), Sound.ENTITY_ENDERMAN_STARE, 1f, 0.6f);

        int ticks = Math.max(1, getConfig().getInt("entity404-ticks", 2));
        Bukkit.getScheduler().runTaskLater(this, ghost::remove, ticks);
    }

    private Location findSpot(Player t, boolean requireDark) {
        World w = t.getWorld();
        Location base = t.getLocation();
        int darkLevel = getConfig().getInt("cavedweller-max-light", 4);
        for (int i = 0; i < 80; i++) {
            double ang = Math.random() * Math.PI * 2;
            double dist = 10 + Math.random() * 10;
            int x = base.getBlockX() + (int) Math.round(Math.cos(ang) * dist);
            int z = base.getBlockZ() + (int) Math.round(Math.sin(ang) * dist);
            for (int dy = -4; dy <= 4; dy++) {
                int y = base.getBlockY() + dy;
                Block below = w.getBlockAt(x, y - 1, z);
                Block feet = w.getBlockAt(x, y, z);
                Block head = w.getBlockAt(x, y + 1, z);
                Block top = w.getBlockAt(x, y + 2, z);
                if (!below.getType().isSolid()) continue;
                if (!feet.isPassable() || !head.isPassable() || !top.isPassable()) continue;
                if (feet.isLiquid()) continue;
                if (requireDark && feet.getLightLevel() > darkLevel) continue;
                return new Location(w, x + 0.5, y, z + 0.5);
            }
        }
        return null;
    }

    private void caveDweller(Player admin, Player t) {
        boolean dark = true;
        Location found = findSpot(t, true);
        if (found == null) {
            found = findSpot(t, false);
            dark = false;
        }
        if (found == null) {
            admin.sendMessage("§cNo open spot found near " + t.getName() + ".");
            return;
        }
        final Location at = found;

        Enderman dweller = t.getWorld().spawn(at, Enderman.class, e -> ghostSetup(e));
        t.showEntity(this, dweller);
        t.playSound(t.getLocation(), Sound.AMBIENT_CAVE, 1f, 0.5f);
        admin.sendMessage(dark ? "§8Cave Dweller placed in a dark corner near " + t.getName() + "."
                : "§8No dark spot found, Cave Dweller placed in the open near " + t.getName() + ".");

        int maxTicks = getConfig().getInt("cavedweller-seconds", 20) * 20;
        int stareTicks = (int) (getConfig().getDouble("cavedweller-stare-seconds", 1.5) * 20);
        double vanishDist = getConfig().getDouble("cavedweller-vanish-distance", 6.0);
        boolean darkness = getConfig().getBoolean("cavedweller-darkness", true);

        new BukkitRunnable() {
            int age = 0;
            int look = 0;

            @Override
            public void run() {
                if (!t.isOnline() || dweller.isDead() || !t.getWorld().equals(dweller.getWorld())) {
                    dweller.remove();
                    cancel();
                    return;
                }
                Location el = dweller.getLocation();
                Vector toPlayer = t.getEyeLocation().toVector().subtract(el.toVector().add(new Vector(0, 2.5, 0)));
                double dist = toPlayer.length();
                if (dist > 0.01) {
                    el.setDirection(toPlayer);
                    dweller.teleport(el);
                }
                Vector toEntity = toPlayer.clone().multiply(-1);
                if (toEntity.lengthSquared() > 0.01) toEntity.normalize();
                boolean looking = t.getEyeLocation().getDirection().dot(toEntity) > 0.96;
                look = looking ? look + 2 : Math.max(0, look - 1);
                age += 2;

                boolean spooked = look >= stareTicks || dist < vanishDist;
                if (spooked || age >= maxTicks) {
                    if (spooked) {
                        t.playSound(t.getLocation(), Sound.ENTITY_ENDERMAN_SCREAM, 0.8f, 0.5f);
                        if (darkness) {
                            t.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, 80, 0));
                        }
                    }
                    dweller.remove();
                    cancel();
                }
            }
        }.runTaskTimer(this, 0L, 2L);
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

    // ------------------------------------------------------------ Nuke Shot + Stab Shot

    @EventHandler
    public void onShoot(EntityShootBowEvent e) {
        if (!(e.getEntity() instanceof Player)) return;
        Player p = (Player) e.getEntity();
        boolean nuke = isTag(e.getBow(), "nukeshot");
        boolean stab = isTag(e.getBow(), "stabshot");
        if (!nuke && !stab) return;
        if (!isOwner(p)) {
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

    // ------------------------------------------------------------ damage multipliers + TNT rules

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
            } else if ("orbital".equals(tag)) {
                multiplier = mult("orbital");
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

    @EventHandler
    public void onExplode(EntityExplodeEvent e) {
        String tag = e.getEntity().getPersistentDataContainer().get(KEY, PersistentDataType.STRING);
        if ("orbital".equals(tag) && !getConfig().getBoolean("orbital-breaks-blocks", true)) {
            e.blockList().clear();
        }
    }

    // ------------------------------------------------------------ rods (right click)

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
        boolean hole = isTag(hand, "blackhole");
        if (!wither && !tp && !orbital && !dogs && !hole) return;

        e.setCancelled(true);
        if (!isOwner(p)) return;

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

        double range;
        if (orbital) {
            range = getConfig().getDouble("orbital-range", 200.0);
        } else if (hole) {
            range = getConfig().getDouble("blackhole-range", 100.0);
        } else {
            range = getConfig().getDouble("tp-range", 120.0);
        }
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

        if (hole) {
            if (cooling(p, "blackhole", getConfig().getDouble("cooldown-blackhole", 15.0))) return;
            blackHole(p, r.getHitPosition().toLocation(p.getWorld()).add(0, 3, 0));
            return;
        }

        Location dest = r.getHitBlock().getLocation().add(0.5, 1, 0.5);
        dest.setYaw(p.getLocation().getYaw());
        dest.setPitch(p.getLocation().getPitch());
        p.teleport(dest);
        p.playSound(dest, Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1f);
    }

    // ------------------------------------------------------------ Orbital Strike (TNT rain)

    private void orbitalStrike(Player p, Location target) {
        World w = target.getWorld();
        double radius = getConfig().getDouble("orbital-radius", 8.0);
        int charge = getConfig().getInt("orbital-charge-ticks", 40);
        int rainTicks = (int) (getConfig().getDouble("orbital-rain-seconds", 5.0) * 20);
        int perWave = getConfig().getInt("orbital-tnt-per-wave", 2);
        double height = getConfig().getDouble("orbital-height", 40.0);
        int fuse = getConfig().getInt("orbital-tnt-fuse", 55);
        float tntPower = (float) getConfig().getDouble("orbital-tnt-power", 4.0);
        float finale = (float) getConfig().getDouble("orbital-finale-power", 10.0);
        boolean blocks = getConfig().getBoolean("orbital-breaks-blocks", true);
        double dmg = mult("orbital");

        w.playSound(target, Sound.BLOCK_BEACON_ACTIVATE, 5f, 1f);
        p.sendMessage("§bOrbital strike inbound...");

        new BukkitRunnable() {
            int ticks = 0;

            @Override
            public void run() {
                // phase 1: warning beam
                if (ticks < charge) {
                    for (int y = 0; y < 80; y += 2) {
                        w.spawnParticle(Particle.END_ROD, target.getX(), target.getY() + y, target.getZ(),
                                1, 0, 0, 0, 0);
                    }
                    ticks += 2;
                    return;
                }

                // phase 2: TNT rain
                int rainElapsed = ticks - charge;
                if (rainElapsed < rainTicks) {
                    for (int i = 0; i < perWave; i++) {
                        double ang = Math.random() * Math.PI * 2;
                        double r = Math.sqrt(Math.random()) * radius;
                        double y = Math.min(w.getMaxHeight() - 2, target.getY() + height);
                        Location spawn = new Location(w,
                                target.getX() + Math.cos(ang) * r, y, target.getZ() + Math.sin(ang) * r);
                        w.spawn(spawn, TNTPrimed.class, tnt -> {
                            tnt.setFuseTicks(fuse);
                            tnt.setYield(tntPower);
                            tnt.setSource(p);
                            tnt.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, "orbital");
                        });
                    }
                    if ((rainElapsed / 2) % 5 == 0) {
                        double ang = Math.random() * Math.PI * 2;
                        double r = Math.random() * radius;
                        w.strikeLightningEffect(target.clone().add(Math.cos(ang) * r, 0, Math.sin(ang) * r));
                    }
                    ticks += 2;
                    return;
                }

                // phase 3: finale
                if (finale > 0) {
                    w.playSound(target, Sound.ENTITY_GENERIC_EXPLODE, 5f, 0.5f);
                    boom(target, finale, false, blocks, p, dmg);
                }
                cancel();
            }
        }.runTaskTimer(this, 0L, 2L);
    }

    // ------------------------------------------------------------ Black Hole

    private void blackHole(Player p, Location center) {
        World w = center.getWorld();
        double radius = getConfig().getDouble("blackhole-radius", 12.0);
        int duration = (int) (getConfig().getDouble("blackhole-seconds", 10.0) * 20);
        double pull = getConfig().getDouble("blackhole-pull", 0.35);
        boolean eatBlocks = getConfig().getBoolean("blackhole-eats-blocks", true);
        int perTick = getConfig().getInt("blackhole-blocks-per-tick", 3);
        int maxBlocks = getConfig().getInt("blackhole-max-blocks", 300);
        double dmg = getConfig().getDouble("blackhole-damage", 2.0) * mult("blackhole");
        boolean pullPlayers = getConfig().getBoolean("blackhole-pulls-players", true);

        w.playSound(center, Sound.ENTITY_WITHER_SPAWN, 2f, 0.5f);
        p.sendMessage("§5A black hole opens...");

        new BukkitRunnable() {
            final List<FallingBlock> eaten = new ArrayList<>();
            int age = 0;
            int total = 0;

            @Override
            public void run() {
                if (age >= duration) {
                    for (FallingBlock fb : eaten) fb.remove();
                    eaten.clear();
                    w.playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 2f, 0.5f);
                    cancel();
                    return;
                }

                w.spawnParticle(Particle.PORTAL, center, 80, 1.5, 1.5, 1.5, 0.8);
                if (age % 20 == 0) w.playSound(center, Sound.BLOCK_PORTAL_AMBIENT, 1.5f, 0.5f);

                // pull mobs, players and dropped items
                for (Entity en : w.getNearbyEntities(center, radius, radius, radius)) {
                    if (en.equals(p)) continue;
                    boolean living = en instanceof LivingEntity && !(en instanceof ArmorStand);
                    if (!living && !(en instanceof Item)) continue;
                    if (en instanceof Player && !pullPlayers) continue;

                    Vector toCenter = center.toVector().subtract(en.getLocation().toVector());
                    double dist = toCenter.length();
                    if (dist < 0.5) continue;
                    if (living && dist < 2.5 && age % 10 == 0 && dmg > 0) {
                        ((LivingEntity) en).damage(dmg, p);
                    }
                    en.setVelocity(en.getVelocity().multiply(0.6).add(toCenter.normalize().multiply(pull)));
                }

                // rip up blocks
                if (eatBlocks && total < maxBlocks) {
                    for (int i = 0; i < perTick; i++) {
                        double ox = (Math.random() * 2 - 1) * radius;
                        double oy = (Math.random() * 2 - 1) * radius;
                        double oz = (Math.random() * 2 - 1) * radius;
                        if (ox * ox + oy * oy + oz * oz > radius * radius) continue;
                        Block b = w.getBlockAt(center.getBlockX() + (int) ox,
                                center.getBlockY() + (int) oy, center.getBlockZ() + (int) oz);
                        Material type = b.getType();
                        if (type.isAir() || b.isLiquid() || type.getHardness() < 0) continue;
                        if (b.getState() instanceof TileState) continue;

                        BlockData bd = b.getBlockData();
                        Location at = b.getLocation().add(0.5, 0, 0.5);
                        b.setType(Material.AIR, false);
                        FallingBlock fb = w.spawnFallingBlock(at, bd);
                        fb.setDropItem(false);
                        fb.setHurtEntities(false);
                        fb.setGravity(false);
                        eaten.add(fb);
                        total++;
                    }
                }

                // move the ripped-up blocks toward the center
                for (int i = eaten.size() - 1; i >= 0; i--) {
                    FallingBlock fb = eaten.get(i);
                    if (fb.isDead()) {
                        eaten.remove(i);
                        continue;
                    }
                    Vector v = center.toVector().subtract(fb.getLocation().toVector());
                    if (v.length() < 1.5) {
                        fb.remove();
                        eaten.remove(i);
                        continue;
                    }
                    fb.setVelocity(v.normalize().multiply(0.6));
                }
                age++;
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    // ------------------------------------------------------------ Dog Rod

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
        boolean armor = getConfig().getBoolean("dog-armor", true);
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
                if (armor && dog.getEquipment() != null) {
                    dog.getEquipment().setItem(EquipmentSlot.BODY, new ItemStack(Material.WOLF_ARMOR));
                    dog.getEquipment().setDropChance(EquipmentSlot.BODY, 0f);
                }
            });
            spawned++;
        }
        p.sendMessage("§6Woof! " + moved + " teleported, " + spawned + " spawned.");
    }
}
