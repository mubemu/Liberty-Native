"""Build Liberty Native's public client. No owner runtime or game files are inputs."""
from pathlib import Path
import argparse, hashlib, os, shutil, subprocess, sys, tempfile, zipfile

ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'mobile'))
import kit
ANDROID=ROOT/'source/os/android'
APP=ANDROID/'app/src/main'
PACKAGE='com.mubemu.libertynative'
DRIVER='MubEmu-Turnip-360.zip'
DRIVER_SHA='7e9bc50b75dfe6f68b1cd6b9b8e5f93dc4e57a50668c06308fbfe4ef647abdb4'
PROXY={'libvulkan.so','libmain_hook.so','libhook_impl.so','libc11_threads_compat.so'}
ALLOWED=PROXY|{'libc++_shared.so'}
EXE='.exe' if os.name=='nt' else ''

def run(*args):
    subprocess.run([str(x) for x in args],check=True)

def require(ok, why):
    if not ok: raise ValueError(why)

def put(archive,name,content,codec=zipfile.ZIP_DEFLATED):
    info=zipfile.ZipInfo(name,(2027,1,2,0,0,0))
    info.external_attr=0o100644<<16
    archive.writestr(info,content,compress_type=codec,compresslevel=9 if codec else None)

def build_native(opts, tmp):
    ndk=opts.ndk.resolve()
    require('Pkg.Revision = 29.0.14206865' in (ndk/'source.properties').read_text(),'Use NDK r29')
    ninja=shutil.which('ninja')
    require(ninja,'Ninja missing from PATH')
    out=tmp/'cmake'
    run('cmake','-G','Ninja','-S',ANDROID/'native','-B',out,
        '-DCMAKE_MAKE_PROGRAM='+Path(ninja).as_posix(),
        '-DCMAKE_TOOLCHAIN_FILE='+(ndk/'build/cmake/android.toolchain.cmake').as_posix(),
        '-DANDROID_ABI=arm64-v8a','-DANDROID_PLATFORM=android-29','-DANDROID_STL=c++_shared',
        '-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON','-DCMAKE_BUILD_TYPE=Release')
    run('cmake','--build',out,'--target','vulkan','main_hook','hook_impl','c11_threads_compat','-j','4')
    run('cmake','--install',out,'--prefix',tmp/'install')
    host={'win32':'windows-x86_64','darwin':'darwin-x86_64','linux':'linux-x86_64'}[sys.platform]
    tc=ndk/'toolchains/llvm/prebuilt'/host
    libs=tmp/'install/lib/arm64-v8a'
    require({x.name for x in libs.glob('*.so')}==PROXY,'Unexpected native outputs')
    shutil.copyfile(tc/'sysroot/usr/lib/aarch64-linux-android/libc++_shared.so',libs/'libc++_shared.so')
    # Strip only staged libraries. The NDK's debug symbols are not used on device.
    for name in sorted(ALLOWED):
        run(tc/'bin'/('llvm-strip'+EXE),'--strip-unneeded',libs/name)
    for name in ALLOWED:
        data=(libs/name).read_bytes()
        require(data[:6]==b'\x7fELF\x02\x01' and data[18:20]==b'\xb7\x00','Expected ARM64 '+name)
        require(b'C:/Users/' not in data and b'C:\\Users\\' not in data,'Local build path in '+name)
    return libs

