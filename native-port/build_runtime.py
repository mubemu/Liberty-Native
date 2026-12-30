"""Build the six local modules from an owner's prepared Liberty Android source tree."""
from pathlib import Path
import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parent
TOOLS = ('tools', 'android-ndk-r29', 'llvm-mingw-20251216-ucrt-x86_64')
MODULES = ('libSDL3.so', 'libliberty_install.so', 'libmain.so',
           'librexgpu-gta4-native.so', 'librexgpu-xenos.so', 'librexruntime.so')

def sha(path):
    if not path.is_file():
        return None
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()

def manifest(name):
    return json.loads((ROOT / (name + '.json')).read_bytes())

def checked(root, name):
    p = root / name
    if Path(name).drive or '..' in Path(name).parts or not p.resolve().is_relative_to(root):
        raise ValueError('Unexpected source path')
    return p

def copy(source, target):
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(source, target)

def check(root, records, key=None):
    for name, row in records.items():
        expected = row[key] if key else row
        if sha(checked(root, name)) != expected:
            raise ValueError(f'Unexpected file in {root.name}: {name}')

def stage(base, output):
    diff = manifest('source-lock')
    vendor = manifest('vendor-lock')
    inputs = manifest('inputs')
    if (output.exists() or output.is_relative_to(base) or output.is_relative_to(ROOT)
            or output.is_relative_to(ROOT.parent / 'source')):
        raise ValueError('Choose a new output directory outside the base and source trees')
    if not all((base / d).is_dir() for d in (*TOOLS, 'src', 'baked')):
        raise ValueError('Expected the original prepared Liberty Android 1.0.1 build tree')
    check(base, diff, 'before')
    check(base, inputs)
    check(ROOT, diff, 'after')
    check(ROOT, vendor)
    output.mkdir(parents=True)
    for name in TOOLS:
        src, dst = base / name, output / name
        # Junctions point to the existing toolchain. Never copy or clean their contents.
        subprocess.run(['powershell.exe','-NoProfile','-NonInteractive','-Command',
                        "$ErrorActionPreference='Stop'; New-Item -ItemType Junction -Path "
                        "$env:LN_LINK -Target $env:LN_TARGET | Out-Null"],
                       env={**os.environ,'LN_LINK':str(dst),'LN_TARGET':str(src)}, check=True)
        if not dst.samefile(src):
            raise RuntimeError('Tool link mismatch')
    for name in inputs:
        copy(base / name, output / name)
    code = subprocess.call(['robocopy.exe', str(base / 'src'), str(output / 'src'), '/E',
        '/XJ','/MT:8','/COPY:DAT','/R:1','/W:1','/NFL','/NDL','/NP','/XD','.git',
        '__pycache__','ghidra_projects','ghidra_11.2.1_PUBLIC',
        str(base / 'src/glue/rexglue-sdk-main/out/linux-arm64')])
    if code > 7:
        raise RuntimeError(f'Copy failed with code {code}')
    check(output, diff, 'before')
    for name, row in diff.items():
        if not name.startswith('src/'):
            raise ValueError(name)
        path = checked(output, name)
        if row['after'] is None:
            if not row['before'] or sha(path) != row['before']:
                raise ValueError(name)
            path.unlink()  # Only the fresh copy, never the original.
        else:
            copy(ROOT / name, path)
    for name in vendor:
        copy(ROOT / name, output / name)
    copy(ROOT / 'configure.py', output / 'configure.py')
    check(output, diff, 'after')
    check(output, vendor)
    check(output, inputs)

def build(output, jobs):
    env = os.environ.copy()
    env.pop('LN_PGO', None)
    env['SOURCE_DATE_EPOCH'] = '1798587579'
    env['PYTHONDONTWRITEBYTECODE'] = '1'
    env['PYTHONUTF8'] = '1'
    env['ANDROID_NDK'] = str(output / 'android-ndk-r29')
    env['LIBERTY_OVERRIDE_JOBS'] = str(min(jobs,4))
    env['PATH'] = os.pathsep.join(map(str, [output/'tools',output/'tools/cmake-3.31.6-windows-x86_64/bin',
        Path(sys.executable).parent,output/'llvm-mingw-20251216-ucrt-x86_64/bin',env['PATH']]))
    def run(*args):
        subprocess.run([str(x) for x in args], check=True, cwd=output, env=env)
    run(sys.executable, 'configure.py', 'build')
    run('ninja', '-C', 'build', '-j', jobs, 'rexgpu-gta4-native', 'rexgpu-xenos',
        'rexruntime', 'LibertyRecomp')
    check(output / 'build/frames', manifest('frames-outputs'))
    ndk = output / 'android-ndk-r29/toolchains/llvm/prebuilt/windows-x86_64/bin'
    stage_dir = output / 'stage'
    stage_dir.mkdir()
    for name in MODULES:
        src = output / ('build/glue/gta4-recomp' if name in ('libmain.so','libliberty_install.so')
                        else 'src/glue/rexglue-sdk-main/out/linux-arm64') / name
        target = stage_dir / name
        run(ndk / 'llvm-strip.exe', '--strip-unneeded', '-o', target, src)
        if target.read_bytes()[:6] != b'\x7fELF\x02\x01':
            raise ValueError('Unexpected output '+name)
        print(name, sha(target))
    print('Local modules ready in', stage_dir)

if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('base', type=Path, help='Prepared Windows ARM64 cross-build tree')
    parser.add_argument('output', type=Path, help='A new, short path for the local build')
    parser.add_argument('--jobs', type=int, default=6)
    args = parser.parse_args()
    if os.name != 'nt' or args.jobs < 1:
        parser.error('Requires Windows x64 and at least one build job')
    stage(args.base.resolve(), args.output.resolve())
    build(args.output.resolve(), args.jobs)
