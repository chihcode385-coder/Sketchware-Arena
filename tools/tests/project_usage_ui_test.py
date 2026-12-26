#!/usr/bin/env python3
"""Static source/resource contracts only; not Android instrumentation."""
from pathlib import Path
import re
import xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[2]
def read(path):return (ROOT/path).read_text()
base='app/src/main/java/pro/sketchware/refactor/'
ui=read(base+'ProjectUsageUi.java');capture=read(base+'ProjectUsageCapture.java');index=read(base+'ProjectUsageIndex.java');report=read(base+'ProjectUsageReport.java')
design=read('app/src/main/java/com/besome/sketch/design/DesignActivity.java');menu=read('app/src/main/java/pro/sketchware/menu/RunOptionsSheet.java');refactor=read(base+'BlockRefactorActivity.java')
checks=0
def check(condition,why):
 global checks
 checks+=1
 assert condition,why
check('Menu.NONE, 51, Menu.NONE, R.string.usage_title' in design and 'ProjectUsageUi.show(this, sc_id)' in design,'editor menu entry')
check('!ProjectLanguage.isFlutter(sc_id) && !ProjectLanguage.isWeb(sc_id)' in design,'Java/Kotlin gate')
check('case 51:' in menu and 'case 51: return R.drawable.ic_mtrl_search;' in menu,'options sheet section and icon')
check('ProjectUsageUi.show(this, scId)' in refactor,'existing per-screen refactor entry')
check('setOnLongClickListener' in refactor and 'ProjectUsageUi.showForSymbol' in refactor,'long-press symbol opens exact project references')
check('project.equals(jC.a.a)' in ui and 'project.equals(jC.b.e)' in ui,'current project identity guard')
check('jC.a(' not in ui and 'jC.b(' not in ui and 'jC.' not in capture,'no side-effecting model loading')
check('Snapshot snapshot=ProjectUsageCapture.capture(jC.a,jC.b)' in ui and 'PmUi.EXECUTOR.execute' in ui,'UI-thread detached capture then worker indexing')
check('generation.get()!=mine' in ui and 'generation.incrementAndGet()' in ui,'stale/cancelled work gated')
check('activity.isDestroyed()' in ui and 'setOnDismissListener' in ui,'lifecycle callback gates')
check('postDelayed(applyQuery,180)' in ui and 'removeCallbacks(applyQuery)' in ui,'debounced and cleaned query updates')
check('new RecyclerView' in ui and 'new LinearLayoutManager' in ui,'recycled result lists')
check('ProjectUsageCapture.resolve(reference,jC.a,jC.b)' in ui,'navigation revalidated')
check('EXTRA_HIGHLIGHT_BLOCK,reference.blockId' in ui and 'putExtra("project_file",file)' in ui,'exact screen/block navigation')
check('expected.parameters' in capture and 'Duplicate block ID' in capture and 'source block changed' in capture,'stale and duplicate block guard')
check('Custom View binding changed' in capture,'stale custom-layout context guard')
check('"layout:"+file.getXmlName()' in capture and 'if(file.getJavaName().isEmpty())continue' in capture,'custom layouts do not collapse to empty Java namespace')
check('"_drawer_"+v.id' in capture,'drawer identity separated from main-layout id')
check('routes.put(key,null)' in capture and 'route==null?""' in capture,'ambiguous/unregistered event destinations not guessed')
check('CustomVariableUtil.getVariableName' in capture and 'v.first==9' in capture,'custom Variables handled and imports excluded')
check('Collections.unmodifiableList' in index and 'new ArrayList<>(parameters' in index,'immutable detached values')
check('POSSIBLE_TEXT' in index and 'EVENT_TARGET' in index and 'STRUCTURED' in index,'separate evidence classes')
check('Kind.VIEW?g.viewScreen:g.screen' in index,'onBindCustomView child scope separate from Activity scope')
check('VARIABLE_MENUS.contains(menu)' in index and "menu.indexOf('.')" in index,'named menu labels parsed without accepting arbitrary var-prefixed custom menus')
check('LIST_MENUS' in index and 'VIEW_MENUS' in index and 'COMPONENT_MENUS' in index,'typed menu reference categories')
check('b.opcode.equals("definedFunc")' in index and 'calls.add(new Call' in index,'structured call graph')
check('definitionEventKey' in index and 'storedName+"_moreBlock"' in index,'return-annotated MoreBlock graph identities')
check('ArrayDeque<String>' in index and 'visited.add(node)' in index and 'new Walk(out,true)' in index,'iterative bounded hierarchy traversal')
check('index.walk(symbol,callers[0],transitive.isChecked(),1000)' in ui,'both directions, direct/transitive and explicit display budget')
check('MAX_BLOCKS=40000' in index and 'MAX_GRAPHS=40000' in index and 'MAX_REFERENCES=300000' in index and 'no partial results' in index,'complete-snapshot budgets')
check('setMessage(R.string.usage_export_consent)' in ui and 'reports/project-usages' in ui,'explicit local full-report export consent')
check('UUID.randomUUID()' in report and 'Files.createTempFile' in report and 'Files.move(temp,target)' in report and 'Files.deleteIfExists(temp)' in report,'unique staged report publication and cleanup')
check('getFD().sync()' in report and 'MAX_BYTES=64L*1024*1024' in report and 'size>MAX_BYTES-written' in report,'durable bounded output')
check('"version").value(1)' in report and '"snapshotAt"' in report and '"source").value("open-project-model")' in report,'version and snapshot provenance')
check('r.expected' not in report and 'r.parameters' not in report and '"parameters"' not in report,'report omits raw values')
check('ProjectLanguage.' not in capture and 'ProjectLanguage.' not in ui,'no language-setting auto-repair during inspection')
check(not any(word in ui+capture+index+report for word in ['OkHttpClient','RequestNetwork','AiAssistant','rename(symbol','refactor.delete(']),'offline read-only feature, no model edits or AI submission')
resources={}
for locale in ('values','values-ar'):
 xml=ET.parse(ROOT/f'app/src/main/res/{locale}/strings.xml')
 pairs=[(e.attrib.get('name'),e.text or '') for e in xml.getroot().findall('string') if e.attrib.get('name','').startswith('usage_')]
 check(len(pairs)==len(dict(pairs)),f'{locale}: no duplicate usage strings')
 resources[locale]=dict(pairs)
check(resources['values'].keys()==resources['values-ar'].keys(),'EN/AR key parity')
check(all(re.findall(r'%\d+\$[ds]',v)==re.findall(r'%\d+\$[ds]',resources['values-ar'][k]) for k,v in resources['values'].items()),'EN/AR format placeholder parity')
used=set(re.findall(r'R.string.(usage_\w+)',ui+design+refactor))
check(used<=resources['values'].keys(),'all referenced strings exist')
check('not proof' in resources['values']['usage_empty'] and 'not a resolved' in resources['values']['usage_possible_text'],'no false unused/resolved claim')
plan=read('tools/FEATURE_EXPANSION_76.md');ids=re.findall(r'^\| (F\d+) \|',plan,re.M)
check(len(ids)==76 and set(ids)=={f'F{n:02d}' for n in range(1,77)},'76 distinct tracked feature scopes, not 76 completion claims')
print(f'Project reference UI wiring: {checks} checks PASS (static source/XML only; not device UI)')
