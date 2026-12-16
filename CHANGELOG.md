# Changelog

## [Unreleased]

## [4.10.0-beta] - 2026-12-17

### Added

- Add 1.21.1 raw tin and silver, their storage blocks and textures, and the mining, crafting and smelting chain. Use the existing 1.12 ore distribution.
- Add the sixteen colored Framed Bundled Cables, with 32 counterpart recipes including recoloring.
- Add the 1.21.1 "Logic Lights" option to stop gates emitting light.
- Add the 1.21.1 Workbench compile tab with a 3D view, Stack/Tree/Problems panels and step in/out, plus problem details, IC item and wafer tooltips, tab status dots and the full yield calculator.
- Add a moving tile-entity render callback and movement status to the Relocation API.

- Convert old transport, Filtered Importer and IC production saves, with recovery archives for saved contents and settings.
- Add the newer perspective Workbench camera, animated layer navigation, direct interaction zones and freehand wire placement.
- Migrate supported placed legacy ICs to the new simulator with running state, phase, input edges and pending pulses preserved; retain recovery copies and compatibility reasons.

- Port the 1.21.1 IC compiler and simulator, including 20 gates, staged compilation and synchronized compile trees/problems.
- Add full-width Bundled Bus I/O and channel controls to the Workbench.

- Add Illumar Smart Lamps with mixed bundled-channel colours, variable brightness and six placement orientations.
- Add Plotting, Lithography and Packaging Tables for IC production, with photomasks, rough silicon wafers and dies.
- Add Pneumatic Tubes with cached graph routing, item-flow rendering, link particles and sounds; old pipe registrations migrate into this network.

### Changed

- Require MrTJPCore Rescaled 3.1.0-beta and CBMultipart Rescaled 3.3.0-beta or newer.
- The mod list shows the parent mod as ProjectRed Rescaled, with the MIT license and a Submit bug link on every module.
- Maven coordinates are now `mrtjp.projectred:projectred`, with the MCP jar as the main artifact and `srg` and `sources` classifiers.
- Blocks moved by frames collide and are targeted where they are drawn during the move.
- Bus Input Panels and Segment Displays no longer emit light; the Timer and Counter GUIs use the 1.21.1 textures and the Timer GUI closes when its gate is removed.
- Batteries keep enchantments and names when they charge or drain; Recipe Plans show a translated result or a damaged-recipe warning.
- Use the 1.21.1 display names Transposer, Deployer, Frame Actuator, Auto Crafter and Empty Battery. Registry IDs are unchanged.
- Pneumatic Tubes use the 1.21.1 breaking strength, and backpacks always show their fill level.

- Match 1.21.1 selection, collision and attachment support on the three IC production tables.
- Align Project Bench and Auto Crafter ingredient matching, container returns and crafting output handling with the 1.21.1 reference.
- Match pneumatic route and round-robin choices on open branches. Keep blocked cargo and machine queues at unloaded chunk boundaries, then resume on reconnection.
- Match 1.21.1 decorative wall arm heights, post rules, collision boxes and selection outlines.
- Use the 1.21.1 solid Workbench gate and wire models, including I/O mode controls, live signals, pointers and translucent placement previews.
- Match 1.21.1 placement, breaking properties, inventory boundaries and shift-click routes for the three IC production tables.
- Match Illumar Lamp redstone delays and map colors. Reserve the center multipart slot for fixtures, lanterns, cage lights and fallout lights.
- Align Deployer targeting and click handling, Fire Starter ignition, Block Breaker drops, and machine mining properties with the 1.21.1 reference.
- Align Project Bench ingredient previews, excess storage, and plan transfers. Match shift-click and automation access on the Bench, Auto Crafter, Battery Box and Charging Bench.

- Restore Timer phase on chunk reload and preserve delayed gate output updates across saves. Match 1.21.1 Comparator behavior on equal inputs and its sampling through solid blocks.
- Refresh gate and wire connections and signals when chunks load or unload. Skip unloaded neighbors and keep the actual source position in redstone notifications.

- Correct the Electrotine Generator counterpart mapping to Core and align its 120 V target, fuel order, recipe, placement, material, light and GUI transfers with 1.21.1.
- Preserve old generator IDs/NBT and persist fuel/storage changes; record the retained-feature re-audit and verify the retained recipe set.
- Match native tin/silver block strength and blast resistance, including their retained wall variants.

- Align frame mover costs, voltage triggering, controller callbacks, finalization, pause behavior and full state synchronization with the pinned reference.
- Preserve moved inventories and scheduled ticks; refresh heights, light and chunk saves; cancel obstructed/unloaded moves without animation markers.
- Update 62 existing static recipes and 16 backpack dye recipes; preserve independent NBT and match crafting-tool wear, repair ingredients and saw enchantability.
- Keep existing 1.12 ore generation as an explicit policy exception; align silver smelting XP to 0.7.

