"""Puts the test caller into a copy of popcan-app/device: hook.py <device copy> <smoke directory> <certificate in DER>."""
import pathlib
import shutil
import sys

device, smoke, certificate = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2]), pathlib.Path(sys.argv[3]).read_bytes().hex()

shutil.copy(smoke / "caller/SmokeProvider.java", device / "apps/device/src/app/popcan/device/")
manifest = device / "apps/device/AndroidManifest.xml"
text = manifest.read_text()
end = "    </application>"
if text.count(end) != 1:
    sys.exit("hook: the manifest of the system app has changed")
provider = '        <provider android:name=".SmokeProvider" android:authorities="app.popcan.device.smoke" android:exported="true" />\n'
manifest.write_text(text.replace(end, provider + end))

for name in ("stranger", "insider"):
    app = device / f"apps/{name}"
    shutil.copytree(smoke / "stranger", app)
    manifest = app / "AndroidManifest.xml"
    text = manifest.read_text().replace("@FAKE@", certificate)
    text = text.replace('package="app.popcan.stranger"', f'package="app.popcan.{name}"')
    manifest.write_text(text.replace('authorities="app.popcan.stranger"', f'authorities="app.popcan.{name}"'))

with (device / "Dockerfile").open("a") as dockerfile:
    dockerfile.write("""
FROM sdk AS strangers-build
COPY apps/build.sh /w/
COPY apps/stranger/ /w/stranger/
COPY apps/insider/ /w/insider/
RUN sh /w/build.sh /w/stranger stranger && sh /w/build.sh /w/insider insider

FROM scratch AS smoke
COPY --from=apps-build /out/device.apk /
COPY --from=strangers-build /out/ /
""")
