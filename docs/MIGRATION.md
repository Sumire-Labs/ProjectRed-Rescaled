# Cleanroom / Scala 3.10 migration

## Baseline and provenance

The current project policy is behavioral and specification parity with ProjectRed
1.21.1, including existing content and future backports. Earlier choices to retain
legacy operating behavior are superseded. IDs and old saves should be handled by
compatibility readers/migrations instead of preserving conflicting mechanics.
Remaining deviations must be recorded; a visual-only adaptation is not full parity.
The former Electrotine Generator absence classification was incorrect: 1.21.1
registers it in Core. Its behavior/recipe are now aligned with that implementation
while the existing Expansion block/tile ID remains readable. See
[COUNTERPART_REAUDIT.md](COUNTERPART_REAUDIT.md) for the corrective inventory.
Existing features without a direct newer counterpart remain available as extensions,
as requested by the user. Sickle/Athame abilities missing from the unfinished
reference implementations also remain available. See
[EXISTING_CONTENT_AUDIT.md](EXISTING_CONTENT_AUDIT.md) for that policy and the current
comparison results.
The current scope and unresolved differences are tracked in [SPEC_PARITY.md](SPEC_PARITY.md).
Ore generation is an explicit user-approved exception: retain existing 1.12
distributions and generation controls. Frame/crafting changes and the comparison
are recorded in [FRAME_WORLDGEN_RECIPE_AUDIT.md](FRAME_WORLDGEN_RECIPE_AUDIT.md).
The newer IC backend and its remaining frontend work are described in
[IC_ENGINE_BACKPORT.md](IC_ENGINE_BACKPORT.md).
The complete Kappa fork comparison, including the later particle, localization
and item-placement fixes, is recorded in [KAPPA_AUDIT.md](KAPPA_AUDIT.md).

- ProjectRed baseline: `11da8db1` on the legacy Minecraft 1.12 branch.
- The source migration uses kappa-maintainer/ProjectRed at
  `3a7b284b336df13bbc71858e061248154f5b300c` as a syntax and mapping reference.
  This predates its pneumatic replacement, Smart Lamp and Fabrication production chain.
  Subsequent feature backports are recorded below and use pinned reference `f55e7aab`.
- Dependencies and tooling use the Sumire Labs forks and CleanroomDevEnv.
  There is no dependency on kappa's Maven endpoints or Unimined build.
- Template-derived build support comes from Sumire-Labs/MrTJPCore-Rescaled at
  `9563657719ed3deb9c72895517902caf84ec9244` (CleanroomDevEnv-derived).
- Dynamic model fallbacks follow kappa-maintainer/ProjectRed `fd83f325371aec527c19de4c69a26cc7e2f7e3fc`.

- Payload NBT type correction follows GTNewHorizons/ProjectRed
  `904cceb6a57e8941d0ae2527baea12f1f2392aac`.
- Crafting-chip null-output handling follows GTNewHorizons/ProjectRed
  `101fa3017a83c01be611b3ede4a0e98239924b9f`.
- Wire flag restoration adapts upstream ProjectRed
  `e631f983c9b31c79f04deffa92ae5e68468326a0`, preserving nested previous states.
- Propagation reference cleanup follows the applicable 1.12 portion of
  GTNewHorizons/ProjectRed `fc69ec35274a4e2e2cd61e0e79cf52d32a7e08e3`.

## Feature backports

Illumar Smart Lamp follows the 1.12 reference at
`f55e7aab200dd5fe6ed66e758208ecb8e6480e5d` and upstream PR #1855.
It adds a separate block and preserves existing lamp registrations and getters.
The mixed-colour helper is shared between client halos and `TileSmartLamp.getRgbColour`,
which returns display RGB for optional lighting integrations without loading client classes.
Signal changes notify lighting even when the scalar brightness remains unchanged.
Pulsar's existing fixed-colour integration remains applicable; a Pulsar-side Smart Lamp
adapter is still needed to consume this new positional colour. Pulsar is not required.
Server checks cover all six orientations, bundled input, colour-only changes, NBT and
description packets. Client checks render the item and six placed lamps with mixed halos.

Plotting, Lithography and Packaging Tables use the same pinned 1.12 reference and
the upstream 1.21.1 basic production chain. Old Printer and chip saves now follow
[the manufacturing migration](LEGACY_SAVE_MIGRATION.md); direct recipes are retired.
The tables share the native power system, preserve processing
progress through NBT and use tile-bound containers. Client inventory synchronization
never runs server work cancellation or sends server-only chunk updates.
Production validates a design with the existing IC linker, caches unchanged snapshots
and checks again before completion. Saved error flags alone do not authorize a design.
Photomasks and dies use the large-IC transport envelope, and design copies own their NBT.
The basic 64nm rough-wafer process now follows 1.21.1's 4096nm wafer and fixed
16x16 manufacturing footprint: 16 dies with a 50% defect probability. The earlier
12288nm/64x64 calibration has been removed. The GUI uses actual design dimensions
for estimates, as upstream does; manufacturing still has upstream's fixed-size TODO.
The new IC backend is now used by Workbench and the production path. Advanced
nodes and wafer grades remain unimplemented upstream; artwork and historical-codec
checks for the newer editor remain in the conformance ledger.
Tests cover the powered chain, pause/cancel/reload,
ingredient accounting, interface plates, design rejection and all three server-opened GUIs.

