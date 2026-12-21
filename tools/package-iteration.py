#!/usr/bin/env python3
"""Copy a freshly built iteration APK and a source archive, without hash manifests."""
import argparse
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile

root = Path(__file__).resolve().parent.parent
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--output', type=Path, required=True)
out = parser.parse_args().output.resolve()
apk = root / 'app/build/outputs/apk/debug/app-debug.apk'
docs = ['README.md', 'TEST_REPORT.md', 'DESKTOP_COMPARISON.md', 'REFERENCE_NOTES.md', 'RUNNER.md']
if (root / '.git').exists():
    files = subprocess.check_output(
        ['git', 'ls-files', '-z', '--cached', '--others', '--exclude-standard'], cwd=root
    ).decode().split('\0')
else:
    # A delivered source ZIP has no Git metadata. Keep generated files out on repack.
    ignored = {'.gradle', '.kotlin', '.idea', 'build', 'build-logs', '__pycache__', '.git'}
    files = [p.relative_to(root).as_posix() for p in root.rglob('*')
             if not ignored.intersection(p.relative_to(root).parts) and p.is_file()
             and p.suffix not in {'.apk', '.zip', '.jks', '.keystore', '.pyc', '.tmp'}]
excluded = {'local.properties', 'keystore.properties', 'SHA256SUMS'}
with TemporaryDirectory() as tmp:
    srczip = Path(tmp) / 'AndCode-source.zip'
    with ZipFile(srczip, 'w', ZIP_DEFLATED) as archive:
        for name in sorted(set(files) - excluded - {''}):
            path = root / name
            if path.is_file() and not path.is_symlink():
                archive.write(path, (Path(root.name) / name).as_posix())
    out.mkdir(parents=True, exist_ok=True)
    for source, name in [(apk, 'Suti-Code-debug.apk'), (srczip, 'Suti-Code-source.zip'), *((root / name, name) for name in docs)]:
        staging = out / ('.' + name + '.andcode-tmp')
        shutil.copyfile(source, staging)
        staging.replace(out / name)
