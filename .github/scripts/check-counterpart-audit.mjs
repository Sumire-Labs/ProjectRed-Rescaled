import fs from 'node:fs';
import crypto from 'node:crypto';
import { execFileSync } from 'node:child_process';

const reference = 'e631f983c9b31c79f04deffa92ae5e68468326a0';
const git = (...args) => execFileSync('git', args, { encoding: 'utf8', maxBuffer: 8 * 1024 * 1024 });
const tree = git('ls-tree', '-r', reference);
const paths = tree.trim().split('\n').map(line => line.split('\t')[1]);
const java = paths.filter(path => path.includes('/src/main/java/') && path.endsWith('.java'));
const modules = [...new Set(java.map(path => path.split('/')[0]))].sort();
const expectedModules = ['api', 'core', 'expansion', 'exploration', 'fabrication', 'illumination', 'integration', 'transmission'];
if (JSON.stringify(modules) !== JSON.stringify(expectedModules)) throw new Error('Reference module inventory changed; review the audit scope');

const source = path => git('show', `${reference}:${path}`);
const blob = path => git('rev-parse', `${reference}:${path}`).trim();
const registrations = [
  'core/src/main/java/mrtjp/projectred/core/init/CoreBlocks.java',
  'core/src/main/java/mrtjp/projectred/core/init/CoreItems.java',
  'expansion/src/main/java/mrtjp/projectred/expansion/init/ExpansionBlocks.java',
  'expansion/src/main/java/mrtjp/projectred/expansion/init/ExpansionItems.java',
  'exploration/src/main/java/mrtjp/projectred/exploration/init/ExplorationBlocks.java',
  'exploration/src/main/java/mrtjp/projectred/exploration/init/ExplorationItems.java',
  'exploration/src/main/java/mrtjp/projectred/exploration/init/ExplorationWorldFeatures.java',
  'illumination/src/main/java/mrtjp/projectred/illumination/init/IlluminationBlocks.java',
  'illumination/src/main/java/mrtjp/projectred/illumination/MultipartLightType.java',
  'integration/src/main/java/mrtjp/projectred/integration/GateType.java',
  'transmission/src/main/java/mrtjp/projectred/transmission/WireType.java',
  'fabrication/src/main/java/mrtjp/projectred/fabrication/init/FabricationBlocks.java',
  'fabrication/src/main/java/mrtjp/projectred/fabrication/init/FabricationItems.java',
  'fabrication/src/main/java/mrtjp/projectred/fabrication/engine/ICTileType.java'
];
const reviewed = Object.fromEntries(registrations.map(path => [path, { blob: blob(path), content: source(path) }]));

// Search the complete reference tree, not the legacy feature's expected module.
function literalMatches(ids) {
  const expression = `"(${ids.join('|')})"`;
  let output;
  try { output = git('grep', '-n', '-E', expression, reference, '--', '*/src/main/java/*.java', '*/src/main/java/**/*.java'); }
  catch (error) { if (error.status === 1) return []; throw error; }
  return output.trim().split('\n').filter(Boolean).map(line => {
    const match = line.match(/^[^:]+:([^:]+):(\d+):(.*)$/);
    if (!match) throw new Error(`Unexpected search result: ${line}`);
    return { path: match[1], line: Number(match[2]), text: match[3].trim() };
  });
}
const entries = [];
function absent(feature, ids, evidence, notes) {
  const matches = literalMatches(ids);
  if (matches.length) throw new Error(`${feature}: a possible counterpart needs review: ${JSON.stringify(matches)}`);
  entries.push({ feature, classification: 'retained-no-registered-projectred-counterpart', searchedIdentifiers: ids, evidence, notes });
}
const expansion = registrations[2], exploration = registrations[4], lights = registrations[8];
const generator = literalMatches(['electrotine_generator']);
if (!generator.some(hit => hit.path === registrations[0])) throw new Error('Generator must be found across modules in Core');
entries.push({ feature: 'Electrotine Generator', classification: 'direct-projectred-counterpart',
  legacy: 'projectred-expansion:machine1@1', native: 'projectred_core:electrotine_generator',
  evidence: [registrations[0], 'core/src/main/java/mrtjp/projectred/core/tile/ElectrotineGeneratorBlockEntity.java',
    'core/src/main/generated/data/projectred_core/recipe/electrotine_generator.json'], matches: generator,
  notes: 'Corrects the earlier false absence caused by looking for an Expansion implementation. Keep the legacy registry ID and port the Core behavior/recipe.' });