Pneumatic transport follows the same reference's basic graph-routing implementation.
It is added at pipe metadata 66 with the new `pneumatic_tube` multipart registration.
Old pressure/resistance/routed IDs remain load aliases and migrate to the modern
network. Saved payloads, counts and recovery data are retained. The 1.21.1 copper
and glass-pane recipe produces eight new tubes; old tube/chip recipes are retired.
Filtered Importers migrate to ordinary Item Importers, with filter items/settings
in a recovery archive. The queue reader preserves legacy buffers and extended counts.

Routing caches invalidate on world separation and re-entry; neighbor lookups do not
load missing chunks. Initial descriptions include link state, payload counts use VarInt,
payload mutations mark chunks dirty, and stack counts are saved as integers. CCL's
MCData item serialization bypasses Forge share-tag hooks, so payload descriptions
explicitly apply the large-NBT transport envelope. External inventory access uses
normal wrappers; `wrapInternal` in the reference bypassed Sumire's sided/item restrictions.
Graph debug logging is disabled at normal log levels. New tubes now use the newer
OBJ geometry and pneumatic atlas, including migrated tubes. Link smoke
and pressure/depressure sounds are included.

Tests cover nearest and equal-distance exits, round-robin state, partial insertion,
full-output bounce/recovery, sided rejection, importer handoff, legacy queue reload,
world re-entry, 300-payload descriptions, oversized stack counts and large IC carriage.
The graphical client confirms an importer moving an NBT-bearing item through five tubes
into a chest with synchronized item flow and particles. All 64 connection meshes
are checked for bounds and atlas coordinates.

The 1.21.1 in-flight route selector now checks ordinary destinations first and then
backstuff buffers. This fixes blocked deliveries bouncing indefinitely instead of
returning to an available importer. New input still requires an ordinary destination,
as in the newer implementation. Tests cover destination priority, complete return
to the importer and preservation of item count/NBT through client synchronization.

## Direct 1.21.1 comparison

The next phase compares against `origin/1.21.1` at
`e631f983c9b31c79f04deffa92ae5e68468326a0`, also verified against the remote branch.
Matching names or renamed registrations alone do not establish a missing feature.

| Area | Finding | Approach |
| --- | --- | --- |
| Integration gates | The registered gate set largely corresponds to existing 1.12 gates. | Compare behavior and fixes before adding duplicate types. |
| Exploration walls | All nine material variants already exist, but the legacy custom block is not recognized as a vanilla wall. | Restore standard wall recognition and sided connection rules without replacing `stone_wall` or its metadata. |
| Exploration ores | Raw tin/silver and deepslate variants add real progression/world-generation changes. | Evaluate drop recipes, ore dictionary integration and generation policy separately. |
| Fabrication editor | The newer backend, perspective/layer/zone frontend and verified legacy-state conversion are ported with 1.12 API/NBT adapters. | Continue artwork and historical-save checks; incompatible legacy circuitry retains a reason and recovery data. |
| Pneumatic transport | Ordinary/backstuff destination priority, newer geometry and atlas are ported. | Continue the behavior audit and legacy-network migration. |

Upstream PR #2004's redwire flag restoration is already covered by the earlier repair.
PR #1991's positioned CraftingInput/optional component codecs and #1993's trimmed-grid
slot mapping address newer crafting APIs; their patches are not directly applicable
to this version's fixed 3x3 InventoryCrafting path.

The first direct behavior backport makes decorative walls inherit the vanilla wall
contract, as the newer registrations do. An auxiliary vanilla `VARIANT` property
satisfies its constructor; saved metadata continues to encode only the original nine
stone variants. Mining/blast settings, drop metadata, collision height and existing
model keys are retained. Checks cover mutual wall connections, gate orientation,
state-ID round trips and client rendering of all nine variants. Modern tall-wall
geometry and new ore/progression changes are not part of this repair.

## Texture backports

The first texture pass replaced 71 existing PNGs under their legacy resource paths.
Sixty-nine are copied byte-for-byte from the pinned ProjectRed 1.21.1 reference;
the copper ore and ingot come from Mojang's official Minecraft 1.21.1 client archive,
verified against its published SHA-1. Source paths, blob hashes and old/new dimensions
are recorded in [TEXTURE_BACKPORTS.json](TEXTURE_BACKPORTS.json). The legacy-path
mapping was checked against the pinned 1.12 reference; no image re-encoding was used.

