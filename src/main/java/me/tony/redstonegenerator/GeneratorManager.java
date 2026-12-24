package me.tony.redstonegenerator;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.AnaloguePowerable;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.FaceAttachable;
import org.bukkit.block.data.Lightable;
import org.bukkit.block.data.Powerable;
import org.bukkit.block.data.type.Door;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;

public final class GeneratorManager {

    /** Number of fuel slots in the tank (the whole first row of the GUI). */
    public static final int TANK_SLOTS = 9;

    /** A linked block's position (same world as its generator). */
    public record BlockPos(int x, int y, int z) {
        static BlockPos of(Block b) { return new BlockPos(b.getX(), b.getY(), b.getZ()); }

        static BlockPos parse(String s) {
            String[] p = s.split(":");
            return new BlockPos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
        }

        @Override
        public String toString() { return x + ":" + y + ":" + z; }
    }

    /**
     * fuel  = seconds left on the item that is currently burning (the items themselves are in the tank).
     * links = continuous links (kept powered while running), pulseLinks = pulse links.
     * gates = contraption -> controls (plates, buttons, levers). A contraption that has controls only runs
     *         while one of its controls is on; one without controls runs whenever the generator runs.
     */
    public record State(int id, int fuel, boolean active, int radius, Set<BlockPos> links,
                        Set<BlockPos> pulseLinks, Map<BlockPos, Set<BlockPos>> gates) {
        public State {
            links = Set.copyOf(links);
            pulseLinks = Set.copyOf(pulseLinks);
            Map<BlockPos, Set<BlockPos>> copy = new HashMap<>();
            for (Map.Entry<BlockPos, Set<BlockPos>> e : gates.entrySet()) {
                copy.put(e.getKey(), Set.copyOf(e.getValue()));
            }
            gates = Map.copyOf(copy);
        }
        public State withFuel(int v) { return new State(id, v, active, radius, links, pulseLinks, gates); }
        public State withActive(boolean v) { return new State(id, fuel, v, radius, links, pulseLinks, gates); }
        public State withRadius(int v) { return new State(id, fuel, active, v, links, pulseLinks, gates); }
        public State withLinks(Set<BlockPos> v) { return new State(id, fuel, active, radius, v, pulseLinks, gates); }
        public State withPulseLinks(Set<BlockPos> v) { return new State(id, fuel, active, radius, links, v, gates); }
        public State withGates(Map<BlockPos, Set<BlockPos>> v) { return new State(id, fuel, active, radius, links, pulseLinks, v); }
    }

    public enum Mode { CONTINUOUS, PULSE, CONTROL }

    /** A player in edit mode: which generator, which kind of links, and (control mode) what is selected. */
    public static final class Edit {
        private final Location gen;
        private final Mode mode;
        private BlockPos selected;

        Edit(Location gen, Mode mode) {
            this.gen = gen;
            this.mode = mode;
        }

        public Location gen() { return gen; }
        public Mode mode() { return mode; }
        public BlockPos selected() { return selected; }
        public void select(BlockPos pos) { this.selected = pos; }
    }

    /**
     * A kind of block from another plugin (e.g. Energy Force Field lecterns and beacons) that can be
     * continuous-linked and switched by controls like any contraption.
     * isTarget: is this block one of theirs. mayLink: may this player link it. apply: switch it on/off
     * (called every second while the generator runs, so it must be cheap when nothing changes).
     * startsOff: without controls it stays off until switched on by hand (requestExternalState), instead
     * of running with the generator - e.g. The Gate's iris, which must not close on its own.
     */
    private record External(String name, Predicate<Block> isTarget, BiPredicate<Player, Block> mayLink,
                            BiConsumer<Block, Boolean> apply, boolean startsOff) { }

    static final Material BLOCK = Material.NETHERITE_BLOCK;
    /** The Mk2 generator block. */
    static final Material MK2_BLOCK = Material.CRYING_OBSIDIAN;
    /** The prototype's item; placed, it shows its wear as the 4 (waxed) copper stages. */
    static final Material PROTOTYPE_ITEM = Material.WAXED_COPPER_BLOCK;
    private static final Material[] PROTOTYPE_STAGES = {Material.WAXED_COPPER_BLOCK, Material.WAXED_EXPOSED_COPPER,
            Material.WAXED_WEATHERED_COPPER, Material.WAXED_OXIDIZED_COPPER};
    private static final String[] STAGE_NAMES = {"Fresh", "Exposed", "Weathered", "Oxidized"};

    /** Generator tiers. The Ancient ZPM Power Station is tracked apart (zpm); its limits are tiers.zpm. */
    public enum Tier { PROTOTYPE, MK1, MK2 }

    /**
     * What a generator may do (config.yml tiers.&lt;name&gt;). maxLinks, powerCap and maxJump: 0 = no limit.
     * powerCap: the most energy per second it can deliver. maxJump: the most energy for one draw (a Gate dial).
     */
    public record Limits(int maxRadius, int maxLinks, boolean pulseLinks, double powerCap, int maxJump,
                         boolean transformer, int tankSlots) { }

    static boolean isPrototypeMaterial(Material m) {
        for (Material st : PROTOTYPE_STAGES) if (st == m) return true;
        return false;
    }

    /** Any block a generator can be (but a ZPM station, which is a sticky piston): Mk1 (netherite), Mk2 (crying obsidian), prototype (copper stages). */
    static boolean isGenMaterial(Material m) {
        return m == BLOCK || m == MK2_BLOCK || isPrototypeMaterial(m);
    }

    /** A ZPM station's block (a piston that is just retracting is a "moving piston" for a moment). */
    private static boolean isStationMaterial(Material m) {
        return m == Material.STICKY_PISTON || m == Material.MOVING_PISTON;
    }

    /**
     * A transformer (gilded blackstone): up to 5 generators, by id in link order, that share their load.
     * sequential = false: everyone pays a share by how much energy they have left (balanced).
     * sequential = true: the first one with fuel pays for all, the next takes over when it runs dry.
     */
    public record Transformer(int id, boolean sequential, List<Integer> members) {
        public Transformer {
            members = List.copyOf(members);
        }
        public Transformer withSequential(boolean v) { return new Transformer(id, v, members); }
        public Transformer withMembers(List<Integer> v) { return new Transformer(id, sequential, v); }
    }

    /** What happened when a generator was clicked while linking a transformer. */
    public enum TransformerLink { LINKED, UNLINKED, FULL, OTHER_TRANSFORMER, OUT_OF_RANGE, NOT_ALLOWED }

    public static final int TRANSFORMER_SLOTS = 5;
    private static final Material TRANSFORMER_BLOCK = Material.GILDED_BLACKSTONE;

    private final RedstoneGeneratorPlugin plugin;
    private final NamespacedKey keyGen;
    private final NamespacedKey keyFuel;
    private final NamespacedKey keyRadius;
    private final NamespacedKey keyTransformer;
    private final NamespacedKey keyZpm;
    private final NamespacedKey keySocket;
    private final NamespacedKey keyCore;
    private final NamespacedKey keyCharge;
    // generator ids that are an Ancient ZPM Power Station: a sticky piston that runs on the ZPM on top of it.
    // While a ZPM is plugged in, its charge is the station's fuel(). Saved as "mk2" in generators.yml
    private final Set<Integer> zpm = new HashSet<>();
    // generator ids that aren't a Mk1: prototypes and Mk2s (saved to generators.yml)
    private final Map<Integer, Tier> tiers = new HashMap<>();
    // prototypes: wear (0 = new, 1 = burnt out) and how often they were repaired (saved to generators.yml)
    private final Map<Integer, Double> wear = new HashMap<>();
    private final Map<Integer, Integer> repairs = new HashMap<>();
    // generators that switched off because they were asked for more than their power cap (shown in the menu)
    private final Set<Integer> overloaded = new HashSet<>();
    // generators the current tick switches off for overload
    private final Set<Location> overloadNow = new HashSet<>();
    private final NamespacedKey keyTier;
    private final NamespacedKey keyWear;
    private final NamespacedKey keyRepairs;
    // transformers by block (saved to generators.yml)
    private final Map<Location, Transformer> transformers = new HashMap<>();
    // players linking generators to a transformer: player -> transformer
    private final Map<UUID, Location> transformerLinking = new HashMap<>();
    // generators / transformers a piston is moving right now -> until when (ms): not "vanished" while in motion
    private final Map<Location, Long> moving = new HashMap<>();
    private int nextTransformerId = 1;
    // A netherite block has no tile entity, so all generator data lives here (saved to generators.yml)
    private final Map<Location, State> generators = new HashMap<>();
    // generators inside another plugin's block (The Gate's DHD), apart from the placed ones (saved to generators.yml)
    private final Map<Location, State> hosted = new HashMap<>();
    // saved hosted generators whose world isn't loaded: kept as they are
    private final List<String> hostedElsewhere = new ArrayList<>();
    // host blocks that are gone -> for how many seconds
    private final Map<Location, Integer> hostMissing = new HashMap<>();
    private Predicate<Block> hostCheck;
    // hosted ids that are a bare ZPM (its charge is the fuel())
    private final Set<Integer> cores = new HashSet<>();
    // placed ZPM blocks -> charge (for a plugged one the station's fuel() is what counts, copied here on save)
    private final Map<Location, Integer> zpms = new HashMap<>();
    // station -> the ZPM block plugged into it
    private final Map<Location, Location> plugged = new HashMap<>();
    // saved ZPMs whose world isn't loaded: kept as they are
    private final List<String> zpmsElsewhere = new ArrayList<>();
    // what players get back from stations that ran on amethyst (before the ZPM block), by generator id
    private final Map<Integer, List<ItemStack>> refunds = new HashMap<>();
    // where stations from before the ZPM block were saved (their generator block) -> their piston
    private final Map<Location, Location> movedStations = new HashMap<>();
    // block kinds other plugins registered as linkable contraptions
    private final List<External> externals = new ArrayList<>();
    // fuel tanks by generator id (saved to tanks.yml)
    private final Map<Integer, ItemStack[]> tanks = new HashMap<>();
    // players currently in edit mode
    private final Map<UUID, Edit> editing = new HashMap<>();
    // floating text labels shown only to the player in edit mode
    private final Map<UUID, List<TextDisplay>> labels = new HashMap<>();
    // redstone blocks that keep a continuous contraption (piston...) powered: contraption -> redstone block
    private final Map<Location, Location> contSpots = new HashMap<>();
    private final Set<Location> spots = new HashSet<>();
    // temporary redstone blocks used for pulses
    private final Set<Location> pulseBlocks = new HashSet<>();
    // linked blocks (doors, lamps...) that are switched on by a pulse right now
    private final Set<Location> activePulses = new HashSet<>();
    // contraptions that a button/observer has toggled on (the state belongs to the contraption, not to one button)
    private final Set<Location> toggled = new HashSet<>();
    // contraptions without controls that another plugin switched off by hand (e.g. a force field's own lectern)
    private final Set<Location> manualOff = new HashSet<>();
    // "starts off" contraptions without controls that were switched on by hand (saved to generators.yml)
    private final Set<Location> manualOn = new HashSet<>();
    // linked blocks already put into the right state since the server started
    private final Set<Location> synced = new HashSet<>();
    // blocks this plugin changed recently (observers must not react to our own changes): location -> time in ms
    private final Map<Location, Long> ownChanges = new HashMap<>();
    // temporary pulse redstone block -> the contraption it pulses
    private final Map<Location, Location> pulseTarget = new HashMap<>();
    private final File file;
    private final File tanksFile;
    private boolean dirty;

    // ---------- energy / load ----------
    /** Another plugin's power draw: called once a second, returns its consumers (see registerLoadSource). */
    private record LoadSource(String name, Supplier<List<Map<String, Object>>> consumers) { }
    private final List<LoadSource> loadSources = new ArrayList<>();
    /** Energy per second each generator drew on the last tick (by id) - for the menu and other plugins. */
    private final Map<Integer, Double> lastLoad = new HashMap<>();
    /** Energy per second each generator's own devices needed on the last tick (by id) - may be paid by others. */
    private final Map<Integer, Double> lastDemand = new HashMap<>();
    /** Fractions of an energy unit not burnt yet (a 0.1/s load burns 1 unit every 10 seconds). */
    private final Map<Integer, Double> drainCarry = new HashMap<>();
    private int saveCounter;
    private int pulseCounter;
    // generators are named automatically: Generator #1, #2, ...
    private int nextId = 1;

    public GeneratorManager(RedstoneGeneratorPlugin plugin) {
        this.plugin = plugin;
        this.keyGen = new NamespacedKey(plugin, "generator");
        this.keyFuel = new NamespacedKey(plugin, "fuel");
        this.keyRadius = new NamespacedKey(plugin, "radius");
        this.keyTransformer = new NamespacedKey(plugin, "transformer");
        this.keyZpm = new NamespacedKey(plugin, "mk2"); // the ZPM was the first "Mk2": same tag, so old items stay ZPMs
        this.keySocket = new NamespacedKey(plugin, "socket"); // a station item without it is from before the ZPM block
        this.keyCore = new NamespacedKey(plugin, "zpm");
        this.keyCharge = new NamespacedKey(plugin, "charge");
        this.keyTier = new NamespacedKey(plugin, "tier");
        this.keyWear = new NamespacedKey(plugin, "wear");
        this.keyRepairs = new NamespacedKey(plugin, "repairs");
        this.file = new File(plugin.getDataFolder(), "generators.yml");
        this.tanksFile = new File(plugin.getDataFolder(), "tanks.yml");
    }

    // ---------- config ----------
    public int defaultRadius() { return plugin.getConfig().getInt("zone.default-radius", 8); }
    public int minRadius() { return plugin.getConfig().getInt("zone.min-radius", 2); }
    public int maxRadius() { return plugin.getConfig().getInt("zone.max-radius", 16); }
    /** Energy per second a running generator uses with nothing connected. */
    public double idleLoad() { return Math.max(0.0, plugin.getConfig().getDouble("energy.idle", 0.5)); }
    /** Energy per second for each linked block that is powered (continuous or pulse link). */
    public double linkLoad() { return Math.max(0.0, plugin.getConfig().getDouble("energy.per-link", 0.1)); }
    public int maxPerSlot() { return Math.max(1, Math.min(64, plugin.getConfig().getInt("tank.max-per-slot", 64))); }
    // resource pack skin for the generator window (a glyph in a custom font, shown as the window title)
    /** On when gui.skin.enabled is true and Aetherius Core sends players the resource pack. */
    public boolean skinEnabled() { return plugin.getConfig().getBoolean("gui.skin.enabled", true) && AetheriusCore.packActive(); }
    public String skinFont() { return plugin.getConfig().getString("gui.skin.font", "redstonegenerator:gui"); }
    public String skinGlyph() { return plugin.getConfig().getString("gui.skin.glyph", "\uE000"); }
    /** The prototype window's background glyph ("" = the normal generator window). */
    public String prototypeGlyph() { return plugin.getConfig().getString("gui.skin.prototype-glyph", "\uE003"); }
    /** The window background for this generator: the prototype has its own (3 tank slots). */
    public String skinGlyph(State s) {
        String proto = prototypeGlyph();
        return isPrototype(s) && !proto.isEmpty() ? proto : skinGlyph();
    }
    /** The transformer window's background glyph (same font as the generator's). */
    public String transformerGlyph() { return plugin.getConfig().getString("gui.skin.transformer-glyph", "\uE001"); }
    /** Item model for the energy info slot - a blank model from the pack so only the tooltip shows ("" = amethyst icon). */
    /** Glyph of the control panel's window art (redstonegenerator:gui font). */
    public String panelGlyph() { return plugin.getConfig().getString("gui.skin.panel-glyph", "\uE002"); }
    public String infoModel() { return plugin.getConfig().getString("gui.skin.info-model", "redstonegenerator:blank"); }
    public boolean skinShowName() { return plugin.getConfig().getBoolean("gui.skin.show-name", true); }
    /** How many pixels to step back after the skin glyph so the name starts where a normal title would. */
    public int skinNameShift() { return Math.max(0, plugin.getConfig().getInt("gui.skin.name-shift", 169)); }
    public TextColor skinNameColor() {
        TextColor c = TextColor.fromHexString(plugin.getConfig().getString("gui.skin.name-color", "#ffffff"));
        return c != null ? c : NamedTextColor.WHITE;
    }

    /** Characters from the pack's space font that move the cursor back by this many pixels (\uF801 = -1 ... \uF880 = -128). */
    public String shiftBack(int pixels) {
        StringBuilder sb = new StringBuilder();
        int[] steps = {128, 64, 32, 16, 8, 4, 2, 1};
        int left = Math.max(0, pixels);
        for (int step : steps) {
            while (left >= step) {
                sb.append((char) ('\uF800' + step));
                left -= step;
            }
        }
        return sb.toString();
    }

    /** Grey panes in the unused slots. Off by default when a skin draws the window background. */
    public boolean fillerEnabled() { return !skinEnabled() || plugin.getConfig().getBoolean("gui.filler", false); }
    public String skinShift() { return plugin.getConfig().getString("gui.skin.shift", "\uF808"); }
    /** How far (cube, like a zone) a generator may be from its transformer. */
    public int transformerRange() { return Math.max(1, plugin.getConfig().getInt("transformer.range", 16)); }
    public int pulseInterval() { return Math.max(1, plugin.getConfig().getInt("pulse.interval-seconds", 1)); }
    /** How long a pulse lasts, in ticks (crafters need at least 6). */
    public int pulseDuration() { return Math.max(6, plugin.getConfig().getInt("pulse.duration-ticks", 10)); }

    /** Seconds of fuel this item is worth (0 = not a fuel). */
    public int fuelValue(ItemStack stack) {
        if (stack == null) return 0;
        return switch (stack.getType()) {
            case AMETHYST_SHARD -> plugin.getConfig().getInt("fuel.shard-seconds", 30);
            case SMALL_AMETHYST_BUD -> plugin.getConfig().getInt("fuel.small-bud-seconds", 60);
            case MEDIUM_AMETHYST_BUD -> plugin.getConfig().getInt("fuel.medium-bud-seconds", 120);
            case LARGE_AMETHYST_BUD -> plugin.getConfig().getInt("fuel.large-bud-seconds", 240);
            case AMETHYST_CLUSTER -> plugin.getConfig().getInt("fuel.cluster-seconds", 480);
            default -> 0;
        };
    }

    // ---------- item ----------
    /** A Redstone Generator Mk1. */
    public ItemStack createItem(int fuel, int radius) {
        return buildItem(Tier.MK1, false, fuel, radius, 0, 0);
    }

    /** The Ancient ZPM Power Station: a piston that powers its zone once a ZPM is placed on it. */
    public ItemStack createZpmItem(int radius) {
        return buildItem(Tier.MK1, true, 0, radius, 0, 0);
    }

    /** A ZPM with this much charge left. */
    public ItemStack createCore(int charge) {
        ItemStack item = new ItemStack(BLOCK);
        ItemMeta meta = item.getItemMeta();
        int c = Math.max(0, Math.min(maxCharge(), charge));
        meta.displayName(c > 0 ? text("ZPM", NamedTextColor.GOLD) : text("Depleted ZPM", NamedTextColor.DARK_GRAY));
        List<Component> lore = new ArrayList<>();
        lore.add(text(chargeText(c), c > 0 ? NamedTextColor.GREEN : NamedTextColor.RED));
        if (c > 0) {
            lore.add(text("Place it on an Ancient ZPM Power Station,", NamedTextColor.GRAY));
            lore.add(text("or put it in a Gate's DHD", NamedTextColor.GRAY));
        }
        lore.add(text("Can't be recharged", NamedTextColor.DARK_GRAY));
        meta.lore(lore);
        meta.setMaxStackSize(1);
        meta.getPersistentDataContainer().set(keyCore, PersistentDataType.BYTE, (byte) 1);
        meta.getPersistentDataContainer().set(keyCharge, PersistentDataType.INTEGER, c);
        skin(meta, c > 0 ? "zpm_station" : "zpm_depleted");
        item.setItemMeta(meta);
        return item;
    }

