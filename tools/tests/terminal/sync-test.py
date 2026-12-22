#!/usr/bin/env python3
"""Exercise the actual generated Flutter sync section with real rsync (no SDK/network)."""
import os, pathlib, subprocess, sys, tempfile
script=pathlib.Path(sys.argv[1]).read_text()
section=script[script.index('ANDROID_EXCLUDES='):script.index('ok "Reusing this project')]
with tempfile.TemporaryDirectory() as t:
    root=pathlib.Path(t); src=root/'src'; work=root/'work'
    src.mkdir(); work.mkdir(); (src/'lib').mkdir(); (src/'lib/main.dart').write_text('same')
    (src/'sketchware').mkdir(); (work/'build').mkdir(); (work/'build/sentinel').write_text('keep')
    (work/'.dart_tool').mkdir(); (work/'.dart_tool/package_config.json').write_text('{}')
    (work/'.sw-cache').mkdir(); (work/'.sw-cache/pub.stamp').write_text('stamp')
    (work/'pubspec.lock').write_text('resolved')
    (work/'stale.dart').write_text('remove')
    env=dict(os.environ,SRC=str(src),WORK=str(work))
    def sync(): subprocess.run(['bash','-eu','-c','fail() { echo "$*" >&2; exit 1; };\n'+section],env=env,check=True)
    sync(); main=work/'lib/main.dart'; os.utime(main,(1577836800,1577836800))
    os.utime(src/'lib/main.dart',None); sync()
    assert main.stat().st_mtime_ns==1577836800000000000, 'regenerated identical source touched work timestamp'
    assert (work/'build/sentinel').read_text()=='keep'
    assert (work/'.dart_tool/package_config.json').exists() and (work/'.sw-cache/pub.stamp').exists()
    assert (work/'pubspec.lock').read_text()=='resolved' and not (work/'stale.dart').exists()
    (src/'lib/main.dart').write_text('edit'); sync(); assert main.read_text()=='edit'
    (src/'lib/main.dart').unlink(); sync(); assert not main.exists()
    # An explicitly supplied lockfile must override the generated one.
    (src/'pubspec.lock').write_text('source lock'); sync(); assert (work/'pubspec.lock').read_text()=='source lock'
print('PASS real-rsync: unchanged-source mtime, edit/delete, retained project outputs/resolution, explicit/generated lockfile')
