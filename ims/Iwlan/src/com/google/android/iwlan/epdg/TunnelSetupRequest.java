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

package com.google.android.iwlan.epdg;

import android.net.Network;

import java.net.InetAddress;
import java.util.Optional;

/** Value class (hand-written: Android 11 has no AutoValue plugin). */
public final class TunnelSetupRequest {
    private final String mApnName;
    private final int mApnIpProtocol;
    private final Network mNetwork;
    private final Optional<InetAddress> mSrcIpv4Address;
    private final Optional<InetAddress> mSrcIpv6Address;
    private final int mSrcIpv6AddressPrefixLength;
    private final int mPduSessionId;
    private final boolean mIsRoaming;
    private final boolean mIsEmergency;
    private final boolean mRequestPcscf;

    private TunnelSetupRequest(Builder b) {
        mApnName = b.mApnName;
        mApnIpProtocol = b.mApnIpProtocol;
        mNetwork = b.mNetwork;
        mSrcIpv4Address = b.mSrcIpv4Address;
        mSrcIpv6Address = b.mSrcIpv6Address;
        mSrcIpv6AddressPrefixLength = b.mSrcIpv6AddressPrefixLength;
        mPduSessionId = b.mPduSessionId;
        mIsRoaming = b.mIsRoaming;
        mIsEmergency = b.mIsEmergency;
        mRequestPcscf = b.mRequestPcscf;
    }

    String apnName() { return mApnName; }

    int apnIpProtocol() { return mApnIpProtocol; }

    Network network() { return mNetwork; }

    Optional<InetAddress> srcIpv4Address() { return mSrcIpv4Address; }

    Optional<InetAddress> srcIpv6Address() { return mSrcIpv6Address; }

    int srcIpv6AddressPrefixLength() { return mSrcIpv6AddressPrefixLength; }

    int pduSessionId() { return mPduSessionId; }

    boolean isRoaming() { return mIsRoaming; }

    boolean isEmergency() { return mIsEmergency; }

    boolean requestPcscf() { return mRequestPcscf; }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public boolean equals(Object o) {
        if (o == this) return true;
        if (!(o instanceof TunnelSetupRequest)) return false;
        TunnelSetupRequest r = (TunnelSetupRequest) o;
        return java.util.Objects.equals(mApnName, r.mApnName)
                && mApnIpProtocol == r.mApnIpProtocol
                && java.util.Objects.equals(mNetwork, r.mNetwork)
                && mSrcIpv4Address.equals(r.mSrcIpv4Address)
                && mSrcIpv6Address.equals(r.mSrcIpv6Address)
                && mSrcIpv6AddressPrefixLength == r.mSrcIpv6AddressPrefixLength
                && mPduSessionId == r.mPduSessionId
                && mIsRoaming == r.mIsRoaming
                && mIsEmergency == r.mIsEmergency
                && mRequestPcscf == r.mRequestPcscf;
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(mApnName, mApnIpProtocol, mNetwork, mSrcIpv4Address,
                mSrcIpv6Address, mSrcIpv6AddressPrefixLength, mPduSessionId, mIsRoaming,
                mIsEmergency, mRequestPcscf);
    }

    @Override
    public String toString() {
        return "TunnelSetupRequest{apn=" + mApnName + ", protocol=" + mApnIpProtocol
                + ", network=" + mNetwork + ", roaming=" + mIsRoaming
                + ", emergency=" + mIsEmergency + ", requestPcscf=" + mRequestPcscf + "}";
    }

    public static final class Builder {
        private String mApnName;
        private int mApnIpProtocol;
        private Network mNetwork;
        private Optional<InetAddress> mSrcIpv4Address = Optional.empty();
        private Optional<InetAddress> mSrcIpv6Address = Optional.empty();
        private int mSrcIpv6AddressPrefixLength = 0;
        private int mPduSessionId;
        private boolean mIsRoaming;
        private boolean mIsEmergency;
        private boolean mRequestPcscf;

        public Builder setApnName(String apnName) { mApnName = apnName; return this; }

        public Builder setApnIpProtocol(int protocol) { mApnIpProtocol = protocol; return this; }

        public Builder setNetwork(Network network) { mNetwork = network; return this; }

        public Builder setSrcIpv4Address(InetAddress a) {
            mSrcIpv4Address = Optional.ofNullable(a);
            return this;
        }

        public Builder setSrcIpv4Address(Optional<InetAddress> a) { mSrcIpv4Address = a; return this; }

        public Builder setSrcIpv6Address(InetAddress a) {
            mSrcIpv6Address = Optional.ofNullable(a);
            return this;
        }

        public Builder setSrcIpv6Address(Optional<InetAddress> a) { mSrcIpv6Address = a; return this; }

        public Builder setSrcIpv6AddressPrefixLength(int l) { mSrcIpv6AddressPrefixLength = l; return this; }

        public Builder setPduSessionId(int id) { mPduSessionId = id; return this; }

        public Builder setIsRoaming(boolean b) { mIsRoaming = b; return this; }

        public Builder setIsEmergency(boolean b) { mIsEmergency = b; return this; }

        public Builder setRequestPcscf(boolean b) { mRequestPcscf = b; return this; }

        public TunnelSetupRequest build() {
            if (mApnName == null || mNetwork == null) {
                throw new IllegalStateException("Missing required properties");
            }
            return new TunnelSetupRequest(this);
        }
    }
}
