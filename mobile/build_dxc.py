"""Build the Android DXC shared library from the pinned upstream source checkout.
Uses the Windows host only for table generation. No LLVM/DXC binaries are downloaded.
"""
import argparse
import os
from pathlib import Path
import subprocess
import sys
import zipfile

HERE = Path(__file__).resolve().parent
PINS = {
    '.': 'b106a961d09221b3c5bdb37be45b679257da08b8',
    'external/SPIRV-Headers': 'aa6cef192b8e693916eb713e7a9ccadf06062ceb',
    'external/SPIRV-Tools': 'a62abcb402009b9ca5975e6167c09f237f630e0e',
    'external/DirectX-Headers': '980971e835876dc0cde415e8f9bc646e64667bf7',
}


def run(*args, **kwargs):
    subprocess.run([str(x) for x in args], check=True, **kwargs)


def sources(repo, root):
    dest = root / 'dxc'
    for index, (subdir, rev) in enumerate(PINS.items()):
        local = repo / subdir
        if subprocess.check_output(['git', '-C', local, 'rev-parse', 'HEAD']).decode().strip() != rev:
            raise ValueError('Wrong DXC revision or missing submodule: ' + subdir)
        # Read the pinned commit, independent of checkout EOL conversion and untracked files.
        archive = root / ('component-%d.zip' % index)
        run('git', '-C', local, 'archive', '--format=zip', '-0', '-o', archive, rev)
        with zipfile.ZipFile(archive) as z:
            z.extractall(dest / subdir)
        archive.unlink()
    run('git', 'apply', '--whitespace=nowarn', HERE / 'dxc-android.patch', cwd=dest)
    return dest


def build(opts):
    root, repo, ndk, mg = (x.resolve() for x in (opts.work, opts.source, opts.ndk, opts.mingw))
    if root.exists() or root.is_relative_to(repo) or not 1 <= opts.jobs <= 128:
        raise ValueError('Choose a fresh, short workspace and a valid job count')
    if 'Pkg.Revision = 29.0.14206865' not in (ndk / 'source.properties').read_text():
        raise ValueError('Use NDK r29')
    root.mkdir(parents=True)
    src = sources(repo, root)
    host, arm = root / 'host', root / 'arm'
    params = ['cmake', '-G', 'Ninja', '-S', src, '-C', src / 'cmake/caches/PredefinedParams.cmake',
              '-DCMAKE_BUILD_TYPE=Release', '-DLLVM_INCLUDE_TESTS=OFF', '-DHLSL_INCLUDE_TESTS=OFF',
              '-DSPIRV_BUILD_TESTS=OFF', '-DHLSL_BUILD_DXILCONV=OFF', '-DLLVM_APPEND_VC_REV=OFF',
              '-DHLSL_SUPPORT_QUERY_GIT_COMMIT_INFO=OFF', '-DHLSL_EMBED_VERSION=ON',
              '-DHLSL_ENABLE_FIXED_VER=ON', '-DLLVM_ENABLE_ZLIB=OFF', '-DCMAKE_NINJA_FORCE_RESPONSE_FILE=ON',
              '-DPython3_EXECUTABLE=' + Path(sys.executable).as_posix()]
    compat = ('-Wno-invalid-specialization -Wno-deprecated-declarations -Wno-deprecated-builtins '
              '-Wno-nontrivial-memcall -Wno-c++11-narrowing')
    env = dict(os.environ)
    env['PATH'] = str(mg) + os.pathsep + env['PATH']
    run(*params, '-B', host, '-DCMAKE_C_COMPILER=' + (mg / 'clang.exe').as_posix(),
        '-DCMAKE_CXX_COMPILER=' + (mg / 'clang++.exe').as_posix(),
        '-DCMAKE_RC_COMPILER=' + (mg / 'windres.exe').as_posix(),
        '-DENABLE_SPIRV_CODEGEN=OFF', '-DCMAKE_CXX_FLAGS=' + compat,
        '-DCMAKE_CXX_FLAGS_RELEASE=-O1 -DNDEBUG', '-DCMAKE_C_FLAGS_RELEASE=-O1 -DNDEBUG', env=env)
    run('ninja', '-C', host, '-j', opts.jobs, 'llvm-tblgen', 'clang-tblgen', env=env)
    # CrossCompile.cmake probes a second native build when this directory is
    # absent. We already pass both Windows table generators by absolute path.
    (arm / 'NATIVE').mkdir(parents=True)
    run(*params, '-B', arm, '-DCMAKE_TOOLCHAIN_FILE=' + (ndk / 'build/cmake/android.toolchain.cmake').as_posix(),
        '-DANDROID_ABI=arm64-v8a', '-DANDROID_PLATFORM=android-29', '-DANDROID_STL=c++_shared',
        '-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON', '-DCMAKE_CXX_FLAGS=-fno-emulated-tls -Wno-error ' + compat,
        '-DCMAKE_C_FLAGS=-fno-emulated-tls -Wno-error', '-DCMAKE_CXX_FLAGS_RELEASE=-O2 -DNDEBUG',
        '-DCMAKE_C_FLAGS_RELEASE=-O2 -DNDEBUG', '-DLLVM_USE_HOST_TOOLS=OFF',
        '-DLLVM_TABLEGEN=' + (host / 'bin/llvm-tblgen.exe').as_posix(),
        '-DCLANG_TABLEGEN=' + (host / 'bin/clang-tblgen.exe').as_posix(),
        '-DLLVM_HOST_TRIPLE=aarch64-linux-android', '-DLLVM_INFERRED_HOST_TRIPLE=aarch64-linux-android',
        '-DLLVM_ENABLE_WERROR=OFF', '-DSPIRV_WERROR=OFF', '-DENABLE_SPIRV_CODEGEN=ON')
    # LLVM-MinGW supplies the C++ runtime for the host table generators.
    env['PATH'] = os.environ['PATH'] + os.pathsep + str(mg)
    run('ninja', '-C', arm, '-j', opts.jobs, 'dxcompiler', env=env)
    print('Pass --dxc', arm / 'lib/libdxcompiler.so', 'to mobile/build_tools.py')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source', type=Path, required=True, help='DXC v1.8.2505.1 with all submodules')
    parser.add_argument('--work', type=Path, required=True)
    parser.add_argument('--ndk', type=Path, default=os.environ.get('ANDROID_NDK_ROOT'), required='ANDROID_NDK_ROOT' not in os.environ)
    parser.add_argument('--mingw', type=Path, required=True, help='LLVM-MinGW bin directory')
    parser.add_argument('--jobs', type=int, default=6)
    build(parser.parse_args())
