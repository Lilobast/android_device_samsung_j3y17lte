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

/**
 * IWLAN data failure causes. Android 12 has them in DataFailCause; Android 11 does not, so the
 * values here are private to this app and telephony treats them as unknown vendor causes.
 */
public final class IwlanFailCause {
    private IwlanFailCause() {}

    public static final int IWLAN_AUTHORIZATION_REJECTED = 0x9000;
    public static final int IWLAN_DNS_RESOLUTION_NAME_FAILURE = 0x9001;
    public static final int IWLAN_IKEV2_AUTH_FAILURE = 0x9002;
    public static final int IWLAN_IKEV2_MSG_TIMEOUT = 0x9003;
    public static final int IWLAN_ILLEGAL_ME = 0x9004;
    public static final int IWLAN_IMEI_NOT_ACCEPTED = 0x9005;
    public static final int IWLAN_MAX_CONNECTION_REACHED = 0x9006;
    public static final int IWLAN_NETWORK_FAILURE = 0x9007;
    public static final int IWLAN_NON_3GPP_ACCESS_TO_EPC_NOT_ALLOWED = 0x9008;
    public static final int IWLAN_NO_APN_SUBSCRIPTION = 0x9009;
    public static final int IWLAN_PDN_CONNECTION_REJECTION = 0x900a;
    public static final int IWLAN_PLMN_NOT_ALLOWED = 0x900b;
    public static final int IWLAN_RAT_TYPE_NOT_ALLOWED = 0x900c;
    public static final int IWLAN_SEMANTIC_ERRORS_IN_PACKET_FILTERS = 0x900d;
    public static final int IWLAN_SEMANTIC_ERROR_IN_THE_TFT_OPERATION = 0x900e;
    public static final int IWLAN_SYNTACTICAL_ERRORS_IN_PACKET_FILTERS = 0x900f;
    public static final int IWLAN_SYNTACTICAL_ERROR_IN_THE_TFT_OPERATION = 0x9010;
    public static final int IWLAN_UNAUTHENTICATED_EMERGENCY_NOT_SUPPORTED = 0x9011;
    public static final int IWLAN_USER_UNKNOWN = 0x9012;
}
