/*
 * Copyright 2020 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.android.iwlan;

import android.os.PersistableBundle;

/**
 * Carrier config keys and defaults of the IWLAN app. Android 12 has these in
 * CarrierConfigManager.Iwlan; Android 11 does not, so they live here. The keys are plain strings:
 * override them per carrier in the device's carrier config.
 */
public final class IwlanCarrierConfig {
    private IwlanCarrierConfig() {}

    public static final String KEY_PREFIX = "iwlan.";

    public static final String KEY_IKE_REKEY_SOFT_TIMER_SEC_INT = KEY_PREFIX + "ike_rekey_soft_timer_sec_int";
    public static final String KEY_IKE_REKEY_HARD_TIMER_SEC_INT = KEY_PREFIX + "ike_rekey_hard_timer_sec_int";
    public static final String KEY_CHILD_SA_REKEY_SOFT_TIMER_SEC_INT = KEY_PREFIX + "child_sa_rekey_soft_timer_sec_int";
    public static final String KEY_CHILD_SA_REKEY_HARD_TIMER_SEC_INT = KEY_PREFIX + "child_sa_rekey_hard_timer_sec_int";
    public static final String KEY_RETRANSMIT_TIMER_MSEC_INT_ARRAY = KEY_PREFIX + "retransmit_timer_msec_int_array";
    public static final String KEY_DPD_TIMER_SEC_INT = KEY_PREFIX + "dpd_timer_sec_int";
    public static final String KEY_NATT_KEEP_ALIVE_TIMER_SEC_INT = KEY_PREFIX + "natt_keep_alive_timer_sec_int";
    public static final String KEY_ADD_KE_TO_CHILD_SESSION_REKEY_BOOL = KEY_PREFIX + "add_ke_to_child_session_rekey_bool";
    public static final String KEY_EPDG_AUTHENTICATION_METHOD_INT = KEY_PREFIX + "epdg_authentication_method_int";
    public static final String KEY_EPDG_PCO_ID_IPV6_INT = KEY_PREFIX + "epdg_pco_id_ipv6_int";
    public static final String KEY_EPDG_PCO_ID_IPV4_INT = KEY_PREFIX + "epdg_pco_id_ipv4_int";
    public static final String KEY_EPDG_ADDRESS_PRIORITY_INT_ARRAY = KEY_PREFIX + "epdg_address_priority_int_array";
    public static final String KEY_MCC_MNCS_STRING_ARRAY = KEY_PREFIX + "mcc_mncs_string_array";
    public static final String KEY_EPDG_STATIC_ADDRESS_STRING = KEY_PREFIX + "epdg_static_address_string";
    public static final String KEY_EPDG_STATIC_ADDRESS_ROAMING_STRING = KEY_PREFIX + "epdg_static_address_roaming_string";
    public static final String KEY_IKE_LOCAL_ID_TYPE_INT = KEY_PREFIX + "ike_local_id_type_int";
    public static final String KEY_IKE_REMOTE_ID_TYPE_INT = KEY_PREFIX + "ike_remote_id_type_int";
    public static final String KEY_DIFFIE_HELLMAN_GROUPS_INT_ARRAY = KEY_PREFIX + "diffie_hellman_groups_int_array";
    public static final String KEY_SUPPORTED_IKE_SESSION_ENCRYPTION_ALGORITHMS_INT_ARRAY = KEY_PREFIX + "supported_ike_session_encryption_algorithms_int_array";
    public static final String KEY_SUPPORTED_CHILD_SESSION_ENCRYPTION_ALGORITHMS_INT_ARRAY = KEY_PREFIX + "supported_child_session_encryption_algorithms_int_array";
    public static final String KEY_IKE_SESSION_AES_CBC_KEY_SIZE_INT_ARRAY = KEY_PREFIX + "ike_session_aes_cbc_key_size_int_array";
    public static final String KEY_CHILD_SESSION_AES_CBC_KEY_SIZE_INT_ARRAY = KEY_PREFIX + "child_session_aes_cbc_key_size_int_array";
    public static final String KEY_SUPPORTED_INTEGRITY_ALGORITHMS_INT_ARRAY = KEY_PREFIX + "supported_integrity_algorithms_int_array";
    public static final String KEY_SUPPORTED_PRF_ALGORITHMS_INT_ARRAY = KEY_PREFIX + "supported_prf_algorithms_int_array";

