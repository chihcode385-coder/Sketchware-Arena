#!/usr/bin/env python3
"""Static wiring/resource contracts, not Android UI or instrumentation tests."""
from pathlib import Path
import re
import xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[2]
def read(path):return (ROOT/path).read_text()
base='app/src/main/java/pro/sketchware/refactor/'
plan=read(base+'ProjectRenamePlan.java');ui=read(base+'ProjectRenameUi.java');usage=read(base+'ProjectUsageUi.java')
refactor=read(base+'BlockRefactorActivity.java');design=read('app/src/main/java/com/besome/sketch/design/DesignActivity.java')
checks=0
def check(ok,message):
 global checks
 checks+=1
 assert ok,message
check('kind!=Kind.BLOCK_OPCODE' in usage and 'ProjectRenameUi.show(activity,project,symbol' in usage,'project-reference declaration action, not global opcode mutation')
check('ProjectRenameUi.show(this, scId, source' in refactor and 'refactor.rename(' not in refactor,'legacy button routes to guarded engine rather than broad old rename')
check('builder.setPositiveButton(R.string.rename_title' in refactor,'MoreBlocks no longer excluded from rename action')
check('CustomVariableUtil.getVariableName(symbol.name)' in refactor,'type-6 declaration names, not declaration strings passed as old name')
check('symbol.name + "_moreBlock"' in refactor,'annotated definition key retained at old entry point')
check('setPositiveButton(R.string.rename_preview,null)' in ui and 'ProjectRenamePlan.prepare(' in ui,'input leads to preview, not immediate mutation')
check('PmUi.EXECUTOR.execute' in ui and 'cancelled.get()||!dialog.isShowing()' in ui,'background preparation and cancellation gates')
check('activity.isFinishing()' in ui and 'activity.isDestroyed()' in ui,'worker callback lifecycle guards')
check('jC.a!=model||jC.b!=files' in ui,'worker callback revalidates live model identities')
check('private static boolean allowed' in ui and ui.count('!allowed(project)')>=5,'project/editor safety checked on input/preview/apply/Undo')
check('WeakReference<DesignActivity>' in design and '!host.isBuildRunning()' in design and '!host.codeMode.isActive()' in design,'no leaked Activity, active build/source-editor guard')
check('rename_limits' in ui and 'MaterialCheckBox acknowledge' in ui,'uncertain-source limitations shown with explicit acknowledgement')
check('setEnabled(false);acknowledge.setOnCheckedChangeListener' in ui and 'acknowledge.isChecked()' in ui,'apply disabled until acknowledged, acknowledgement forwarded')
check('(entries.size()+19)/20' in ui and 'Math.min(entries.size(),(current[0]+1)*20)' in ui,'all changes/warnings paginated rather than silently truncated')
check('plan.changes()' in ui and 'plan.warnings()' in ui and 'change.before' in ui and 'change.after' in ui,'before/after and distinct unresolved locations previewed')
check('plan.apply(jC.a,jC.b' in ui and 'undo.restore(jC.a,jC.b)' in ui,'apply and immediate guarded Undo wired')
check('setOnDismissListener(d->notify.run())' in ui and 'finished.compareAndSet(false,true)' in ui,'parent refresh occurs once after apply/Undo result closes')
check('onProjectRenamed()' in usage and 'dialog.dismiss();' in usage,'stale project-reference results closed after change')
refresh=design.split('public void onProjectRenamed() {',1)[1].split('\n    }',1)[0]
check(all(x in refresh for x in ['refreshViewTabAdapter();','refreshEventTabAdapter();','refreshComponentTabAdapter();','invalidateOptionsMenu();']),'all editor tabs refreshed, not only event list')
check('requestCode == REQUEST_BLOCK_REFACTOR && resultCode == RESULT_OK' in design and 'onProjectRenamed();' in design,'separate refactor Activity result reloads editor')
check('changed = true;\n        load();' in refactor,'old per-screen analysis rebuilt and result tracks changed state')
check('blocks.b.clear()' in ui and 'blocks.c.clear()' in ui and 'views.b.clear()' in ui and 'views.c.clear()' in ui,'in-place invalidation of old block/view history entries and positions')
check('a.a.a.bC.a();' not in ui and 'a.a.a.cC.a();' not in ui,'active Designer history instance not disposed/nullified')
check('synchronized(model)' in ui and 'model.k();' in ui and 'jC.a==model' in ui,'usual unsaved cache serialized under model lock only for current model')
check('Unsaved cache update failed; the in-memory rename remains applied' in ui,'cache failure not misreported as a rolled-back rename')
check('MAX_STATE_CHARS=32*1024*1024' in plan and 'MAX_STATE_CHARS-chars' in plan,'snapshot writer has explicit complete-state budget')
check('State staged=decode(before)' in plan and 'eC detached=new eC(model.a)' in plan and 'capture(detached,detachedFiles)' in plan,'index and staged modifications derive from same detached baseline')
check('Collections.unmodifiableList(new ArrayList<>(changes))' in plan,'immutable proposed changes')
check('newName.equals(requested.name)' in plan and 'RESERVED.contains(newName)' in plan and 'checkArguments(staged' in plan,'same/reserved and MoreBlock argument conflicts rejected')
check('other.screen.equals(symbol.screen)' in plan and 'otherName.equals(physicalNew)' in plan,'scope-aware declaration/physical drawer-name conflict checks')
check('matches!=1' in plan and 'Duplicate referenced block ID' in plan,'ambiguous declaration/reference blocks fail closed')
check('oldName=symbol.name' in plan and 'The declaration changed' in plan,'requested declaration resolved against fresh detached snapshot')
check('ref.evidence==Evidence.POSSIBLE_TEXT' in plan and 'left unchanged' in plan,'raw source treated as uncertain and not rewritten')
check('ProjectUsageIndex.menuKind(params.get(i))==symbol.kind' in plan,'only exact typed-menu kinds rewritten')
check('if(graphs.containsKey(name))throw' in plan and 'moveGraph(staged' in plan,'destination graphs never overwritten')
check('EVENT_TYPE_COMPONENT' in plan and 'EVENT_TYPE_DRAWER_VIEW' in plan and 'event.targetId=name' in plan,'registered event type and key migration checked')
check('layout_alignBaseline' in plan and 'child.preParent=physicalNew' in plan,'supported layout anchors and parent relations retargeted')
check('KotlinPropertyDeclaration.parse(stored)' in plan and 'parsed.storageValue()' in plan and 'field.matches()' in plan,'encoded Kotlin and conservative Java declaration-aware edits')
check('model!=owner' in plan and '!catalog.equals(catalog(files))' in plan and '!same(expected,encode(State.reference(model)))' in plan,'exact live model/catalog/state guard before apply and Undo')
check('if(used)throw' in plan and 'original.install(model);throw error' in plan,'one-use plans and whole-model rollback on failed publication')
check('requireCurrent(model,files,plan.after)' in plan,'Undo refuses to overwrite later edits')
check(not any(x in plan for x in ['OkHttpClient','AiAssistant','Files.write','model.k()','data.k()','jC.a(']),'core no save/loader/network/AI side effects')
resources={}
for locale in ('values','values-ar'):
 pairs=[(e.attrib.get('name'),e.text or '') for e in ET.parse(ROOT/f'app/src/main/res/{locale}/strings.xml').getroot().findall('string') if e.attrib.get('name','').startswith('rename_')]
 check(len(pairs)==len(dict(pairs)),f'{locale} no duplicate rename resource keys')
 resources[locale]=dict(pairs)
check(resources['values'].keys()==resources['values-ar'].keys(),'EN/AR key parity')
check(all(re.findall(r'%\d+\$[ds]',v)==re.findall(r'%\d+\$[ds]',resources['values-ar'][k]) for k,v in resources['values'].items()),'EN/AR format parity')
check(set(re.findall(r'R.string.(rename_\w+)',ui+usage+refactor))<=resources['values'].keys(),'all referenced rename resources exist')
check('not rewritten' in resources['values']['rename_limits'] and 'not retained' in resources['values']['rename_done_hint'],'no false all-source or durable Undo guarantee')
print(f'Project rename UI wiring: {checks} checks PASS (static source/XML only; not device UI)')
