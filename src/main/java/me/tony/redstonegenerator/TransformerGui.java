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

/**
 * The transformer's panel: one button per linked generator (top row, centred), the network summary
 * (bottom-left, invisible with the skin - hover it), the "Link generators" button and the
 * Balanced / One at a time switch.
 */
public final class TransformerGui implements InventoryHolder {

    public static final int SIZE = 27;
    /** Network summary: first slot of the bottom row. */
    public static final int SLOT_INFO = 18;
    /** The 5 generator buttons: top row, centred (slots 2-6). */
    public static final int MEMBER_FIRST = 2;
    public static final int SLOT_LINK = 21;
    public static final int SLOT_MODE = 23;

    private final Location location;
    private final Inventory inventory;

    public TransformerGui(Location location, GeneratorManager manager) {
        this.location = location;
        GeneratorManager.Transformer t = manager.transformer(location);
        this.inventory = Bukkit.createInventory(this, SIZE, title("Generator Transformer #" + (t == null ? 0 : t.id()), manager));
        refresh(manager);
    }

    /** Same as the generator window: with the skin on, a glyph the resource pack draws as the background. */
    private static Component title(String name, GeneratorManager m) {
        if (!m.skinEnabled()) return Component.text(name, NamedTextColor.GOLD);
        Component skin = Component.text(m.skinShift() + m.transformerGlyph(), NamedTextColor.WHITE)
                .font(Key.key(m.skinFont()));
        if (!m.skinShowName()) return skin.decoration(TextDecoration.ITALIC, false);
        Component back = Component.text(m.shiftBack(m.skinNameShift()), NamedTextColor.WHITE)
                .font(Key.key(m.skinFont()));
        Component text = Component.text(name, m.skinNameColor()).font(Key.key("minecraft:default"));
        return Component.empty().decoration(TextDecoration.ITALIC, false).append(skin).append(back).append(text);
    }

    @Override
    public Inventory getInventory() { return inventory; }

    public Location location() { return location; }

    /** The generator id shown on this slot, or -1 if the slot is empty / not a generator button. */
    public int memberAt(GeneratorManager m, int slot) {
        GeneratorManager.Transformer t = m.transformer(location);
        int i = slot - MEMBER_FIRST;
        if (t == null || i < 0 || i >= GeneratorManager.TRANSFORMER_SLOTS || i >= t.members().size()) return -1;
        return t.members().get(i);
    }

    public void refresh(GeneratorManager m) {
        GeneratorManager.Transformer t = m.transformer(location);
        if (t == null) return;
        if (m.fillerEnabled()) {
            ItemStack filler = item(Material.GRAY_STAINED_GLASS_PANE, " ", NamedTextColor.GRAY);
            for (int i = 0; i < SIZE; i++) inventory.setItem(i, filler);
        } else {
            inventory.clear();
        }

        Location current = t.sequential() ? m.currentSupplier(location) : null;
        int totalEnergy = 0;
        double totalLoad = 0;
        int running = 0;
        for (int i = 0; i < GeneratorManager.TRANSFORMER_SLOTS; i++) {
            int slot = MEMBER_FIRST + i;
            if (i >= t.members().size()) {
                inventory.setItem(slot, item(Material.LIGHT_GRAY_STAINED_GLASS_PANE, "Empty slot", NamedTextColor.GRAY,
                        "Use \"Link generators\" below to add one."));
                continue;
            }
            int id = t.members().get(i);
            Location gl = m.locationOf(id);
            GeneratorManager.State s = gl == null ? null : m.stateAt(gl);
            if (s == null) {
                inventory.setItem(slot, item(Material.BARRIER, "Generator #" + id + " - missing", NamedTextColor.RED,
                        "Shift-click: unlink"));
                continue;
            }
            boolean connected = m.isConnected(location, gl);
            int energy = s.fuel() + m.tankSeconds(s.id());
            if (connected) {
                totalEnergy += energy;
                if (s.active()) {
                    totalLoad += m.demand(s);
                    running++;
                }
            }
            List<String> lore = new ArrayList<>();
            if (m.isZpm(s)) {
                lore.add("ZPM station - " + (m.hasZpm(s) ? m.chargeText(s.fuel()) : "no ZPM"));
            } else {
                lore.add("Amethyst in tank: " + m.tankItems(s.id()) + " items");
                lore.add("Energy: " + energy);
            }
            if (s.active()) {
                lore.add(String.format("Load of its devices: %.2f/s", m.demand(s)));
                lore.add(String.format("Burning: %.2f energy/s", m.load(s)));
            } else {
                lore.add("Switched off - not sharing");
            }
            if (!connected) {
                lore.add(gl.getWorld() != null && gl.getWorld().isChunkLoaded(gl.getBlockX() >> 4, gl.getBlockZ() >> 4)
                        ? "Out of range (" + m.transformerRange() + " blocks) - not sharing"
                        : "Not loaded - not sharing");
            } else if (t.sequential() && s.active()) {
                lore.add(gl.equals(current) ? "Supplying the network now" : "Waiting its turn");
            }
            lore.add("At " + gl.getBlockX() + ", " + gl.getBlockY() + ", " + gl.getBlockZ());
            lore.add("");
            lore.add("Click: turn " + (s.active() ? "off" : "on"));
            lore.add("Shift-click: unlink");
            inventory.setItem(slot, item(s.active() ? Material.REDSTONE_BLOCK : Material.NETHERITE_BLOCK,
                    "Generator #" + id + " - " + (s.active() ? "ON" : "OFF"),
                    s.active() ? NamedTextColor.GREEN : NamedTextColor.RED, lore.toArray(String[]::new)));
        }

        ItemStack info = item(Material.AMETHYST_CLUSTER, "Network", NamedTextColor.LIGHT_PURPLE,
                "Generators: " + t.members().size() + "/" + GeneratorManager.TRANSFORMER_SLOTS + " (" + running + " on)",
                "Energy: " + totalEnergy,
                String.format("Load: %.2f energy/s", totalLoad),
                totalLoad > 0 ? "Time left at this load: " + time((int) Math.floor(totalEnergy / totalLoad)) : "Time left: -",
                "Generators share the load of everything",
                "their devices need. A generator that runs",
                "dry stays on while the others carry it.");
        // invisible (blank item model from the pack) with the skin, so only its tooltip shows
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

        inventory.setItem(SLOT_LINK, item(Material.ENDER_EYE, "Link generators", NamedTextColor.YELLOW,
                "Click, then left-click Redstone Generators",
                "within " + m.transformerRange() + " blocks to link them (up to "
                        + GeneratorManager.TRANSFORMER_SLOTS + ").",
                "Left-click a linked one again to unlink it.",
                "Left-click the transformer to finish."));

        inventory.setItem(SLOT_MODE, t.sequential()
                ? item(Material.COMPARATOR, "Mode: One at a time", NamedTextColor.AQUA,
                        "The first generator (left) that's on and has",
                        "fuel pays for the whole network. When it runs",
                        "dry, the next one takes over.",
                        "Click: switch to Balanced")
                : item(Material.REPEATER, "Mode: Balanced", NamedTextColor.AQUA,
                        "Every generator that's on pays a share of the",
                        "load, by how much energy it has left, so they",
                        "run dry together.",
                        "Click: switch to One at a time"));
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
