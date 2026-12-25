# Project-folder ZIP / grid / single SketHub search (task171)

## User contract

* Folder options -> **Export project folder (ZIP)** opens Android's save-document
  picker. The shared builder creates ordinary full SWB backups with existing
  `ProjectFiles.createSwb` / `BackupFactory`, including local libraries and used
  custom blocks under the existing SWB contract. It exports only the selected
  folder's subtree, including nested/empty folders and custom folder icons.
* Projects -> Import -> **Import project folder (ZIP)** opens the document picker.
  The selected ZIP is staged privately, checked completely, then summarized for
  confirmation. Integrated local-library restoration is an explicit separate
  copy / don't copy / cancel decision, just like normal SWB restoration.
* Imported projects get new local IDs; imported folders get new UUIDs. Existing
  folders are never merged and existing projects are not updated. A same-name
  root gets ` (2)`, ` (3)`, etc., under the selected destination. Importing a folder
  archive is different from importing an arbitrary ZIP/Android Studio project
  or the existing on-device folder-of-SWB action; those remain available.
* Restores finish before one atomic replacement of folder metadata/mappings.
  Reported failures roll back newly restored project paths, including a failed
  current ID; original project paths/mappings are never rollback targets. A
  list-directory reservation avoids allocating an ID already being created.
  Metadata failure restores in-memory state and cleans new icon files. This is
  not a cross-file power-loss/process-death transaction. A process killed during
  restore may leave new unassigned projects/private cache files. Globally copied
  local libraries are not deleted on rollback because they may be shared.
* SWB contents use the existing backup/restore codec unchanged. This adds no
  remote upload, no automatic code execution and no new library downloads.
  The existing restore contract does not include arbitrary generated build
  output/history/Git credentials. Folder icon counts and item actions remain.

## Portable ZIP v1

`project-folder.json`:

```json
{
  "format": "sketchware-project-folder",
  "version": 1,
  "folders": [
    {"id": "f0", "parent": "", "name": "Games", "icon": "icons/f0.png"},
    {"id": "f1", "parent": "f0", "name": "Empty child"}
  ],
  "projects": [{"entry": "projects/p0.swb", "folder": "f0"}]
}
```

Parents precede children; exactly one root. The ZIP has exactly the manifest and
its declared files, with generated canonical paths (never user folder names or
local project IDs as extraction paths). No raw extraction into the project tree
occurs. Duplicate keys/entries/IDs, cycles, escaping/extra/missing files,
unsupported versions, incomplete structures and CRC/size mismatches are rejected.
Every nested SWB is structurally checked and its payload CRCs are streamed through
before any local project is changed. Metadata validity beyond structural checks
is still enforced by the existing SWB restore engine.

Limits: 4 MiB manifest, 4,096 folders, 10,000 projects, 64 folder levels (including
the target's existing ancestors), 1 MiB per folder icon; 2 GiB outer ZIP/expanded
payloads and 2 GiB aggregate expanded inner SWB data. These archive safety limits
are independent of the removed Block Manager JSON size limit. Large exports may
need several copies' worth of free cache space while staging.

## Tests

Compile the following from source with the app's Android API and dependencies:
`ProjectFolderArchive`, `ProjectFolderTransfer`, `ProjectFoldersManager`,
`ProjectFiles`, `ExternalSwbFile`, `BackupFactory`, and the existing project models,
`SketchwarePaths` and helper APIs. Run:

```
java -cp "$TEST_CP" pro.sketchware.projects.manager.ProjectFolderArchiveTest
python3 tools/tests/project_manager_ui_test.py
```

Use the existing headless Android bytecode compatibility flags when required by
APK-derived desktop dependencies; compile the tested production sources rather
than executing no-code API stubs. No personal archive/device/network is needed.

`ProjectFolderArchiveTest`: **90 JVM checks**. Real portable ZIP and SWB files;
real SWB backup + restore + full folder exporter; existing Designer byte/mapping
preservation; reopened real eC Logic/Designer; helper/resources/icon retention;
exact selected subtree; empty folders; nested mapping; root collisions/repeated
imports; same production fresh-ID/restore/rollback path as the UI; injected
restore/metadata and real metadata IO failures; disk reload; malformed archive
validation; outer/inner CRC failures; stream-read/staged-export failure cleanup.

`project_manager_ui_test.py`: **27 static source/XML checks**. One shared toolbar
search on SketHub, correct tab-scoped search action/hint, removal of the duplicate
in-content card, two-column folder grid with matching binding IDs, no full-width
folder override, list/grid pool reset, icons/counts/open/options retained, SAF
import/export actions and saved pending destination IDs, English/Arabic labels.
The folder/project adapters use the selected mode for styling instead of testing
`holder.getItemViewType()==1`: isolated ConcatAdapter types are globally remapped
and do not reliably equal the child adapter's local grid type.

Static UI checks are not Android instrumentation. File-provider grants, save/open
pickers, cancellation/rotation/process death, toolbar taps/menu lifecycles,
list/grid scrolling/RTL and actual rendering still need a real device. Whole
Android + Flutter CI is a separate delivery gate. Rerun the existing block and
importer suites, especially task170's safe-update and Activity-inheritance tests.
