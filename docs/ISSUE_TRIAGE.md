# Upstream and fork issue review

New feature requests remain deferred until the user returns. Issue status alone is
not evidence of a fix; compare discussion, source and reproducible behavior in 1.12.

| Source | Finding | Current assessment |
| --- | --- | --- |
| [Upstream #1747](https://github.com/MrTJP/ProjectRed/issues/1747) | Dense IC blueprint wire searches freeze/lag | Reproduced a 60-second server watchdog shutdown on 900 wires. Queue/set traversal reduces the channel-search fixture to roughly 45–63 ms; colour isolation, crossed groups, complete IO simulation and NBT reload pass. |
| [Upstream #1736](https://github.com/MrTJP/ProjectRed/issues/1736) | Project Table crash and inventory loss | Closed after the reporter traced likely Placebo FastShapelessRecipe interaction. The linked crash log now returns `Log not found`; the exact interaction remains unverified. |
| [Upstream #1580](https://github.com/MrTJP/ProjectRed/issues/1580) | IC2 tool durability changes incorrectly in Project Bench | Reproduced with a synthetic tool recipe. Remainders now use actual ingredient copies; wear/NBT, repeated crafting, failed crafting/output insertion and exception rollback pass. The later-version upstream fix is [d2957e7](https://github.com/MrTJP/ProjectRed/commit/d2957e7c9d4f0d80ab16b6429efed16cf7f349a0). |
| [Upstream #1316](https://github.com/MrTJP/ProjectRed/issues/1316), [#1257](https://github.com/MrTJP/ProjectRed/issues/1257) | Large IC crashes/custom payload size | #1316 duplicates #1257, which closed for the later Fabrication rewrite. A new 64x64 stress fixture exposed a separate two-MiB NBT allocation-limit failure in item transport. Bounded compression fixes that fixture; the original 32767-byte report's exact cause remains unconfirmed. |
| [GTNH PR #100](https://github.com/GTNewHorizons/ProjectRed/pull/100) | Counter, synchronizer, timer, bus mask persistence and rounding | Bus persistence/resampling, world Counter/Timer/StateCell/Sequencer settings and Synchronizer reset/feedback fixes are adapted/tested. The 1.12 IC implementations were checked separately rather than copying the older IC code. |
| [GTNH PR #103](https://github.com/GTNewHorizons/ProjectRed/pull/103) | Opt-in client tile actions after MrTJPCore restrictions | Corresponding migration is already implemented; use the patch to audit remaining packet keys. |
| [GTNH PR #68](https://github.com/GTNewHorizons/ProjectRed/pull/68) | Array gate pulse behavior | Reproduced a pulse ending on the pending AND Cell output tick. Sampled-input evaluation is adapted; AND/Stacking Latch timing and legacy/new NBT snapshot handling pass. The upstream reference is the bug-fix portion of PR #1855, not its deferred Smart Lamp feature. |
| [GTNH modpack #25041](https://github.com/GTNewHorizons/GT-New-Horizons-Modpack/issues/25041) | Item Importer loses its internal buffer on shutdown | Compound-list type fix and payload round-trip checks are already present here. |
| [GTNH modpack #27540](https://github.com/GTNewHorizons/GT-New-Horizons-Modpack/issues/27540) | Ore Dictionary matching conflates processing stages | Current MrTJPCore compares exact shared OreDict IDs; not enough evidence to reproduce the reported GregTech-specific aliasing in this fork. |

GitHub search returned no standalone GTNH/ProjectRed issues; its merged PRs and
the modpack's Project Red issue label provide the useful reports. The queried
ACGaming/ProjectRed repository was not searchable, so no conclusions are drawn from it.

## Mekanism CEu 9.9.4.370 recipe loading

The same three errors occur during Forge recipe loading on Cleanroom 0.7.14-alpha
in a fresh server with the same external mods and dependency jars. Removing
ProjectRed and its smoke-test jar leaves the failure list unchanged.

| Recipe | Missing registry entry |
| --- | --- |
| `mekanism:module_laser_cutter_unit` | The recipe names `farmersdelight:diamond_knife` directly. The test set has no mod providing that item. |
| `mekanism:hdpe_elytra` | The output is `mekanism:hdpe_elytra`. Mekanism registers it only when the `mekmixinhelp` mod is loaded. |
| `mekanism:module_elytra_unit` | The recipe uses the same `mekanism:hdpe_elytra` as an ingredient. Both recipe files remain visible to Forge when `mekmixinhelp` is absent. |
