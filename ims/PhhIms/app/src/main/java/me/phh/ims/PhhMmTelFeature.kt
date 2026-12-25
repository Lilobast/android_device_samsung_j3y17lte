//SPDX-License-Identifier: GPL-2.0
package me.phh.ims

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.os.Message
import android.telephony.Rlog
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.telephony.ims.ImsCallProfile
import android.telephony.ims.ImsCallSessionListener
import android.telephony.ims.ImsReasonInfo
import android.telephony.ims.ImsStreamMediaProfile
import android.telephony.ims.feature.ImsFeature
import android.telephony.ims.stub.ImsCallSessionImplBase
import android.telephony.ims.stub.ImsMultiEndpointImplBase
import android.telephony.ims.stub.ImsRegistrationImplBase.REGISTRATION_TECH_IWLAN
import android.telephony.ims.stub.ImsRegistrationImplBase.REGISTRATION_TECH_LTE
import android.telephony.ims.stub.ImsSmsImplBase
import android.telephony.ims.stub.ImsUtImplBase
import me.phh.sip.SipHandler
import me.phh.sip.randomBytes
import me.phh.sip.toHex

// frameworks/base/telephony/java/android/telephony/ims/feature/MmTelFeature.java
// We extend it through java once because kotlin cannot override
// changeEnabledCapabilities that has a protected (CapabilityCallbackProxy)
// argument. See this stackoverflow link for why we cannot do it directly:
// https://stackoverflow.com/questions/49284094/inheritance-from-java-class-with-a-public-method-accepting-a-protected-class-in/49287402#49287402
class PhhMmTelFeature(val slotId: Int) : PhhMmTelFeatureProtected(slotId) {
    companion object {
        private const val TAG = "PHH MmTelFeature"
    }

    val imsSms = PhhImsSms(slotId)
    lateinit var sipHandler: SipHandler

    override fun createCallProfile(callSessionType: Int, callType: Int): ImsCallProfile {
        Rlog.d(TAG, "$slotId createCallProfile $callSessionType $callType")
        // check why not called
        // figure out RilHolder.INSTANCE.getRadios(mSlotId).setImsCfg ? Probably only required
        // if we leave ims to the radio...
        return ImsCallProfile(callSessionType, callType)
    }
    override fun createCallSession(profile: ImsCallProfile): ImsCallSessionImplBase {
        Rlog.d(TAG, "$slotId createCallSession")
        return PhoneCall(profile, if (isSipStarted) sipHandler.newCall() else null)
    }

