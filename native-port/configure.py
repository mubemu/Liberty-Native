from pathlib import Path
import subprocess as sp,sys,os
w=Path.cwd()
src=w/'src'; ndk=w/'android-ndk-r29'; tools=w/'tools'
if 'Pkg.Revision = 29.0.14206865' not in (ndk/'source.properties').read_text():raise ValueError('NDK revision')
os.environ['ANDROID_NDK']=ndk.as_posix()
os.environ['PATH']=os.pathsep.join([str(tools),str(tools/'cmake-3.31.6-windows-x86_64/bin'),str(Path(sys.executable).parent),os.environ['PATH']])
out=Path(sys.argv[1]);out.mkdir()
opts=dict(CMAKE_TOOLCHAIN_FILE=src/'toolchains/android.cmake',ANDROID_NDK=ndk,ANDROID_ABI='arm64-v8a',ANDROID_PLATFORM='android-29',ANDROID_STL='c++_shared',ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES='ON',
 CMAKE_MAKE_PROGRAM=tools/'ninja.exe',CMAKE_BUILD_TYPE='RelWithDebInfo',CMAKE_EXPORT_COMPILE_COMMANDS='ON',CMAKE_C_FLAGS='-march=armv8-a -fno-emulated-tls',CMAKE_CXX_FLAGS='-march=armv8-a -fno-emulated-tls',CMAKE_SHARED_LINKER_FLAGS='-Wl,--no-undefined,-z,max-page-size=16384',LIBERTY_RECOMP_TARGET_PLATFORM='android',LIBERTY_RECOMP_ANDROID_RUNTIME_ASSETS='ON',REXGLUE_ENABLE_TRACY='OFF',FETCHCONTENT_FULLY_DISCONNECTED='ON',Python3_EXECUTABLE=Path(sys.executable),
 GTA4_NATIVE_SPIRV_VAL=ndk/'shader-tools/windows-x86_64/spirv-val.exe',GTA4_NATIVE_GLSLANG_VALIDATOR=src/'out/host-tools/glslang/bin/glslangValidator.exe',GTA4_NATIVE_DXC_LIBRARY_PATH=src/'out/host-tools/dxc/bin/x64')
if os.environ.get('LN_PGO'):
 opts['LIBERTY_ANDROID_PGO:STRING']=os.environ['LN_PGO']
args=['cmake','-S','src','-B',str(out),'-G','Ninja',*[f'-D{k}={v.as_posix() if isinstance(v,Path) else v}' for k,v in opts.items()]]
print(sp.list2cmdline(args),flush=True)
sys.exit(sp.call(args))
