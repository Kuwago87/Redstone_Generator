package me.tony.redstonegenerator;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class RedstoneGeneratorPlugin extends JavaPlugin {

    private GeneratorManager manager;
    private ControlPanels panels;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        migrateEnergyConfig();
        migrateTransformerConfig();
        migrateTiersConfig();
        migrateControlPanelConfig();
        migrateZpmConfig();
        manager = new GeneratorManager(this);
        manager.load();
        getServer().getPluginManager().registerEvents(new GeneratorListener(manager), this);
        panels = new ControlPanels(this, manager);
        panels.load();
        getServer().getPluginManager().registerEvents(panels, this);
        getServer().getScheduler().runTaskTimer(this, panels::linkFeedback, 20L, 20L);
        // once per second: burn fuel
        getServer().getScheduler().runTaskTimer(this, manager::tick, 20L, 20L);
        // hoppers pointing into a generator feed its tank (vanilla hopper speed: one item every 8 ticks)
        getServer().getScheduler().runTaskTimer(this, manager::feedFromHoppers, 8L, 8L);
    }

    public GeneratorManager getManager() {
        return manager;
    }

    /** API for the CustomBlocks menu (looked up by name): the Redstone Generator and the Generator Transformer. */
    public java.util.List<org.bukkit.inventory.ItemStack> customItems(Player viewer) {
        if (manager == null) return java.util.List.of();
        int r = manager.defaultRadius();
        return java.util.List.of(
                manager.createTierItem(GeneratorManager.Tier.PROTOTYPE, 0, r, 0, 0),
                manager.createItem(0, r),
                manager.createTierItem(GeneratorManager.Tier.MK2, 0, r, 0, 0),
                manager.createZpmItem(r), manager.createCore(manager.maxCharge()),
                manager.createTransformerItem(),
                panels.createItem("ancient"), panels.createItem("orange"));
    }

    /**
     * API for Aetherius Core's recipes (looked up by name): which of this plugin's items this is -
     * "prototype_generator", "generator" (Mk1), "generator_mk2", "zpm_station", "zpm", "transformer",
     * "ancient_control_panel", "orange_control_panel" - or null.
     * ("blue_control_panel", its old name, is still accepted by customItem.)
     */
    public String customItemId(org.bukkit.inventory.ItemStack item) {
        if (manager == null || item == null) return null;
        if (manager.isCoreItem(item)) return "zpm";
        if (manager.isZpmItem(item)) return "zpm_station";
        if (manager.isGeneratorItem(item)) {
            return switch (manager.itemTier(item)) {
                case PROTOTYPE -> "prototype_generator";
                case MK2 -> "generator_mk2";
                default -> "generator";
            };
        }
        if (manager.isTransformerItem(item)) return "transformer";
        String color = panels.colorOf(item);
        if (color != null) return color + "_control_panel";
        return null;
    }

    /**
     * API for Aetherius Core's recipes: makes one of this plugin's items. The ingredients are the crafting
     * grid (may be empty): an upgrade keeps the generator's fuel and zone radius (its new tier's limit
     * permitting), and "prototype_generator" made from a prototype is a repair: one wear stage less, or null
     * if it isn't worn.
     */
    public org.bukkit.inventory.ItemStack customItem(String id, java.util.List<org.bukkit.inventory.ItemStack> ingredients) {
        if (manager == null || id == null) return null;
        int fuel = 0, radius = manager.defaultRadius();
        org.bukkit.inventory.ItemStack proto = null;
        if (ingredients != null) {
            for (org.bukkit.inventory.ItemStack in : ingredients) {
                if (manager.isGeneratorItem(in)) {
                    if (manager.isPrototypeItem(in)) proto = in;
                    fuel = manager.itemFuel(in);
                    radius = manager.itemRadius(in);
                    break;
                }
            }
        }
        return switch (id) {
            case "prototype_generator" -> proto != null ? manager.repairedPrototype(proto)
                    : manager.createTierItem(GeneratorManager.Tier.PROTOTYPE, 0, manager.defaultRadius(), 0, 0);
            case "generator" -> manager.createItem(fuel, radius);
            case "generator_mk2" -> manager.createTierItem(GeneratorManager.Tier.MK2, fuel, radius, 0, 0);
            case "zpm_station" -> manager.createZpmItem(radius);
            case "zpm" -> manager.createCore(manager.maxCharge());
            case "transformer" -> manager.createTransformerItem();
            case "ancient_control_panel", "blue_control_panel" -> panels.createItem("ancient");
            case "orange_control_panel" -> panels.createItem("orange");
            default -> null;
        };
    }

    /**
     * API for Aetherius Core (looked up by name, no compile dependency): generators and transformers get the
     * "generator" / "transformer" models from the Aetherius resource pack drawn over them.
     */
    public java.util.Map<org.bukkit.Location, String> blockSkins() {
        if (manager == null) return java.util.Map.of();
        java.util.Map<org.bukkit.Location, String> out = manager.blockSkins();
        out.putAll(panels.blockSkins());
        return out;
    }

    /**
     * API for other plugins (Energy Force Field looks this method up by name): true if a running
     * generator's zone overlaps the given box of blocks.
     */
    public boolean powersArea(org.bukkit.World world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return manager != null && manager.powersArea(world, minX, minY, minZ, maxX, maxY, maxZ);
    }

    /**
     * API for other plugins (Energy Force Field calls this by name): makes their blocks linkable as
     * continuous contraptions that controls (levers, buttons, plates) can switch.
     */
    public void registerExternalTarget(String name, java.util.function.Predicate<org.bukkit.block.Block> isTarget,
                                       java.util.function.BiPredicate<Player, org.bukkit.block.Block> mayLink,
                                       java.util.function.BiConsumer<org.bukkit.block.Block, Boolean> apply) {
        if (manager != null) manager.registerExternal(name, isTarget, mayLink, apply);
    }

    /**
     * Same, for blocks that must stay off until someone switches them on by hand (The Gate's iris): without
     * a lever or button linked, they don't follow the generator. Switched on by hand is saved over restarts.
     */
    public void registerExternalTarget(String name, java.util.function.Predicate<org.bukkit.block.Block> isTarget,
                                       java.util.function.BiPredicate<Player, org.bukkit.block.Block> mayLink,
                                       java.util.function.BiConsumer<org.bukkit.block.Block, Boolean> apply,
                                       boolean startsOff) {
        if (manager != null) manager.registerExternal(name, isTarget, mayLink, apply, startsOff);
    }

    /**
     * API for other plugins (Energy Force Field calls this by name): a linked block of theirs was switched
     * by hand, so move its switches to match. Returns false if that isn't possible right now.
     */
    public boolean setExternalState(org.bukkit.block.Block target, boolean on) {
        return manager != null && manager.requestExternalState(target, on);
    }

    /**
     * API for other plugins' menus (Energy Force Field's generator info slot): generators wired to a block
     * matching linkMatch, or whose zone overlaps the box. See GeneratorManager#describeGenerators.
     */
    public java.util.List<java.util.Map<String, Object>> describeGenerators(org.bukkit.World world,
            int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
            java.util.function.Predicate<org.bukkit.block.Block> linkMatch) {
        return manager == null ? java.util.List.of()
                : manager.describeGenerators(world, minX, minY, minZ, maxX, maxY, maxZ, linkMatch);
    }

    /**
     * API for other plugins (Energy Force Field calls this by name): adds their power draw. The supplier
     * runs once a second; see GeneratorManager#registerLoadSource for the map keys.
     */
    public void registerLoadSource(String name,
            java.util.function.Supplier<java.util.List<java.util.Map<String, Object>>> consumers) {
        if (manager != null) manager.registerLoadSource(name, consumers);
    }

    /**
     * API for other plugins (The Gate calls this by name): energy of the generator that would pay for
     * something in this box, -1 if no running generator covers it.
     */
    public int availableEnergy(org.bukkit.World world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                               java.util.function.Predicate<org.bukkit.block.Block> linkMatch) {
        return manager == null ? -1 : manager.availableEnergy(world, minX, minY, minZ, maxX, maxY, maxZ, linkMatch);
    }

    /**
     * API for other plugins (The Gate calls this by name when dialing): takes a one-time amount of energy
     * from the generator that pays for this box. False (nothing taken) if there isn't enough.
     */
    public boolean drawEnergy(org.bukkit.World world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                              int amount, java.util.function.Predicate<org.bukkit.block.Block> linkMatch) {
        return manager != null && manager.drawEnergy(world, minX, minY, minZ, maxX, maxY, maxZ, amount, linkMatch);
    }

    /**
     * API for other plugins (The Gate calls this by name): energy left in the ZPM that powers something in this
     * box (inside its own block, or on a station covering it), -1 if no ZPM does. A ZPM dials any gate.
     */
    public int zpmEnergy(org.bukkit.World world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                         java.util.function.Predicate<org.bukkit.block.Block> linkMatch) {
        return manager == null ? -1 : manager.zpmEnergy(world, minX, minY, minZ, maxX, maxY, maxZ, linkMatch);
    }

    /** Same, takes a one-time amount of energy from that ZPM. False (nothing taken) if it hasn't got that much. */
    public boolean drawZpmEnergy(org.bukkit.World world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                 int amount, java.util.function.Predicate<org.bukkit.block.Block> linkMatch) {
        return manager != null && manager.drawZpmEnergy(world, minX, minY, minZ, maxX, maxY, maxZ, amount, linkMatch);
    }

    // ---------- API for The Gate (looked up by name): a generator inside a DHD ----------
    /** Blocks that can hold a generator. When one is gone (a broken DHD) its generator drops out. */
    public void registerGeneratorHost(java.util.function.Predicate<org.bukkit.block.Block> isHost) {
        if (manager != null) manager.registerHost(isHost);
    }

    public boolean isGeneratorItem(org.bukkit.inventory.ItemStack item) {
        return manager != null && manager.isHostable(item);
    }

    /** Puts one generator of this item into the block (the caller takes it from the player). */
    public boolean insertHostedGenerator(org.bukkit.block.Block host, org.bukkit.inventory.ItemStack item) {
        return manager != null && manager.insertHosted(host, item);
    }

    /** Takes it out again: the generator item first, then the crystals from its tank. Empty if there is none. */
    public java.util.List<org.bukkit.inventory.ItemStack> removeHostedGenerator(org.bukkit.block.Block host) {
        return manager == null ? java.util.List.of() : manager.removeHosted(host);
    }

    /** Menu icon of the generator in this block, null if there is none. */
    public org.bukkit.inventory.ItemStack hostedGeneratorIcon(org.bukkit.block.Block host) {
        return manager == null ? null : manager.hostedIcon(host);
    }

    /** True if the generator in this block has energy left. */
    public boolean hostedGeneratorRuns(org.bukkit.block.Block host) {
        return manager != null && manager.hostedRuns(host);
    }

    /** Opens the fuel tank of the generator in this block. False if there is none. */
    public boolean openHostedTank(Player player, org.bukkit.block.Block host) {
        GeneratorManager.State s = manager == null ? null : manager.hostedAt(host.getLocation());
        if (s == null) return false;
        manager.giveRefund(player, s);
        player.openInventory(new GeneratorGui(host.getLocation(), s, manager, true).getInventory());
        return true;
    }

    /** Adds the energy settings to a config.yml written by an older version (keeps its comments). */
    private void migrateEnergyConfig() {
        if (getConfig().isSet("energy")) return;
        java.io.File f = new java.io.File(getDataFolder(), "config.yml");
        if (!f.isFile()) return;
        String nl = System.lineSeparator();
        try (java.io.FileWriter w = new java.io.FileWriter(f, true)) {
            w.write(nl + "# --- Added automatically by a RedstoneGenerator update ---" + nl);
            w.write("# Fuel is energy: a shard is worth 30 energy, a cluster 480 (see fuel above)." + nl);
            w.write("# A running generator uses energy every second depending on its load:" + nl);
            w.write("energy:" + nl);
            w.write("  # with nothing connected" + nl);
            w.write("  idle: 0.5" + nl);
            w.write("  # for each linked block that is powered (continuous links that are on, and pulse links)" + nl);
            w.write("  per-link: 0.1" + nl);
            w.write("  # other plugins (Energy Force Field) add their own load - see their config" + nl);
        } catch (java.io.IOException ex) {
            getLogger().log(java.util.logging.Level.WARNING, "Could not add the energy settings to config.yml", ex);
            return;
        }
        reloadConfig();
    }

    /** Adds the generator tiers to a config.yml written by an older version (keeps its comments). */
    private void migrateTiersConfig() {
        if (getConfig().isSet("tiers")) return;
        java.io.File f = new java.io.File(getDataFolder(), "config.yml");
        if (!f.isFile()) return;
        String nl = System.lineSeparator();
        try (java.io.FileWriter w = new java.io.FileWriter(f, true)) {
            w.write(nl + "# --- Added automatically by a RedstoneGenerator update ---" + nl);
            for (String line : TIERS_CONFIG) w.write(line + nl);
        } catch (java.io.IOException ex) {
            getLogger().log(java.util.logging.Level.WARNING, "Could not add the tier settings to config.yml", ex);
            return;
        }
        reloadConfig();
    }

    /** The tiers section, as written into an older config.yml (same as the default config). */
    private static final String[] TIERS_CONFIG = {
            "# What each generator can do. max-links / power-cap / max-jump-energy: 0 = no limit.",
            "# power-cap: the most energy per second it can give - asked for more, it switches off (overload).",
            "# max-jump-energy: the most energy one Gate dial may take (The Gate: 20 + 1 per 50 blocks,",
            "#   150 to another world, 300 to another server).",
            "tiers:",
            "  prototype:",
            "    max-radius: 10",
            "    max-links: 4",
            "    pulse-links: false",
            "    power-cap: 3.0",
            "    max-jump-energy: 100",
            "    transformer: false",
            "    tank-slots: 3",
            "    # energy it delivers before it burns out (oxidizing on the way), and how much of that",
            "    # each repair takes away (0.10 = 10% less every time)",
            "    lifetime-energy: 20000",
            "    repair-life-loss: 0.10",
            "  mk1:",
            "    max-radius: 150",
            "    max-links: 0",
            "    pulse-links: true",
            "    power-cap: 15.0",
            "    max-jump-energy: 250",
            "    transformer: true",
            "    tank-slots: 9",
            "  mk2:",
            "    max-radius: 300",
            "    max-links: 0",
            "    pulse-links: true",
            "    power-cap: 0",
            "    max-jump-energy: 0",
            "    transformer: true",
            "    tank-slots: 9",
            "  # the Ancient ZPM Power Station and a ZPM in a DHD (no tank: they run on the ZPM's charge)",
            "  zpm:",
            "    max-radius: 150",
            "    max-links: 0",
            "    pulse-links: true",
            "    power-cap: 0",
            "    max-jump-energy: 1000",
            "    transformer: true",
    };

    /** The zpm section, as written into an older config.yml (same as the default config). */
    private static final String[] ZPM_CONFIG = {
            "# The ZPM: a block with a huge charge that can't be refilled. It works on an Ancient ZPM Power Station",
            "# (place it on the piston) or inside a Gate's DHD.",
            "zpm:",
            "  # energy in a new ZPM (an amethyst cluster is worth 480)",
            "  charge: 500000",
            "  # charge it loses per unit of energy it gives (0.5 = lasts twice as long, 2.0 = half as long)",
            "  drain:",
            "    ancient-station: 0.5",
            "    dhd: 1.0",
            "  # a new ZPM can turn up in freshly generated chests of these loot tables (chance per chest)",
            "  loot:",
            "    enabled: true",
            "    chance-percent: 3.0",
            "    tables:",
            "      - minecraft:chests/ancient_city",
    };

    /** Adds the ZPM settings to a config.yml from when ZPM stations ran on amethyst; stations lose their power cap. */
    private void migrateZpmConfig() {
        if (getConfig().isSet("zpm")) return;
        java.nio.file.Path f = getDataFolder().toPath().resolve("config.yml");
        if (!java.nio.file.Files.isRegularFile(f)) return;
        String nl = System.lineSeparator();
        double drain = getConfig().getDouble("mk2.fuel-multiplier", 0.5);
        try {
            java.util.List<String> lines = new java.util.ArrayList<>(java.nio.file.Files.readAllLines(f));
            boolean tiers = false, zpm = false;
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line.matches("\\S.*") && !line.startsWith("#")) tiers = line.startsWith("tiers:");
                if (line.matches("  \\w.*")) zpm = tiers && line.startsWith("  zpm:");
                if (zpm && line.matches("\\s+power-cap:\\s*15(\\.0)?\\s*")) lines.set(i, "    power-cap: 0");
            }
            lines.add("");
            lines.add("# --- Added automatically by a RedstoneGenerator update ---");
            for (String line : ZPM_CONFIG) {
                lines.add(line.startsWith("    ancient-station:") ? "    ancient-station: " + drain : line);
            }
            java.nio.file.Files.writeString(f, String.join(nl, lines) + nl);
        } catch (java.io.IOException ex) {
            getLogger().log(java.util.logging.Level.WARNING, "Could not add the ZPM settings to config.yml", ex);
            return;
        }
        reloadConfig();
    }

    /** Adds the control panel settings to a config.yml written by an older version (keeps its comments). */
    private void migrateControlPanelConfig() {
        if (getConfig().isSet("control-panel")) return;
        java.io.File f = new java.io.File(getDataFolder(), "config.yml");
        if (!f.isFile()) return;
        String nl = System.lineSeparator();
        try (java.io.FileWriter w = new java.io.FileWriter(f, true)) {
            w.write(nl + "# --- Added automatically by a RedstoneGenerator update ---" + nl);
            w.write("control-panel:" + nl);
            w.write("  # how far (in blocks, a cube) the things linked to a control panel may be from it" + nl);
            w.write("  range: 32" + nl);
            w.write("  # how many things one switch of a control panel (15 per panel) can switch" + nl);
            w.write("  max-links: 32" + nl);
        } catch (java.io.IOException ex) {
            getLogger().log(java.util.logging.Level.WARNING, "Could not add the control panel settings to config.yml", ex);
            return;
        }
        reloadConfig();
    }

    /** Adds the transformer settings to a config.yml written by an older version (keeps its comments). */
    private void migrateTransformerConfig() {
        if (getConfig().isSet("transformer")) return;
        java.io.File f = new java.io.File(getDataFolder(), "config.yml");
        if (!f.isFile()) return;
        String nl = System.lineSeparator();
        try (java.io.FileWriter w = new java.io.FileWriter(f, true)) {
            w.write(nl + "# --- Added automatically by a RedstoneGenerator update ---" + nl);
            w.write("transformer:" + nl);
            w.write("  # how far (in blocks, a cube like a zone) a generator may be from its transformer" + nl);
            w.write("  range: 16" + nl);
        } catch (java.io.IOException ex) {
            getLogger().log(java.util.logging.Level.WARNING, "Could not add the transformer settings to config.yml", ex);
            return;
        }
        reloadConfig();
    }

    @Override
    public void onDisable() {
        if (panels != null) { panels.shutdown(); panels.save(); }
        if (manager != null) manager.shutdown();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length >= 1 && args[0].equalsIgnoreCase("give")) {
            // /rgen give [prototype|mk1|mk2|zpm|zpm_station|transformer|ancient_panel|orange_panel] [player] [zpm: charge in %] (blue_panel = old name of ancient_panel)
            String what = args.length >= 2 ? args[1].toLowerCase(java.util.Locale.ROOT) : "mk1";
            if (what.equals("blue_panel")) what = "ancient_panel";
            boolean named = GIVE_NAMES.contains(what);
            if (!named) what = "mk1";
            int playerArg = named ? 2 : 1;
            Player target = args.length > playerArg
                    ? Bukkit.getPlayerExact(args[playerArg])
                    : (sender instanceof Player p ? p : null);
            if (target == null) {
                sender.sendMessage(Component.text("Specify an online player.", NamedTextColor.RED));
                return true;
            }
            org.bukkit.inventory.ItemStack item = switch (what) {
                case "prototype" -> manager.createTierItem(GeneratorManager.Tier.PROTOTYPE, 0, manager.defaultRadius(), 0, 0);
                case "mk2" -> manager.createTierItem(GeneratorManager.Tier.MK2, 0, manager.defaultRadius(), 0, 0);
                case "zpm" -> manager.createCore((int) Math.round(manager.maxCharge() / 100.0 * percent(args, playerArg + 1)));
                case "zpm_station" -> manager.createZpmItem(manager.defaultRadius());
                case "transformer" -> manager.createTransformerItem();
                case "ancient_panel" -> panels.createItem("ancient");
                case "orange_panel" -> panels.createItem("orange");
                default -> manager.createItem(0, manager.defaultRadius());
            };
            String name = switch (what) {
                case "prototype" -> "Prototype Generator";
                case "mk2" -> "Redstone Generator Mk2";
                case "zpm" -> "ZPM";
                case "zpm_station" -> "Ancient ZPM Power Station";
                case "transformer" -> "Generator Transformer";
                case "ancient_panel" -> ControlPanels.title("ancient");
                case "orange_panel" -> ControlPanels.title("orange");
                default -> "Redstone Generator Mk1";
            };
            target.getInventory().addItem(item).values()
                    .forEach(left -> target.getWorld().dropItemNaturally(target.getLocation(), left));
            sender.sendMessage(Component.text("Gave a " + name + " to " + target.getName(), NamedTextColor.GREEN));
            return true;
        }
        sender.sendMessage(Component.text("Usage: /" + label + " give [" + String.join("|", GIVE_NAMES) + "] [player]",
                NamedTextColor.YELLOW));
        return true;
    }

    @Override
    public java.util.List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length == 1) return java.util.List.of("give");
        if (args.length == 2 && args[0].equalsIgnoreCase("give"))
            return GIVE_NAMES;
        return null;
    }

    /** A charge in percent (0-100) from the command, 100 if there is none. */
    private static double percent(String[] args, int i) {
        if (args.length <= i) return 100;
        try {
            return Math.max(0, Math.min(100, Double.parseDouble(args[i].replace("%", ""))));
        } catch (NumberFormatException ex) {
            return 100;
        }
    }

    private static final java.util.List<String> GIVE_NAMES =
            java.util.List.of("prototype", "mk1", "mk2", "zpm", "zpm_station", "transformer", "ancient_panel", "orange_panel");
}
