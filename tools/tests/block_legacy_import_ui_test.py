#!/usr/bin/env python3
"""Static wiring/resource contracts for legacy-safe imports; not device UI tests."""
from pathlib import Path
import re
import xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[2]
BASE=ROOT/'app/src/main/java/pro/sketchware/activities/blocksmanager'
state=(BASE/'BlockManagerState.java').read_text();selection=(BASE/'BlockImportSelection.java').read_text();folder=(BASE/'BlockFolderJson.java').read_text()
history=(BASE/'BlockImportHistory.java').read_text();dialogs=(BASE/'BlockManagerDialogs.java').read_text();manager=(ROOT/'app/src/main/java/mod/hilal/saif/activities/tools/BlocksManager.java').read_text()
checks=0
def check(ok,why):
 global checks
 checks+=1
 assert ok,why
read=manager.split('private BlockManagerState readImportState(',1)[1].split('private File importHistoryFile()',1)[0]
check('readForImport(path,palettes)' in read,'review/apply use import-specific legacy-preserving reader')
check('Manager location changed' in read and 'Destination folder no longer exists' in read,'manager path/destination revalidation retained')
check('return readInternal(blockPath,palettePath,true)' in state,'strict reader retained for other tools, not globally disabled')
check('public static BlockManagerState readForImport' in state and 'else state.validateFolders()' in state,'import relaxes block identities only, not folder hierarchy')
check('if(!(item instanceof Map<?,?> map))throw' in state,'malformed manager rows still refused')
check('item.matches++' in selection and 'item.ambiguousName=item.matches>1' in selection,'all active/recycled matches counted')
check('item.current=BlockManagerState.copyRow(b)' in selection,'review baseline detached from mutable source')
check('if(item.ambiguousName)item.current=null' in selection,'no arbitrary duplicate copy presented as compared destination')
check('item.status="ambiguous";item.action=SKIP' in selection,'ambiguous names default skip')
check('!item.protectedName&&!item.ambiguousName)out.put' in selection,'ambiguous names cannot enter decision map')
check('matches>1||matches!=item.matches' in selection,'post-review duplicate additions/removals refuse selected mutation')
check('ambiguous.contains(name)' in selection and 'protectedNames.addAll(BlockManagerState.ambiguousNames(blocks))' in folder,'both planners independently reject ambiguous destination choices')
check('String key=BlockManagerState.blockName(b)' in selection and 'BlockManagerState.blockName(blocks.get(i))' in folder,'unnamed rows never alias literal null name in planner indexes')
check('check.setEnabled(!item.protectedName&&!item.ambiguousName)' in dialogs,'ambiguous checkbox disabled')
check('if(item.ambiguousName){new MaterialAlertDialogBuilder' in dialogs and 'item.matches' in dialogs,'tap explains ambiguity/count rather than choosing a random copy')
check('!item.protectedName&&!item.ambiguousName&&!"existing".equals(item.status)' in dialogs,'safe-select-all cannot enable ambiguous update/move/restore')
check('case "ambiguous"->R.string.block_review_ambiguous' in dialogs,'explicit localized ambiguity status')
check('validateImportTransition(before,after)' in history and 'same(legacyRows(before.blocks),legacyRows(after.blocks))' in state,'commit boundary protects existing anomalies and rejects introduced ones')
check('for(var row:blocks)out.blocks.add(copyRow(row))' in state and 'JSON.fromJson(JSON.toJson(this)' not in state,'deep state copy avoids lossy Object-number roundtrip')
check('serializeNulls()' in state and 'ToNumberPolicy.BIG_DECIMAL' in history and 'serializeNulls()' in history,'legacy null/precise numeric metadata retained in state and durable checkpoint')
check('if(BlockManagerState.same(oldRows,importedRows))continue' in history,'untouched duplicate groups do not block undo')
check('currentRows.size()>1' in history and 'ambiguous identity; all copies kept' in history,'later duplicate conflict preserves all copies')
check('preview(record,BlockManagerState.readForImport(path,palettes))' in manager and 'preview(record,BlockManagerState.readForImport(blocks,palettes))' in history,'both undo preview and confirmation use legacy-safe read')
check('record.undone=true' in history and 'BlockFolderFiles.commit(files)' in history,'one-use durable undo and atomic file writer retained')
values={}
for locale in ('values','values-ar'):
 pairs=[(x.attrib['name'],x.text or '') for x in ET.parse(ROOT/f'app/src/main/res/{locale}/strings.xml').getroot().findall('string') if x.attrib.get('name','').startswith('block_review_ambiguous')]
 check(len(pairs)==len(dict(pairs))==2,f'{locale} conflict resources exist exactly once');values[locale]=dict(pairs)
check(values['values'].keys()==values['values-ar'].keys(),'EN/AR resource parity')
check(all(re.findall(r'%\d+\$[ds]',v)==re.findall(r'%\d+\$[ds]',values['values-ar'][k]) for k,v in values['values'].items()),'EN/AR placeholder parity')
print(f'Legacy block import UI wiring: {checks} checks PASS (static source/XML only; not device UI)')
