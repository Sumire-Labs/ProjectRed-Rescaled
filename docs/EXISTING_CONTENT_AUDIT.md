# Existing-content comparison

Reference: `Sumire-Labs/ProjectRed-Rescaled:1.21.1` at
`e631f983c9b31c79f04deffa92ae5e68468326a0`. This pass uses the source and
generated data at that revision. It does not change the reference or introduce
new-version-only content.

The working branch is `cleanroom`. The earlier migration and Kappa audit remain
applicable. This comparison found further differences, so those earlier results
must not be read as certification of full 1.21.1 conformance.

The subsequent [frame/world-generation/recipe comparison](FRAME_WORLDGEN_RECIPE_AUDIT.md)
covers movement and static crafting in more detail. The user has now explicitly
chosen to retain 1.12 ore generation as an exception to the reference policy.

## Differences addressed in this pass

| Area | Reference and resulting behavior | Evidence |
| --- | --- | --- |
| Shared power network | `core/power/PowerConductor.java`: capacitive voltage integration, resistance-based current exchange from the higher-voltage endpoint, signed power application and insufficient-power guard. Machine capacitance is 160; low-load wire capacitance is 16; resistance is 0.01. Retire the old inductive exchange model. | Tick-order/current checks, positive/negative power, insufficient draw, 65,536-tick clock jump, and a placed machine connected to a face power line. |
| Conductor cache | Invalidate on neighbor/part changes and reject replaced tiles and removed parts. Cache empty connections without rebuilding the whole network lookup for every vacant connection every tick. | Lookup counts for empty slots, same-position tile replacement, actual multipart discovery and removal. |
| Power-save conversion | Keep settled voltage. Convert pending old current using its old reciprocal capacitance so the pending voltage change survives. Save the original power fields under `legacy_power`, together with the new `power_format`, `vCap` and `iCap`. Subsequent loads use the new values without repeating conversion. | Machine and wire legacy NBT, save before applying pending current, repeated reload, and original-field backup checks. |
| Charging Bench | `expansion/tile/ChargingBenchBlockEntity.java`: 8,000 storage, conductor target 600 and skim speed 100, ten watts per stored unit, fifteen units of item charge per selected slot. Visit one of eight input slots per tick. Fully charged items move down even with zero storage. UP exposes inputs; every other face exposes outputs. | Round-robin charging, full-item movement without power, partial output insertion, signed-byte cursor load, side access, conductor draw and chunk persistence. |
| Battery Box | `expansion/tile/BatteryBoxBlockEntity.java`: retain 8,000 capacity, 900/800 conductor targets, skim speed 100, 1,000 watts per stored unit and item transfer speed 25. Process `IChargable` items already in slots while normal insertion remains battery-only. Persist conductor/storage transfers and clamp negative stored power on load, placement and tick. | Real item charging/discharging, energy-only dirty state and negative saved/runtime storage checks. |
| IC production | `fabrication/tile/{Plotting,Lithography,Packaging}TableBlockEntity.java`: draw 100 watts per work tick. The earlier port incorrectly used the Auto Crafter's 1,100 watts. Durations remain 200/1,200/400 work ticks. | Full manufacturing chain, progress save/reload, measured pending current, output blocking/cancellation and continuously supplied long jobs. |
| Lamp halos | `core/client/HaloRenderer.java`: brightness-adjusted wool palette, sequential bundled-channel composition, fixed alpha 0xA0, and separate world/item white brightness. Apply the same palette to fixed-color halos. | Golden results from the unchanged reference color methods for all sixteen colors, mixed/full-channel inputs and low signal strengths; native client renders. |
| Smart Lamp | `illumination/{tile,client}/IllumarSmartLamp*`: block light and lit faces use maximum channel divided by seventeen. Signals 1..16 still submit a halo. Match the 256-block renderer distance, expanded render bounds and inset item cube. | Six placement orientations, equal-brightness color updates, NBT/network round trips, low-strength input and actual world/item rendering. |
| Workbench Bundled Bus I/O | `integration/client/GateModelRenderer.RenderBundledBusIOGate`: base, bundled connector, cable/box and sixteen-channel signal panel. Use the reference meshes and atlases, mode-specific panel orientation, and rotation-correct cable UVs. Solid models include their own base height. | Native GUI, all four rotations, channel-15 mouse action reaching simulation, focused model screenshot, and layer navigation. Asset provenance is in `TEXTURE_BACKPORTS.json`. |
| Signal panels | `GateComponentModels.SignalPanelModel`: rotate the LED grid with its housing. The old implementation rotated one by an extra half turn. | Shared renderer source comparison and Workbench rendering. |
| Sequencer | `integration/part/ComplexGatePart.Sequencer`: use `period * 4L` for the output cycle. Use the same width and double-precision phase calculation in both gate renderers. | Output checks at all four boundaries with an `Int.MaxValue` period. |
| Decorative blocks/walls | `exploration/init/ExplorationBlocks.java` and generated tool tags: walls inherit their base variant's hardness, blast resistance and sound. Stone, tin, copper and Electrotine variants require stone-tier picks; gem/silver variants require iron. Gem/metal placement/break sounds use metal. | All existing wall variants: hardness, resistance, harvest level, sound, state/drop preservation and wall/fence-gate connections; native wall rendering. |
| Gem and Electrotine ore | Generated exploration loot tables: gems drop uniformly 1..2; Electrotine drops uniformly 1..8. Apply the ore-drops Fortune multiplier after the base count, rather than the old capped random count. | Seeded drop sequences at Fortune 0 and 3 for all four ores, XP ranges and preserved ore metadata. |
| Sickle combat attributes | `exploration/init/ExplorationItems.java`: base attack modifier 1 and speed -2.8. Tool material durability/speed/damage/enchantability and gem armor material values already agree. | Equipped-stack attribute checks for the three gem sickles; source comparison of all three gem tool/armor materials. |

