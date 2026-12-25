"""Source/XML wiring checks, not a substitute for Android UI or file-provider tests."""
from pathlib import Path
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
RES = ROOT / 'app/src/main/res'
JAVA = ROOT / 'app/src/main/java'
ANDROID = '{http://schemas.android.com/apk/res/android}'
checks = 0

def check(value, message):
    global checks
    checks += 1
    assert value, message

def layout(name):
    return ET.parse(RES / 'layout' / (name + '.xml')).getroot()

def ids(root):
    return [e.get(ANDROID + 'id', '').replace('@+id/', '') for e in root.iter() if e.get(ANDROID + 'id')]

main = layout('main')
store = layout('fragment_projects_store')
check('main_search_hint' in ids(main), 'shared app bar has one identifiable search hint')
check('store_search_bar' not in ids(store), 'no duplicate in-content SketHub search bar')
activity = (JAVA / 'pro/sketchware/activities/main/activities/MainActivity.java').read_text()
check('binding.toolbar.setOnClickListener' in activity and 'SketchubSearchActivity.start(this' in activity, 'shared toolbar opens store search')
check('currentNavItemId == R.id.item_sketchub' in activity, 'store search click is tab-scoped')
check('setText(R.string.store_search_hint)' in activity and 'setText(R.string.msg_search_for_projects)' in activity, 'hint resets in both directions')
store_source = (JAVA / 'pro/sketchware/activities/main/fragments/projects_store/ProjectsStoreFragment.java').read_text()
check('removeMenuProvider(searchMenu)' in store_source, 'store menu removed when hidden/destroyed')
check('store_search_bar' not in store_source, 'no dangling duplicate-search binding')

list_ids, grid_ids = set(ids(layout('myprojects_folder_item'))), set(ids(layout('myprojects_folder_grid_item')))
check(list_ids == grid_ids, 'folder grid has the exact IDs required by the existing binding')
check(layout('myprojects_folder_grid_item').tag == 'LinearLayout', 'same folder binding root type')
check(layout('myprojects_folder_grid_item').get(ANDROID + 'orientation') == 'vertical', 'folder tile is a vertical compact card')
fragment = (JAVA / 'pro/sketchware/activities/main/fragments/projects/ProjectsFragment.java').read_text()
mode = fragment[fragment.index('public void applyViewMode()'):fragment.index('public void applyViewMode()') + 1050]
check('GridLayoutManager(requireContext(), 2)' in mode, 'two-column grid enabled')
check('setSpanSizeLookup' not in mode, 'folders no longer forced to full-width spans')
check('getRecycledViewPool().clear()' in mode, 'toggle clears old list/grid holders')
folders = (JAVA / 'pro/sketchware/activities/main/fragments/projects/FoldersAdapter.java').read_text()
projects = (JAVA / 'com/besome/sketch/adapters/ProjectsAdapter.java').read_text()
check('R.layout.myprojects_folder_grid_item' in folders, 'folder adapter inflates the compact tile')
check('holder.getItemViewType() == 1' not in folders and 'holder.getItemViewType() == 1' not in projects, 'ConcatAdapter global view-type IDs do not decide local grid styling')
check('listener.onFolderClicked(folder)' in folders and 'listener.onFolderOptionsClicked(folder)' in folders, 'folder open/options actions retained')
check('bindIcon(holder, folder)' in folders and 'buildSummary(context, folder.id)' in folders, 'custom icons and counts retained')
check('export_folder' in ids(layout('bottom_sheet_folder_options')), 'folder options expose export')
check('import_project_folder' in ids(layout('bottom_sheet_import_options')), 'import sheet exposes portable folder import')
check('new ActivityResultContracts.CreateDocument("application/zip")' in fragment and 'new ActivityResultContracts.OpenDocument()' in fragment, 'SAF save and open pickers wired')
for key in ('export_project_folder', 'import_project_folder'):
    check(f'putString("{key}"' in fragment and f'getString("{key}"' in fragment, f'pending {key} retained across picker recreation')
check('ProjectFolderTransfer.exportFolder(this,folder,uri)' in fragment and 'ProjectFolderTransfer.importFolder(this,parent,uri)' in fragment, 'both picker callbacks invoke transfer')
for locale in ('values', 'values-ar'):
    root = ET.parse(RES / locale / 'strings.xml').getroot()
    names = [e.get('name') for e in root]
    check(len(names) == len(set(names)), f'no duplicate {locale} resources')
    check(all(name in names for name in ('pm_folder_export', 'pm_folder_import', 'pm_folder_confirm')), f'{locale} folder actions translated')
print(f'Project Manager / SketHub UI wiring: {checks} checks PASS (static XML/source only)')
