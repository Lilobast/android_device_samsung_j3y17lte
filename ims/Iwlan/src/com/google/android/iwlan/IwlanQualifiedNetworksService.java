/*
 * Copyright 2026 The LineageOS Project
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

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.HandlerThread;
import android.telephony.AccessNetworkConstants;
import android.telephony.AccessNetworkConstants.AccessNetworkType;
import android.telephony.CarrierConfigManager;
import android.telephony.NetworkRegistrationInfo;
import android.telephony.PhoneStateListener;
import android.telephony.ServiceState;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.telephony.data.ApnSetting;
import android.telephony.data.QualifiedNetworksService;
import android.telephony.ims.ImsMmTelManager;
import android.util.Log;

import java.util.Arrays;
import java.util.List;

/**
 * Tells telephony whether the IMS APN goes over Wi-Fi (IWLAN) or cellular. AOSP has no such service
 * on Android 11/12, and without one telephony never leaves cellular. Deliberately simple: Wi-Fi when
 * the Wi-Fi calling setting is on, Wi-Fi is the validated default network, and the Wi-Fi calling
 * mode does not prefer an LTE network that is in service.
 */
public class IwlanQualifiedNetworksService extends QualifiedNetworksService {
    private static final String TAG = IwlanQualifiedNetworksService.class.getSimpleName();

    @Override
    public NetworkAvailabilityProvider onCreateNetworkAvailabilityProvider(int slotIndex) {
        Log.d(TAG, "create provider for slot " + slotIndex);
        return new Provider(slotIndex);
    }

    private class Provider extends NetworkAvailabilityProvider {
        private final Context mContext = getApplicationContext();
        private final HandlerThread mThread = new HandlerThread(TAG);
        private final Handler mHandler;
        private final ConnectivityManager mConnectivityManager;
        private final SubscriptionManager mSubscriptionManager;
        private boolean mWifi;
        private boolean mWifiConnected;
        private boolean mInCall;
        private boolean mLte;
        private int mSubId = SubscriptionManager.INVALID_SUBSCRIPTION_ID;
        private TelephonyManager mTelephonyManager;
        private PhoneStateListener mPhoneStateListener;
        private List<Integer> mLast;

        private final ConnectivityManager.NetworkCallback mNetworkCallback =
                new ConnectivityManager.NetworkCallback() {
                    @Override
                    public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                        mWifiConnected = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
                        mWifi = mWifiConnected
                                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                        evaluate();
                    }

                    @Override
                    public void onLost(Network network) {
                        mWifi = false;
                        mWifiConnected = false;
                        evaluate();
                    }
                };

        private final SubscriptionManager.OnSubscriptionsChangedListener mSubscriptionsListener;