    /** A call as the phone app sees it, on top of the SIP one. */
    private inner class PhoneCall(
        private val profile: ImsCallProfile,
        private val call: SipHandler.CallSession?
    ) : ImsCallSessionImplBase() {
        private val mCallId = call?.callId ?: randomBytes(12).toHex()
        @Volatile private var mListener: ImsCallSessionListener? = null
        @Volatile private var mState = State.IDLE

        init {
            call?.onRinging = { earlyMedia: Boolean ->
                if (mState == State.INITIATED || mState == State.NEGOTIATING) {
                    mState = State.NEGOTIATING
                    // inactive audio = the phone plays the ringback tone itself
                    mListener?.callSessionProgressing(ImsStreamMediaProfile(
                        ImsStreamMediaProfile.AUDIO_QUALITY_AMR,
                        if(earlyMedia) ImsStreamMediaProfile.DIRECTION_SEND_RECEIVE else ImsStreamMediaProfile.DIRECTION_INACTIVE,
                        ImsStreamMediaProfile.VIDEO_QUALITY_NONE,
                        ImsStreamMediaProfile.DIRECTION_INACTIVE,
                        ImsStreamMediaProfile.RTT_MODE_DISABLED))
                }
            }
            call?.onStarted = {
                mState = State.ESTABLISHED
                mListener?.callSessionInitiated(profile)
            }
            call?.onEnded = { reason: ImsReasonInfo -> end(reason) }
            call?.onRemoteHold = { held: Boolean ->
                if (held) mListener?.callSessionHoldReceived(profile) else mListener?.callSessionResumeReceived(profile)
            }
        }

        @Synchronized
        private fun end(reason: ImsReasonInfo) {
            if (mState == State.TERMINATED || mState == State.INVALID) return
            val failedToStart = call == null || (call.outgoing && mState != State.ESTABLISHED)
            mState = State.TERMINATED
            Rlog.d(TAG, "Call ended: $reason")
            if (failedToStart && reason.code != ImsReasonInfo.CODE_USER_TERMINATED) mListener?.callSessionInitiatedFailed(reason)
            else mListener?.callSessionTerminated(reason)
        }

        override fun getCallId(): String = mCallId
        override fun getCallProfile(): ImsCallProfile = profile
        override fun getLocalCallProfile(): ImsCallProfile = profile
        override fun getRemoteCallProfile(): ImsCallProfile = profile
        override fun getProperty(name: String): String = ""
        override fun getState(): Int = mState
        override fun isInCall(): Boolean = mState == State.ESTABLISHED

        override fun close() {
            Rlog.d(TAG, "Closing call")
            mState = State.INVALID
        }

        override fun setListener(listener: ImsCallSessionListener) {
            Rlog.d(TAG, "Setting CallListener to $listener")
            mListener = listener
        }

        override fun start(callee: String, profile: ImsCallProfile) {
            Rlog.d(TAG, "Starting outgoing call")
            mState = State.INITIATED
            if (call == null) {
                end(ImsReasonInfo(ImsReasonInfo.CODE_LOCAL_CALL_CS_RETRY_REQUIRED, 0, ""))
                return
            }
            val hideNumber = profile.getCallExtraInt(ImsCallProfile.EXTRA_OIR,
                ImsCallProfile.OIR_DEFAULT) == ImsCallProfile.OIR_PRESENTATION_RESTRICTED
            call.start(callee, hideNumber)
        }

        override fun accept(callType: Int, profile: ImsStreamMediaProfile) {
            Rlog.d(TAG, "Accepting call with profile $profile")
            call?.accept()
            mState = State.ESTABLISHED
            mListener?.callSessionInitiated(this.profile)
        }

        override fun deflect(deflectNumber: String?) {
            Rlog.d(TAG, "Deflecting calls is not supported")
        }

        override fun reject(reason: Int) = terminate(reason)

        override fun terminate(reason: Int) {
            Rlog.d(TAG, "Terminating call with reason $reason")
            call?.terminate()
            end(ImsReasonInfo(ImsReasonInfo.CODE_USER_TERMINATED, 0, ""))
        }

        override fun sendDtmf(c: Char, result: Message?) {
            call?.startTone(c, true)
            result?.replyTo?.send(result)
        }
        override fun startDtmf(c: Char) { call?.startTone(c, false) }
        override fun stopDtmf() { call?.stopTone() }

        private val notPossible = ImsReasonInfo(ImsReasonInfo.CODE_UNSPECIFIED, 0, "")

        override fun hold(profile: ImsStreamMediaProfile) {
            if (call == null) mListener?.callSessionHoldFailed(notPossible)
            else call.setHold(true) { ok ->
                if (ok) mListener?.callSessionHeld(this.profile) else mListener?.callSessionHoldFailed(notPossible)
            }
        }
        override fun resume(profile: ImsStreamMediaProfile) {
            if (call == null) mListener?.callSessionResumeFailed(notPossible)
            else call.setHold(false) { ok ->
                if (ok) mListener?.callSessionResumed(this.profile) else mListener?.callSessionResumeFailed(notPossible)
            }
        }

        // conferences are not supported: say so, or the phone app waits forever
        override fun merge() { mListener?.callSessionMergeFailed(notPossible) }
    }

