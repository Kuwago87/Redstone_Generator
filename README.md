# Redstone Generator

A Paper plugin that adds an amethyst-fuelled **Redstone Generator** block. A
running generator powers the contraptions linked to it inside its zone -
doors, lamps, pistons, rails, crafters, dispensers... - and lets switches in a
control room turn single contraptions on and off. It is also the power source
for **Energy Force Field** and **The Gate** when those are installed.

Version **1.3.0** - Paper / Paper API **26.3**.

## Requirements

- Paper (or a Paper fork) for Minecraft / Paper API **26.3**
- JDK 25 and Maven 3.9+ to build
- Optional: the UD Refined resource pack for the menu skin

## Building

```
mvn clean package
```

The jar is `target/RedstoneGenerator.jar`. Drop it into `plugins/` and
(re)start the server.

## Getting started

1. `/rgen give [player]` (op / `redstonegenerator.admin`) gives a Redstone
   Generator item. Place it like a block (it's a netherite block).
2. **Right-click** the generator to open its menu. **Sneak + right-click** with
   an empty hand picks it up again (its links are not kept; tank fuel drops).
   Breaking it also gives the item back and drops the tank's fuel.
3. Put **amethyst** in the tank (top row) and switch it **on**.

**Pistons** can push and pull a generator (sticky pistons too). It keeps
everything: name, tank, on/off, zone and links. Links that end up outside the
zone after the move are dropped, like when you shrink the radius. The hidden
redstone blocks that power pistons and other devices still can't be moved.

## The menu

| Row | Slots |
|---|---|
| Top | **Fuel tank** - 9 slots, up to 64 items each (`tank.max-per-slot`) |
| Middle | free (the resource pack skin draws its artwork here) |
| Bottom | **Energy info** (first slot) - then Power, Zone radius, Continuous links, Control links, Pulse links |

- **Energy info**: hover the bottom-left slot - total energy (burning + in the
  tank), current load, time left at that load, and the crystal values. With
  the skin it's invisible (a blank item model from the pack); without it, it's
  an amethyst cluster.
- **Power**: switch the generator on/off.
- **Zone radius**: left-click +1, right-click -1 (`zone.min-radius` to
  `zone.max-radius`). Only blocks inside this cube can be linked, and other
  plugins' things inside it can be powered.

## Fuel and energy

Fuel is energy. Each crystal is worth (`fuel.*`):

| Shard | Small bud | Medium bud | Large bud | Cluster |
|---|---|---|---|---|
| 30 | 60 | 120 | 240 | 480 |

A running generator uses energy **every second, depending on its load**:

| What | Energy / second |
|---|---|
| Generator on, nothing connected | `energy.idle` (0.5) |
| Each linked block that is powered (continuous links that are on, and pulse links) | `energy.per-link` (0.1) |
| Energy Force Field: each raised field / beacon | see EFF's `power-draw.*` |
| The Gate: an open outgoing wormhole | see The Gate's `RedstoneGenerator.WormholeLoad` |
| The Gate: dialing | a one-time cost (distance based) |

Fractions carry over (0.1/s burns 1 energy every 10 seconds). A full tank of
clusters is 9 x 64 x 480 = **276,480 energy** - about 6 days idle, or ~6 hours
at a heavy 12 energy/s load. When the tank runs dry the generator switches
off and everything it powers turns off.

### Hoppers

A hopper **pointing into** the generator (from above or the side) feeds fuel
into the tank at vanilla hopper speed (one item every 8 ticks). Only amethyst
moves; a full tank leaves items waiting in the hopper; a hopper locked by
redstone doesn't feed. Turn it off with `hoppers.enabled: false`.

## Links

Click an **Edit ... links** button, then **left-click** blocks in the zone to
link / unlink them. **Left-click the generator** to finish. Linked blocks are
marked with particles while you edit.

- **Continuous links** - kept powered while the generator runs: doors,
  trapdoors, lamps, copper bulbs, rails, pistons, other plugins' blocks
  (force field lecterns and beacons, gate DHDs). A **lever** linked here
  switches the generator itself.
- **Pulse links** - pulsed every `pulse.interval-seconds` while it runs:
  crafters, dispensers, droppers, pistons, or anything from continuous mode.
  They need one free air block next to them.
- **Control links** - a pressure plate, button, lever or observer that
  switches **just one contraption** (a continuous or pulse link) on and off:
  click the control, then the contraptions it switches. Plate = on while
  pressed, lever = on while up, button / observer = each press flips it.

### Daisy-chaining switches

To add another switch for the same contraptions: in control mode select a
control that is already linked, then click a new control - it switches the
same contraptions. Sneak to chain onto a control that is already in use.

## Generator Mk2

An upgrade of the generator that **burns 50% less fuel** for the same load
(`mk2.fuel-multiplier`). It works exactly like the Mk1 (menu, links, zone,
tank, transformer).

- **One item, two blocks**: placing it puts a sticky piston (facing up) where
  you place it, with the generator on top. It needs a free block above.
- **The lift**: while the generator is switched off or out of fuel, the piston
  pushes it up; while it's running, the piston pulls it back down. Keep a
  third block of room above it.
- **Breaking** the generator, the piston or the piston head (or sneak +
  right-click with an empty hand) gives the Mk2 item back with its fuel and
  zone. Other pistons can't move a Mk2 or its piston.
- **Getting one**: with Aetherius Core installed, craft a Redstone Generator +
  a sticky piston (anywhere in the grid). The Mk2 keeps the generator's fuel
  and zone. Without Core: `/rgen give mk2 [player]` or the `/cb` menu.

## Transformer

A **Generator Transformer** (gilded blackstone, `/rgen give transformer
[player]`) links up to **5** generators so they share their load. Right-click
it to open its panel:

| Slot | What |
|---|---|
| Top row (centred) | One button per linked generator: amethyst in its tank, energy, the load of its own devices, what it's burning right now. **Click** turns it on/off, **shift-click** unlinks it |
| Bottom-left | **Network** (invisible with the skin - hover it): generators linked / on, total energy, total load, time left |
| Bottom | **Link generators** and the **Mode** switch |

- **Link generators**: click it, then left-click generators within
  `transformer.range` blocks (16, a cube like a zone) to link them; left-click
  one again to unlink it. Left-click the transformer to finish. A generator
  can be on only one transformer.
- **Mode: Balanced**: every linked generator that's on pays a share of the
  total load, by how much energy it has left, so they run dry together.
- **Mode: One at a time**: the first generator (leftmost button) that's on
  and has fuel pays for everything. When it runs dry the next one takes over.
  The ones waiting their turn don't burn any crystals (The Gate's dialing
  cost also comes from the one whose turn it is).