Power conversion preserves operating voltage and pending voltage change; it is
not an assertion that old and new networks contain the same calculated joules.
The old inductance/flow history is archived rather than replayed through the new
solver. Conductor charge/flow display fields and existing item storage remain
readable. Restored pending current is applied on the first voltage access, as in
the reference conductor loader.

## Comparisons that did not require a mechanic change

- Auto Crafter's 100-tick work and 1,100-watt draw agree with the pinned source.
  Its independent idle/start and continue-work branches intentionally execute in
  the same tick. Replacing them with `else` would change the reference timing.
- The simple gate family has matching masks, Boolean output rules, disabled-side
  configurations and two-tick scheduling: OR, NOR, NOT, AND, NAND, XOR, XNOR,
  Buffer, Multiplexer, Pulse, Repeater, Randomizer, Transparent Latch, Light
  Sensor, Rain Sensor and Decoding Randomizer. Repeater delays and randomizer
  re-scheduling agree. This source comparison does not replace a full in-world
  propagation audit.
- Gem tool material and armor defense, toughness, durability and enchantability
  values agree. Wool Gin remains a 128-use crafting tool.
- Existing Block Breaker still uses the iron-tier limit and its configured rear
  pneumatic output. Its diamond variant is retained as an extension. The pinned
  breaker also leaves fake-player/inventory-drop handling unfinished; this pass
  does not claim to resolve that upstream limitation.

## Existing features retained

The Electrotine Generator absence claim in this pass was incorrect: its 1.21.1
counterpart is in Core. It is now compared and aligned while keeping the old
Expansion ID. [COUNTERPART_REAUDIT.md](COUNTERPART_REAUDIT.md) supersedes that
classification and records the complete retained-feature recheck.

The user requested that existing features without a direct 1.21.1 counterpart
remain available. Electric Furnace, Solar Panel, Teleposer,
Barrel, the diamond breaker and legacy-only decorative variants remain existing
extensions. No direct successor has been established for each of them. Absence
from the reference is not a removal instruction.

Solar Panel keeps its daylight/weather/orientation/visibility factors and 100 V
ceiling. Its former peak 2.5 A at that ceiling supplies a 250 W generation basis
through the new power API. It uses the stable machine capacitance of 160; treating
the old reciprocal-capacitance override as a new capacitance would destabilize
multi-connection networks. A connected manufacturing-load check verifies useful
generation and night-time shutdown. This is an adaptation of a retained extension,
not a claim that 1.21.1 defines a Solar Panel. Its save conversion uses its own old
reciprocal-capacitance value.
Sickle area harvesting and Athame's special attack remain available: their
reference classes contain unfinished or absent equivalents of those mechanics.
These retained abilities are extensions, not claims that the reference implements
them. The earlier approved pipe, Filtered Importer and Printer migrations are
unchanged by this policy.

## Remaining comparisons and platform limits

This is a completed comparison pass, not completion of the whole existing-content
audit. Continue these before prioritizing new-version-only additions:

- Exercise larger gate and wire networks and third-party signal providers beyond
  the sequential, bundled and array timing and chunk-boundary regression fixtures.
  The follow-up comparison and fixes are recorded in [REVIEW_LOG.md](REVIEW_LOG.md).
- The follow-up reviewed Project Bench, Deployer, Fire Starter and the shared
  Expansion inventory paths. Continue third-party interaction and custom crafting
  checks, external frame tile movers and other machine automation/GUI paths.
- Continue custom machine-recipe/drop and dependency-owned crafting-remainder
  comparisons after the static crafting pass. Tin and silver raw-item loot depends on adding the newer raw
  items; existing metal ores keep dropping their blocks until that connected
  change is implemented. Do not introduce unusable drops by changing only half
  the chain.
- Ore generation distributions are compared and intentionally retained under the
  user's 1.12 exception. A full newer Marble Cave carver remains outstanding;
  Volcano and existing filters/retrogen are retained. New deepslate/raw-metal content remains deferred.
- Modern vanilla walls have low/tall connections, different post/shape rules and
  waterlogging. The current wall implementation retains 1.12 wall geometry and
  state encoding while fixing material properties and connections. Full modern
  wall geometry is still outstanding.
- Most IC component art outside the new Bus I/O still uses the legacy flat
  Workbench renderer. The native solid Bus I/O is now implemented; this does not
  establish model parity for every IC gate and wire.
- Validate historical real saves beyond the documented synthetic migration
  fixtures. No user production world was modified during these checks.

The distribution still contains the same ten logical mod IDs in one jar.
Successful compilation, server checks and native-client checks certify their
tested paths; they do not certify every row listed as remaining above.
