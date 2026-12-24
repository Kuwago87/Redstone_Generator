package me.tony.redstonegenerator;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.block.data.type.Door;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Control panels: a lectern (ancient or orange skin) with 15 switches. Each switch has its own links -
 * generators, transformers (all their generators) and contraptions a generator powers through a continuous
 * link (lamps, doors, force fields, irises...) - and turns them all on or off at once. Links are made by
 * hand, like generators to a transformer.
 * A panel can also have power sources (generators and transformers, linked with its link button): then a
 * switch can link any contraption inside those generators' zones directly. The panel adds it to the
 * generator as a continuous link that the switch owns - it's on only while the switch is on (and the
 * generator runs). No distance limit: the generator's zone is the limit. Saved to panels.yml.
 */
public final class ControlPanels implements Listener {

    public static final List<String> COLORS = List.of("ancient", "orange");

    /** The ancient panel used to be called "blue": old items and panels.yml entries still say that. */
    public static String normalize(String color) {
        return "blue".equals(color) ? "ancient" : color;
    }
    public static final int SWITCHES = 15;

    private static final class Switch {
        boolean on;
        /** The player's name for this switch, or null for "Switch N". */
        String name;
        final List<GeneratorManager.BlockPos> links = new ArrayList<>();
        /** Links this switch added to a power source as continuous links: on only while the switch is on. */
        final Set<GeneratorManager.BlockPos> owned = new HashSet<>();
    }

    private static final class Panel {
        final int id;
        final String color;
        final Switch[] switches = new Switch[SWITCHES];
        /** Generators and transformers that power contraptions linked straight to a switch. */
        final List<GeneratorManager.BlockPos> sources = new ArrayList<>();

        Panel(int id, String color) {
            this.id = id;
            this.color = color;
            for (int i = 0; i < SWITCHES; i++) switches[i] = new Switch();
        }
    }

    /** A player linking things to one switch of a panel (index SOURCES: power sources to the panel). */
    private record Linking(Location panel, int index) { }

    /** Linking index for the panel's power sources. */
    private static final int SOURCES = -1;
    /** The panel's power source button: row 3, slot 1 (the link icon in the window art). */
    public static final int SLOT_SOURCES = 18;
    public static final int MAX_SOURCES = 8;

    public static final int MAX_NAME = 32;

    /** The switch's name, or "Switch N" if it has none. */
    private static String label(Switch sw, int index) {
        return sw.name != null ? sw.name : "Switch " + (index + 1);
    }

    private final RedstoneGeneratorPlugin plugin;
    private final GeneratorManager manager;
    private final NamespacedKey keyPanel;
    private final File file;
    private final Map<Location, Panel> panels = new HashMap<>();
    /** Panels in worlds that aren't loaded: kept as they are so they're not lost on save. */
    private final Map<String, ConfigurationSection> unloaded = new HashMap<>();
    private final Map<UUID, Linking> linking = new HashMap<>();
    /** Floating labels over what's linked, shown only to the player linking (like a generator's). */
    private final Map<UUID, List<TextDisplay>> labels = new HashMap<>();
    /** Players typing a new name for a switch in chat. */
    private final Map<UUID, Linking> renaming = new HashMap<>();
    private int nextId = 1;
    /** Contraptions owned by a switch -> whether any owning switch is on (read by the generators every tick). */
    private final Map<Location, Boolean> gate = new HashMap<>();

    public ControlPanels(RedstoneGeneratorPlugin plugin, GeneratorManager manager) {
        this.plugin = plugin;
        this.manager = manager;
        this.keyPanel = new NamespacedKey(plugin, "control_panel");
        this.file = new File(plugin.getDataFolder(), "panels.yml");
        manager.setPanelGate((w, p) -> gate.get(new Location(w, p.x(), p.y(), p.z())));
    }

    /** Rebuilds the owned-contraption index after a switch, link or panel changed. */
    private void reindex() {
        gate.clear();
        for (Map.Entry<Location, Panel> e : panels.entrySet()) {
            World w = e.getKey().getWorld();
            if (w == null) continue;
            for (Switch sw : e.getValue().switches) {
                for (GeneratorManager.BlockPos pos : sw.owned) {
                    gate.merge(new Location(w, pos.x(), pos.y(), pos.z()), sw.on, Boolean::logicalOr);
                }
            }
        }
    }

    private boolean owned(World w, GeneratorManager.BlockPos pos) {
        return gate.containsKey(new Location(w, pos.x(), pos.y(), pos.z()));
    }

    public static String title(String color) {
        return color.substring(0, 1).toUpperCase(Locale.ROOT) + color.substring(1) + " Control Panel";
    }

