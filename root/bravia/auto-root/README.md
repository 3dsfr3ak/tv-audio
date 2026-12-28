# Bravia Auto-Root App

`local.bravia.root` applies the page-cache patch to
`/system/lib/libdumpstateutil.so` via JNI (`jni/braviaroot.c`,
`jni/patch_data.h`) on `BOOT_COMPLETED`/`MY_PACKAGE_REPLACED`, pins the pages,
and starts `bugreportz` through a local ADB client
(`src/.../AdbTrigger.java`). The constructor stub installs the iptables
REDIRECT rules (319→1319, 320→1320) and writes `.brr`/`.brs` to
`/data/local/tmp`.

**Important:** `assets/adbkey` is a private ADB key. It is not in the
repository (see `.gitignore`). Before building, copy your own key authorized on
the TV to `assets/adbkey`. The built APK contains this key and must not be
published.

Build and install instructions are in `../README.md`.