| Group | Updated PNGs |
| --- | ---: |
| Auto Crafter, Charging Bench and Block Placer faces | 16 |
| Ores and the electrotine storage block | 8 |
| Materials, tools and gems | 12 |
| Gem armor item icons and model layers | 18 |
| Sixteen backpack colours | 16 |
| IC perfboard | 1 |

Nineteen complete item sprites change from 32x32 to 16x16; their generated models use
the full sprite UV range. Armor model sheets keep their dimensions. Client checks
render every creative variant, placed idle/active machines and all three equipped
gem armor sets. Block/item registrations and gameplay data are preserved.

The follow-up adds seven upstream PNGs: three Workbench tab atlases, the Auto
Crafter GUI, two charged/working front sprites and the Pneumatic Tube atlas.
The matching tube OBJ changes only object declarations to groups for CCL's parser.
The Workbench's legacy glyph atlas is retained separately for controls that still
use native sprite rendering adapters inside the newer perspective viewport.
Camera, picking, layers and interaction zones follow the newer implementation.
Auto Crafter rendering includes charge/work state and rotation in its model key.
Textures for new raw-ore/deepslate content are part of the corresponding content port.

## Architecture

The 1.21.1 reference contains seven gameplay mods: Core, Transmission,
Integration, Illumination, Exploration, Expansion and Fabrication. All have
corresponding modules here. Its `api` and `runtime` projects are build/run
infrastructure, not additional gameplay mods. Newer transport belongs to Expansion
upstream; this port retains the existing Transportation registration for save/API
compatibility. A missing new feature therefore does not imply a wholly missing mod.
The fabrication-engine library is contained in the distribution, not another mod
that users must install separately.

Eleven internal Gradle projects compile in dependency order. The root collects their
class outputs and shared assets and reobfuscates one runtime jar. Internal jars are
not publication artifacts. Existing logical mod IDs are retained, including the actual
historical `projectred-compat` entrypoint. Its metadata and
`ProjectRedAPI.modIDCompatibility` now agree with that entrypoint.

Version constants are generated before Scala compilation so annotations and TASTy
agree. The bundle preserves ten mod metadata entries, Scala TASTy, MIT notices and
`META-INF/projectred-relocation_at.cfg` with its `FMLAT` manifest attribute.
ComputerCraft API stubs are compile inputs only, excluded from distribution and sources.

An incremental build across a Git-version change exposed stale Scala 3 annotation
constants in Zinc outputs. Scala compile tasks now track the version explicitly and
fully compile affected modules, retaining Gradle's task and build caches. Distribution
verification also checks the version constant in every logical mod entrypoint.

The root exports only external dependencies to its children. No child depends on
the root bundle's classes. Each module uses Cleanroom userdev and the same ATs.
Root development runs include every module's class output.

## MrTJPCore Rescaled integration

The Sumire fork is the authoritative API, including its changed behavior. The initial
server run exposed a Relocation mismatch: the migration reference passed IndexedSeq
to `ModConfig.put`, while the current library supports typed arrays. Relocation now
passes arrays directly.

Client tile actions opt in through `readFromClient`, separate from server-to-client
`read`. AutoCrafter, Project Bench and Filtered Importer require an open inventory
container referring to the tile, a loaded matching tile, permission to modify the
block, and a nearby non-spectator sender. Project Bench cannot clear another player's
grid by sending their entity ID.

IC Workbench actions also require an active watcher. Client streams accept editing
operations and tile controls, not simulation snapshots. New-board messages send a name
and validated dimensions instead of client-supplied tile/simulation descriptions.
Matching client/server builds are required for this changed internal packet format.
Names are bounded and edits/renames mark the tile dirty.

Large IC item share tags and multipart descriptions use a compressed transport
envelope. The receiver restores the full tag before item or circuit code sees it.
Item/world saves retain the original NBT format, and small/legacy tags still read
directly. Decoding is bounded to one MiB compressed, four MiB expanded and sixteen MiB
of NBT allocation accounting. Client and server must both support the envelope.

The barrel's overridden extraction preserves its hidden item; insertion stops if no
items are accepted. These need ProjectRed-side handling even though the library's
base wrappers already contain fixes.

## Power-save conversion

The shared network now uses the pinned 1.21.1 capacitive conductor model. Existing
machines, wires and retained generators join that network. Old saves retain their
settled voltage and pending voltage change; the latter is converted with each
conductor's old reciprocal capacitance. The original `vl`, `vf`, current, clock
and flow fields are archived under `legacy_power`. New saves use `power_format=1`,
`vCap` and `iCap`, so a repeated load does not convert them again. Old inductive
flow history does not run in the new solver.

