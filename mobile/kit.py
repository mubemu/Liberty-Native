"""Build a fixed, disc-independent compiler kit for Liberty Native Android."""
from pathlib import Path
import hashlib, io, os, json, shutil, subprocess, sys, zipfile
from toolchain import pack

ROOT=Path(__file__).resolve().parent
BIN='lib/arm64-v8a/'
DATA='assets/ondevice/'
NATIVE={'libln_translate.so','librexruntime.so','librexgpu-gta4-native.so','libSDL3.so','libliberty_install.so','libllvm.so','libdxcompiler.so'}
BRIDGE={'exports.map','host.o','libspdlog.a','libfmt.a','libxxhash.a'}
GENERATOR={'gta4_manifest.toml','gta4_config.toml','ln_hooks.h','changes.txt','gta4_mouse_aim_policy.h'}
ASSETS={'compiler.zip','compiler.json','generator.zip','link.zip','NOTICE.txt'}
sha=pack.sha
check=pack.check

def load(folder):
    result={}
    for key in [*(BIN+n for n in sorted(NATIVE)),*(DATA+n for n in sorted(ASSETS))]:
        f=folder/key
        check(f.is_file() and not f.is_symlink() and f.resolve().is_relative_to(folder.resolve()),'Missing '+key)
        result[key]=f.read_bytes()
    check(sha(result[BIN+'libllvm.so'])==pack.LLVM_SHA,'Unexpected LLVM executable')
    config=json.loads(result[DATA+'compiler.json'])
    check(config['api']==29 and tuple(config['cflags'])==pack.FLAGS and
          config['zip_sha256']==sha(result[DATA+'compiler.zip']),'Unexpected compiler kit')
    for name in NATIVE:
        raw=result[BIN+name]
        check(raw[:6]==b'\x7fELF\x02\x01' and raw[18:20]==b'\xb7\x00','Not arm64: '+name)
        check(b'c:/users/' not in raw.lower() and b'c:\\users\\' not in raw.lower(),'Local path in '+name)
    for name,inventory in [('generator',GENERATOR),('link',BRIDGE)]:
        with zipfile.ZipFile(io.BytesIO(result[DATA+name+'.zip'])) as z:
            check(sorted(z.namelist())==sorted(inventory) and z.testzip() is None,'Bad '+name+' kit')
            if name=='generator':
                for x in inventory:check(z.read(x)==(ROOT/'hooks'/x).read_bytes(),'Stale '+x)
    return result

def make(stage,ndk,llvm,out,dxc):
    """stage is the CMake workspace produced by build_tools.py."""
    ndk=ndk.resolve()
    src=stage/'src/glue/rexglue-sdk-main'
    pack.SDK=src
    pack.LLVM_APK=llvm.resolve()
    assets=pack.build(ndk)
    libs=src/'out/linux-arm64'
    build=stage/'b'
    tc=next(p for p in (ndk/'toolchains/llvm/prebuilt').iterdir() if (p/pack.CRT).is_dir())
    tool=lambda name:tc/'bin'/(name+('.exe' if os.name=='nt' else ''))
    obj=[Path(x).resolve() for x in (build/'bridge-objects.txt').read_text().splitlines()]
    check(len(obj)==len(set(obj))==52 and all(p.is_relative_to((build/'bridge/CMakeFiles/ln_bridge.dir').resolve())
          and p.is_file() and p.suffix=='.o' and 'generated' not in p.parts for p in obj),'Unexpected bridge object list')
    private=stage/'link'
    private.mkdir(exist_ok=True)
    def run(*args):subprocess.run([str(x) for x in args],check=True)
    run(tool('ld.lld'),'-r','-o',private/'host.o',*obj)
    run(tool('llvm-strip'),'--strip-debug',private/'host.o')
    for name in ['libfmt.a','libspdlog.a','libxxhash.a']:
        run(tool('llvm-strip'),'--strip-debug','-o',private/name,libs/name)
    (private/'exports.map').write_bytes(b'{ global: SDL_main; local: *; };\n')
    for f in [libs/'libSDL3.so',libs/'librexruntime.so',libs/'librexgpu-gta4-native.so',build/'libln_translate.so',build/'bridge/libliberty_install.so']:
        run(tool('llvm-strip'),'--strip-unneeded','-o',private/f.name,f)
        assets[BIN+f.name]=(private/f.name).read_bytes()
    # DXC is loaded only for the player's first occurrence of a shader.
    check(dxc.is_file(), 'Build the Android shader compiler first.')
    run(tool('llvm-strip'),'--strip-unneeded','-o',private/'libdxcompiler.so',dxc)
    assets[BIN+'libdxcompiler.so']=(private/'libdxcompiler.so').read_bytes()
    assets[DATA+'link.zip']=pack.archive({x:(private/x).read_bytes() for x in BRIDGE})
    assets[DATA+'generator.zip']=pack.archive({x:(ROOT/'hooks'/x).read_bytes() for x in GENERATOR})
    for name,data in assets.items():
        path=out/name
        path.parent.mkdir(exist_ok=True,parents=True)
        path.write_bytes(data)
    return load(out)

def profile(entries,cxx):
    pins={Path(k).name:sha(d) for k,d in entries.items() if k.endswith(('.so','.zip'))}
    pins['libc++_shared.so']=sha(cxx)
    # The file installer and shader compiler never enter the linked game module.
    # Verify all libraries, while allowing renderer or installer updates to reuse the CPU build.
    linked={k:v for k,v in pins.items() if k not in ('librexgpu-gta4-native.so','libdxcompiler.so','libliberty_install.so')}
    details={'compiler':pack.FLAGS,'pch':pack.PCH_FLAGS,'files':linked,'abi':'ln-v1.1.1-arm64'}
    code=ROOT.parent/'source/os/android/app/src/main/java/com/libertyrecomp'
    details['logic']={n:sha((code/(n+'.java')).read_bytes().replace(b'\r\n',b'\n'))
                      for n in ['MobileBuilder','MobileGenerator','MobileLink','BuildKit','BuildReceipt','BuildCache']}
    recipe=sha(json.dumps(details,sort_keys=True,separators=(',',':')).encode())
    rows=['package com.libertyrecomp;','final class MobileProfile {',
          '    static final String RECIPE="'+recipe+'";']
    for name,values in [('FLAGS',pack.FLAGS),('PCH_FLAGS',pack.PCH_FLAGS),
                        ('FILES',sorted(pins)),('HASHES',[pins[x] for x in sorted(pins)])]:
        rows.append('    static final String[] '+name+'={'+','.join(json.dumps(x) for x in values)+'};')
    return '\n'.join(rows+['}'])+'\n'
