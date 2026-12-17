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
    /** The 9 fuel tank slots: the whole first row. */
    public static final int TANK_FIRST = 0;
    public static final int TANK_LAST = 8;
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

    public GeneratorGui(Location location, GeneratorManager.State state, GeneratorManager manager) {
        this.location = location;
        this.inventory = Bukkit.createInventory(this, SIZE, title(state, manager));
        refresh(state, manager);
    }

    /** With the skin on, the title is just a glyph that the resource pack draws as the whole window background. */
    private static Component title(GeneratorManager.State state, GeneratorManager m) {
        if (!m.skinEnabled()) {
            return Component.text("Generator " + m.markOf(state) + " #" + state.id(), NamedTextColor.DARK_RED);
        }
        // the shift character moves the glyph to the window's left edge; white so the texture isn't tinted
        Component skin = Component.text(m.skinShift() + m.skinGlyph(), NamedTextColor.WHITE)
                .font(Key.key(m.skinFont()));
        if (!m.skinShowName()) return skin.decoration(TextDecoration.ITALIC, false);
        // after the glyph the cursor sits at the right edge of the art: step back to where a normal title starts
        Component back = Component.text(m.shiftBack(m.skinNameShift()), NamedTextColor.WHITE)
                .font(Key.key(m.skinFont()));
        Component name = Component.text("Generator " + m.markOf(state) + " #" + state.id(), m.skinNameColor())
                .font(Key.key("minecraft:default"));
        return Component.empty().decoration(TextDecoration.ITALIC, false)
                .append(skin).append(back).append(name);
    }

    @Override
    public Inventory getInventory() { return inventory; }

    public Location location() { return location; }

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
        for (int i = 0; i < GeneratorManager.TANK_SLOTS; i++) {
            ItemStack st = tank[i];
            inventory.setItem(TANK_FIRST + i, st == null ? null : st.clone());
        }

        int tankSeconds = m.tankSeconds(s.id());
        int left = m.secondsLeft(s);
        // energy info: an invisible item (blank model from the resource pack) so only its tooltip shows
        String[] energy = {
                "Generator #" + s.id(),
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
                        + m.fuelValue(new ItemStack(Material.AMETHYST_CLUSTER)) + " energy"};

        inventory.setItem(SLOT_POWER, s.active()
                ? item(Material.REDSTONE_TORCH, "Power: ON", NamedTextColor.GREEN, "Click to turn off")
                : item(Material.LEVER, "Power: OFF", NamedTextColor.RED, "Click to turn on"));

        ItemStack info = item(Material.AMETHYST_CLUSTER, "Energy", NamedTextColor.LIGHT_PURPLE, energy);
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

        inventory.setItem(SLOT_RADIUS, item(Material.COMPASS, "Zone radius: " + s.radius(), NamedTextColor.AQUA,
                "Left-click: +1", "Right-click: -1",
                "Range " + m.minRadius() + " to " + m.maxRadius()));

        inventory.setItem(SLOT_EDIT_CONT, item(Material.ENDER_EYE, "Edit continuous links", NamedTextColor.YELLOW,
                "Linked: " + s.links().size(),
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
