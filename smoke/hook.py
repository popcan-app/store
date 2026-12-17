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

shutil.copy(smoke / "privapp-permissions-smoke.xml", device)
dockerfile = device / "Dockerfile"
text = dockerfile.read_text()
last = "\nFROM scratch\nCOPY --from=prune /rootfs/ /\n"
if text.count(last) != 1:
    sys.exit("hook: the last stage of the image has changed")
dockerfile.write_text(text.replace(last, last.replace("scratch", "scratch AS phone")) + """
FROM sdk AS strangers-build
COPY apps/build.sh /w/
COPY apps/stranger/ /w/stranger/
COPY apps/insider/ /w/insider/
RUN sh /w/build.sh /w/stranger stranger && sh /w/build.sh /w/insider insider
COPY --from=phone /system/product/etc/build.prop /out/
RUN printf '\\nro.control_privapp_permissions=log\\n' >> /out/build.prop

FROM phone
COPY --from=strangers-build --chown=0:0 --chmod=u=rwX,go=rX /out/stranger.apk /system/app/Stranger/Stranger.apk
COPY --from=strangers-build --chown=0:0 --chmod=u=rwX,go=rX /out/insider.apk /system/priv-app/Insider/Insider.apk
COPY --from=strangers-build --chown=0:0 --chmod=600 /out/build.prop /system/product/etc/build.prop
COPY --chown=0:0 --chmod=644 privapp-permissions-smoke.xml /system/etc/permissions/
""")
