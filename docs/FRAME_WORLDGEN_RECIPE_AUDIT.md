# Frames, world generation and recipes

Reference: ProjectRed 1.21.1 at
`e631f983c9b31c79f04deffa92ae5e68468326a0`. Work continues on `cleanroom` from
`7d47de6e`. Existing features without a direct counterpart remain available.

## Ore generation policy

On 2026-11-17 the user explicitly chose to keep the existing 1.12 ore distribution
as an exception to 1.21.1 conformance. Ore generation heights, frequency, vein parameters, filters,
generation IDs and optional retrogen settings are unchanged.

The table describes candidate origins, not guaranteed ore-block extents or yield.
The existing `GenLogicUniform` upper bound is exclusive. Its resistance check is
performed before the attempts in an eligible chunk. Additional configured
resistance still applies.

| Ore | Retained candidate Y | Attempts | Vein parameter | Default rarity gate | 1.21.1 candidate Y / attempts / vein parameter |
| --- | --- | --- | --- | --- | --- |
| Ruby | 12..19, uniform | 1 | 5 | 1 in 8 chunks | -80..80, triangular / 1 / 8 |
| Sapphire | 12..19, uniform | 1 | 5 | 1 in 8 chunks | -80..80, triangular / 1 / 8 |
| Peridot | 16..27, uniform | 2 | 5 | 1 in 8 chunks | -80..80, triangular / 1 / 10 |
| Copper | 0..63, uniform | 16 | 8 | No additional default gate | Vanilla copper; no separate ProjectRed placement |
| Tin | 0..47, uniform | 8 | 8 | No additional default gate | -24..56, triangular / 8 / 8 |
| Silver | 0..31, uniform | 4 | 4 | No additional default gate | -64..32, triangular / 6 / 9 |
| Electrotine | 0..15, uniform | 4 | 8 | No additional default gate | -32..32, triangular / 4 / 8 |

Sources are `ExplorationProxy_server.init`, MrTJPCore's `GenLogicUniform` and
`ExplorationWorldFeatures.bootstrapFeatures/bootstrapPlacements`. Preserving this
distribution does not revert the already adopted ore-drop/Fortune rules.

The comparison also found a different Marble Cave implementation: the reference
actively carves caves and lines adjacent replaceable blocks with marble, with a
0.01 probability and height anchors from eight above the bottom to Y=180. The
user chose to keep the existing 1.12 cave reformer. Volcano generation remains
available. The raw tin and silver follow-up changes mining drops and processing.
Deepslate ore variants are deferred.

