"""Portable standalone builder for Rudra Radio & Hi-Fi (pure Java, JDK 17 + Android SDK 34).

Environment variables (optional if standard locations / PATH are set):
  JAVA_HOME       Path to JDK 17 installation
  ANDROID_HOME    Path to Android SDK (or ANDROID_SDK_ROOT)
  KEYSTORE_PATH   Existing keystore for release signing (otherwise generates local debug key)
  KEYSTORE_ALIAS  Key alias (default: rudra-radio)
  KEYSTORE_PASS   Keystore & key password (never printed or committed)

Flags:
  --unsigned      Produce an unsigned aligned APK (no keystore needed)
"""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[1]
EXE = '.exe' if os.name == 'nt' else ''


def run(cmd, env=None):
    res = subprocess.run([str(c) for c in cmd], env=env)
    if res.returncode != 0:
        raise SystemExit(res.returncode)


def resolve_jdk():
    env_jdk = os.environ.get('JAVA_HOME')
    if env_jdk and Path(env_jdk).is_dir():
        return Path(env_jdk).resolve()
    javac = shutil.which('javac')
    if javac:
        return Path(javac).resolve().parents[1]
    raise SystemExit('ERROR: JDK 17 not found. Set JAVA_HOME.')


def resolve_sdk():
    for var in ('ANDROID_HOME', 'ANDROID_SDK_ROOT'):
        val = os.environ.get(var)
        if val and Path(val).is_dir():
            return Path(val).resolve()
    raise SystemExit('ERROR: Android SDK not found. Set ANDROID_HOME or ANDROID_SDK_ROOT.')


def ensure_debug_keystore(jdk, ks, alias, password):
    if ks.is_file():
        return
    ks.parent.mkdir(parents=True, exist_ok=True)
    run([
        jdk / 'bin' / f'keytool{EXE}', '-genkeypair', '-v',
        '-keystore', ks, '-storepass', password, '-keypass', password,
        '-alias', alias, '-keyalg', 'RSA', '-keysize', '2048',
        '-validity', '10000', '-dname', 'CN=Rudra Radio, O=Rudra, C=IN',
    ])


