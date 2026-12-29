# Manager screenshots

Run **Actions → Refresh manager screenshots → Run workflow** on the repository's
default branch. It fetches a published stable signed WHC from
`sysrv64/wearos-catalogue` and verifies its revision, signature, inventory and
object digests with the same public trust anchor as the manager. For a
reproducible capture, specify the catalogue release tag, the exact
`wearhyst-<revision>.whc` asset name and its SHA-256. If no verified public
catalogue is available, the run fails without changing the gallery.

The workflow captures actual manager Compose UI in an isolated API-36
Robolectric native-graphics test host, without connecting to a watch.
The catalogue, filters, face detail, palette editor and Economy setting
are five distinct real UI captures; they are not physical-device screenshots.
The signed catalogue is staged in the disposable build only. It is never
committed or distributed with the manager source.

A successful run uploads five lossless WebP images and provenance as an
Actions artifact. Only these five files under `docs/screenshots/` can be
updated by the separate default-branch publisher. Identical decoded pixels
keep the existing files unchanged. A protected branch may reject the bot
commit; the verified artifact remains available for review.

Local reproduction (JDK 21, SDK 37.0/37.2 and Build Tools 37.0.0):

```sh
python3 scripts/fetch-screenshot-catalogue.py /tmp/manager-catalogue.whc
SCREEN_DIR=/tmp/manager-captures WEARHYST_CATALOGUE_FILE=/tmp/manager-catalogue.whc \
  ./gradlew --no-daemon -I scripts/screenshot-tests.gradle :phone:testDebugUnitTest \
  --tests studio.sysrv.wearhyst.CatalogueOfflineUiTest \
  --tests studio.sysrv.wearhyst.PaletteEditorUiTest \
  --tests studio.sysrv.wearhyst.BuildModeUiTest
```

The workflow pins and checksum-verifies libwebp 1.6.0; run the
`scripts/screenshot-gallery.py render` command with that tool directory to
encode the actual test frames. No executable catalogue code is downloaded.
