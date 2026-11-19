# Counterpart re-audit and Electrotine Generator

Reference: ProjectRed 1.21.1 at
`e631f983c9b31c79f04deffa92ae5e68468326a0`. Branch: `cleanroom`.

The earlier claim that Electrotine Generator had no counterpart was wrong. Its
implementation and recipe are in **Core**, while the legacy implementation is in
Expansion. The earlier recipe normalizer classified the whole legacy `machine1`
metadata family as legacy-only, which also hid this match. A missing recipe-output
match is not evidence that a feature is absent.

## Scope and findings

The re-audit reviews registrations, implementations and recipes across all eight
reference source modules, including API, and searches the full tree rather than
the expected legacy module. The snapshot contains 612 Java files. Fifteen grouped
classifications and the reviewed source blobs are recorded in
[COUNTERPART_AUDIT.json](COUNTERPART_AUDIT.json).

| Previously retained area | Correct classification |
| --- | --- |
| Electrotine Generator | Direct counterpart in Core; corrected and aligned in this pass |
| Electric/Inductive Furnace, Solar Panel, Teleposer, Jetpack | No registered direct ProjectRed counterpart found in the pinned source; retain |
| Bulk Barrel | No direct ProjectRed bulk-storage counterpart; vanilla Barrel has a different storage function |
| Diamond Block Breaker | Ordinary Block Breaker exists; keep the distinct diamond-tier extension and its config gate |
| Light / Feedback Light Buttons | No corresponding standalone light families in the pinned multipart/block registration sets; retain all 32 variants |
| Copper/Tin/Silver walls | No directly registered wall counterparts; retain. Tin/silver base blocks are present, and their 3/6 strength/resistance now applies to the bases and their retained wall variants |
| Volcano | No corresponding configured world feature; retain |
| Copper ingot/ore/storage block | Vanilla equivalents, not an absent feature. Keep 1.12 IDs and recipes |
| Diamond-panel to diamonds helper | No output recipe in the pinned ProjectRed recipe set; keep the helper without making a claim about all dependency recipes |
| Sickle / Athame special abilities | Items are present; the equivalent special behaviors are unfinished or absent. Retain the working legacy abilities |
| IC Lever/Button/array Cells/Dec Randomizer | Not registered as IC components in the native Fabrication type table. World gates/vanilla controls are separate; native State Cell is present |

No other direct ProjectRed feature counterpart was found missing from the earlier
retained-feature classifications in this pinned source. This is a bounded source
comparison, not a statement about every fork, add-on or later revision.

Reproduce the source checks with:

```powershell
node .github/scripts/check-counterpart-audit.mjs
```

The script requires the pinned Git object locally. It checks module inventory,
reviewed blobs, full-tree identifier candidates, Fabrication registry scope and
the corrected Core generator mapping in the recipe report. Its negative checks
support the manual semantic review; they do not replace it.

## Generator behavior

The legacy block/item metadata `projectred-expansion:machine1@1`, tile class,
inventory prefix and saved horizontal orientation are retained. Moving the
registration to Core would break old IDs without improving the behavior port.

| Property | Result |
| --- | --- |
| Conductor | Native model, resistance 0.01 and capacitance 160 |
| Output target | Charge 1,200 (120 V), replacing the old 1,000 target |
| Transfer | `min(target - charge, 100) / 10`, limited by storage; apply `n * 1000` power and subtract `n` storage units |
| Fuel / storage | 2,750 burn units per dust, maximum burn 2,750, storage 800; ten burn units per stored unit and one per idle tick |
| Tick order | Burn/refill once, charge storage, charge conductor. Remove the second end-of-tick refill |
| Refill | Add the removed dust's burn value and cap at maximum, following the reference |
| Idle use | Clamp consumption to the remaining burn value |
| Persistence | Canonical integer `burnTime` / `stored`; read legacy `btime` / `storage` and continue writing mirrors. Clear inventory before reload |
| Dirty state | Persist internal fuel/storage changes even without an inventory edit |
| Fuel slots | Exact Electrotine Dust item, as in native inventory validation. Invalid forced/saved contents remain untouched |
| Placement | Horizontal facing independent of clicked face, adapted to the existing South-based renderer/NBT convention |
| Material / light | Hardness and blast resistance 3.5, pickaxe mining, no intrinsic block-light emission. Refresh cached legacy light on load |
| GUI | Native fuel/player/main-inventory/hotbar transfer rules, including partial fuel extraction across both player ranges |
| Recipe | Bricks / center Electrotine Dust / clay and Electrotine Alloy; remove the two charged batteries |

Explicit dirty-state updates and preserving invalid stored contents are data-safety
fixes beyond the literal reference implementation. The eight generator textures
and GUI sheet already matched the reference byte-for-byte; their provenance is
now recorded rather than changing the images.

The classification correction increases static recipe counterparts from 456 to
457 and reduces retained recipes from 45 to 44. All 44 retained recipe files are
unchanged from `1eda33b7`; runtime fixtures test enabled recipes and verify the
existing Diamond Block Breaker gate remains disabled when configured off.
The total crafting JSON inventory remains 517. No new item, logical mod or energy
bridge is introduced. Ore generation remains under the user's 1.12 exception.

## Validation

Generator checks cover fuel timing across dust boundaries, the 120 V target,
power transfer, idle depletion, dirty state, old/new/repeated NBT loads, wide burn
values, placement on every clicked face, material properties, descriptions and
fuel/player shift-click. Client checks exercise the running model/GUI and real
window-click transfers. Static recipe fixtures cover 457 counterparts plus the
retained recipe set; broader existing regression checks remain enabled.

Development build/server/client and installed Cleanroom/SRG validation pass.
The server executes 457 counterpart recipes and checks the retained set: 43 craft
under the current configuration, while the disabled Diamond Block Breaker recipe
stays absent. Generator cases include cached old light removal and both legacy
and canonical NBT. The client GUI screenshot was inspected, real window-click
fuel transfers passed, and the 459 existing creative variants still render.
All 90 texture provenance mappings were checked; the eight generator images were
already identical. Historical real saves and arbitrary third-party inventory
behavior remain outside the synthetic fixtures.
