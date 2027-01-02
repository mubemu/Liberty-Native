"""Create the game-independent ARM64 setup kit, or recover that exact kit from a release APK."""
import argparse
import hashlib
import os
from pathlib import Path, PurePosixPath
import shutil
import subprocess
import sys
import zipfile

import kit

ROOT = Path(__file__).resolve().parents[1]
PORT = ROOT / 'native-port'
SDK = Path('src/glue/rexglue-sdk-main')


def check(condition, why):
    if not condition:
        raise ValueError(why)


def entry(name):
    path = PurePosixPath(name)
    check(name and not path.is_absolute() and '..' not in path.parts
          and path.as_posix() == name and ':' not in name and '\\' not in name,
          'Invalid inventory entry')
    return Path(*path.parts)


def pins(file):
    result = {}
    for line in file.read_text(encoding='utf8').splitlines():
        digest, name = line.split('  ', 1)
        entry(name)
        check(name not in result and len(digest) == 64, 'Invalid SHA-256 inventory')
        result[name] = digest
    return result


def source(path, name, digest=None):
    root = path.resolve()
    file = root / entry(name)
    check(file.resolve() == file and file.is_file(), 'Missing source ' + name)
    if digest is not None:
        with file.open('rb') as handle:
            actual = hashlib.file_digest(handle, 'sha256').hexdigest()
        check(actual == digest, 'Unexpected dependency ' + name)
    return file


def copy(path, target):
    check(not target.exists(), 'Duplicate build input ' + target.name)
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(path, target)


def stage(deps, work):
    # Only approved input names enter the native build. No transferred binaries or game folder.
    for name, digest in pins(PORT / 'sources.sha256').items():
        copy(source(deps, name, digest), work / SDK / entry(name))
    for name in (PORT / 'overlay.txt').read_text(encoding='utf8').splitlines():
        check(name.startswith(('src/', 'vendor/frames/')), 'Unexpected overlay path')
        copy(source(PORT, name), work / entry(name))


def reuse(apk, out):
    # APK signature is independent of the verified tool inventory. This path never runs the APK.
    expected = pins(ROOT / 'mobile/inputs.sha256')
    allow = {kit.BIN + n for n in kit.NATIVE} | {kit.DATA + n for n in kit.ASSETS}
    check(expected.keys() == allow, 'Incomplete mobile kit inventory')
    with zipfile.ZipFile(apk) as archive:
        check(len(archive.namelist()) == len(set(archive.namelist())), 'Duplicate entries')
        for name in sorted(expected):
            info = archive.getinfo(name)
            check(0 < info.file_size <= 100 << 20, 'Unreasonable size for ' + name)
            data = archive.read(info)
            check(kit.sha(data) == expected[name], 'Wrong 1.1.1 kit file ' + name)
            output = out / entry(name)
            output.parent.mkdir(parents=True, exist_ok=True)
            with output.open('xb') as dest:
                dest.write(data)
    return kit.load(out)


def native(args, work):
    check(args.ndk and args.llvm and args.dxc, 'Specify --ndk, --llvm and --dxc for the source build')
    ndk = args.ndk.resolve()
    check('Pkg.Revision = 29.0.14206865' in (ndk / 'source.properties').read_text(), 'Use Android NDK r29')
    check(args.deps.is_dir(), 'Use the named source ZIP or supply --deps pointing at its dependency-source folder')
    ninja = shutil.which('ninja')
    check(ninja and shutil.which('cmake'), 'Place CMake and Ninja on PATH')
    args.llvm = args.llvm.resolve()
    check(args.llvm.is_file(), 'Supply the toolchain-v3 APK with --llvm')
    kit.pack.read_verified(args.llvm, kit.pack.APK_SHA)
    stage(args.deps, work)
    cmake = [
        'cmake', '-G', 'Ninja', '-S', work / 'src', '-B', work / 'b',
        '-DCMAKE_TOOLCHAIN_FILE=' + (ndk / 'build/cmake/android.toolchain.cmake').as_posix(),
        '-DCMAKE_MAKE_PROGRAM=' + Path(ninja).as_posix(),
        '-DPython3_EXECUTABLE=' + sys.executable, '-DPYTHON_EXECUTABLE=' + sys.executable,
        '-DANDROID_ABI=arm64-v8a', '-DANDROID_PLATFORM=android-29', '-DANDROID_STL=c++_shared',
        '-DCMAKE_CXX_FLAGS=-march=armv8-a -fno-emulated-tls',
        '-DCMAKE_C_FLAGS=-march=armv8-a -fno-emulated-tls',
        '-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON', '-DREXGLUE_REGISTER_PACKAGE=OFF',
        '-DCMAKE_BUILD_TYPE=Release', '-DCMAKE_EXPORT_COMPILE_COMMANDS=ON',
        '-DFETCHCONTENT_FULLY_DISCONNECTED=ON', '-DCMAKE_NINJA_FORCE_RESPONSE_FILE=ON',
    ]
    subprocess.run(cmake, check=True)
    subprocess.run([ninja, '-C', work / 'b', '-j', str(args.jobs), 'ln_translate',
                    'liberty_install', 'ln_bridge', 'rexgpu-gta4-native'], check=True)
    os.environ.pop('LIBERTY_LLVM_APK', None)
    return kit.make(work, ndk, args.llvm, work / 'input', args.dxc.resolve())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--work', type=Path, required=True, help='Fresh, short workspace outside this checkout')
    parser.add_argument('--from-apk', type=Path, help='Read only the checked 1.1.1 kit from a local APK')
    parser.add_argument('--deps', type=Path, default=ROOT / 'dependency-source')
    parser.add_argument('--llvm', type=Path, help='Local recomp-toolchain-v3.apk')
    parser.add_argument('--dxc', type=Path, help='Android ARM64 libdxcompiler.so built with mobile/build_dxc.py')
    parser.add_argument('--ndk', type=Path, default=os.environ.get('ANDROID_NDK_ROOT'))
    parser.add_argument('--jobs', type=int, default=4)
    args = parser.parse_args()
    work = args.work.resolve()
    check(not work.is_relative_to(ROOT) and not work.exists(), 'Choose a new workspace outside this checkout')
    check(1 <= args.jobs <= 128, 'Invalid --jobs')
    work.mkdir(parents=True)
    files = reuse(args.from_apk, work / 'input') if args.from_apk else native(args, work)
    inventory = ''.join(kit.sha(files[n]) + '  ' + n + '\n' for n in sorted(files))
    (work / 'inputs.sha256').write_text(inventory, encoding='utf8', newline='\n')
    print('Kit:', work / 'input')
    print('All release hashes match.' if inventory == (ROOT / 'mobile/inputs.sha256').read_text(encoding='utf8')
          else 'Built locally. See inputs.sha256 for this build.')


if __name__ == '__main__':
    main()
