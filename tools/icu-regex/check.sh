#!/usr/bin/env bash
# Compiles every Regex literal in the app with ICU (Android's regex engine), which is stricter than
# the JVM's: e.g. an unescaped '}' is fine on the desktop but crashes on a phone. Needs libicu-dev.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; root="$here/../.."
g++ -O1 "$here/check.cpp" -o /tmp/icu-check $(pkg-config --cflags --libs icu-uc icu-i18n)
python3 - "$root" > /tmp/icu-patterns.txt <<'PY'
import re,glob,sys,os
os.chdir(sys.argv[1])
def unesc(s): return re.sub(r'\\(.)', lambda m: {'n':'\n','t':'\t','\\':'\\','"':'"','$':'$'}.get(m.group(1),'\\'+m.group(1)), s)
for f in glob.glob('**/src/main/**/*.kt', recursive=True):
    src=open(f).read()
    for m in re.finditer(r'Regex\(\s*"""(.*?)"""', src, re.S):
        print(f"{f}:{src[:m.start()].count(chr(10))+1}\t" + m.group(1).replace('$termAlternation','sister|bro').replace('\n','\\n'))
    for m in re.finditer(r'Regex\(\s*"((?:[^"\\]|\\.)*)"', src):
        print(f"{f}:{src[:m.start()].count(chr(10))+1}\t" + unesc(m.group(1)).replace('\n','\\n'))
PY
/tmp/icu-check /tmp/icu-patterns.txt