absent('Electric / Inductive Furnace', ['electric_furnace', 'inductive_furnace'], [registrations[0], expansion], 'Keep the existing powered furnace.');
absent('Solar Panel', ['solar_panel'], [registrations[0], expansion, registrations[11]], 'Integration solar-array artwork is not a generating panel. Keep the adapted legacy generator.');
absent('Teleposer', ['teleposer'], [registrations[0], expansion], 'Keep the existing teleport device.');
absent('Bulk Barrel', ['barrel', 'bulk_barrel'], [exploration, expansion], 'Vanilla barrel storage is a different function; it is not a replacement for the legacy bulk barrel.');
absent('Diamond Block Breaker', ['diamond_block_breaker'], [expansion], 'The ordinary iron-tier Block Breaker exists. Keep the distinct diamond-tier variant and its config gate.');
absent('Jetpack', ['jetpack', 'electrotine_jetpack'], [registrations[1], registrations[3], registrations[5]], 'Keep the existing jetpack.');
absent('Light / Feedback Light Buttons', ['light_button', 'feedback_light_button', 'illumar_button', 'illuminated_button'], [lights, registrations[7]], 'Keep both sixteen-color families; GUI button classes and the Bus Input Panel are not equivalent standalone lights.');
absent('Copper / Tin / Silver Walls', ['copper_block_wall', 'tin_block_wall', 'silver_block_wall'], [exploration], 'Keep these walls. Tin/silver base blocks do have ProjectRed counterparts and use 3/6 strength/resistance.');
absent('Volcano', ['volcano'], [registrations[6]], 'Keep legacy volcano generation. Ore distribution is separately retained by explicit user policy.');

entries.push({ feature: 'Copper ingot, ore and storage block', classification: 'vanilla-equivalent-outside-projectred-registration',
  evidence: [registrations[1], exploration, 'exploration/src/main/java/mrtjp/projectred/exploration/data/ExplorationRecipeProvider.java'],
  notes: 'These are vanilla features in modern Minecraft. Preserve 1.12 IDs/recipes; absence of ProjectRed recipe outputs does not establish absence of the feature.' });
entries.push({ feature: 'Diamond-panel to diamonds recipe', classification: 'retained-recipe-helper',
  evidence: ['core/src/main/java/mrtjp/projectred/core/data/CoreRecipeProvider.java'],
  notes: 'No diamond output recipe in the pinned ProjectRed recipe set. Keep the helper; do not infer a missing feature in vanilla or dependencies from that bounded search.' });
for (const [feature, path] of [['Sickle area harvesting', 'SickleItem.java'], ['Athame special attack', 'AthameItem.java']]) {
  const file = `exploration/src/main/java/mrtjp/projectred/exploration/item/${path}`;
  entries.push({ feature, classification: 'registered-item-with-unfinished-or-absent-special-behavior', evidence: [registrations[5], file],
    notes: 'The item is present. Preserve the working legacy special ability instead of describing the entire item as absent.' });
}
const ic = registrations[13];
const missingIC = ['LEVER', 'BUTTON', 'NULL_CELL_GATE', 'INVERT_CELL_GATE', 'BUFFER_CELL_GATE', 'DEC_RANDOMIZER_GATE'];
for (const id of missingIC) if (new RegExp(`^\\s*${id}\\s*\\(`, 'm').test(reviewed[ic].content)) throw new Error(`IC counterpart needs review: ${id}`);
entries.push({ feature: 'Legacy IC Lever / Button / array Cells / Dec Randomizer', classification: 'retained-not-in-native-ic-registry',
  evidence: [ic, 'fabrication/src/main/java/mrtjp/projectred/fabrication/engine/gates/ICGateTileType.java'],
  searchedICTypes: missingIC, notes: 'World gates and vanilla controls are separate registrations. State Cell is present and is not one of the missing array Cells.' });

const allEvidence = [...new Set([...registrations, ...entries.flatMap(entry => entry.evidence)])];
const recipes = JSON.parse(fs.readFileSync('docs/RECIPE_COMPARISON.json', 'utf8'));
const generatorRecipe = recipes.recipes.find(entry => entry.legacy.endsWith('/machines/electrotine_generator.json'));
if (generatorRecipe?.status !== 'static-counterpart' || generatorRecipe.reference !== 'core/src/main/generated/data/projectred_core/recipe/electrotine_generator.json') {
  throw new Error('Recipe audit must map the legacy Expansion generator to the modern Core recipe');
}
const report = { reference, sourceTreeSha256: crypto.createHash('sha256').update(tree).digest('hex'), modules, javaFileCount: java.length,
  method: 'Manual registration/implementation/recipe review with a complete-tree identifier check. Negative findings are bounded to this pinned ProjectRed source, not all external mods or vanilla.',
  reviewedEvidenceBlobs: Object.fromEntries(allEvidence.map(path => [path, blob(path)])), entries };
const file = 'docs/COUNTERPART_AUDIT.json';
if (process.argv.includes('--write')) fs.writeFileSync(file, JSON.stringify(report, null, 2) + '\n');
else if (JSON.stringify(JSON.parse(fs.readFileSync(file, 'utf8'))) !== JSON.stringify(report)) throw new Error('Counterpart report differs; review before regenerating');
console.log(`Verified ${entries.length} counterpart classifications across ${modules.length} modules / ${java.length} Java files at ${reference.slice(0, 8)}`);
