# Autonomous review

## User direction

This review phase ended when the user returned. They then authorized Smart Lamp,
the Fabrication production chain and pneumatic transport backports. Feature work
continues from this reviewed baseline and is documented in MIGRATION.md.

New feature backports are deferred until the user returns and says they are home.
Discuss Smart Lamp, the pneumatic replacement, Fabrication production machines and
newer-version module changes then. Until that message, review the implemented migration,
reproduce defects, fix them, verify and commit. Do not publish releases or expand the
feature scope. If a problem cannot be resolved with reasonable confidence, record the
reproduction, attempted fixes and remaining uncertainty before stopping.

## Review focus

- Fabrication editing packets and scheduled events after the MrTJPCore API migration.
- Queue/inventory save behavior and overridden wrapper contracts.
- Version generation, aggregate jar contents and module dependencies.
- Repeatable verification and release workflows, including clean/repeated runs.

Findings and verification results are appended with each repair commit.

## IC scheduled events

Reproduced `IC event fired before its deadline` in a running development server.
The scheduler compared deadlines in reverse. It also removed entries after executing
callbacks, discarding a callback's new schedule, and retained schedules at removed
component positions.

Corrected the comparison, snapshot due entries, consume each old entry before its
callback, and cancel entries when a component is removed/replaced. Added in-game
checks for early/on-time/late delivery, exactly-once execution, self-rescheduling and
replacement-component isolation. Development and installed-distribution server
verification both passed through `.github/scripts/verify.ps1 -Production`.

## Tile container lifetime and distance

Reproduced `Distant Project Bench inventory container remained usable`. Custom tile
packet guards did not protect vanilla window clicks because the inherited library
container always allowed interaction. Added a shared tile-bound container and applied
it to the machine, Project Bench, Filtered Importer, IC Printer and IC Workbench windows.
Portable/item containers remain independent of tile coordinates.

In-game checks cover valid nearby access, leaving/returning to range and block removal.
The client check now opens an actual server-side Project Bench, waits for block sync,
verifies that its GUI reaches the client, then teleports the player away and checks
that the server closes the window. That client verification passed alongside all
472 item variants and the IC Workbench render checks.

## Dense IC wire search — upstream #1747

The reported 32x32 dense blueprint was reproduced with 900 wire tiles. The original
channel search spent over 60 seconds in `List.contains` and triggered the server
watchdog. Its repeated pending-list scans/copies and per-direction duplicate states
are replaced with a queue and a set of discovered position/colour/propagation-group
states. Every port in a group is still recorded, and crossed groups remain distinct.

The same channel-search fixture takes about 45–63 ms in development after the repair.
Checks cover separated white/black bundled channels, crossed propagation groups,
agreement between topology/channel searches, all 3,600 dense-network ports, complete
input/output simulation and the same simulation after NBT save/reload. Timings describe
this fixture, not a general performance guarantee.

## Crafting remainders — upstream #1580

Reproduced incorrect tool wear using a recipe whose planned tool has damage 5 and
the actual stored tool has damage 37 plus identifying NBT. The returned tool was based
on the plan. Ingredient matching now keeps independent copies of actual accepted
ingredients for remainder calculation, adapting the intent of upstream d2957e7.
Crafting restores storage/grid state when ingredients, output capacity or recipe
evaluation fail, including shared stack references from `copy=false` storage loads.

Development and installed servers passed checks for actual wear/NBT, two successive
crafts, missing ingredients, partial output insertion and a throwing remainder recipe.
The graphical test also performed a real client/server Project Bench log-to-planks
craft and verified server consumption/result counts before the out-of-range close.
The item gallery now advances only after its page has rendered, and the isolated
client fixture disables pause-on-focus-loss to prevent background verification stalls.

## IDE output in subprojects

The IDE generated `bin/main` bytecode directories in the new modules. The legacy
root-only `/bin/` exclusion did not cover them. Ignore module `bin` output directories
alongside module `build` output; no generated binaries were added to the repository.

## Production verification launcher

The standalone production test used PATH's Java even when JAVA_HOME selected a
different JDK for Gradle, and had no process deadline. It now uses JAVA_HOME when
set, passes arguments through ProcessStartInfo.ArgumentList, limits the server run
to 180 seconds by default, and caches installers by Cleanroom version.

A one-second timeout probe terminated its child and left no stale PASS marker. A
normal run then passed with PATH deliberately pointing to Java 26 and JAVA_HOME to
Java 25; the actual Cleanroom server log confirmed Java 25.0.4.1.

## Numeric narrowing in the Scala 3 port

A bundled-gate reload reproduced Integer-to-Byte ClassCastException in
`BundledCommons.unpackDigital`. The conditional integer expression used a type cast
instead of numeric conversion. Replaced the port's Byte/Short numeric casts with
explicit `toByte`/`toShort` conversions. Regression checks cover all-off, low/high and
mixed channels, all 16 channels, packing round trips and clearing a reused buffer.
Development and installed-distribution verification passed.

## Bundled masks — GTNH PR #100

Reproduced sign extension of channel 15 in BusRandomizer and byte-sized storage of
BusConverter's 16-bit masks. Adapted the corresponding GTNH repair: unsigned short
loads, short mask storage, unsigned legacy-byte decoding and persisted legacy-output
resampling before pending output work. Also adopted its redwire rounding and explicit
two-tick refresh for mode changes with zero inputs.

