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

import android.net.LinkAddress;

import java.net.InetAddress;
import java.util.List;

/** Value class (hand-written: Android 11 has no AutoValue plugin; no network slice info). */
public final class TunnelLinkProperties {
    private final List<LinkAddress> mInternalAddresses;
    private final List<InetAddress> mDnsAddresses;
    private final List<InetAddress> mPcscfAddresses;
    private final String mIfaceName;

    private TunnelLinkProperties(Builder b) {
        mInternalAddresses = b.mInternalAddresses;
        mDnsAddresses = b.mDnsAddresses;
        mPcscfAddresses = b.mPcscfAddresses;
        mIfaceName = b.mIfaceName;
    }

    public List<LinkAddress> internalAddresses() { return mInternalAddresses; }

    public List<InetAddress> dnsAddresses() { return mDnsAddresses; }

    public List<InetAddress> pcscfAddresses() { return mPcscfAddresses; }

    public String ifaceName() { return mIfaceName; }

    static Builder builder() {
        return new Builder();
    }

    @Override
    public boolean equals(Object o) {
        if (o == this) return true;
        if (!(o instanceof TunnelLinkProperties)) return false;
        TunnelLinkProperties p = (TunnelLinkProperties) o;
        return mInternalAddresses.equals(p.mInternalAddresses)
                && mDnsAddresses.equals(p.mDnsAddresses)
                && mPcscfAddresses.equals(p.mPcscfAddresses)
                && mIfaceName.equals(p.mIfaceName);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(mInternalAddresses, mDnsAddresses, mPcscfAddresses, mIfaceName);
    }

    @Override
    public String toString() {
        return "TunnelLinkProperties{addresses=" + mInternalAddresses + ", dns=" + mDnsAddresses
                + ", pcscf=" + mPcscfAddresses + ", iface=" + mIfaceName + "}";
    }

    static final class Builder {
        private List<LinkAddress> mInternalAddresses;
        private List<InetAddress> mDnsAddresses;
        private List<InetAddress> mPcscfAddresses;
        private String mIfaceName;

        Builder setInternalAddresses(List<LinkAddress> l) { mInternalAddresses = l; return this; }

        Builder setDnsAddresses(List<InetAddress> l) { mDnsAddresses = l; return this; }

        Builder setPcscfAddresses(List<InetAddress> l) { mPcscfAddresses = l; return this; }

        Builder setIfaceName(String n) { mIfaceName = n; return this; }

        TunnelLinkProperties build() {
            if (mInternalAddresses == null || mDnsAddresses == null || mPcscfAddresses == null
                    || mIfaceName == null) {
                throw new IllegalStateException("Missing required properties");
            }
            return new TunnelLinkProperties(this);
        }
    }
}
