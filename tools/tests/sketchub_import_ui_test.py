"""Static Sketchub source-import wiring; not an Android UI, network or lifecycle test."""
from pathlib import Path
import re
import xml.etree.ElementTree as ET
ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / 'app/src/main/java'
BASE = JAVA / 'pro/sketchware/activities/main/fragments'
activity = (BASE / 'projects_store/SketchubDownloadActivity.java').read_text()
account = (BASE / 'projects_store/api/SketchubAccount.java').read_text()
sheet = (BASE / 'projects/ImportAndroidProjectSheet.java').read_text()
router = (BASE / 'projects_store/SketchubProjectArchive.java').read_text()
search = (BASE / 'projects_store/SketchubSearchActivity.java').read_text()
checks = 0

def check(value, message):
    global checks
    checks += 1
    assert value, message

check(activity.count('inspectDownloaded(session);') == 2, 'account and captcha downloads must share inspection')
check('account.download(projectId, session.download)' in activity, 'API route bypassed staged download')
check('SketchubProjectArchive.copyDownload(in, out)' in activity and 'SketchubProjectArchive.copyDownload(in, out)' in account, 'download size checks missing')
check('unwrap(' not in account, 'account path still unwraps first arbitrary ZIP')
check('isZip(' not in activity and 'PK' not in activity, 'magic-byte-only classification still used')
check('projectId + ".swb"' not in activity and 'File.createTempFile' in router, 'download paths must not depend on external project ID')
check('new ImportAndroidProjectSheet' in activity and 'showWithSource(candidate.file,' in activity, 'source project not handed to existing review/import sheet')
check('candidate.kind == SketchubProjectArchive.Kind.SWB' in activity and 'restore(session, candidate)' in activity, 'SWB restore route missing')
check('candidates.size() == 1' in activity and '.setItems(labels' in activity, 'multiple candidates silently selected')
check('R.string.store_sketchub_android_message' in activity, 'Android conversion warning/confirmation missing')
check('candidate.localLibraries' in activity and 'R.string.backup_dont_copy' in activity, 'local-library copy choice missing')
check('ProjectsFragment.refreshOnShow = true' in activity, 'project list not refreshed')
check('sourceSheet.dismiss()' in activity and 'pendingSession.close()' in activity, 'host cleanup not wired')
check('finally { if (sourceCleanup != null) sourceCleanup.run(); }' in sheet, 'source cleanup must wait for worker completion')
check(sheet.index('executor.execute(() -> {\n                try { deleteExtractedDir(); }') < sheet.index('executor.shutdown();'), 'cleanup queued after executor shutdown')
check('showWithSource(source, null)' in sheet, 'existing GitHub/local API compatibility lost')
check('Files.createTempDirectory(importCache.toPath()' in sheet, 'parallel import extraction directory collision')
check(sheet.index('extractedDir = out; //') < sheet.index('int count = unzip(source, out);'), 'failed partial extraction cannot be cleaned')
check('ZipFile archive = new ZipFile(zip)' in sheet and 'ZipInputStream zis' not in sheet, 'extraction must use the validated central-directory interpretation')
check('ImportReviewUi.inventory' in sheet and 'ProjectSourceUpdate.choose' in sheet, 'source-review/update safeguards removed')
check('android_studio_project' in search, 'Android Studio search type missing')
check('crc.getValue()!=entry.getCrc()' in router and 'budget.expanded>MAX_BYTES' in router, 'stream/CRC validation missing')
check('source.startsWith(module+"src/")' in router and 'AndroidManifest.xml' in router, 'source detection accepts any ZIP')
check('if(project&&data)' in router, 'SWB content validation missing')
check('android&&name.toLowerCase(Locale.ROOT).endsWith(".zip")' in router, 'source ZIP assets might be unwrapped')
check('Collections.unmodifiableList(out)' in router, 'candidate list mutable')
used = set(re.findall(r'R\.string\.(store_sketchub_\w+)', activity))
for locale in ['values', 'values-ar']:
    strings = {e.get('name'): e.text for f in (ROOT / 'app/src/main/res' / locale).glob('*.xml') for e in ET.parse(f).getroot() if e.tag == 'string'}
    check(all(strings.get(key) for key in used), locale + ' missing Sketchub import strings')
print(f'Sketchub source-import UI wiring: {checks} checks PASS (static source/XML only)')
