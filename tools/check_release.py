"""Exercise the production Java policy, storage and validation code on JDK 17."""
import argparse
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'mobile'))
import kit
import build_tools

JAVA = ROOT / 'source/os/android/app/src/main/java/com/libertyrecomp'
CLASSES = ('NativeFrameCap', 'FrameOptions', 'GraphicsLaunchPolicy', 'BuildReceipt', 'AtomicRecord',
           'BuildKit', 'BuildCache', 'IsoRecord', 'DriverElf', 'DriverFingerprint', 'VerifiedTurnipZ', 'MobileLink', 'MobileGenerator', 'MobileBuilder', 'TitleUpdate')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path, help='Official 1.1.1 APK')
    parser.add_argument('--update', type=Path, help='Optional local ZIP containing your supported Title Update 8')
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix='ln-check-') as workdir:
        work = Path(workdir)
        files = build_tools.reuse(args.apk, work / 'input')
        with zipfile.ZipFile(args.apk) as archive:
            cxx = archive.read(kit.BIN + 'libc++_shared.so')
            names = archive.namelist()
            if len(names) != len(set(names)) or archive.testzip() is not None:
                raise ValueError('Damaged APK')
            if any(name.lower().endswith(('.dll','.xex','.xexp','.iso','.p12','.jks','.profraw','.profdata','.spvbin'))
                   for name in names) or any(kit.BIN + n in names for n in ('libmain.so','librexgpu-xenos.so')):
                raise ValueError('Private input or obsolete backend in public package')
            if not archive.read('assets/licenses/Liberty-Native-NOTICE.txt').startswith(b'Liberty Native 1.1.1 '):
                raise ValueError('Release notice does not match this version')
            renderer = files[kit.BIN + 'librexgpu-gta4-native.so']
            if b'liberty_shader_progress_v1' not in renderer or b'libdxcompiler.so' not in renderer:
                raise ValueError('Missing on-device shader support')
        # A shader compiler change leaves the linked module valid. A change to
        # host objects must invalidate it. All files remain individually pinned.
        def recipe(entries):
            return next(row for row in kit.profile(entries, cxx).splitlines() if ' RECIPE=' in row)
        for key in (kit.BIN + 'librexgpu-gta4-native.so', kit.BIN + 'libdxcompiler.so', kit.BIN + 'libliberty_install.so', kit.DATA + 'link.zip'):
            changed = dict(files)
            changed[key] = b'changed'
            if (recipe(files) == recipe(changed)) != key.endswith('.so'):
                raise ValueError('Incorrect rebuild policy for ' + key)
        profile = work / 'MobileProfile.java'
        profile.write_text(kit.profile(files, cxx), encoding='utf8')
        subprocess.run(['javac', '--release', '17', '-encoding', 'UTF-8', '-d', work,
                        profile, ROOT / 'verification/HostChecks.java',
                        *(JAVA / (name + '.java') for name in CLASSES)], check=True)
        command = ['java', '-cp', work, 'com.libertyrecomp.HostChecks', work]
        if args.update:
            command.append(args.update.resolve())
        subprocess.run(command, check=True)


if __name__ == '__main__':
    main()
