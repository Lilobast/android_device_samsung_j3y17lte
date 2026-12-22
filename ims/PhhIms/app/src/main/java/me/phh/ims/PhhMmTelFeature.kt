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
        return object: ImsCallSessionImplBase() {
            private val mCallId = randomBytes(12).toHex()
            private var mListener: ImsCallSessionListener? = null
            private var mState = State.IDLE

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
                sipHandler.onOutgoingRinging = { earlyMedia: Boolean ->
                    mState = State.NEGOTIATING
                    // inactive audio = the phone plays the ringback tone itself
                    mListener?.callSessionProgressing(ImsStreamMediaProfile(
                        ImsStreamMediaProfile.AUDIO_QUALITY_AMR,
                        if(earlyMedia) ImsStreamMediaProfile.DIRECTION_SEND_RECEIVE else ImsStreamMediaProfile.DIRECTION_INACTIVE,
                        ImsStreamMediaProfile.VIDEO_QUALITY_NONE,
                        ImsStreamMediaProfile.DIRECTION_INACTIVE,
                        ImsStreamMediaProfile.RTT_MODE_DISABLED))
                }
                sipHandler.onOutgoingStarted = {
                    mState = State.ESTABLISHED
                    mListener?.callSessionInitiated(profile)
                }
                sipHandler.onOutgoingEnded = { reason: ImsReasonInfo ->
                    val wasEstablished = mState == State.ESTABLISHED
                    if(mState != State.TERMINATED && mState != State.INVALID) {
                        mState = State.TERMINATED
                        if(wasEstablished) mListener?.callSessionTerminated(reason)
                        else mListener?.callSessionInitiatedFailed(reason)
                    }
                }
                val hideNumber = profile.getCallExtraInt(ImsCallProfile.EXTRA_OIR,
                    ImsCallProfile.OIR_DEFAULT) == ImsCallProfile.OIR_PRESENTATION_RESTRICTED
                sipHandler.call(callee, hideNumber)
            }

            override fun reject(reason: Int) {
                terminate(reason)
            }

            override fun terminate(reason: Int) {
                Rlog.d(TAG, "Terminating call with reason $reason")
                sipHandler.terminateCall()
                if(mState != State.TERMINATED) {
                    mState = State.TERMINATED
                    mListener?.callSessionTerminated(ImsReasonInfo(ImsReasonInfo.CODE_USER_TERMINATED, 0, ""))
                }
            }

            override fun sendDtmf(c: Char, result: Message?) {
                sipHandler.startTone(c, true)
                result?.replyTo?.send(result)
            }
            override fun startDtmf(c: Char) = sipHandler.startTone(c, false)
            override fun stopDtmf() = sipHandler.stopTone()

            // not supported: say so, or the phone app waits forever
            override fun hold(profile: ImsStreamMediaProfile) {
                mListener?.callSessionHoldFailed(ImsReasonInfo(ImsReasonInfo.CODE_UNSPECIFIED, 0, ""))
            }
            override fun resume(profile: ImsStreamMediaProfile) {
                mListener?.callSessionResumeFailed(ImsReasonInfo(ImsReasonInfo.CODE_UNSPECIFIED, 0, ""))
            }
        }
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
        val subscriptions = ctxt.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList
        val telephonyManager = ctxt.getSystemService(TelephonyManager::class.java)
        return !subscriptions.isNullOrEmpty() && telephonyManager.simOperator.length >= 5 &&
            !telephonyManager.subscriberId.isNullOrEmpty()
    }

    private fun startSip(imsService: PhhImsService) {
        // call onRegistering first then
        // register SIP here and call onRegistered after .. register.
        sipHandler = SipHandler(imsService)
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
        val imsi = imsService.getSystemService(TelephonyManager::class.java).subscriberId
        imsService.mainExecutor.execute {
            imsService.getSystemService(SubscriptionManager::class.java).addOnSubscriptionsChangedListener(
                imsService.mainExecutor, object : SubscriptionManager.OnSubscriptionsChangedListener() {
                    override fun onSubscriptionsChanged() {
                        val now = try {
                            imsService.getSystemService(TelephonyManager::class.java).subscriberId
                        } catch (t: Throwable) { null }
                        if (now.isNullOrEmpty() || now == imsi) return
                        Rlog.w(TAG, "Another SIM, restarting")
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }
                })
        }
        sipHandler.onSmsReceived = imsSms::onSmsReceived
        sipHandler.onSmsStatusReportReceived = imsSms::onSmsStatusReportReceived

        var callListener: ImsCallSessionListener? = null
        sipHandler.onIncomingCall = { handle: Object, from: String, extras: Map<String, String> -> 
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
            notifyIncomingCall(object: ImsCallSessionImplBase() {
                var mState = State.IDLE
                override fun getCallProfile(): ImsCallProfile {
                    return callProfile
                }
                override fun setListener(listener: ImsCallSessionListener) {
                    Rlog.d(TAG, "Setting CallListener to $listener")
                    callListener = listener
                }

                override fun getCallId(): String {
                    return extras["call-id"]!!
                }

                override fun getLocalCallProfile(): ImsCallProfile {
                    return callProfile
                }
                override fun getRemoteCallProfile(): ImsCallProfile {
                    return callProfile
                }
                override fun getProperty(name: String): String {
                    Rlog.d(TAG, "ImsCallSession.getProperty " + name)
                    return ""
                }

                override fun getState(): Int {
                    return mState
                }

                override fun start(callee: String, profile: ImsCallProfile) {
                    Rlog.d(TAG, "Starting call with $callee")
                }

                override fun accept(callType: Int, profile: ImsStreamMediaProfile) {
                    Rlog.d(TAG, "Accepting call with profile $profile")
                    sipHandler.acceptCall()
                    mState = State.ESTABLISHED
                    callListener?.callSessionInitiated(callProfile)
                }

                override fun deflect(deflectNumber: String?) {
                    Rlog.d(TAG, "Deflecting call to $deflectNumber")
                }

                override fun isInCall(): Boolean = mState == State.ESTABLISHED

                override fun sendDtmf(c: Char, result: Message?) {
                    sipHandler.startTone(c, true)
                    result?.replyTo?.send(result)
                }
                override fun startDtmf(c: Char) = sipHandler.startTone(c, false)
                override fun stopDtmf() = sipHandler.stopTone()
                override fun hold(profile: ImsStreamMediaProfile) {
                    callListener?.callSessionHoldFailed(ImsReasonInfo(ImsReasonInfo.CODE_UNSPECIFIED, 0, ""))
                }
                override fun resume(profile: ImsStreamMediaProfile) {
                    callListener?.callSessionResumeFailed(ImsReasonInfo(ImsReasonInfo.CODE_UNSPECIFIED, 0, ""))
                }

                override fun reject(reason: Int) {
                    sipHandler.rejectCall()
                    Rlog.d(TAG, "Rejecting call $reason")
                }

                override fun terminate(reason: Int) {
                    sipHandler.terminateCall()
                    Rlog.d(TAG, "Terminating call")
                }

            }, Bundle())
        }
        sipHandler.onCancelledCall = { param: Object, s: String, map: Map<String, String> ->
            Rlog.d(TAG, "Cancelling call")
            val statusCode = map["statusCode"]?.toInt() ?: -1
            if (statusCode >= 400) {
                val statusMessage = map["statusString"] ?: "Kikoo"
                callListener?.callSessionTerminated(ImsReasonInfo(ImsReasonInfo.CODE_NETWORK_REJECT, 0, statusMessage))
            } else {
                callListener?.callSessionTerminated(
                    ImsReasonInfo(
                        ImsReasonInfo.CODE_USER_TERMINATED_BY_REMOTE,
                        0,
                        "Kikoo"
                    )
                )
            }
        }

        imsService.getRegistration(slotId).onRegistering(REGISTRATION_TECH_LTE)
        sipHandler.getVolteNetwork()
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
