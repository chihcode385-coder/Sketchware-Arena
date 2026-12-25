"""Static wiring checks only: does not emulate Android/Sora or a real GitHub account."""
from pathlib import Path
import xml.etree.ElementTree as ET
root = Path(__file__).resolve().parents[2]
base = root / 'app/src/main/java/pro/sketchware/activities/github'
browser = (base / 'GitHubBrowserActivity.java').read_text()
activity = (base / 'GitHubFileEditorActivity.java').read_text()
model = (base / 'GitHubFileEditorModel.java').read_text()
client = (base / 'GitHubClient.java').read_text()
checks = 0

def check(value, reason):
    global checks
    checks += 1
    assert value, reason

click = browser.split('public void onClick(')[1].split('public void onLongClick(')[0]
check('GitHubFileEditorActivity.class' in click and 'onLongClick(entry)' not in click, 'tap must open editor, not actions sheet')
check('"dir".equals' in click and 'load();' in click, 'folder navigation retained')
check('item.has("target")' in click and 'item.has("submodule_git_url")' in click, 'non-regular entries refused')
check('.putExtra(EXTRA_READ_ONLY, readOnly)' in click, 'write permission not passed')
check('RESULT_OK) load();' in browser, 'repository not refreshed after commit')
long_press = browser.split('public void onLongClick(')[1].split('// ------------------------------------------------------------------ download')[0]
for action in ['download(item)', 'rename(item)', 'delete(item)', 'openUrl(']:
    check(action in long_press, 'long press action lost: ' + action)
check('if (!readOnly)' in long_press, 'read-only actions exposed')
check('new ViewModelProvider(this)' in activity and 'Activity' not in model.replace('Activity recreation', ''), 'draft lifetime must not capture activity')
check('model.readOnly' in activity and 'setEditable(model.loaded && !model.busy && !model.readOnly)' in activity, 'read-only/busy editor editable')
check('model.busy || model.readOnly || !model.dirty()' in activity, 'save UI lacks guards')
check('model.dirty()' in activity and 'unsaved_changes_dialog_warning_message' in activity, 'back discard warning missing')
check('github_editor_reload_warning' in activity, 'reload discards without confirmation')
check('binding.editor.release()' in activity, 'Sora not released')
check('UI.addSystemWindowInsetToMargin(binding.editorContainer' in activity, 'IME inset absent')
check('api.code == 409 || api.code == 422' in activity, 'conflicts not surfaced')
check('if (model.saves > 0) setResult(RESULT_OK)' in activity, 'success result must require confirmed save')
check('request("PUT", "/repos/" + fullName + "/contents/" + encodePath(path)' in client, 'not using guarded contents update')
check('.put("sha", expectedSha)' in client and '.put("branch", branch)' in client, 'expected SHA/branch missing')
check('nextSha.isEmpty()' in client, 'empty response SHA can claim success')
check('null, 2 * 1024 * 1024)' in client and 'readBounded(in, maxBytes)' in client, 'blob response not bounded')
check('GitHubTextFile.checkSize(entry.getLong("size"))' in client and 'GitHubTextFile.checkSize(blob.getLong("size"))' in client, 'size checks absent')
manifest = ET.parse(root / 'app/src/main/AndroidManifest.xml')
ns = '{http://schemas.android.com/apk/res/android}'
entry = [e for e in manifest.findall('.//activity') if e.get(ns+'name') == 'pro.sketchware.activities.github.GitHubFileEditorActivity']
check(len(entry) == 1 and entry[0].get(ns+'exported') == 'false', 'editor must not accept external intents')
for lang in ['values', 'values-ar']:
    strings = {e.get('name') for e in ET.parse(root / f'app/src/main/res/{lang}/strings.xml').getroot()}
    check(all('github_editor_'+s in strings for s in ['save','reload','conflict','read_only','unsupported','too_large']), 'translations incomplete: '+lang)
ET.parse(root / 'app/src/main/res/layout/activity_github_file_editor.xml')
print(f'GitHub editor static wiring: {checks} checks PASS (not device UI tests)')
