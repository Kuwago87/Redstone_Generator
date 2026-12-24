package me.tony.redstonegenerator;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.Sound;
import org.bukkit.Location;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

public final class GeneratorListener implements Listener {

    private final GeneratorManager manager;

    public GeneratorListener(GeneratorManager manager) {
        this.manager = manager;
    }

    // ---------- placing / breaking ----------
    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (manager.isTransformerItem(e.getItemInHand())) {
            manager.registerTransformer(e.getBlockPlaced());
            return;
        }
        if (manager.isCoreItem(e.getItemInHand())) {
            Block at = e.getBlockPlaced();
            ItemStack item = e.getItemInHand().asOne();
            Player p = e.getPlayer();
            // just after the event, once it's sure that the block was really placed
            org.bukkit.Bukkit.getScheduler().runTask(manager.plugin(), () -> {
                if (at.getType() != GeneratorManager.BLOCK || manager.isPlacedZpm(at)) return;
                Block station = manager.placeCore(at, item);
                if (station == null) {
                    p.sendActionBar(Component.text("A ZPM powers nothing on its own: place it on an Ancient ZPM Power Station.",
                            NamedTextColor.GOLD));
                    return;
                }
                boolean on = manager.isRunning(station.getLocation());
                p.sendActionBar(Component.text(on ? "ZPM connected. The station is running." : "ZPM connected, but it's depleted.",
                        on ? NamedTextColor.GREEN : NamedTextColor.RED));
                at.getWorld().playSound(at.getLocation(), on ? Sound.BLOCK_BEACON_ACTIVATE : Sound.BLOCK_BEACON_DEACTIVATE, 1f, 1.2f);
            });
            return;
        }
        if (!manager.isGeneratorItem(e.getItemInHand())) return;
        if (manager.isZpmItem(e.getItemInHand())) { // becomes a sticky piston
            Block at = e.getBlockPlaced();
            if (manager.isOldStationItem(e.getItemInHand()) && !manager.zpmFits(at)) { // it comes with a ZPM
                e.setCancelled(true);
                e.getPlayer().sendActionBar(Component.text("The Ancient ZPM Power Station needs a free block above it.",
                        NamedTextColor.RED));
                return;
            }
            ItemStack item = e.getItemInHand().asOne();
            Player p = e.getPlayer();
            // the world applies the placed block after this event, so build the station just after
            org.bukkit.Bukkit.getScheduler().runTask(manager.plugin(), () -> {
                if (at.getType() != GeneratorManager.BLOCK || manager.isGenerator(at)) return;
                manager.placeStation(at, item);
                if (!manager.hasZpm(manager.read(at)))
                    p.sendActionBar(Component.text("Now place a ZPM on top of the piston.", NamedTextColor.GOLD));
            });
            return;
        }
        manager.register(e.getBlockPlaced(), e.getItemInHand());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (manager.isEditing(p)) { // never break blocks while linking
            e.setCancelled(true);
            p.sendActionBar(Component.text("Finish linking first (left-click the generator).", NamedTextColor.RED));
            return;
        }
        Block b = e.getBlock();
        if (manager.isManagedSpot(b)) { // the hidden redstone block of a contraption
            e.setCancelled(true);
            p.sendActionBar(Component.text("That redstone block powers a contraption. Unlink it or switch the generator off.",
                    NamedTextColor.RED));
            return;
        }
        Block station = manager.stationOf(b);
        if ((station != null || manager.isPlacedZpm(b)) && !p.hasPermission("redstonegenerator.use")) {
            e.setCancelled(true);
            p.sendMessage(Component.text("You can't use this.", NamedTextColor.RED));
            return;
        }
        if (manager.isPlacedZpm(b)) { // unplugs it: the station stays, the ZPM keeps its charge
            ItemStack item = manager.takeCore(b);
            e.setDropItems(false);
            if (p.getGameMode() != GameMode.CREATIVE)
                b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.5, 0.5), item);
            return;
        }
        if (station != null) { // breaking a station's piston (or its head) takes all of it, the ZPM drops too
            e.setCancelled(true);
            ItemStack item = manager.dismantle(station);
            if (p.getGameMode() != GameMode.CREATIVE)
                b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.5, 0.5), item);
            return;
        }
        if (manager.isTransformer(b)) { // its generators just carry on alone
            manager.unregisterTransformer(b);
            if (p.getGameMode() != GameMode.CREATIVE) {
                e.setDropItems(false);
                b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.5, 0.5), manager.createTransformerItem());
            }
            return;
        }
        if (!manager.isGenerator(b)) return;
        ItemStack item = manager.dismantle(b); // also drops the fuel in the tank
        if (p.getGameMode() != GameMode.CREATIVE) {
            e.setDropItems(false);
            b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.5, 0.5), item);
        }
    }

    // ---------- clicking blocks ----------
    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        if (e.getAction() == Action.LEFT_CLICK_BLOCK) {
            handleLinkClick(e, p);
            return;
        }
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;

        Block b = e.getClickedBlock();
        if (b != null && manager.isTransformer(b)) {
            if (p.isSneaking() && !p.getInventory().getItemInMainHand().getType().isAir()) return;
            e.setCancelled(true);
            if (e.getHand() != EquipmentSlot.HAND) return;
            if (!p.hasPermission("redstonegenerator.use")) {
                p.sendMessage(Component.text("You can't use this.", NamedTextColor.RED));
                return;
            }
            p.openInventory(new TransformerGui(b.getLocation(), manager).getInventory());
            return;
        }
        if (b == null) return;
        Block station = manager.stationOf(b);
        if (station != null || manager.isPlacedZpm(b)) {
            onZpmClick(e, p, b, station);
            return;
        }
        if (!manager.isGenerator(b)) return;

        Material inHand = p.getInventory().getItemInMainHand().getType();
        if (GeneratorManager.isPrototypeMaterial(b.getType())
                && (inHand == Material.HONEYCOMB || inHand.name().endsWith("_AXE"))) {
            e.setCancelled(true); // no scraping or waxing: a prototype's copper shows its wear
            if (e.getHand() == EquipmentSlot.HAND) {
                p.sendActionBar(Component.text("Prototypes are repaired by crafting: the prototype + 2 copper ingots, "
                        + "a honeycomb and an amethyst shard.", NamedTextColor.GOLD));
            }
            return;
        }
        boolean holding = !inHand.isAir();
        if (p.isSneaking() && holding) return; // let the player place blocks against it

        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;

        if (!p.hasPermission("redstonegenerator.use")) {
            p.sendMessage(Component.text("You can't use this.", NamedTextColor.RED));
            return;
        }

        if (p.isSneaking()) { // quick pick-up (breaking it normally works too). Links are not kept.
            ItemStack item = manager.dismantle(b); // drops the fuel in the tank
            b.setType(Material.AIR);
            p.getInventory().addItem(item)
                    .values().forEach(left -> p.getWorld().dropItemNaturally(p.getLocation(), left));
            return;
        }

        manager.pruneStale(b);
        p.openInventory(new GeneratorGui(b.getLocation(), manager.read(b), manager).getInventory());
    }

    /** Right-click on a station (its piston, piston head or ZPM) or on a ZPM that isn't in a station (station = null). */
    private void onZpmClick(PlayerInteractEvent e, Player p, Block b, Block station) {
        if (e.useInteractedBlock() == Event.Result.DENY) return; // protected land
        ItemStack hand = p.getInventory().getItemInMainHand();
        boolean holding = !hand.getType().isAir();
        if (p.isSneaking() && holding) return; // let the player place blocks against it
        if (station != null && manager.isCoreItem(hand) && !manager.isPlacedZpm(b)
                && e.getBlockFace() == BlockFace.UP && !manager.hasZpm(manager.read(station))) return; // plugging a ZPM in
        if (station == null && holding) return;
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (!p.hasPermission("redstonegenerator.use")) {
            p.sendMessage(Component.text("You can't use this.", NamedTextColor.RED));
            return;
        }
        if (p.isSneaking()) { // quick pick-up: just the ZPM, or the whole station. As a real break, so land protection counts
            p.breakBlock(b);
            return;
        }
        if (station == null) {
            p.sendActionBar(Component.text("ZPM - " + manager.chargeText(manager.chargeOf(b)) + ". Place it on an Ancient ZPM "
                    + "Power Station or put it in a Gate's DHD.", NamedTextColor.GOLD));
            return;
        }
        manager.giveRefund(p, manager.read(station));
        manager.pruneStale(station);
        p.openInventory(new GeneratorGui(station.getLocation(), manager.read(station), manager).getInventory());
    }

    /** ZPMs are rare loot: a small chance in the chests of the ancient cities (zpm.loot in config.yml). */
    @EventHandler(ignoreCancelled = true)
    public void onLoot(org.bukkit.event.world.LootGenerateEvent e) {
        org.bukkit.configuration.file.FileConfiguration c = manager.plugin().getConfig();
        if (!c.getBoolean("zpm.loot.enabled", true) || e.isPlugin()) return;
        if (!c.getStringList("zpm.loot.tables").contains(e.getLootTable().getKey().toString())) return;
        if (Math.random() * 100 >= c.getDouble("zpm.loot.chance-percent", 3.0)) return;
        java.util.List<ItemStack> loot = new java.util.ArrayList<>(e.getLoot());
        loot.add(manager.createCore(manager.maxCharge()));
        e.setLoot(loot);
    }

    /** Left-click in edit mode: link/unlink the clicked block, or finish if it's the generator. */
    private void handleLinkClick(PlayerInteractEvent e, Player p) {
        Location tl = manager.transformerLinkSession(p);
        if (tl != null) {
            handleTransformerLinkClick(e, p, tl);
            return;
        }
        GeneratorManager.Edit edit = manager.editSession(p);
        if (edit == null) return;
        e.setCancelled(true); // never break the block you click while linking
        if (e.getHand() != EquipmentSlot.HAND) return;

        Block gen = edit.gen().getBlock();
        if (!manager.isGenerator(gen)) {
            manager.stopEditing(p);
            p.sendActionBar(Component.text("The generator is gone, edit mode ended.", NamedTextColor.RED));
            return;
        }
        if (e.getClickedBlock() == null) return;
        Block clicked = manager.generatorPart(e.getClickedBlock()); // any part of a station counts as the station

        if (clicked.equals(gen)) {
            manager.stopEditing(p);
            p.sendActionBar(Component.text("Finished linking.", NamedTextColor.GREEN));
            return;
        }

        if (edit.mode() == GeneratorManager.Mode.CONTROL) {
            handleControlClick(p, edit, gen, clicked);
            return;
        }

        boolean pulse = edit.mode() == GeneratorManager.Mode.PULSE;
        Block target = manager.normalize(clicked);
        if (!manager.isLinkable(target, pulse)) {
            String msg;
            if (manager.isControl(target) && target.getType() != Material.LEVER) {
                msg = "That's a control, not a contraption. Use \"Edit control links\": select it, then click the contraption it should switch.";
            } else if (!pulse && manager.isLinkable(target, true)) {
                msg = "That block needs a pulse. Use \"Edit pulse links\" for it.";
            } else if (pulse && manager.isExternal(target)) {
                msg = "That block can't take pulses. Use \"Edit continuous links\" for it.";
            } else if (pulse) {
                msg = "Only crafters, dispensers, droppers, pistons, doors, trapdoors, lamps, copper bulbs, rails and levers can be pulse-linked.";
            } else {
                msg = "Only doors, trapdoors, lamps, copper bulbs, rails, pistons and levers can be linked"
                        + (manager.externalNames().isEmpty() ? "." : " (plus blocks from " + String.join(", ", manager.externalNames()) + ").");
            }
            p.sendActionBar(Component.text(msg, NamedTextColor.RED));
            return;
        }
        GeneratorManager.State s = manager.read(gen);
        if (!manager.inZone(gen, s.radius(), target)) {
            p.sendActionBar(Component.text("Outside the zone (radius " + s.radius() + ").", NamedTextColor.RED));
            return;
        }
        if (!manager.isLinked(gen, target, pulse)) {
            if (manager.isLinked(gen, target, !pulse)) {
                p.sendActionBar(Component.text("Already linked as " + (pulse ? "continuous" : "pulse")
                        + ". Unlink it there first.", NamedTextColor.RED));
                return;
            }
            if (manager.isUsedAsControl(gen, target)) {
                p.sendActionBar(Component.text("That block is already used as a control. Unlink it in \"Edit control links\" first.",
                        NamedTextColor.RED));
                return;
            }
        }

        if (!manager.isLinked(gen, target, pulse) && !manager.mayLinkExternal(p, target)) {
            p.sendActionBar(Component.text("You can't link that - it belongs to someone else.", NamedTextColor.RED));
            return;
        }

        String refusal = manager.linkRefusal(gen, target, pulse);
        if (refusal != null) {
            p.sendActionBar(Component.text(refusal, NamedTextColor.RED));
            return;
        }
        boolean linked = manager.toggleLink(gen, target, pulse);
        manager.refreshLabels(p, gen);
        GeneratorManager.State after = manager.read(gen);
        int count = pulse ? after.pulseLinks().size() : after.links().size();
        p.sendActionBar(Component.text((linked ? "Linked" : "Unlinked") + " (" + count + " linked)",
                linked ? NamedTextColor.GREEN : NamedTextColor.GOLD));
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 1f, linked ? 1.4f : 0.8f);
    }

    /** Linking a transformer: left-click generators to link/unlink them, the transformer to finish. */
    private void handleTransformerLinkClick(PlayerInteractEvent e, Player p, Location tl) {
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;
        Block transformer = tl.getBlock();
        if (!manager.isTransformer(transformer)) {
            manager.stopEditing(p);
            p.sendActionBar(Component.text("The transformer is gone, linking ended.", NamedTextColor.RED));
            return;
        }
        if (e.getClickedBlock() == null) return;
        Block clicked = manager.generatorPart(e.getClickedBlock()); // any part of a station counts as the station
        if (clicked.equals(transformer)) {
            manager.stopEditing(p);
            p.sendActionBar(Component.text("Finished linking.", NamedTextColor.GREEN));
            return;
        }
        if (!manager.isGenerator(clicked)) {
            p.sendActionBar(Component.text("Left-click a Redstone Generator to link/unlink it, or the transformer to finish.",
                    NamedTextColor.RED));
            return;
        }
        GeneratorManager.TransformerLink r = manager.toggleTransformerLink(tl, clicked);
        int count = manager.transformer(tl).members().size();
        String msg = switch (r) {
            case LINKED -> "Linked (" + count + "/" + GeneratorManager.TRANSFORMER_SLOTS + ").";
            case UNLINKED -> "Unlinked (" + count + "/" + GeneratorManager.TRANSFORMER_SLOTS + ").";
            case FULL -> "This transformer already has " + GeneratorManager.TRANSFORMER_SLOTS + " generators.";
            case OTHER_TRANSFORMER -> "That generator is linked to another transformer. Unlink it there first.";
            case OUT_OF_RANGE -> "Too far: generators must be within " + manager.transformerRange()
                    + " blocks of the transformer.";
            case NOT_ALLOWED -> "The " + manager.titleOf(manager.read(clicked)) + " can't be linked to a transformer. Upgrade it to a Mk1.";
        };
        boolean good = r == GeneratorManager.TransformerLink.LINKED || r == GeneratorManager.TransformerLink.UNLINKED;
        p.sendActionBar(Component.text(msg, r == GeneratorManager.TransformerLink.LINKED ? NamedTextColor.GREEN
                : good ? NamedTextColor.GOLD : NamedTextColor.RED));
        if (good) p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 1f, r == GeneratorManager.TransformerLink.LINKED ? 1.4f : 0.8f);
    }

    /**
     * Control mode: click a control (plate, button, lever) or a contraption to select it, then click the other
     * kind to link/unlink. Clicking the same kind again switches the selection.
     */
    private void handleControlClick(Player p, GeneratorManager.Edit edit, Block gen, Block clicked) {
        GeneratorManager.State s = manager.read(gen);
        Block target = manager.normalize(clicked);
        GeneratorManager.BlockPos pos = GeneratorManager.BlockPos.of(target);

        boolean isControl = manager.isControlCandidate(gen, target);
        boolean isTarget = manager.isGateTarget(gen, target);
        if (!isControl && !isTarget) {
            p.sendActionBar(Component.text("Click a pressure plate, button, lever or observer, or a contraption already linked to this generator.",
                    NamedTextColor.RED));
            return;
        }
        if (!manager.inZone(gen, s.radius(), target)) {
            p.sendActionBar(Component.text("Outside the zone (radius " + s.radius() + ").", NamedTextColor.RED));
            return;
        }

        GeneratorManager.BlockPos sel = edit.selected();
        if (sel != null && sel.equals(pos)) { // click the selected block again: deselect
            edit.select(null);
            manager.refreshLabels(p, gen);
            p.sendActionBar(Component.text("Selection cleared.", NamedTextColor.GOLD));
            return;
        }

        Block selBlock = sel == null ? null : gen.getWorld().getBlockAt(sel.x(), sel.y(), sel.z());
        boolean selIsControl = selBlock != null && manager.isControlCandidate(gen, selBlock);
        boolean selIsTarget = selBlock != null && manager.isGateTarget(gen, selBlock);
        boolean selValid = selIsControl || selIsTarget;

        // Daisy chain: a linked control is selected and another control is clicked -> the new one switches
        // everything the selected one does. Automatic for a fresh control; sneak to do it to one already in use.
        if (selIsControl && isControl && manager.controlledCount(gen, selBlock) > 0
                && (p.isSneaking() || !manager.isUsedAsControl(gen, target))) {
            int added = manager.chainControl(gen, selBlock, target);
            manager.refreshLabels(p, gen);
            if (added > 0) {
                p.sendActionBar(Component.text("Chained: this control now also switches " + added + " contraption"
                        + (added == 1 ? "" : "s") + " of the selected one.", NamedTextColor.GREEN));
                p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 1f, 1.4f);
            } else {
                p.sendActionBar(Component.text("This control already switches everything the selected one does.",
                        NamedTextColor.GOLD));
            }
            return;
        }

        if (!selValid || selIsControl == isControl) { // nothing selected, or same kind: (re)select
            edit.select(pos);
            manager.refreshLabels(p, gen);
            p.sendActionBar(Component.text(isControl
                    ? (manager.controlledCount(gen, target) > 0
                        ? "Control selected. Click contraptions to link/unlink, or a new control to chain it."
                        : "Control selected. Now click the contraptions it should switch.")
                    : "Contraption selected. Now click the controls that should switch it.", NamedTextColor.LIGHT_PURPLE));
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 1f, 1.2f);
            return;
        }

        Block controlBlock = isControl ? target : selBlock;
        Block contraptionBlock = isControl ? selBlock : target;
        boolean linked = manager.toggleControl(gen, controlBlock, contraptionBlock);
        manager.refreshLabels(p, gen);
        p.sendActionBar(Component.text(linked ? "Control linked to the contraption." : "Control unlinked from the contraption.",
                linked ? NamedTextColor.GREEN : NamedTextColor.GOLD));
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 1f, linked ? 1.4f : 0.8f);
    }

    /** Levers and buttons: a lever linked to the generator switches it, and levers/buttons can be controls. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onControlUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND) return;
        if (e.useInteractedBlock() == Event.Result.DENY) return;
        Block b = e.getClickedBlock();
        if (b == null) return;
        if (b.getType() == Material.LEVER) {
            manager.syncFromLeverLater(e.getPlayer(), b);
            manager.controlChangedLater(b);
        } else if (Tag.BUTTONS.isTagged(b.getType())) {
            manager.buttonPressed(b);
        }
    }

    /** Pressure plates and observers: update the contraptions they control. */
    @EventHandler
    public void onRedstone(BlockRedstoneEvent e) {
        Block b = e.getBlock();
        Material m = b.getType();
        if (m == Material.OBSERVER) { // an observer pulse switches its contraptions on/off
            if (e.getOldCurrent() == 0 && e.getNewCurrent() > 0) manager.observerPulsed(b);
            return;
        }
        if (!Tag.PRESSURE_PLATES.isTagged(m)) return;
        if ((e.getOldCurrent() > 0) == (e.getNewCurrent() > 0)) return;
        manager.controlChangedLater(b);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        manager.stopEditing(e.getPlayer());
    }

    // ---------- GUI clicks ----------
    // Every click on the GUI is cancelled and handled by hand, so the tank can never be bypassed or duplicated.
    @EventHandler
    public void onTransformerClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder(false) instanceof TransformerGui gui)) return;
        if (!(e.getWhoClicked() instanceof Player p)) return;
        int raw = e.getRawSlot();
        ClickType click = e.getClick();
        boolean inTop = raw >= 0 && raw < TransformerGui.SIZE;
        if (inTop || click.isShiftClick() || click == ClickType.DOUBLE_CLICK) e.setCancelled(true);
        if (!inTop) return;

        Location tl = gui.location();
        GeneratorManager.Transformer t = manager.transformer(tl);
        if (t == null || !manager.isTransformer(tl.getBlock())) { p.closeInventory(); return; }

        if (raw == TransformerGui.SLOT_LINK) {
            p.closeInventory();
            manager.startTransformerLinking(p, tl);
            p.sendMessage(Component.text("Transformer linking: left-click Redstone Generators within "
                    + manager.transformerRange() + " blocks to link them (up to " + GeneratorManager.TRANSFORMER_SLOTS
                    + "), left-click one again to unlink. Left-click the transformer to finish.", NamedTextColor.YELLOW));
            return;
        }
        if (raw == TransformerGui.SLOT_MODE) {
            manager.setSequential(tl, !t.sequential());
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 1f, 1f);
        } else {
            int id = gui.memberAt(manager, raw);
            if (id < 0) return;
            if (click.isShiftClick()) {
                manager.unlinkFromTransformer(tl, id);
                p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 1f, 0.8f);
            } else {
                Location gl = manager.locationOf(id);
                World w = gl == null ? null : gl.getWorld();
                if (w == null || !w.isChunkLoaded(gl.getBlockX() >> 4, gl.getBlockZ() >> 4)
                        || !manager.isGenerator(gl.getBlock())) {
                    p.sendActionBar(Component.text("That generator isn't loaded right now.", NamedTextColor.RED));
                    return;
                }
                Block gb = gl.getBlock();
                GeneratorManager.State s = manager.read(gb);
                if (!s.active() && !manager.hasEnergy(gl, s)) {
                    p.sendActionBar(Component.text("Generator #" + id + ": " + manager.noFuelMessage(s), NamedTextColor.RED));
                    return;
                }
                manager.setActive(gb, !s.active());
                p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 1f, 1f);
            }
        }
        gui.refresh(manager);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder(false) instanceof GeneratorGui gui)) return;
        if (!(e.getWhoClicked() instanceof Player p)) return;

        int raw = e.getRawSlot();
        boolean inTop = raw >= 0 && raw < GeneratorGui.SIZE;
        ClickType click = e.getClick();
        if (inTop || click.isShiftClick() || click == ClickType.DOUBLE_CLICK) e.setCancelled(true);

        Block b = gui.location().getBlock();
        GeneratorManager.State s = gui.hosted() ? manager.hostedAt(gui.location())
                : manager.isGenerator(b) ? manager.read(b) : null;
        if (s == null) { p.closeInventory(); return; }

        if (inTop) {
            if (gui.hosted() && raw > GeneratorGui.TANK_LAST) return; // only a tank in here, no buttons
            if (raw >= GeneratorGui.TANK_FIRST && raw <= GeneratorGui.TANK_LAST) {
                int slot = GeneratorGui.tankIndex(raw, manager.tankSlots(s.id()));
                if (slot < 0) return; // a station has no tank, or it's a locked slot beside a prototype's tank
                if (click.isShiftClick()) {
                    manager.quickTake(p, s.id(), slot);
                } else if (click == ClickType.LEFT || click == ClickType.RIGHT) {
                    ItemStack cursor = p.getItemOnCursor().clone();
                    if (!cursor.getType().isAir() && manager.fuelValue(cursor) <= 0) {
                        p.sendActionBar(Component.text("Only amethyst shards, buds and clusters fit in the tank.", NamedTextColor.RED));
                    } else {
                        ItemStack result = manager.clickSlot(s.id(), slot, cursor, click == ClickType.RIGHT);
                        p.setItemOnCursor(result);
                        if (!cursor.getType().isAir() && cursor.equals(result)) {
                            p.sendActionBar(Component.text("Nothing more fits: slot limit " + manager.maxPerSlot()
                                    + ".", NamedTextColor.YELLOW));
                        }
                    }
                }
            } else if (raw == GeneratorGui.SLOT_POWER) {
                if (!s.active() && manager.burntOut(s)) {
                    p.sendMessage(Component.text("This prototype is burnt out. Break it and repair it by crafting "
                            + "(2 copper ingots, a honeycomb, an amethyst shard), or upgrade it to a Mk1.", NamedTextColor.RED));
                } else if (!s.active() && !manager.hasEnergy(b.getLocation(), s)) {
                    p.sendMessage(Component.text(manager.noFuelMessage(s), NamedTextColor.RED));
                } else {
                    manager.setActive(b, !s.active());
                    p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 1f, 1f);
                }
            } else if (raw == GeneratorGui.SLOT_RADIUS) {
                int step = click.isShiftClick() ? 10 : 1;
                int delta = click.isLeftClick() ? step : click.isRightClick() ? -step : 0;
                int r = Math.max(manager.minRadius(), Math.min(manager.maxRadius(s), s.radius() + delta));
                if (r != s.radius()) manager.setRadius(b, r);
            } else if (raw == GeneratorGui.SLOT_EDIT_CONT || raw == GeneratorGui.SLOT_EDIT_PULSE
                    || raw == GeneratorGui.SLOT_EDIT_CONTROL) {
                GeneratorManager.Mode mode = raw == GeneratorGui.SLOT_EDIT_PULSE ? GeneratorManager.Mode.PULSE
                        : raw == GeneratorGui.SLOT_EDIT_CONTROL ? GeneratorManager.Mode.CONTROL
                        : GeneratorManager.Mode.CONTINUOUS;
                if (mode == GeneratorManager.Mode.PULSE && !manager.limits(s).pulseLinks()) {
                    p.sendActionBar(Component.text("The " + manager.titleOf(s) + " can't pulse-link. Upgrade it to a Mk1.",
                            NamedTextColor.RED));
                    return;
                }
                p.closeInventory();
                manager.startEditing(p, b, mode);
                String msg = switch (mode) {
                    case PULSE -> "Pulse linking: left-click a crafter, dispenser, dropper, piston, door, trapdoor, lamp, "
                            + "copper bulb, rail or lever inside the zone to link it, left-click it again to unlink. "
                            + "Left-click the generator to finish.";
                    case CONTROL -> "Control linking: left-click a pressure plate, button, lever or observer, then the contraptions "
                            + "(already linked to this generator) it should switch. Click again to unlink. "
                            + "Left-click the generator to finish.";
                    case CONTINUOUS -> "Continuous linking: left-click a door, trapdoor, lamp, copper bulb, rail, piston or lever "
                            + "inside the zone to link it, left-click it again to unlink. Left-click the generator to finish.";
                };
                p.sendMessage(Component.text(msg, NamedTextColor.YELLOW));
                return;
            }
        } else if (click.isShiftClick() && e.getCurrentItem() != null) {
            // shift-click fuel from the player's inventory into the tank
            ItemStack current = e.getCurrentItem().clone();
            int inserted = manager.insert(s.id(), current);
            if (inserted > 0) {
                current.setAmount(current.getAmount() - inserted);
                e.setCurrentItem(current.getAmount() <= 0 ? null : current);
                p.playSound(p.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 1f);
            }
        }

        gui.refresh(gui.hosted() ? manager.hostedAt(gui.location()) : manager.read(b), manager);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        Object holder = e.getView().getTopInventory().getHolder(false);
        if (!(holder instanceof GeneratorGui) && !(holder instanceof TransformerGui)) return;
        for (int slot : e.getRawSlots()) {
            if (slot < GeneratorGui.SIZE) { e.setCancelled(true); return; }
        }
    }

    // ---------- explosions can't break generators, transformers or the hidden redstone blocks ----------
    private boolean protectedBlock(Block b) {
        return manager.isGenerator(b) || manager.isTransformer(b) || manager.isManagedSpot(b)
                || manager.isPlacedZpm(b) || manager.stationOf(b) != null;
    }

    // ---------- pistons move generators and transformers (data and all), never the hidden redstone blocks ----------
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        for (Block b : e.getBlocks()) {
            if (manager.blocksPiston(b, e.getBlock())) { e.setCancelled(true); return; }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        for (Block b : e.getBlocks()) {
            if (manager.blocksPiston(b, e.getBlock())) { e.setCancelled(true); return; }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtendDone(BlockPistonExtendEvent e) {
        if (e.getBlock().getBlockData() instanceof Directional d) manager.pistonMoved(e.getBlocks(), d.getFacing());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetractDone(BlockPistonRetractEvent e) {
        if (e.getBlock().getBlockData() instanceof Directional d) {
            BlockFace pull = d.getFacing().getOppositeFace();
            manager.pistonMoved(e.getBlocks(), pull);
        }
    }

    /** Nothing changes a generator block behind the plugin's back (axe scraping, lightning, endermen...). */
    @EventHandler(ignoreCancelled = true)
    public void onChangeBlock(EntityChangeBlockEvent e) {
        if (protectedBlock(e.getBlock())) e.setCancelled(true);
    }

    /**
     * Generators and transformers are only ingredients in their own recipes (Aetherius Core's or this
     * plugin's): a generator is still a netherite / copper block to vanilla crafting, and must not be broken
     * down into ingots.
     */
    @EventHandler
    public void onCraftGuard(PrepareItemCraftEvent e) {
        if (!(e.getRecipe() instanceof org.bukkit.Keyed keyed)) return;
        String ns = keyed.getKey().getNamespace();
        if (ns.equals("aetheriuscore") || ns.equals("aethieuscore") || ns.equals("redstonegenerator")) return;
        for (ItemStack st : e.getInventory().getMatrix()) {
            if (st != null && (manager.isGeneratorItem(st) || manager.isCoreItem(st) || manager.isTransformerItem(st))) {
                e.getInventory().setResult(null);
                return;
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        e.blockList().removeIf(this::protectedBlock);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        e.blockList().removeIf(this::protectedBlock);
    }
}