This preserves voltage, not the old model's calculated energy. Keep a world copy
from before this conversion when testing an upgrade. Returning to an older build
requires that copy; its reader cannot interpret the new network/current values.
Charging Bench storage now holds 8,000 units and advances one input slot per tick.
Battery Box item storage retains its existing units. Fabrication tables consume
100 watts per work tick, following the reference; Auto Crafter remains at 1,100.
The retained Solar Panel keeps its 100 V ceiling and environmental factors. Its
former peak 2.5 A supplies a 250 W generation basis through the new power API, with
the same stable conductor capacitance as other machines.

## Frames and crafting

New frame animations no longer place legacy marker blocks. Source and destination
states remain unchanged until finalization. Cancellation leaves them in place;
the old marker registration remains readable for old saves. A destination that
becomes obstructed during animation cancels instead of being overwritten. Moves
now update column heights, lighting and both affected chunks' dirty state, and
scheduled ticks retain their relative position/time/priority. Movement follows
world ticks and pauses with an integrated game.

The movement row count and full motor description formats have changed; client
and server must use matching builds. The default move limit is 1,024, with existing
configured limits retained. `IConditionallyMovable` has backward-compatible
direction and lifecycle default methods; existing two-argument implementations
remain valid.

Crafting registry IDs and item metadata remain stable. Updated ingredient layouts
may require existing crafting plans to be recorded again. Thirty-two new recipes
make the already-existing colored Framed Bundled Cables craftable/recolorable.
Backpack recoloring preserves independent contents and rejects the same color.
Container-tool wear preserves NBT; Exploration tools use the reference final-use
break/repair behavior. Silver smelting XP is 0.7. No ore distribution, filter,
generation ID or retrogen setting was changed.

## Other fixes

Generator saves now write integer `burnTime` / `stored` alongside the legacy
`btime` / `storage` mirrors; readers prefer the new fields and still accept old
saves. Existing facing and inventory prefixes remain unchanged. The conductor
target is 120 V, fuel refill occurs once before storage/output processing, and
internal state changes persist without relying on a slot edit. Native generator
hardness/resistance are 3.5 and intrinsic light is zero; cached old light is
refreshed after load. The updated crafting recipe uses bricks and center dust
instead of charged batteries. No ore-generation setting changed.

- Correct the compound-list tag type used to load machine payloads.
- Preserve payload FIFO order and clear queue entries before repeated loads.
- Restore wire power/connection flags with `finally`, preserving nested states.
- Release world/parent/caller references from pooled runs; clear pools on server stop.
- Ignore excess crafting promises when a chip has no output item.
- Use legacy GUI key codes and the client Shift helper on Cleanroom.
- Adapt IC Printer overrides/rendering to current userdev API names and release its
  temporary world/entity references after rendering.
- Restore IC Workbench scissor state even if tooltip rendering throws.
- Add valid fallbacks for dynamically rendered machines/moving blocks and frame particles.

## Verification

`verifyDistribution` checks ten unique mod entries, matching versions, module classes,
Java 25 bytecode, Scala TASTy, AT/manifest and license notices. It rejects unresolved
metadata tokens and bundled test/API-stub classes.

The server fixture checks module loading, payload counts/NBT/FIFO/repeated load,
Project Bench inventory NBT, open/closed/distant tile authorization, vanilla-powered
multipart wire placement and serialization, nested/exceptional wire flags, and pool
cleanup. The fixture runs in development and on installed Cleanroom using SRG jars.
The installed-server check omits JEI to verify its optional nature.

The client fixture creates a flat world, renders every creative item variant,
checks that each resolves a model, and opens/resizes the IC Workbench with screenshots.
These checks do not establish complete saved-world or third-party modpack compatibility.

Subsequent issue reproductions, repairs and expanded coverage are recorded in
[the review log](REVIEW_LOG.md) and [issue triage](ISSUE_TRIAGE.md).

Pinned dependency sources in `.github/scripts/verify.ps1` are built as Scala 3.10
fixtures. Both Sumire dependency pins now declare Scala 3.10 and need no source patch.
The actual sibling repositories are untouched. The Scalar fixture uses its pinned actual
language adapter with Scala 3.10 libraries. Release workflows never publish fixtures.

## Remaining release work

- Publish intended Scala 3.10 MrTJPCore / CBMultipart / Scalar releases and update pins;
  current development coordinates are not all available remotely.
- Set ProjectRed's CF/MR IDs and enabled destination secrets.
- Exercise copied real saves containing active logistics, ICs, moving frames, barrel
  contents and retrogen flags; check third-party inventory capability behavior.
- Exercise gate timing and larger logistics/IC networks beyond smoke coverage.
- Complete the behavior comparisons and compatibility migrations in
  [SPEC_PARITY.md](SPEC_PARITY.md), including the newer IC engine/editor.