- Match the 1.21.1 power conductor model, preserve old voltage and pending current, and refresh replaced conductor connections.
- Update Charging Bench capacity, round-robin charging, output movement and side access; persist Battery Box energy transfers.
- Adapt retained Solar Panels to the new power network with stable machine capacitance and a 250-watt generation basis.
- Correct Plotting, Lithography and Packaging power draw to 100 watts per work tick.
- Match world/item halo palettes and bundled-color composition, including dim Smart Lamp inputs.
- Use the newer Bundled Bus I/O models, UVs and channel panel in the Workbench; align panel LED orientation.
- Match wall material properties/tool tiers/sounds, ore Fortune drops and sickle combat attributes; preserve legacy-only features.
- Prevent long Sequencer periods from overflowing output and pointer calculations.

- Retire old routing, Filtered Importer and single-step IC manufacturing recipes while keeping their save readers.
- Use the 1.21.1 copper/glass-pane tube recipe and Transposer transfer rules.
- Use modern compiled targets throughout IC production and new fabricated-gate runtimes, retaining legacy drawing readers.
- Persist large engine JSON as bounded compressed NBT and preserve two-tick IC input latching.
- Update integration fixtures to the Sumire Scala 3.10 revisions and their client random-tick fix.

- Align Auto Crafter work time, power consumption, plan cycling, GUI and appearance states with 1.21.1.
- Adapt the newer IC Workbench tabs and tool palette, with manual/automatic compilation and compile diagnostics.
- Use the newer Pneumatic Tube geometry and atlas for all connection shapes.
- Align basic lithography with the newer 4096nm wafer and fixed 16x16 production footprint.

- Backport 71 updated 1.21.1 textures for machines, mineral blocks, materials, tools, gem armor, backpacks and the IC perfboard.

- Migrate Minecraft 1.12.2 ProjectRed to Cleanroom, Java 25 and Scala 3.10.
- Use CleanroomDevEnv-derived builds and Cleanroom userdev mappings.
- Compile modules as Gradle subprojects and distribute one runtime jar.
- Use Sumire Labs MrTJPCore Rescaled and CBMultipart Rescaled dependencies.
- Add Maven/CurseForge/Modrinth release workflows and isolated integration verification.

### Fixed

- Preserve extended device-buffer counts and unreadable records, and retain recovery leftovers in full creative inventories.
- Send converted tile descriptions after the corresponding block update to avoid stale-client packet decoding errors.
- Fix a crash when placing Pneumatic Tubes from their item.
- Restore machine, lamp, frame and framed-wire particles; use the lamp's actual color and lit state.
- Localize GUI labels, routing-chip tooltips and server messages, preserving custom item names and adding Japanese translations.
- Correct Chinese inverted fallout-lamp names and add the missing fabrication-machine model fallback.
- Replace the deprecated JEI plugin base class with its supported interface.

- Keep layered drawings, vertical wire connections and layer-specific edits intact across saves and synchronization.
- Restore IC drawing alpha and GL state during layer transitions; keep analog zero-input levels consistent with the newer implementation.

- Route blocked pneumatic deliveries into backstuff buffers after checking ordinary destinations.

- Let decorative walls join vanilla walls and fence gates while retaining their existing variants and save IDs.

- Preserve machine payload NBT, counts and queue order when loading.
- Recover wire flags after exceptions and release pooled world references on shutdown.
- Handle crafting chips without output items.
- Adapt tile actions and Relocation configuration arrays to MrTJPCore Rescaled.
- Preserve hidden barrel items and stop non-progressing insertion loops.
- Correct Cleanroom keyboard handling, IC Printer rendering and dynamic fallback models.
- Restore IC Workbench clipping state after tooltip errors.
- Align compatibility metadata/API with the historical `projectred-compat` ID.
- Prevent stale Scala Mod annotation versions after Git-version changes.
- Release temporary IC Printer renderer world/entity references.
- Execute IC scheduled events at their deadlines and preserve callback rescheduling.
- Close tile inventory windows when the player leaves range or the tile is removed.
- Avoid server stalls when compiling dense IC wire networks (upstream #1747).
- Preserve actual tool wear/NBT in crafting remainders and roll back unsuccessful crafts (upstream #1580).
- Use numeric narrowing rather than runtime casts when restoring bundled digital signals.
- Preserve all 16 bus channels through saves and repair legacy converter outputs after resampling.
- Refresh and persist Counter GUI edits and honor two-tick Timer/StateCell interval reductions.
- Finish Synchronizer pulses after reset and retain falling-edge feedback inputs.
- Preserve boundary-tick AND Cell/Stacking Latch pulses and migrate legacy input snapshots.
- Clamp IC Counter starting values to the validated maximum when editing its settings.
- Compress large IC data in transit so blueprints, printed chips and placed gates fit the NBT network limits.