def main():
    parser = argparse.ArgumentParser(description='Build standalone Rudra Radio & Hi-Fi APK.')
    parser.add_argument('--unsigned', action='store_true', help='Produce an unsigned aligned APK.')
    args = parser.parse_args()

    jdk = resolve_jdk()
    sdk = resolve_sdk()
    bt = sorted((sdk / 'build-tools').iterdir(), key=lambda p: p.name)[-1]
    android_jar = sdk / 'platforms' / 'android-34' / 'android.jar'
    if not android_jar.is_file():
        raise SystemExit(f'ERROR: Missing {android_jar}. Install Android SDK Platform 34.')

    work = ROOT / 'build' / 'apk'
    if work.exists():
        shutil.rmtree(work)
    work.mkdir(parents=True, exist_ok=True)
    out_dir = ROOT / 'output'
    out_dir.mkdir(parents=True, exist_ok=True)
    classes, gen = work / 'classes', work / 'gen'
    classes.mkdir(); gen.mkdir()

    aapt = bt / f'aapt2{EXE}'
    lambda_jar = bt / 'core-lambda-stubs.jar'
    d8_jar = bt / 'lib' / 'd8.jar'
    zipalign = bt / f'zipalign{EXE}'
    apksigner_jar = bt / 'lib' / 'apksigner.jar'
    java = jdk / 'bin' / f'java{EXE}'
    javac = jdk / 'bin' / f'javac{EXE}'

    # 1. Compile & link resources + assets
    run([aapt, 'compile', '--dir', ROOT / 'res', '-o', work / 'resources.zip'])
    run([
        aapt, 'link', '-o', work / 'base.apk', '-I', android_jar,
        '-R', work / 'resources.zip', '--auto-add-overlay',
        '--manifest', ROOT / 'AndroidManifest.xml',
        '--java', gen, '--min-sdk-version', '21', '--target-sdk-version', '34',
        '-A', ROOT / 'assets',
    ])

    # 2. Compile Java sources
    sources = sorted((ROOT / 'src').rglob('*.java')) + sorted(gen.rglob('*.java'))
    arg_file = work / 'javac.args'
    arg_file.write_text('\n'.join(f'"{s.as_posix()}"' for s in sources), encoding='utf-8')
    bootcp = f'{android_jar.as_posix()}{os.pathsep}{lambda_jar.as_posix()}'
    run([javac, '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-bootclasspath', bootcp, '-d', classes, f'@{arg_file}'])

    # 3. DEX with d8
    env = os.environ.copy()
    env['JAVA_HOME'] = str(jdk)
    env['PATH'] = str(jdk / 'bin') + os.pathsep + env.get('PATH', '')
    d8_args = work / 'd8.args'
    d8_lines = ['--release', '--min-api', '21', '--lib', str(android_jar), '--output', str(work)] + [
        str(c) for c in sorted(classes.rglob('*.class'))
    ]
    d8_args.write_text('\n'.join(d8_lines) + '\n', encoding='utf-8')
    run([java, '-cp', d8_jar, 'com.android.tools.r8.D8', f'@{d8_args}'], env=env)

    # 4. Pack normalized archive (ZIP_STORED for resources.arsc & media)
    stored = ('.mp4', '.m4a', '.jpg', '.jpeg', '.webp', '.png', '.ogg', '.mp3', '.webm')
    unsigned = work / 'unsigned.apk'
    with zipfile.ZipFile(work / 'base.apk') as incoming, zipfile.ZipFile(unsigned, 'w') as outgoing:
        for info in incoming.infolist():
            name = info.filename.replace('\\', '/')
            lower = name.lower()
            compress = zipfile.ZIP_STORED if (lower == 'resources.arsc' or lower.endswith(stored)) else zipfile.ZIP_DEFLATED
            entry_info = zipfile.ZipInfo(name)
            entry_info.compress_type = compress
            with incoming.open(info) as reader, outgoing.open(entry_info, 'w') as writer:
                shutil.copyfileobj(reader, writer, 1024 * 1024)
        outgoing.write(work / 'classes.dex', 'classes.dex', compress_type=zipfile.ZIP_DEFLATED)

    aligned = work / 'aligned.apk'
    run([zipalign, '-f', '-p', '4', unsigned, aligned])

    if args.unsigned:
        out_apk = out_dir / 'Rudra-Radio-1.0.0-unsigned.apk'
        shutil.copy2(aligned, out_apk)
        run([zipalign, '-c', '-p', '4', out_apk])
        print(f'BUILT_UNSIGNED_OK: {out_apk} ({out_apk.stat().st_size:,} bytes)')
        return

    ks_env = os.environ.get('KEYSTORE_PATH')
    alias = os.environ.get('KEYSTORE_ALIAS', 'rudra-radio')
    password = os.environ.get('KEYSTORE_PASS', 'android')
    if ks_env:
        ks = Path(ks_env).expanduser().resolve()
        if not ks.is_file():
            raise SystemExit(f'ERROR: KEYSTORE_PATH not found: {ks}')
    else:
        ks = ROOT / 'signing' / 'rudra-radio-debug.keystore'
        ensure_debug_keystore(jdk, ks, alias, password)

    out_apk = out_dir / 'Rudra-Radio-1.0.0-release.apk'
    env['RUDRA_KS_PASS'] = password
    run([
        java, '-jar', apksigner_jar, 'sign', '--ks', ks,
        '--ks-pass', 'env:RUDRA_KS_PASS', '--key-pass', 'env:RUDRA_KS_PASS',
        '--ks-key-alias', alias, '--out', out_apk, aligned,
    ], env=env)
    run([java, '-jar', apksigner_jar, 'verify', '--verbose', out_apk], env=env)
    run([zipalign, '-c', '-p', '4', out_apk])
    print(f'BUILT_OK: {out_apk} ({out_apk.stat().st_size:,} bytes)')


if __name__ == '__main__':
    main()
