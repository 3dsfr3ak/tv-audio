#!/usr/bin/env bash
# Restores the page-cache patch of /system/lib/libdumpstateutil.so on the Sony
# BRAVIA ATV3 without rebooting: .init_array entry back to 0x26c5 and the
# original 372 bytes at file offset 0x5b64. Stops the pinpage helper.
set -u

A=(adb)
if [ -n "${TV:-}" ]; then A+=(-s "$TV"); fi
D=/data/local/tmp

# original 372 bytes of libdumpstateutil.so @0x5b64 (Sony BRAVIA ATV3 Android 9)
ORIG_CAVE_372="020120e2000000ea021121e28020b0e18130b0110300321142ccf01143ccf0113c00000a222ca0e1233c72e0032082c0011020c0000021c0011020c0003063b2190053e31eff2f81020110e3020580e3ff04c0e300006012020111e3021581e3ff14c1e300106112030032e12300000a012042e2510390e0203063e21113a0e1023100e20100005a001071e20000e0e2020550e30b00003a010450e30400003aa000b0e16110a0e1012082e2fe0052e32d00002a020151e3820ba0e00100c003030080e11eff2fe18110b0e10000a0e0020510e3012042e2f5ffff1a10cf6fe108c04ce20c2052e0100ca0e1820b80a0002062b2030080a1300283b11eff2fe1000032e3021521e2020520020120820201304312d5ffffea8130a0e142ccf0e143ccf0111300000a030032e10200000a000032e30100a0011eff2fe1010030e10000a0131eff2f11ff0412e30200001a8000b0e1020180231eff2fe1022492e2020580321eff2f31023100e27f0483e3020580e3"

"${A[@]}" shell "$D/pcwrite_r28 /system/lib/libdumpstateutil.so 7cf8 c5260000 >/dev/null 2>&1; $D/pcwrite_r28 /system/lib/libdumpstateutil.so 5b64 $ORIG_CAVE_372 >/dev/null 2>&1; echo pages-restored"
"${A[@]}" shell 'for p in $(ps -A -o PID,NAME | awk "\$2==\"pinpage\"{print \$1}"); do kill $p 2>/dev/null; done' >/dev/null 2>&1

echo "reverted (libdumpstateutil page cache restored, pinpage stopped); a reboot also clears everything"
