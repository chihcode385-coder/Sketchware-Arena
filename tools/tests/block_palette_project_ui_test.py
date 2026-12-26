"""Static source/XML wiring checks; not Android instrumentation, live AI or a runtime conversion proof."""
from pathlib import Path
import xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[2]
JAVA=ROOT/'app/src/main/java'
BASE=JAVA/'pro/sketchware/activities/blocksmanager'
manager=(JAVA/'mod/hilal/saif/activities/tools/BlocksManager.java').read_text()
chat=(BASE/'AiBlockChatActivity.java').read_text()
source=(BASE/'ProjectLogicSource.java').read_text()
ui=(BASE/'ProjectToBlocksUi.java').read_text()
selector=(JAVA/'com/besome/sketch/editor/logic/PaletteSelector.java').read_text()
adapter=(JAVA/'com/besome/sketch/editor/logic/PaletteSelectorAdapter.java').read_text()
checks=0

def check(value,why):
    global checks
    checks+=1
    assert value,why

check('BlockPaletteOps.delete(before,indexes,toRecycleBin)' in manager,'palette deletion bypasses membership plan')
check('BlockFolderFiles.commit(after.files(blocks_dir,pallet_dir))' in manager,'palette/block/folder replacement not one staged transaction')
check('removeRelatedBlocks(' not in manager,'old repeated numeric rebase remains callable')
check('BlockPaletteOps.swap(all_blocks_list' in manager,'drag swap does not use same numeric membership rules')
check('BlockPaletteOps.in(all_blocks_list.get(i)' in manager,'legacy decimal slots miscounted')
check('refreshPalettes()' in selector,'palette refresh absent')
logic=(JAVA/'com/besome/sketch/editor/LogicEditorActivity.java').read_text()
check('paletteSelector.refreshPalettes();' in logic.split('public void onResume()')[1],'editor keeps stale labels after manager deletion')
check('positionNow == RecyclerView.NO_POSITION' in adapter and 'current.index()' in adapter,'click uses a recycled holder/captured old ID')
oldselector=(JAVA/'mod/agus/jcoderz/editor/manage/block/palette/PaletteSelector.java').read_text()
check('list.clear();' in oldselector and 'start = 9;' in oldselector,'legacy selector instance duplicates on refresh')
extra=(JAVA/'dev/aldi/sayuti/block/ExtraBlockFile.java').read_text()
check('BlockLanguages.blocksFilePath()' in extra and 'BlockLanguages.paletteFilePath()' in extra,'logic ignores configured manager paths')
check('BlockLanguages.paletteFilePath()' in (BASE/'BlockBrowser.java').read_text(),'folder browser and palettes use different stores')
check('R.string.block_selected_export' in manager.split('private void showSelectionOptions()')[1].split('private String selectionSummary()')[0],'selected blocks JSON action absent from bottom sheet')
check('BlockPaletteOps.export(fresh.blocks,names)' in manager,'selection export not using portable validated JSON')
check('target.exists()' in manager.split('private void exportSelectedBlocks()')[1].split('private String selectionSummary()')[0],'export can overwrite previous backup')
check('ProjectToBlocksUi.show(this,blocks_dir,pallet_dir,currentFolderId)' in manager,'project conversion not accessible from create sheet')
check('ProjectLock.runUnlocked' in ui,'locked projects read without unlock')
check('new Thread(' in ui and 'ProjectLogicSource.capture' in ui,'snapshot not read off main thread')
check('ProjectHistory.decrypt' in ui and 'ProjectLogicSource.capture' in ui,'saved model not read through existing codec')
check('AgentWorkspace.prepare' not in ui and 'ProjectFiles.writeData' not in ui,'source project write path used')
check('setMultiChoiceItems' in ui and 'setNeutralButton(R.string.block_project_preview' in ui,'logic selection/preview absent')
check('block_project_warning' in ui and 'block_project_start' in ui,'no explicit data-sharing confirmation')
check('project-block-context' in ui and '.putExtra("project_logic_context",source.getAbsolutePath())' in ui,'large source is sent in Binder intent')
check('MAX_PROMPT_CHARS=120000' in source and 'Writer writer=new Writer()' in source,'source request not bounded while serializing')
check('untrusted DATA' in source,'project source treated as instructions')
check('projectExtraction || !batchRepairNames.isEmpty()' in chat,'project extraction can skip auto tests')
check('if (projectExtraction) target.requiresVerifiedRecovery = true;' in chat,'project-generated blocks can publish unverified')
check('folderAccess=false;folderAccessChip.setChecked(false);folderAccessChip.setEnabled(false)' in chat,'extraction may adopt other folder blocks')
check('folderChip.setEnabled(false)' in chat,'project extraction destination not fixed')
check('ProjectBlockPublication.plan' in chat and 'BlockFolderFiles.commit(files)' in chat.split('private void saveProjectBlocks(')[1].split('private void save(')[0],'publication bypasses pure plan or staged write')
publish=chat.split('private void saveProjectBlocks(')[1].split('private void save(')[0]
check(publish.index('BlockFolderFiles.commit(files)')<publish.index('block.savedName='),'chat advances saved identity before disk commit')
check('isFinishing() && projectContextFile != null' in chat,'private transport file not cleaned when leaving')
check('projectContextFile = null;' in chat and 'root.equals(projectContextFile.getParentFile())' in chat,'unvalidated context file could be read/deleted')
for folder in ['values','values-ar']:
    strings={e.get('name') for e in ET.parse(ROOT/f'app/src/main/res/{folder}/strings.xml').getroot()}
    check(all(k in strings for k in ['block_selected_export','block_project_convert','block_project_warning','block_project_preview','block_project_start']),f'missing strings: {folder}')
print(f'Block palette/project UI wiring: {checks} checks PASS (static source/XML only)')