    public boolean isCoreItem(ItemStack item) {
        return item != null && item.getType() == BLOCK && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(keyCore, PersistentDataType.BYTE);
    }

    private int itemCharge(ItemStack core) {
        return core.getItemMeta().getPersistentDataContainer().getOrDefault(keyCharge, PersistentDataType.INTEGER, 0);
    }

    /** The charge of a new ZPM, in energy. */
    public int maxCharge() {
        return Math.max(1, plugin.getConfig().getInt("zpm.charge", 500000));
    }

    /** "Charge: 73% (365,000 of 500,000)" */
    public String chargeText(int charge) {
        if (charge <= 0) return "Depleted";
        long pct = Math.max(1, Math.round(100.0 * charge / maxCharge()));
        return String.format(java.util.Locale.ROOT, "Charge: %d%% (%,d of %,d)", pct, charge, maxCharge());
    }

    /** What can go inside another plugin's block: every generator but a station (it's just a socket), and a ZPM. */
    public boolean isHostable(ItemStack item) {
        return isCoreItem(item) || (isGeneratorItem(item) && !isZpmItem(item));
    }

    /** A Mk1, Mk2 or prototype generator item (a prototype carries its wear and repair count). */
    public ItemStack createTierItem(Tier tier, int fuel, int radius, double wearValue, int repairCount) {
        return buildItem(tier, false, fuel, radius, wearValue, repairCount);
    }

    private ItemStack buildItem(Tier tier, boolean isZpm, int fuel, int radius, double wearValue, int repairCount) {
        Material mat = isZpm ? BLOCK : tier == Tier.MK2 ? MK2_BLOCK : tier == Tier.PROTOTYPE ? PROTOTYPE_ITEM : BLOCK;
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        Limits lim = limits(isZpm ? "zpm" : tierKey(tier));
        List<Component> lore = new ArrayList<>();
        lore.add(text("Right-click to open the control panel", NamedTextColor.GRAY));
        if (!isZpm) lore.add(text("Fuel: amethyst shards, buds and clusters", NamedTextColor.LIGHT_PURPLE));
        String skinId;
        if (isZpm) {
            meta.displayName(text("Ancient ZPM Power Station", NamedTextColor.GOLD));
            lore.add(text("Runs on a ZPM: place one on its piston", NamedTextColor.LIGHT_PURPLE));
            lore.add(text("Up while off, down while running", NamedTextColor.GRAY));
            lore.add(text("Needs 2 free blocks above it", NamedTextColor.DARK_GRAY));
            meta.setItemModel(Material.STICKY_PISTON.getKey()); // without the pack's skin
            skinId = "zpm_piston";
        } else if (tier == Tier.PROTOTYPE) {
            boolean burnt = wearValue >= 1.0;
            meta.displayName(text(burnt ? "Burnt-out Prototype Generator" : "Prototype Generator",
                    burnt ? NamedTextColor.DARK_GRAY : NamedTextColor.GOLD));
            lore.add(text("Wear: " + Math.round(Math.min(1.0, wearValue) * 100) + "% (" + stageName(wearValue) + ")",
                    burnt ? NamedTextColor.RED : NamedTextColor.YELLOW));
            lore.add(text("Repairs: " + repairCount + " - max life " + Math.round(lifeFactor(repairCount) * 100) + "%",
                    NamedTextColor.GRAY));
            lore.add(text("Repair: craft with 2 copper ingots, a honeycomb", NamedTextColor.DARK_GRAY));
            lore.add(text("and an amethyst shard. Upgrade: craft into a Mk1.", NamedTextColor.DARK_GRAY));
            skinId = "generator_prototype";
            // without the pack's skin the item looks as worn as the copper block
            meta.setItemModel(stageMaterial(wearValue).getKey());
        } else if (tier == Tier.MK2) {
            meta.displayName(text("Redstone Generator Mk2", NamedTextColor.RED));
            skinId = "generator_mk2";
        } else {
            meta.displayName(text("Redstone Generator Mk1", NamedTextColor.RED));
            skinId = "generator";
        }
        if (!isZpm) {
            lore.add(text("Zone radius up to " + lim.maxRadius() + ", "
                    + (lim.powerCap() > 0 ? "max " + num(lim.powerCap()) + " energy/s" : "no power limit"), NamedTextColor.AQUA));
        }
        meta.lore(lore);
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(keyGen, PersistentDataType.BYTE, (byte) 1);
        if (isZpm) {
            pdc.set(keyZpm, PersistentDataType.BYTE, (byte) 1);
            pdc.set(keySocket, PersistentDataType.BYTE, (byte) 1);
        }
        if (!isZpm && tier != Tier.MK1) pdc.set(keyTier, PersistentDataType.STRING, tierKey(tier));
        if (tier == Tier.PROTOTYPE) {
            pdc.set(keyWear, PersistentDataType.DOUBLE, Math.max(0.0, Math.min(1.0, wearValue)));
            pdc.set(keyRepairs, PersistentDataType.INTEGER, repairCount);
        }
        pdc.set(keyFuel, PersistentDataType.INTEGER, fuel);
        pdc.set(keyRadius, PersistentDataType.INTEGER, radius);
        if (skinId != null) skin(meta, skinId);
        item.setItemMeta(meta);
        return item;
    }