- Each generator keeps its own devices, zone and switch. A generator that runs
  dry **stays on** while another one on the transformer still has fuel, so its
  devices (and force fields / gates in its zone) keep running.
- Only generators that are **on**, loaded and in range share. Breaking the
  transformer just unlinks everything; nothing else is lost. Pistons can move
  transformers too.

## Other plugins

RedstoneGenerator offers a small API that other plugins call by reflection
(no compile dependency either way):

- **Energy Force Field** - fields need a running generator covering them,
  draw energy while raised, and their lecterns / beacons can be linked as
  contraptions (two-way: toggling the field by hand moves the switch).
- **The Gate** - the dialing gate needs a running generator, dialing costs
  energy by distance, an open wormhole draws energy, and a gate's **DHD**
  can be linked so a switch opens/closes the **iris**.

For plugin authors, on `RedstoneGeneratorPlugin`: `powersArea`,
`registerExternalTarget`, `setExternalState`, `describeGenerators`,
`registerLoadSource`, `availableEnergy`, `drawEnergy`.

## Menu skin (resource pack)

The generator window can use a custom background from the resource pack:
`assets/redstonegenerator/font/gui.json` pointing at
`textures/gui/container/generator.png` (176-wide 1x art on a 256x256 canvas),
plus `assets/redstonegenerator/items/blank.json` for the invisible energy
slot. The transformer window uses `textures/gui/container/transformer.png` the
same way (glyph `\uE001`, `gui.skin.transformer-glyph`). Players without the pack see a missing-character box - set
`gui.skin.enabled: false` if you don't push the pack to everyone.

## Permissions

| Node | Default | Grants |
|---|---|---|
| `redstonegenerator.use` | everyone | Open and use generators |
| `redstonegenerator.admin` | op | `/rgen give [player]`, `/rgen give transformer [player]` |

## Configuration (`config.yml`)

- `fuel.*` - energy per crystal
- `energy.idle` / `energy.per-link` - load per second
- `tank.max-per-slot` - items per tank slot (1-64)
- `hoppers.enabled` - hoppers feed the tank
- `pulse.interval-seconds` / `pulse.duration-ticks` - pulse links
- `zone.default-radius` / `min-radius` / `max-radius`
- `transformer.range` - how far a generator may be from its transformer
- `mk2.fuel-multiplier` - fuel the Mk2 burns compared to the Mk1 (0.5 = half)
- `gui.filler` - grey panes in unused slots (off while the skin draws them)
- `gui.skin.*` - font, glyph, shift, name position / colour, `info-model`

Older config files get new sections (like `energy`, `transformer` and `mk2`) added
automatically.

## Changes in 1.3.0

- **Generator Mk2**: one item that places a sticky piston with the generator
  on top. The piston lifts the generator while it's off or out of fuel and
  pulls it back down while it runs. It burns 50% less fuel
  (`mk2.fuel-multiplier`). `/rgen give mk2 [player]`, the `/cb` menu, or
  with Aetherius Core: craft a generator + a sticky piston (keeps fuel and zone).
- **Aetherius Core skins** for the Mk2 generator and its lift piston; the
  skins slide along when the lift moves.
- **The Gate's iris** no longer closes on its own when a generator is linked
  to a DHD, or after a restart (needs The Gate 3.3.2): without controls it
  stays as it is until switched by hand.

## Changes in 1.2.0

- **Transformer** (gilded blackstone): links up to 5 generators that share
  their load, balanced or one at a time, with its own panel.
- **Pistons** can move generators (and transformers), data and all.
- **Aetherius Core** (optional soft dependency): the menu skins only show while
  Aetherius Core sends players the Aetherius resource pack; without it the
  windows keep the plain look instead of missing textures.
- The generator and transformer show up in the CustomBlocks `/cb` menu and
  the Aetherius creative tab.

## Changes in 1.1.0

- **Energy system**: generators drain by load instead of 1 per second.
- **Bigger tank**: the whole first row (9 slots); the tank time limit
  (`tank.max-hours`) was removed - only the per-slot limit remains.
- **Hoppers** feed the tank.
- **Daisy-chaining** switches onto existing controls.
- **Menu**: all buttons on the bottom row, invisible energy-info slot,
  resource pack skin.
- **API for other plugins**: power checks, external contraptions with
  two-way sync, generator info, load sources and one-time energy draws -
  used by Energy Force Field and The Gate.
