# D4 installed APK asset transport (preparation only)

AOSP Android 16 policy explicitly grants idmap read access to apk_data_file:
https://android.googlesource.com/platform/system/sepolicy/+/android16-release/private/idmap.te
This is a hypothesis for ordinary installed APK assets, not a verified runtime result. D1 denied shell_data_file/appdomain_tmpfs; D2 succeeded from framework-res.apk. Do not relabel files, change policy, modify framework files or install an RRO.

Test design: generate two original 96x96 PNGs; package as uncompressed assets in normal lab debug APK, install by PackageManager, open each via AssetManager.openFd, record natural APK label and extent, register/enabled/lookup/unregister each FRRO in sequence, verify restoration and stable PID/Enforcing. Scalar registration remains control. No app overlay or native hook. If custom assets register, this establishes transport only. Compare rendered cursor separately after D3. The final product would still need safe user-generated asset packaging/signing/update, latency, installation prompts/root ownership, cleanup and compatibility. A prepackaged PNG is not runtime dynamic generation.

Run after D3 review, on one API36 disposable emulator, with no other lab run. First python3 sandbox/pointer-lab/generate-d4-assets.py, then gradle :app:assembleDebug from sandbox/pointer-lab, verify both assets are ZIP_STORED, run emulator-frro-trial.sh with the existing emulator guard. Existing workflow branch filter excludes this branch intentionally; no CI automatically triggered. Source and scripts are prepared, not compiled or tested. If D3 fails, defer the runtime experiment pending a useful refresh strategy.


Execution amendment: owner explicitly requested launching D4 in parallel with D3. Dedicated branch workflow now generates assets and verifies ZIP_STORED before booting its own disposable API36 emulator. This tests transport independently of D3, not visible refresh or production readiness.
