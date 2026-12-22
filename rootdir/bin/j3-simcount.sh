#!/vendor/bin/sh
# Number of SIM slots, as reported by the modem: libsec-ril writes it to /efs/factory.prop
# (ro.multisim.simslotcount=1 or 2). Sets vendor.j3.simcount; leaves it unset when unknown.
[ -r /efs/factory.prop ] || exit 0
while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in
        ro.multisim.simslotcount=1*) setprop vendor.j3.simcount 1; exit 0 ;;
        ro.multisim.simslotcount=2*) setprop vendor.j3.simcount 2; exit 0 ;;
    esac
done < /efs/factory.prop
exit 0