Tests cover high/mixed/all channel masks, repeated random selection, old byte data,
resaving before the first repair tick, a placed converter with a weak redwire input,
the resampling delay and a zero-input mode switch. The remaining portions of PR #100
are not represented as completed by this change.

The checks passed both in development and using installed SRG distribution jars.

## Verification dependency repository isolation

The fixture bootstrap published Scala 3.10 builds under the dependency projects'
normal Maven coordinates into the user's Maven Local repository. This could affect
other workspaces expecting those coordinates' ordinary builds. Verification now
passes a task-local `maven.repo.local` to dependency publication, root builds and the
standalone smoke stage. Its path is recorded in fixtures.json for manual client runs.

A fresh isolated repository successfully built and passed both server modes. The
hashes and modification times of two existing global Maven dependency jars were
checked before/after and remained unchanged.

## Counter and timer settings — GTNH PR #100

A placed Counter reproduced an unscheduled output after its GUI value changed.
Adapted the relevant setting fixes: schedule output reevaluation after value/maximum
edits, clamp against the validated maximum, mark changed settings for saving, and
compare the output nibble rather than input/output bits together. Timer and StateCell
compare the requested interval against their exposed interval (including the two-tick
offset); Sequencer interval edits also mark the tile dirty.

In-game checks cover output changes after two ticks, unchanged-value maximum edits,
invalid maximum clamping, redundant notification suppression, and dirty-chunk marking
for value/step/interval edits. The Fabrication IC timer code was inspected separately:
its interval comparison and markSave calls were already correct, so it was not patched
by analogy with the different older GTNH IC implementation.

Development and installed-distribution server verification both passed.

## Synchronizer reset and feedback — GTNH PR #100