For context, the inspected Mekanism CEu `RFG` generator keeps uniform candidate
heights 0..59 for its six underground ores. Its defaults include 12 osmium, 16
copper and 14 tin attempts per chunk, each with vein parameter eight. GTCEu's
1.12 iron-vein definition specifies heights 10..40 and its own density/weight.
These are examples of 1.12-specific generation settings, not evidence that all
industrial mods use the same distribution.
[Mekanism generator](https://github.com/sddsd2332/Mekanism-CE-Unofficial-1.12.2/blob/RFG/src/main/java/mekanism/common/world/GenHandler.java),
[Mekanism defaults](https://github.com/sddsd2332/Mekanism-CE-Unofficial-1.12.2/blob/RFG/src/main/java/mekanism/common/config/GeneralConfig.java),
[GTCEu iron definition](https://github.com/GregTechCEu/GregTech/blob/52c04cd7bf03e5749a653580c12ef5856cc12e31/src/main/resources/assets/gregtech/worldgen/vein/overworld/iron_vein.json).

## Frame comparison and corrections

The sources are `BaseFrameMoverBlockEntity`, `FrameMotorBlockEntity`,
`FrameActuatorBlockEntity`, `MovingStructure`, `MovementManager`,
`MovementRegistry`, `FrameStickResolver`, `FrameBlock` and `FramePart`.

- Motor and Actuator both draw `100 + descriptorSize * 10` watts during movement,
  only while charged. The pinned descriptor includes each row's destination cell
  in its size; this existing footprint accounting is retained. Actuator's former
  doubled cost is removed. Speed remains 1/16 block per tick.
- A rising redstone edge checks current conductor voltage, including before the
  first machine tick. Charged/working appearance updates each tick. Full tile
  descriptions include working state for new observers. Power wires cannot
  attach to the front, and orientation/neighbor changes refresh connections.
- The default move limit is 1,024 source blocks, matching the reference. Existing
  configured limits remain readable and are not overwritten.
- Movement honors both mover vetoes and direction-aware controller vetoes.
  Backward-compatible default methods on `IConditionallyMovable` supply direction,
  source-start and destination-finish callbacks. Two-argument implementations
  remain valid. Controller cancellation notifications are still absent upstream;
  cancellation does not report a successful destination finish.
- Blocked, overlapping, unloaded and out-of-height destinations are rejected.
  Replaceability uses the block's placement predicate rather than the broader
  tree-generation helper, so leaves and non-replaceable tiles are not erased.
- Chunk/world unload cancels unfinished movements and clients receive a
  cancellation message. Following the reference, new animations leave source and
  destination blocks unchanged until finalization instead of placing legacy
  marker blocks. The old marker registration remains a save reader. A final
  destination check additionally prevents overwriting an obstruction placed
  during animation. Structure resolution uses local queue/set state.
- Scheduled block ticks follow the relocated block, retaining time and priority.
  Silent moves refresh affected height-map columns before post-move hooks, update
  block/sky light and mark both source and destination chunks for saving.
- Entity pushing covers the reference row search area and supports downward
  movement. Movement follows actual world ticks, so both sides pause with an
  integrated game. Client rendering drops cached world references on unload.
- Frame hardness/blast resistance are two. Multipart mining uses normal block
  break progress, fixing the old raw dig-speed return value. Covered 1/8 faces
  retain the same stick-in/stick-out rules as the reference.
- Row counts use unsigned shorts instead of an unsigned byte. Repeated movement
  descriptions replace stale progress, and stale execution IDs do not disconnect
  the client. Relocator contexts and occlusion-test state unwind with `finally`.

The existing block/tile mover registrations, configuration overrides, capability
names and multipart identifiers remain available. The implementation adapts the
reference behavior through the 1.12 relocation engine; it is not a byte-for-byte
replacement of the newer engine or its protocol.

## Recipe comparison

The comparison starts from 485 existing crafting JSON files:

- 425 have a static counterpart after translating metadata items and tags into
  the 1.12 registry/OreDictionary representation. Sixty-three needed recipe-data
  updates. A committed test fixture records counterpart paths and blob IDs.
- Sixteen backpack recolor recipes use the newer dynamic rules through a dedicated
  factory: exactly one backpack and one dye, a different target color, and an
  independent copy of the backpack's data. Tagged dye cannot replace contents.
- Forty-four have no output counterpart in the pinned ProjectRed recipe data and
  remain available. This includes legacy machinery, light buttons, extra walls,
  copper conversions and the diamond-microblock helper. A vanilla/dependency
  equivalent outside that data set is not treated as a deletion instruction.

A reverse comparison found 32 missing creation/recolor recipes for the sixteen
colored Framed Bundled Cables. These are now added, bringing the static-counterpart
fixtures to 457 and the crafting JSON inventory to 517. The cables were not in fact
registered at that point: their framed form was undefined, so the crafted items
could not be placed and had no names. The later gap audit in
[SPEC_PARITY.md](SPEC_PARITY.md) added the framed form, names and a gameplay check.

`RECIPE_COMPARISON.json` records the per-file classifications and source blobs.
`src/test/resources/recipe-parity.json` supplies the 457 registered-recipe
fixtures. Registry names and legacy metadata are preserved.

Notable changes include conductive plates in Platformed Plate; simpler Deployer
and Fire Starter recipes; updated Motor/Actuator materials; planks in Transposer;
the Blueprint-based IC Workbench recipe; broader glass panes for blank photomasks;
colored wool ingredient aliases; any bundled cable in Bundled Plate; no extra
string for bundled-cable recoloring; and the newer wooden/stone sickle materials.
Saw recipes use the dependency's actual stone rod. Used damageable ingredients
remain valid where the newer ingredient ignores wear. OreDictionary aliases
represent the modern extensible tags, including colored wool and all wool.

The shared NBT-copy recipe also copies tags independently and respects the actual
grid size. Container tools preserve their names/NBT while wearing down. Wool Gin
and gem/gold saws break on their final use, following Exploration and CBMultipart;
Core's Draw Plate retains its separate reference behavior. Exploration tools use
normal repair, tier repair ingredients and saw enchantability, including material
aliases supplied by other mods.
[CBMultipart saw behavior](https://github.com/TheCBProject/CBMultipart/blob/1.21.1/src/main/java/codechicken/microblock/item/SawItem.java)
is an additional dependency reference for this comparison.

Silver smelting XP is corrected from 0.8 to 0.7. Existing corresponding
furnace recipes otherwise have the same output, XP and 200-tick duration, with the
1.12 stone ingredient retained for Plate because vanilla Smooth Stone is not
available. Raw/deepslate ingredients and vanilla blasting remain outside this
backport; existing metal ores still smelt into their ingots.

Saved crafting plans keep their registry IDs and data. Plans containing obsolete
ingredient layouts need to be recorded again with the new recipe.

## Validation scope and remaining work

Server fixtures exercise six-direction timed movement, tile inventory, scheduled
ticks, height/lighting/save state, vetoes/controllers, cancellation, row codec,
power, mining and full descriptions. Recipe fixtures exercise actual registered
matching/output and missing ingredients, all backpack color pairs, all wool
colors and NBT independence. Native client checks exercise movement rendering,
pause/resume, tile arrival and cancellation packets.

The development build/server/client and installed Cleanroom/SRG checks pass.
The server executes 457 pinned static recipe fixtures, all backpack color pairs,
all wool colors, tool wear/repair/NBT checks and the frame scenarios above. Client
checks cover movement, pause/resume, full tile arrival and cancellation messages;
moving and finalized screenshots were inspected after actual render completion.
All 459 exposed creative variants still render. The installed test also verifies
that the recipe fixture is available in the separate smoke-test jar, while the
distribution verifier excludes test classes from the one runtime jar.

This comparison does not certify every external tile mover,
historical save or modpack. Broader sequential/bundled gate edge cases, other
machine automation/GUI behavior and most IC component artwork remain in
`EXISTING_CONTENT_AUDIT.md`. Ore distribution is now an explicit retained policy,
not an unfinished attempt to port negative-height generation.
Diamond Saw container behavior belongs to CBMultipart; the ProjectRed-owned
gold/gem saws and Wool Gin now implement the newer behavior, while dependency
feature updates remain a separate task.

The generator re-audit corrected the earlier 456/45 classification: its direct
counterpart is in Core. See [COUNTERPART_REAUDIT.md](COUNTERPART_REAUDIT.md) for
that correction and the bounded source/registry review. Retained recipe fixtures
also verify the 44 unchanged files and their existing configuration gates.
