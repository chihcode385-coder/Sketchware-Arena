import os, sys
root = sys.argv[1]  # flutter-src
p = os.path.join(root, 'engine/src/flutter/third_party/dart/runtime/BUILD.gn')
s = open(p).read()
if 'dart_target_os_override' not in s:
    a = 'config("dart_os_config") {\n  defines = []\n'
    assert s.count(a) == 1, 'anchor dart_os_config'
    start = s.index(a)
    end = s.index('\n}\n', start)
    blk = s[start:end]
    blk = blk.replace(a, a + '  _tos = target_os\n  if (dart_target_os_override != "") {\n    _tos = dart_target_os_override\n  }\n', 1)
    n = blk.count('(target_os ==')
    assert n >= 7, n
    blk = blk.replace('(target_os ==', '(_tos ==')
    s = s[:start] + 'declare_args() {\n  # Sketchware: build gen_snapshot for another target OS (e.g. ios, mac).\n  dart_target_os_override = ""\n}\n\n' + blk + s[end:]
    open(p, 'w').write(s)
    print('patched', p)
g = os.path.join(root, 'engine/src/flutter/tools/gn')
s = open(g).read()
a = "if args.target_os in ['android'] and gn_args['target_cpu'] in ['x64', 'arm64']:"
if 'SKW_IOS_GS' not in s:
    assert s.count(a) == 1, 'anchor compressed'
    s = s.replace(a, a[:-1] + " and not os.environ.get('SKW_IOS_GS'):")
    open(g, 'w').write(s)
    print('patched', g)