Reproduced a placed Synchronizer remaining high after reset during an active pulse.
Retain the pulse-termination bit when clearing input latches, publish pulse state
before output callbacks and clear it before falling-edge feedback can latch the next
inputs. A placed-gate test covers reset during the pulse and new inputs delivered
through the output-notification callback. The existing 1.12 two-tick start delay is
explicitly checked and retained (the older fork's different start delay was not copied).
The Fabrication IC Synchronizer uses a separate register-based state machine and was
not patched as though it were the older fork's bit-state implementation.

Reset and callback-feedback checks passed in development and installed-distribution servers.

## Default task selection and internal archive names

Reproduced Gradle implicit-dependency validation failures with the plain `runServer`
selector used by the generated IDE configurations. Disabled child run tasks still
resolved child native-extraction inputs into the shared directory. Child native
extractors now delegate preparation to the root and the root run tasks declare their
ordering; IDE configurations explicitly select root tasks. Plain `runServer` and
distribution verification then passed together.

Internal jars also used the Jar task's `name` instead of the project name in their
archive basename. Capturing the module name outside the task receiver produces
distinct names such as `projectred-core-internal`; public distribution names are unchanged.

## Array-cell sampled pulses — GTNH PR #68 / upstream PR #1855

Reproduced AND Cell dropping a top-wire pulse whose falling-edge notification arrived
on the pending output tick. Scheduled work read the already-updated raw wire strength
instead of the input sampled when the work was queued. AND Cell and Stacking Latch now
evaluate the sampled redwire/input masks, then sample fresh input for subsequent work.
Tests cover the boundary-tick pulse, termination and Stacking Latch enable/hold/clear.

An `arrayInputSnapshot` NBT marker distinguishes new sampled-state saves. Legacy
saves reconstruct the new input bits from their saved wire strength; new saves preserve
their explicit snapshot even if raw strength differs. Both paths have regression checks.
Only the array-gate bug fix is adapted; Smart Lamp and other features in upstream PR
#1855 remain deferred as requested.

Boundary pulses, latch behavior and both NBT formats passed in development and
installed-distribution verification.

## Client GUI event path

The Project Bench client test now calls NodeGui's public mouse press/release entrypoints
at the actual output-slot position, rather than invoking PlayerController.windowClick
directly. The server accepted the craft with exactly one log consumed and four planks
returned; leaving range still closed the window. All 472 item variants and the IC
Workbench render/resize checks passed alongside it.

The fixture also waits for the initial terrain/position handshake to close its loading
screen before opening the item gallery, avoiding a late login screen-close packet
interrupting the renderer assertions.

## Clean checkout verification

A separate checkout at `6a5b325e` passed development-server, installed-distribution
and graphical client verification with the ProjectRed Gradle build cache disabled.
The checkout had fresh build output, test worlds and its own Maven fixture repository.
The client rendered all 472 variants and passed the IC Workbench and Project Bench
GUI checks. External dependency downloads and dependency build caches were reused.

## IC Counter maximum edits

Reviewing the separate Fabrication implementation found the same raw-maximum clamp
in its Counter starting-value setting. A regression test reproduced a start value of
7 becoming 0 when a requested maximum of -3 was validated to 1. Clamp the start value
against that validated maximum, preserving a start value of 1. The test also checks
save/recompile notifications, the 32767 upper bound and settings saved through NBT.
Development and installed-distribution server verification passed.

## Large IC transport limits

Following upstream #1257/#1316, a 64x64 fixture with 3,844 Counter tiles exposed a
different size failure: a 426,829-byte IC item exceeded Minecraft's two-MiB NBT
allocation accounting limit when read from a PacketBuffer. The editor description
round-trip passed at 103,838 raw bytes; this does not reproduce the original report's
32767-byte failure.

Large Blueprint, Printed IC and gate item share tags now use a compressed transport
envelope. Multipart gate descriptions use the same codec. Receivers restore the
original tag, and item/world saves retain their existing compound format. Small and
legacy uncompressed tags are accepted directly. Compression and expansion have
explicit bounds, including separate NBT allocation accounting for the decoder.

The gate fixture now uses 73,406 bytes in transit. Regression checks cover all three
item types, preservation of source tags, complete tile/state round-trips, multipart
descriptions and saved-gate reloads. Invalid gzip data and expansion beyond four MiB
are rejected. Development and installed-distribution server checks passed.

The graphical client also received the large IC in its inventory, opened its actual
server-side Workbench, rendered the circuit, placed it through the normal right-click
path and received its multipart description. The server confirmed all 3,844 circuit
tiles after placement. The 472-item gallery and existing GUI checks passed alongside it.

The original #1257 save was not available. Its exact failure remains unconfirmed.

## 1.21.1 behavior policy and visual follow-up

The user extended the newer-version behavior/specification target to all existing
content and future backports. Earlier decisions to retain conflicting legacy
mechanics are superseded; the current differences are tracked in SPEC_PARITY.md.
This pass does not establish full conformance for the whole mod.

Auto Crafter now uses 100-tick powered jobs, the newer work cost, unpowered pause,
ingredient/output cancellation and idle plan cycling. Charge/work state and rotation
are included in rendering and the bakery key. Its newer GUI synchronizes work
progress and accepts plan-cycle clicks through the tile-bound container. Old cycle
timer NBT is accepted without losing plans or storage; partial new jobs resume.

Workbench now uses the newer information/edit/compile atlases with a responsive
layout and grouped tool palette. Manual/automatic compilation, the default
20-component automatic limit, compiler state and missing-input/output diagnostics
are connected to the native compiler. Simulation input is rejected while the
circuit is uncompiled, stale or failed. The new staged engine/compiler and complete
newer editor still need a separate implementation and old-circuit migration.

The Pneumatic Tube renderer uses the newer OBJ/atlas for placed tubes and items.
The old CCL parser needs OBJ groups instead of object declarations; vertices,
faces and UV coordinates are otherwise unchanged. Checks cover bounds and UVs
for every one of the 64 connection masks and render actual synchronized item flow.

Basic lithography now uses the newer 4096nm wafer, standard 16x16 defect calibration
and fixed 16x16 production footprint. The old independent yield calibration is gone.
The newer GUI estimate can be negative for oversized designs; manufacturing uses
the fixed footprint, matching the pinned upstream implementation and its TODO.

Verification passed in development and in an installed Cleanroom server without
JEI. Tests cover full work duration, cancellation, idle plan selection, unpowered
pause, NBT conversion/resume, manual/automatic compilation, size limits, failed
designs and description packets. The graphical client renders all 482 creative
variants, opens/resizes the actual Workbench, switches all tabs and selects a tool
through its palette, shows three Auto Crafter states and clicks its plan-cycle
button. Screenshots were inspected. This caught and fixed a missing rotation state
and a popup background that covered its own child buttons.

## New IC backend and Workbench controls

The Workbench and new fabrication targets now use the pinned 1.21.1 engine.
The port includes all 20 gate implementations, four I/O types, wire pathfinding,
byte-register simulation and a staged compiler with the 0.5ms tick budget.
Full-width Bundled Bus I/O has channel controls. Existing IDs remain stable.
Legacy-only components stay in the drawing and report conversion errors.

Typed problems, progress and the compile tree are synchronized with viewers.
Tests exposed byte/VarInt mismatches, insufficient path/child count widths and
full-snapshot ordering problems. Pending events now precede snapshots, including
when viewers join. Awaiting manual compilation no longer dirties the chunk or
sends its state every tick. The bundled-colour renderer also needed a cast fix.

Explicit I/O copy gates preserve direct connections and fan-out instead of
renaming shared static registers. Redstone searches avoid duplicate colour ports;
all insulated colours and sixteen bundled channels retain their signal paths.
Assembler per-tile tracing is debug-only.

Compiled targets are tied to their drawing snapshot and copied through production.
New placed ICs use the new simulator, retain the two-tick input latch and publish
time-driven changes on their simulation tick. Large engine JSON uses bounded
gzip byte arrays instead of 1.12's size-limited NBT strings. Unknown runtime
formats stop safely; unrecognized Workbench engine data is backed up while its
original drawing remains available for recompilation.

Development server/client and installed Cleanroom server checks passed. Coverage
includes all gate implementations compiling/reloading, redstone and all insulated
colours, full-width buses, I/O fan-out, large JSON persistence, source invalidation,
unknown formats, an actual multipart gate's input-latch timing, legacy drawing
conversion, simulation reload and compile-tree transport. The client manually
compiles the 3,844-component fixture through 23,076 steps, inspects the synchronized
tree, renders all four I/O types and toggles bus channel 15 through the real GUI.
Screenshots were inspected.

Dependency fixtures now use the existing Sumire Scala 3.10 revisions, including
CBMultipart's client random-tick registration fix. No adjacent checkouts were
modified. The engine library is contained in the runtime jar and verified by hash.
The complete newer viewport/interaction-zone frontend and stateful conversion of
already placed legacy ICs remain open; see IC_ENGINE_BACKPORT.md.

## Perspective Workbench, layers and placed legacy state

The frontend now follows the pinned 1.21.1 camera and interaction definitions:
top-down perspective, 70-degree vertical FOV, cursor-directed zoom, animated
WASD/layer movement, drag-oriented gate placement and freehand wire selection.
Counter, Timer, rotation/reflection and I/O zones act through the server's
validated editor connection. The native sprites remain a rendering adapter.
Frame inspection caught a reset that discarded layer alpha and an almost-zero
transition opacity that could hide upper-layer components. Camera/picking axes,
sprite compositing and GL-state restoration were corrected.

Drawing NBT and descriptions now retain signed layers and bounds. Legacy
single-layer data and compiled-source snapshots normalize to layer zero. The
new engine connects vertically adjacent wires; layer-specific edits do not
modify another layer. Automatic compile limits count every layer without
allocating a complete component list each tick. Diagnostics retain the layer
when focusing their target, and input-only/upper-only editor cases are handled.

Placed legacy ICs migrate through the retained codec and semantic terminal/state
mapping. Counter values and previous input edges, latch memory, timing phase,
synchronizer arms and pending physical pulses are preserved. Committed register
values are installed without recomputing live gates. A separate recalculation
checks observable outputs before accepting the mapping. The old two-tick output
pipeline is transferred to the new clock origin during handover; normal running
then uses the new input-latching rules. Original data is retained in a recovery
compound, including across repeated loads. Old inventory ICs use the new engine
when placed if conversion succeeds.

Unsupported components, conflicting drivers and unverified layouts retain a
conversion reason and their legacy runtime. A drawing that the old reader cannot
decode stops with its raw data preserved; loading or placing it does not discard
the multipart or throw an uncaught decoder error. Normal new fabrication keeps
the newer validation rules. Existing no-I/O runtime circuits may be grandfathered
without weakening blueprint fabrication validation.

Development and installed-server checks cover non-default state/edge continuation,
pending pulse duration, incompatible/raw saves, multilayer persistence/transport,
negative layers, vertical signals, upper-only drawings and dedicated-side zone
actions. Actual client operations cover perspective picking, Counter adjustment,
bus channel 15, layer transitions, upper-layer erasure and an L-shaped freehand
wire path, alongside the large-circuit and existing module smoke checks.
Screenshots were inspected. Historical saves from other forks still require
case-by-case checks; their original runtime data remains available for recovery.

## Complete Kappa fork comparison

Compared all 53 commits from baseline `11da8db1` to Kappa's current 1.12 head
`f55e7aab`, with 403 changed paths after source/resource relocation is normalized.
The path and commit decisions are recorded in `KAPPA_AUDIT.json`; the rationale
and remaining 1.21.1 migration work are described in `KAPPA_AUDIT.md`.

The audit found a legacy item-factory cast that prevented Pneumatic Tube item
placement, missing machine/lamp/framed-wire particles, the fabrication-machine
fallback model, GUI/tooltips/player-message localization, Chinese inverted
fallout-lamp keys and the deprecated JEI plugin base class. Those omissions are
now addressed. Server messages preserve custom display names and defer ordinary
item-name translation to the receiving client. Japanese translations cover the
new keys.

Actual hit callbacks also reproduced CCL's empty face-sprite crash on the low
Fabrication table models. Fabrication block particles now use the bakery's
declared particle sprite and actual bounds. Ordinary lamp particles follow color
and lit state; framed-wire bounds remain available on the dedicated server.

Development server, graphical client and installed Cleanroom server checks pass.
New checks create every pipe variant through the item factory, place a Pneumatic
Tube through `onItemUse`, preserve custom/localized item names and format English,
Japanese and Chinese messages. Client fixtures synchronize 20 machine variants
from the integrated server and exercise hit/destroy callbacks, all 32 lamp states
and all insulated-wire colors. Existing GUI, 482-item rendering, IC migration,
manufacturing and pneumatic delivery checks still pass. Auto Crafter and Plotting
Table screenshots were inspected. The installed check omits JEI.

## Legacy transport and manufacturing save migration

Retired the old routing and direct IC production paths against the pinned 1.21.1
source. All nine old transport part IDs load as Pneumatic Tubes; old pipe stacks
become metadata 66. In-flight stacks retain counts, NBT and normalized position,
then use the newer routing and speed. Interface chips, attached redstone and
original settings remain recoverable. No old router threads or actions start.

Filtered Importers convert to ordinary Importers. Buffers survive, while filter
items and settings move to a recovery archive. The newer tube/air output, sided
slot order and item-handler extraction rules apply. Existing entity suction is
disabled because it is unimplemented in the pinned Transposer. Old pipe/chip,
Filtered Importer, IC Printer/chip and direct-gate recipes are removed; the newer
copper/glass-pane recipe makes eight tubes.

Old Printers convert to Packaging Tables after preparing and loading a replacement
before clearing the old inventory. Printed supported circuits become dies;
unbuildable or creative-chip designs become blueprints. Blank chips become rough
wafers. The output recovery archive retains ingredients, blueprints and other
contents, plus original NBT. Old progress does not shorten the new powered job.
Recovery preserves leftovers in full creative inventories, uses integer counts
and does not replay withdrawn contents. Unreadable queue records remain saved and
pause export. Large buffer drops are split into vanilla-sized entity stacks.

The first native client review found a new description arriving while the old
Printer still occupied the client position. Replacing the immediate custom packet
with standard block/tile synchronization fixes that ordering race. Delayed old
Printer and Filtered Importer fixtures now ensure the client sees the old class
before conversion. The Gradle client check rejects logged task failures even if
the smoke completion marker says PASS.

Server fixtures cover nested Forge fixes, mixed multipart saves, repeated loads,
exact recovery counts, 1000-item queues/recovery/drop records and continued powered
packaging. Actual GUI clicks and a use packet retrieve the recovery contents. A
vanilla item-codec round trip checks the summary used by the inventory transaction;
integrated local channels otherwise skip serialization. The client renders 459
currently exposed creative variants. Migration screenshots were inspected. See
LEGACY_SAVE_MIGRATION.md for supported schemas, operator steps and remaining
historical-save validation.

## Existing-content comparison on cleanroom

Switched to the user's `cleanroom` branch and fast-forwarded it to the reviewed
migration baseline before making these changes. The comparison remains pinned to
1.21.1 `e631f983c9b31c79f04deffa92ae5e68468326a0`. Existing features without a direct
counterpart remain available, following the user's clarification.

The shared conductor still ran the old inductive solver. It now follows the
reference capacitance/current-exchange model. Save conversion preserves settled
voltage and pending voltage change and archives old fields. Connection caches
invalidate on neighbor/part changes, reject removed/replaced conductors and cache
vacant connections. Charging Bench now visits one input slot each tick, has 8,000
storage, uses the newer conductor skim cost, moves full items without stored power
and exposes its lower slots on every non-UP face. Battery Box persists internal
energy transfers. Manufacturing tables draw the reference 100 watts per work tick,
correcting an earlier 1,100-watt value.

Golden values extracted from the unchanged newer halo code exposed different
palette brightness, channel composition and world/item white. The shared renderer
now uses those values and fixed halo alpha. Smart Lamp lit faces follow the
quantized light level, while low-strength signals still produce halos. Its item
cube and view distance/bounds follow the reference.

Workbench Bus I/O now uses the reference base/connector/cable/box/channel-panel
models. Rotation bakes the corresponding cable UVs, and the solid model does not
inherit the flat sprites' extra height. Signal-panel LEDs rotate with their
housing. Sequencer output and both pointer renderers use a 64-bit cycle length.
Exploration corrections cover wall strength, sounds/tool tiers, uniform gem/dust
loot followed by the Fortune multiplier, and sickle combat attributes. Existing
Sickle area harvesting and Athame abilities remain available where the reference
has unfinished equivalents.

Development server checks cover the power model, cache lookup counts, replacement,
real machine/wire connections, removed multipart conductors, retained solar
generation, old power NBT and repeated loads, charging/automation, production,
solar-fed 100-watt work over 1,000 ticks and night-time shutdown,
long Sequencer periods, ore drop sequences and material properties. Long
manufacturing tests now include continuous supply instead of treating a charged
conductor as an unlimited source. The installed Cleanroom/SRG distribution passes
the same server checks without JEI. Native client checks exercise all four Bus I/O
rotations, channel-15 input reaching simulation, layer changes, production GUI,
Smart Lamps, walls and the 459 exposed creative variants. Bus model, lamp and
layer screenshots were inspected. Reference texture/model hashes were checked.

EXISTING_CONTENT_AUDIT.md records the compared source, observed changes, retained
extensions and remaining coverage. Frame/relocation details, world generation,
remaining recipes/automation and most IC gate artwork are still outstanding;
these results do not establish complete existing-content parity. The user's
concurrent README edits are excluded from this change.

## Frame movement, ore policy and crafting

Continued the comparison on `cleanroom` against 1.21.1 `e631f983`. The user
explicitly chose to keep 1.12 ore generation as a conformance exception after
reviewing industrial-mod examples. Heights, frequency, vein parameters, filters,
generation IDs and retrogen settings are unchanged. Marble Cave's newer active
carver remains a separate outstanding port; Volcano is retained.

Frame movement now follows actual world ticks and retains world blocks until
finalization, including while an integrated game is paused. Actuator shares the
Motor's reference power cost; destination cells remain part of descriptor-size
accounting. Current-voltage activation, front-face connections, orientation and
complete working-state descriptions match the newer mover behavior. Vetoes,
direction-aware/lifecycle controllers, unload cancellation and late/duplicate
packet handling are covered. Existing configuration and capability registrations
remain available, with a new-config default move limit of 1,024.

The old relocation path discarded the result of immutable `BlockPos.offset` when
moving scheduled ticks. Silent storage writes also bypassed height, light and
dirty-state updates. These are corrected, including both sides of cross-chunk
moves. Finalization rechecks destinations to avoid overwriting a newly placed
obstruction. Entity pushing uses the reference row search area and supports down
movement. Multipart frame mining now uses normal block break progress; strength
and resistance match the reference.

The crafting inventory contains 517 JSON recipes: 456 static counterpart matches,
16 custom backpack recolors and 45 retained recipes without an output counterpart
in the pinned ProjectRed data. Sixty-two existing static recipes and sixteen dye
factories were updated. A reverse comparison added 32 missing recipes for the
already-existing colored Framed Bundled Cables. Normalized content hashes and
reference blob IDs are recorded in RECIPE_COMPARISON.json. Container tools keep
independent names/NBT; Exploration tools follow final-use break, normal repair,
material-alias and saw-enchantability rules. Silver smelting XP is 0.7.

Verification passed in development and in the installed Cleanroom/SRG instance
without JEI. The server executes all 456 source-pinned static crafting fixtures,
checks missing ingredients and strict microblock inputs, tries every backpack
color pair with tagged dye/contents, and checks every wool color, tool wear and
foreign repair aliases. Frame cases cover six directions, sixteen-tick completion,
tile contents, scheduled ticks, vetoes/controllers, boundaries, cancellation,
changed destinations, row counts, power, mining, heights, lighting and chunk saves.
The lighting fixture loads Vanilla's required 17-block neighborhood before
testing propagation; otherwise Vanilla refuses to initialize it.

The native client covers animated/finished frame rendering, pause/resume, chest
arrival and cancellation packets. Screenshots are captured on render completion
at a paused intermediate position and after finalization; capturing from a game
tick could otherwise show a stale framebuffer. Both images were inspected. The
broader client suite still renders 459 creative variants and exercises existing
IC, production, migration and pneumatic paths. The one-jar distribution check
passes with the relocated AT and matching module versions. The user's concurrent
README edits remain excluded.

## Corrected counterpart inventory and Electrotine Generator

The previous Electrotine Generator absence classification was wrong. Its 1.21.1
registration, implementation and recipe are in Core, not Expansion. The recipe
normalizer also treated the entire legacy machine1 family as legacy-only. The
generator now maps to its Core counterpart while retaining the existing
Expansion metadata/tile IDs and saved orientation.

Rechecked the retained families through all eight reference source modules and
612 Java files, with explicit registration, implementation and recipe evidence.
COUNTERPART_AUDIT.json records fifteen grouped findings and reviewed blob IDs.
The tracked audit script searches the complete tree, verifies module coverage
and requires the corrected Core generator recipe mapping. No other direct
ProjectRed counterpart omission was found in these classifications at the pinned
revision. Vanilla equivalents, unrelated controls and registered items whose
special abilities are unfinished are recorded separately from absent features.

The generator uses the reference 120 V target and burn/storage/output order with
one refill per tick. Refill adds/caps burn time; idle use cannot underflow. Integer
canonical fields preserve wide burn values and legacy fields remain readable.
Internal state changes mark the chunk dirty, repeated inventory loads clear old
slots, and invalid stored fuel is preserved. Material strength/resistance 3.5,
pickaxe mining, no intrinsic light, horizontal placement and native GUI transfer
rules are implemented. The recipe uses bricks and center Electrotine Dust instead
of two charged batteries. All eight texture/GUI files were already byte-identical
to the reference; their provenance is now included. Tin/silver parent blocks were
also confirmed present and corrected to native 3/6 properties, inherited by their
retained wall variants.

The corrected crafting inventory has 457 static counterpart matches, sixteen
custom dye recipes and 44 retained recipes, with the total still 517. The retained
recipe texts are unchanged from 1eda33b7. Runtime fixtures craft the 43 enabled
retained recipes and verify the existing disabled Diamond Block Breaker gate;
they also execute all 457 counterpart fixtures and the broader regression suite.

Development build/server/client checks and the installed Cleanroom/SRG server
without JEI pass. Generator coverage includes the dust boundary tick, output at
110 V and cutoff at 120 V, idle/energy-only persistence, invalid fuel, old/new/
repeated loads, integer burn values, legacy light-cache removal, all placement
faces/yaws, material/mining/descriptions and partial shift-click transfers. The
client uses actual window clicks and restores its previous inventory afterward.
Its GUI screenshot was inspected and all 459 creative variants still render.
The source classification check and all 90 texture mappings pass. Ore generation
and the user's separate README edits remain unchanged.

## Gate timing and signal propagation at chunk boundaries

Compared the world gate logic with ProjectRed 1.21.1 at `e631f983`, focusing on
`GatePart`, `ComplexGatePart`, `BundledGatePart` and `ArrayGatePart`. Standard
gate deadlines remain absolute game ticks. Timer and State Cell save elapsed
pointer time, which is restored once before a loaded gate first evaluates or
sends its description. This accounts for the 1.12 CBMultipart lifecycle. A
schedule or completed deadline marks the tile dirty even if the output remains
steady. The existing Counter refresh and Synchronizer reset and feedback fixes
remain intentional bug fixes.

Comparator comparison mode now clears the output when the back and side inputs
are equal, matching the pinned comparison. Back input follows diode sampling
and keeps the stronger signal when reading a container or an item frame through
one solid block. Its displayed input bits reflect sampled inputs. Bus Converter
keeps a delayed output notification for a mode change or a repaired legacy
output even when the bundled bits coincide. Bus Input Panel uses unsigned
channel masks on reload and update packets. Top-wire array gates initialize
their output from their inputs on placement and use the sampled input for a
pending two-tick transition.

The 1.12 adapter batches chunk lifecycle events until the end of the server
world tick. It rebuilds multipart connections in changed chunks and near their
borders before requesting signal updates. That includes paths around an
external corner and comparator reads through a solid block. Acquisition and
notifications skip unloaded targets and retain the source position. Power
sampling retains the Forge weak-power hook, and the red and bundled face wires
use the connection priorities of their respective reference implementations.
A gate or wire with a temporarily unavailable support waits until that chunk
returns to revalidate the support.

The regression fixtures use the server chunk provider to write, unload and
reload actual chunks. They exercise face, framed and bundled signal loss and
recovery, exterior corners, retained and removed support, a paused Timer phase,
an overdue Repeater transition and the absence of unintended chunk loads. The
timing probes cover Comparator equality and subtraction, a container through
solid stone, both State Cell orientations, delayed bundled notifications and
sampled array pulses.

### Expansion devices and inventory

The pinned Expansion devices face the clicked side on placement. The Deployer
tries entities in the target cell before sending the Forge block-use event with
the real target position and face. The 1.12 adapter uses a world-local fake
player per Deployer. It preserves modified stacks if an interaction throws and
drops excess item remainders at the machine if its inventory fills. A machine
removed during a callback drops the updated inventory when that callback
returns. The Fire Starter checks whether vanilla fire can occupy the target
and uses the shared four-tick falling-edge delay. Minecraft 1.12 has no vanilla
Campfire or Soul Fire. The Block Breaker exports drops only after the target was
removed. Legacy Diamond Block Breakers still have their higher harvest tier.

Stone devices and frame machines use the reference hardness, resistance and
pickaxe tier. The Battery Box uses the wooden material properties. The Fire
Starter and Deployer use the reference active bottom texture and particle
appearance. Project Bench transfers one quarter of surplus grid materials per
tick, displays unavailable plan ingredients and synchronizes edited plan stacks
through the inventory. Shift-click reserves space for the full crafting result
before consuming one craft. The 1.12 Item Plan codec remains readable.

Main inventory and hotbar routing now follows the native menus for the Project
Bench, Auto Crafter, Charging Bench, Battery Box and Deployer. Unsided Forge
access exposes the same slots as the underside for the four sided inventories.
The server fixtures cover six Deployer faces, entity priority, Forge denial,
removal during a callback, Fire Starter pulse timing, Project Bench result
capacity, mining properties and sided menu routes. The client fixture crafts
in the Project Bench, verifies the missing-plan marker and clears the marker
by supplying the ingredient.

### Fabrication tables and conventional lamps

The three production tables use the placing player's horizontal direction and
the pinned stone hardness, resistance and harvest tier. Placing against a wall
or ceiling no longer changes the rotation rule. Their menus open on sneak use
when 1.12 sends the block interaction, and shift-click follows the reference
slot ranges. Packaging shift-click fills the die slot for a valid die; all
other player stacks move between the main inventory and hotbar. Direct menu
placement still accepts plates in the grid. The menus expose the same inventory
positions visually. The 1.12 hopper sees no sided slots and Forge item handlers
are absent because 1.21.1 exposes these inventories only inside the menus.

The production test exercises the three recipes, pauses, exact work durations,
material consumption and output, invalid-input cancellation, mining, six faces
of placement and denied hopper insertion. This port keeps persisted progress:
the reference saves the working flag but omits the remaining and total work.
With a working flag and zero remaining work, its next tick can complete the
job immediately. The client suite opens every table and takes a photomask, and
the Packaging migration fixture waits for all four recovery inventories to
reach the client before checking their values.

Normal and inverted Illumar Lamps sample redstone on placement and schedule
subsequent changes after two ticks. The tick samples the current input, which
filters a short pulse that ends before the deadline. The 1.12 tile scheduler
persists the deadline. Lit lamps use their color's terracotta map palette and
unlit lamps use gray. The four multipart light types reserve the same center
slot as the reference. Their existing save codec still reads lights placed
when the slot mask was zero. Conventional lights keep the lighting hook used
by optional 1.12 integrations. The server fixtures cover old lamp save state,
map colors and multipart placement.

### Workbench gate and wire models

The pinned Workbench draws the shared Integration components for its 20 logic
gates and four I/O types. The backport uses the reference trace masks, solid
torches, chip and lever meshes, I/O connectors and directional buffer arrows.
The analog knob displays the configured level while the connector shows the
measured signal. The Timer, Sequencer, Counter, State Cell and Synchronizer
read the current simulation state for their pointers or indicators. The
Workbench receives the State Cell and Synchronizer indicators through its
existing tile updates.

Transmission meshes use the drawing's horizontal connection bits translated to
the face-model convention. Red alloy brightness varies with signal magnitude;
insulated wires switch between powered and idle sprites. Bundled cables use the
selected jacket. As in the pinned renderer, the wire mesh has horizontal arms
even when the simulator has a vertical connection. The placement preview
uses those meshes and the neighboring cells in the wire selection. Gate
previews use the inventory pose, the final drag direction and the reference
opacity. The four legacy-only gate renderers and old buttons and levers retain
their existing sprite rendering.

Native client checks cover all 24 gate and I/O models, the two insulated
wire states, drag placement and the elbow geometry of a wire path. The I/O
and Counter checks use mouse events against the actual interaction zones.

### Decorative wall geometry

The pinned ProjectRed models use the vanilla 1.21.1 wall components. The
matching client jar's wall rules use the bottom collision face of the block
above. Each arm independently tests a narrow region from its edge to just
past the center. The selection height is 14/16 for low arms and one block for
tall arms and posts. Collision height is 1.5 blocks for every arm and post.

A post can carry down from a wall above, stand at an isolated or asymmetric
junction, or be raised by the upper center footprint or a post-override block.
An opposing tall pair suppresses the latter checks. In 1.12 the wall derives
these shapes from the neighborhood. The registry and metadata still identify
the stone variant. The client model uses separate arm and post pieces, and
the selection outline follows the union of the selection boxes. A client
block update also invalidates the affected sections of stacked walls.

The wall joins panes using Forge's reciprocal connection hook. It still joins
1.12 walls and correctly oriented gates. Vanilla torches, banners, signs,
tripwire and pressure plates provide the post-override behavior available in
1.12. Neighbor access that offers only a single collision bound uses that
bound; the world and standard chunk render cache use the full list of boxes.

Server tests cover old metadata, slab halves, stacked walls, four-way joins,
the torch override, empty corner movement and raycasts. Client tests verify
model resolution using the actual block state, check the atlas textures and
compare low-only and mixed-height meshes after a live neighbor update.

### Pneumatic routing and chunk boundaries

The pinned implementation takes a sole connection or outgoing direction
directly. It advances the round-robin cursor when choosing among several
directions and tests ordinary destinations before backstuff destinations.
Those rules now apply to the 1.12 tubes. Full or partially filled inventories
bounce the remaining stack. A junction can return cargo through its inlet
when its forward branches lead nowhere usable and a return endpoint is
reachable.

The route search retains the lightest path per destination and first
direction. This keeps a detour eligible when the globally shortest route
starts through the excluded inlet. The queue rejects heavier candidates
before building their paths. A change to tube connections or endpoint
availability invalidates the world's topology cache. Ordinary inventory
updates leave it valid, and capacity remains a live check.

The server batches chunk changes through the existing connection refresh.
Loaded tubes establish their links after joining. Cargo already committed to
an unloaded side waits at progress 255 and resumes when its arm returns. The
device queue also waits if the output chunk is absent. These adapters preserve
payloads through unloads, including on clients waiting for an update packet.
Closing an arm in a loaded chunk releases the cargo travelling through that
arm as in the reference. Neither the route search nor machine export opens
missing chunks.

The dedicated server tests use a 142-tube ladder with eight cross-links,
two destinations, a severed primary path, blocked delivery and a tagged
return. A separate fixture uses the server chunk provider to save, unload and
reload an actual chunk. It checks a saved payload, a waiting payload, a
machine's output queue, restored routing and the exact count after a real cut.

### Raw tin and silver

The pinned Exploration loot tables give one raw item before Fortune and
return the ore block under Silk Touch. Tin needs a stone pickaxe and silver
needs an iron pickaxe. The 1.12 ore definitions keep their metadata and use
the existing ore-drop multiplier and Silk Touch harvest path. Raw storage
blocks drop themselves and use the pinned tool tiers, metal sound, hardness
of 2 and blast resistance of 6.

The crafting recipes map the raw material tags to the 1.12 Ore Dictionary
entries `rawTin` and `rawSilver`. Nine raw items make one block, and the
project's corresponding block unpacks into nine raw items. A furnace accepts
both the ore and the raw item and gives one ingot at 200 ticks and 0.7
experience. The four item and block textures match the pinned Git blobs.
World generation registration and the ore metadata used by it are preserved.

The dedicated smoke test uses the survival harvest path, tests both pickaxe
tiers and Silk Touch with the legacy ore metadata, samples the Fortune formula,
crafts both directions and completes furnace runs. The client checks the two
world models and block atlas sprites and renders all four item models.

### Project Bench and Auto Crafter recipes

The pinned helper searches storage first, then the manual crafting grid.
Plans supply a template only. The backport requires the same ingredient item
and maps 1.12 item subtypes to their distinct 1.21.1 equivalents. A substitute
must still assemble the exact displayed stack, including its count and data.
This preserves the identity of results such as copied maps. Plans must have
the expected slot list, a nonempty input and a saved output.

The craft uses a copied inventory until inputs and outputs are verified.
Remainder callbacks see the selected ingredient stacks and the crafting
player, and the previous Forge crafting context is restored afterwards.
Manual crafts return containers to the corresponding empty grid slot, then
reverse-order storage, the player inventory and finally the ground. Plan
crafts use the latter three destinations. A partially accepted return is
dropped after the inventory has taken its share.

The output slot prepares the craft before it can transfer the result. A
failed remainder callback leaves the ingredients and player inventory intact.
Shift-click tests capacity after the ingredients are consumed and keeps a
whole recipe result together across the player and storage slots. The
crafting hook receives the selected ingredients once, and the delivered
stack reflects changes made by that hook, such as a map's new scale.

Auto Crafter checks its recipe and room for output plus all remaining items
when the inventory or selected plan changes. It rechecks both at completion
before committing. The fixtures exercise milk buckets, plan and manual
returns, a partially accepted player return, forged missing plan data, exact
map copying and enlargement, a failed callback, whole-result shift-click,
and automatic output storage. Existing powered-job and GUI tests also run.

### IC production table geometry

The pinned Plotting, Lithography and Packaging blocks override the occlusion
shape to 10/16, matching their domed model. The 1.21.1 defaults provide a
full-cube outline, use it for collision, and derive support from that
collision shape. The backport uses full-cube selection and collision for
each variant, solid support on all six faces, and the existing 10/16 mesh.
The 1.12 renderer keeps these blocks nonopaque.

The dedicated and client tests probe rays and movement boxes in the upper
6/16 of each table and verify the ProjectRed wire, gate and lamp support
checks. The client also checks baked model height and sends normal placement
packets for a rail on top and a Red Alloy Wire on the side of each table.
The server confirms both placements and the existing GUI checks still run.
