package me.tony.redstonegenerator;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;

public final class GeneratorGui implements InventoryHolder {

    public static final int SIZE = 27;
    /** The fuel tank: the first row - all 9 slots, or a smaller tank (the prototype's 3) centered on it. */
    public static final int TANK_FIRST = 0;
    public static final int TANK_LAST = 8;

    /** The first-row slot where a tank of this many slots starts (centered). */
    public static int tankOffset(int usable) {
        return usable >= GeneratorManager.TANK_SLOTS ? 0 : (GeneratorManager.TANK_SLOTS - usable) / 2;
    }

    /** The tank slot shown in this window slot, or -1 if it isn't one of the tank's slots. */
    public static int tankIndex(int raw, int usable) {
        int i = raw - TANK_FIRST - tankOffset(usable);
        return raw >= TANK_FIRST && raw <= TANK_LAST && i >= 0 && i < usable ? i : -1;
    }
    // all buttons on the bottom row (the middle row is left free for the skin's artwork)
    /** Energy info: first slot of the bottom row, drawn invisible with the skin (hover it for the tooltip). */
    public static final int SLOT_INFO = 18;
    public static final int SLOT_POWER = 20;
    public static final int SLOT_RADIUS = 21;
    public static final int SLOT_EDIT_CONT = 22;
    public static final int SLOT_EDIT_CONTROL = 23;
    public static final int SLOT_EDIT_PULSE = 24;

    private final Location location;
    private final Inventory inventory;
    private final boolean hosted;

    public GeneratorGui(Location location, GeneratorManager.State state, GeneratorManager manager) {
        this(location, state, manager, false);
    }

    /** hosted: a generator inside another plugin's block (The Gate's DHD) - only its tank and energy info. */
    public GeneratorGui(Location location, GeneratorManager.State state, GeneratorManager manager, boolean hosted) {
        this.location = location;
        this.hosted = hosted;
        this.inventory = Bukkit.createInventory(this, SIZE, title(state, manager));
        refresh(state, manager);
    }

    /** With the skin on, the title is just a glyph that the resource pack draws as the whole window background. */
    private static Component title(GeneratorManager.State state, GeneratorManager m) {
        if (!m.skinEnabled()) {
            return Component.text(m.titleOf(state) + " #" + state.id(), NamedTextColor.DARK_RED);
        }
        // the shift character moves the glyph to the window's left edge; white so the texture isn't tinted
        Component skin = Component.text(m.skinShift() + m.skinGlyph(state), NamedTextColor.WHITE)
                .font(Key.key(m.skinFont()));
        if (!m.skinShowName()) return skin.decoration(TextDecoration.ITALIC, false);
        // after the glyph the cursor sits at the right edge of the art: step back to where a normal title starts
        Component back = Component.text(m.shiftBack(m.skinNameShift()), NamedTextColor.WHITE)
                .font(Key.key(m.skinFont()));
        Component name = Component.text(m.titleOf(state) + " #" + state.id(), m.skinNameColor())
                .font(Key.key("minecraft:default"));
        return Component.empty().decoration(TextDecoration.ITALIC, false)
                .append(skin).append(back).append(name);
    }

    @Override
    public Inventory getInventory() { return inventory; }

    public Location location() { return location; }

    public boolean hosted() { return hosted; }