    private static String num(double v) {
        return v == Math.floor(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    /** The tier of a generator item (MK1 for a ZPM or an item from before tiers). */
    public Tier itemTier(ItemStack item) {
        if (!isGeneratorItem(item) || isZpmItem(item)) return Tier.MK1;
        String t = item.getItemMeta().getPersistentDataContainer().get(keyTier, PersistentDataType.STRING);
        return "prototype".equals(t) ? Tier.PROTOTYPE : "mk2".equals(t) ? Tier.MK2 : Tier.MK1;
    }

    public boolean isPrototypeItem(ItemStack item) {
        return isGeneratorItem(item) && itemTier(item) == Tier.PROTOTYPE;
    }

    public double itemWear(ItemStack item) {
        return item.getItemMeta().getPersistentDataContainer().getOrDefault(keyWear, PersistentDataType.DOUBLE, 0.0);
    }

    public int itemRepairs(ItemStack item) {
        return item.getItemMeta().getPersistentDataContainer().getOrDefault(keyRepairs, PersistentDataType.INTEGER, 0);
    }

    /**
     * A repaired copy of a prototype item: one oxidation stage (25% wear) less, one more repair (which
     * lowers its max life). Null if it isn't worn at all.
     */
    public ItemStack repairedPrototype(ItemStack proto) {
        double w = itemWear(proto);
        if (w <= 0.0) return null;
        return createTierItem(Tier.PROTOTYPE, itemFuel(proto), itemRadius(proto), Math.max(0.0, w - 0.25), itemRepairs(proto) + 1);
    }

    /** With Aetherius Core: the item shows the same model as the skinned block. */
    private static void skin(ItemMeta meta, String id) {
        org.bukkit.NamespacedKey model = AetheriusCore.skinModel(id);
        if (model != null) meta.setItemModel(model);
    }

    public boolean isGeneratorItem(ItemStack item) {
        return item != null && (item.getType() == BLOCK || item.getType() == MK2_BLOCK || item.getType() == PROTOTYPE_ITEM)
                && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(keyGen, PersistentDataType.BYTE);
    }

    RedstoneGeneratorPlugin plugin() {
        return plugin;
    }

    public boolean isZpmItem(ItemStack item) {
        return item != null && item.getType() == BLOCK && isGeneratorItem(item) && item.getItemMeta().getPersistentDataContainer().has(keyZpm, PersistentDataType.BYTE);
    }

    /** Fuel and zone radius stored on a generator item (kept by the upgrades). */
    public int itemFuel(ItemStack item) {
        return item.getItemMeta().getPersistentDataContainer().getOrDefault(keyFuel, PersistentDataType.INTEGER, 0);
    }

    public int itemRadius(ItemStack item) {
        return item.getItemMeta().getPersistentDataContainer().getOrDefault(keyRadius, PersistentDataType.INTEGER, defaultRadius());
    }

    // ---------- tiers and limits ----------
    public Tier tierOf(State s) {
        return s == null ? Tier.MK1 : tiers.getOrDefault(s.id(), Tier.MK1);
    }

    public boolean isPrototype(State s) {
        return s != null && !isZpm(s) && tierOf(s) == Tier.PROTOTYPE;
    }

    private static String tierKey(Tier t) {
        return switch (t) {
            case PROTOTYPE -> "prototype";
            case MK2 -> "mk2";
            default -> "mk1";
        };
    }

    public Limits limits(State s) {
        return limits(s != null && (isZpm(s) || isCore(s)) ? "zpm" : tierKey(tierOf(s)));
    }

    private Limits limitsById(int id) {
        return limits(zpm.contains(id) || cores.contains(id) ? "zpm" : tierKey(tiers.getOrDefault(id, Tier.MK1)));
    }

    /** tiers.&lt;key&gt; from config.yml; the ZPM (station) has the Mk1's zone, no power cap and no tank. */
    private Limits limits(String key) {
        boolean proto = key.equals("prototype");
        boolean mk2 = key.equals("mk2");
        boolean isZpm = key.equals("zpm");
        int dRadius = proto ? 10 : mk2 ? 300 : 150;
        int dLinks = proto ? 4 : 0;
        double dCap = proto ? 3.0 : mk2 || isZpm ? 0.0 : 15.0;
        int dJump = proto ? 100 : mk2 ? 0 : isZpm ? 1000 : 250;
        int dSlots = proto ? 3 : TANK_SLOTS;
        String b = "tiers." + key + ".";
        org.bukkit.configuration.file.FileConfiguration c = plugin.getConfig();
        return new Limits(
                Math.max(minRadius(), c.getInt(b + "max-radius", dRadius)),
                Math.max(0, c.getInt(b + "max-links", dLinks)),
                c.getBoolean(b + "pulse-links", !proto),
                Math.max(0.0, c.getDouble(b + "power-cap", dCap)),
                Math.max(0, c.getInt(b + "max-jump-energy", dJump)),
                c.getBoolean(b + "transformer", !proto),
                isZpm ? 0 : Math.max(1, Math.min(TANK_SLOTS, c.getInt(b + "tank-slots", dSlots))));
    }

    public int maxRadius(State s) {
        return limits(s).maxRadius();
    }

    /** "Prototype Generator", "Generator Mk1", "Generator Mk2" or "Ancient ZPM Power Station". */
    public String titleOf(State s) {
        if (isZpm(s)) return "Ancient ZPM Power Station";
        if (isCore(s)) return "ZPM";
        return switch (tierOf(s)) {
            case PROTOTYPE -> "Prototype Generator";
            case MK2 -> "Generator Mk2";
            default -> "Generator Mk1";
        };
    }

    /** Fuel tank slots this generator can use (a prototype has fewer). */
    public int tankSlots(int id) {
        return limitsById(id).tankSlots();
    }

    /** Can this generator link that block? Null if yes, otherwise why not. */
    public String linkRefusal(Block gen, Block target, boolean pulse) {
        State s = read(gen);
        Limits lim = limits(s);
        if (isLinked(gen, target, pulse)) return null; // unlinking is always fine
        if (pulse && !lim.pulseLinks()) return "The " + titleOf(s) + " can't pulse-link. Upgrade it to a Mk1.";
        if (lim.maxLinks() > 0 && s.links().size() + s.pulseLinks().size() >= lim.maxLinks())
            return "The " + titleOf(s) + " can link at most " + lim.maxLinks() + " blocks.";
        return null;
    }

    public boolean isOverloaded(State s) {
        return s != null && overloaded.contains(s.id());
    }

    // ---------- prototype wear ----------
    private double lifetimeEnergy() {
        return Math.max(1.0, plugin.getConfig().getDouble("tiers.prototype.lifetime-energy", 20000));
    }

    /** Share of the first life left after this many repairs (each repair takes repair-life-loss off). */
    private double lifeFactor(int repairCount) {
        double loss = Math.max(0.0, Math.min(0.9, plugin.getConfig().getDouble("tiers.prototype.repair-life-loss", 0.10)));
        return Math.pow(1.0 - loss, Math.max(0, repairCount));
    }

    public double wearOf(int id) {
        return wear.getOrDefault(id, 0.0);
    }

    public int repairsOf(int id) {
        return repairs.getOrDefault(id, 0);
    }

    public int maxLifeOf(int id) {
        return (int) Math.round(lifetimeEnergy() * lifeFactor(repairsOf(id)));
    }

    public boolean burntOut(State s) {
        return isPrototype(s) && wearOf(s.id()) >= 1.0;
    }

    private static int stageIndex(double w) {
        return Math.max(0, Math.min(3, (int) Math.floor(w * 4)));
    }

    static Material stageMaterial(double w) {
        return PROTOTYPE_STAGES[stageIndex(w)];
    }

    public static String stageName(double w) {
        return w >= 1.0 ? "Burnt out" : STAGE_NAMES[stageIndex(w)];
    }

    /** Makes a placed prototype show its stage (also undoes axe scraping or anything else that changed it). */
    private void showStage(Location loc, double w) {
        World world = loc.getWorld();
        if (world == null || !world.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4) || moving.containsKey(loc)) return;
        Block b = loc.getBlock();
        Material want = stageMaterial(w);
        if (isPrototypeMaterial(b.getType()) && b.getType() != want) b.setType(want, false);
    }

    /** A prototype delivered this much energy: it wears, oxidizes stage by stage, and burns out at 100%. */
    private void addWear(Location loc, State s, int burned) {
        if (burned <= 0 || !isPrototype(s)) return;
        int id = s.id();
        double before = wearOf(id);
        double after = Math.min(1.0, before + burned / (lifetimeEnergy() * lifeFactor(repairsOf(id))));
        wear.put(id, after);
        dirty = true;
        World w = loc.getWorld();
        if (w == null) return;
        Location fx = loc.clone().add(0.5, 1.1, 0.5);
        if (stageIndex(after) != stageIndex(before) && after < 1.0) {
            showStage(loc, after);
            w.spawnParticle(Particle.WAX_OFF, fx, 12, 0.4, 0.3, 0.4, 0.0);
            w.playSound(loc, Sound.BLOCK_COPPER_BREAK, 0.8f, 0.8f);
        }
        if (before < 0.9 && after >= 0.9 && after < 1.0) {
            tellNear(loc, "Prototype Generator #" + id + " is almost worn out (90%). Repair it soon.", NamedTextColor.GOLD);
        }
        if (before < 1.0 && after >= 1.0) {
            showStage(loc, after);
            w.spawnParticle(Particle.LARGE_SMOKE, fx, 20, 0.3, 0.3, 0.3, 0.02);
            w.playSound(loc, Sound.BLOCK_FIRE_EXTINGUISH, 1f, 0.6f);
            tellNear(loc, "Prototype Generator #" + id + " burnt out. Repair it (craft it with 2 copper ingots, "
                    + "a honeycomb and an amethyst shard) or upgrade it to a Mk1.", NamedTextColor.RED);
        }
    }

    /** A message to the players near a generator. */
    private void tellNear(Location loc, String msg, NamedTextColor color) {
        World w = loc.getWorld();
        if (w == null) return;
        for (Player p : w.getPlayers()) {
            if (p.getLocation().distanceSquared(loc) <= 32 * 32) p.sendMessage(Component.text(msg, color));
        }
    }

    private void forget(int id) {
        zpm.remove(id);
        cores.remove(id);
        refunds.remove(id);
        tiers.remove(id);
        wear.remove(id);
        repairs.remove(id);
        overloaded.remove(id);
    }

    /** The most energy one draw (a Gate dial) may take from this generator's network. MAX_VALUE = no limit. */
    private int jumpLimit(Location loc) {
        int best = jumpOf(limits(generators.get(loc)));
        for (Location l : suppliers(loc)) best = Math.max(best, jumpOf(limits(generators.get(l))));
        return best;
    }

    private static int jumpOf(Limits l) {
        return l.maxJump() <= 0 ? Integer.MAX_VALUE : l.maxJump();
    }

    // ---------- Ancient ZPM Power Station and its ZPM ----------
    /** How much charge a station takes from its ZPM per unit of energy it gives (0.5 = half). */
    public double stationDrain() {
        return drain("zpm.drain.ancient-station", plugin.getConfig().getDouble("mk2.fuel-multiplier", 0.5));
    }

    private double drain(String key, double def) {
        return Math.max(0.05, Math.min(100.0, plugin.getConfig().getDouble(key, def)));
    }

    /** Is this an Ancient ZPM Power Station? */
    public boolean isZpm(State s) {
        return s != null && zpm.contains(s.id());
    }

    /** Is this a bare ZPM inside another plugin's block (a Gate's DHD)? */
    public boolean isCore(State s) {
        return s != null && cores.contains(s.id());
    }

    private double burnMultiplier(State s) {
        return isZpm(s) ? stationDrain() : isCore(s) ? drain("zpm.drain.dhd", 1.0) : 1.0;
    }

    /** Why this generator can't be switched on: what it's missing. */
    public String noFuelMessage(State s) {
        if (!isZpm(s)) return "No fuel. Put amethyst in the tank first.";
        return hasZpm(s) ? "Its ZPM is depleted. Replace it with a charged one."
                : "No ZPM. Place one on top of the station's piston.";
    }

    private static boolean isLiftPiston(Block b, boolean extended) {
        return b.getType() == Material.STICKY_PISTON && b.getBlockData() instanceof org.bukkit.block.data.type.Piston p
                && p.getFacing() == BlockFace.UP && p.isExtended() == extended;
    }

    private static boolean isLiftHead(Block b) {
        return b.getType() == Material.PISTON_HEAD && b.getBlockData() instanceof org.bukkit.block.data.type.PistonHead h
                && h.getFacing() == BlockFace.UP;
    }

    /** The lift piston under a block: right under it (down), or under its piston head (up). Null if none. */
    private static Block liftPiston(Block top) {
        Block below = top.getRelative(BlockFace.DOWN);
        if (isLiftPiston(below, false)) return below;
        if (isLiftHead(below)) {
            Block piston = below.getRelative(BlockFace.DOWN);
            if (isLiftPiston(piston, true)) return piston;
        }
        return null;
    }

    public boolean isStation(Block b) {
        return isStationMaterial(b.getType()) && isZpm(generators.get(b.getLocation()));
    }

    /** The station this block is part of - its piston, its piston head or the ZPM plugged into it - or null. */
    public Block stationOf(Block b) {
        if (isStation(b)) return b;
        if (isLiftHead(b)) {
            Block below = b.getRelative(BlockFace.DOWN);
            return isStation(below) ? below : null;
        }
        Location st = isPlacedZpm(b) ? stationUnder(b.getLocation()) : null;
        return st == null ? null : st.getBlock();
    }

    /** The generator a click on this block means: a station for any of its parts, otherwise the block itself. */
    public Block generatorPart(Block b) {
        Block st = stationOf(b);
        return st != null ? st : b;
    }

    /** A placed ZPM, plugged in or not. */
    public boolean isPlacedZpm(Block b) {
        return b.getType() == BLOCK && zpms.containsKey(b.getLocation());
    }

    private Location stationUnder(Location core) {
        for (Map.Entry<Location, Location> e : plugged.entrySet()) if (e.getValue().equals(core)) return e.getKey();
        return null;
    }

    /** Is there a ZPM on this station (charged or not)? */
    public boolean hasZpm(State station) {
        for (Location l : plugged.keySet()) {
            State s = generators.get(l);
            if (s != null && s.id() == station.id()) return true;
        }
        return false;
    }

    /** Charge of a placed ZPM. */
    public int chargeOf(Block core) {
        Location st = stationUnder(core.getLocation());
        State s = st == null ? null : generators.get(st);
        return s != null ? s.fuel() : zpms.getOrDefault(core.getLocation(), 0);
    }

    /**
     * A ZPM item was placed here: it's a ZPM block now, and if it stands on a free station it's plugged in and
     * the station starts. Returns the station it went into, or null.
     */
    public Block placeCore(Block at, ItemStack item) {
        zpms.put(at.getLocation(), itemCharge(item));
        Block station = liftPiston(at);
        if (station == null || !isStation(station) || plugged.containsKey(station.getLocation())) {
            save();
            return null;
        }
        plug(station, at);
        return station;
    }

    private void plug(Block station, Block core) {
        int charge = zpms.getOrDefault(core.getLocation(), 0);
        plugged.put(station.getLocation(), core.getLocation());
        write(station, read(station).withFuel(charge));
        if (charge > 0) setActive(station, true);
        save();
    }

    /** The ZPM leaves its station, taking the charge that is left with it. The station switches off. */
    private void unplug(Location station) {
        Location core = plugged.remove(station);
        State s = generators.get(station);
        if (core == null || s == null) return;
        zpms.put(core, s.fuel());
        Block b = station.getBlock();
        setActive(b, false);
        write(b, read(b).withFuel(0));
        lastLoad.remove(s.id());
        lastDemand.remove(s.id());
        drainCarry.remove(s.id());
    }

    /** Takes a placed ZPM away and returns its item. The block itself is left for the caller. */
    public ItemStack takeCore(Block core) {
        Location st = stationUnder(core.getLocation());
        if (st != null) unplug(st);
        Integer charge = zpms.remove(core.getLocation());
        save();
        return createCore(charge == null ? 0 : charge);
    }

    /** Switched off with a ZPM on it: the piston pushes it up. Running or empty: the piston is down. */
    private void updateLift(Location loc, State s) {
        setPowerSpot(loc.getWorld(), BlockPos.of(loc.getBlock()), plugged.containsKey(loc) && !running(loc, s));
    }

    /** Takes a station's blocks away: its hidden redstone block, piston head and piston. */
    private void removeLift(Block station) {
        setPowerSpot(station.getWorld(), BlockPos.of(station), false);
        Block head = station.getRelative(BlockFace.UP);
        if (isLiftHead(head)) head.setType(Material.AIR, false);
        station.setType(Material.AIR, false);
    }

    /** A station item from before the ZPM block: it was paid for with a whole generator, so it comes with a ZPM. */
    public boolean isOldStationItem(ItemStack item) {
        return isZpmItem(item) && !item.getItemMeta().getPersistentDataContainer().has(keySocket, PersistentDataType.BYTE);
    }

    /** Is there room for a ZPM on a station placed here? */
    public boolean zpmFits(Block at) {
        if (at.getY() + 1 >= at.getWorld().getMaxHeight()) return false;
        Block top = at.getRelative(BlockFace.UP);
        return top.getType().isAir() || top.isReplaceable();
    }

    /** Builds a station from its item: the sticky piston, facing up (and a ZPM on it for an old station item). */
    public void placeStation(Block at, ItemStack item) {
        org.bukkit.block.data.type.Piston data = (org.bukkit.block.data.type.Piston) Material.STICKY_PISTON.createBlockData();
        data.setFacing(BlockFace.UP);
        data.setExtended(false);
        at.setBlockData(data, false);
        register(at, item);
        if (!isOldStationItem(item) || !zpmFits(at)) return;
        List<ItemStack> back = shards(itemFuel(item));
        if (!back.isEmpty()) refunds.put(read(at).id(), back);
        Block top = at.getRelative(BlockFace.UP);
        top.setType(BLOCK, false);
        zpms.put(top.getLocation(), maxCharge());
        plug(at, top);
    }

    /** Fuel that was already burning, as amethyst shards. */
    private List<ItemStack> shards(int fuel) {
        int n = fuel / Math.max(1, fuelValue(new ItemStack(Material.AMETHYST_SHARD)));
        List<ItemStack> out = new ArrayList<>();
        for (; n > 0; n -= 64) out.add(new ItemStack(Material.AMETHYST_SHARD, Math.min(64, n)));
        return out;
    }

    /** Gives the player what this station (or a DHD's old one) held when it still ran on amethyst. */
    public void giveRefund(Player p, State s) {
        List<ItemStack> back = refunds.remove(s.id());
        if (back == null) return;
        for (ItemStack it : back) {
            p.getInventory().addItem(it).values().forEach(left -> p.getWorld().dropItemNaturally(p.getLocation(), left));
        }
        p.sendMessage(Component.text("ZPM stations run on a ZPM now instead of amethyst. This one got a full ZPM, "
                + "and you got back what was stored in it.", NamedTextColor.GOLD));
        save();
    }

    /** A station saved before the ZPM block was known by its generator block: where its piston is (or the same place). */
    public BlockPos stationMovedFrom(World w, BlockPos pos) {
        Location to = movedStations.get(new Location(w, pos.x(), pos.y(), pos.z()));
        return to == null ? pos : BlockPos.of(to.getBlock());
    }

    /**
     * Data from before the ZPM block: a station was saved as the generator on its piston and ran on amethyst.
     * Its generator becomes a full ZPM, and the crystals are kept for whoever opens or breaks it.
     */
    private void convertOldStations() {
        for (Map.Entry<Location, State> e : new ArrayList<>(generators.entrySet())) {
            State s = e.getValue();
            if (!isZpm(s)) continue;
            Location top = e.getKey();
            Block piston = liftPiston(top.getBlock());
            generators.remove(top);
            zpms.put(top, maxCharge());
            List<ItemStack> back = oldFuel(s);
            Block below = top.getBlock().getRelative(BlockFace.DOWN);
            if (piston == null && below.getType().isAir()) { // its piston is gone: put it back
                org.bukkit.block.data.type.Piston data = (org.bukkit.block.data.type.Piston) Material.STICKY_PISTON.createBlockData();
                data.setFacing(BlockFace.UP);
                below.setBlockData(data, false);
                piston = below;
            }
            if (piston == null) { // and something else is there: the ZPM stays where it is, the rest drops on top
                plugin.getLogger().warning("ZPM station #" + s.id() + " at " + top + " has no piston any more: only its ZPM is left.");
                back.add(createZpmItem(s.radius()));
                leaveTransformer(s.id());
                forget(s.id());
                World w = top.getWorld(); // once the chunk and its entities are really there
                w.addPluginChunkTicket(top.getBlockX() >> 4, top.getBlockZ() >> 4, plugin);
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    // laid down without the usual hop, so nothing rolls off
                    back.forEach(it -> w.dropItem(top.clone().add(0.5, 1.1, 0.5), it, i -> i.setVelocity(new org.bukkit.util.Vector())));
                    Bukkit.getScheduler().runTaskLater(plugin, () ->
                            w.removePluginChunkTicket(top.getBlockX() >> 4, top.getBlockZ() >> 4, plugin), 20L);
                }, 60L);
                continue;
            }
            Location at = piston.getLocation();
            generators.put(at, s.withFuel(maxCharge()));
            plugged.put(at, top);
            // panels may know it by either height of its lift
            movedStations.put(at.clone().add(0, 1, 0), at);
            movedStations.put(at.clone().add(0, 2, 0), at);
            if (!back.isEmpty()) refunds.put(s.id(), back);
        }
        for (Map.Entry<Location, State> e : hosted.entrySet()) { // a station in a DHD: a ZPM, and the station back
            State s = e.getValue();
            if (!isZpm(s)) continue;
            List<ItemStack> back = oldFuel(s);
            back.add(createZpmItem(s.radius()));
            zpm.remove(s.id());
            cores.add(s.id());
            refunds.put(s.id(), back);
            e.setValue(s.withFuel(maxCharge()));
        }
    }

    private List<ItemStack> oldFuel(State s) {
        List<ItemStack> back = shards(s.fuel());
        ItemStack[] t = tanks.remove(s.id());
        if (t != null) for (ItemStack st : t) if (st != null && !st.getType().isAir()) back.add(st);
        return back;
    }

    /** Placed ZPMs whose block is gone (in a loaded chunk, not being moved) are forgotten, with their charge. */
    private void dropVanishedZpms() {
        for (Location l : new ArrayList<>(zpms.keySet())) {
            World w = l.getWorld();
            if (w == null || !w.isChunkLoaded(l.getBlockX() >> 4, l.getBlockZ() >> 4) || moving.containsKey(l)) continue;
            Material m = l.getBlock().getType();
            if (m == BLOCK || m == Material.MOVING_PISTON) continue;
            Location st = stationUnder(l);
            if (st != null) unplug(st);
            zpms.remove(l);
            dirty = true;
        }
    }

    /** The last charge is gone: the ZPM cracks. */
    private void depleted(Location station, State s) {
        Location core = plugged.get(station);
        World w = station.getWorld();
        if (core == null || w == null) return;
        w.spawnParticle(Particle.LARGE_SMOKE, core.clone().add(0.5, 1.1, 0.5), 20, 0.3, 0.3, 0.3, 0.02);
        w.playSound(core, Sound.BLOCK_GLASS_BREAK, 1f, 0.6f);
        tellNear(station, "The ZPM of station #" + s.id() + " is depleted.", NamedTextColor.RED);
    }

    // ---------- ZPM power for Gates (any distance at a capped price) ----------
    /** The charged ZPM that can power something in this box: inside its own block, or on a station covering it. */
    private Location zpmPayer(World world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                              Predicate<Block> linkMatch) {
        if (world == null) return null;
        Location host = hostedPayer(world, linkMatch);
        if (host != null && isCore(hosted.get(host))) return host;
        Location best = null;
        for (Map.Entry<Location, State> e : generators.entrySet()) {
            Location loc = e.getKey();
            if (!world.equals(loc.getWorld()) || !running(loc, e.getValue())
                    || !covers(loc, e.getValue().radius(), minX, minY, minZ, maxX, maxY, maxZ)) continue;
            for (Location l : suppliers(loc)) { // itself, or everyone on its transformer
                State st = generators.get(l);
                if (isZpm(st) && (best == null || effectiveEnergy(st) > effectiveEnergy(generators.get(best)))) best = l;
            }
        }
        return best;
    }

    /** Energy left in the ZPM that can power something in this box (-1 = no ZPM powers it). */
    public int zpmEnergy(World world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                         Predicate<Block> linkMatch) {
        Location l = zpmPayer(world, minX, minY, minZ, maxX, maxY, maxZ, linkMatch);
        return l == null ? -1 : effectiveEnergy(hosted.containsKey(l) ? hosted.get(l) : generators.get(l));
    }

    /** Takes this much energy from that ZPM alone. False - and nothing taken - if it hasn't got that much. */
    public boolean drawZpmEnergy(World world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                 int amount, Predicate<Block> linkMatch) {
        Location l = zpmPayer(world, minX, minY, minZ, maxX, maxY, maxZ, linkMatch);
        if (l == null || effectiveEnergy(hosted.containsKey(l) ? hosted.get(l) : generators.get(l)) < amount) return false;
        if (amount > 0) takeEnergy(l, amount);
        dirty = true;
        return true;
    }

    // ---------- generator block ----------
    public boolean isGenerator(Block block) {
        State s = generators.get(block.getLocation());
        return s != null && (isZpm(s) ? isStationMaterial(block.getType()) : isGenMaterial(block.getType()));
    }

    public void register(Block block, ItemStack item) {
        State s = newState(item);
        generators.put(block.getLocation(), s);
        if (tiers.get(s.id()) == Tier.PROTOTYPE) block.setType(stageMaterial(wearOf(s.id())), false);
        save();
    }

    /** A new generator (with its own id) from a generator item: its tier, fuel, zone radius and wear. */
    private State newState(ItemStack item) {
        PersistentDataContainer pdc = item.getItemMeta().getPersistentDataContainer();
        int fuel = pdc.getOrDefault(keyFuel, PersistentDataType.INTEGER, 0);
        int radius = pdc.getOrDefault(keyRadius, PersistentDataType.INTEGER, defaultRadius());
        int id = nextId++;
        if (isCoreItem(item)) {
            cores.add(id);
            fuel = itemCharge(item);
        } else if (pdc.has(keyZpm, PersistentDataType.BYTE)) {
            zpm.add(id);
            fuel = 0; // only a ZPM powers it
        } else {
            Tier tier = itemTier(item);
            if (tier != Tier.MK1) tiers.put(id, tier);
            if (tier == Tier.PROTOTYPE) {
                wear.put(id, itemWear(item));
                repairs.put(id, itemRepairs(item));
            }
        }
        radius = Math.min(radius, limitsById(id).maxRadius()); // a downgrade never keeps a bigger zone
        return new State(id, fuel, false, radius, Set.of(), Set.of(), Map.of());
    }

    /** Removes the generator, switches its linked blocks off and drops the fuel in its tank. */
    public void unregister(Block block) {
        State s = generators.remove(block.getLocation());
        if (s == null) return;
        World w = block.getWorld();
        for (BlockPos pos : s.links()) releaseTarget(w, pos);
        dropTank(block.getLocation(), s.id());
        leaveTransformer(s.id());
        forget(s.id());
        save();
    }

    public State read(Block block) {
        return generators.getOrDefault(block.getLocation(),
                new State(0, 0, false, defaultRadius(), Set.of(), Set.of(), Map.of()));
    }

    public void write(Block block, State s) {
        generators.put(block.getLocation(), s);
        dirty = true;
    }

    public void setActive(Block gen, boolean active) {
        if (active) overloaded.remove(read(gen).id());
        State ns = read(gen).withActive(active);
        write(gen, ns);
        applyLinks(gen.getWorld(), ns, false);
        syncLevers(gen, active);
    }

    /** Changes the radius and drops (and switches off) links that fall outside the new zone. */
    public void setRadius(Block gen, int wanted) {
        State s = read(gen);
        int radius = Math.max(minRadius(), Math.min(wanted, maxRadius(s)));
        World w = gen.getWorld();
        Set<BlockPos> keep = new HashSet<>();
        Set<BlockPos> drop = new HashSet<>();
        for (BlockPos pos : s.links()) {
            if (inZone(gen, radius, pos)) keep.add(pos); else drop.add(pos);
        }
        Set<BlockPos> keepPulse = new HashSet<>();
        for (BlockPos pos : s.pulseLinks()) {
            if (inZone(gen, radius, pos)) keepPulse.add(pos);
        }
        Map<BlockPos, Set<BlockPos>> gates = filterGates(s.gates(), keep, keepPulse, c -> inZone(gen, radius, c));
        for (BlockPos pos : drop) releaseTarget(w, pos);
        State ns = s.withRadius(radius).withLinks(keep).withPulseLinks(keepPulse).withGates(gates);
        write(gen, ns);
        applyLinks(w, ns, false);
    }

    // ---------- fuel tank ----------
    public ItemStack[] tank(int id) {
        return tanks.computeIfAbsent(id, k -> new ItemStack[TANK_SLOTS]);
    }

    private int slotLimit(ItemStack stack) {
        return Math.min(maxPerSlot(), stack.getMaxStackSize());
    }

    /** Seconds of fuel waiting in the tank. */
    public int tankSeconds(int id) {
        ItemStack[] t = tanks.get(id);
        if (t == null) return 0;
        int total = 0;
        for (ItemStack st : t) {
            if (st != null) total += fuelValue(st) * st.getAmount();
        }
        return total;
    }

    public boolean hasFuel(State s) {
        if (burntOut(s)) return false; // a burnt-out prototype can't run until it's repaired
        if (isZpm(s)) return s.fuel() > 0;
        return s.fuel() > 0 || tankSeconds(s.id()) > 0;
    }

    /** Takes one fuel item out of the tank (first slot first) and returns its burn time in seconds, 0 if empty. */
    private int consumeOne(int id) {
        ItemStack[] t = tanks.get(id);
        if (t == null) return 0;
        for (int i = 0; i < TANK_SLOTS; i++) {
            ItemStack st = t[i];
            int value = fuelValue(st);
            if (st == null || value <= 0) continue;
            if (st.getAmount() <= 1) t[i] = null; else st.setAmount(st.getAmount() - 1);
            dirty = true;
            return value;
        }
        return 0;
    }

    /** A normal click on one tank slot while holding "cursor". Returns what the cursor holds afterwards (null = empty). */
    public ItemStack clickSlot(int id, int slot, ItemStack cursor, boolean right) {
        if (slot >= tankSlots(id)) return cursor; // a prototype's tank is smaller
        ItemStack[] t = tank(id);
        ItemStack cur = t[slot];
        boolean cursorEmpty = cursor == null || cursor.getType().isAir();
        boolean slotEmpty = cur == null || cur.getType().isAir();

        if (cursorEmpty) { // pick up
            if (slotEmpty) return null;
            int take = right ? (cur.getAmount() + 1) / 2 : cur.getAmount();
            ItemStack out = cur.clone();
            out.setAmount(take);
            if (take >= cur.getAmount()) t[slot] = null; else cur.setAmount(cur.getAmount() - take);
            save();
            return out;
        }

        if (fuelValue(cursor) <= 0) return cursor; // only fuel fits
        int limit = slotLimit(cursor);
        ItemStack c = cursor.clone();

        if (slotEmpty) {
            int put = right ? 1 : Math.min(c.getAmount(), limit);
            if (put <= 0) return cursor;
            ItemStack placed = c.clone();
            placed.setAmount(put);
            t[slot] = placed;
            c.setAmount(c.getAmount() - put);
        } else if (cur.isSimilar(c)) {
            int put = Math.min(right ? 1 : c.getAmount(), limit - cur.getAmount());
            if (put <= 0) return cursor;
            cur.setAmount(cur.getAmount() + put);
            c.setAmount(c.getAmount() - put);
        } else if (!right && c.getAmount() <= limit) { // different fuel: swap
            t[slot] = c;
            save();
            return cur;
        } else {
            return cursor;
        }
        save();
        return c.getAmount() <= 0 ? null : c;
    }

    /** Shift-click on a tank slot: move the stack to the player's inventory. */
    public void quickTake(Player p, int id, int slot) {
        ItemStack[] t = tank(id);
        ItemStack st = t[slot];
        if (st == null || st.getType().isAir()) return;
        Map<Integer, ItemStack> left = p.getInventory().addItem(st.clone());
        int remaining = left.isEmpty() ? 0 : left.values().iterator().next().getAmount();
        if (remaining <= 0) t[slot] = null; else st.setAmount(remaining);
        save();
    }

    /** Shift-click from the player's inventory: put as much as fits into the tank. Returns how many were taken. */
    public int insert(int id, ItemStack stack) {
        int inserted = addToTank(id, stack);
        if (inserted > 0) save();
        return inserted;
    }

    /** Puts as much of the stack as fits into the tank (doesn't touch the stack) and returns how many. */
    private int addToTank(int id, ItemStack stack) {
        if (fuelValue(stack) <= 0) return 0;
        ItemStack[] t = tank(id);
        int limit = slotLimit(stack);
        int remaining = stack.getAmount();
        int slots = tankSlots(id);
        for (int i = 0; i < slots && remaining > 0; i++) {
            ItemStack cur = t[i];
            if (cur != null && cur.isSimilar(stack)) {
                int add = Math.min(remaining, limit - cur.getAmount());
                if (add > 0) {
                    cur.setAmount(cur.getAmount() + add);
                    remaining -= add;
                }
            }
        }
        for (int i = 0; i < slots && remaining > 0; i++) {
            if (t[i] == null || t[i].getType().isAir()) {
                int add = Math.min(remaining, limit);
                if (add <= 0) break;
                ItemStack placed = stack.clone();
                placed.setAmount(add);
                t[i] = placed;
                remaining -= add;
            }
        }
        int inserted = stack.getAmount() - remaining;
        if (inserted > 0) dirty = true;
        return inserted;
    }

    // ---------- hosted generators (inside another plugin's block, e.g. The Gate's DHD) ----------
    /**
     * A generator that sits inside a block of another plugin instead of being placed. It keeps its tier, tank
     * and wear, but has no zone, links, idle load or on/off switch: it only pays for what is wired to its host
     * block (a consumer whose linkMatch accepts that block).
     */
    public State hostedAt(Location loc) {
        return hosted.get(loc);
    }

    /** Which blocks can be hosts. One that stops being a host (a broken DHD) drops its generator. */
    public void registerHost(Predicate<Block> isHost) {
        hostCheck = isHost;
    }

    /** Puts one generator of this item into the block. False if it isn't a generator or there is one already. */
    public boolean insertHosted(Block host, ItemStack item) {
        if (!isHostable(item) || hosted.containsKey(host.getLocation())) return false;
        hosted.put(host.getLocation(), newState(item).withActive(true));
        save();
        return true;
    }

    /** Takes the generator out of the block: its item first, then what was in its tank. Empty if there is none. */
    public List<ItemStack> removeHosted(Block host) {
        Location loc = host.getLocation();
        State s = hosted.remove(loc);
        List<ItemStack> out = new ArrayList<>();
        if (s == null) return out;
        out.add(itemOf(s));
        ItemStack[] t = tanks.remove(s.id());
        if (t != null) {
            for (ItemStack st : t) if (st != null && !st.getType().isAir()) out.add(st);
        }
        out.addAll(refunds.getOrDefault(s.id(), List.of()));
        lastLoad.remove(s.id());
        drainCarry.remove(s.id());
        hostMissing.remove(loc);
        forget(s.id());
        save();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getOpenInventory().getTopInventory().getHolder(false) instanceof GeneratorGui g
                    && g.hosted() && g.location().equals(loc)) p.closeInventory();
        }
        return out;
    }

    /** The menu icon of the generator in this block (not a usable generator item), or null if there is none. */
    public ItemStack hostedIcon(Block host) {
        State s = hosted.get(host.getLocation());
        if (s == null) return null;
        ItemStack icon = itemOf(s);
        ItemMeta meta = icon.getItemMeta();
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        for (NamespacedKey k : new ArrayList<>(pdc.getKeys())) pdc.remove(k);
        List<Component> lore = new ArrayList<>();
        if (isCore(s)) {
            if (hasFuel(s)) skin(meta, "zpm_station_on"); // plugged in: it glows
            lore.add(text(chargeText(s.fuel()), hasFuel(s) ? NamedTextColor.GREEN : NamedTextColor.RED));
            if (hasFuel(s)) lore.add(text("Dials any gate, however far", NamedTextColor.AQUA));
            lore.add(text("Right-click: details", NamedTextColor.GRAY));
            lore.add(text("Left-click: take it out", NamedTextColor.GRAY));
            meta.lore(lore);
            icon.setItemMeta(meta);
            return icon;
        }
        lore.add(text("Energy: " + effectiveEnergy(s), hasFuel(s) ? NamedTextColor.GREEN : NamedTextColor.RED));
        int jump = limits(s).maxJump();
        lore.add(text("Gate jumps: " + (jump > 0 ? "up to " + jump + " energy" : "no limit"), NamedTextColor.AQUA));
        if (isPrototype(s)) {
            lore.add(text("Wear: " + Math.round(Math.min(1.0, wearOf(s.id())) * 100) + "%", NamedTextColor.YELLOW));
        }
        lore.add(text("Right-click: crystals", NamedTextColor.GRAY));
        lore.add(text("Left-click: take it out", NamedTextColor.GRAY));
        meta.lore(lore);
        icon.setItemMeta(meta);
        return icon;
    }

    /** True if the generator in this block has energy (it's always switched on). */
    public boolean hostedRuns(Block host) {
        State s = hosted.get(host.getLocation());
        return s != null && hasFuel(s);
    }

    private ItemStack itemOf(State s) {
        return isCore(s) ? createCore(s.fuel()) : isZpm(s) ? createZpmItem(s.radius())
                : createTierItem(tierOf(s), s.fuel(), s.radius(), wearOf(s.id()), repairsOf(s.id()));
    }

    /** The hosted generator with energy whose host block matches linkMatch (null if none). */
    private Location hostedPayer(World world, Predicate<Block> linkMatch) {
        if (linkMatch == null) return null;
        for (Map.Entry<Location, State> e : hosted.entrySet()) {
            Location l = e.getKey();
            if (!world.equals(l.getWorld()) || !world.isChunkLoaded(l.getBlockX() >> 4, l.getBlockZ() >> 4)) continue;
            if (hasFuel(e.getValue()) && linkMatch.test(l.getBlock())) return l;
        }
        return null;
    }

    /** Energy a hosted generator can give in one draw. */
    private int hostedEnergy(Location loc) {
        State s = hosted.get(loc);
        return Math.min(effectiveEnergy(s), jumpOf(limits(s)));
    }

    /** Once a second: hosted generators pay their load; the ones whose host block is gone drop out. */
    private void tickHosted(Map<Location, Double> external) {
        for (Location loc : new ArrayList<>(hosted.keySet())) {
            State s = hosted.get(loc);
            World w = loc.getWorld();
            if (w == null || !w.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) continue;
            if (hostCheck != null && !isHost(loc.getBlock())) {
                // wait a little: the other plugin may just be reloading its data
                if (hostMissing.merge(loc, 1, Integer::sum) >= 10) {
                    for (ItemStack st : removeHosted(loc.getBlock())) {
                        w.dropItemNaturally(loc.clone().add(0.5, 0.5, 0.5), st);
                    }
                }
                continue;
            }
            hostMissing.remove(loc);
            double pay = external.getOrDefault(loc, 0.0) * burnMultiplier(s);
            lastLoad.put(s.id(), pay);
            double carry = drainCarry.getOrDefault(s.id(), 0.0) + pay;
            int need = (int) Math.floor(carry);
            drainCarry.put(s.id(), carry - need);
            if (need > 0) {
                burnRaw(loc, need);
                dirty = true;
            }
        }
    }

    private boolean isHost(Block b) {
        try {
            return hostCheck.test(b);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Host block check failed", ex);
            return true; // never throw a generator out because of an error
        }
    }

    // ---------- hoppers ----------
    public boolean hoppersEnabled() { return plugin.getConfig().getBoolean("hoppers.enabled", true); }

    /**
     * Runs every 8 ticks (vanilla hopper speed): each hopper that points into a generator hands over one
     * fuel item (amethyst) if the tank has room. Hoppers locked by redstone are skipped, like in vanilla.
     */
    public void feedFromHoppers() {
        if (!hoppersEnabled()) return;
        for (Map.Entry<Location, State> e : generators.entrySet()) {
            Location loc = e.getKey();
            World w = loc.getWorld();
            if (w == null || !w.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) continue;
            Block gen = loc.getBlock();
            if (!isGenMaterial(gen.getType())) continue;
            for (BlockFace face : new BlockFace[]{BlockFace.UP, BlockFace.NORTH, BlockFace.SOUTH,
                    BlockFace.EAST, BlockFace.WEST}) {
                Block hb = gen.getRelative(face);
                if (hb.getType() != Material.HOPPER) continue;
                if (!(hb.getBlockData() instanceof org.bukkit.block.data.type.Hopper hd)) continue;
                if (!hd.isEnabled() || hd.getFacing() != face.getOppositeFace()) continue; // locked, or not aimed at us
                if (!(hb.getState() instanceof org.bukkit.block.Hopper hopper)) continue;
                org.bukkit.inventory.Inventory inv = hopper.getInventory();
                for (int i = 0; i < inv.getSize(); i++) {
                    ItemStack st = inv.getItem(i);
                    if (st == null || fuelValue(st) <= 0) continue;
                    ItemStack one = st.clone();
                    one.setAmount(1);
                    if (addToTank(e.getValue().id(), one) == 1) {
                        if (st.getAmount() <= 1) inv.setItem(i, null); else st.setAmount(st.getAmount() - 1);
                        break; // one item per hopper per transfer, like vanilla
                    }
                }
            }
        }
    }

    private void dropTank(Location loc, int id) {
        ItemStack[] t = tanks.remove(id);
        World w = loc.getWorld();
        List<ItemStack> back = refunds.remove(id);
        if (back != null && w != null) {
            for (ItemStack st : back) w.dropItemNaturally(loc.clone().add(0.5, 0.5, 0.5), st);
        }
        if (t == null || w == null) return;
        for (ItemStack st : t) {
            if (st != null && !st.getType().isAir()) {
                w.dropItemNaturally(loc.clone().add(0.5, 0.5, 0.5), st);
            }
        }
    }

    // ---------- transformers ----------
    public ItemStack createTransformerItem() {
        ItemStack item = new ItemStack(TRANSFORMER_BLOCK);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(text("Generator Transformer", NamedTextColor.GOLD));
        meta.lore(List.of(
                text("Links up to " + TRANSFORMER_SLOTS + " Redstone Generators", NamedTextColor.GRAY),
                text("so they share their load.", NamedTextColor.GRAY),
                text("Right-click to open its panel", NamedTextColor.GRAY)));
        meta.getPersistentDataContainer().set(keyTransformer, PersistentDataType.BYTE, (byte) 1);
        skin(meta, "transformer");
        item.setItemMeta(meta);
        return item;
    }

    public boolean isTransformerItem(ItemStack item) {
        return item != null && item.getType() == TRANSFORMER_BLOCK && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(keyTransformer, PersistentDataType.BYTE);
    }

    public boolean isTransformer(Block block) {
        return block.getType() == TRANSFORMER_BLOCK && transformers.containsKey(block.getLocation());
    }

    public Transformer transformer(Location loc) {
        return transformers.get(loc);
    }

    public void registerTransformer(Block block) {
        transformers.put(block.getLocation(), new Transformer(nextTransformerId++, false, List.of()));
        save();
    }

    /** Removes the transformer; its generators just carry on alone. */
    public void unregisterTransformer(Block block) {
        if (transformers.remove(block.getLocation()) == null) return;
        transformerLinking.values().removeIf(l -> l.equals(block.getLocation()));
        save();
    }

    /** Where the generator with this id is (null if it no longer exists). */
    public Location locationOf(int id) {
        for (Map.Entry<Location, State> e : generators.entrySet()) {
            if (e.getValue().id() == id) return e.getKey();
        }
        return null;
    }

    public State stateAt(Location loc) {
        return generators.get(loc);
    }

    /** The transformer this generator is linked to (null if none). */
    public Location transformerOf(int genId) {
        for (Map.Entry<Location, Transformer> e : transformers.entrySet()) {
            if (e.getValue().members().contains(genId)) return e.getKey();
        }
        return null;
    }

    public boolean inTransformerRange(Location transformer, Location gen) {
        int r = transformerRange();
        return transformer.getWorld() != null && transformer.getWorld().equals(gen.getWorld())
                && Math.abs(transformer.getBlockX() - gen.getBlockX()) <= r
                && Math.abs(transformer.getBlockY() - gen.getBlockY()) <= r
                && Math.abs(transformer.getBlockZ() - gen.getBlockZ()) <= r;
    }

    private void leaveTransformer(int genId) {
        for (Map.Entry<Location, Transformer> e : transformers.entrySet()) {
            Transformer t = e.getValue();
            if (!t.members().contains(genId)) continue;
            List<Integer> m = new ArrayList<>(t.members());
            m.remove(Integer.valueOf(genId));
            e.setValue(t.withMembers(m));
            dirty = true;
        }
    }

    /** Links the generator to the transformer, or unlinks it if it already was. */
    public TransformerLink toggleTransformerLink(Location transformer, Block gen) {
        Transformer t = transformers.get(transformer);
        State s = generators.get(gen.getLocation());
        if (t == null || s == null) return TransformerLink.OUT_OF_RANGE;
        List<Integer> m = new ArrayList<>(t.members());
        if (m.remove(Integer.valueOf(s.id()))) {
            transformers.put(transformer, t.withMembers(m));
            save();
            return TransformerLink.UNLINKED;
        }
        if (!limits(s).transformer()) return TransformerLink.NOT_ALLOWED;
        Location other = transformerOf(s.id());
        if (other != null) return TransformerLink.OTHER_TRANSFORMER;
        if (!inTransformerRange(transformer, gen.getLocation())) return TransformerLink.OUT_OF_RANGE;
        if (m.size() >= TRANSFORMER_SLOTS) return TransformerLink.FULL;
        m.add(s.id());
        transformers.put(transformer, t.withMembers(m));
        save();
        return TransformerLink.LINKED;
    }

    public void unlinkFromTransformer(Location transformer, int genId) {
        Transformer t = transformers.get(transformer);
        if (t == null) return;
        List<Integer> m = new ArrayList<>(t.members());
        if (m.remove(Integer.valueOf(genId))) {
            transformers.put(transformer, t.withMembers(m));
            save();
        }
    }

    public void setSequential(Location transformer, boolean sequential) {
        Transformer t = transformers.get(transformer);
        if (t == null) return;
        transformers.put(transformer, t.withSequential(sequential));
        save();
    }

    /** True if this member counts for its transformer right now: exists, chunk loaded, in range. */
    private boolean connected(Location transformer, Location gen) {
        World w = gen.getWorld();
        return w != null && w.isChunkLoaded(gen.getBlockX() >> 4, gen.getBlockZ() >> 4)
                && inTransformerRange(transformer, gen);
    }

    /** Whether this generator is linked, loaded and in range of its transformer (for the menus). */
    public boolean isConnected(Location transformer, Location gen) {
        return connected(transformer, gen);
    }

    /**
     * Generators that can supply this one's network right now: switched on, with fuel, loaded and in range
     * of their transformer, in link order. Just this one (if it has fuel) when it has no transformer.
     */
    private List<Location> suppliers(Location gen) {
        List<Location> out = new ArrayList<>();
        State self = generators.get(gen);
        if (self == null) return out;
        Location tl = transformerOf(self.id());
        if (tl == null || !connected(tl, gen)) {
            if (hasFuel(self)) out.add(gen);
            return out;
        }
        for (int id : transformers.get(tl).members()) {
            Location l = locationOf(id);
            if (l == null || !connected(tl, l)) continue;
            State st = generators.get(l);
            if (st.active() && hasFuel(st)) out.add(l);
        }
        return out;
    }

    /** True if this generator is connected to a transformer in one-at-a-time mode. */
    private boolean sequentialMember(Location gen) {
        State s = generators.get(gen);
        Location tl = s == null ? null : transformerOf(s.id());
        return tl != null && transformers.get(tl).sequential() && connected(tl, gen);
    }

    /** Has fuel itself, or is carried by a running generator on its transformer. */
    public boolean hasEnergy(Location gen, State s) {
        // a station without a charged ZPM is just a piston: nobody carries it
        return hasFuel(s) || (!isZpm(s) && !suppliers(gen).isEmpty());
    }

    /** Energy this generator can draw on: its own, or its whole network's. */
    private int reachableEnergy(Location gen, State s) {
        List<Location> sup = suppliers(gen);
        if (sup.isEmpty()) return effectiveEnergy(s);
        int total = 0;
        for (Location l : sup) {
            total += effectiveEnergy(generators.get(l));
        }
        return Math.max(total, effectiveEnergy(s));
    }

    /** Energy a generator can deliver: its fuel, worth more in a ZPM station (it takes less charge per unit of energy). */
    private int effectiveEnergy(State s) {
        return (int) Math.floor((s.fuel() + tankSeconds(s.id())) / burnMultiplier(s));
    }

    /** The generator paying for its transformer right now in one-at-a-time mode (null if none). */
    public Location currentSupplier(Location transformer) {
        Transformer t = transformers.get(transformer);
        if (t == null) return null;
        for (int id : t.members()) {
            Location l = locationOf(id);
            if (l == null || !connected(transformer, l)) continue;
            State st = generators.get(l);
            if (st.active() && hasFuel(st)) return l;
        }
        return null;
    }

    /**
     * Splits the load of every transformer's running generators between the ones that have fuel: by
     * energy left (balanced) or all on the first one (one at a time). Generators without a transformer
     * pay their own load.
     */
    private Map<Location, Double> shareLoads(Map<Location, Double> demand) {
        overloadNow.clear();
        Map<Location, Double> pay = new HashMap<>(demand);
        Set<Location> shared = new HashSet<>();
        for (Map.Entry<Location, Transformer> te : transformers.entrySet()) {
            Location tl = te.getKey();
            Transformer t = te.getValue();
            List<Location> running = new ArrayList<>();
            for (int id : t.members()) {
                Location l = locationOf(id);
                if (l != null && demand.containsKey(l) && connected(tl, l)) running.add(l);
            }
            if (running.size() < 2) continue;
            shared.addAll(running);
            double total = 0;
            List<Location> fueled = new ArrayList<>();
            for (Location l : running) {
                total += demand.get(l);
                pay.put(l, 0.0);
                if (hasFuel(generators.get(l))) fueled.add(l);
            }
            if (fueled.isEmpty()) continue; // all dry: they switch off
            double capacity = 0;
            for (Location l : fueled) capacity += capOf(l);
            if (total > capacity + 1e-9) { // more than all of them together can give: the whole network trips
                overloadNow.addAll(running);
                continue;
            }
            if (t.sequential()) { // the first one gives all it can, the next one the rest...
                double left = total;
                for (Location l : fueled) {
                    double give = Math.min(left, capOf(l));
                    pay.put(l, give);
                    left -= give;
                    if (left <= 1e-9) break;
                }
                continue;
            }
            // balanced: by energy left, but never more than a generator's power cap
            List<Location> open = new ArrayList<>(fueled);
            double left = total;
            for (int round = 0; round < fueled.size() + 1 && left > 1e-9 && !open.isEmpty(); round++) {
                double energySum = 0;
                for (Location l : open) energySum += effectiveEnergy(generators.get(l));
                double given = 0;
                List<Location> full = new ArrayList<>();
                for (Location l : open) {
                    double share = energySum <= 0 ? left / open.size()
                            : left * effectiveEnergy(generators.get(l)) / energySum;
                    double room = capOf(l) - pay.get(l);
                    double give = Math.min(share, room);
                    pay.put(l, pay.get(l) + give);
                    given += give;
                    if (give >= room - 1e-9) full.add(l);
                }
                left -= given;
                open.removeAll(full);
            }
        }
        // generators on their own: more than their cap trips them
        for (Map.Entry<Location, Double> e : demand.entrySet()) {
            if (shared.contains(e.getKey())) continue;
            if (e.getValue() > capOf(e.getKey()) + 1e-9) overloadNow.add(e.getKey());
        }
        return pay;
    }

    /** Energy per second this generator can give (its tier's power cap; no cap = unlimited). */
    private double capOf(Location loc) {
        double cap = limits(generators.get(loc)).powerCap();
        return cap <= 0 ? Double.MAX_VALUE / 16 : cap;
    }

    /** Transformers whose block is gone (in a loaded chunk, not being moved) are forgotten. */
    private void dropVanishedTransformers() {
        for (Iterator<Map.Entry<Location, Transformer>> it = transformers.entrySet().iterator(); it.hasNext(); ) {
            Location l = it.next().getKey();
            World w = l.getWorld();
            if (w == null || !w.isChunkLoaded(l.getBlockX() >> 4, l.getBlockZ() >> 4) || moving.containsKey(l)) continue;
            if (l.getBlock().getType() != TRANSFORMER_BLOCK) {
                it.remove();
                dirty = true;
            }
        }
    }

    /** Energy per second this generator's own devices need (it may be paid by its transformer). */
    public double demand(State s) {
        return lastDemand.getOrDefault(s.id(), 0.0);
    }

    /** Amethyst items waiting in the tank. */
    public int tankItems(int id) {
        ItemStack[] t = tanks.get(id);
        if (t == null) return 0;
        int n = 0;
        for (ItemStack st : t) {
            if (st != null && fuelValue(st) > 0) n += st.getAmount();
        }
        return n;
    }

    // ---------- transformer linking ----------
    public void startTransformerLinking(Player p, Location transformer) {
        editing.remove(p.getUniqueId());
        removeLabels(p.getUniqueId());
        transformerLinking.put(p.getUniqueId(), transformer);
    }

    public Location transformerLinkSession(Player p) {
        return transformerLinking.get(p.getUniqueId());
    }

    private void transformerLinkFeedback() {
        for (Iterator<Map.Entry<UUID, Location>> it = transformerLinking.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Location> en = it.next();
            Player p = Bukkit.getPlayer(en.getKey());
            Location tl = en.getValue();
            World w = tl.getWorld();
            if (p == null || !p.isOnline() || w == null) { it.remove(); continue; }
            if (!w.isChunkLoaded(tl.getBlockX() >> 4, tl.getBlockZ() >> 4) || moving.containsKey(tl)) continue;
            Transformer t = transformers.get(tl);
            if (t == null || !isTransformer(tl.getBlock())) {
                it.remove();
                p.sendActionBar(Component.text("The transformer is gone, linking ended.", NamedTextColor.RED));
                continue;
            }
            p.sendActionBar(Component.text("Linking Transformer #" + t.id() + " (" + t.members().size() + "/"
                    + TRANSFORMER_SLOTS + "): left-click a generator within " + transformerRange()
                    + " blocks to link/unlink. Left-click the transformer to finish.", NamedTextColor.YELLOW));
            p.spawnParticle(Particle.WAX_ON, tl.getX() + 0.5, tl.getY() + 1.2, tl.getZ() + 0.5, 4, 0.25, 0.1, 0.25, 0.0);
            for (int id : t.members()) {
                Location l = locationOf(id);
                if (l == null || !tl.getWorld().equals(l.getWorld())) continue;
                p.spawnParticle(Particle.HAPPY_VILLAGER, l.getX() + 0.5, l.getY() + 1.2, l.getZ() + 0.5, 3, 0.2, 0.2, 0.2, 0.0);
            }
        }
    }

    // ---------- pistons ----------
    /** Generators and transformers can be pushed and pulled; the hidden redstone blocks can't. */
    public boolean blocksPiston(Block b) {
        return isManagedSpot(b);
    }

    /** Nothing moves a station, and only its own piston moves the ZPM on it. A ZPM on its own can't be moved. */
    public boolean blocksPiston(Block b, Block piston) {
        if (isManagedSpot(b)) return true;
        if (isPlacedZpm(b)) {
            Location st = stationUnder(b.getLocation());
            return st == null || !st.equals(piston.getLocation());
        }
        return stationOf(b) != null;
    }

    /**
     * Takes a generator apart and returns its item (with its fuel, zone, and a prototype's wear). A station's
     * blocks are removed, and the ZPM on it drops with its charge. Fuel in the tank is dropped; any other
     * generator block is left for the caller.
     */
    public ItemStack dismantle(Block gen) {
        State s = read(gen);
        if (isZpm(s)) {
            Location core = plugged.get(gen.getLocation());
            if (core != null) {
                ItemStack item = takeCore(core.getBlock());
                core.getBlock().setType(Material.AIR, false);
                gen.getWorld().dropItemNaturally(gen.getLocation().add(0.5, 0.5, 0.5), item);
            }
            removeLift(gen);
            unregister(gen);
            return createZpmItem(s.radius());
        }
        Tier tier = tierOf(s);
        double w = wearOf(s.id());
        int r = repairsOf(s.id());
        unregister(gen);
        return createTierItem(tier, s.fuel(), s.radius(), w, r);
    }

    /**
     * A piston is moving these blocks one step in dir: generators and transformers keep all their data
     * at their new spot (zone, tank, links, transformer). Links that end up outside the zone are dropped,
     * as when the radius shrinks; generators that end up too far from their transformer stop sharing
     * until they're back in range.
     */
    public void pistonMoved(List<Block> blocks, BlockFace dir) {
        Map<Location, State> gens = new HashMap<>();
        Map<Location, Transformer> trs = new HashMap<>();
        Map<Location, Integer> cs = new HashMap<>();
        Map<Location, Location> moves = new HashMap<>();
        for (Block b : blocks) {
            Location from = b.getLocation();
            Location to = from.clone().add(dir.getModX(), dir.getModY(), dir.getModZ());
            State s = isGenMaterial(b.getType()) ? generators.remove(from) : null;
            if (s != null) { gens.put(to, s); moves.put(from, to); }
            Transformer t = b.getType() == TRANSFORMER_BLOCK ? transformers.remove(from) : null;
            if (t != null) { trs.put(to, t); moves.put(from, to); }
            Integer c = b.getType() == BLOCK ? zpms.remove(from) : null;
            if (c != null) { cs.put(to, c); moves.put(from, to); }
        }
        if (moves.isEmpty()) return;
        generators.putAll(gens);
        transformers.putAll(trs);
        zpms.putAll(cs);
        plugged.replaceAll((station, core) -> moves.getOrDefault(core, core));
        long until = System.currentTimeMillis() + 1500;
        for (Location to : moves.values()) moving.put(to, until);

        for (Player p : Bukkit.getOnlinePlayers()) {
            Object holder = p.getOpenInventory().getTopInventory().getHolder(false);
            if ((holder instanceof GeneratorGui g && moves.containsKey(g.location()))
                    || (holder instanceof TransformerGui t && moves.containsKey(t.location()))) {
                p.closeInventory();
            }
            Edit e = editing.get(p.getUniqueId());
            if (e != null && moves.containsKey(e.gen())) {
                stopEditing(p);
                p.sendActionBar(Component.text("The generator was moved, edit mode ended.", NamedTextColor.GOLD));
            }
            Location tl = transformerLinking.get(p.getUniqueId());
            if (tl != null && moves.containsKey(tl)) transformerLinking.put(p.getUniqueId(), moves.get(tl));
        }
        for (Map.Entry<Location, State> e : gens.entrySet()) {
            setRadius(e.getKey().getBlock(), e.getValue().radius()); // drops links now outside the zone
        }
        dirty = true;
    }

    // ---------- energy load ----------
    /**
     * Lets another plugin add its own power draw (Energy Force Field: raised fields). The supplier is called
     * once a second and returns one map per consumer with keys: world (World), minX, minY, minZ, maxX, maxY,
     * maxZ (Integer - the area that needs power), load (Number - energy per second) and optionally
     * linkMatch (Predicate of Block - its blocks a generator may be wired to). Each consumer is charged to
     * ONE running generator covering it: one wired to it first, otherwise the one with the most energy.
     */
    public void registerLoadSource(String name, Supplier<List<Map<String, Object>>> consumers) {
        loadSources.removeIf(x -> x.name().equals(name));
        loadSources.add(new LoadSource(name, consumers));
        plugin.getLogger().info(name + " registered its power draw.");
    }

    /** Energy per second this generator used on the last tick (0 while off). */
    public double load(State s) {
        return lastLoad.getOrDefault(s.id(), 0.0);
    }

    /** Seconds until this generator runs dry at its current load (-1 = not running). */
    public int secondsLeft(State s) {
        double load = load(s);
        if (!s.active() || load <= 0) return -1;
        return (int) Math.floor((s.fuel() + tankSeconds(s.id()) - drainCarry.getOrDefault(s.id(), 0.0)) / load);
    }

    /**
     * A contraption (continuous link) as a control panel sees it: true if a generator powers it right now,
     * false if it's linked but off, null if no generator has it as a continuous link.
     */
    public Boolean contraptionOn(Block target) {
        World w = target.getWorld();
        BlockPos pos = BlockPos.of(normalize(target));
        boolean found = false;
        for (Map.Entry<Location, State> en : generators.entrySet()) {
            if (!w.equals(en.getKey().getWorld()) || !en.getValue().links().contains(pos)) continue;
            found = true;
            if (running(en.getKey(), en.getValue()) && gateOpen(w, en.getValue(), pos)) return true;
        }
        return found ? false : null;
    }

    /** The generators that have this block as a continuous link (their ids). */
    public List<Integer> linkedBy(Block target) {
        World w = target.getWorld();
        BlockPos pos = BlockPos.of(normalize(target));
        List<Integer> ids = new ArrayList<>();
        for (Map.Entry<Location, State> en : generators.entrySet()) {
            if (w.equals(en.getKey().getWorld()) && en.getValue().links().contains(pos)) ids.add(en.getValue().id());
        }
        java.util.Collections.sort(ids);
        return ids;
    }

    /** "Prototype", "Mk1", "Mk2" or "ZPM". */
    public String markOf(State s) {
        if (isZpm(s) || isCore(s)) return "ZPM";
        return switch (tierOf(s)) {
            case PROTOTYPE -> "Prototype";
            case MK2 -> "Mk2";
            default -> "Mk1";
        };
    }

    private boolean running(Location loc, State s) {
        World w = loc.getWorld();
        return w != null && s.active() && w.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4) && hasEnergy(loc, s);
    }

    private static boolean covers(Location loc, int r, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return loc.getBlockX() + r >= minX && loc.getBlockX() - r <= maxX
                && loc.getBlockY() + r >= minY && loc.getBlockY() - r <= maxY
                && loc.getBlockZ() + r >= minZ && loc.getBlockZ() - r <= maxZ;
    }

    /** Own draw of one generator: idle + its powered links (other plugins' blocks are charged through their load source). */
    private double ownLoad(World w, State s) {
        double per = linkLoad();
        double load = isZpm(s) ? 0 : idleLoad(); // a ZPM loses nothing while it powers nothing
        for (BlockPos p : s.links()) {
            if (!w.isChunkLoaded(p.x() >> 4, p.z() >> 4)) continue;
            if (!loadSources.isEmpty() && isExternal(w.getBlockAt(p.x(), p.y(), p.z()))) continue;
            if (gateOpen(w, s, p)) load += per;
        }
        load += per * s.pulseLinks().size();
        return load;
    }

    /** Asks every load source for its consumers and charges each to one running generator. */
    private Map<Location, Double> externalLoads() {
        Map<Location, Double> out = new HashMap<>();
        for (LoadSource src : loadSources) {
            List<Map<String, Object>> list;
            try {
                list = src.consumers().get();
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, src.name() + " failed to report its power draw", ex);
                continue;
            }
            if (list == null) continue;
            for (Map<String, Object> c : list) {
                try {
                    chargeConsumer(c, out);
                } catch (RuntimeException ex) {
                    plugin.getLogger().log(Level.WARNING, "Bad power draw entry from " + src.name(), ex);
                }
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private void chargeConsumer(Map<String, Object> c, Map<Location, Double> out) {
        if (!(c.get("world") instanceof World world) || !(c.get("load") instanceof Number n)) return;
        double load = n.doubleValue();
        if (load <= 0) return;
        int minX = ((Number) c.get("minX")).intValue(), minY = ((Number) c.get("minY")).intValue();
        int minZ = ((Number) c.get("minZ")).intValue(), maxX = ((Number) c.get("maxX")).intValue();
        int maxY = ((Number) c.get("maxY")).intValue(), maxZ = ((Number) c.get("maxZ")).intValue();
        Predicate<Block> linkMatch = c.get("linkMatch") instanceof Predicate<?> p ? (Predicate<Block>) p : null;
        Location best = hostedPayer(world, linkMatch); // a generator inside the consumer's own block comes first
        if (best == null) best = payer(world, minX, minY, minZ, maxX, maxY, maxZ, linkMatch);
        if (best != null) out.merge(best, load, Double::sum);
    }

    /**
     * The running generator that pays for something in this box: one wired to a block matching linkMatch
     * first, otherwise the one with the most energy. Null if no running generator covers the box.
     */
    private Location payer(World world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                           Predicate<Block> linkMatch) {
        Location best = null;
        boolean bestWired = false;
        int bestEnergy = -1;
        for (Map.Entry<Location, State> e : generators.entrySet()) {
            Location loc = e.getKey();
            State s = e.getValue();
            if (!world.equals(loc.getWorld()) || !running(loc, s)) continue;
            if (!covers(loc, s.radius(), minX, minY, minZ, maxX, maxY, maxZ)) continue;
            boolean wired = false;
            if (linkMatch != null) {
                for (BlockPos p : s.links()) {
                    if (world.isChunkLoaded(p.x() >> 4, p.z() >> 4)
                            && linkMatch.test(world.getBlockAt(p.x(), p.y(), p.z()))) {
                        wired = true;
                        break;
                    }
                }
            }
            int energy = reachableEnergy(loc, s);
            if (best == null || (wired && !bestWired) || (wired == bestWired && energy > bestEnergy)) {
                best = loc;
                bestWired = wired;
                bestEnergy = energy;
            }
        }
        return best;
    }

    /** Energy of the generator that would pay for something in this box (-1 = no running generator covers it). */
    public int availableEnergy(World world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                               Predicate<Block> linkMatch) {
        if (world == null) return -1;
        Location host = hostedPayer(world, linkMatch);
        Location loc = payer(world, minX, minY, minZ, maxX, maxY, maxZ, linkMatch);
        int inside = host == null ? -1 : hostedEnergy(host);
        if (loc == null) return inside;
        // a small generator can't do long jumps
        return Math.max(inside, Math.min(reachableEnergy(loc, generators.get(loc)), jumpLimit(loc)));
    }

    /**
     * Takes a one-time amount of energy (The Gate: dialing) from the generator that pays for this box.
     * False - and nothing taken - if no running generator covers it or it hasn't got that much.
     */
    public boolean drawEnergy(World world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                              int amount, Predicate<Block> linkMatch) {
        if (world == null) return false;
        // the generator inside the consumer's own block first; if it can't pay all of it, one that covers it
        Location host = hostedPayer(world, linkMatch);
        if (host != null && hostedEnergy(host) >= amount) {
            if (amount > 0) takeEnergy(host, amount);
            dirty = true;
            return true;
        }
        Location loc = payer(world, minX, minY, minZ, maxX, maxY, maxZ, linkMatch);
        if (loc == null) return false;
        if (amount <= 0) return true;
        if (amount > jumpLimit(loc)) return false; // too much for this generator's tier in one go
        // the payer first, then the other generators on its transformer - in one-at-a-time mode the
        // generator whose turn it is goes first, so the waiting ones keep their crystals
        List<Location> from = new ArrayList<>();
        if (!sequentialMember(loc)) from.add(loc);
        for (Location other : suppliers(loc)) {
            if (!from.contains(other)) from.add(other);
        }
        if (!from.contains(loc)) from.add(loc);
        int total = 0;
        for (Location l : from) {
            total += effectiveEnergy(generators.get(l));
        }
        if (total < amount) return false;
        int need = amount;
        for (Location l : from) {
            if (need <= 0) break;
            need -= takeEnergy(l, need);
        }
        dirty = true;
        return true;
    }

    /**
     * Delivers up to this much energy from one generator (its burning item, then its tank). A ZPM burns less
     * fuel for it. Returns how much energy was delivered.
     */
    private int takeEnergy(Location loc, int amount) {
        State s = hosted.containsKey(loc) ? hosted.get(loc) : generators.get(loc);
        if (s == null) return 0;
        double mult = burnMultiplier(s);
        int raw = (int) Math.ceil(amount * mult);
        int burned = burnRaw(loc, raw);
        return burned >= raw ? amount : (int) Math.floor(burned / mult);
    }

    /** Burns up to this much fuel from one generator. Returns how much. */
    private int burnRaw(Location loc, int amount) {
        Map<Location, State> home = hosted.containsKey(loc) ? hosted : generators;
        State s = home.get(loc);
        if (s == null) return 0;
        int need = amount;
        int buffer = s.fuel();
        while (need > 0) {
            if (buffer <= 0) buffer = consumeOne(s.id());
            if (buffer <= 0) break;
            int take = Math.min(need, buffer);
            buffer -= take;
            need -= take;
        }
        home.put(loc, s.withFuel(buffer));
        addWear(loc, s, amount - need);
        return amount - need;
    }

    // ---------- external contraptions (other plugins) ----------
    /** Lets another plugin make its own blocks linkable (continuous links + controls). Replaces an earlier registration with the same name. */
    public void registerExternal(String name, Predicate<Block> isTarget, BiPredicate<Player, Block> mayLink,
                                 BiConsumer<Block, Boolean> apply) {
        registerExternal(name, isTarget, mayLink, apply, false);
    }

    /** Same, and startsOff: without controls the block stays off until switched on by hand (see External). */
    public void registerExternal(String name, Predicate<Block> isTarget, BiPredicate<Player, Block> mayLink,
                                 BiConsumer<Block, Boolean> apply, boolean startsOff) {
        externals.removeIf(x -> x.name().equals(name));
        externals.add(new External(name, isTarget, mayLink, apply, startsOff));
        plugin.getLogger().info(name + " registered its blocks as linkable contraptions.");
    }

    /** Is the block at this position a "starts off" contraption (only checked while its chunk is loaded)? */
    private boolean startsOff(World w, BlockPos p) {
        if (externals.isEmpty() || !w.isChunkLoaded(p.x() >> 4, p.z() >> 4)) return false;
        External x = externalFor(w.getBlockAt(p.x(), p.y(), p.z()));
        return x != null && x.startsOff();
    }

    private External externalFor(Block b) {
        for (External x : externals) {
            try {
                if (x.isTarget().test(b)) return x;
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "Linkable block check from " + x.name() + " failed", ex);
            }
        }
        return null;
    }

    /** True if the block belongs to another plugin (force field lectern, beacon...). */
    public boolean isExternal(Block b) {
        return !externals.isEmpty() && externalFor(b) != null;
    }

    /** True if this player may link that other-plugin block (e.g. only the owner of a force field). */
    public boolean mayLinkExternal(Player p, Block b) {
        External x = externalFor(b);
        if (x == null) return true;
        try {
            return x.mayLink().test(p, b);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Link permission check from " + x.name() + " failed", ex);
            return false;
        }
    }

    /** Names of the plugins with linkable blocks (for help messages). */
    public List<String> externalNames() {
        return externals.stream().map(External::name).toList();
    }

    private void applyExternal(External x, Block b, boolean on) {
        try {
            x.apply().accept(b, on);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Switching a " + x.name() + " block failed", ex);
        }
    }

    // ---------- linking ----------
    /** Pistons get real power from a hidden redstone block; dispensers, droppers and crafters only make sense with pulses. */
    private static boolean isPowerKind(Material m) {
        return m == Material.PISTON || m == Material.STICKY_PISTON || m == Material.CRAFTER
                || m == Material.DISPENSER || m == Material.DROPPER;
    }

    /** pulse = true: pulse links. false: continuous links (kept powered). */
    public boolean isLinkable(Block b, boolean pulse) {
        Material m = b.getType();
        if (stationOf(b) != null) return false; // a station's piston is no contraption
        if (m == Material.PISTON || m == Material.STICKY_PISTON) return true;
        if (pulse && (m == Material.CRAFTER || m == Material.DISPENSER || m == Material.DROPPER)) return true;
        if (!pulse && isExternal(b)) return true; // other plugins' blocks are continuous only
        BlockData d = b.getBlockData();
        return d instanceof Door || d instanceof TrapDoor
                || (isLight(m) && d instanceof Lightable)
                || (isRail(m) && d instanceof Powerable)
                || (m == Material.LEVER && d instanceof Powerable);
    }

    /** Redstone lamp or any copper bulb. */
    private static boolean isLight(Material m) {
        return m == Material.REDSTONE_LAMP || m.name().endsWith("COPPER_BULB");
    }

    /** Powered rail or activator rail. */
    private static boolean isRail(Material m) {
        return m == Material.POWERED_RAIL || m == Material.ACTIVATOR_RAIL;
    }

    /** Both halves of a door count as the bottom half, and a piston head counts as its piston. */
    public Block normalize(Block b) {
        if (b.getBlockData() instanceof Door d && d.getHalf() == Bisected.Half.TOP) {
            return b.getRelative(BlockFace.DOWN);
        }
        if (b.getType() == Material.PISTON_HEAD && b.getBlockData() instanceof Directional dir) {
            return b.getRelative(dir.getFacing().getOppositeFace());
        }
        return b;
    }

    public boolean inZone(Block gen, int radius, Block target) {
        return gen.getWorld().equals(target.getWorld()) && inZone(gen, radius, BlockPos.of(target));
    }

    private boolean inZone(Block gen, int radius, BlockPos p) {
        return Math.abs(p.x() - gen.getX()) <= radius
                && Math.abs(p.y() - gen.getY()) <= radius
                && Math.abs(p.z() - gen.getZ()) <= radius;
    }

    /** Every generator and transformer block and its skin id, for Aetherius Core's block skins. */
    public Map<Location, String> blockSkins() {
        Map<Location, String> out = new HashMap<>();
        for (Map.Entry<Location, State> e : generators.entrySet()) {
            Location l = e.getKey();
            // the running texture while it's on with energy left, the off texture otherwise
            String on = running(l, e.getValue()) ? "_on" : "";
            if (!isZpm(e.getValue())) {
                Tier tier = tierOf(e.getValue());
                if (tier == Tier.MK2) out.put(l.clone(), "generator_mk2" + on);
                else if (tier == Tier.MK1) out.put(l.clone(), "generator" + on);
                else out.put(l.clone(), "generator_prototype" + on); // (without the skin: its copper stage)
                continue;
            }
            if (l.getWorld() == null || !l.isChunkLoaded()) continue;
            Block piston = l.getBlock(); // the station: one piston, or base + head while extended
            if (isLiftPiston(piston, true)) {
                out.put(l.clone(), "zpm_piston_base");
                out.put(piston.getRelative(BlockFace.UP).getLocation(), "zpm_piston_head");
            } else if (isLiftPiston(piston, false)) {
                out.put(l.clone(), "zpm_piston");
            }
        }
        for (Map.Entry<Location, Integer> e : zpms.entrySet()) {
            Location st = stationUnder(e.getKey());
            State s = st == null ? null : generators.get(st);
            int charge = s != null ? s.fuel() : e.getValue();
            out.put(e.getKey().clone(), charge <= 0 ? "zpm_depleted"
                    : s != null && running(st, s) ? "zpm_station_on" : "zpm_station");
        }
        for (Location l : transformers.keySet()) out.put(l.clone(), "transformer");
        return out;
    }

    /**
     * Public hook for other plugins (used by Energy Force Field): true if at least one generator that is
     * running (switched on, with fuel left, in a loaded chunk) has a zone that overlaps the given box.
     */
    public boolean powersArea(World world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        if (world == null) return false;
        for (Map.Entry<Location, State> e : generators.entrySet()) {
            Location loc = e.getKey();
            State s = e.getValue();
            if (!world.equals(loc.getWorld()) || !running(loc, s)) continue;
            int r = s.radius();
            if (loc.getBlockX() + r >= minX && loc.getBlockX() - r <= maxX
                    && loc.getBlockY() + r >= minY && loc.getBlockY() - r <= maxY
                    && loc.getBlockZ() + r >= minZ && loc.getBlockZ() - r <= maxZ) {
                return true;
            }
        }
        return false;
    }

    /**
     * Public hook for other plugins' menus (Energy Force Field's generator info slot): every generator that
     * either has a continuous link matching linkMatch (may be null) or whose zone overlaps the box. Plain
     * maps so callers don't need this plugin's classes. Wired ones first, then running ones.
     * Keys: id, x, y, z, radius, active, fuelSeconds, linked, covers, and for wired ones controls + switchOn.
     */
    public List<Map<String, Object>> describeGenerators(World world, int minX, int minY, int minZ,
                                                        int maxX, int maxY, int maxZ, Predicate<Block> linkMatch) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (world == null) return out;
        for (Map.Entry<Location, State> e : generators.entrySet()) {
            Location loc = e.getKey();
            State s = e.getValue();
            if (!world.equals(loc.getWorld())) continue;
            BlockPos linkedPos = null;
            if (linkMatch != null) {
                for (BlockPos p : s.links()) {
                    if (!world.isChunkLoaded(p.x() >> 4, p.z() >> 4)) continue;
                    try {
                        if (linkMatch.test(world.getBlockAt(p.x(), p.y(), p.z()))) {
                            linkedPos = p;
                            break;
                        }
                    } catch (RuntimeException ex) {
                        plugin.getLogger().log(Level.WARNING, "Link match check failed", ex);
                    }
                }
            }
            int r = s.radius();
            boolean covers = loc.getBlockX() + r >= minX && loc.getBlockX() - r <= maxX
                    && loc.getBlockY() + r >= minY && loc.getBlockY() - r <= maxY
                    && loc.getBlockZ() + r >= minZ && loc.getBlockZ() - r <= maxZ;
            if (linkedPos == null && !covers) continue;
            Map<String, Object> m = new HashMap<>();
            m.put("id", s.id());
            m.put("x", loc.getBlockX());
            m.put("y", loc.getBlockY());
            m.put("z", loc.getBlockZ());
            m.put("radius", r);
            m.put("active", s.active());
            m.put("fuelSeconds", s.fuel() + tankSeconds(s.id()));
            m.put("load", load(s));
            m.put("secondsLeft", secondsLeft(s));
            m.put("linked", linkedPos != null);
            m.put("covers", covers);
            if (linkedPos != null) {
                Set<BlockPos> controls = s.gates().get(linkedPos);
                m.put("controls", controls == null ? 0 : controls.size());
                m.put("switchOn", gateOpen(world, s, linkedPos));
            }
            out.add(m);
        }
        out.sort((a, b) -> {
            int c = Boolean.compare((Boolean) b.get("linked"), (Boolean) a.get("linked"));
            if (c != 0) return c;
            c = Boolean.compare((Boolean) b.get("active"), (Boolean) a.get("active"));
            return c != 0 ? c : Integer.compare((Integer) a.get("id"), (Integer) b.get("id"));
        });
        return out;
    }

    public boolean isLinked(Block gen, Block target, boolean pulse) {
        State st = read(gen);
        return (pulse ? st.pulseLinks() : st.links()).contains(BlockPos.of(target));
    }

    /** Links the target, or unlinks it if it was already linked. Returns true if it is now linked. */
    public boolean toggleLink(Block gen, Block target, boolean pulse) {
        State s = read(gen);
        World w = gen.getWorld();
        BlockPos pos = BlockPos.of(target);
        Set<BlockPos> set = new HashSet<>(pulse ? s.pulseLinks() : s.links());
        Map<BlockPos, Set<BlockPos>> gates = s.gates();
        boolean linked;
        if (set.remove(pos)) {
            linked = false;
            Map<BlockPos, Set<BlockPos>> g = new HashMap<>(gates); // its controls go with it
            g.remove(pos);
            gates = g;
            toggled.remove(new Location(w, pos.x(), pos.y(), pos.z()));
            manualOff.remove(new Location(w, pos.x(), pos.y(), pos.z()));
            if (manualOn.remove(new Location(w, pos.x(), pos.y(), pos.z()))) dirty = true;
        } else {
            set.add(pos);
            linked = true;
        }
        State ns = (pulse ? s.withPulseLinks(set) : s.withLinks(set)).withGates(gates);
        write(gen, ns);
        if (!pulse) {
            if (linked) applyTarget(w, ns, pos, false); else releaseTarget(w, pos);
        }
        return linked;
    }

    /** Forgets links whose block is no longer the right kind of block (only checks loaded chunks). */
    public State pruneStale(Block gen) {
        State s = read(gen);
        World w = gen.getWorld();
        Set<BlockPos> keep = pruned(w, s.links(), false);
        Set<BlockPos> keepPulse = pruned(w, s.pulseLinks(), true);
        Map<BlockPos, Set<BlockPos>> gates = filterGates(s.gates(), keep, keepPulse,
                c -> !w.isChunkLoaded(c.x() >> 4, c.z() >> 4) || isControl(w.getBlockAt(c.x(), c.y(), c.z())));
        if (keep.size() == s.links().size() && keepPulse.size() == s.pulseLinks().size() && gates.equals(s.gates())) {
            return s;
        }
        for (BlockPos pos : s.links()) {
            if (!keep.contains(pos)) releaseTarget(w, pos);
        }
        State ns = s.withLinks(keep).withPulseLinks(keepPulse).withGates(gates);
        write(gen, ns);
        applyLinks(w, ns, false);
        return ns;
    }

    private Set<BlockPos> pruned(World w, Set<BlockPos> src, boolean pulse) {
        Set<BlockPos> keep = new HashSet<>();
        for (BlockPos pos : src) {
            if (!w.isChunkLoaded(pos.x() >> 4, pos.z() >> 4)
                    || isLinkable(w.getBlockAt(pos.x(), pos.y(), pos.z()), pulse)) {
                keep.add(pos);
            }
        }
        return keep;
    }

    // ---------- controls (plates, buttons, levers) that switch one contraption ----------
    /** A lever, button, observer or pressure plate. */
    public boolean isControl(Block b) {
        Material m = b.getType();
        return m == Material.LEVER || m == Material.OBSERVER || Tag.BUTTONS.isTagged(m) || Tag.PRESSURE_PLATES.isTagged(m);
    }

    /** A control that isn't already used as a link of this generator (a linked lever is the generator's own switch). */
    public boolean isControlCandidate(Block gen, Block b) {
        if (!isControl(b)) return false;
        State s = read(gen);
        BlockPos pos = BlockPos.of(b);
        return !s.links().contains(pos) && !s.pulseLinks().contains(pos);
    }

    /** A contraption of this generator that can be given controls. */
    public boolean isGateTarget(Block gen, Block b) {
        State s = read(gen);
        BlockPos pos = BlockPos.of(b);
        if (b.getType() == Material.LEVER) return s.pulseLinks().contains(pos);
        return s.links().contains(pos) || s.pulseLinks().contains(pos);
    }

    public boolean isUsedAsControl(Block gen, Block b) {
        BlockPos pos = BlockPos.of(b);
        for (Set<BlockPos> set : read(gen).gates().values()) {
            if (set.contains(pos)) return true;
        }
        return false;
    }

    public int controlCount(State s) {
        return (int) s.gates().values().stream().flatMap(Set::stream).distinct().count();
    }

    private int countControlled(State s, BlockPos control) {
        int n = 0;
        for (Set<BlockPos> set : s.gates().values()) {
            if (set.contains(control)) n++;
        }
        return n;
    }

    /** Links the control to the contraption, or unlinks it. Returns true if it is now linked. */
    public boolean toggleControl(Block gen, Block control, Block target) {
        State s = read(gen);
        BlockPos cp = BlockPos.of(control);
        BlockPos tp = BlockPos.of(target);
        Map<BlockPos, Set<BlockPos>> gates = new HashMap<>(s.gates());
        Set<BlockPos> set = new HashSet<>(gates.getOrDefault(tp, Set.of()));
        boolean hadControls = !set.isEmpty();
        boolean linked = !set.remove(cp);
        if (linked) set.add(cp);
        if (set.isEmpty()) gates.remove(tp); else gates.put(tp, set);
        if (!hadControls || set.isEmpty()) { // fresh start: toggled off
            toggled.remove(new Location(gen.getWorld(), tp.x(), tp.y(), tp.z()));
            manualOff.remove(new Location(gen.getWorld(), tp.x(), tp.y(), tp.z()));
            if (manualOn.remove(new Location(gen.getWorld(), tp.x(), tp.y(), tp.z()))) dirty = true;
        }
        State ns = s.withGates(gates);
        write(gen, ns);
        if (ns.links().contains(tp)) applyTarget(gen.getWorld(), ns, tp, false); // take effect right away
        return linked;
    }

    /** How many contraptions of this generator the control switches. */
    public int controlledCount(Block gen, Block control) {
        return countControlled(read(gen), BlockPos.of(control));
    }

    /**
     * Daisy chain: links "to" to every contraption that "from" already switches (a copy - later changes to
     * "from" don't carry over). Returns how many new links were made.
     */
    public int chainControl(Block gen, Block from, Block to) {
        State s = read(gen);
        BlockPos fp = BlockPos.of(from);
        BlockPos tp = BlockPos.of(to);
        Map<BlockPos, Set<BlockPos>> gates = new HashMap<>(s.gates());
        List<BlockPos> changed = new ArrayList<>();
        for (Map.Entry<BlockPos, Set<BlockPos>> e : s.gates().entrySet()) {
            if (!e.getValue().contains(fp) || e.getValue().contains(tp)) continue;
            Set<BlockPos> set = new HashSet<>(e.getValue());
            set.add(tp);
            gates.put(e.getKey(), set);
            changed.add(e.getKey());
        }
        if (changed.isEmpty()) return 0;
        State ns = s.withGates(gates);
        write(gen, ns);
        for (BlockPos c : changed) {
            if (ns.links().contains(c)) applyTarget(gen.getWorld(), ns, c, false); // e.g. a lever that's already on
        }
        return changed.size();
    }

    /**
     * Another plugin's block (a force field lectern/beacon) was switched by hand: move its controls so they
     * match - levers flip (which also switches anything else on those levers), a button/observer latch is
     * set, and a contraption without controls remembers it was switched off. Then the block is re-applied.
     * Returns true if every generator linking it now has it in the wanted state (false if e.g. the generator
     * is off and "on" was asked, a pressure plate is held down, or nothing links it).
     */
    public boolean requestExternalState(Block target, boolean on) {
        World w = target.getWorld();
        BlockPos pos = BlockPos.of(target);
        Location tl = new Location(w, pos.x(), pos.y(), pos.z());
        boolean found = false;
        boolean ok = true;
        for (Map.Entry<Location, State> en : new ArrayList<>(generators.entrySet())) {
            if (!w.equals(en.getKey().getWorld())) continue;
            State s = en.getValue();
            if (!s.links().contains(pos)) continue;
            found = true;
            if (on && (!s.active() || !hasEnergy(en.getKey(), s))) { // no power to switch it on with
                ok = false;
                continue;
            }
            Set<BlockPos> controls = s.gates().get(pos);
            if (controls == null || controls.isEmpty()) {
                if (startsOff(w, pos)) {
                    if (on ? manualOn.add(tl) : manualOn.remove(tl)) dirty = true;
                } else if (on) manualOff.remove(tl); else manualOff.add(tl);
            } else {
                List<Block> levers = new ArrayList<>();
                for (BlockPos c : controls) {
                    if (!w.isChunkLoaded(c.x() >> 4, c.z() >> 4)) continue;
                    Block cb = w.getBlockAt(c.x(), c.y(), c.z());
                    if (cb.getType() == Material.LEVER) levers.add(cb);
                }
                if (on) {
                    if (levers.isEmpty()) toggled.add(tl); // buttons/observers: latch it on
                    for (Block l : levers) setLeverPowered(l, true);
                } else {
                    toggled.remove(tl);
                    for (Block l : levers) setLeverPowered(l, false);
                }
                for (Block l : levers) reconcileControl(l); // other contraptions on the same levers follow
            }
            applyTarget(w, s, pos, false);
            boolean nowOn = s.active() && gateOpen(w, s, pos);
            if (nowOn != on) ok = false;
        }
        return found && ok;
    }

    private Map<BlockPos, Set<BlockPos>> filterGates(Map<BlockPos, Set<BlockPos>> gates, Set<BlockPos> links,
                                                     Set<BlockPos> pulseLinks, Predicate<BlockPos> controlOk) {
        Map<BlockPos, Set<BlockPos>> out = new HashMap<>();
        for (Map.Entry<BlockPos, Set<BlockPos>> e : gates.entrySet()) {
            if (!links.contains(e.getKey()) && !pulseLinks.contains(e.getKey())) continue;
            Set<BlockPos> keep = new HashSet<>();
            for (BlockPos c : e.getValue()) {
                if (controlOk.test(c)) keep.add(c);
            }
            if (!keep.isEmpty()) out.put(e.getKey(), keep);
        }
        return out;
    }

    // ---------- control panels ----------
    /** Control panel switches that own a contraption: true/false = that switch's state, null = no panel owns it. */
    private BiFunction<World, BlockPos, Boolean> panelGate = (w, p) -> null;

    public void setPanelGate(BiFunction<World, BlockPos, Boolean> gate) {
        this.panelGate = gate == null ? (w, p) -> null : gate;
    }

    /** The generator that has this block as a continuous link (null if none). */
    public Block generatorLinking(Block target) {
        return findGeneratorLinking(normalize(target));
    }

    /** Puts a contraption in the state its generators and controls want right now (after a panel switch flips). */
    public void reapply(Block target) {
        World w = target.getWorld();
        BlockPos pos = BlockPos.of(normalize(target));
        for (Map.Entry<Location, State> en : generators.entrySet()) {
            if (w.equals(en.getKey().getWorld()) && en.getValue().links().contains(pos)) applyTarget(w, en.getValue(), pos, false);
        }
    }

    /** True if the generator is switched on and has energy (its chunk loaded). */
    public boolean isRunning(Location gen) {
        State s = generators.get(gen);
        return s != null && running(gen, s);
    }

    /** The generators on a transformer, as blocks (only those that still exist). */
    public List<Location> membersOf(Location transformer) {
        Transformer t = transformers.get(transformer);
        List<Location> out = new ArrayList<>();
        if (t == null) return out;
        for (int id : t.members()) {
            Location l = locationOf(id);
            if (l != null) out.add(l);
        }
        return out;
    }

    private boolean gateOpen(World w, State s, BlockPos target) {
        Boolean panel = panelGate.apply(w, target);
        if (panel != null) return panel; // a control panel switch owns it
        Set<BlockPos> controls = s.gates().get(target);
        if (controls == null || controls.isEmpty()) {
            Location tl = new Location(w, target.x(), target.y(), target.z());
            // "starts off" (The Gate's iris): only on once switched on by hand
            if (startsOff(w, target)) return manualOn.contains(tl);
            // no controls: runs with the generator (unless switched off by hand)
            return !manualOff.contains(tl);
        }
        if (toggled.contains(new Location(w, target.x(), target.y(), target.z()))) return true; // toggled on by a button/observer
        for (BlockPos c : controls) {
            if (controlOn(w, c)) return true;
        }
        return false;
    }

    private boolean controlOn(World w, BlockPos c) {
        if (!w.isChunkLoaded(c.x() >> 4, c.z() >> 4)) return false;
        Block b = w.getBlockAt(c.x(), c.y(), c.z());
        if (Tag.BUTTONS.isTagged(b.getType()) || b.getType() == Material.OBSERVER) return false; // these toggle the contraption instead
        BlockData d = b.getBlockData();
        if (d instanceof AnaloguePowerable a) return a.getPower() > 0; // weighted pressure plates
        if (d instanceof Powerable p) return p.isPowered();
        return false;
    }

    private boolean isControlLinked(Block control) {
        BlockPos cp = BlockPos.of(control);
        for (Map.Entry<Location, State> en : generators.entrySet()) {
            Location gl = en.getKey();
            if (gl.getWorld() == null || !gl.getWorld().equals(control.getWorld())) continue;
            for (Set<BlockPos> set : en.getValue().gates().values()) {
                if (set.contains(cp)) return true;
            }
        }
        return false;
    }

    /** A lever or plate changed: one tick later (once the block has its new state) update what it controls. */
    public void controlChangedLater(Block control) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (isControlLinked(control)) reconcileControl(control);
        });
    }

    /** A button was pressed: buttons toggle their contraptions on and off. */
    public void buttonPressed(Block button) {
        if (!Tag.BUTTONS.isTagged(button.getType())) return;
        if (button.getBlockData() instanceof Powerable p && p.isPowered()) return; // still pressed, vanilla ignores it
        if (!isControlLinked(button)) return;
        toggleLatch(button);
    }

    /** An observer fired its pulse: observers toggle their contraptions like buttons do. */
    public void observerPulsed(Block observer) {
        if (observer.getType() != Material.OBSERVER) return;
        // an observer that only saw one of our own changes (a door we just opened...) must not toggle anything
        if (observer.getBlockData() instanceof Directional dir && recentlyChanged(observer.getRelative(dir.getFacing()))) return;
        // one tick later, so we don't change blocks in the middle of the redstone event
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (observer.getType() == Material.OBSERVER && isControlLinked(observer)) toggleLatch(observer);
        });
    }

    /** A button/observer fired: flip the on/off state of every contraption it controls (shared by all its buttons). */
    private void toggleLatch(Block control) {
        BlockPos cp = BlockPos.of(control);
        for (Map.Entry<Location, State> en : generators.entrySet()) {
            World w = en.getKey().getWorld();
            if (w == null || !w.equals(control.getWorld())) continue;
            State s = en.getValue();
            for (Map.Entry<BlockPos, Set<BlockPos>> g : s.gates().entrySet()) {
                if (!g.getValue().contains(cp)) continue;
                BlockPos t = g.getKey();
                Location tl = new Location(w, t.x(), t.y(), t.z());
                if (!toggled.remove(tl)) toggled.add(tl);
                if (s.links().contains(t)) applyTarget(w, s, t, false);
            }
        }
    }

    private void reconcileControl(Block control) {
        BlockPos cp = BlockPos.of(control);
        for (Map.Entry<Location, State> en : generators.entrySet()) {
            World w = en.getKey().getWorld();
            if (w == null || !w.equals(control.getWorld())) continue;
            State s = en.getValue();
            for (Map.Entry<BlockPos, Set<BlockPos>> g : s.gates().entrySet()) {
                if (g.getValue().contains(cp) && s.links().contains(g.getKey())) {
                    applyTarget(w, s, g.getKey(), false);
                }
            }
        }
    }

    // ---------- levers that switch the generator ----------
    /** The block a lever is attached to (null if it isn't a normal lever). */
    private Block attachedBlock(Block lever) {
        BlockData d = lever.getBlockData();
        if (!(d instanceof FaceAttachable fa)) return null;
        if (!(d instanceof Directional dir)) return null;
        return switch (fa.getAttachedFace()) {
            case FLOOR -> lever.getRelative(BlockFace.DOWN);
            case CEILING -> lever.getRelative(BlockFace.UP);
            default -> lever.getRelative(dir.getFacing().getOppositeFace());
        };
    }

    private void setLeverPowered(Block lever, boolean on) {
        if (lever.getBlockData() instanceof Powerable pw && pw.isPowered() != on) {
            pw.setPowered(on);
            lever.setBlockData(pw, true);
            markChange(lever);
        }
    }

    /** Keeps levers attached to the generator in line with its on/off state. */
    private void syncLevers(Block gen, boolean active) {
        BlockFace[] faces = {BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST};
        for (BlockFace face : faces) {
            Block n = gen.getRelative(face);
            if (n.getType() != Material.LEVER) continue;
            Block att = attachedBlock(n);
            if (att == null || !att.equals(gen)) continue;
            setLeverPowered(n, active);
        }
    }

    /** The generator that has this lever in its continuous links (null if none). */
    private Block findGeneratorLinking(Block lever) {
        BlockPos pos = BlockPos.of(lever);
        for (Map.Entry<Location, State> en : generators.entrySet()) {
            Location loc = en.getKey();
            if (loc.getWorld() == null || !loc.getWorld().equals(lever.getWorld())) continue;
            if (en.getValue().links().contains(pos)) return loc.getBlock();
        }
        return null;
    }

    /** A player flipped a lever: one tick later (after vanilla toggled it), copy its state to the generator. */
    public void syncFromLeverLater(Player p, Block lever) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (lever.getType() != Material.LEVER) return;
            Block gen = attachedBlock(lever);
            if (gen == null || !isGenerator(gen)) gen = findGeneratorLinking(lever);
            if (gen == null) return;
            boolean wantOn = lever.getBlockData() instanceof Powerable pw && pw.isPowered();
            State s = read(gen);
            if (wantOn == s.active()) return;
            if (wantOn && !hasEnergy(gen.getLocation(), s)) {
                setLeverPowered(lever, false);
                p.sendActionBar(Component.text(noFuelMessage(s), NamedTextColor.RED));
                return;
            }
            setActive(gen, wantOn);
        });
    }

    // ---------- edit mode ----------
    public void startEditing(Player p, Block gen, Mode mode) {
        transformerLinking.remove(p.getUniqueId());
        editing.put(p.getUniqueId(), new Edit(gen.getLocation(), mode));
        pruneStale(gen);
        refreshLabels(p, gen);
    }

    public void stopEditing(Player p) {
        editing.remove(p.getUniqueId());
        transformerLinking.remove(p.getUniqueId());
        removeLabels(p.getUniqueId());
    }

    public Edit editSession(Player p) { return editing.get(p.getUniqueId()); }

    public boolean isEditing(Player p) {
        return editing.containsKey(p.getUniqueId()) || transformerLinking.containsKey(p.getUniqueId());
    }

    /** The blocks that get a label / sparkles in the current edit mode. */
    private Set<BlockPos> shownSet(World w, State s, Edit e) {
        if (e.mode() == Mode.CONTINUOUS) return s.links();
        if (e.mode() == Mode.PULSE) return s.pulseLinks();
        Set<BlockPos> all = new HashSet<>();
        for (BlockPos pos : s.links()) {
            // levers in the continuous links are the generator's own switches, not contraptions
            if (w.isChunkLoaded(pos.x() >> 4, pos.z() >> 4)
                    && w.getBlockAt(pos.x(), pos.y(), pos.z()).getType() == Material.LEVER) continue;
            all.add(pos);
        }
        all.addAll(s.pulseLinks());
        for (Set<BlockPos> set : s.gates().values()) all.addAll(set);
        if (e.selected() != null) all.add(e.selected());
        return all;
    }

    // ---------- labels (TextDisplay entities, visible only to the editing player) ----------
    public void refreshLabels(Player p, Block gen) {
        removeLabels(p.getUniqueId());
        Edit edit = editing.get(p.getUniqueId());
        if (edit == null) return;
        State s = read(gen);
        World w = gen.getWorld();
        Mode mode = edit.mode();
        Set<BlockPos> shown = shownSet(w, s, edit);

        String second;
        if (mode == Mode.CONTROL) second = controlCount(s) + " controls linked";
        else second = shown.size() + (mode == Mode.PULSE ? " pulse" : " continuous") + " linked";

        List<TextDisplay> list = new ArrayList<>();
        list.add(spawnLabel(p, w, gen.getX() + 0.5, gen.getY() + 1.6, gen.getZ() + 0.5,
                Component.text("Generator #" + s.id(), NamedTextColor.GOLD)
                        .append(Component.newline())
                        .append(Component.text(second, NamedTextColor.GRAY))));

        for (BlockPos pos : shown) {
            if (!w.isChunkLoaded(pos.x() >> 4, pos.z() >> 4)) continue;
            Block b = w.getBlockAt(pos.x(), pos.y(), pos.z());
            double y = pos.y() + (b.getBlockData() instanceof Door ? 2.3 : 1.3);
            Component label;
            if (mode == Mode.CONTROL) {
                boolean sel = pos.equals(edit.selected());
                boolean asControl = isControl(b) && !s.links().contains(pos) && !s.pulseLinks().contains(pos);
                if (asControl) {
                    label = Component.text((sel ? "> " : "") + "Control (" + countControlled(s, pos) + " linked)",
                            sel ? NamedTextColor.WHITE : NamedTextColor.LIGHT_PURPLE);
                } else {
                    int n = s.gates().getOrDefault(pos, Set.of()).size();
                    label = Component.text((sel ? "> " : "") + "Contraption" + (n > 0 ? " (" + n + " controls)" : ""),
                            sel ? NamedTextColor.WHITE : NamedTextColor.GOLD);
                }
            } else if (mode == Mode.PULSE) {
                label = Component.text("Pulse link: Generator #" + s.id(), NamedTextColor.AQUA);
            } else {
                label = Component.text((b.getType() == Material.LEVER ? "Switch for Generator #" : "Linked to Generator #")
                        + s.id(), NamedTextColor.GREEN);
            }
            list.add(spawnLabel(p, w, pos.x() + 0.5, y, pos.z() + 0.5, label));
        }
        labels.put(p.getUniqueId(), list);
    }

    TextDisplay spawnLabel(Player viewer, World w, double x, double y, double z, Component text) {
        TextDisplay td = w.spawn(new Location(w, x, y, z), TextDisplay.class, d -> {
            d.setVisibleByDefault(false); // nobody sees it until we show it to the editing player
            d.setPersistent(false);
            d.text(text);
            d.setBillboard(Display.Billboard.CENTER);
            d.setSeeThrough(true);
            d.setShadowed(true);
            d.setBrightness(new Display.Brightness(15, 15));
        });
        viewer.showEntity(plugin, td);
        return td;
    }

    private void removeLabels(UUID id) {
        List<TextDisplay> list = labels.remove(id);
        if (list == null) return;
        for (TextDisplay td : list) td.remove();
    }

    /** Called when the plugin is disabled. */
    public void shutdown() {
        for (UUID id : new ArrayList<>(labels.keySet())) removeLabels(id);
        for (Location l : new ArrayList<>(pulseBlocks)) clearPulse(l);
        for (Location l : new ArrayList<>(activePulses)) endPulse(l);
        save();
    }

    // ---------- applying power to continuous links ----------
    private void applyLinks(World w, State s, boolean lampsOnly) {
        for (BlockPos pos : s.links()) applyTarget(w, s, pos, lampsOnly);
    }

    /** Puts one continuous-linked block into the state it should have right now (generator on and its controls on). */
    private void applyTarget(World w, State s, BlockPos pos, boolean lampsOnly) {
        if (!w.isChunkLoaded(pos.x() >> 4, pos.z() >> 4)) return;
        Block b = w.getBlockAt(pos.x(), pos.y(), pos.z());
        External ext = externals.isEmpty() ? null : externalFor(b);
        if (ext != null) { // re-applied every second like lamps, so the other plugin always matches
            applyExternal(ext, b, s.active() && gateOpen(w, s, pos));
            return;
        }
        Material m = b.getType();
        if (isPowerKind(m)) {
            setPowerSpot(w, pos, s.active() && gateOpen(w, s, pos));
            return;
        }
        if (contSpots.containsKey(b.getLocation())) setPowerSpot(w, pos, false); // the piston is gone: clean up
        boolean on = s.active() && (m == Material.LEVER || gateOpen(w, s, pos));
        applyTo(b, on, lampsOnly);
    }

    /** Switches a continuous-linked block off (when it is unlinked or the generator goes away). */
    private void releaseTarget(World w, BlockPos pos) {
        if (!w.isChunkLoaded(pos.x() >> 4, pos.z() >> 4)) return;
        Block b = w.getBlockAt(pos.x(), pos.y(), pos.z());
        External ext = externals.isEmpty() ? null : externalFor(b);
        if (ext != null) {
            applyExternal(ext, b, false);
            return;
        }
        if (isPowerKind(b.getType()) || contSpots.containsKey(b.getLocation())) setPowerSpot(w, pos, false);
        else applyTo(b, false, false);
    }

    /** lampsOnly = only re-apply the "continuous" types (used every second, because vanilla can switch them off). */
    private void applyTo(Block b, boolean on, boolean lampsOnly) {
        BlockData data = b.getBlockData();
        Material type = b.getType();
        // lamps, copper bulbs and rails: vanilla can switch these back off, so they are re-applied every second
        if (isLight(type) && data instanceof Lightable light) {
            if (light.isLit() != on) {
                light.setLit(on);
                b.setBlockData(light, false);
                markChange(b);
            }
            return;
        }
        if (isRail(type) && data instanceof Powerable rail) {
            if (rail.isPowered() != on) {
                rail.setPowered(on);
                b.setBlockData(rail, false);
                markChange(b);
            }
            return;
        }
        if (type == Material.LEVER) {
            if (!lampsOnly) setLeverPowered(b, on);
            return;
        }
        if (lampsOnly) return;
        boolean iron = type.name().contains("IRON");

        if (data instanceof Door door) {
            if (door.isOpen() == on) return;
            door.setOpen(on);
            b.setBlockData(door, false);
            Block other = door.getHalf() == Bisected.Half.BOTTOM ? b.getRelative(BlockFace.UP) : b.getRelative(BlockFace.DOWN);
            if (other.getBlockData() instanceof Door otherDoor) {
                otherDoor.setOpen(on);
                other.setBlockData(otherDoor, false);
            }
            markChange(b);
            markChange(other);
            Sound sound = on
                    ? (iron ? Sound.BLOCK_IRON_DOOR_OPEN : Sound.BLOCK_WOODEN_DOOR_OPEN)
                    : (iron ? Sound.BLOCK_IRON_DOOR_CLOSE : Sound.BLOCK_WOODEN_DOOR_CLOSE);
            b.getWorld().playSound(b.getLocation(), sound, 1f, 1f);
        } else if (data instanceof TrapDoor trapDoor) {
            if (trapDoor.isOpen() == on) return;
            trapDoor.setOpen(on);
            b.setBlockData(trapDoor, false);
            markChange(b);
            Sound sound = on
                    ? (iron ? Sound.BLOCK_IRON_TRAPDOOR_OPEN : Sound.BLOCK_WOODEN_TRAPDOOR_OPEN)
                    : (iron ? Sound.BLOCK_IRON_TRAPDOOR_CLOSE : Sound.BLOCK_WOODEN_TRAPDOOR_CLOSE);
            b.getWorld().playSound(b.getLocation(), sound, 1f, 1f);
        }
    }

    // ---------- real power: a hidden redstone block next to the contraption ----------
    // ---------- our own changes (so observers don't react to them) ----------
    private void markChange(Block b) {
        ownChanges.put(b.getLocation(), System.currentTimeMillis());
    }

    private boolean recentlyChanged(Block b) {
        Long t = ownChanges.get(b.getLocation());
        return t != null && System.currentTimeMillis() - t < 600;
    }

    /** A hidden redstone block changed next to a contraption: that also moves things on the contraption's front side. */
    private void markPower(Block target, Block spot) {
        markChange(spot);
        BlockFace front = frontOf(target);
        if (front != null) markChange(target.getRelative(front));
    }

    /** Keeps a redstone block next to the contraption while "on", removes it when not. */
    private void setPowerSpot(World w, BlockPos pos, boolean on) {
        Location target = new Location(w, pos.x(), pos.y(), pos.z());
        Location existing = contSpots.get(target);
        if (on) {
            if (existing != null) {
                if (existing.getBlock().getType() == Material.REDSTONE_BLOCK) return; // already powered
                contSpots.remove(target);
                spots.remove(existing);
            }
            Block tb = target.getBlock();
            if (!isPowerKind(tb.getType())) return;
            Block spot = powerSpot(tb);
            if (spot == null) return; // no free block next to it
            spot.setType(Material.REDSTONE_BLOCK);
            markPower(tb, spot);
            contSpots.put(target, spot.getLocation());
            spots.add(spot.getLocation());
            dirty = true;
        } else {
            if (existing == null) return;
            contSpots.remove(target);
            spots.remove(existing);
            Block b = existing.getBlock();
            markPower(target.getBlock(), b);
            if (b.getType() == Material.REDSTONE_BLOCK) b.setType(Material.AIR);
            dirty = true;
        }
    }

    /** True for the redstone blocks this plugin placed (they can't be mined, pushed or blown up). */
    public boolean isManagedSpot(Block b) {
        return b.getType() == Material.REDSTONE_BLOCK
                && (spots.contains(b.getLocation()) || pulseBlocks.contains(b.getLocation()));
    }

    /** The side a contraption outputs / extends to (we never put the redstone block there). */
    private BlockFace frontOf(Block b) {
        if (b.getType() == Material.CRAFTER) {
            // block data looks like: minecraft:crafter[crafting=false,orientation=north_up,triggered=false]
            String s = b.getBlockData().getAsString();
            int i = s.indexOf("orientation=");
            if (i >= 0) {
                String name = s.substring(i + "orientation=".length()).split("[_,\\]]")[0];
                try {
                    return BlockFace.valueOf(name.toUpperCase());
                } catch (IllegalArgumentException ignored) { }
            }
            return null;
        }
        return b.getBlockData() instanceof Directional dir ? dir.getFacing() : null;
    }

    /** A free air block next to the contraption: below it if possible, never on its front side. */
    private Block powerSpot(Block target) {
        BlockFace front = frontOf(target);
        BlockFace[] order = {BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP};
        for (BlockFace f : order) {
            if (f == front) continue;
            Block n = target.getRelative(f);
            if (n.getType().isAir() && !pulseBlocks.contains(n.getLocation())) return n;
        }
        return null;
    }

    // ---------- pulse links ----------
    private void pulse(World w, State s) {
        int duration = pulseDuration();
        for (BlockPos pos : s.pulseLinks()) {
            if (!gateOpen(w, s, pos)) continue; // its control is off
            if (!w.isChunkLoaded(pos.x() >> 4, pos.z() >> 4)) continue;
            Block target = w.getBlockAt(pos.x(), pos.y(), pos.z());
            if (isPowerKind(target.getType())) {
                // pistons, crafters, dispensers, droppers: a real redstone signal for a moment
                Block spot = powerSpot(target);
                if (spot == null) continue;
                spot.setType(Material.REDSTONE_BLOCK);
                markPower(target, spot);
                Location l = spot.getLocation();
                pulseBlocks.add(l);
                pulseTarget.put(l, target.getLocation());
                Bukkit.getScheduler().runTaskLater(plugin, () -> clearPulse(l), duration);
            } else if (isLinkable(target, false)) {
                // doors, trapdoors, lamps, bulbs, rails, levers: switch on briefly, then off again
                Location l = target.getLocation();
                if (!activePulses.add(l)) continue; // still on from the previous pulse
                applyTo(target, true, false);
                Bukkit.getScheduler().runTaskLater(plugin, () -> endPulse(l), duration);
            }
        }
    }

    private void endPulse(Location l) {
        if (!activePulses.remove(l)) return;
        applyTo(l.getBlock(), false, false);
    }

    private void clearPulse(Location l) {
        if (!pulseBlocks.remove(l)) return;
        Block b = l.getBlock();
        markChange(b);
        Location t = pulseTarget.remove(l);
        if (t != null) markPower(t.getBlock(), b);
        if (b.getType() == Material.REDSTONE_BLOCK) b.setType(Material.AIR);
    }

    // ---------- tick: once per second ----------
    public void tick() {
        boolean pulseNow = ++pulseCounter >= pulseInterval();
        if (pulseNow) pulseCounter = 0;

        // 1) work out every running generator's load (idle + powered links + what other plugins charge to it)
        long nowMs = System.currentTimeMillis();
        moving.values().removeIf(t -> t < nowMs);
        dropVanishedZpms();
        Map<Location, Double> external = externalLoads();
        Map<Location, Double> demand = new HashMap<>();
        for (Iterator<Map.Entry<Location, State>> it = generators.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Location, State> entry = it.next();
            Location loc = entry.getKey();
            State s = entry.getValue();
            World w = loc.getWorld();
            if (w == null) { it.remove(); dirty = true; continue; }
            if (!w.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) continue;
            if (moving.containsKey(loc)) continue; // a piston is moving it right now
            if (!isGenerator(loc.getBlock())) { // the block vanished some other way
                it.remove();
                Location core = plugged.remove(loc); // a station's ZPM keeps its charge
                if (core != null) zpms.put(core, s.fuel());
                dirty = true;
                for (BlockPos pos : s.links()) releaseTarget(w, pos);
                dropTank(loc, s.id());
                leaveTransformer(s.id());
                forget(s.id());
                continue;
            }
            if (isPrototype(s)) showStage(loc, wearOf(s.id()));
            // after a server start: put every linked block in the state it should have (closed doors for off
            // contraptions, etc.). Toggled-on states are not kept over a restart, so contraptions start off.
            for (BlockPos pos : s.links()) {
                Location tl = new Location(w, pos.x(), pos.y(), pos.z());
                if (synced.contains(tl) || !w.isChunkLoaded(pos.x() >> 4, pos.z() >> 4)) continue;
                applyTarget(w, s, pos, false);
                synced.add(tl);
            }
            if (isZpm(s)) updateLift(loc, s);
            if (!s.active()) {
                lastLoad.remove(s.id());
                lastDemand.remove(s.id());
                continue;
            }
            demand.put(loc, ownLoad(w, s) + external.getOrDefault(loc, 0.0));
        }
        dropVanishedTransformers();
        tickHosted(external);

        // 2) who pays: itself, or its transformer's generators (balanced or one at a time)
        Map<Location, Double> charge = shareLoads(demand);

        // 3) burn fuel, keep continuous links powered, pulse pulse links
        for (Map.Entry<Location, State> entry : generators.entrySet()) {
            Location loc = entry.getKey();
            Double need0 = demand.get(loc);
            if (need0 == null) continue;
            State s = entry.getValue();
            World w = loc.getWorld();
            boolean over = overloadNow.contains(loc); // asked for more than its power cap: it trips, nothing burns
            double pay = over ? 0.0 : charge.getOrDefault(loc, 0.0) * burnMultiplier(s); // a ZPM station takes less for the same load
            lastDemand.put(s.id(), need0);
            lastLoad.put(s.id(), pay);
            double carry = drainCarry.getOrDefault(s.id(), 0.0) + pay;
            int need = (int) Math.floor(carry);
            drainCarry.put(s.id(), carry - need);
            int buffer = s.fuel();
            boolean empty = buffer <= 0 && tankSeconds(s.id()) <= 0;
            int needed = need;
            while (need > 0 && !empty) {
                if (buffer <= 0) buffer = consumeOne(s.id()); // light the next item from the tank
                if (buffer <= 0) { empty = true; break; }
                int take = Math.min(need, buffer);
                buffer -= take;
                need -= take;
            }
            State ns = s.withFuel(Math.max(0, buffer));
            entry.setValue(ns);
            dirty = true;
            addWear(loc, ns, needed - need);
            if (over) {
                overloaded.add(s.id());
                World ow = loc.getWorld();
                ow.spawnParticle(Particle.LARGE_SMOKE, loc.clone().add(0.5, 1.1, 0.5), 15, 0.3, 0.2, 0.3, 0.02);
                ow.playSound(loc, Sound.BLOCK_REDSTONE_TORCH_BURNOUT, 1f, 0.7f);
                Limits lim = limits(s);
                tellNear(loc, titleOf(s) + " #" + s.id() + " overloaded: its devices need " + String.format("%.1f", need0)
                        + " energy/s, it can give " + num(lim.powerCap()) + ". It switched off - link fewer things, "
                        + "share the load on a transformer, or upgrade it.", NamedTextColor.RED);
            }
            if (over || !hasEnergy(loc, ns)) { // overloaded, or its tank is empty and no transformer carries it: switch everything off
                State off = ns.withActive(false); // what is left (a ZPM's charge!) stays when it only overloaded
                entry.setValue(off);
                lastLoad.remove(s.id());
                lastDemand.remove(s.id());
                drainCarry.remove(s.id());
                applyLinks(w, off, false);
                syncLevers(loc.getBlock(), false);
                if (isZpm(off)) {
                    updateLift(loc, off); // up it goes
                    if (off.fuel() <= 0) depleted(loc, off);
                }
                continue;
            }
            applyLinks(w, ns, true);
            if (pulseNow) pulse(w, ns);
            w.spawnParticle(Particle.END_ROD, plugged.getOrDefault(loc, loc).clone().add(0.5, 1.3, 0.5), 1, 0.2, 0.1, 0.2, 0.0);
        }

        // 2) keep open generator menus up to date
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getOpenInventory().getTopInventory().getHolder(false) instanceof GeneratorGui gui) {
                Location gl = gui.location();
                if (gui.hosted()) {
                    if (hosted.containsKey(gl)) gui.refresh(hosted.get(gl), this);
                    continue;
                }
                World w = gl.getWorld();
                if (w == null || !w.isChunkLoaded(gl.getBlockX() >> 4, gl.getBlockZ() >> 4)) continue;
                Block gb = gl.getBlock();
                if (isGenerator(gb)) gui.refresh(read(gb), this);
            } else if (p.getOpenInventory().getTopInventory().getHolder(false) instanceof TransformerGui tgui) {
                Location tl = tgui.location();
                World w = tl.getWorld();
                if (w == null || !w.isChunkLoaded(tl.getBlockX() >> 4, tl.getBlockZ() >> 4)) continue;
                if (isTransformer(tl.getBlock())) tgui.refresh(this);
            }
        }
        transformerLinkFeedback();

        // 3) edit mode feedback
        for (Iterator<Map.Entry<UUID, Edit>> it = editing.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Edit> en = it.next();
            Player p = Bukkit.getPlayer(en.getKey());
            Edit edit = en.getValue();
            Location gl = edit.gen();
            World w = gl.getWorld();
            if (p == null || !p.isOnline() || w == null) { it.remove(); removeLabels(en.getKey()); continue; }
            if (!w.isChunkLoaded(gl.getBlockX() >> 4, gl.getBlockZ() >> 4)) continue;
            if (!isGenerator(gl.getBlock())) {
                it.remove();
                removeLabels(en.getKey());
                p.sendActionBar(Component.text("The generator is gone, edit mode ended.", NamedTextColor.RED));
                continue;
            }
            State s = read(gl.getBlock());
            Set<BlockPos> shown = shownSet(w, s, edit);
            String what = switch (edit.mode()) {
                case CONTINUOUS -> "continuous links: left-click a block to link/unlink";
                case PULSE -> "pulse links: left-click a block to link/unlink";
                case CONTROL -> "controls: pick a plate, button, lever or observer, then the contraptions it switches";
            };
            p.sendActionBar(Component.text("Editing " + what + ". Left-click the generator to finish.",
                    NamedTextColor.YELLOW));
            for (BlockPos pos : shown) {
                p.spawnParticle(Particle.HAPPY_VILLAGER, pos.x() + 0.5, pos.y() + 1.0, pos.z() + 0.5, 3, 0.2, 0.2, 0.2, 0.0);
            }
        }

        long now = System.currentTimeMillis();
        ownChanges.values().removeIf(t -> now - t > 5000);

        // 4) autosave every 30 seconds
        if (++saveCounter >= 30) {
            saveCounter = 0;
            if (dirty) save();
        }
    }

    // ---------- persistence ----------
    public void load() {
        boolean oldStations = false;
        if (file.exists()) {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
            oldStations = !yaml.isSet("zpms") && !yaml.getIntegerList("mk2").isEmpty();
            nextId = Math.max(1, yaml.getInt("next-id", 1));
            zpm.clear();
            zpm.addAll(yaml.getIntegerList("mk2")); // the Ancient ZPM Power Stations (they were the first Mk2)
            tiers.clear();
            for (String t : yaml.getStringList("tiers")) { // id:prototype / id:mk2
                String[] kv = t.split(":");
                if (kv.length != 2) continue;
                try {
                    int id = Integer.parseInt(kv[0]);
                    if (kv[1].equals("prototype")) tiers.put(id, Tier.PROTOTYPE);
                    else if (kv[1].equals("mk2")) tiers.put(id, Tier.MK2);
                } catch (NumberFormatException ignored) { }
            }
            wear.clear();
            repairs.clear();
            for (String t : yaml.getStringList("prototype-wear")) { // id:wear:repairs
                String[] kv = t.split(":");
                if (kv.length != 3) continue;
                try {
                    int id = Integer.parseInt(kv[0]);
                    wear.put(id, Double.parseDouble(kv[1]));
                    repairs.put(id, Integer.parseInt(kv[2]));
                } catch (NumberFormatException ignored) { }
            }
            for (String entry : yaml.getStringList("generators")) {
                // world,x,y,z,fuel,active,radius,links,id,pulseLinks,gates  (older saves have fewer fields)
                String[] p = entry.split(",", -1);
                if (p.length < 7 || p.length > 11) continue;
                World w = Bukkit.getWorld(p[0]);
                if (w == null) continue;
                try {
                    Location loc = new Location(w, Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
                    Set<BlockPos> links = parseLinks(p.length >= 8 ? p[7] : "");
                    Set<BlockPos> pulseLinks = parseLinks(p.length >= 10 ? p[9] : "");
                    Map<BlockPos, Set<BlockPos>> gates = parseGates(p.length >= 11 ? p[10] : "");
                    int id;
                    if (p.length >= 9 && !p[8].isEmpty()) {
                        id = Integer.parseInt(p[8]);
                    } else {
                        id = nextId++; // older save without a name: assign one
                        dirty = true;
                    }
                    generators.put(loc, new State(id, Integer.parseInt(p[4]), Boolean.parseBoolean(p[5]),
                            Integer.parseInt(p[6]), links, pulseLinks, gates));
                    nextId = Math.max(nextId, id + 1);
                } catch (RuntimeException ignored) { }
            }
            // generators inside another plugin's block: world,x,y,z,fuel,radius,id
            hosted.clear();
            hostedElsewhere.clear();
            for (String entry : yaml.getStringList("hosted")) {
                String[] p = entry.split(",", -1);
                if (p.length != 7) continue;
                World w = Bukkit.getWorld(p[0]);
                if (w == null) { hostedElsewhere.add(entry); continue; }
                try {
                    int id = Integer.parseInt(p[6]);
                    hosted.put(new Location(w, Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3])),
                            new State(id, Integer.parseInt(p[4]), true, Integer.parseInt(p[5]), Set.of(), Set.of(), Map.of()));
                    nextId = Math.max(nextId, id + 1);
                } catch (RuntimeException ignored) { }
            }
            cores.clear();
            cores.addAll(yaml.getIntegerList("hosted-zpms"));
            // placed ZPMs: world,x,y,z,charge,station y ("" = not plugged in)
            zpms.clear();
            plugged.clear();
            zpmsElsewhere.clear();
            for (String entry : yaml.getStringList("zpms")) {
                String[] p = entry.split(",", -1);
                if (p.length != 6) continue;
                World w = Bukkit.getWorld(p[0]);
                if (w == null) { zpmsElsewhere.add(entry); continue; }
                try {
                    Location l = new Location(w, Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
                    zpms.put(l, Integer.parseInt(p[4]));
                    if (p[5].isEmpty()) continue;
                    Location st = new Location(w, l.getBlockX(), Integer.parseInt(p[5]), l.getBlockZ());
                    if (isZpm(generators.get(st))) plugged.put(st, l);
                } catch (RuntimeException ignored) { }
            }
            refunds.clear();
            ConfigurationSection back = yaml.getConfigurationSection("refunds");
            if (back != null) {
                for (String id : back.getKeys(false)) {
                    List<ItemStack> items = new ArrayList<>();
                    for (Object o : back.getList(id, List.of())) if (o instanceof ItemStack it) items.add(it);
                    try {
                        refunds.put(Integer.parseInt(id), items);
                    } catch (NumberFormatException ignored) { }
                }
            }
            // redstone blocks that keep pistons etc. powered: world,tx,ty,tz,sx,sy,sz
            for (String entry : yaml.getStringList("power-spots")) {
                String[] p = entry.split(",", -1);
                if (p.length != 7) continue;
                World w = Bukkit.getWorld(p[0]);
                if (w == null) continue;
                try {
                    Location t = new Location(w, Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
                    Location sp = new Location(w, Integer.parseInt(p[4]), Integer.parseInt(p[5]), Integer.parseInt(p[6]));
                    contSpots.put(t, sp);
                    spots.add(sp);
                } catch (RuntimeException ignored) { }
            }
            // transformers: world,x,y,z,id,sequential,member;member
            nextTransformerId = Math.max(1, yaml.getInt("next-transformer-id", 1));
            for (String entry : yaml.getStringList("transformers")) {
                String[] p = entry.split(",", -1);
                if (p.length != 7) continue;
                World w = Bukkit.getWorld(p[0]);
                if (w == null) continue;
                try {
                    Location l = new Location(w, Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
                    int id = Integer.parseInt(p[4]);
                    List<Integer> members = new ArrayList<>();
                    if (!p[6].isEmpty()) {
                        for (String m : p[6].split(";")) members.add(Integer.parseInt(m));
                    }
                    transformers.put(l, new Transformer(id, Boolean.parseBoolean(p[5]), members));
                    nextTransformerId = Math.max(nextTransformerId, id + 1);
                } catch (RuntimeException ignored) { }
            }
            // "starts off" contraptions (iris) that were switched on by hand
            manualOn.clear();
            for (String entry : yaml.getStringList("manual-on")) {
                String[] p = entry.split(",", -1);
                if (p.length != 4) continue;
                World w = Bukkit.getWorld(p[0]);
                if (w == null) continue;
                try {
                    manualOn.add(new Location(w, Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3])));
                } catch (RuntimeException ignored) { }
            }
            // temporary pulse blocks that were still there when the server stopped: remove them
            List<Location> leftovers = new ArrayList<>();
            for (String entry : yaml.getStringList("pulse-blocks")) {
                String[] p = entry.split(",", -1);
                if (p.length != 4) continue;
                World w = Bukkit.getWorld(p[0]);
                if (w == null) continue;
                try {
                    Location l = new Location(w, Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
                    pulseBlocks.add(l);
                    leftovers.add(l);
                } catch (RuntimeException ignored) { }
            }
            if (!leftovers.isEmpty()) {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    for (Location l : leftovers) clearPulse(l);
                });
            }
        }
        if (tanksFile.exists()) {
            YamlConfiguration t = YamlConfiguration.loadConfiguration(tanksFile);
            ConfigurationSection sec = t.getConfigurationSection("tanks");
            if (sec != null) {
                for (String key : sec.getKeys(false)) {
                    try {
                        int id = Integer.parseInt(key);
                        ItemStack[] arr = new ItemStack[TANK_SLOTS];
                        for (int i = 0; i < TANK_SLOTS; i++) arr[i] = sec.getItemStack(key + "." + i);
                        tanks.put(id, arr);
                    } catch (NumberFormatException ignored) { }
                }
            }
        }
        if (oldStations) {
            for (File f : new File[]{file, tanksFile}) { // the old data, just in case
                if (!f.exists()) continue;
                try {
                    java.nio.file.Files.copy(f.toPath(), new File(f.getParentFile(), f.getName() + ".before-zpm").toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ex) {
                    plugin.getLogger().log(Level.WARNING, "Could not back up " + f.getName(), ex);
                }
            }
            convertOldStations();
            save();
            plugin.getLogger().info("ZPM stations run on a ZPM now: " + zpms.size() + " station(s) got a full one, and "
                    + "their crystals are waiting inside. The old data is in generators.yml.before-zpm.");
        }
    }

    private Set<BlockPos> parseLinks(String field) {
        Set<BlockPos> links = new HashSet<>();
        if (field == null || field.isEmpty()) return links;
        for (String l : field.split(";")) links.add(BlockPos.parse(l));
        return links;
    }

    private String joinLinks(Set<BlockPos> links) {
        return String.join(";", links.stream().map(BlockPos::toString).toList());
    }

    // contraption=control+control|contraption=control
    private Map<BlockPos, Set<BlockPos>> parseGates(String field) {
        Map<BlockPos, Set<BlockPos>> gates = new HashMap<>();
        if (field == null || field.isEmpty()) return gates;
        for (String entry : field.split("\\|")) {
            String[] kv = entry.split("=", 2);
            if (kv.length != 2) continue;
            Set<BlockPos> controls = new HashSet<>();
            for (String c : kv[1].split("\\+")) controls.add(BlockPos.parse(c));
            gates.put(BlockPos.parse(kv[0]), controls);
        }
        return gates;
    }

    private String joinGates(Map<BlockPos, Set<BlockPos>> gates) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<BlockPos, Set<BlockPos>> e : gates.entrySet()) {
            parts.add(e.getKey() + "=" + String.join("+", e.getValue().stream().map(BlockPos::toString).toList()));
        }
        return String.join("|", parts);
    }

    public void save() {
        List<String> out = new ArrayList<>();
        for (Map.Entry<Location, State> en : generators.entrySet()) {
            Location l = en.getKey();
            State s = en.getValue();
            if (l.getWorld() == null) continue;
            out.add(l.getWorld().getName() + "," + l.getBlockX() + "," + l.getBlockY() + "," + l.getBlockZ()
                    + "," + s.fuel() + "," + s.active() + "," + s.radius() + "," + joinLinks(s.links())
                    + "," + s.id() + "," + joinLinks(s.pulseLinks()) + "," + joinGates(s.gates()));
        }
        List<String> spotList = new ArrayList<>();
        for (Map.Entry<Location, Location> en : contSpots.entrySet()) {
            Location t = en.getKey();
            Location sp = en.getValue();
            if (t.getWorld() == null) continue;
            spotList.add(t.getWorld().getName() + "," + t.getBlockX() + "," + t.getBlockY() + "," + t.getBlockZ()
                    + "," + sp.getBlockX() + "," + sp.getBlockY() + "," + sp.getBlockZ());
        }
        List<String> pulseList = new ArrayList<>();
        for (Location l : pulseBlocks) {
            if (l.getWorld() == null) continue;
            pulseList.add(l.getWorld().getName() + "," + l.getBlockX() + "," + l.getBlockY() + "," + l.getBlockZ());
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("next-id", nextId);
        yaml.set("mk2", new ArrayList<>(zpm));
        List<String> tierList = new ArrayList<>();
        for (Map.Entry<Integer, Tier> e : tiers.entrySet()) tierList.add(e.getKey() + ":" + tierKey(e.getValue()));
        yaml.set("tiers", tierList);
        List<String> wearList = new ArrayList<>();
        for (Map.Entry<Integer, Double> e : wear.entrySet()) {
            wearList.add(e.getKey() + ":" + e.getValue() + ":" + repairsOf(e.getKey()));
        }
        yaml.set("prototype-wear", wearList);
        yaml.set("generators", out);
        List<String> hostedList = new ArrayList<>(hostedElsewhere);
        for (Map.Entry<Location, State> en : hosted.entrySet()) {
            Location l = en.getKey();
            State s = en.getValue();
            if (l.getWorld() == null) continue;
            hostedList.add(l.getWorld().getName() + "," + l.getBlockX() + "," + l.getBlockY() + "," + l.getBlockZ()
                    + "," + s.fuel() + "," + s.radius() + "," + s.id());
        }
        yaml.set("hosted", hostedList);
        yaml.set("hosted-zpms", new ArrayList<>(cores));
        List<String> zpmList = new ArrayList<>(zpmsElsewhere);
        for (Map.Entry<Location, Integer> en : zpms.entrySet()) {
            Location l = en.getKey();
            if (l.getWorld() == null) continue;
            Location st = stationUnder(l);
            State s = st == null ? null : generators.get(st);
            zpmList.add(l.getWorld().getName() + "," + l.getBlockX() + "," + l.getBlockY() + "," + l.getBlockZ()
                    + "," + (s != null ? s.fuel() : en.getValue()) + "," + (st != null ? st.getBlockY() : ""));
        }
        yaml.set("zpms", zpmList);
        for (Map.Entry<Integer, List<ItemStack>> en : refunds.entrySet()) yaml.set("refunds." + en.getKey(), en.getValue());
        yaml.set("power-spots", spotList);
        yaml.set("pulse-blocks", pulseList);
        List<String> manualOnList = new ArrayList<>();
        for (Location l : manualOn) {
            if (l.getWorld() == null) continue;
            manualOnList.add(l.getWorld().getName() + "," + l.getBlockX() + "," + l.getBlockY() + "," + l.getBlockZ());
        }
        yaml.set("manual-on", manualOnList);
        List<String> trList = new ArrayList<>();
        for (Map.Entry<Location, Transformer> en : transformers.entrySet()) {
            Location l = en.getKey();
            Transformer t = en.getValue();
            if (l.getWorld() == null) continue;
            trList.add(l.getWorld().getName() + "," + l.getBlockX() + "," + l.getBlockY() + "," + l.getBlockZ()
                    + "," + t.id() + "," + t.sequential() + ","
                    + String.join(";", t.members().stream().map(String::valueOf).toList()));
        }
        yaml.set("next-transformer-id", nextTransformerId);
        yaml.set("transformers", trList);

        YamlConfiguration t = new YamlConfiguration();
        for (Map.Entry<Integer, ItemStack[]> en : tanks.entrySet()) {
            for (int i = 0; i < TANK_SLOTS; i++) {
                ItemStack st = en.getValue()[i];
                if (st != null && !st.getType().isAir()) t.set("tanks." + en.getKey() + "." + i, st);
            }
        }
        try {
            plugin.getDataFolder().mkdirs();
            yaml.save(file);
            t.save(tanksFile);
            dirty = false;
        } catch (IOException e) {
            plugin.getLogger().severe("Could not save generator data: " + e.getMessage());
        }
    }

    private static Component text(String s, NamedTextColor c) {
        return Component.text(s, c).decoration(TextDecoration.ITALIC, false);
    }
}