    fun getInstance(slotId: Int): PhhMmTelFeature {
        Rlog.d(TAG, "$slotId getInstance")
        return PhhMmTelFeature(slotId)
    }

    override fun getFeatureState(): Int {
        Rlog.d(TAG, "$slotId getFeatureState")
        // always ready for now... Also STATE_INITIALIZING, STATE_UNAVAILABLE
        return ImsFeature.STATE_READY
    }

    override fun getMultiEndpoint(): ImsMultiEndpointImplBase {
        Rlog.d(TAG, "$slotId getMultiEndpoint")
        return ImsMultiEndpointImplBase()
    }

    override fun getSmsImplementation(): ImsSmsImplBase {
        Rlog.d(TAG, "$slotId getSmsImplementation")
        return imsSms
    }

    override fun getUt(): ImsUtImplBase {
        Rlog.d(TAG, "$slotId getUt")
        return ImsUtImplBase()
    }

    override fun onFeatureReady() {
        Rlog.d(TAG, "$slotId onFeatureReady")
        if(this::sipHandler.isInitialized || waitingForSim) return

        val imsService = PhhImsService.Companion.instance!!
        if(isSimReady(imsService)) {
            startSip(imsService)
            return
        }

        // SipHandler needs the subscription and SIM records: wait until they are there
        Rlog.d(TAG, "$slotId no SIM yet, waiting")
        waitingForSim = true
        // the listener needs a Looper, which this binder thread does not have
        imsService.mainExecutor.execute {
            val subscriptionManager = imsService.getSystemService(SubscriptionManager::class.java)
            subscriptionManager.addOnSubscriptionsChangedListener(imsService.mainExecutor,
                object : SubscriptionManager.OnSubscriptionsChangedListener() {
                    override fun onSubscriptionsChanged() {
                        if(this@PhhMmTelFeature::sipHandler.isInitialized || !isSimReady(imsService)) return
                        subscriptionManager.removeOnSubscriptionsChangedListener(this)
                        startSip(imsService)
                    }
                })
        }
    }

    private var waitingForSim = false

    val isSipStarted: Boolean
        get() = this::sipHandler.isInitialized

    @SuppressLint("MissingPermission")
    private fun isSimReady(ctxt: Context): Boolean {
        val telephonyManager = simOfSlot(ctxt) ?: return false
        return telephonyManager.simOperator.length >= 5 && !telephonyManager.subscriberId.isNullOrEmpty()
    }

    @SuppressLint("MissingPermission")
    private fun simOfSlot(ctxt: Context): TelephonyManager? {
        val subscription = ctxt.getSystemService(SubscriptionManager::class.java)
            .getActiveSubscriptionInfoForSimSlotIndex(slotId) ?: return null
        return ctxt.getSystemService(TelephonyManager::class.java).createForSubscriptionId(subscription.subscriptionId)
    }

