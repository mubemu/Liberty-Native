"""Make the personal, offline runtime ZIP consumed by Liberty Native on Android."""
from pathlib import Path
import argparse
import hashlib
import json
import os
import struct
import tempfile
import zipfile

RELEASE = Path(__file__).resolve().parents[1]
PINS = RELEASE / 'source/os/android/app/src/main/assets/runtime.json'
MODULES = ('libSDL3.so', 'libliberty_install.so', 'libmain.so',
           'librexgpu-gta4-native.so', 'librexgpu-xenos.so', 'librexruntime.so')
LIMIT = 96 * 1024 * 1024

def sha(blob):
    return hashlib.sha256(blob).hexdigest()

def module(path):
    """Canonicalize the linker's non-load-bearing build identifier in a RAM copy.

    The complete normalized file is pinned by the app. Build directories affect the
    unstripped ELF's GNU note, even when the final instructions and data match.
    """
    if not path.is_file() or path.is_symlink() or not 64 <= path.stat().st_size <= LIMIT:
        raise ValueError('Expected a stripped ARM64 library: ' + path.name)
    data = bytearray(path.read_bytes())
    if data[:6] != b'\x7fELF\x02\x01' or struct.unpack_from('<HH',data,16) != (3,183):
        raise ValueError('Expected ELF64 AArch64 shared library: ' + path.name)
    offset, = struct.unpack_from('<Q',data,40)
    size,count,index = struct.unpack_from('<HHH',data,58)
    if size != 64 or not 0 < index < count < 4096 or offset + size*count > len(data):
        raise ValueError('Invalid ELF sections')
    def section(i):
        name,kind,flags,addr,pos,length = struct.unpack_from('<IIQQQQ',data,offset+i*size)
        if kind != 8 and pos+length > len(data):
            raise ValueError('Invalid ELF section extent')
        return name,kind,pos,length
    _,kind,start,length = section(index)
    if kind != 3:
        raise ValueError('Invalid ELF string table')
    names = data[start:start+length]
    notes = []
    for n in range(count):
        name,kind,pos,length = section(n)
        if kind == 7 and names[name:name+19] == b'.note.gnu.build-id\0':
            notes.append((pos,length))
    if len(notes)!=1 or notes[0][1]!=36:
        raise ValueError('Expected a single NDK GNU build ID')
    pos = notes[0][0]
    if data[pos:pos+16] != struct.pack('<III4s',4,20,3,b'GNU\0'):
        raise ValueError('Invalid NDK build ID')
    data[pos+16:pos+36] = bytes(20)
    data[pos+16:pos+36] = hashlib.sha256(data).digest()[:20]
    return data

def module_pins(stage):
    return {name:sha(module(stage/name)) for name in MODULES}

def resources(folder):
    folder = folder.resolve(strict=True)
    if not folder.is_dir():
        raise ValueError('Expected the prepared support directory')
    for file in sorted(folder.rglob('*'), key=lambda p:p.relative_to(folder).as_posix()):
        if file.is_symlink() or file.is_junction() or not file.resolve().is_relative_to(folder):
            raise ValueError('Links are not allowed in support files')
        if file.is_dir():
            continue
        if not file.is_file() or file.stat().st_size > 2*1024*1024:
            raise ValueError('Unexpected support file')
        name = file.relative_to(folder).as_posix()
        if '\\' in name or not name.isascii() or len(name)>144:
            raise ValueError('Invalid support path')
        yield name, file.read_bytes()

def pack(stage, folder, out, pins):
    if out.exists() or out.is_relative_to(folder) or out.is_relative_to(stage):
        raise ValueError('Choose an unused ZIP output outside the input folders')
    if out.is_relative_to(RELEASE):
        raise ValueError('Personal files must be kept outside this source tree')
    out.parent.mkdir(exist_ok=True,parents=True)
    with tempfile.TemporaryDirectory(dir=out.parent) as tmp:
        local = Path(tmp) / 'local.zip'
        with zipfile.ZipFile(local, 'x', compression=zipfile.ZIP_STORED) as archive:
            actual = {}
            for name in MODULES:
                data = module(stage / name)
                actual[name] = sha(data)
                archive.writestr('native/' + name, data)
                del data
            if actual not in pins['modules']:
                raise ValueError('Modules differ from 1.0.0. Check the build inputs and toolchain.')
            count = total = 0
            tree = hashlib.sha256()
            for name, data in resources(folder):
                count += 1
                total += len(data)
                if count > pins['count'] or total > pins['bytes']:
                    raise ValueError('Unexpected support files')
                tree.update(('assets/Resources/'+name+' '+sha(data)+'\n').encode('ascii'))
                archive.writestr('Resources/'+name, data)
            if (count,total,tree.hexdigest()) != (pins['count'],pins['bytes'],pins['tree']):
                raise ValueError('Expected the complete, unmodified local setup resources')
        with zipfile.ZipFile(local) as check:
            if len(check.namelist())!=len(MODULES)+count or check.testzip() is not None:
                raise ValueError('Incomplete runtime ZIP')
        os.link(local,out)  # Exclusive publish on the same local NTFS volume.
    print('Personal runtime created. Transfer only to your own device, then choose Files > Import runtime.')
    print('Do not share this archive or add it to a repository.')

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--stage',required=True,type=Path,help='Local native build stage')
    p.add_argument('--resources',required=True,type=Path,help='Your own matching prepared Resources directory')
    p.add_argument('--out',required=True,type=Path,help='New file on local storage outside the project')
    args = p.parse_args()
    pack(args.stage.resolve(),args.resources.resolve(),args.out.resolve(),json.loads(PINS.read_bytes()))

if __name__ == '__main__':
    main()
