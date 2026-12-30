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
           'BuildKit', 'MobileLink', 'MobileGenerator', 'MobileBuilder', 'TitleUpdate')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path, help='Official 1.1.0 APK')
    parser.add_argument('--update', type=Path, help='Optional local ZIP containing your supported Title Update 8')
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix='ln-check-') as workdir:
        work = Path(workdir)
        files = build_tools.reuse(args.apk, work / 'input')
        with zipfile.ZipFile(args.apk) as archive:
            cxx = archive.read(kit.BIN + 'libc++_shared.so')
            assert 'lib/arm64-v8a/libmain.so' not in archive.namelist()
            assert archive.testzip() is None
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