def build(opts,tmp):
    driver=opts.driver.read_bytes()
    require(hashlib.sha256(driver).hexdigest()==DRIVER_SHA,'Unexpected driver ZIP')
    sdk=opts.sdk.resolve()
    api=sdk/'platforms/android-35/android.jar'
    bt=sdk/'build-tools/36.0.0'
    aapt=bt/('aapt2'+EXE)
    align=bt/('zipalign'+EXE)
    sign=bt/'lib/apksigner.jar'
    d8=bt/'lib/d8.jar'
    for f in [api,aapt,align,sign,d8]:
        require(f.is_file(),'Missing '+str(f))
    xml=(APP/'AndroidManifest.xml').read_text(encoding='utf-8')
    xml=xml.replace('<manifest ','<manifest package="com.libertyrecomp" ',1)
    xml=xml.replace('com.libertyrecomp.thor.shortcut',PACKAGE+'.shortcut')
    manifest=tmp/'AndroidManifest.xml'
    manifest.write_text(xml,encoding='utf-8',newline='\n')
    for sub in ('gen','classes','dex'):
        (tmp/sub).mkdir()
    run(aapt,'compile','--dir',APP/'res','-o',tmp/'res.zip')
    run(aapt,'link','-I',api,'--manifest',manifest,'--rename-manifest-package',PACKAGE,
        '--java',tmp/'gen','--version-code','28','--version-name','1.1.1',
        '--min-sdk-version','29','--target-sdk-version','35','-o',tmp/'resources.apk',tmp/'res.zip')
    libs=build_native(opts,tmp)
    entries=kit.load(opts.mobile)
    (tmp/'gen/MobileProfile.java').write_text(kit.profile(entries,(libs/'libc++_shared.so').read_bytes()),encoding='utf-8',newline='\n')
    sources=[p for folder in (ROOT/'source/sdl-java',tmp/'gen',APP/'java') for p in sorted(folder.rglob('*.java'))]
    run('javac','-encoding','UTF-8','--release','17','-proc:none','-classpath',api,'-d',tmp/'classes',*sources)
    with zipfile.ZipFile(tmp/'client.jar','w') as z:
        for f in sorted((tmp/'classes').rglob('*.class')):
            put(z,f.relative_to(tmp/'classes').as_posix(),f.read_bytes())
    run('java','-cp',d8,'com.android.tools.r8.D8','--release','--lib',api,
        '--min-api','29','--output',tmp/'dex',tmp/'client.jar')
    with zipfile.ZipFile(tmp/'resources.apk') as resources,zipfile.ZipFile(tmp/'unsigned.apk','w') as out:
        for info in resources.infolist():
            put(out,info.filename,resources.read(info),info.compress_type)
        for path in sorted((tmp/'dex').glob('*.dex')):
            put(out,path.name,path.read_bytes())
        for name in ('default_args.txt','runtime.json'):
            put(out,'assets/'+name,(APP/'assets'/name).read_bytes().replace(b'\r\n',b'\n'))
        put(out,'assets/type/Barlow-SemiBold.ttf',(APP/'assets/type/Barlow-SemiBold.ttf').read_bytes())
        for path,data in sorted(entries.items()):
            # compiler.zip has stored entries and shares one outer dictionary.
            # BuildKit reads it as a stream via AssetManager.
            put(out,path,data)
        put(out,'assets/drivers/'+DRIVER,driver,zipfile.ZIP_STORED)
        for f in sorted((ROOT/'notices').iterdir()):
            if f.is_file() and f.suffix in ('','.md','.txt'):
                put(out,'assets/licenses/'+f.name,f.read_bytes().replace(b'\r\n',b'\n'))
        for name in sorted(ALLOWED):
            put(out,'lib/arm64-v8a/'+name,(libs/name).read_bytes())
    run(align,'-P','16','-f','4',tmp/'unsigned.apk',tmp/'aligned.apk')
    final=tmp/'aligned.apk'
    if opts.keystore:
        final=tmp/'signed.apk'
        run('java','-jar',sign,'sign','--ks',opts.keystore,'--ks-key-alias',opts.alias,
            '--ks-pass','env:LN_STORE_PASS','--key-pass','env:LN_KEY_PASS' if os.environ.get('LN_KEY_PASS') else 'env:LN_STORE_PASS',
            '--v4-signing-enabled','false','--out',final,tmp/'aligned.apk')
        run('java','-jar',sign,'verify','--verbose','--print-certs',final)
    run(align,'-c','-P','16','4',final)
    with zipfile.ZipFile(final) as z:
        files=set(z.namelist())
        require(len(files)==len(z.namelist()) and z.testzip() is None,'Damaged APK')
        require({p for p in files if p.startswith('lib/')}=={'lib/arm64-v8a/'+lib for lib in ALLOWED|kit.NATIVE},'Unexpected library')
        require({p for p in files if p.startswith('assets/') and not p.startswith('assets/licenses/')}==
                {'assets/default_args.txt','assets/runtime.json','assets/type/Barlow-SemiBold.ttf','assets/drivers/'+DRIVER}|{kit.DATA+x for x in kit.ASSETS},'Unexpected resources')
        require(not any(p.lower().endswith(('.dll','.xex','.xexp','.iso','.profraw','.jks','.p12','.bin','.apk')) for p in files),'Private input in client')
        require(z.read('assets/drivers/'+DRIVER)==driver,'Damaged driver')
        dex=z.read('classes.dex')
        for marker in (b'MobileBuilder;',b'GameBuild;',b'Select ISO',b'ReleaseMenu;',b'LocalRuntime;',b'RuntimeStore;',b'FrameOptions;',b'8.3 ms',b'Trail guard',b'DriverBridge;',b'ShaderProgress;',b'LinkedIso;',b'Use ISO in place',b'BuildCache;',b'--gpu_plugin=gta4-native'):
            require(marker in dex,'Missing client feature '+repr(marker))
        for marker in (b'aes_key.bin',b'libertylab',b'--ez play',b'exportLabProfile',b'LN_PRIVATE_PGO_ROOT',b'DebugLog;',b'performance_test'):
            require(marker not in dex,'Private or obsolete component present')
    opts.output.parent.mkdir(parents=True,exist_ok=True)
    with final.open('rb') as src,opts.output.open('xb') as dest:
        shutil.copyfileobj(src,dest)
    print(hashlib.sha256(opts.output.read_bytes()).hexdigest(),opts.output.name)

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--sdk',type=Path,default=os.environ.get('ANDROID_HOME'))
    p.add_argument('--ndk',type=Path,default=os.environ.get('ANDROID_NDK_ROOT'))
    p.add_argument('--driver',type=Path,required=True,help='Original MubEmu Turnip 360 ZIP')
    p.add_argument('--mobile',required=True,type=Path,help='Liberty 1.1.1 ARM64 compiler kit directory')
    p.add_argument('--keystore',type=Path)
    p.add_argument('--alias')
    p.add_argument('--output',type=Path,required=True)
    opts=p.parse_args()
    if not opts.sdk or not opts.ndk: p.error('Set ANDROID_HOME and ANDROID_NDK_ROOT')
    if opts.output.exists(): p.error('Use a fresh output path')
    if bool(opts.keystore)!=bool(opts.alias):p.error('Specify the signing key and alias together')
    if opts.keystore and not os.environ.get('LN_STORE_PASS'):p.error('Set the local signing environment')
    with tempfile.TemporaryDirectory(prefix="liberty-client-") as temp:
        build(opts,Path(temp))

if __name__=='__main__':
    main()
