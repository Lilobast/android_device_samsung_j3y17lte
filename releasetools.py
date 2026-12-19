# Install-time variant handling for the one Galaxy J3 2017 zip (SM-J330F/FN/G, single and dual SIM).
# The bootloader version (ro.boot.bootloader / ro.bootloader) names the model and the stock firmware.
# NFC is per model at runtime (init/init_j3y17lte.cpp sets the vendor SKU), not here.

BL = '(getprop("ro.boot.bootloader") + getprop("ro.bootloader"))'
# The bootloader version reads <model><region><S|U><bootloader revision><OS><year><month><build>,
# e.g. J330FNXXS4CUD5: S, revision 4, C = third OS of the phone (Android 9), U = 2021, D = April, 5.
# The revision only counts Samsung's anti-rollback bumps and differs per model (the J330G's last
# firmware is revision 3, J330GDXS3CUD1): it does not matter here. The OS letter does: this ROM's
# kernel, TEE trustlets and modem library come from the Android 9 stock firmware (C), so a phone
# still on Android 7 (A) or 8 (B) stock firmware is stopped before anything is written.
OLD_FIRMWARE = ['%s%d%s' % (t, r, o) for t in 'SU' for r in range(1, 10) for o in 'AB']


def FullOTA_Assertions(info):
  # Abort only on a known non-J330 bootloader; a recovery that doesn't expose it still installs.
  info.script.AppendExtra(
      'ifelse(%s == "", ui_print("Model not detected (no bootloader property), installing anyway"), '
      'ifelse(is_substring("J330FN", %s), ui_print("Detected: SM-J330FN"), '
      'ifelse(is_substring("J330F", %s), ui_print("Detected: SM-J330F"), '
      'ifelse(is_substring("J330G", %s), ui_print("Detected: SM-J330G"), '
      'abort("E3004: This package is for the Galaxy J3 2017 (SM-J330F/FN/G); bootloader: " + %s + ".")))));'
      % (BL, BL, BL, BL, BL))
  info.script.AppendExtra(
      'if %s then abort("E3004: Stock firmware too old (bootloader " + %s + "). '
      'Flash the latest Android 9 stock firmware for your model with Odin first, then TWRP and this zip.") endif;'
      % (' || '.join('is_substring("%s", %s)' % (m, BL) for m in OLD_FIRMWARE), BL))


def IncrementalOTA_Assertions(info):
  FullOTA_Assertions(info)