    // ---------- item ----------
    public ItemStack createItem(String color) {
        ItemStack item = new ItemStack(Material.LECTERN);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(title(color), color.equals("ancient") ? NamedTextColor.AQUA : NamedTextColor.GOLD)
                .decoration(TextDecoration.ITALIC, false));
        meta.lore(List.of(
                plain("15 switches: each turns the generators,", NamedTextColor.GRAY),
                plain("transformers and contraptions linked to it on/off", NamedTextColor.GRAY),
                plain("Right-click to open, shift-click a switch to link", NamedTextColor.DARK_GRAY)));
        meta.getPersistentDataContainer().set(keyPanel, PersistentDataType.STRING, color);
        NamespacedKey model = AetheriusCore.skinModel(color + "_control_panel");
        if (model != null) meta.setItemModel(model);
        item.setItemMeta(meta);
        return item;
    }

    /** "ancient", "orange" or null if this isn't a control panel item (old "blue" items count as ancient). */
    public String colorOf(ItemStack item) {
        if (item == null || item.getType() != Material.LECTERN || !item.hasItemMeta()) return null;
        String c = normalize(item.getItemMeta().getPersistentDataContainer().get(keyPanel, PersistentDataType.STRING));
        return c != null && COLORS.contains(c) ? c : null;
    }

    public boolean isPanel(Block b) {
        return b.getType() == Material.LECTERN && panels.containsKey(b.getLocation());
    }

    /** Skins for Aetherius Core: every panel and its lectern model. */
    public Map<Location, String> blockSkins() {
        Map<Location, String> out = new HashMap<>();
        for (Map.Entry<Location, Panel> e : panels.entrySet()) out.put(e.getKey().clone(), e.getValue().color + "_control_panel");
        return out;
    }

    // ---------- placing / breaking ----------
    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        String color = colorOf(e.getItemInHand());
        if (color == null) return;
        panels.put(e.getBlockPlaced().getLocation(), new Panel(nextId++, color));
        save();
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (linking.containsKey(p.getUniqueId())) { // never break blocks while linking
            e.setCancelled(true);
            p.sendActionBar(Component.text("Finish linking first (left-click the control panel).", NamedTextColor.RED));
            return;
        }
        Block b = e.getBlock();
        if (!isPanel(b)) return;
        Panel panel = panels.remove(b.getLocation());
        releaseOwned(b.getWorld(), panel);
        save();
        if (p.getGameMode() != GameMode.CREATIVE) {
            e.setDropItems(false);
            b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.5, 0.5), createItem(panel.color));
        }
    }

    /** A panel is gone: the contraptions its switches added to generators are unlinked from them again. */
    private void releaseOwned(World w, Panel panel) {
        List<GeneratorManager.BlockPos> all = new ArrayList<>();
        for (Switch sw : panel.switches) { all.addAll(sw.owned); sw.owned.clear(); }
        reindex();
        for (GeneratorManager.BlockPos pos : all) unlinkOwned(w, pos);
    }

    /** Removes a switch-owned contraption from the generator it was added to. */
    private void unlinkOwned(World w, GeneratorManager.BlockPos pos) {
        if (owned(w, pos)) return; // another switch still owns it
        Block target = w.getBlockAt(pos.x(), pos.y(), pos.z());
        Block gen = manager.generatorLinking(target);
        if (gen != null && manager.isLinked(gen, target, false)) manager.toggleLink(gen, target, false);
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        e.blockList().removeIf(this::isPanel);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        e.blockList().removeIf(this::isPanel);
    }

    // ---------- clicking ----------
    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        if (e.getAction() == Action.LEFT_CLICK_BLOCK) {
            Linking l = linking.get(p.getUniqueId());
            if (l == null) return;
            if (manager.isEditing(p)) { // started linking a generator or transformer instead
                stopLinking(p.getUniqueId());
                return;
            }
            e.setCancelled(true);
            if (e.getHand() == EquipmentSlot.HAND && e.getClickedBlock() != null) linkClick(p, l, e.getClickedBlock());
            return;
        }
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Block b = e.getClickedBlock();
        if (b == null || !isPanel(b)) return;
        if (p.isSneaking() && !p.getInventory().getItemInMainHand().getType().isAir()) return; // placing against it
        e.setCancelled(true); // no book goes on it, no lectern screen
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (!p.hasPermission("redstonegenerator.use")) {
            p.sendMessage(Component.text("You can't use this.", NamedTextColor.RED));
            return;
        }
        p.openInventory(new Gui(b.getLocation()).getInventory());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        stopLinking(e.getPlayer().getUniqueId());
        renaming.remove(e.getPlayer().getUniqueId());
    }

    // ---------- renaming ----------
    private void startRenaming(Player p, Location panel, int index, Switch sw) {
        renaming.put(p.getUniqueId(), new Linking(panel, index));
        p.sendMessage(Component.text("Type a new name for " + label(sw, index) + " in chat (up to " + MAX_NAME
                + " characters). Type \"reset\" to remove its name or \"cancel\" to keep it.", NamedTextColor.YELLOW));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent e) {
        Player p = e.getPlayer();
        Linking r = renaming.remove(p.getUniqueId());
        if (r == null) return;
        e.setCancelled(true); // the name isn't sent to everyone
        String text = PlainTextComponentSerializer.plainText().serialize(e.message()).strip();
        Bukkit.getScheduler().runTask(plugin, () -> rename(p, r, text));
    }

    private void rename(Player p, Linking r, String text) {
        Panel panel = panels.get(r.panel());
        if (panel == null || !isPanel(r.panel().getBlock())) {
            p.sendMessage(Component.text("The control panel is gone.", NamedTextColor.RED));
            return;
        }
        Switch sw = panel.switches[r.index()];
        String old = label(sw, r.index());
        if (text.isEmpty() || text.equalsIgnoreCase("cancel")) {
            p.sendMessage(Component.text("Kept the name " + old + ".", NamedTextColor.GRAY));
        } else if (text.equalsIgnoreCase("reset")) {
            sw.name = null;
            save();
            p.sendMessage(Component.text(old + " is called " + label(sw, r.index()) + " again.", NamedTextColor.GREEN));
        } else {
            sw.name = text.length() > MAX_NAME ? text.substring(0, MAX_NAME) : text;
            save();
            p.sendMessage(Component.text("Renamed " + old + " to " + sw.name + ".", NamedTextColor.GREEN));
        }
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 1f, 1.2f);
        if (p.hasPermission("redstonegenerator.use") && p.getLocation().getWorld() == r.panel().getWorld()
                && p.getLocation().distanceSquared(r.panel()) < 64) {
            p.openInventory(new Gui(r.panel()).getInventory()); // back to the panel
        }
    }

    private void startLinking(Player p, Location panel, int index) {
        manager.stopEditing(p);
        linking.put(p.getUniqueId(), new Linking(panel, index));
        refreshLabels(p);
        Panel panel0 = panels.get(panel);
        if (index == SOURCES) {
            p.sendMessage(Component.text("Linking power sources: left-click generators and transformers to link them "
                    + "to this control panel, left-click one again to unlink. Then its switches can link lamps, doors "
                    + "and other contraptions anywhere in those generators' zones. Left-click the control panel to finish.",
                    NamedTextColor.YELLOW));
            return;
        }
        String name = panel0 == null ? "Switch " + (index + 1) : label(panel0.switches[index], index);
        p.sendMessage(Component.text("Linking " + name + ": left-click generators, transformers and contraptions "
                + "(lamps, doors... inside the zone of one of this panel's power sources, or already linked to a "
                + "generator) to link them, left-click one again to unlink. Left-click the control panel to finish.",
                NamedTextColor.YELLOW));
    }

    /** The source generators whose zone a contraption may be in: linked generators and transformers' members. */
    private List<Location> sourceGenerators(World w, Panel panel) {
        List<Location> out = new ArrayList<>();
        for (GeneratorManager.BlockPos pos : panel.sources) {
            Location l = new Location(w, pos.x(), pos.y(), pos.z());
            if (manager.stateAt(l) != null) out.add(l);
            else out.addAll(manager.membersOf(l));
        }
        return out;
    }

    private void sourceClick(Player p, Linking l, Panel panel, Block clicked) {
        Block target = clicked;
        target = manager.generatorPart(clicked);
        if (!manager.isGenerator(target) && !manager.isTransformer(target)) {
            p.sendActionBar(Component.text("Only generators and transformers can power a control panel.", NamedTextColor.RED));
            return;
        }
        if (!target.getWorld().equals(l.panel().getWorld())) {
            p.sendActionBar(Component.text("That's in another world.", NamedTextColor.RED));
            return;
        }
        GeneratorManager.BlockPos pos = GeneratorManager.BlockPos.of(target);
        boolean unlink = panel.sources.contains(pos);
        if (!unlink) {
            if (panel.sources.size() >= MAX_SOURCES) {
                p.sendActionBar(Component.text("This panel has the most power sources it can (" + MAX_SOURCES + ").", NamedTextColor.RED));
                return;
            }
            panel.sources.add(pos);
        } else {
            panel.sources.remove(pos);
        }
        save();
        refreshLabels(p);
        p.sendActionBar(Component.text((unlink ? "Unlinked" : "Linked") + " (power sources: " + panel.sources.size() + ")",
                unlink ? NamedTextColor.GOLD : NamedTextColor.GREEN));
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 1f, unlink ? 0.8f : 1.4f);
    }

    private void linkClick(Player p, Linking l, Block clicked) {
        Panel panel = panels.get(l.panel());
        if (panel == null || !isPanel(l.panel().getBlock())) {
            stopLinking(p.getUniqueId());
            p.sendActionBar(Component.text("The control panel is gone, linking ended.", NamedTextColor.RED));
            return;
        }
        if (clicked.getLocation().equals(l.panel())) {
            stopLinking(p.getUniqueId());
            p.sendActionBar(Component.text("Finished linking " + (l.index() == SOURCES ? "power sources"
                    : label(panel.switches[l.index()], l.index())) + ".", NamedTextColor.GREEN));
            return;
        }
        if (l.index() == SOURCES) { sourceClick(p, l, panel, clicked); return; }
        if (!clicked.getWorld().equals(l.panel().getWorld())) {
            p.sendActionBar(Component.text("That's in another world.", NamedTextColor.RED));
            return;
        }
        Switch sw = panel.switches[l.index()];
        World w = clicked.getWorld();
        Block target = manager.generatorPart(clicked); // any part of a ZPM station counts as the station
        Block source = null; // the generator a new owned contraption is added to
        if (!manager.isGenerator(target) && !manager.isTransformer(target)) {
            target = manager.normalize(clicked);
            GeneratorManager.BlockPos tp = GeneratorManager.BlockPos.of(target);
            if (!sw.links.contains(tp)) {
                if (owned(w, tp)) {
                    p.sendActionBar(Component.text("That's already on another control panel switch.", NamedTextColor.RED));
                    return;
                }
                if (manager.contraptionOn(target) == null) { // not linked to a generator yet: a power source's zone?
                    if (!manager.isLinkable(target, false) || target.getType() == Material.LEVER) {
                        p.sendActionBar(Component.text("Only generators, transformers and contraptions (lamps, doors, "
                                + "trapdoors, pistons, rails...) can go on a switch.", NamedTextColor.RED));
                        return;
                    }
                    for (Location gl : sourceGenerators(w, panel)) {
                        GeneratorManager.State st = manager.stateAt(gl);
                        if (st != null && manager.inZone(gl.getBlock(), st.radius(), target)) { source = gl.getBlock(); break; }
                    }
                    if (source == null) {
                        p.sendActionBar(Component.text(panel.sources.isEmpty()
                                ? "Link a power source first (the link button on the panel), or link it to a generator."
                                : "That's outside the zones of this panel's power sources.", NamedTextColor.RED));
                        return;
                    }
                }
            }
        }
        GeneratorManager.BlockPos pos = GeneratorManager.BlockPos.of(target);
        boolean unlink = sw.links.contains(pos);
        if (!unlink) {
            String refusal = source == null ? null : manager.linkRefusal(source, target, false);
            if (refusal != null) {
                p.sendActionBar(Component.text(refusal, NamedTextColor.RED));
                return;
            }
            if (manager.isExternal(target) && !manager.mayLinkExternal(p, target)) {
                p.sendActionBar(Component.text("You can't link that - it belongs to someone else.", NamedTextColor.RED));
                return;
            }
            sw.links.add(pos);
            if (source != null) {
                sw.owned.add(pos);
                reindex(); // owned before it's linked, so it doesn't flash on with the generator
                manager.toggleLink(source, target, false);
            }
        } else {
            sw.links.remove(pos);
            if (sw.owned.remove(pos)) {
                reindex();
                unlinkOwned(w, pos);
            }
        }
        save();
        refreshLabels(p);
        p.sendActionBar(Component.text((unlink ? "Unlinked" : "Linked") + " (" + label(sw, l.index()) + ": "
                + sw.links.size() + " linked)", unlink ? NamedTextColor.GOLD : NamedTextColor.GREEN));
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 1f, unlink ? 0.8f : 1.4f);
    }

    // ---------- labels ----------
    private void stopLinking(UUID id) {
        linking.remove(id);
        removeLabels(id);
    }

    private void removeLabels(UUID id) {
        List<TextDisplay> list = labels.remove(id);
        if (list != null) for (TextDisplay td : list) td.remove();
    }

    /** Called when the plugin is disabled. */
    public void shutdown() {
        for (UUID id : new ArrayList<>(labels.keySet())) removeLabels(id);
        linking.clear();
    }

    /** Labels the panel and everything on the switch (or the power sources) the player is linking. */
    private void refreshLabels(Player p) {
        removeLabels(p.getUniqueId());
        Linking l = linking.get(p.getUniqueId());
        if (l == null) return;
        Panel panel = panels.get(l.panel());
        World w = l.panel().getWorld();
        if (panel == null || w == null) return;
        List<TextDisplay> list = new ArrayList<>();
        Location pl = l.panel();
        boolean sources = l.index() == SOURCES;
        Switch sw = sources ? null : panel.switches[l.index()];
        String second = sources ? panel.sources.size() + " power sources" : label(sw, l.index()) + ": " + sw.links.size() + " linked";
        list.add(manager.spawnLabel(p, w, pl.getX() + 0.5, pl.getY() + 1.6, pl.getZ() + 0.5,
                Component.text(title(panel.color) + " #" + panel.id, panel.color.equals("ancient") ? NamedTextColor.AQUA : NamedTextColor.GOLD)
                        .append(Component.newline()).append(Component.text(second, NamedTextColor.GRAY))));
        for (GeneratorManager.BlockPos pos : sources ? panel.sources : sw.links) {
            if (!w.isChunkLoaded(pos.x() >> 4, pos.z() >> 4)) continue;
            Location at = new Location(w, pos.x(), pos.y(), pos.z());
            Block b = at.getBlock();
            GeneratorManager.State st = manager.stateAt(at);
            GeneratorManager.Transformer t = st == null ? manager.transformer(at) : null;
            Component text;
            if (st != null) {
                text = Component.text((sources ? "Power source: " : "") + "Generator #" + st.id()
                        + (sources ? " (zone " + st.radius() + ")" : ""), NamedTextColor.GOLD);
            } else if (t != null) {
                text = Component.text((sources ? "Power source: " : "") + "Transformer #" + t.id(), NamedTextColor.GOLD);
            } else if (sources) {
                text = Component.text("Missing power source", NamedTextColor.RED);
            } else {
                Boolean on = manager.contraptionOn(b);
                if (on == null) {
                    text = Component.text(label(sw, l.index()) + " - not linked to a generator", NamedTextColor.RED);
                } else {
                    text = Component.text(label(sw, l.index()) + " (" + (on ? "ON" : "OFF") + ")", on ? NamedTextColor.GREEN : NamedTextColor.GRAY);
                }
            }
            double y = pos.y() + (b.getBlockData() instanceof Door ? 2.3 : 1.3);
            list.add(manager.spawnLabel(p, w, pos.x() + 0.5, y, pos.z() + 0.5, text));
        }
        labels.put(p.getUniqueId(), list);
    }

    /** Once a second: tell linking players what to do and sparkle what's linked to their switch. */
    public void linkFeedback() {
        for (Iterator<Map.Entry<UUID, Linking>> it = linking.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Linking> en = it.next();
            Player p = Bukkit.getPlayer(en.getKey());
            Location pl = en.getValue().panel();
            Panel panel = panels.get(pl);
            if (p == null || !p.isOnline() || panel == null || pl.getWorld() == null) {
                it.remove();
                removeLabels(en.getKey());
                continue;
            }
            p.spawnParticle(Particle.WAX_ON, pl.getX() + 0.5, pl.getY() + 1.2, pl.getZ() + 0.5, 4, 0.25, 0.1, 0.25, 0.0);
            if (en.getValue().index() == SOURCES) {
                p.sendActionBar(Component.text("Linking power sources (" + panel.sources.size()
                        + " linked): left-click generators/transformers. Left-click the panel to finish.", NamedTextColor.YELLOW));
                for (GeneratorManager.BlockPos pos : panel.sources) {
                    p.spawnParticle(Particle.HAPPY_VILLAGER, pos.x() + 0.5, pos.y() + 1.2, pos.z() + 0.5, 3, 0.2, 0.2, 0.2, 0.0);
                }
                continue;
            }
            Switch sw = panel.switches[en.getValue().index()];
            p.sendActionBar(Component.text("Linking " + label(sw, en.getValue().index()) + " (" + sw.links.size()
                    + " linked): left-click things to link/unlink. Left-click the panel to finish.", NamedTextColor.YELLOW));
            for (GeneratorManager.BlockPos pos : sw.links) {
                p.spawnParticle(Particle.HAPPY_VILLAGER, pos.x() + 0.5, pos.y() + 1.2, pos.z() + 0.5, 3, 0.2, 0.2, 0.2, 0.0);
            }
        }
    }

    // ---------- switching ----------
    private enum Kind { GENERATOR, TRANSFORMER, CONTRAPTION, MISSING, UNLOADED }

    private Kind kind(World w, GeneratorManager.BlockPos pos) {
        Location l = new Location(w, pos.x(), pos.y(), pos.z());
        if (manager.stateAt(l) != null) return Kind.GENERATOR;
        if (manager.transformer(l) != null) return Kind.TRANSFORMER;
        if (!w.isChunkLoaded(pos.x() >> 4, pos.z() >> 4)) return Kind.UNLOADED;
        return manager.contraptionOn(w.getBlockAt(pos.x(), pos.y(), pos.z())) != null ? Kind.CONTRAPTION : Kind.MISSING;
    }

    private static boolean loaded(Location l) {
        return l.getWorld() != null && l.getWorld().isChunkLoaded(l.getBlockX() >> 4, l.getBlockZ() >> 4);
    }

    /** Switches a generator; returns an error message or null. */
    private String setGenerator(Location gl, boolean on) {
        GeneratorManager.State s = manager.stateAt(gl);
        if (s == null) return "a generator is gone";
        if (!loaded(gl) || !manager.isGenerator(gl.getBlock())) return "generator #" + s.id() + " isn't loaded";
        if (s.active() == on) return null;
        if (on && !manager.hasEnergy(gl, s)) return "generator #" + s.id() + (manager.isZpm(s) ? " has no charged ZPM" : " has no fuel");
        manager.setActive(gl.getBlock(), on);
        return null;
    }

    private String setTransformer(Location tl, boolean on) {
        GeneratorManager.Transformer t = manager.transformer(tl);
        if (t == null) return "a transformer is gone";
        if (t.members().isEmpty()) return "transformer #" + t.id() + " has no generators";
        String error = null;
        boolean any = false;
        for (int id : t.members()) {
            Location gl = manager.locationOf(id);
            if (gl == null) continue;
            String err = setGenerator(gl, on);
            if (err == null) any = true; else error = err;
        }
        return any ? null : error;
    }

    private String setContraption(Block b, boolean on) {
        Boolean now = manager.contraptionOn(b);
        if (now == null) return "a contraption isn't linked to a generator anymore";
        if (owned(b.getWorld(), GeneratorManager.BlockPos.of(b))) { // the switch decides: just re-apply it
            manager.reapply(b);
            return on && !Boolean.TRUE.equals(manager.contraptionOn(b)) ? "a contraption's generator is off or out of fuel" : null;
        }
        if (now == on) return null;
        if (!manager.requestExternalState(b, on) && on) return "a contraption's generator is off or out of fuel";
        return null;
    }

    /** Turns everything on a switch on (generators first, then contraptions) or off (the other way round). */
    private List<String> apply(World w, Switch sw, boolean on) {
        List<GeneratorManager.BlockPos> order = new ArrayList<>(sw.links);
        order.sort((a, b) -> {
            int ka = kind(w, a) == Kind.CONTRAPTION ? 1 : 0;
            int kb = kind(w, b) == Kind.CONTRAPTION ? 1 : 0;
            return on ? Integer.compare(ka, kb) : Integer.compare(kb, ka);
        });
        List<String> errors = new ArrayList<>();
        for (GeneratorManager.BlockPos pos : order) {
            Location l = new Location(w, pos.x(), pos.y(), pos.z());
            String err = switch (kind(w, pos)) {
                case GENERATOR -> setGenerator(l, on);
                case TRANSFORMER -> setTransformer(l, on);
                case CONTRAPTION -> setContraption(l.getBlock(), on);
                case UNLOADED -> "something isn't loaded";
                case MISSING -> "something linked isn't there anymore";
            };
            if (err != null && !errors.contains(err)) errors.add(err);
        }
        return errors;
    }

    /** What a switch's links are, for its tooltip. */
    private List<String> describe(World w, Switch sw) {
        int gens = 0, trs = 0, cons = 0, gone = 0;
        for (GeneratorManager.BlockPos pos : sw.links) {
            switch (kind(w, pos)) {
                case GENERATOR -> gens++;
                case TRANSFORMER -> trs++;
                case CONTRAPTION -> cons++;
                case MISSING -> gone++;
                default -> { }
            }
        }
        List<String> out = new ArrayList<>();
        if (sw.links.isEmpty()) {
            out.add("Nothing linked yet");
            return out;
        }
        if (gens > 0) out.add(gens + " generator" + (gens == 1 ? "" : "s"));
        if (trs > 0) out.add(trs + " transformer" + (trs == 1 ? "" : "s"));
        if (cons > 0) out.add(cons + " contraption" + (cons == 1 ? "" : "s"));
        if (gone > 0) out.add(gone + " missing (shift-click to relink)");
        int other = sw.links.size() - gens - trs - cons - gone;
        if (other > 0) out.add(other + " not loaded");
        return out;
    }

    // ---------- the menu: 3 rows of 5 switches, centred ----------
    public static final int SIZE = 27;

    /** The switch on this menu slot (0-14), or -1. */
    private static int switchAt(int slot) {
        int row = slot / 9, col = slot % 9;
        if (row > 2 || col < 2 || col > 6) return -1;
        return row * 5 + (col - 2);
    }

    private static int slotOf(int index) {
        return (index / 5) * 9 + 2 + index % 5;
    }

    public final class Gui implements InventoryHolder {
        private final Location location;
        private final Inventory inventory;

        Gui(Location location) {
            this.location = location;
            Panel panel = panels.get(location);
            this.inventory = Bukkit.createInventory(this, SIZE, windowTitle(title(panel.color) + " #" + panel.id,
                    panel.color.equals("ancient") ? NamedTextColor.DARK_AQUA : NamedTextColor.GOLD));
            refresh();
        }

        @Override
        public Inventory getInventory() { return inventory; }

        void refresh() {
            Panel panel = panels.get(location);
            World w = location.getWorld();
            if (panel == null || w == null) return;
            inventory.clear();
            if (manager.fillerEnabled()) {
                ItemStack filler = item(Material.GRAY_STAINED_GLASS_PANE, " ", NamedTextColor.GRAY);
                for (int i = 0; i < SIZE; i++) inventory.setItem(i, filler);
            }
            for (int i = 0; i < SWITCHES; i++) inventory.setItem(slotOf(i), torch(w, i, panel.switches[i]));
            inventory.setItem(SLOT_SOURCES, sourcesButton(w, panel));
        }

        private ItemStack sourcesButton(World w, Panel panel) {
            List<String> lore = new ArrayList<>();
            if (panel.sources.isEmpty()) lore.add("None linked yet");
            for (GeneratorManager.BlockPos pos : panel.sources) {
                Location l = new Location(w, pos.x(), pos.y(), pos.z());
                GeneratorManager.State st = manager.stateAt(l);
                GeneratorManager.Transformer t = st == null ? manager.transformer(l) : null;
                if (st != null) lore.add("Generator #" + st.id() + " - " + (manager.isRunning(l) ? "running" : "off"));
                else if (t != null) lore.add("Transformer #" + t.id() + " (" + t.members().size() + " generators)");
                else lore.add("Missing at " + pos.x() + " " + pos.y() + " " + pos.z() + " (click to relink)");
            }
            lore.add("");
            lore.add("Switches can link lamps, doors and other");
            lore.add("contraptions anywhere in these generators'");
            lore.add("zones. They run on the generator's energy.");
            lore.add("Click: link / unlink generators and transformers");
            ItemStack it = item(Material.TRIPWIRE_HOOK, "Power sources (" + panel.sources.size() + ")", NamedTextColor.AQUA,
                    lore.toArray(String[]::new));
            String model = manager.infoModel();
            if (manager.skinEnabled() && !model.isBlank()) { // the window art draws the link icon
                NamespacedKey key = NamespacedKey.fromString(model);
                if (key != null) {
                    ItemMeta meta = it.getItemMeta();
                    meta.setItemModel(key);
                    it.setItemMeta(meta);
                }
            }
            return it;
        }

        private ItemStack torch(World w, int index, Switch sw) {
            List<String> lore = new ArrayList<>(describe(w, sw));
            lore.add("");
            lore.add("Click: turn " + (sw.on ? "off" : "on"));
            lore.add("Right-click: rename");
            lore.add("Shift-click: link / unlink things");
            if (sw.name != null) lore.add(0, "Switch " + (index + 1));
            ItemStack it = item(Material.REDSTONE_TORCH, label(sw, index) + " - " + (sw.on ? "ON" : "OFF"),
                    sw.on ? NamedTextColor.GREEN : NamedTextColor.RED, lore.toArray(String[]::new));
            if (!sw.on) {
                // the unlit torch from the Aetherius pack; without it the torch just has no glint
                NamespacedKey off = AetheriusCore.skinModel("redstone_torch_off");
                if (off != null) {
                    ItemMeta meta = it.getItemMeta();
                    meta.setItemModel(off);
                    it.setItemMeta(meta);
                }
            }
            ItemMeta meta = it.getItemMeta();
            meta.setEnchantmentGlintOverride(sw.on && AetheriusCore.skinModel("redstone_torch_off") == null);
            it.setItemMeta(meta);
            return it;
        }
    }

    /** Like the generator window: with the skin on, the pack draws the window art as the title's glyph. */
    private Component windowTitle(String name, NamedTextColor color) {
        GeneratorManager m = manager;
        if (!m.skinEnabled()) return Component.text(name, color);
        Component skin = Component.text(m.skinShift() + m.panelGlyph(), NamedTextColor.WHITE).font(Key.key(m.skinFont()));
        if (!m.skinShowName()) return skin.decoration(TextDecoration.ITALIC, false);
        Component back = Component.text(m.shiftBack(m.skinNameShift()), NamedTextColor.WHITE).font(Key.key(m.skinFont()));
        Component text = Component.text(name, m.skinNameColor()).font(Key.key("minecraft:default"));
        return Component.empty().decoration(TextDecoration.ITALIC, false).append(skin).append(back).append(text);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder(false) instanceof Gui gui)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        int raw = e.getRawSlot();
        if (raw < 0 || raw >= SIZE) return;
        int index = raw == SLOT_SOURCES ? SOURCES : switchAt(raw);
        if (index < 0 && index != SOURCES) return;
        Panel panel = panels.get(gui.location);
        World w = gui.location.getWorld();
        if (panel == null || w == null || !isPanel(gui.location.getBlock())) { p.closeInventory(); return; }
        if (index == SOURCES) {
            p.closeInventory();
            startLinking(p, gui.location, SOURCES);
            return;
        }

        if (e.getClick().isShiftClick()) {
            p.closeInventory();
            startLinking(p, gui.location, index);
            return;
        }
        Switch sw = panel.switches[index];
        if (e.getClick() == ClickType.RIGHT) {
            p.closeInventory();
            startRenaming(p, gui.location, index, sw);
            return;
        }
        sw.on = !sw.on;
        reindex();
        save();
        List<String> errors = apply(w, sw, sw.on);
        p.playSound(p.getLocation(), Sound.BLOCK_LEVER_CLICK, 1f, sw.on ? 1.2f : 0.8f);
        if (!errors.isEmpty()) {
            p.sendActionBar(Component.text(label(sw, index) + ": " + String.join(", ", errors) + ".", NamedTextColor.RED));
        }
        gui.refresh();
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder(false) instanceof Gui) e.setCancelled(true);
    }

    // ---------- saving ----------
    public void load() {
        panels.clear();
        unloaded.clear();
        if (!file.isFile()) return;
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        nextId = Math.max(1, yaml.getInt("next-id", 1));
        ConfigurationSection all = yaml.getConfigurationSection("panels");
        if (all == null) return;
        for (String key : all.getKeys(false)) {
            ConfigurationSection sec = all.getConfigurationSection(key);
            if (sec == null) continue;
            try {
                World w = Bukkit.getWorld(sec.getString("world", ""));
                if (w == null) { unloaded.put(key, sec); continue; }
                Location l = new Location(w, sec.getInt("x"), sec.getInt("y"), sec.getInt("z"));
                String color = normalize(sec.getString("color", "ancient"));
                Panel panel = new Panel(Integer.parseInt(key), COLORS.contains(color) ? color : "ancient");
                for (String pos : sec.getStringList("sources")) panel.sources.add(manager.stationMovedFrom(w, GeneratorManager.BlockPos.parse(pos)));
                for (int i = 0; i < SWITCHES; i++) {
                    ConfigurationSection s = sec.getConfigurationSection("switches." + (i + 1));
                    if (s == null) continue;
                    panel.switches[i].on = s.getBoolean("on");
                    panel.switches[i].name = s.getString("name");
                    for (String pos : s.getStringList("links")) panel.switches[i].links.add(manager.stationMovedFrom(w, GeneratorManager.BlockPos.parse(pos)));
                    for (String pos : s.getStringList("owned")) panel.switches[i].owned.add(GeneratorManager.BlockPos.parse(pos));
                }
                panels.put(l, panel);
                nextId = Math.max(nextId, panel.id + 1);
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("Skipped a broken control panel in panels.yml: " + key);
            }
        }
        reindex();
    }

    public void save() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("next-id", nextId);
        for (Map.Entry<String, ConfigurationSection> e : unloaded.entrySet()) {
            for (Map.Entry<String, Object> v : e.getValue().getValues(true).entrySet()) {
                if (!(v.getValue() instanceof ConfigurationSection)) yaml.set("panels." + e.getKey() + "." + v.getKey(), v.getValue());
            }
        }
        for (Map.Entry<Location, Panel> e : panels.entrySet()) {
            Location l = e.getKey();
            Panel p = e.getValue();
            String path = "panels." + p.id;
            yaml.set(path + ".world", l.getWorld().getName());
            yaml.set(path + ".x", l.getBlockX());
            yaml.set(path + ".y", l.getBlockY());
            yaml.set(path + ".z", l.getBlockZ());
            yaml.set(path + ".color", p.color);
            if (!p.sources.isEmpty()) yaml.set(path + ".sources", p.sources.stream().map(Object::toString).toList());
            for (int i = 0; i < SWITCHES; i++) {
                Switch sw = p.switches[i];
                if (!sw.on && sw.links.isEmpty() && sw.name == null) continue;
                List<String> links = new ArrayList<>();
                for (GeneratorManager.BlockPos pos : sw.links) links.add(pos.x() + ":" + pos.y() + ":" + pos.z());
                yaml.set(path + ".switches." + (i + 1) + ".on", sw.on);
                yaml.set(path + ".switches." + (i + 1) + ".links", links);
                if (sw.name != null) yaml.set(path + ".switches." + (i + 1) + ".name", sw.name);
                if (!sw.owned.isEmpty()) yaml.set(path + ".switches." + (i + 1) + ".owned", sw.owned.stream().map(Object::toString).toList());
            }
        }
        try {
            yaml.save(file);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Could not save panels.yml", ex);
        }
    }

    // ---------- items for the menu ----------
    private static Component plain(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static ItemStack item(Material mat, String name, NamedTextColor color, String... lore) {
        ItemStack stack = new ItemStack(mat);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(plain(name, color));
        if (lore.length > 0) {
            List<Component> lines = new ArrayList<>();
            for (String l : lore) lines.add(plain(l, NamedTextColor.GRAY));
            meta.lore(lines);
        }
        stack.setItemMeta(meta);
        return stack;
    }
}
