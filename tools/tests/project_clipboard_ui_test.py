"""Static clipboard wiring only; this is NOT an Android UI/instrumentation test."""
from pathlib import Path
import re
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / 'app/src/main/java'
RES = ROOT / 'app/src/main/res'
A = '{http://schemas.android.com/apk/res/android}'
APP = '{http://schemas.android.com/apk/res-auto}'
checks = 0

def check(value, message):
    global checks
    checks += 1
    assert value, message

def read(path):
    return (JAVA / path).read_text()

ui = read('pro/sketchware/clipboard/ProjectClipboardUi.java')
logic = read('com/besome/sketch/editor/LogicEditorActivity.java')
design = read('com/besome/sketch/design/DesignActivity.java')
events = read('a/a/a/rs.java')
buttons = read('com/besome/sketch/editor/event/CollapsibleEventLayout.java')
editor = read('com/besome/sketch/editor/view/ViewEditor.java')
plan = read('pro/sketchware/clipboard/ClipboardPastePlan.java')
store = read('pro/sketchware/clipboard/ProjectClipboard.java')

for name in ['design_menu', 'logic_menu']:
    tree = ET.parse(RES / 'menu' / (name + '.xml')).getroot()
    items = [e for e in tree if e.get(A + 'id') == '@+id/project_clipboard_open']
    check(len(items) == 1, name + ' clipboard icon missing/duplicated')
    check(items[0].get(APP + 'showAsAction') == 'always', name + ' clipboard access hidden in overflow')
    check(items[0].get(A + 'icon') == '@drawable/ic_project_clipboard', name + ' icon mismatch')
check(ET.parse(RES / 'drawable/ic_project_clipboard.xml').getroot().tag == 'vector', 'clipboard icon not valid vector XML')
check('ProjectClipboardUi.show(this,clipboardHost())' in logic, 'Logic toolbar handler missing')
check('ProjectClipboardUi.show(this,clipboardHost())' in design, 'Designer toolbar handler missing')
check('getClipboardSelectedView()' in editor and 'viewEditor.getClipboardSelectedView()' in design, 'Designer selection not exposed/wired')
check('cC.c(sc_id).a(projectFile.getXmlName()' in design, 'Designer paste add-history missing')
check('bC.d(scId).a(s(),added' in logic, 'Logic paste add-history missing')
check('previous.contains(o.getChildAt(n))' in logic and 'o.g=previousId' in logic, 'Logic failed insertion cleanup missing')
check('clipboardBlocks' in logic and 'M,id,eventName,clipboardBlocks' in logic, 'drag group copy not retained')
check('R.string.clipboard_copy' in buttons and 'id == 3' in events and 'copyClipboardMember(currentActivity,eventBean)' in events, 'Event row copy missing')
check('store.add(entry)' in ui and 'store::entries' in ui, 'persistent history not wired')
check('store(activity,host).remove(entry.id)' in ui and 'store(activity,host).clear()' in ui, 'history delete/clear missing')
check('setPositiveButton(R.string.clipboard_paste' in ui and 'ClipboardPastePlan.prepare' in ui, 'paste review missing')
check('targetJava' in ui and 'R.string.clipboard_changed' in ui, 'screen-change guard missing')
check('preview.setMaxLines(3)' in ui and 'entry.sourceXml' in ui, 'preview/source labels missing')
check('onResume' not in ui and 'onPause' not in ui, 'clipboard unexpectedly reopens on navigation')
check('ClipboardManager' not in ui and 'SYSTEM_ALERT_WINDOW' not in ui, 'system clipboard or overlay introduced')
check('ATOMIC_MOVE' in store and 'getFD().sync()' in store, 'atomic private history persistence missing')
check('workspace' in store and 'getCanonicalPath()' in store, 'workspace scope missing')
check('Fill existing empty event' in plan and 'Already exists:' in plan, 'empty/nonempty existing event distinction missing')
check('requiredResources' in plan and 'Resource changed after review:' in plan, 'stale resource guard missing')
check('old.restore(model,file)' in plan, 'model rollback missing')

used = set(re.findall(r'R\.string\.(clipboard_\w+)', ui + logic + design + buttons))
for locale in ['values', 'values-ar']:
    strings = {e.get('name'): e.text for f in (RES / locale).glob('*.xml') for e in ET.parse(f).getroot() if e.tag == 'string'}
    check(all(strings.get(key) for key in used), locale + ' missing clipboard translations: ' + str(used - strings.keys()))
print(f'Project clipboard UI wiring: {checks} checks PASS (static XML/source only)')
