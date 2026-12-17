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
        migrateMk2Config();
        migrateControlPanelConfig();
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
        return java.util.List.of(manager.createItem(0, manager.defaultRadius()),
                manager.createMk2Item(0, manager.defaultRadius()), manager.createTransformerItem(),
                panels.createItem("ancient"), panels.createItem("orange"));
    }

    /**
     * API for Aetherius Core's recipes (looked up by name): which of this plugin's items this is -
     * "generator", "generator_mk2", "transformer", "ancient_control_panel", "orange_control_panel" - or null.
     * ("blue_control_panel", its old name, is still accepted by customItem.)
     */
    public String customItemId(org.bukkit.inventory.ItemStack item) {
        if (manager == null || item == null) return null;
        if (manager.isMk2Item(item)) return "generator_mk2";
        if (manager.isGeneratorItem(item)) return "generator";
        if (manager.isTransformerItem(item)) return "transformer";
        String color = panels.colorOf(item);
        if (color != null) return color + "_control_panel";
        return null;
    }

    /**
     * API for Aetherius Core's recipes: makes one of this plugin's items. The ingredients are the crafting
     * grid (may be empty): a Mk2 made from a Mk1 keeps the Mk1's fuel and zone radius.
     */
    public org.bukkit.inventory.ItemStack customItem(String id, java.util.List<org.bukkit.inventory.ItemStack> ingredients) {
        if (manager == null || id == null) return null;
        int fuel = 0, radius = manager.defaultRadius();
        if (ingredients != null) {
            for (org.bukkit.inventory.ItemStack in : ingredients) {
                if (manager.isGeneratorItem(in)) {
                    fuel = manager.itemFuel(in);
                    radius = manager.itemRadius(in);
                    break;
                }
            }
        }
        return switch (id) {
            case "generator" -> manager.createItem(fuel, radius);
            case "generator_mk2" -> manager.createMk2Item(fuel, radius);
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

    /** Adds the Mk2 settings to a config.yml written by an older version (keeps its comments). */
    private void migrateMk2Config() {
        if (getConfig().isSet("mk2")) return;
        java.io.File f = new java.io.File(getDataFolder(), "config.yml");
        if (!f.isFile()) return;
        String nl = System.lineSeparator();
        try (java.io.FileWriter w = new java.io.FileWriter(f, true)) {
            w.write(nl + "# --- Added automatically by a RedstoneGenerator update ---" + nl);
            w.write("mk2:" + nl);
            w.write("  # how much fuel the Redstone Generator Mk2 burns compared to the Mk1 (0.5 = 50% less)" + nl);
            w.write("  fuel-multiplier: 0.5" + nl);
        } catch (java.io.IOException ex) {
            getLogger().log(java.util.logging.Level.WARNING, "Could not add the Mk2 settings to config.yml", ex);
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
            // /rgen give [mk1|mk2|transformer|ancient_panel|orange_panel] [player] (blue_panel = old name of ancient_panel)
            String what = args.length >= 2 ? args[1].toLowerCase(java.util.Locale.ROOT) : "mk1";
            if (what.equals("blue_panel")) what = "ancient_panel";
            boolean named = java.util.List.of("mk1", "mk2", "transformer", "ancient_panel", "orange_panel").contains(what);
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
                case "mk2" -> manager.createMk2Item(0, manager.defaultRadius());
                case "transformer" -> manager.createTransformerItem();
                case "ancient_panel" -> panels.createItem("ancient");
                case "orange_panel" -> panels.createItem("orange");
                default -> manager.createItem(0, manager.defaultRadius());
            };
            String name = switch (what) {
                case "mk2" -> "Redstone Generator Mk2";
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
        sender.sendMessage(Component.text("Usage: /" + label + " give [mk1|mk2|transformer|ancient_panel|orange_panel] [player]",
                NamedTextColor.YELLOW));
        return true;
    }

    @Override
    public java.util.List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length == 1) return java.util.List.of("give");
        if (args.length == 2 && args[0].equalsIgnoreCase("give"))
            return java.util.List.of("mk1", "mk2", "transformer", "ancient_panel", "orange_panel");
        return null;
    }
}
