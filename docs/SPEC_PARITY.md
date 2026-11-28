# ProjectRed 1.21.1 conformance

The target is the behavior and specifications of the newer ProjectRed for existing
content and future backports. Visual updates alone do not establish conformance.
Legacy behavior is not a reason to keep a conflicting mechanic. Preserve existing
identifiers and read old saves through compatibility code where possible.

The current comparison is pinned to `e631f983c9b31c79f04deffa92ae5e68468326a0`
on `Sumire-Labs/ProjectRed-Rescaled:1.21.1`. A future change of reference must be
recorded explicitly. Kappa's 1.12 port is an implementation reference; it does not
override the 1.21.1 specification or replace the Sumire dependency forks.

[KAPPA_AUDIT.md](KAPPA_AUDIT.md) records the complete pinned Kappa comparison.
Its identified omissions are addressed separately from the wider conformance
work below.

[COUNTERPART_REAUDIT.md](COUNTERPART_REAUDIT.md) corrects the generator's former
false absence classification. Its direct Core counterpart is now ported, and
the retained feature families have been reviewed across all reference modules.

[EXISTING_CONTENT_AUDIT.md](EXISTING_CONTENT_AUDIT.md) records the next comparison
pass, its power/lamp/Workbench/Exploration corrections and the remaining coverage.
Existing features without a direct newer counterpart are retained as extensions,
following the user's explicit preference. Their absence is not a removal request.

[FRAME_WORLDGEN_RECIPE_AUDIT.md](FRAME_WORLDGEN_RECIPE_AUDIT.md) records the frame
and crafting comparison. The user has explicitly exempted ore generation from
1.21.1 conformance: keep the existing 1.12 distribution, filters and retrogen
settings. Marble Cave generation also uses the existing 1.12 cave reformer.
Mining drops, Fortune and smelting follow the newer rules where ported.

## Current comparison

| Area | Implemented comparison | Remaining work |
| --- | --- | --- |
| Auto Crafter | 100-tick work, 1100 power draw per powered tick, unpowered pause, cancellation on invalid ingredients/output, idle plan cycling, three front states and rotated rendering; cached recipe feasibility, completion recheck, atomic output and remainders in storage; newer GUI, shift-click routing and storage-only automation | Test representative historical saves and third-party recipes |
| Project Bench | Per-tick excess storage, material shortage overlay, plan validation and writes, whole-recipe shift-click, same-item ingredient matching, actual tool and container returns, rotation and storage-only automation | Exercise more third-party recipe implementations and historical crafting plans |
| Deployer, Fire Starter, Block Breaker and Transposer | Clicked-face placement, device timing, hit position and entity-first use, supported fire placement, successful-break drop collection, machine mining properties and active textures | Third-party item and block callbacks, wider pneumatic networks and fire behavior for features introduced after Minecraft 1.12 |
| IC Workbench | Newer backend, perspective camera, layer navigation/storage, direct interaction zones and drag placement. Solid models for 20 gates, four I/O types and red alloy/insulated/bundled wires, with live component states and connected placement previews. Supported placed legacy runtimes migrate with preserved state and backups. | Real-save checks for other legacy codecs and manual conversion of legacy-only components/conflicting drivers. See IC_ENGINE_BACKPORT.md. |
| Lithography | 4096 nm rough wafer, standard 16x16 die at 64 nm, 50% defects and 16 total dies in production | Advanced processes remain unimplemented upstream; track actual upstream availability. Newer manufacturing currently assumes 16x16 even for a larger design; the GUI estimates from actual dimensions, following upstream |
| IC production tables | Native work durations, consumable and reusable inputs, cancellation, shift-click routes, horizontal placement, tool tier and menu-only access. Full-cube selection, collision and support around the 10/16-tall model. Old Printer/chip saves migrate into Packaging and recovery archives. In-progress work survives saves. | Exercise historical real saves |
| Pneumatic Tubes | Newer geometry, weighted exits, tie-only round-robin, bounce and backstuff return. Cyclic networks keep detours through eligible branches. Chunk refresh rebuilds connections and preserves cargo and export queues across unloaded boundaries. Old pipes and Filtered Importers migrate with recovery data. | Additional historical saves, third-party inventories and larger multi-machine throughput checks |
| Shared power and charging | Native capacitive network, conductor cache, Charging Bench rotation and storage, Battery Box transfer persistence and wooden properties, sided/unsided access and shift-click routing, and 100-watt Fabrication processing; old voltage/pending-current conversion | Wider multi-machine networks, other retained generators and historical saves |
| Smart Lamps | Reference color math and world/item palettes, fixed halo alpha, quantized lit faces, six orientations and renderer bounds/distance | Remaining recipes/drops and integration-specific adapters; Pulsar still needs its own Smart Lamp adapter |
| Illumar Lamps and multipart lights | Two-tick transitions, immediate placement state, glass properties, map palette, center-slot placement, redstone masks and sound | Third-party light integration and real saves with several old multipart lights sharing one block |
| Decorative walls / Exploration | Wall material properties, tool tiers, low/tall arms, post rules, selection, collision, and wall/gate/pane joins; gem/dust loot and Fortune, sickle combat attributes; raw tin/silver, storage recipes, Silk Touch and smelting; 1.12 ore and cave generation | Waterlogging and third-party wall tag equivalents, deferred deepslate ore variants and remaining tools |
| Frames | Reference movement costs/voltage trigger, connections, controllers, finalization, lifecycle and pause behavior; height/light/save updates; full descriptions and wider row codec | External tile-mover compatibility and historical saves; validate the native client/installed distribution for each change |
| Gate timing and chunk boundaries | Pinned sequential, bundled and array gate comparison. Comparator sampling and equal-input behavior, saved Timer phase, delayed bus updates and array gate initialization. Face, framed and bundled networks refresh when chunks enter or leave the server. | Large live networks and third-party signal providers beyond the chunk-boundary fixtures |
| Crafting | Static comparison and fixtures for 457 counterpart recipes, including the corrected Core generator mapping and 32 existing framed bundled cable recipes; retained-recipe checks, dynamic backpack dyeing and tool containers/repairs | Dependency-owned container behavior, custom machine recipes and real saved crafting plans |
| Other existing content | See the area-specific comparisons above | Compare machines, custom recipes, inventories, drops, GUI controls and automation. |

Old registrations now serve as save readers, aliases and retired configuration
items. They do not run the old routing or direct IC manufacturing systems. The
conversion map, recovery steps and behavior changes are described in
[LEGACY_SAVE_MIGRATION.md](LEGACY_SAVE_MIGRATION.md). Keep old identifiers readable
when subsequent ports retire content.

## Required evidence for subsequent ports

- Record the newer source revision and affected behavior: timings, power, recipe
  and inventory rules, I/O, state changes, persistence and user controls.
- Describe the conversion of existing IDs and NBT. Separate platform API
  adaptations from observable behavior differences.
- Verify the affected behavior in development and in the installed distribution;
  inspect client rendering and actual GUI interactions for visual changes.
- Keep unresolved differences in this file. Build and smoke-test success do not
  mean the entire mod matches 1.21.1.