    public static final int AUTHENTICATION_METHOD_EAP_ONLY = 0;
    public static final int AUTHENTICATION_METHOD_CERT = 1;

    public static final int EPDG_ADDRESS_STATIC = 0;
    public static final int EPDG_ADDRESS_PLMN = 1;
    public static final int EPDG_ADDRESS_PCO = 2;
    public static final int EPDG_ADDRESS_CELLULAR_LOC = 3;

    public static final int ID_TYPE_FQDN = 2;
    public static final int ID_TYPE_RFC822_ADDR = 3;
    public static final int ID_TYPE_KEY_ID = 11;

    private static PersistableBundle sDefaults;

    public static synchronized PersistableBundle getDefaults() {
        if (sDefaults == null) {
            PersistableBundle b = new PersistableBundle();
            b.putInt(KEY_IKE_REKEY_SOFT_TIMER_SEC_INT, 7200);
            b.putInt(KEY_IKE_REKEY_HARD_TIMER_SEC_INT, 14400);
            b.putInt(KEY_CHILD_SA_REKEY_SOFT_TIMER_SEC_INT, 3600);
            b.putInt(KEY_CHILD_SA_REKEY_HARD_TIMER_SEC_INT, 7200);
            b.putIntArray(KEY_RETRANSMIT_TIMER_MSEC_INT_ARRAY, new int[] {500, 1000, 2000, 4000, 8000});
            b.putInt(KEY_DPD_TIMER_SEC_INT, 120);
            b.putInt(KEY_NATT_KEEP_ALIVE_TIMER_SEC_INT, 20);
            b.putBoolean(KEY_ADD_KE_TO_CHILD_SESSION_REKEY_BOOL, false);
            b.putInt(KEY_EPDG_AUTHENTICATION_METHOD_INT, AUTHENTICATION_METHOD_EAP_ONLY);
            b.putInt(KEY_EPDG_PCO_ID_IPV6_INT, 0);
            b.putInt(KEY_EPDG_PCO_ID_IPV4_INT, 0);
            b.putIntArray(KEY_EPDG_ADDRESS_PRIORITY_INT_ARRAY, new int[] {EPDG_ADDRESS_PLMN});
            b.putStringArray(KEY_MCC_MNCS_STRING_ARRAY, new String[0]);
            b.putString(KEY_EPDG_STATIC_ADDRESS_STRING, "");
            b.putString(KEY_EPDG_STATIC_ADDRESS_ROAMING_STRING, "");
            b.putInt(KEY_IKE_LOCAL_ID_TYPE_INT, ID_TYPE_RFC822_ADDR);
            b.putInt(KEY_IKE_REMOTE_ID_TYPE_INT, ID_TYPE_FQDN);
            // SaProposal constants (android.net.ipsec.ike.SaProposal)
            b.putIntArray(KEY_DIFFIE_HELLMAN_GROUPS_INT_ARRAY, new int[] {2, 14}); // 1024, 2048 MODP
            b.putIntArray(KEY_SUPPORTED_IKE_SESSION_ENCRYPTION_ALGORITHMS_INT_ARRAY, new int[] {12}); // AES-CBC
            b.putIntArray(KEY_SUPPORTED_CHILD_SESSION_ENCRYPTION_ALGORITHMS_INT_ARRAY, new int[] {12}); // AES-CBC
            b.putIntArray(KEY_IKE_SESSION_AES_CBC_KEY_SIZE_INT_ARRAY, new int[] {256, 128});
            b.putIntArray(KEY_CHILD_SESSION_AES_CBC_KEY_SIZE_INT_ARRAY, new int[] {256, 128});
            // HMAC-SHA1-96, HMAC-SHA2-256-128, -384-192, -512-256 (no AES-XCBC: the kernel has no XCBC)
            b.putIntArray(KEY_SUPPORTED_INTEGRITY_ALGORITHMS_INT_ARRAY, new int[] {2, 12, 13, 14});
            // HMAC-SHA1, HMAC-SHA2-256, -384, -512
            b.putIntArray(KEY_SUPPORTED_PRF_ALGORITHMS_INT_ARRAY, new int[] {2, 5, 6, 7});
            sDefaults = b;
        }
        return sDefaults;
    }
}
