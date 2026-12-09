#!/usr/bin/env python3
import hashlib
import json
from pathlib import Path
import sys
import zipfile

apk, exported, output = map(Path, sys.argv[1:4])
obsolete = ['in', 'nitom', 'app']
needles = [separator.join(obsolete).encode(encoding) for separator in ['.', '/'] for encoding in ['utf-8', 'utf-16-le']]
report = {'apk': apk.name, 'bytes': apk.stat().st_size, 'sha256': hashlib.sha256(apk.read_bytes()).hexdigest(), 'legacyPackageEntries': [], 'sourceOrKeyEntries': [], 'hermesMatchesExport': False, 'nativeLibraries': []}
with zipfile.ZipFile(apk) as archive:
    for item in archive.infolist():
        parts = Path(item.filename).parts
        if item.filename.startswith('/') or '\\' in item.filename or '..' in parts:
            raise SystemExit('Unsafe APK member path')
        if item.is_dir():
            continue
        if item.filename.lower().endswith(('.map', '.ts', '.tsx', '.js', '.jsx', '.keystore', '.jks', '.p12', '.pem')):
            report['sourceOrKeyEntries'].append(item.filename)
        data = archive.read(item)  # zipfile validates the member CRC while reading.
        if any(needle in data for needle in needles):
            report['legacyPackageEntries'].append(item.filename)
        if item.filename == 'assets/index.android.bundle':
            report['hermesMatchesExport'] = data == exported.read_bytes()
            report['hermesBytes'] = len(data)
            report['hermesMagic'] = data[:8].hex()
        if item.filename.startswith('lib/') and item.filename.endswith('.so'):
            if not item.filename.startswith('lib/arm64-v8a/') or data[:4] != b'\x7fELF' or int.from_bytes(data[18:20], 'little') != 183:
                raise SystemExit('Expected arm64 ELF native libraries only')
            report['nativeLibraries'].append(item.filename)
output.write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
if report['legacyPackageEntries'] or report['sourceOrKeyEntries'] or not report['hermesMatchesExport'] or report.get('hermesMagic') != 'c61fbc03c103191f' or not report['nativeLibraries']:
    raise SystemExit('APK compiled-payload/legacy/source/key verification failed')
print(f'APK verified: arm64 libraries, exact compiled Hermes, no superseded package, raw TS/maps or signing stores ({report["bytes"]} bytes)')