    public void refresh(GeneratorManager.State s, GeneratorManager m) {
        // unused slots: grey panes, or nothing at all when a skin draws the window background
        if (m.fillerEnabled()) {
            ItemStack filler = item(Material.GRAY_STAINED_GLASS_PANE, " ", NamedTextColor.GRAY);
            for (int i = 0; i < SIZE; i++) inventory.setItem(i, filler);
        } else {
            inventory.clear();
        }

        // the fuel tank: real items
        ItemStack[] tank = m.tank(s.id());
        int usable = m.tankSlots(s.id());
        // a smaller tank (the prototype's) sits in the middle of the first row; the slots beside it are locked -
        // shown as panes unless the prototype's own window art (which has no slots there) is drawn
        boolean ownArt = m.skinEnabled() && m.isPrototype(s) && !m.prototypeGlyph().isEmpty();
        for (int raw = TANK_FIRST; raw <= TANK_LAST; raw++) {
            int i = tankIndex(raw, usable);
            if (usable == 0) { // a ZPM (station): what powers it instead of a tank
                inventory.setItem(raw, raw == 4 ? zpmIcon(s, m) : m.fillerEnabled()
                        ? item(Material.GRAY_STAINED_GLASS_PANE, " ", NamedTextColor.GRAY) : null);
                continue;
            }
            if (i < 0) {
                if (!ownArt) inventory.setItem(raw, item(Material.GRAY_STAINED_GLASS_PANE, "Locked", NamedTextColor.DARK_GRAY,
                        "The " + m.titleOf(s) + " has " + usable + " tank slots.", "A Mk1 has " + GeneratorManager.TANK_SLOTS + "."));
                continue;
            }
            ItemStack st = tank[i];
            inventory.setItem(raw, st == null ? null : st.clone());
        }
        GeneratorManager.Limits lim = m.limits(s);

        int tankSeconds = m.tankSeconds(s.id());
        int left = m.secondsLeft(s);
        // energy info: an invisible item (blank model from the resource pack) so only its tooltip shows
        List<String> energy = new ArrayList<>(List.of(
                m.titleOf(s) + " #" + s.id(),
                "Power cap: " + (lim.powerCap() > 0 ? num(lim.powerCap()) + " energy/s" : "none")
                        + (lim.maxJump() > 0 ? ", Gate jumps up to " + lim.maxJump() + " energy" : ""),
                "Energy: " + (s.fuel() + tankSeconds) + " (" + s.fuel() + " burning + " + tankSeconds + " in tank)",
                s.active() ? String.format("Load: %.2f energy/s", m.demand(s)) : "Load: off",
                s.active() && Math.abs(m.load(s) - m.demand(s)) > 0.001
                        ? String.format("Burning: %.2f energy/s (shared on its transformer)", m.load(s))
                        : m.transformerOf(s.id()) != null ? "Linked to a transformer" : "No transformer",
                left >= 0 ? "Time left at this load: " + time(left)
                        : s.active() ? "Time left: - (its transformer carries it)" : "Time left: - (switched off)",
                "Idle " + num(m.idleLoad()) + "/s, +" + num(m.linkLoad()) + "/s per powered link",
                "Up to " + m.maxPerSlot() + " items per slot",
                "Shard " + m.fuelValue(new ItemStack(Material.AMETHYST_SHARD)) + ", small bud "
                        + m.fuelValue(new ItemStack(Material.SMALL_AMETHYST_BUD)) + ", medium "
                        + m.fuelValue(new ItemStack(Material.MEDIUM_AMETHYST_BUD)),
                "Large bud " + m.fuelValue(new ItemStack(Material.LARGE_AMETHYST_BUD)) + ", cluster "
                        + m.fuelValue(new ItemStack(Material.AMETHYST_CLUSTER)) + " energy"));
        boolean zpm = m.isZpm(s) || m.isCore(s);
        if (zpm) { // no crystals
            energy.set(1, "Power cap: " + (lim.powerCap() > 0 ? num(lim.powerCap()) + " energy/s" : "none")
                    + ", dials any gate however far");
            energy.set(2, m.isZpm(s) && !m.hasZpm(s) ? "No ZPM" : m.chargeText(s.fuel()));
            energy.subList(7, energy.size()).clear();
            energy.set(6, m.isZpm(s) ? "Each unit of energy takes " + num(m.stationDrain()) + " charge, +" + num(m.linkLoad())
                    + "/s per powered link" : "");
            if (left < 0 && s.active()) energy.set(5, "Uses nothing right now");
        }
        if (hosted) { // no switch, idle load or transformer in here
            double load = m.load(s);
            energy.set(3, String.format("Load: %.2f energy/s", load));
            energy.set(4, "Powers only the gate it's in");
            energy.set(5, load > 0 ? "Time left at this load: " + time((int) ((s.fuel() + tankSeconds) / load))
                    : "Burns nothing while the gate is idle");
            energy.remove(6);
        }
        if (m.isPrototype(s)) {
            double w = m.wearOf(s.id());
            energy.add(1, "Wear: " + Math.round(Math.min(1.0, w) * 100) + "% (" + GeneratorManager.stageName(w)
                    + ") - repairs: " + m.repairsOf(s.id()) + ", life " + m.maxLifeOf(s.id()) + " energy");
        }
        if (m.isOverloaded(s)) energy.add(1, "OVERLOADED - it switched off: its devices need more than its power cap");

        if (!hosted) inventory.setItem(SLOT_POWER, s.active()
                ? item(Material.REDSTONE_TORCH, "Power: ON", NamedTextColor.GREEN, "Click to turn off")
                : item(Material.LEVER, "Power: OFF", NamedTextColor.RED, "Click to turn on"));

        ItemStack info = item(Material.AMETHYST_CLUSTER, zpm ? "ZPM" : "Energy", NamedTextColor.LIGHT_PURPLE, energy.toArray(String[]::new));
        String model = m.infoModel();
        if (m.skinEnabled() && !model.isBlank()) {
            NamespacedKey key = NamespacedKey.fromString(model);
            if (key != null) {
                ItemMeta meta = info.getItemMeta();
                meta.setItemModel(key);
                info.setItemMeta(meta);
            }
        }
        inventory.setItem(SLOT_INFO, info);
        if (hosted) return;

        inventory.setItem(SLOT_RADIUS, item(Material.COMPASS, "Zone radius: " + s.radius(), NamedTextColor.AQUA,
                "Left-click: +1", "Right-click: -1", "Shift-click: +10 / -10",
                "Range " + m.minRadius() + " to " + m.maxRadius(s)));

        inventory.setItem(SLOT_EDIT_CONT, item(Material.ENDER_EYE, "Edit continuous links", NamedTextColor.YELLOW,
                "Linked: " + s.links().size() + (lim.maxLinks() > 0 ? " (max " + lim.maxLinks() + " links in all)" : ""),
                "Doors, trapdoors, lamps, copper bulbs, rails,",
                "pistons, and levers (levers switch the generator).",
                "Kept powered while the generator runs.",
                "Click, then left-click blocks in the zone to link",
                "them. Left-click again to unlink. Left-click the",
                "generator to finish."));

        inventory.setItem(SLOT_EDIT_CONTROL, item(Material.STONE_PRESSURE_PLATE, "Edit control links", NamedTextColor.LIGHT_PURPLE,
                "Controls linked: " + m.controlCount(s),
                "Pressure plate, button, lever or observer that",
                "switches just one contraption on and off.",
                "Plate: on while pressed. Lever: on while up.",
                "Button or observer: any press flips it on/off.",
                "Click, then left-click a control and then the",
                "contraptions it should switch.",
                "Chain: select a linked control, then click a new",
                "one - it switches the same contraptions (sneak to",
                "chain onto a control that's already in use)."));

        if (!lim.pulseLinks()) {
            inventory.setItem(SLOT_EDIT_PULSE, item(Material.CRAFTER, "Pulse links", NamedTextColor.DARK_GRAY,
                    "Not available on the " + m.titleOf(s) + ".", "Upgrade it to a Mk1."));
            return;
        }
        inventory.setItem(SLOT_EDIT_PULSE, item(Material.CRAFTER, "Edit pulse links", NamedTextColor.AQUA,
                "Linked: " + s.pulseLinks().size(),
                "Crafters, dispensers, droppers, pistons, or",
                "any block from continuous mode.",
                "Pulsed every " + m.pulseInterval() + "s while the generator runs.",
                "These need one free air block next to them.",
                "Click, then left-click blocks in the zone to link",
                "them. Left-click again to unlink. Left-click the",
                "generator to finish."));
    }

