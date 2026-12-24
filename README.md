# Redstone Generator

A Paper plugin that adds an amethyst-fuelled **Redstone Generator** block. A
running generator powers the contraptions linked to it inside its zone -
doors, lamps, pistons, rails, crafters, dispensers... - and lets switches in a
control room turn single contraptions on and off. It is also the power source
for **Energy Force Field** and **The Gate** when those are installed.

Version **1.5.0** - Paper / Paper API **26.3**.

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

## Generator tiers

| | Prototype | Mk1 | Mk2 |
|---|---|---|---|
| Block | copper (oxidizes as it wears) | netherite block | crying obsidian |
| Zone radius | up to 10 | up to 150 | up to 300 |
| Links | 4 in all, no pulse links | unlimited | unlimited |
| Power cap | 3 energy/s | 15 energy/s | none |
| Gate dial (one draw) | up to 100 energy (~4,000 blocks, same world) | up to 250 (same world + other worlds) | anything (other servers too) |
| Transformer | no | yes | yes |
| Tank | 3 slots | 9 slots | 9 slots |
| Wear | burns out | - | - |

All numbers are in `tiers.*` in config.yml.

- **Power cap**: a generator asked for more energy per second than its cap
  (its links plus force fields, wormholes...) **overloads**: it switches off
  with a message, and the menu shows "OVERLOADED". Link fewer things, share
  the load on a transformer (the caps of its generators add up), or upgrade.
- **Gate dials** bigger than the tier's `max-jump-energy` are refused (The
  Gate sees too little energy).

### The Prototype

The early-game generator: cheap, small and worn out by use.

- **Wear**: every unit of energy it delivers wears it. Its copper oxidizes
  stage by stage - fresh, exposed, weathered, oxidized (25% each) - and at
  100% it **burns out** and can't be switched on. The wear is kept on the
  item when it's picked up. Players nearby are warned at 90%.
- Its lifetime is `tiers.prototype.lifetime-energy` (20,000 energy: about
  two hours of an open wormhole, or ~300 short Gate jumps).
- **Repair** (crafting): the prototype + 2 copper ingots + a honeycomb + an
  amethyst shard = one stage (25%) less wear - burnt out ones too. Every
  repair lowers its maximum life by `repair-life-loss` (10%).
- Axes, honeycomb and lightning don't change its copper; only crafting does.

### Recipes (with Aetherius Core)

All shapeless, in Aetherius Core's config.yml. Upgrades keep the generator's
fuel and zone radius (up to the new tier's limit).

| Item | Ingredients |
|---|---|
| Prototype Generator | 4 copper ingots, 2 redstone, 2 amethyst shards, furnace |
| Prototype repair | a prototype, 2 copper ingots, honeycomb, amethyst shard |
| Generator Mk1 | a prototype (any wear), 4 redstone blocks, 3 amethyst blocks, netherite ingot |
| Generator Mk2 | a Mk1, nether star, 4 crying obsidian, 3 redstone blocks |
| Ancient ZPM Power Station | sticky piston, 2 gilded blackstone, 2 amethyst blocks, 4 redstone blocks (without a ZPM) |
| Generator Transformer | 4 copper ingots, 3 redstone, gilded blackstone, lightning rod |

Generators and transformers can't be used in any other recipe (a generator
is still a netherite / copper block to vanilla crafting).

## Inside a Gate's DHD

With The Gate, a generator can go inside a DHD instead of being placed: open
the dial menu and put it in the fourth row, first slot (owner and co-owners).
It powers only that gate, is always on, burns nothing while the gate is idle,
and keeps its tier's jump limit. Right-click it for its tank, left-click to
take it out. It can't join a transformer.

## The ZPM and the Ancient ZPM Power Station

A **ZPM** is a block with a huge charge (`zpm.charge`, 500,000 energy) that
can't be refilled. On its own it does nothing. It works in two places:

- **On an Ancient ZPM Power Station**: the station is a sticky piston. Place a
  ZPM on top of it and it connects and starts by itself. The station then
  works like a generator (menu, zone up to 150, links, transformer, no power
  cap - `tiers.zpm`), but without a tank. Each unit of energy takes only half
  a unit of charge (`zpm.drain.ancient-station`).
- **In a Gate's DHD** (generator slot), powering just that gate
  (`zpm.drain.dhd`).

Using it:

- A ZPM that powers nothing loses no charge, even while the station is on.
- **On or off**: it glows and sits down while the station is on. Switched off,
  the piston lifts it and it goes dark. Leave 2 free blocks above the station.
- **Taking it out**: break the ZPM. It keeps its charge, and the station keeps
  its links and settings. Breaking the station drops both.
- **Depleted**: with no charge left it cracks and the station switches off.
- **Gates**: a gate powered by a ZPM dials any gate on the server, at a capped
  price (see The Gate's `DialCost.ZpmMax`). This also works through a
  transformer; the ZPM itself pays.
- Explosions and other pistons can't break or move a ZPM or a station.

New ZPMs are rare loot in the chests of Ancient Cities that haven't been
opened yet (`zpm.loot`, 3% per chest). There is no recipe by default; with
Aetherius Core you can add one with the result `RedstoneGenerator:zpm`. Admins:
`/rgen give zpm [player] [charge in %]` and `/rgen give zpm_station [player]`.

**Updating**: stations from before the ZPM block each get a full ZPM (one in a
DHD becomes a ZPM), and their crystals are given back when they're opened,
broken or taken out. The old data is kept in `generators.yml.before-zpm` and
`tanks.yml.before-zpm`.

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
`registerLoadSource`, `availableEnergy`, `drawEnergy`, `zpmEnergy`,
`drawZpmEnergy`.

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
- `zone.default-radius` / `min-radius` (the max radius is per tier now)
- `tiers.*` - what each generator tier can do (radius, links, power cap, Gate dials, tank, prototype wear)
- `transformer.range` - how far a generator may be from its transformer
- `zpm.*` - the ZPM: its charge, how fast it drains, and the loot chests it turns up in
- `gui.filler` - grey panes in unused slots (off while the skin draws them)
- `gui.skin.*` - font, glyph, shift, name position / colour, `info-model`

Older config files get new sections (like `energy`, `transformer`, `tiers` and `zpm`) added
automatically.

## Changes in 1.5.0

- **The ZPM block**: ZPM stations run on a ZPM placed on their piston instead
  of amethyst. `/rgen give zpm` gives the ZPM now, `zpm_station` the station.
- **Generator inside a DHD** (The Gate 3.4.0): any tier can sit in the dial
  menu and power just that gate.
- **ZPM dialing** (The Gate 3.4.0): a gate powered by a ZPM can dial any gate.
- An overloaded generator no longer loses the crystal it was burning.

## Changes in 1.4.0

- **Generator tiers**: the early **Prototype** (copper, wears out and
  oxidizes, repairable), the **Mk1** and a new late-game **Mk2** (crying
  obsidian) - with zone, link, power cap and Gate dial limits per tier.
- The 1.3.0 Mk2 (piston lift) is now the **Ancient ZPM Power Station**.
- **Power cap / overload**, `/rgen give prototype|mk1|mk2|zpm`, radius
  buttons step by 10 with shift-click.
- **Recipes** for every generator and the transformer (Aetherius Core), and
  generators can no longer be crafted back into ingots.
- **Control panels**.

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
