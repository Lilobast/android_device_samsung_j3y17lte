# Install-time variant handling for the one Galaxy J3 2017 zip (SM-J330F/FN/G, single and dual SIM).
# The bootloader version (ro.boot.bootloader / ro.bootloader, e.g. J330FNXXS4CUD5) names the model.

BL = '(getprop("ro.boot.bootloader") + getprop("ro.bootloader"))'
SYSTEM = '/dev/block/platform/13540000.dwmmc0/by-name/SYSTEM'
NFC_FILES = [
    'android.hardware.nfc.xml',
    'android.hardware.nfc.hce.xml',
    'android.hardware.nfc.hcef.xml',
    'com.android.nfc_extras.xml',
]


def FullOTA_Assertions(info):
  # Abort only on a known non-J330 bootloader; a recovery that doesn't expose it still installs.
  info.script.AppendExtra(
      'ifelse(%s == "", ui_print("Model not detected (no bootloader property), installing anyway"), '
      'ifelse(is_substring("J330FN", %s), ui_print("Detected: SM-J330FN"), '
      'ifelse(is_substring("J330F", %s), ui_print("Detected: SM-J330F"), '
      'ifelse(is_substring("J330G", %s), ui_print("Detected: SM-J330G"), '
      'abort("E3004: This package is for the Galaxy J3 2017 (SM-J330F/FN/G); bootloader: " + %s + ".")))));'
      % (BL, BL, BL, BL, BL))


def FullOTA_InstallEnd(info):
  # Only the J330FN has an NFC chip (the N): on the J330F and J330G drop the NFC feature files so apps
  # and Settings don't offer it.
  perms = '/tmp/j3sys/system/vendor/etc/permissions/'
  info.script.AppendExtra(
      'if is_substring("J330G", %s) || (is_substring("J330F", %s) && !is_substring("J330FN", %s)) then\n'
      '  ui_print("No NFC on this model, removing the NFC features");\n'
      '  mount("ext4", "EMMC", "%s", "/tmp/j3sys", "");\n'
      '  delete(%s);\n'
      '  unmount("/tmp/j3sys");\n'
      'endif;'
      % (BL, BL, BL, SYSTEM, ', '.join('"%s%s"' % (perms, f) for f in NFC_FILES)))


def IncrementalOTA_Assertions(info):
  FullOTA_Assertions(info)


def IncrementalOTA_InstallEnd(info):
  FullOTA_InstallEnd(info)
