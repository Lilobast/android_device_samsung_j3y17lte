
package me.phh.ims;

import android.telephony.ims.feature.MmTelFeature;
import android.telephony.ims.feature.ImsFeature;
import android.telephony.ims.feature.CapabilityChangeRequest;
import android.telephony.Rlog;
import android.telephony.ims.stub.ImsRegistrationImplBase;

import java.util.List;

// intermediate class to MmTelFeature to extend
// changeEnabledCapabilities which cannot be done in kotlin
// see https://stackoverflow.com/questions/49284094/inheritance-from-java-class-with-a-public-method-accepting-a-protected-class-in/49287402#49287402
public class PhhMmTelFeatureProtected extends MmTelFeature {
	private final static String TAG = "Phh MmTelFeatureProtected";
	private int slotId;
	// what the framework allows over LTE and over Wi-Fi (IWLAN); only the current one is reported
	private int capabilities;
	private int iwlanCapabilities;
	private int currentTech = ImsRegistrationImplBase.REGISTRATION_TECH_LTE;
	public PhhMmTelFeatureProtected(int slotId) {
		this.slotId = slotId;
		// Set what we want to support here.
		// Android will automatically remove capabilities if
		// something is missing, so setting too many should not
		// cause errors
		this.capabilities =
			MmTelCapabilities.CAPABILITY_TYPE_VOICE |
			MmTelCapabilities.CAPABILITY_TYPE_SMS;
		this.iwlanCapabilities = this.capabilities;
	}

	// Called once registered: report what is allowed over that technology
	public synchronized void setCurrentTech(int tech) {
		currentTech = tech;
		reportCapabilities();
	}

	private void reportCapabilities() {
		int current = currentTech == ImsRegistrationImplBase.REGISTRATION_TECH_IWLAN
			? iwlanCapabilities : capabilities;
		Rlog.d(TAG, "Final capabilities: " + current + " (tech " + currentTech + ")");
		notifyCapabilitiesStatusChanged(new MmTelFeature.MmTelCapabilities(current));
	}

	public synchronized void changeEnabledCapabilities(CapabilityChangeRequest capabilityChangeRequest,
			ImsFeature.CapabilityCallbackProxy capabilityCallbackProxy) {
		Rlog.d(TAG, slotId + " changeEnabledCapabilities");

		List<CapabilityChangeRequest.CapabilityPair> toEnable =
			capabilityChangeRequest.getCapabilitiesToEnable();
		toEnable.forEach((pair) -> {
			int cap = pair.getCapability();
			Rlog.d(TAG, "Adding " + cap + " to " + pair.getRadioTech());
			if(pair.getRadioTech() == ImsRegistrationImplBase.REGISTRATION_TECH_LTE) {
				this.capabilities |= cap;
			} else if(pair.getRadioTech() == ImsRegistrationImplBase.REGISTRATION_TECH_IWLAN) {
				this.iwlanCapabilities |= cap;
			}
		});

		List<CapabilityChangeRequest.CapabilityPair> toDisable =
			capabilityChangeRequest.getCapabilitiesToDisable();
		toDisable.forEach((pair) -> {
			int cap = pair.getCapability();
			Rlog.d(TAG, "Removing " + cap + " to " + pair.getRadioTech());
			if(pair.getRadioTech() == ImsRegistrationImplBase.REGISTRATION_TECH_LTE) {
				this.capabilities &= ~cap;
			} else if(pair.getRadioTech() == ImsRegistrationImplBase.REGISTRATION_TECH_IWLAN) {
				this.iwlanCapabilities &= ~cap;
			}
		});
		reportCapabilities();
	}
}
