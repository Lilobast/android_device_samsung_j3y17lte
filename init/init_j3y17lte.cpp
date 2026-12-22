/*
 * Variant detection for the Galaxy J3 2017 (SM-J330F, SM-J330F/DS, SM-J330FN, SM-J330G, SM-J330G/DS).
 * One build serves all of them: the model comes from the bootloader version (ro.boot.bootloader,
 * e.g. J330FNXXS4CUD5), and sets ro.product.model.
 * The number of SIM slots is not in the bootloader version (each model is sold with one or two),
 * and the board has no strap this kernel can read. The modem knows it, and RIL saves its answer in
 * /efs/factory.prop: rootdir/bin/j3-simcount.sh reads that once /efs is mounted. The value set here
 * is only used when that file is missing.
 */

#include <string>

#include <android-base/properties.h>
#define _REALLY_INCLUDE_SYS__SYSTEM_PROPERTIES_H_
#include <sys/_system_properties.h>

#include "property_service.h"
#include "vendor_init.h"

using android::base::GetProperty;

static void property_override(const std::string& name, const std::string& value) {
    prop_info* pi = (prop_info*)__system_property_find(name.c_str());
    if (pi != nullptr)
        __system_property_update(pi, value.c_str(), value.size());
    else
        __system_property_add(name.c_str(), name.size(), value.c_str(), value.size());
}

static void set_model(const std::string& model) {
    for (const char* part : {"", "system.", "vendor.", "odm.", "product.", "system_ext."}) {
        property_override(std::string("ro.product.") + part + "model", model);
    }
}

void vendor_load_properties() {
    const std::string bl = GetProperty("ro.boot.bootloader", "");
    std::string model;
    int sims = 1;
    bool nfc = true;

    if (bl.rfind("J330FN", 0) == 0) {
        model = "SM-J330FN";
    } else if (bl.rfind("J330F", 0) == 0) {
        model = "SM-J330F";
        sims = 2;
        nfc = false;  // the N in J330FN is the NFC chip: the J330F has none
    } else if (bl.rfind("J330G", 0) == 0) {
        model = "SM-J330G";
        sims = 2;
        nfc = false;  // no NFC chip on the J330G either
    }

    if (!model.empty()) set_model(model);
    property_override("ro.vendor.j3.simcount", std::to_string(sims));
    property_override("ro.vendor.j3.nfc", nfc ? "1" : "0");
    // Android 11 also reads /vendor/etc/permissions/sku_<sku>/: the NFC feature files live in sku_nfc
    property_override("ro.boot.product.vendor.sku", nfc ? "nfc" : "nonfc");
}