    /** The ZPM that powers this, or how to add one. */
    private static ItemStack zpmIcon(GeneratorManager.State s, GeneratorManager m) {
        if (m.isZpm(s) && !m.hasZpm(s)) {
            return item(Material.BARRIER, "No ZPM", NamedTextColor.RED, "Place a ZPM on top of the station's piston.",
                    "It connects by itself.");
        }
        ItemStack it = item(Material.NETHERITE_BLOCK, s.fuel() > 0 ? "ZPM" : "Depleted ZPM",
                s.fuel() > 0 ? NamedTextColor.GOLD : NamedTextColor.DARK_GRAY, m.chargeText(s.fuel()),
                m.isZpm(s) ? "Break the ZPM block to take it out." : "Take it out in the dial menu.",
                "It keeps its charge, but can't be recharged.");
        NamespacedKey model = AetheriusCore.skinModel(s.fuel() <= 0 ? "zpm_depleted" : s.active() ? "zpm_station_on" : "zpm_station");
        if (model != null) {
            ItemMeta meta = it.getItemMeta();
            meta.setItemModel(model);
            it.setItemMeta(meta);
        }
        return it;
    }

    private static String num(double v) {
        return v == Math.floor(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    private static String time(int seconds) {
        if (seconds >= 3600) return String.format("%d:%02d:%02d", seconds / 3600, (seconds % 3600) / 60, seconds % 60);
        return String.format("%d:%02d", seconds / 60, seconds % 60);
    }

    private static ItemStack item(Material mat, String name, NamedTextColor color, String... lore) {
        ItemStack stack = new ItemStack(mat);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(name, color).decoration(TextDecoration.ITALIC, false));
        if (lore.length > 0) {
            List<Component> lines = new ArrayList<>();
            for (String l : lore) {
                lines.add(Component.text(l, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lines);
        }
        stack.setItemMeta(meta);
        return stack;
    }
}