        private final BroadcastReceiver mCarrierConfigReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                evaluate();
            }
        };

        private final ContentObserver mSettingObserver;

        Provider(int slotIndex) {
            super(slotIndex);
            mThread.start();
            mHandler = new Handler(mThread.getLooper());
            mConnectivityManager = mContext.getSystemService(ConnectivityManager.class);
            mSubscriptionManager = mContext.getSystemService(SubscriptionManager.class);
            mSettingObserver = new ContentObserver(mHandler) {
                @Override
                public void onChange(boolean selfChange) {
                    evaluate();
                }
            };
            mSubscriptionsListener =
                    new SubscriptionManager.OnSubscriptionsChangedListener(mThread.getLooper()) {
                        @Override
                        public void onSubscriptionsChanged() {
                            updateSubscription();
                        }
                    };

            // Cellular until told otherwise
            report(Arrays.asList(AccessNetworkType.EUTRAN));

            mHandler.post(() -> {
                mSubscriptionManager.addOnSubscriptionsChangedListener(mSubscriptionsListener);
                mContext.registerReceiver(mCarrierConfigReceiver,
                        new IntentFilter(CarrierConfigManager.ACTION_CARRIER_CONFIG_CHANGED),
                        null, mHandler);
                mContext.getContentResolver().registerContentObserver(
                        SubscriptionManager.WFC_ENABLED_CONTENT_URI, true, mSettingObserver);
                mContext.getContentResolver().registerContentObserver(
                        SubscriptionManager.WFC_MODE_CONTENT_URI, true, mSettingObserver);
                mConnectivityManager.registerDefaultNetworkCallback(mNetworkCallback, mHandler);
                updateSubscription();
            });
        }

        private void updateSubscription() {
            int subId = IwlanHelper.getSubId(mContext, getSlotIndex());
            if (subId != mSubId) {
                stopListening();
                mSubId = subId;
                mLte = false;
                mInCall = false;
                if (SubscriptionManager.isValidSubscriptionId(subId)) {
                    mTelephonyManager = mContext.getSystemService(TelephonyManager.class)
                            .createForSubscriptionId(subId);
                    mPhoneStateListener = new PhoneStateListener(mHandler::post) {
                        @Override
                        public void onServiceStateChanged(ServiceState state) {
                            // the cellular registration only, not the IWLAN one we cause ourselves
                            NetworkRegistrationInfo nri = state.getNetworkRegistrationInfo(
                                    NetworkRegistrationInfo.DOMAIN_PS,
                                    AccessNetworkConstants.TRANSPORT_TYPE_WWAN);
                            mLte = nri != null && nri.isInService()
                                    && nri.getAccessNetworkTechnology()
                                            == TelephonyManager.NETWORK_TYPE_LTE;
                            evaluate();
                        }

                        @Override
                        public void onCallStateChanged(int state, String number) {
                            mInCall = state != TelephonyManager.CALL_STATE_IDLE;
                            evaluate();
                        }
                    };
                    mTelephonyManager.listen(mPhoneStateListener,
                            PhoneStateListener.LISTEN_SERVICE_STATE
                                    | PhoneStateListener.LISTEN_CALL_STATE);
                }
            }
            evaluate();
        }

        private void stopListening() {
            if (mPhoneStateListener != null) {
                mTelephonyManager.listen(mPhoneStateListener, PhoneStateListener.LISTEN_NONE);
                mPhoneStateListener = null;
            }
        }

        private void evaluate() {
            boolean wfcEnabled = false;
            int mode = ImsMmTelManager.WIFI_MODE_WIFI_PREFERRED;
            if (SubscriptionManager.isValidSubscriptionId(mSubId)) {
                try {
                    ImsMmTelManager ims = ImsMmTelManager.createForSubscriptionId(mSubId);
                    wfcEnabled = ims.isVoWiFiSettingEnabled();
                    mode = ims.getVoWiFiModeSetting();
                } catch (RuntimeException e) {
                    Log.w(TAG, "Cannot read the Wi-Fi calling setting: " + e);
                }
            }
            boolean useWifi = wfcEnabled && mWifi
                    && !(mode == ImsMmTelManager.WIFI_MODE_CELLULAR_PREFERRED && mLte);
            Log.d(TAG, "slot " + getSlotIndex() + " wfc=" + wfcEnabled + " mode=" + mode
                    + " wifi=" + mWifi + " lte=" + mLte + " -> " + (useWifi ? "IWLAN" : "EUTRAN"));
            // Moving the IMS network ends a call: wait, unless the Wi-Fi it runs over is gone anyway
            boolean onWifi = mLast != null && mLast.get(0) == AccessNetworkType.IWLAN;
            if (mInCall && useWifi != onWifi && !(onWifi && !mWifiConnected)) {
                Log.d(TAG, "in a call, not moving");
                return;
            }
            report(useWifi
                    ? Arrays.asList(AccessNetworkType.IWLAN, AccessNetworkType.EUTRAN)
                    : Arrays.asList(AccessNetworkType.EUTRAN));
        }

        private void report(List<Integer> networks) {
            if (networks.equals(mLast)) return;
            mLast = networks;
            updateQualifiedNetworkTypes(ApnSetting.TYPE_IMS, networks);
        }

        @Override
        public void close() {
            mHandler.post(() -> {
                stopListening();
                mSubscriptionManager.removeOnSubscriptionsChangedListener(mSubscriptionsListener);
                mContext.unregisterReceiver(mCarrierConfigReceiver);
                mContext.getContentResolver().unregisterContentObserver(mSettingObserver);
                mConnectivityManager.unregisterNetworkCallback(mNetworkCallback);
                mThread.quitSafely();
            });
        }
    }
}