    private fun startSip(imsService: PhhImsService) {
        // call onRegistering first then
        // register SIP here and call onRegistered after .. register.
        sipHandler = SipHandler(imsService, slotId)
        sipHandler.imsFailureCallback = { imsService.getRegistration(slotId).onDeregistered(ImsReasonInfo(ImsReasonInfo.CODE_REGISTRATION_ERROR, 0, "")) }
        sipHandler.imsReadyCallback = {
            // over the Iwlan app's ePDG tunnel (Wi-Fi calling) the IMS network is not the cellular one
            val tech = if (sipHandler.isOverIwlan()) REGISTRATION_TECH_IWLAN else REGISTRATION_TECH_LTE
            Rlog.d(TAG, "$slotId IMS registered over tech $tech")
            imsService.getRegistration(slotId).onRegistered(tech)
            setCurrentTech(tech)
        }
        imsSms.sipHandler = sipHandler

        // Everything here belongs to this SIM. With another one, start over: the system restarts us.
        val imsi = simOfSlot(imsService)?.subscriberId
        imsService.mainExecutor.execute {
            imsService.getSystemService(SubscriptionManager::class.java).addOnSubscriptionsChangedListener(
                imsService.mainExecutor, object : SubscriptionManager.OnSubscriptionsChangedListener() {
                    override fun onSubscriptionsChanged() {
                        val now = try {
                            simOfSlot(imsService)?.subscriberId
                        } catch (t: Throwable) { null }
                        if (now.isNullOrEmpty() || now == imsi) return
                        Rlog.w(TAG, "Another SIM, restarting")
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }
                })
        }
        sipHandler.onSmsReceived = imsSms::onSmsReceived
        sipHandler.onSmsStatusReportReceived = imsSms::onSmsStatusReportReceived

        sipHandler.onIncomingCall = { call: SipHandler.CallSession, from: String ->
            val callProfile = ImsCallProfile(ImsCallProfile.SERVICE_TYPE_NORMAL, ImsCallProfile.CALL_TYPE_VOICE,
                Bundle(),
                ImsStreamMediaProfile(
                    ImsStreamMediaProfile.AUDIO_QUALITY_EVS_FB,
                    ImsStreamMediaProfile.DIRECTION_SEND_RECEIVE,
                    ImsStreamMediaProfile.VIDEO_QUALITY_NONE,
                    ImsStreamMediaProfile.DIRECTION_INACTIVE,
                    ImsStreamMediaProfile.RTT_MODE_DISABLED
                ))

            val hidden = from.isEmpty() || from.contains("anonymous", ignoreCase = true) || from.contains("unavailable", ignoreCase = true)
            callProfile.setCallExtra(ImsCallProfile.EXTRA_OI, if (hidden) "" else from)
            callProfile.setCallExtraInt(ImsCallProfile.EXTRA_OIR,
                if (hidden) ImsCallProfile.OIR_PRESENTATION_RESTRICTED else ImsCallProfile.OIR_PRESENTATION_NOT_RESTRICTED)
            notifyIncomingCall(PhoneCall(callProfile, call), Bundle())
        }

        // registers only where the user's VoLTE / Wi-Fi calling switch allows it
        sipHandler.setAllowed(isVoiceAllowed(REGISTRATION_TECH_LTE), isVoiceAllowed(REGISTRATION_TECH_IWLAN))
    }

    override fun onVoiceAllowedChanged(lte: Boolean, iwlan: Boolean) {
        if (isSipStarted) sipHandler.setAllowed(lte, iwlan)
    }

    override fun onFeatureRemoved() {
        Rlog.d(TAG, "$slotId onFeatureRemoved")
    }

    // ints are @MmTelCapabilities.MmTelCapability and @ImsRegistrationImplBase.ImsRegistrationTech
    override fun queryCapabilityConfiguration(capability: Int, radioTech: Int): Boolean {
        Rlog.d(TAG, "$slotId queryCapabilityConfiguration $capability $radioTech")
        return capability == MmTelCapabilities.CAPABILITY_TYPE_SMS || capability == MmTelCapabilities.CAPABILITY_TYPE_VOICE
    }

    override fun setUiTtyMode(mode: Int, onCompleteMessage: Message?) {
        Rlog.d(TAG, "$slotId setUiTtyMode $onCompleteMessage")
    }

    override fun shouldProcessCall(numbers: Array<out String>): Int {
        // Emergency calls need their own registration and location, which we do not have: the normal
        // network handles them, with any operator in range
        val emergency = try {
            val telephonyManager = PhhImsService.Companion.instance!!.getSystemService(TelephonyManager::class.java)
            numbers.any { telephonyManager.isEmergencyNumber(it) }
        } catch (t: Throwable) {
            Rlog.w(TAG, "Cannot check for an emergency number", t)
            numbers.any { it.length <= 3 }
        }
        Rlog.d(TAG, "Should process call? emergency=$emergency")
        return if (emergency) PROCESS_CALL_CSFB else PROCESS_CALL_IMS
    }
}
