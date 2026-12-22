//SPDX-License-Identifier: GPL-2.0
package me.phh.sip

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.*
import android.net.*
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.telephony.AccessNetworkConstants
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.NetworkRegistrationInfo
import android.telephony.PhoneNumberUtils
import android.telephony.Rlog
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.telephony.ims.ImsReasonInfo
import kotlin.concurrent.thread
import me.phh.ims.Rnnoise
import java.io.*
import java.net.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private data class smsHeaders(
    val dest: String,
    val callId: String,
    val cseq: String,
    val ref: Byte
)

class SipHandler(val ctxt: Context) {
    companion object {
        private const val TAG = "PHH SipHandler"
    }

    val myHandler = Handler(HandlerThread("PhhMmTelFeature").apply { start() }.looper)
    val myExecutor = Executor { p0 -> myHandler.post(p0) }

    private val subscriptionManager: SubscriptionManager
    private val telephonyManager: TelephonyManager
    private val connectivityManager: ConnectivityManager
    private val ipSecManager: IpSecManager
    init {
        subscriptionManager = ctxt.getSystemService(SubscriptionManager::class.java)
        telephonyManager = ctxt.getSystemService(TelephonyManager::class.java)
        connectivityManager = ctxt.getSystemService(ConnectivityManager::class.java)
        ipSecManager = ctxt.getSystemService(IpSecManager::class.java)
    }

    @SuppressLint("MissingPermission")
    private val activeSubscription = subscriptionManager.activeSubscriptionInfoList[0]
    private val imei = telephonyManager.getDeviceId(activeSubscription.simSlotIndex)
    private val subId = activeSubscription.subscriptionId
    private val mcc = telephonyManager.simOperator.substring(0 until 3)
    private var mnc =
        telephonyManager.simOperator.substring(3).let { if (it.length == 2) "0$it" else it }
    private val imsi = telephonyManager.subscriberId

    /* Carrier specific settings
     */
    val isControlSocketUdp = when(mcc + mnc) {
        "450006" -> true // LG U+ can only do UDP
        "208010" -> true // 20810 can do TCP and UDP. use this for testing
        else -> false
    }
    val forceSmsc = when(mcc + mnc) {
        "450006" -> "821080010585" // LG U+
        else -> null
    }
    // Sess is more secure so default to it
    val requireNonsessAka = when(mcc + mnc) {
        "450006" -> true
        else -> false
    }

    //private val realm = "ims.mnc$mnc.mcc$mcc.3gppnetwork.org"
    private val realm = "ims.mnc$mnc.mcc$mcc.3gppnetwork.org"
    private val user = "$imsi@$realm"
    private fun initialAkaDigest() =
        """Digest username="$user",realm="$realm",nonce="",uri="sip:$realm",response="",algorithm=AKAv1-MD5"""
    private var akaDigest = initialAkaDigest()

    fun generateCallId(): SipHeadersMap {
        val callId = randomBytes(12).toHex()
        return mapOf("call-id" to listOf(callId))
    }
    private var registerCounter = 1
    private fun initialRegisterHeaders() =
        """
        From: <sip:$user>
        To: <sip:$user>
        """.toSipHeadersMap() + generateCallId()
    private var registerHeaders = initialRegisterHeaders()
    private var commonHeaders = "".toSipHeadersMap()
    private var contact = ""
    private var mySip = ""
    private var myTel = ""

    // too many lateinit, bad separation?
    lateinit private var localAddr: InetAddress
    lateinit private var pcscfAddr: InetAddress

    data class SipIpsecSettings(
        val clientSpiC: IpSecManager.SecurityParameterIndex,
        val clientSpiS: IpSecManager.SecurityParameterIndex,
        val serverSpiC: IpSecManager.SecurityParameterIndex? = null,
        val serverSpiS: IpSecManager.SecurityParameterIndex? = null
    )
    lateinit var ipsecSettings: SipIpsecSettings

    lateinit private var network: Network

    lateinit private var plainSocket: SipConnection
    lateinit private var socket: SipConnection
    lateinit private var serverSocket: SipConnectionTcpServer
    lateinit private var serverSocketUdp: SipConnectionUdpServer
    private var reliableSequenceCounter = 67

    private val cbLock = ReentrantLock()
    private var requestCallbacks: Map<SipMethod, ((SipRequest) -> Int)> = mapOf()
    private var responseCallbacks: Map<String, ((SipResponse) -> Boolean)> = mapOf()
    private var imsReady = false
    var imsReadyCallback: (() -> Unit)? = null
    var imsFailureCallback: (() -> Unit)? = null
    var onSmsReceived: ((Int, String, ByteArray) -> Unit)? = null
    var onSmsStatusReportReceived: ((Int, String, ByteArray) -> Unit)? = null
    var onIncomingCall: ((handle: Object, from: String, extras: Map<String, String>) -> Unit)? =
        null
    var onCancelledCall: ((handle: Object, from: String, extras: Map<String, String>) -> Unit)? =
        null
    private val smsLock = ReentrantLock()
    private var smsToken = 0
    private val smsHeadersMap = ConcurrentHashMap<Int, smsHeaders>()

    fun setRequestCallback(method: SipMethod, cb: (SipRequest) -> Int) {
        cbLock.withLock { requestCallbacks += (method to cb) }
    }
    fun setResponseCallback(callId: String, cb: (SipResponse) -> Boolean) {
        cbLock.withLock { responseCallbacks += (callId to cb) }
    }

    fun parseMessage(reader: SipReader, writer: OutputStream): Boolean {
        val msg =
            try {
                reader.parseMessage()
            } catch (e: SocketException) {
                Rlog.d(TAG, "Got exception $e")
                if ("$e" == "java.net.SocketException: Try again") {
                    // we sometimes seem to get EAGAIN
                    return true
                }
                throw e
            }
        Rlog.d(TAG, "RObject() message ${loggable(msg)}")
        if (msg is SipResponse) {
            return try {
                handleResponse(msg)
            } catch (t: Throwable) {
                // one odd answer must not cost us the connection
                Rlog.w(TAG, "Could not handle an answer", t)
                true
            }
        }
        if (msg !is SipRequest) {
            // invalid message, stop trying
            Rlog.d(TAG, "Got invalid message! Closing socket (except main)")
            return false
        }

        // an ACK is never answered
        if (msg.method == SipMethod.ACK) {
            try { handleAck(msg) } catch (t: Throwable) { Rlog.w(TAG, "Could not handle ACK", t) }
            return true
        }

        // stay awake until the framework has taken over
        requestWakeLock.acquire(10_000)

        // UDP answers are collected in a buffer: later ones have to use the main connection
        requestWriter.set(if (writer is ByteArrayOutputStream) null else writer)
        val requestCb = cbLock.withLock { requestCallbacks[msg.method] }
        var status = 200
        // XXX default requestCb = notification?
        if (requestCb != null) {
            status = try {
                requestCb(msg)
            } catch (t: Throwable) {
                Rlog.w(TAG, "Could not handle ${msg.method}", t)
                500
            }
        }
        if(status == 0) return true
        val reply =
            SipResponse(
                statusCode = status,
                statusString = if (status == 200) "OK" else if (status == 100) "Trying" else "ERROR",
                headersParam =
                    msg.headers.filter { (k, _) ->
                        k in listOf("cseq", "via", "from", "to", "call-id")
                    }
            )
        Rlog.d(TAG, "Replying back with $reply")
        synchronized(writer) { writer.write(reply.toByteArray()) }

        return true
    }

    private val requestWakeLock = ctxt.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PhhIms:request").apply { setReferenceCounted(false) }
    private val requestWriter = ThreadLocal<OutputStream?>()
    // connection of the incoming INVITE: its later answers go there too (RFC 3261 18.2.2)
    @Volatile private var inviteWriter: OutputStream? = null

    private fun respond(msg: SipResponse, writer: OutputStream? = inviteWriter) {
        if (writer != null) {
            try {
                Rlog.d(TAG, "Answering $msg")
                synchronized(writer) { writer.write(msg.toByteArray()) }
                return
            } catch (e: IOException) {
                Rlog.w(TAG, "Connection of the request is gone, using the main one: $e")
            }
        }
        send(msg)
    }

    fun handleResponse(response: SipResponse): Boolean {
        val callId = response.headers["call-id"]?.get(0)
        if (callId == null) {
            // message without call-id should never happen, close connection
            return false
        }
        val responseCb = cbLock.withLock { responseCallbacks[callId] }
        if (responseCb == null) {
            // nothing to do
            return true
        }

        if (responseCb(response)) {
            // remove callback if done
            cbLock.withLock { responseCallbacks -= callId }
        }
        return true
    }

    /** True when the IMS network is the Wi-Fi calling tunnel (Iwlan) and not a cellular bearer. */
    fun isOverIwlan(): Boolean {
        if (!this::network.isInitialized) return false
        val caps = connectivityManager.getNetworkCapabilities(network)
        if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return true
        val iface = connectivityManager.getLinkProperties(network)?.interfaceName ?: return false
        return !iface.startsWith("rmnet")
    }

    var abandonnedBecauseOfNoPcscf = false

    /* One session = one attempt to stay registered on the current IMS network. A new network, or the
     * IMS network moving between LTE and Wi-Fi, starts a new one; threads of older ones stop. */
    @Volatile private var sessionId = 0
    @Volatile private var connectedInterface: String? = null

    /** Threads of a persistent system app must not take it down with an uncaught exception. */
    private fun safeThread(body: () -> Unit) {
        thread {
            try { body() } catch (t: Throwable) { Rlog.w(TAG, "Thread failed", t) }
        }
    }

    private val connectLock = Any()

    private fun releaseConnection() {
        fun quietly(body: () -> Unit) { try { body() } catch (t: Throwable) { } }
        if (this::plainSocket.isInitialized) quietly { plainSocket.close() }
        if (this::socket.isInitialized) quietly { socket.close() }
        if (this::serverSocket.isInitialized) quietly { serverSocket.close() }
        if (this::serverSocketUdp.isInitialized) quietly { serverSocketUdp.close() }
        if (this::ipsecSettings.isInitialized) {
            quietly { ipsecSettings.clientSpiC.close() }
            quietly { ipsecSettings.clientSpiS.close() }
            quietly { ipsecSettings.serverSpiC?.close() }
            quietly { ipsecSettings.serverSpiS?.close() }
        }
    }

    @Synchronized
    private fun closeSession(): Int {
        sessionId++
        connectedInterface = null
        imsReady = false
        releaseConnection()
        return sessionId
    }

    private val sessionWakeLock = ctxt.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PhhIms:session").apply { setReferenceCounted(false) }

    private fun startSession(initialDelayMs: Long) {
        sessionWakeLock.acquire(120_000)
        val id = closeSession()
        thread {
            val done = try {
                Thread.sleep(initialDelayMs)
                // one at a time: an older attempt first has to notice that it is obsolete
                synchronized(connectLock) {
                    if (id != sessionId) return@thread
                    releaseConnection() // what an interrupted attempt left behind
                    akaDigest = initialAkaDigest()
                    registerHeaders = initialRegisterHeaders()
                    commonHeaders = "".toSipHeadersMap()
                    connect(id)
                }
            } catch (t: Throwable) {
                Rlog.w(TAG, "SIP connection failed", t)
                false
            }
            if (id != sessionId) return@thread
            if (done) {
                registeredAt = SystemClock.elapsedRealtime()
            } else {
                synchronized(this) {
                    if (id != sessionId) return@thread
                    pcscfAttempt++
                    releaseConnection()
                    retryLater()
                }
                imsFailureCallback?.invoke()
            }
            sessionWakeLock.release()
        }
    }

    /* Tried again with a growing delay, by alarm: threads do not run while the phone sleeps. */
    @Volatile private var retryDelay = 10L
    @Volatile private var registeredAt = 0L
    private fun retryLater() {
        if (registeredAt != 0L && SystemClock.elapsedRealtime() - registeredAt > 600_000) retryDelay = 10
        registeredAt = 0
        Rlog.d(TAG, "Not registered, next try in ${retryDelay}s")
        scheduleRenewal(retryDelay)
        retryDelay = minOf(retryDelay * 2, 1800L)
    }

    private fun callActive() = (outgoingActive || currentCall != null) && !callStopped.get()

    /** The network the call runs over is gone, and the call with it. */
    private fun dropCall() {
        if (!callActive()) return
        Rlog.w(TAG, "The network of the call is gone")
        callStopped.set(true)
        notifyCallEnded(ImsReasonInfo(ImsReasonInfo.CODE_NETWORK_DETACH, 0, ""))
    }

    /* The network drops the registration when it expires (2 hours at Free). Renew it in time with a
     * new session: the same +sip.instance replaces the old binding. Uses a wakeup alarm, as threads
     * do not run while the phone sleeps. */
    private val renewAction = "me.phh.ims.RENEW_REGISTRATION"
    private val alarmManager = ctxt.getSystemService(AlarmManager::class.java)
    @Volatile private var renewSession = -1
    init {
        ctxt.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (renewSession != sessionId) return
                if (imsReady && callActive()) {
                    Rlog.d(TAG, "In a call, renewing the registration later")
                    scheduleRenewal(60)
                    return
                }
                Rlog.d(TAG, "Renewing the registration")
                startSession(0)
            }
        }, IntentFilter(renewAction), "android.permission.MODIFY_PHONE_STATE", myHandler)
    }

    private fun scheduleRenewal(seconds: Long) {
        renewSession = sessionId
        val intent = PendingIntent.getBroadcast(ctxt, 0,
            Intent(renewAction).setPackage(ctxt.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        alarmManager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + seconds * 1000, intent)
    }

    /** Lifetime granted in a REGISTER answer, in seconds. */
    private fun grantedExpiry(response: SipResponse): Long =
        response.headers["contact"]
            ?.firstOrNull { it.contains("]:${serverSocket.localPort}") || it.contains(":${serverSocket.localPort};") }
            ?.let { Regex(";expires=\"?([0-9]+)").find(it)?.groupValues?.get(1)?.toLongOrNull() }
            ?: response.headers["expires"]?.getOrNull(0)?.trim()?.toLongOrNull()
            ?: 3600L

    private fun onSessionBroken(id: Int) {
        if (id != sessionId) return
        Rlog.w(TAG, "SIP connection lost, registering again")
        imsFailureCallback?.invoke()
        closeSession()
        retryLater()
    }

    /** Registration state (RFC 3680): the network may end the registration before it expires. */
    private fun handleNotify(request: SipRequest, id: Int): Int {
        val states = Regex("<(?:\\w+:)?registration\\s[^>]*?\\bstate=\"(\\w+)\"")
            .findAll(request.body.toString(Charsets.UTF_8)).map { it.groupValues[1] }.toList()
        Rlog.d(TAG, "Registration state from the network: $states")
        if (states.isNotEmpty() && states.all { it == "terminated" }) safeThread {
            Thread.sleep(1000) // answer first
            onSessionBroken(id)
        }
        return 200
    }

    /* On LTE the modem of this phone does not tell the P-CSCF address, while the Wi-Fi calling tunnel
     * does. Remember it per operator and try the same one on LTE. */
    private val pcscfStore = ctxt.createDeviceProtectedStorageContext()
        .getSharedPreferences("pcscf", Context.MODE_PRIVATE)
    private fun rememberPcscfs(addresses: List<InetAddress>) {
        val value = addresses.joinToString(",") { it.hostAddress }
        if (pcscfStore.getString(mcc + mnc, null) != value)
            pcscfStore.edit().putString(mcc + mnc, value).apply()
    }
    private fun rememberedPcscfs(): List<InetAddress> =
        pcscfStore.getString(mcc + mnc, null)?.split(",")?.filter { it.isNotEmpty() }
            ?.map { InetAddress.getByName(it) } ?: emptyList()
    // moves on to the next address after a failure
    @Volatile private var pcscfAttempt = 0

    @SuppressLint("MissingPermission")
    private fun accessNetworkInfo(): String {
        if (isOverIwlan()) return "IEEE-802.11;i-wlan-node-id=000000000000"
        val cell = try {
            telephonyManager.allCellInfo?.firstOrNull { it is CellInfoLte && it.isRegistered } as CellInfoLte?
        } catch (t: Throwable) { null }
        val id = cell?.cellIdentity ?: return "3GPP-E-UTRAN-FDD"
        return "3GPP-E-UTRAN-FDD;utran-cell-id-3gpp=" + id.mccString + id.mncString +
            String.format("%04x%07x", id.tac, id.ci)
    }

    /** Returns false when it should be tried again later. */
    private fun connect(id: Int): Boolean {
        abandonnedBecauseOfNoPcscf = false
        Rlog.d(TAG, "Trying to connect to SIP server")
        val lp = connectivityManager.getLinkProperties(network)
        Rlog.d(TAG, "Got link properties $lp")
        val pcscfs = (lp!!.javaClass.getMethod("getPcscfServers").invoke(lp) as List<*>).sortedBy { if(it is Inet6Address) 0 else 1 }
        val pcscf = if (pcscfs.isNotEmpty()) {
            pcscfs[pcscfAttempt % pcscfs.size] as InetAddress
        } else {
            // The RIL reports no P-CSCF: try the SIM (ISIM), the telephony service, then DNS
            // on the IMS network
            val other = mutableListOf<String>()
            try { telephonyManager.isimPcscf?.let { other += it } } catch (t: Throwable) { Rlog.d(TAG, "isimPcscf: $t") }
            try { telephonyManager.getPcscfAddress("ims")?.let { other += it } } catch (t: Throwable) { Rlog.d(TAG, "getPcscfAddress: $t") }
            Rlog.d(TAG, "P-CSCF from ISIM / telephony: $other")
            val fromOther = other.filter { it.isNotBlank() }.flatMap { name ->
                try { network.getAllByName(name.trim()).toList() } catch (t: Throwable) { emptyList<InetAddress>() }
            }.sortedBy { if(it is Inet6Address) 0 else 1 }.firstOrNull()
            if (fromOther != null) {
                Rlog.d(TAG, "Using P-CSCF $fromOther")
                fromOther
            } else {
            val domain = "mnc${mnc}.mcc${mcc}"
            val names = listOf(
                "pcscf.ims.$domain.3gppnetwork.org",
                "ims.$domain.3gppnetwork.org",
                "pcscf.ims.$domain.pub.3gppnetwork.org",
                "ims.$domain.pub.3gppnetwork.org")
            val resolved = names.flatMap { name ->
                try {
                    network.getAllByName(name).toList().also { Rlog.d(TAG, "Resolved $name to $it") }
                } catch (t: Throwable) {
                    Rlog.d(TAG, "Cannot resolve $name: ${t.message}")
                    emptyList<InetAddress>()
                }
            }
            val remembered = rememberedPcscfs()
            val found = resolved.sortedBy { if(it is Inet6Address) 0 else 1 }.firstOrNull()
                ?: remembered.getOrNull(pcscfAttempt % maxOf(1, remembered.size))
                    ?.also { Rlog.d(TAG, "Using P-CSCF $it, known from Wi-Fi calling") }
            if (found == null) {
                Rlog.w(TAG, "No P-CSCF found, aborting")
                // tried again when the link properties change
                abandonnedBecauseOfNoPcscf = true
                imsFailureCallback?.invoke()
                return true
            }
            found
            }
        }

        // same address family as the server
        localAddr = lp.linkAddresses.map { it.address }.filter { !it.isLinkLocalAddress }
            .sortedBy { if ((it is Inet6Address) == (pcscf is Inet6Address)) 0 else 1 }.first()
        pcscfAddr = pcscf
        connectedInterface = lp.interfaceName

        Rlog.w(TAG, "Connecting with address $localAddr to $pcscfAddr")

        val clientSpiC = ipSecManager.allocateSecurityParameterIndex(localAddr)
        val clientSpiS = ipSecManager.allocateSecurityParameterIndex(localAddr, clientSpiC.spi + 1)
        ipsecSettings = SipIpsecSettings(
            clientSpiS = clientSpiS,
            clientSpiC = clientSpiC)

        plainSocket = if (isControlSocketUdp)
            SipConnectionUdp(network, pcscfAddr, localAddr)
        else
            SipConnectionTcp(network, pcscfAddr, localAddr)
        (plainSocket as? SipConnectionTcp)?.socket?.soTimeout = 20_000
        plainSocket.connect(5060)
        socket = if(plainSocket is SipConnectionTcp)
                SipConnectionTcp(network, pcscfAddr, plainSocket.gLocalAddr())
            else
                SipConnectionUdp(network, pcscfAddr, plainSocket.gLocalAddr())
        serverSocket =
            SipConnectionTcpServer(network, pcscfAddr, plainSocket.gLocalAddr(), socket.gLocalPort() + 1)
        serverSocketUdp =
            SipConnectionUdpServer(network, pcscfAddr, plainSocket.gLocalAddr(), socket.gLocalPort() + 1)

        if (id != sessionId) return true
        Rlog.d(TAG, "Src port is ${socket.gLocalPort()}, TCP server port is ${serverSocket.localPort}, UDP server port is ${serverSocketUdp.localPort}")
        updateCommonHeaders(plainSocket)
        register(plainSocket.gWriter())
        val plainRegReply =
            if (plainSocket is SipConnectionTcp) {
                plainSocket.gReader().parseMessage()
            } else {
                // In some IMS servers, in UDP send mode, message might come back to plainSocket or to serverSocketUdp
                if (select(listOf(serverSocketUdp.getChannel(), plainSocket.getChannel())) == 0)
                    serverSocketUdp.gReader().parseMessage()
                else
                    plainSocket.gReader().parseMessage()

            }
        Rlog.d(TAG, "Received $plainRegReply")
        plainSocket.close()
        if (plainRegReply !is SipResponse || plainRegReply.statusCode != 401) {
            Rlog.w(TAG, "Didn't get expected response from initial register, aborting")
            return false
        }

        val (wwwAuthenticateType, wwwAuthenticateParams) =
            plainRegReply.headers["www-authenticate"]!![0].getAuthValues()
        require(wwwAuthenticateType == "Digest")
        val nonceB64 = wwwAuthenticateParams["nonce"]!!

        Rlog.d(TAG, "Requesting AKA challenge")
        val akaResult = sipAkaChallenge(telephonyManager, nonceB64)
        akaDigest =
            if(requireNonsessAka)
                SipAkaDigest(
                    user = user,
                    realm = realm,
                    uri = "sip:$realm",
                    nonceB64 = nonceB64,
                    opaque = wwwAuthenticateParams["opaque"],
                    akaResult = akaResult
                )
                .toString()
            else
            SipAkaDigestSess(
                    user = user,
                    realm = realm,
                    uri = "sip:$realm",
                    nonceB64 = nonceB64,
                    opaque = wwwAuthenticateParams["opaque"],
                    akaResult = akaResult
                )
                .toString()

        var portS = 5060
        // Check if there is a security-server header in the reply
        if(plainRegReply.headers.containsKey("security-server")) {
            val securityServer = plainRegReply.headers["security-server"]!!
            commonHeaders += ("security-verify" to securityServer)
            registerHeaders += ("security-verify" to securityServer)
            val supported_alg = listOf("hmac-sha-1-96", "hmac-md5-96")
            val supported_ealg = listOf("aes-cbc", "null")
            val (securityServerType, securityServerParams) =
                securityServer
                    .map { it.getParams() }
                    .filter {
                        val thisEAlg = it.component2()["ealg"] ?: "null"
                        supported_ealg.contains(thisEAlg)
                    }
                    .filter { supported_alg.contains(it.component2()["alg"]) }
                    .sortedByDescending { it.component2()["q"]?.toFloat() ?: 0.toFloat() }[0]
            require(securityServerType == "ipsec-3gpp")

            portS = securityServerParams["port-s"]!!.toInt()
            // spi string is 32 bit unsigned, but ipSecManager wants an int...
            val spiS = securityServerParams["spi-s"]!!.toUInt().toInt()
            val serverSpiS = ipSecManager.allocateSecurityParameterIndex(pcscfAddr, spiS)

            val spiC = securityServerParams["spi-c"]!!.toUInt().toInt()
            val serverSpiC = ipSecManager.allocateSecurityParameterIndex(pcscfAddr, spiC)

            ipsecSettings = SipIpsecSettings(
                clientSpiS = clientSpiS,
                clientSpiC = clientSpiC,
                serverSpiC = serverSpiC,
                serverSpiS = serverSpiS)

            val ealg = securityServerParams["ealg"] ?: "null"
            val (alg, hmac_key) = if (securityServerParams["alg"] == "hmac-sha-1-96") {
                // sha-1-96 mac key must be 160 bits, pad ik
                IpSecAlgorithm.AUTH_HMAC_SHA1 to akaResult.ik + ByteArray(4)
            } else {
                IpSecAlgorithm.AUTH_HMAC_MD5 to akaResult.ik
            }
            val ipSecBuilder =
                IpSecTransform.Builder(ctxt)
                    .setAuthentication(IpSecAlgorithm(alg, hmac_key, 96))
                    .also {
                        if (ealg == "aes-cbc") {
                            it.setEncryption(IpSecAlgorithm(IpSecAlgorithm.CRYPT_AES_CBC, akaResult.ck))
                        }
                    }

            val serverInTransform = ipSecBuilder.buildTransportModeTransform(pcscfAddr, clientSpiS)
            val serverOutTransform = ipSecBuilder.buildTransportModeTransform(localAddr, serverSpiC)
            socket.enableIpsec(ipSecBuilder, ipSecManager, clientSpiC, serverSpiS)
            serverSocket.enableIpsec(ipSecManager, serverInTransform, serverOutTransform)
            serverSocketUdp.enableIpsec(ipSecManager, serverInTransform, serverOutTransform)
        }
        (socket as? SipConnectionTcp)?.socket?.soTimeout = 20_000
        socket.connect(portS)
        updateCommonHeaders(socket)
        register()
        val regReply = (
            if (socket is SipConnectionTcp) socket.gReader()
            else if (socket is SipConnectionUdp) serverSocketUdp.gReader()
            else socket.gReader()
        ).parseMessage()!!
        Rlog.d(TAG, "Received $regReply")

        if (regReply !is SipResponse || regReply.statusCode != 200) {
            Rlog.w(TAG, "Could not connect, aborting SIP")
            return false
        }

        (socket as? SipConnectionTcp)?.socket?.soTimeout = 0
        if (id != sessionId) return true
        if (isOverIwlan() && pcscfs.isNotEmpty()) rememberPcscfs(pcscfs.map { it as InetAddress })

        setResponseCallback(registerHeaders["call-id"]!![0], ::registerCallback)
        setRequestCallback(SipMethod.MESSAGE, ::handleSms)
        setRequestCallback(SipMethod.INVITE, ::handleCall)
        setRequestCallback(SipMethod.PRACK, ::handlePrack)
        setRequestCallback(SipMethod.CANCEL, ::handleCancel)
        setRequestCallback(SipMethod.BYE, ::handleCancel)
        setRequestCallback(SipMethod.UPDATE, ::handleUpdate)
        setRequestCallback(SipMethod.REFER) { _ -> 501 }
        setRequestCallback(SipMethod.NOTIFY) { handleNotify(it, id) }
        handleResponse(regReply)

        // two ways we'll get incoming messages:
        // - reply to normal socket (just read forever)
        // - connection to server socket
        // start both in threads as we're only called here from network
        // callback from which it's better to return
        val socket = this.socket
        val serverSocket = this.serverSocket
        val serverSocketUdp = this.serverSocketUdp
        thread {
            try {
                var invalid = 0
                while (invalid < 5) {
                    // end of stream also shows up as invalid messages
                    if (parseMessage(socket.gReader(), socket.gWriter())) invalid = 0 else invalid++
                }
            } catch(t: Throwable) {
                Rlog.d(TAG, "Got exception in main/control socket", t)
            }
            socket.close()
            onSessionBroken(id)
        }
        thread {
            try {
                while (true) {
                    // XXX catch and reconnect on 'java.net.SocketException: Socket closed' ?
                    val client = serverSocket.serverSocket.accept()
                    // own thread: a broken connection must not stop us from accepting the next one
                    safeThread {
                        client.use {
                            val reader = it.getInputStream().sipReader()
                            val writer = it.getOutputStream()
                            while (parseMessage(reader, writer)) { }
                        }
                    }
                }
            } catch(t: Throwable) {
                Rlog.d(TAG, "Got exception in TCP server socket", t)
            }
        }
        thread {
            try {
                val bufferIn = ByteArray(128 * 1024)
                val dgramPacketIn = DatagramPacket(bufferIn, bufferIn.size)
                val writer = ByteArrayOutputStream()
                while (true) {
                    dgramPacketIn.length = bufferIn.size
                    serverSocketUdp.socket.receive(dgramPacketIn)
                    Rlog.d(TAG, "Received dgram packet")
                    val baIs = ByteArrayInputStream(dgramPacketIn.data, dgramPacketIn.offset, dgramPacketIn.length)
                    val reader = baIs.sipReader()
                    while (parseMessage(reader, writer)) { }
                    val writerOut = writer.toByteArray()
                    val dgramPacketOut = DatagramPacket(writerOut, writerOut.size, dgramPacketIn.address, dgramPacketIn.port)
                    serverSocketUdp.socket.send(dgramPacketOut)
                    writer.reset()
                }
            } catch(t: Throwable) {
                Rlog.d(TAG, "Got exception in UDP server socket", t)
            }
        }
        return true
    }

    fun getVolteNetwork() {
        // LTE or the Wi-Fi calling tunnel: telephony picks the transport
        Rlog.d(TAG, "Requesting IMS network")
        connectivityManager.requestNetwork(NetworkRequest.Builder()
            //.addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            //.addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            //.setNetworkSpecifier(subId.toString())
            .addCapability(NetworkCapabilities.NET_CAPABILITY_IMS)
            //.addCapability(NetworkCapabilities.NET_CAPABILITY_MMTEL)
            .build(),
            object : ConnectivityManager.NetworkCallback() {
                override fun onUnavailable() {
                    Rlog.d(TAG, "IMS network unavailable")
                }

                override fun onLost(network: Network) {
                    Rlog.d(TAG, "IMS network lost")
                    if (this@SipHandler::network.isInitialized && network == this@SipHandler.network) {
                        dropCall()
                        closeSession()
                        imsFailureCallback?.invoke()
                    }
                }

                override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                    Rlog.d(TAG, "IMS network blocked status changed $blocked")
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities
                ) {
                    Rlog.d(TAG, "IMS network capabilities changed $networkCapabilities")
                }

                override fun onLosing(network: Network, maxMsToLive: Int) {
                    Rlog.d(TAG, "IMS network losing")
                }

                override fun onLinkPropertiesChanged(
                    _network: Network,
                    linkProperties: LinkProperties
                ) {
                    Rlog.d(TAG, "IMS network link properties changed $linkProperties")
                    val pcscfs = linkProperties!!.javaClass.getMethod("getPcscfServers").invoke(linkProperties) as List<*>
                    Rlog.d(TAG, "Got pcscfs $pcscfs")
                    val previous = connectedInterface
                    if(pcscfs.isNotEmpty() && abandonnedBecauseOfNoPcscf) {
                        abandonnedBecauseOfNoPcscf = false
                        startSession(0)
                    } else if (previous != null && previous != linkProperties.interfaceName) {
                        Rlog.d(TAG, "IMS network moved from $previous to ${linkProperties.interfaceName}")
                        dropCall()
                        retryDelay = 10
                        pcscfAttempt = 0
                        startSession(1000)
                    }
                }

                override fun onAvailable(_network: Network) {
                    Rlog.d(TAG, "Got IMS network.")
                    network = _network
                    retryDelay = 10
                    pcscfAttempt = 0
                    startSession(4000)
                }
            }
        )
    }

    fun updateCommonHeaders(socket: SipConnection) {
        // Note: we are giving serverSocket (TCP) port, but TCP and UDP servers use the same port
        val local = if(socket.gLocalAddr() is Inet6Address)
            "[${socket.gLocalAddr().hostAddress}]:${serverSocket.localPort}"
        else
            "${socket.gLocalAddr().hostAddress}:${serverSocket.localPort}"

        val sipInstance = "<urn:gsma:imei:${imei.substring(0,8)}-${imei.substring(8,14)}-0>"
        val transport = if (socket is SipConnectionTcp) "tcp" else "udp"
        contact =
            """<sip:$imsi@$local;transport=$transport>;expires=600000;+sip.instance="$sipInstance";+g.3gpp.icsi-ref="urn%3Aurn-7%3A3gpp-service.ims.icsi.mmtel";+g.3gpp.smsip;audio"""
        val newHeaders =
            (if(socket is SipConnectionTcp) {
                """
                Via: SIP/2.0/TCP $local;rport
                """
            } else {
                """
                Via: SIP/2.0/UDP $local;rport
                """
            }).toSipHeadersMap()
        registerHeaders += newHeaders
        commonHeaders += newHeaders
    }

    @SuppressLint("MissingPermission")
    fun register(_writer: OutputStream? = null) {
        val tm = ctxt.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        // periodic re-register before the IMS network ever came up
        if (_writer == null && !this::socket.isInitialized) return

        val cellInfoList = tm.getAllCellInfo() ?: emptyList<android.telephony.CellInfo>()
        for(cell in cellInfoList) {
            if(cell is CellInfoLte) {
                val cellIdentity = cell.cellIdentity
                val cellSignalStrength = cell.cellSignalStrength
                Rlog.d(TAG, "LTE cell: ${cellIdentity.ci}, ${cellIdentity.pci}, ${cellIdentity.tac}, ${cellIdentity.mcc}, ${cellIdentity.mnc}, ${cellSignalStrength.dbm}")
            } else if(cell is CellInfoNr) {
                val cellIdentity = cell.cellIdentity
                val cellSignalStrength = cell.cellSignalStrength
                Rlog.d(TAG, "NR cell: ${cellIdentity.operatorAlphaLong}, ${cellIdentity.operatorAlphaShort}, ${cellIdentity}")
            } else if(cell is CellInfoWcdma) {
                val cellIdentity = cell.cellIdentity
                val cellSignalStrength = cell.cellSignalStrength
                Rlog.d(TAG, "WCDMA cell: ${cellIdentity.cid}, ${cellIdentity.lac}, ${cellIdentity.mcc}, ${cellIdentity.mnc}, ${cellSignalStrength.dbm}")
            } else if(cell is CellInfoGsm) {
                val cellIdentity = cell.cellIdentity
                val cellSignalStrength = cell.cellSignalStrength
                Rlog.d(TAG, "GSM cell: ${cellIdentity.cid}, ${cellIdentity.lac}, ${cellIdentity.mcc}, ${cellIdentity.mnc}, ${cellSignalStrength.dbm}")
            }
        }

        // XXX samsung rom apparently regenerates local SPIC/SPIS every register,
        // this doesn't affect current connections but possibly affects new incoming
        // connections ? Just keep it constant for now
        // XXX samsung doesn't increment cnonce but it would be better to avoid replays?
        // well that'd only matter if the server refused replays, so keep as is.
        // XXX timeout/retry? notification on fail? receive on thread?

        val writer = _writer ?: socket.gWriter()

        fun secClient(alg: String, ealg: String) =
            "ipsec-3gpp;prot=esp;mod=trans;spi-c=${ipsecSettings.clientSpiC.spi};spi-s=${ipsecSettings.clientSpiS.spi};port-c=${socket.gLocalPort()};port-s=${serverSocket.localPort};ealg=${ealg};alg=${alg}"

        val algs = listOf("hmac-sha-1-96", "hmac-md5-96")
        val ealgs = listOf("null", "aes-cbc")
        val secClients = algs.flatMap { alg -> ealgs.map { ealg -> secClient(alg, ealg) }}
        val secClientLine =
            "Security-Client: ${secClients.joinToString(", ")}"

                    //P-Access-Network-Info: 3GPP-E-UTRAN-FDD;utran-cell-id-3gpp=216302ee2003a107
        val msg =
            SipRequest(
                SipMethod.REGISTER,
                "sip:$realm",
                //"sip:lte-lguplus.co.kr",
                registerHeaders +
                    """
                    Expires: 600000
                    Cseq: $registerCounter REGISTER
                    Contact: $contact
                    Supported: path, gruu, sec-agree
                    Allow: INVITE, ACK, CANCEL, BYE, UPDATE, REFER, NOTIFY, MESSAGE, PRACK, OPTIONS
                    Authorization: $akaDigest
                    Require: sec-agree
                    Proxy-Require: sec-agree
                    $secClientLine
                    """.toSipHeadersMap()
            ) // route present on all calls except this
        Rlog.d(TAG, "Sending $msg")
        synchronized(writer) { writer.write(msg.toByteArray()) }
        registerCounter += 1
    }

    fun registerCallback(response: SipResponse): Boolean {
        // once we get there all register must be successful
        // on failure just abort thread, ims will restart
        require(response.statusCode == 200)

        val r =  Regex("lr;[^>]*")
        val route =
            (response.headers.getOrDefault("service-route", emptyList()) +
                    response.headers.getOrDefault("path", emptyList()))
                .toSet() // remove duplicates
                .toList()
                .map {
                    r.replace(it, "lr")
                }

        val associatedUri =
            response.headers["p-associated-uri"]!!
                .flatMap { it.split(",") }
                .map { it.trimStart('<').trimEnd('>').split(':') }
        val preSip = associatedUri.first { it[0] == "sip" }[1]

        mySip = "sip:" + preSip
        myTel = associatedUri.firstOrNull { it[0] == "tel" }?.get(1) ?: preSip.split("@")[0]
        commonHeaders +=
            mapOf(
                "route" to route,
                "from" to listOf("<$mySip>"),
                "to" to listOf("<$mySip>")
            )

        val expiry = grantedExpiry(response)
        // Halfway, or 40 minutes before the end: the renewal waits for a call to end, and a long call
        // must not outlive the registration
        val renewIn = maxOf(60L, if (expiry > 4800) expiry - 2400 else expiry / 2)
        Rlog.d(TAG, "Registered for ${expiry}s, renewing in ${renewIn}s")
        scheduleRenewal(renewIn)

        subscribe()
        // always keep callback
        return false
    }

    fun subscribe() {
        val local =
            if(socket.gLocalAddr() is Inet6Address)
                "[${socket.gLocalAddr().hostAddress}]:${serverSocket.localPort}"
            else
                "${socket.gLocalAddr().hostAddress}:${serverSocket.localPort}"
        val sipInstance = "<urn:gsma:imei:${imei.substring(0,8)}-${imei.substring(8,14)}-0>"
        val transport = if (socket is SipConnectionTcp) "tcp" else "udp"
        val contactTel =
            """<sip:$myTel@$local;transport=$transport>;expires=600000;+sip.instance="$sipInstance";+g.3gpp.icsi-ref="urn%3Aurn-7%3A3gpp-service.ims.icsi.mmtel";+g.3gpp.smsip;audio"""
        val msg =
            SipRequest(
                SipMethod.SUBSCRIBE,
                "$mySip",
                commonHeaders +
                    """
                    Contact: $contactTel
                    P-Preferred-Identity: <$mySip>
                    Event: reg
                    Expires: 600000
                    Supported: sec-agree
                    Require: sec-agree
                    Proxy-Require: sec-agree
                    Allow: INVITE, ACK, CANCEL, BYE, UPDATE, REFER, NOTIFY, INFO, MESSAGE, PRACK, OPTIONS
                    Accept: application/reginfo+xml
                    P-Access-Network-Info: ${accessNetworkInfo()}
                    """.toSipHeadersMap()
            )
        if (!imsReady) {
            setResponseCallback(msg.headers["call-id"]!![0], ::subscribeCallback)
        }
        Rlog.d(TAG, "Sending $msg")
        synchronized(socket.gWriter()) { socket.gWriter().write(msg.toByteArray()) }
    }

    fun subscribeCallback(response: SipResponse): Boolean {
        /*if (response.statusCode != 200) {
            imsFailureCallback?.invoke()
            return true
        }*/
        imsReadyCallback?.invoke()
        imsReady = true
        return true
    }

    fun waitPrack(v: Int) {
        synchronized(prAckWaitLock) {
            // no answer for 32 s: the caller is gone (RFC 3262)
            var tries = 32
            while (prAckWait.contains(v) && !callStopped.get() && tries-- > 0) {
                prAckWaitLock.wait(1000)
            }
            prAckWait.remove(v)
        }
    }

    fun handlePrack(request: SipRequest): Int {
        Rlog.d(TAG, "Received PRACK for ${request.headers["rack"]!![0]}")
        synchronized(prAckWaitLock) {
            val id = request.headers["rack"]!![0].split(" ")[0].toInt()
            prAckWait.remove(id)
            prAckWaitLock.notifyAll()
        }
        return 200
    }

    /** Our side of the session, for every answer after the first one. */
    private fun localSdp(call: Call, qos: List<String> = emptyList(), direction: String = "sendrecv"): ByteArray {
        val ip = call.rtpSocket.localAddress.let { if (it.isAnyLocalAddress) socket.gLocalAddr() else it }
        val ipType = if (ip is Inet6Address) "IP6" else "IP4"
        val tracks = listOf(call.amrTrack, call.dtmfTrack).filter { it >= 0 }.sorted()
        val lines = mutableListOf(
            "v=0",
            "o=- 1 ${call.sdpVersion} IN $ipType ${ip.hostAddress}",
            "s=phh voice call",
            "c=IN $ipType ${ip.hostAddress}",
            "t=0 0",
            "m=audio ${call.rtpSocket.localPort} RTP/AVP ${tracks.joinToString(" ")}",
            "b=AS:38",
            "b=RS:0",
            "b=RR:0",
            "a=rtpmap:${call.amrTrack} AMR/8000/1",
            "a=${call.amrTrackDesc}")
        if (call.dtmfTrack >= 0) {
            lines += "a=rtpmap:${call.dtmfTrack} telephone-event/8000"
            lines += "a=${call.dtmfTrackDesc}"
        }
        lines += "a=ptime:20"
        lines += "a=maxptime:240"
        lines += qos
        lines += "a=$direction"
        return (lines.joinToString("\r\n") + "\r\n").toByteArray()
    }

    private fun sdpLines(body: ByteArray) =
        body.toString(Charsets.UTF_8).split("[\r\n]+".toRegex()).filter { it.isNotEmpty() }

    /** The other side holds the call with sendonly or inactive: the answer has to mirror that (RFC 3264). */
    private fun answerDirection(offer: List<String>): String =
        when (offer.lastOrNull { it in listOf("a=sendrecv", "a=sendonly", "a=recvonly", "a=inactive") }) {
            "a=sendonly" -> "recvonly"
            "a=recvonly" -> "sendonly"
            "a=inactive" -> "inactive"
            else -> "sendrecv"
        }

    /** Preconditions as we answer them: we have nothing to reserve, so our side is always ready. */
    private fun qosAnswer(offer: List<String>): List<String> {
        val current = offer.firstOrNull { it.startsWith("a=curr:qos local") } ?: return emptyList()
        val ready = current.contains("sendrecv")
        return listOf(
            "a=curr:qos local sendrecv",
            "a=curr:qos remote " + (if (ready) "sendrecv" else "none"),
            "a=des:qos mandatory local sendrecv",
            "a=des:qos mandatory remote sendrecv") +
            // ask to be told when the caller is ready
            (if (ready) emptyList() else listOf("a=conf:qos remote sendrecv"))
    }

    private fun callContact(): String {
        val address = socket.gLocalAddr().let { if (it is Inet6Address) "[${it.hostAddress}]" else it.hostAddress }
        val transport = if (socket is SipConnectionTcp) "tcp" else "udp"
        val sipInstance = "<urn:gsma:imei:${imei.substring(0, 8)}-${imei.substring(8, 14)}-0>"
        return """<sip:$myTel@$address:${serverSocket.localPort};transport=$transport>;+sip.instance="$sipInstance";+g.3gpp.icsi-ref="urn%3Aurn-7%3A3gpp-service.ims.icsi.mmtel";+g.3gpp.smsip;audio"""
    }

    private fun isSdp(msg: SipMessage) =
        msg.headers["content-type"]?.getOrNull(0)?.startsWith("application/sdp") == true

    /** UPDATE or repeated INVITE inside our call: new media address, or only a sign of life. */
    private fun answerInDialog(request: SipRequest): Int {
        var call = currentCall ?: return 481
        if (callStopped.get() || call.callHeaders["call-id"]?.get(0) != request.headers["call-id"]?.get(0)) return 481

        val offer = if (isSdp(request)) sdpLines(request.body) else emptyList()
        if (offer.isNotEmpty()) {
            val address = offer.firstOrNull { it.startsWith("c=") }?.split(" ")?.getOrNull(2)
            val port = offer.firstOrNull { it.startsWith("m=audio") }?.split(" ")?.getOrNull(1)?.toIntOrNull()
            call = call.copy(
                // 0.0.0.0 is the old way to hold a call
                rtpRemoteAddr = address?.let { InetAddress.getByName(it) }?.takeIf { !it.isAnyLocalAddress }
                    ?: call.rtpRemoteAddr,
                rtpRemotePort = port?.takeIf { it > 0 } ?: call.rtpRemotePort,
                sdpVersion = call.sdpVersion + 1)
            currentCall = call
        }
        val qos = qosAnswer(offer)
        val withSdp = offer.isNotEmpty() || request.method == SipMethod.INVITE

        // call timer: the side that refreshes now goes on doing so
        val expires = request.headers["session-expires"]
        val require = listOfNotNull(
            if (qos.isNotEmpty()) "precondition" else null,
            if (expires != null) "timer" else null)
        respond(SipResponse(
            statusCode = 200,
            statusString = "OK",
            headersParam =
                request.headers.filter { (k, _) -> k in listOf("cseq", "via", "from", "to", "call-id", "record-route") } +
                    mapOf("contact" to listOf(callContact()), "supported" to listOf("100rel", "replaces", "timer")) +
                    (if (withSdp) mapOf("content-type" to listOf("application/sdp")) else emptyMap()) +
                    (if (expires != null) mapOf("session-expires" to expires) else emptyMap()) +
                    (if (require.isNotEmpty()) mapOf("require" to listOf(require.joinToString(", "))) else emptyMap()),
            body = if (withSdp) localSdp(call, qos, answerDirection(offer)) else ByteArray(0)
        ), requestWriter.get())

        // the caller has its side ready now
        if (!call.outgoing && qos.none { it == "a=curr:qos remote none" }) sendRinging(call)
        return 0
    }

    fun handleUpdate(request: SipRequest): Int = answerInDialog(request)

    private val ringingSent = AtomicBoolean(false)
    private fun sendRinging(call: Call) {
        if (callStarted.get() || callStopped.get() || !ringingSent.compareAndSet(false, true)) return
        val reliable = if (call.ringReliably)
            mapOf("require" to listOf("100rel"), "rseq" to listOf("${reliableSequenceCounter++}")) else emptyMap()
        respond(SipResponse(
            statusCode = 180,
            statusString = "Ringing",
            headersParam = call.callHeaders + reliable))
    }

    /* Outgoing call state, reported to the call session */
    var onOutgoingRinging: ((earlyMedia: Boolean) -> Unit)? = null
    var onOutgoingStarted: (() -> Unit)? = null
    var onOutgoingEnded: ((ImsReasonInfo) -> Unit)? = null
    @Volatile private var outgoingActive = false
    @Volatile private var outgoingInvite: SipRequest? = null
    // where in-dialog requests (ACK, BYE) go: the peer's Contact and the recorded route
    @Volatile private var remoteTarget: String? = null
    @Volatile private var dialogRoute: List<String>? = null
    private val mediaStarted = AtomicBoolean(false)

    private fun startMedia() {
        if (!mediaStarted.compareAndSet(false, true)) return
        callDecodeThread()
        callEncodeThread()
    }

    @Volatile private var callSerial = 0
    private fun callOver(serial: Int) = serial != callSerial || callStopped.get()
    @Volatile private var lastRtpSocket: DatagramSocket? = null

    private fun resetCall(outgoing: Boolean) {
        callSerial++
        lastRtpSocket?.close()
        callStopped.set(false)
        callStarted.set(false)
        mediaStarted.set(false)
        ringingSent.set(false)
        tones.clear()
        inviteWriter = null
        outgoingActive = outgoing
        outgoingInvite = null
        remoteTarget = null
        dialogRoute = null
        currentCall = null
    }

    private fun notifyCallEnded(reason: ImsReasonInfo, extras: Map<String, String> = emptyMap()) {
        if (outgoingActive) {
            outgoingActive = false
            onOutgoingEnded?.invoke(reason)
        } else {
            onCancelledCall?.invoke(Object(), "", extras)
        }
    }

    private fun recordedRoute(headers: SipHeadersMap): List<String>? =
        headers["record-route"]
            ?.flatMap { Regex("(<[^>]*>|[^,<]+)+").findAll(it).map { m -> m.value.trim() }.toList() }
            ?.filter { it.isNotEmpty() }
            ?.takeIf { it.isNotEmpty() }

    /** Text messages are private: only their first line is logged. */
    private fun loggable(msg: SipMessage?): String =
        if (msg is SipRequest && msg.method == SipMethod.MESSAGE) msg.firstLine else msg.toString()

    private fun send(msg: SipMessage) {
        Rlog.d(TAG, "Sending ${loggable(msg)}")
        synchronized(socket.gWriter()) { socket.gWriter().write(msg.toByteArray()) }
    }

    fun handleCancel(request: SipRequest): Int {
        val call = currentCall
        val callId = request.headers["call-id"]?.get(0)
        if (call == null || call.callHeaders["call-id"]?.get(0) != callId) return 481
        val answered = callStarted.get()
        if (callStopped.getAndSet(true)) return 200
        Rlog.d(TAG, "Cancelled call $callId")

        if (request.method == SipMethod.CANCEL && !call.outgoing && !answered) {
            safeThread {
                respond(SipResponse(
                    statusCode = 487,
                    statusString = "Request Terminated",
                    headersParam = call.callHeaders - "contact"))
            }
        }
        notifyCallEnded(ImsReasonInfo(ImsReasonInfo.CODE_USER_TERMINATED_BY_REMOTE, 0, ""))
        return 200
    }

    data class Call(
        val outgoing: Boolean,
        val callHeaders: SipHeadersMap,
        val sdp: ByteArray,
        val amrTrack: Int,
        val amrTrackDesc: String,
        val dtmfTrack: Int,
        val dtmfTrackDesc: String,
        val rtpRemoteAddr: InetAddress,
        val rtpRemotePort: Int,
        val rtpSocket: DatagramSocket,
        val hasEarlyMedia: Boolean,
        val sdpVersion: Int = 3,
        val sessionExpires: String? = null,
        val ringReliably: Boolean = false,
        // our SDP went out in a reliable 183: the 200 OK then has none (RFC 6337)
        val sdpDelivered: Boolean = false,
        // best AMR mode (0 to 7) both sides can do
        val amrMode: Int = 7,
        // INVITE without SDP: ours goes out in the 200 OK, theirs comes back in the ACK
        val offerInAck: Boolean = false
    )

    private fun handleAck(request: SipRequest) {
        val call = currentCall ?: return
        if (!call.offerInAck || callStopped.get() || !isSdp(request) ||
            call.callHeaders["call-id"]?.get(0) != request.headers["call-id"]?.get(0)) return
        val answer = sdpLines(request.body)
        currentCall = call.copy(
            rtpRemoteAddr = InetAddress.getByName(answer.first { it.startsWith("c=") }.split(" ")[2]),
            rtpRemotePort = answer.first { it.startsWith("m=audio") }.split(" ")[1].toInt(),
            amrMode = bestAmrMode(answer, call.amrTrack),
            offerInAck = false)
        startMedia()
    }

    private val amrBits = intArrayOf(95, 103, 118, 134, 148, 159, 204, 244)
    private val amrRates = intArrayOf(4750, 5150, 5900, 6700, 7400, 7950, 10200, 12200)

    private fun bestAmrMode(sdp: List<String>, track: Int): Int =
        sdp.firstOrNull { it.removePrefix("a=").startsWith("fmtp:$track ") }
            ?.let { Regex("mode-set=([0-9, ]+)").find(it) }?.groupValues?.get(1)
            ?.split(",")?.mapNotNull { it.trim().toIntOrNull() }?.filter { it in 0..7 }?.max() ?: 7

    /** One encoder frame (a header byte, then the speech bits) as bandwidth-efficient payload (RFC 4867). */
    private fun packAmr(data: ByteArray, pos: Int, mode: Int, cmr: Int): ByteArray {
        val out = ByteArray((10 + amrBits[mode] + 7) / 8)
        out[0] = ((cmr shl 4) or (mode shr 1)).toByte()
        out[1] = (((mode and 1) shl 7) or 0x40).toByte()
        for (i in 0 until (amrBits[mode] + 7) / 8) {
            val b = data[pos + 1 + i].toInt() and 0xff
            out[1 + i] = (out[1 + i].toInt() or (b shr 2)).toByte()
            if (2 + i < out.size) out[2 + i] = ((b and 3) shl 6).toByte()
        }
        return out
    }

    private fun sendRtp(call: Call, sequence: Int, type: Int, timestamp: Int, payload: ByteArray) {
        val header = intArrayOf(0x80, type, sequence shr 8, sequence,
            timestamp shr 24, timestamp shr 16, timestamp shr 8, timestamp, 0x03, 0x00, 0xd2, 0x00)
        val packet = ByteArray(12 + payload.size) { if (it < 12) header[it].toByte() else payload[it - 12] }
        // the other side may have moved
        val to = currentCall?.takeIf { it.rtpSocket === call.rtpSocket } ?: call
        try {
            call.rtpSocket.send(DatagramPacket(packet, packet.size, to.rtpRemoteAddr, to.rtpRemotePort))
        } catch (e: IOException) {
            // a short network problem must not end the voice for good
            if (sequence % 250 == 0) Rlog.w(TAG, "Voice packet not sent: $e")
        }
    }

    /* Keypad tones (RFC 4733), sent by the audio thread in place of the voice */
    private class Tone(val event: Int, @Volatile var stop: Boolean) {
        var start = 0
        var frames = 0
        var ends = 0
    }
    private val tones = ConcurrentLinkedQueue<Tone>()

    fun startTone(c: Char, single: Boolean) {
        val event = "0123456789*#ABCD".indexOf(c.toUpperCase())
        if (event >= 0) tones.add(Tone(event, single))
    }
    fun stopTone() { tones.forEach { it.stop = true } }

    /** Marker/payload type byte and payload of the tone to send now, or null for voice. */
    private fun nextTonePacket(timestamp: Int): Triple<Int, Int, List<Int>>? {
        val tone = tones.peek() ?: return null
        val track = currentCall?.dtmfTrack ?: -1
        if (track < 0) { tones.clear(); return null }
        val first = tone.frames == 0
        if (first) tone.start = timestamp
        // at least 100 ms, at most 8 s; the last packet is sent three times
        val ending = (tone.stop && tone.frames >= 5) || tone.frames >= 400
        if (ending) tone.ends++ else tone.frames++
        if (tone.ends >= 3) tones.poll()
        val duration = tone.frames * 160
        return Triple((if (first) 0x80 else 0) or track, tone.start,
            listOf(tone.event, (if (ending) 0x80 else 0) or 10, duration shr 8, duration and 0xff))
    }


    @SuppressLint("MissingPermission")
    fun callEncodeThread() {
        val call = currentCall!!
        val serial = callSerial
        safeThread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            var sequenceNumber = 0
            var encoder: MediaCodec? = null
            var audioRecord: AudioRecord? = null
            try {
                encoder = MediaCodec.createEncoderByType("audio/3gpp")
                val mediaFormat = MediaFormat.createAudioFormat("audio/3gpp", 8000, 1)
                mediaFormat.setInteger(MediaFormat.KEY_BIT_RATE, amrRates[call.amrMode])
                encoder.configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                encoder.start()

                // until the call is answered: "no data" frames
                val nothing = byteArrayOf(((call.amrMode shl 4) or 7).toByte(), 0xc0.toByte())
                while (!callStarted.get() && !callOver(serial)) {
                    Thread.sleep(20)
                    sendRtp(call, sequenceNumber, call.amrTrack, sequenceNumber * 160, nothing)
                    sequenceNumber++
                }
                if (callOver(serial)) return@safeThread

                val rnnNoise = Rnnoise()

                // DANGER: Don't open the mic before the user acknowledged opening the call!

                val minBufferSize = AudioRecord.getMinBufferSize(8000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                audioRecord = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 8000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBufferSize)
                audioRecord.startRecording()

                var firstPacket = true
                val bufferSize = ((minBufferSize + (rnnNoise.getFrameSize() - 1 )) / rnnNoise.getFrameSize()).toInt() * rnnNoise.getFrameSize()
                val buffer = ByteArray(bufferSize)
                val bufferPostRnnoise = ByteArray(bufferSize)
                val outBufInfo = MediaCodec.BufferInfo()
                while (!callOver(serial)) {
                    val nRead = audioRecord.read(buffer, 0, buffer.size)
                    if (nRead <= 0) {
                        Thread.sleep(10) // the audio service may be restarting
                        continue
                    }
                    rnnNoise.processFrame(buffer, bufferPostRnnoise)

                    val inBufIdx = encoder.dequeueInputBuffer(20_000)
                    if (inBufIdx >= 0) {
                        val inBuf = encoder.getInputBuffer(inBufIdx)!!
                        inBuf.clear()
                        inBuf.put(bufferPostRnnoise, 0, nRead)
                        // Fake timestamp but it is not appearing in the output stream anyway
                        encoder.queueInputBuffer(inBufIdx, 0, nRead, System.nanoTime() / 1000, 0)
                    }

                    // also without room for input: only this makes room again
                    while (true) {
                        val outBufIdx = encoder.dequeueOutputBuffer(outBufInfo, 0)
                        if (outBufIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break
                        if (outBufIdx < 0) continue // format or buffers changed
                        val encoderData = ByteArray(outBufInfo.size)
                        encoder.getOutputBuffer(outBufIdx)!!.get(encoderData)
                        encoder.releaseOutputBuffer(outBufIdx, false)

                        // each frame is 20 ms: 160 samples at 8 kHz
                        var bufPos = 0
                        while (bufPos < encoderData.size) {
                            val mode = (encoderData[bufPos].toInt() shr 3) and 0xf
                            if (mode > 7) break
                            val frameSize = 1 + (amrBits[mode] + 7) / 8
                            if (bufPos + frameSize > encoderData.size) break
                            val timestamp = sequenceNumber * 160
                            val tone = nextTonePacket(timestamp)
                            if (tone != null) {
                                val (type, start, payload) = tone
                                sendRtp(call, sequenceNumber, type, start, payload.map { it.toByte() }.toByteArray())
                            } else {
                                sendRtp(call, sequenceNumber, (if (firstPacket) 0x80 else 0) or call.amrTrack, timestamp,
                                    packAmr(encoderData, bufPos, mode, call.amrMode))
                                firstPacket = false
                            }
                            sequenceNumber++
                            bufPos += frameSize
                        }
                    }
                }
            } finally {
                // whatever happens, never keep the microphone
                try { audioRecord?.release() } catch (t: Throwable) { }
                try { encoder?.release() } catch (t: Throwable) { }
                Rlog.d(TAG, "Call audio out: $sequenceNumber packets")
            }
        }
    }

    var currentCall: Call? = null
    fun acceptCall() {
        safeThread {
            Rlog.d(TAG, "Accepting call")
            val call = currentCall!!
            val timer = call.sessionExpires?.let {
                mapOf("session-expires" to listOf("$it;refresher=uac"), "require" to listOf("timer"))
            } ?: emptyMap()
            if (callStopped.get()) return@safeThread
            try {
                respond(SipResponse(
                    statusCode = 200,
                    statusString = "OK",
                    headersParam = call.callHeaders + timer +
                        (if (call.sdpDelivered) emptyMap() else mapOf("content-type" to listOf("application/sdp"))),
                    body = if (call.sdpDelivered) ByteArray(0) else call.sdp))
            } catch (t: Throwable) {
                Rlog.w(TAG, "Could not answer the call", t)
                dropCall()
                return@safeThread
            }

            callStarted.set(true)
        }
    }

    fun prack(resp: SipResponse) {
        val who = extractDestinationFromContact(resp.headers["contact"]!![0])
        val callId = resp.headers["call-id"]!![0]
        val rseq = resp.headers["rseq"]!![0]
        val whatToPrack = "$rseq ${resp.headers["cseq"]!![0]}"
        val msg =
            SipRequest(
                SipMethod.PRACK,
                who,
                headersParam = commonHeaders + """
                    RAck: $whatToPrack
                    Require: sec-agree
                    To: ${resp.headers["to"]!![0]}
                    From: ${resp.headers["from"]!![0]}
                    Call-Id: $callId
                    """.toSipHeadersMap()
            )
        Rlog.d(TAG, "Sending $msg")
        synchronized(socket.gWriter()) { socket.gWriter().write(msg.toByteArray()) }
    }

    fun rejectCall() {
        safeThread {
            val call = currentCall!!
            // the caller may have given up just before
            if (callStopped.getAndSet(true)) return@safeThread
            respond(SipResponse(
                statusCode = 486,
                statusString = "Busy Here",
                headersParam = call.callHeaders - "contact"))

            onCancelledCall?.invoke(Object(), "", emptyMap())
        }
    }

    fun terminateCall() {
        val call = currentCall
        val invite = outgoingInvite
        val answered = callStarted.get()
        if (call != null && !call.outgoing && !answered && !callStopped.get()) return rejectCall()
        val alreadyStopped = callStopped.getAndSet(true)
        val outgoing = outgoingActive
        outgoingActive = false // the call session ended it itself
        if (!alreadyStopped) safeThread {
            if (answered && call != null) {
                val local = call.callHeaders[if (call.outgoing) "from" else "to"]!!
                val remote = call.callHeaders[if (call.outgoing) "to" else "from"]!!
                val route = dialogRoute
                send(SipRequest(
                    SipMethod.BYE,
                    remoteTarget ?: call.callHeaders["to"]!![0].substringAfter('<').substringBefore('>'),
                    commonHeaders + mapOf(
                        "from" to local,
                        "to" to remote,
                        "call-id" to call.callHeaders["call-id"]!!) +
                        (if (route != null) mapOf("route" to route) else emptyMap()) +
                        """
                        Require: sec-agree
                        Proxy-Require: sec-agree
                        P-Access-Network-Info: ${accessNetworkInfo()}
                        """.toSipHeadersMap()))
            } else if (outgoing && invite != null) {
                // same transaction as the INVITE: identical Via, From, To, Call-ID and CSeq number
                send(SipRequest(
                    SipMethod.CANCEL,
                    invite.destination,
                    invite.headers.filter { (k, _) -> k in listOf("via", "from", "to", "call-id", "route", "security-verify") } +
                        ("cseq" to listOf(invite.headers["cseq"]!![0].substringBefore(' ') + " CANCEL"))))
            }
        }
        if (!outgoing && !alreadyStopped) onCancelledCall?.invoke(Object(), "", emptyMap())
    }

    /** Keeps an answered call alive when the network leaves that to us (RFC 4028). */
    private fun refreshCall(invite: SipRequest, everySeconds: Long) {
        myHandler.postDelayed({
            val call = currentCall
            if (outgoingInvite === invite && call != null && callActive()) {
                safeThread {
                    send(SipRequest(
                        SipMethod.UPDATE,
                        remoteTarget ?: invite.destination,
                        call.callHeaders + mapOf(
                            "require" to listOf("sec-agree"),
                            "session-expires" to listOf("${everySeconds * 2};refresher=uac")) +
                            (dialogRoute?.let { mapOf("route" to it) } ?: emptyMap())))
                }
                refreshCall(invite, everySeconds)
            }
        }, everySeconds * 1000)
    }

    /** Ends an outgoing call that did not work out over IMS; the normal network gets a try if there is one. */
    private fun outgoingFailed(status: Int, text: String) {
        callStopped.set(true)
        val cellular = try {
            telephonyManager.serviceState?.getNetworkRegistrationInfo(
                NetworkRegistrationInfo.DOMAIN_CS, AccessNetworkConstants.TRANSPORT_TYPE_WWAN)?.isInService == true
        } catch (t: Throwable) { false }
        val code = when (status) {
            486, 600 -> ImsReasonInfo.CODE_SIP_BUSY
            404 -> ImsReasonInfo.CODE_SIP_NOT_FOUND
            // no answer at all, or the network refuses the service and not this one call
            0, 380, 403, 488, 500, 501, 503, 504 ->
                if (cellular) ImsReasonInfo.CODE_LOCAL_CALL_CS_RETRY_REQUIRED else ImsReasonInfo.CODE_NETWORK_REJECT
            else -> ImsReasonInfo.CODE_NETWORK_REJECT
        }
        Rlog.d(TAG, "Outgoing call failed: $status $text, code $code")
        if (outgoingActive) notifyCallEnded(ImsReasonInfo(code, status, text))
    }

    /*
    Note: local/remote none/sendrecv are the precondition extension status.
    They basically mean that local/remote are pre-allocating resources before fulfilling the call

    Outgoing call process:
    (Note: If not specified, Requests are local => remote, response are remote => local)
    1. INVITE with SDP containing none current status, and all tracks we can support
    2. (useless) 100 Trying
    3. 183 Session Progress with SDP containing none current status, but selected one track and Rseq
    4. PRACK 183's RSeq and wait for its 200 OK PRACK
    5. UPDATE with SDP containing local sendrecv and remote none (We're starting decoding/encoding, but don't open mic)
    6. 200 OK UPDATE with SDP containing local sendrecv and remote sendrecv (precondition fullfilled)
    7. 183 Session Progress on the INVITE (no SDP, no PRACK)
    8. UPDATE from remote to local with final SDP (precondition infos can be absent)
    9. 200 OK UPDATE from local to remote with our final SDP
    10. 180 Ringing on INVITE (meaning it's actually ringing on the other side)
    11. 200 OK on INVITE (meaning the call is accepted) (opening mic)
    12. ACK (no answer?)

    Call is now running
    During call, remote will regularly send 200 OK on INVITE to keep alive (we have the timer extension enabled)
    We probably need to keep sending UPDATE-s regularly to keep alive
     */

    var respInFlight: SipResponse? = null
    fun call(phoneNumber: String, hideNumber: Boolean) {
        resetCall(outgoing = true)
        thread {
            try {
                startCall(phoneNumber, hideNumber)
            } catch (t: Throwable) {
                Rlog.w(TAG, "Could not start the call", t)
                outgoingFailed(0, "Not connected")
            }
        }
    }

    private fun startCall(phoneNumber: String, hideNumber: Boolean) {
        run {

            val rtpSocket = DatagramSocket(0, localAddr)
            network.bindSocket(rtpSocket)
            lastRtpSocket = rtpSocket
            //rtpSocket.connect(rtpRemoteAddr, rtpRemotePort.toInt())

            val amrTrack = 97
            val amrTrackDesc = "fmtp:97 mode-change-capability=2;octet-align=0;max-red=0"
            val dtmfTrack = 100
            val dtmfTrackDesc = "fmtp:100 0-15"
            val allTracks = listOf(amrTrack,dtmfTrack).sorted()

            val ipType = if(localAddr is Inet6Address) "IP6" else "IP4"

            val sdp = """
v=0
o=- 1 2 IN $ipType ${socket.gLocalAddr().hostAddress}
s=phh voice call
c=IN $ipType ${socket.gLocalAddr().hostAddress}
b=AS:38
b=RS:0
b=RR:0
t=0 0
m=audio ${rtpSocket.localPort} RTP/AVP ${allTracks.joinToString(" ")}
b=AS:38
b=RS:0
b=RR:0
a=ptime:20
a=maxptime:240
a=rtpmap:$amrTrack AMR/8000/1
a=rtpmap:$dtmfTrack telephone-event/8000
a=fmtp:$amrTrack mode-change-capability=2;octet-align=0;max-red=0
a=fmtp:$dtmfTrack 0-15
a=curr:qos local none
a=curr:qos remote none
a=des:qos optional local sendrecv
a=des:qos optional remote sendrecv
a=sendrecv
                       """.trim().toByteArray()

            // international numbers are global: only national ones need a context
            val to = if (phoneNumber.startsWith("+")) "tel:$phoneNumber"
                else "tel:$phoneNumber;phone-context=ims.mnc$mnc.mcc$mcc.3gppnetwork.org"
            val sipInstance = "<urn:gsma:imei:${imei.substring(0, 8)}-${imei.substring(8, 14)}-0>"
            val local =
                if(socket.gLocalAddr() is Inet6Address)
                    "[${socket.gLocalAddr().hostAddress}]:${serverSocket.localPort}"
                else
                    "${socket.gLocalAddr().hostAddress}:${serverSocket.localPort}"
            val transport = if (socket is SipConnectionTcp) "tcp" else "udp"
            val contactTel =
                """<sip:$myTel@$local;transport=$transport>;expires=600000;+sip.instance="$sipInstance";+g.3gpp.icsi-ref="urn%3Aurn-7%3A3gpp-service.ims.icsi.mmtel";+g.3gpp.smsip;audio"""
            val myHeaders = commonHeaders +
                """
                    From: <$mySip>
                    To: <$to>
                    P-Preferred-Identity: <$mySip>
                    P-Asserted-Identity: <$mySip>
                    Expires: 600000
                    Require: sec-agree
                    Proxy-Require: sec-agree
                    Allow: INVITE, ACK, CANCEL, BYE, UPDATE, REFER, NOTIFY, MESSAGE, PRACK, OPTIONS
                    P-Early-Media: supported
                    Content-Type: application/sdp
                    Session-Expires: 900
                    Supported: 100rel, replaces, timer, precondition
                    Accept: application/sdp
                    Min-SE: 90
                    Accept-Contact: *;+g.3gpp.icsi-ref="urn%3Aurn-7%3A3gpp-service.ims.icsi.mmtel"
                    P-Preferred-Service: urn:urn-7:3gpp-service.ims.icsi.mmtel
                    Contact: $contactTel
                    """.toSipHeadersMap() + generateCallId() - "p-asserted-identity" +
                    // #31#: the network still knows who we are from P-Preferred-Identity
                    (if (hideNumber) mapOf(
                        "from" to listOf("\"Anonymous\" <sip:anonymous@anonymous.invalid>"),
                        "privacy" to listOf("id")) else emptyMap())
            // P-Preferred-Service: urn:urn-7:3gpp-service.ims.icsi.mmtel
            // Accept-Contact: *;+g.3gpp.icsi-ref="urn%3Aurn-7%3A3gpp-service.ims.icsi.mmtel"
            val msg =
                SipRequest(
                    SipMethod.INVITE,
                    to,
                    myHeaders,
                    sdp
                )
            outgoingInvite = msg
            val gotAnswer = AtomicBoolean(false)
            setResponseCallback(msg.headers["call-id"]!![0]) { r: SipResponse ->
                gotAnswer.set(true)
                var resp = r
                var cseq = resp.headers["cseq"]!![0]
                // late answers for this call must not touch the next one
                val current = outgoingInvite === msg

                var rseqHandled = false
                // If we stopped our process to PRACK a response, start again processing it
                if (cseq.contains("PRACK")) {
                    resp = respInFlight ?: return@setResponseCallback false
                    respInFlight = null
                    cseq = resp.headers["cseq"]!![0]
                    rseqHandled = true
                }

                if (cseq.contains("ACK")) return@setResponseCallback  false
                if (cseq.contains("BYE")) return@setResponseCallback true
                if (cseq.contains("CANCEL")) return@setResponseCallback false // the INVITE still gets its 487

                if (!current && !(cseq.contains("INVITE") && resp.statusCode >= 200)) return@setResponseCallback false

                if (current) resp.headers["contact"]?.getOrNull(0)?.let {
                    if (it.contains("<sip:")) remoteTarget = extractDestinationFromContact(it)
                }
                if (current) recordedRoute(resp.headers)?.let { dialogRoute = it.reversed() }

                if (cseq.contains("INVITE") && (resp.statusCode == 200 || resp.statusCode == 202)) {
                    // TODO Send UI that call started
                    // ACK C-Seq must be the same as INVITE C-Seq
                    // Extract C-Seq
                    val cseqLine = resp.headers["cseq"]!![0]
                    val cseq = cseqLine.split(" ")[0].toInt()
                    val newTo = resp.headers["to"]!![0]
                    val newFrom = resp.headers["from"]!![0]
                    val target = resp.headers["contact"]?.getOrNull(0)?.takeIf { it.contains("<sip:") }
                        ?.let { extractDestinationFromContact(it) } ?: remoteTarget ?: to
                    val route = recordedRoute(resp.headers)?.reversed() ?: dialogRoute
                    val msg2 =
                        SipRequest(
                            SipMethod.ACK,
                            target,
                            myHeaders - "content-type" + """
                                CSeq: $cseq ACK
                                To: $newTo
                                From: $newFrom
                                """.toSipHeadersMap() +
                                (route?.let { mapOf("route" to it) } ?: emptyMap())
                        )
                    synchronized(socket.gWriter()) { socket.gWriter().write(msg2.toByteArray()) }
                    if (!current || (callStopped.get() && !callStarted.get())) {
                        // answered just as we hung up
                        send(SipRequest(
                            SipMethod.BYE,
                            target,
                            commonHeaders + mapOf("from" to listOf(newFrom), "to" to listOf(newTo),
                                "call-id" to resp.headers["call-id"]!!,
                                "require" to listOf("sec-agree"), "proxy-require" to listOf("sec-agree")) +
                                (route?.let { mapOf("route" to it) } ?: emptyMap())))
                        return@setResponseCallback false
                    }
                    resp.headers["session-expires"]?.getOrNull(0)?.takeIf { it.contains("refresher=uac") }
                        ?.substringBefore(';')?.trim()?.toLongOrNull()?.let {
                            if (!callStarted.get()) refreshCall(msg, maxOf(45L, it / 2))
                        }
                    if (!callStarted.getAndSet(true)) onOutgoingStarted?.invoke()
                    Rlog.d(TAG, "Invite got SUCCESS")
                } else {
                    Rlog.d(TAG, "Invite got status ${resp.statusCode} = ${resp.statusString}")
                    // "supported" only says the other side knows the header
                    val earlyMedia = resp.headers["p-early-media"]
                        ?.any { it.contains("sendrecv") || it.contains("sendonly") } == true
                    if (cseq.contains("INVITE") && (resp.statusCode == 180 || (resp.statusCode == 183 && earlyMedia)))
                        onOutgoingRinging?.invoke(earlyMedia)
                    if (resp.statusCode >= 300 && !cseq.contains("INVITE")) {
                        // the answer to the INVITE decides about the call
                        Rlog.w(TAG, "$cseq failed")
                        return@setResponseCallback false
                    }
                    if(resp.statusCode >= 300) {
                        if (cseq.contains("INVITE")) {
                            // failures are acknowledged inside the INVITE transaction (same Via)
                            send(SipRequest(
                                SipMethod.ACK,
                                msg.destination,
                                msg.headers.filter { (k, _) -> k in listOf("via", "from", "call-id", "route", "security-verify") } +
                                    mapOf("to" to resp.headers["to"]!!, "cseq" to listOf(cseq.substringBefore(' ') + " ACK"))))
                        }
                        if (current) outgoingFailed(resp.statusCode, resp.statusString)
                        // The whole call failed, so drop that call-id
                        return@setResponseCallback true
                    }
                }

                if(resp.headers["rseq"]?.isNotEmpty() == true && !rseqHandled) {
                    prack(resp)
                    respInFlight = resp
                    return@setResponseCallback false
                }

                val isSdp = isSdp(resp)
                val isPrecondition = resp.headers["require"]?.find { it.contains("precondition") } != null

                if (!isSdp) return@setResponseCallback false

                val respSdp = resp.body.toString(Charsets.UTF_8).split("[\r\n]+".toRegex()).toList()

                fun sdpElement(command: String): String? {
                    val v = respSdp.firstOrNull { it.startsWith("$command=")} ?: return null
                    return v.substring(2)
                }
                val rtpRemotePort = sdpElement("m")!!.split(" ")[1]
                val rtpRemoteAddr = InetAddress.getByName(sdpElement("c")!!.split(" ")[2])
                currentCall = Call(
                    outgoing = true,
                    amrTrack = amrTrack,
                    amrTrackDesc = amrTrackDesc,
                    dtmfTrack = dtmfTrack,
                    dtmfTrackDesc = dtmfTrackDesc,
                    // Update from/to/call-id based on the response we got to include the remote tag
                    callHeaders = myHeaders - "require" - "content-type" + ("from" to resp.headers["from"]!!) + ("to" to resp.headers["to"]!!) + ("call-id" to resp.headers["call-id"]!!),
                    rtpRemoteAddr = rtpRemoteAddr,
                    rtpRemotePort = rtpRemotePort.toInt(),
                    rtpSocket = rtpSocket,
                    sdp = resp.body,
                    hasEarlyMedia = resp.headers["p-early-media"]?.isNotEmpty() == true,
                    amrMode = bestAmrMode(respSdp, amrTrack)
                )

                // This isn't the answer to our INVITE, but to our later precondition UPDATE
                // TODO Actually check cseq
                if(resp.headers["cseq"]?.get(0)?.contains("UPDATE") == true) {
                    if(isSdp && resp.statusCode == 200) {
                        // Nothing to do here, we've already upgraded the call with the new SDP, everything's fine
                        return@setResponseCallback false
                    }
                }

                if(isPrecondition && resp.statusCode == 183) {
                    Rlog.d(TAG, "Handling precondition...")
                    val currLocal = respSdp.first { it.startsWith("a=curr:qos local")}
                    // No resource has been allocated at either side
                    val localNone = currLocal.contains("none")
                    Rlog.d(TAG, "precondition: Curr is $currLocal $localNone")
                    val currRemote = respSdp.first { it.startsWith("a=curr:qos remote")}
                    val remoteNone = currRemote.contains("none")

                    if (localNone) {
                        // "Allocating our local resource" and update the call
                        startMedia()

                        // our own SDP again, now with our side ready
                        val newSdp = sdp.toString(Charsets.UTF_8)
                            .replace("o=- 1 2 ", "o=- 1 3 ")
                            .replace("a=curr:qos local none", "a=curr:qos local sendrecv")
                            .toByteArray()

                        // inside the dialog: to the peer's Contact, through the recorded route
                        val msg2 =
                            SipRequest(
                                SipMethod.UPDATE,
                                remoteTarget ?: to,
                                currentCall!!.callHeaders +
                                    mapOf("content-type" to listOf("application/sdp"), "require" to listOf("sec-agree")) +
                                    (dialogRoute?.let { mapOf("route" to it) } ?: emptyMap()),
                                newSdp
                            )
                        Rlog.d(TAG, "Sending $msg2")
                        synchronized(socket.gWriter()) { socket.gWriter().write(msg2.toByteArray()) }
                    }

                    return@setResponseCallback false
                }

                // audio with early media, or at the latest once the call is answered
                if((!isPrecondition && resp.statusCode == 183) || (cseq.contains("INVITE") && resp.statusCode == 200)) {
                    startMedia()
                }

                   /* } else {
                        imsMediaManager.openSession(
                            rtpSocket, fakeRtcpSocket,
                            ImsMediaSession.SESSION_TYPE_AUDIO,
                            AudioConfig.Builder()
                                .setCodecType(AudioConfig.CODEC_AMR)
                                .setRxPayloadTypeNumber(amrTrack.toByte())
                                .setTxPayloadTypeNumber(amrTrack.toByte())
                                .setRemoteRtpAddress(InetSocketAddress(rtpRemoteAddr, rtpRemotePort.toInt()))
                                .setSamplingRateKHz(8)
                                .setAmrParams(AmrParams.Builder()
                                    .setOctetAligned(false)
                                    .setAmrMode(AmrParams.AMR_MODE_7)
                                    .build())
                                .setMediaDirection(RtpConfig.MEDIA_DIRECTION_SEND_RECEIVE)
                                .build(),
                            myExecutor,
                            object: AudioSessionCallback() {
                                override fun onOpenSessionSuccess(session: ImsMediaSession) {
                                    Rlog.d(TAG, "Opened session $session")
                                    currentCall = Call(
                                        amrTrack = amrTrack,
                                        amrTrackDesc = amrTrackDesc,
                                        dtmfTrack = dtmfTrack,
                                        dtmfTrackDesc = dtmfTrackDesc,
                                        callHeaders = myHeaders - "require" - "content-type" + "Supported: precondition, 100rel, replaces, timer".toSipHeadersMap(),
                                        rtpRemoteAddr = rtpRemoteAddr,
                                        rtpRemotePort = rtpRemotePort.toInt(),
                                        rtpSocket = rtpSocket,
                                        sdp = resp.body,
                                        imsMediaSession = session)
                                }

                                override fun onOpenSessionFailure(error: Int) {
                                    Rlog.d(TAG, "Failed to open session $error")
                                }
                                override fun onSessionClosed() {
                                    Rlog.d(TAG, "Session closed")
                                }
                            }
                        )
                    }*/
                false // Return true when we want to stop receiving messages for that call
            }
            val session = sessionId
            send(msg)
            // even a busy network answers with 100 Trying at once: no answer means a dead connection
            myHandler.postDelayed({
                if (!gotAnswer.get() && outgoingInvite === msg && callActive()) {
                    outgoingFailed(0, "No answer from the network")
                    onSessionBroken(session)
                }
            }, 15_000)
        }
    }

    fun callDecodeThread() {
        val call = currentCall!!
        val serial = callSerial
        // Receiving thread
        safeThread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            call.rtpSocket.soTimeout = 500
            val minBufferSize = AudioTrack.getMinBufferSize(8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val audioTrack = AudioTrack(AudioManager.STREAM_VOICE_CALL, 8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT, minBufferSize * 2, AudioTrack.MODE_STREAM)
            var received = 0
            var decoded = 0
            var played = 0
            var codec: MediaCodec? = null
            try {
            audioTrack.play()
            val decoder = MediaCodec.createDecoderByType("audio/3gpp")
            codec = decoder
            val mediaFormat = MediaFormat.createAudioFormat("audio/3gpp", 8000, 1)
            decoder.configure(mediaFormat, null, null, 0)
            decoder.start()

            while(true) {
                if(callOver(serial)) break
                val dgramBuf = ByteArray(2048)
                val dgram = DatagramPacket(dgramBuf, dgramBuf.size)
                try {
                    call.rtpSocket.receive(dgram)
                } catch (e: SocketTimeoutException) {
                    continue
                } catch (e: IOException) {
                    if (callOver(serial)) break
                    Rlog.w(TAG, "Voice packet not received: $e")
                    Thread.sleep(20)
                    continue
                }
                if (dgram.length < 14) continue

                // Check RTP payload type
                val pt = dgramBuf[1].toUByte().toInt() and 0x7f
                if (pt != call.amrTrack) continue
                received++

                val ft = (((dgramBuf[12].toInt() and 7) shl 1) or ((dgramBuf[13].toInt() and 0x80) shr 7))

                // speech bits for AMR 4.75 to 12.2 kbps, then comfort noise; 15 is "no data"
                val bits = intArrayOf(95, 103, 118, 134, 148, 159, 204, 244, 39).getOrNull(ft) ?: continue
                val bytes = (bits + 7) / 8
                // 12 bytes of RTP header, then 10 bits of AMR header (CMR, F, FT, Q)
                if (dgram.length < 12 + (10 + bits + 7) / 8) continue

                val baOs = ByteArrayOutputStream()
                baOs.write((ft shl 3) or 4)
                for(i in 13 until 13 + bytes) {
                    // Take 6 bits left, 2 bits right
                    val left = (dgramBuf[i].toInt() and 0x3f) shl 2
                    val right = (dgramBuf[i + 1].toInt() shr 6) and 0x3
                    baOs.write(left or right)
                }

                // Never wait forever here: this thread also empties the output, and the decoder takes
                // no input while its output is full
                val inBufIndex = decoder.dequeueInputBuffer(20_000)
                if (inBufIndex >= 0) {
                    val inBuf = decoder.getInputBuffer(inBufIndex)!!
                    val data = baOs.toByteArray()
                    inBuf.clear()
                    inBuf.put(data)
                    decoder.queueInputBuffer(inBufIndex, 0, data.size, 0, 0)
                    decoded++
                }

                //TODO: Support DTX (comfort noise frames that don't repeat)
                val outBufInfo = MediaCodec.BufferInfo()
                while (true) {
                    val outBufIndex = decoder.dequeueOutputBuffer(outBufInfo, 0)
                    if (outBufIndex == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (outBufIndex < 0) continue // format or buffers changed
                    val outBuf = decoder.getOutputBuffer(outBufIndex)!!
                    // drop what does not fit, so that a burst does not become a lasting delay
                    val written = audioTrack.write(outBuf, outBufInfo.size, AudioTrack.WRITE_NON_BLOCKING)
                    if (written > 0) played += written / 2
                    decoder.releaseOutputBuffer(outBufIndex, false)
                }
            }
            } finally {
                Rlog.d(TAG, "Call audio in: $received packets, $decoded decoded, $played samples played")
                try { audioTrack.release() } catch (t: Throwable) { }
                try { codec?.release() } catch (t: Throwable) { }
            }
        }
    }

    fun extractDestinationFromContact(contact: String): String {
        val r = Regex(".*<(sip:[^>]*)>.*")
        return r.find(contact)!!.groups[1]!!.value
    }

    val callStopped = AtomicBoolean(false)
    val callStarted = AtomicBoolean(false)
    val updateReceived = AtomicBoolean(false)

    val prAckWaitLock = Object()
    var prAckWait = mutableSetOf<Int>()
    private fun hasOption(request: SipRequest, header: String, option: String) =
        request.headers[header]?.any { it.split(",").any { o -> o.trim() == option } } == true

    fun handleCall(request: SipRequest): Int {
        val callId = request.headers["call-id"]!![0]
        val active = currentCall?.takeIf { !callStopped.get() }
        if (active != null && active.callHeaders["call-id"]?.get(0) == callId) return answerInDialog(request)
        if (active != null || outgoingActive) return 486

        // without an offer the call is ours to describe
        val noOffer = request.body.isEmpty()
        if (!noOffer && !isSdp(request)) return 488
        val offer = if (noOffer) listOf(
            "c=IN IP6 ${localAddr.hostAddress}", "m=audio 9 RTP/AVP 97 100",
            "a=rtpmap:97 AMR/8000/1", "a=fmtp:97 mode-change-capability=2;octet-align=0;max-red=0",
            "a=rtpmap:100 telephone-event/8000") else sdpLines(request.body)
        val attributes = offer.filter { it.startsWith("a=") }.map { it.substring(2) }
        fun fmtp(track: Int) = attributes.firstOrNull { it.startsWith("fmtp:$track ") }
        fun tracks(codec: String) = attributes
            .filter { it.startsWith("rtpmap:") && it.substringAfter(' ').startsWith(codec, ignoreCase = true) }
            .mapNotNull { it.substringAfter(':').substringBefore(' ').toIntOrNull() }

        // we only do the bandwidth-efficient format, which is the default one
        val amrTrack = tracks("AMR/8000").firstOrNull { fmtp(it)?.contains("octet-align=1") != true }
        val media = offer.firstOrNull { it.startsWith("m=audio") }?.split(" ")
        val remoteAddr = offer.firstOrNull { it.startsWith("c=") }?.split(" ")?.getOrNull(2)
        if (amrTrack == null || media == null || remoteAddr == null) {
            Rlog.w(TAG, "No usable audio in $offer")
            return 488
        }
        val dtmfTrack = tracks("telephone-event/8000").firstOrNull() ?: -1

        resetCall(outgoing = false)
        inviteWriter = requestWriter.get()
        request.headers["contact"]?.getOrNull(0)?.let {
            if (it.contains("<sip:")) remoteTarget = extractDestinationFromContact(it)
        }
        dialogRoute = recordedRoute(request.headers)

        val rtpSocket = DatagramSocket(0, localAddr)
        network.bindSocket(rtpSocket)
        lastRtpSocket = rtpSocket

        val reliable = hasOption(request, "supported", "100rel") || hasOption(request, "require", "100rel")
        val qos = if (reliable) qosAnswer(offer) else emptyList()

        // call timer: let the caller's side refresh, unless it wants us to
        val sessionExpires = request.headers["session-expires"]?.getOrNull(0)
            ?.takeIf { hasOption(request, "supported", "timer") && !it.contains("refresher=uas") }
            ?.substringBefore(';')?.trim()

        // all our answers must carry the same tag, or the BYE does not match the call
        val taggedTo = request.headers["to"]!!.map {
            if (it.contains(";tag=")) it else "$it;tag=${randomBytes(6).toHex()}"
        }
        val myHeaders =
            request.headers.filter { (k, _) -> k in listOf("cseq", "via", "from", "call-id", "record-route") } +
                """
                Contact: ${callContact()}
                Allow: INVITE, ACK, CANCEL, BYE, UPDATE, NOTIFY, INFO, MESSAGE, PRACK, OPTIONS
                Supported: 100rel, replaces, timer
                P-Access-Network-Info: ${accessNetworkInfo()}
                """.toSipHeadersMap() + ("to" to taggedTo)

        val newCall = Call(
            outgoing = false,
            amrTrack = amrTrack,
            // same format as offered: a different mode-set would not be a valid answer
            amrTrackDesc = fmtp(amrTrack) ?: "fmtp:$amrTrack octet-align=0;max-red=0",
            dtmfTrack = dtmfTrack,
            dtmfTrackDesc = "fmtp:$dtmfTrack 0-15",
            callHeaders = myHeaders,
            rtpRemoteAddr = InetAddress.getByName(remoteAddr),
            rtpRemotePort = media[1].toInt(),
            rtpSocket = rtpSocket,
            sdp = ByteArray(0),
            hasEarlyMedia = false,
            sdpVersion = 2,
            sessionExpires = sessionExpires,
            ringReliably = hasOption(request, "require", "100rel"),
            sdpDelivered = qos.isNotEmpty(),
            amrMode = bestAmrMode(offer, amrTrack),
            offerInAck = noOffer
        )
        val call = newCall.copy(sdp = localSdp(newCall, qos))
        currentCall = call
        val serial = callSerial

        // the network vouches for P-Asserted-Identity; it is missing when the caller hides the number
        val identity = request.headers["p-asserted-identity"]?.getOrNull(0) ?: request.headers["from"]!![0]
        val number = Regex("(sip|sips|tel):([^@;>]*)").find(identity)?.groups?.get(2)?.value ?: ""
        Rlog.d(TAG, "Incoming call, preconditions: ${qos.isNotEmpty()}")
        onIncomingCall?.invoke(Object(), number, mapOf("call-id" to callId))

        safeThread {
            // Need to sleep a bit so that our 100 Trying is sent first
            Thread.sleep(200)
            if (callOver(serial)) return@safeThread
            if (!noOffer) startMedia()

            if (qos.isNotEmpty()) {
                val mySeqCounter = reliableSequenceCounter++
                synchronized(prAckWaitLock) { prAckWait.add(mySeqCounter) }
                respond(SipResponse(
                    statusCode = 183,
                    statusString = "Session Progress",
                    headersParam = call.callHeaders + mapOf(
                        "require" to listOf("100rel, precondition"),
                        "rseq" to listOf("$mySeqCounter"),
                        "content-type" to listOf("application/sdp")),
                    body = call.sdp))
                waitPrack(mySeqCounter)
                // the caller still has to get ready and tells us with an UPDATE, which starts the ringing.
                // It may skip that, as it is only mandatory when it asked for it: do not wait forever.
                if (qos.any { it == "a=curr:qos remote none" }) Thread.sleep(4000)
            }
            if (serial == callSerial) sendRinging(call)
        }
        return 100
    }

    fun handleSms(request: SipRequest): Int {
        val sms = request.body.SipSmsDecode()
        if (sms == null) {
            Rlog.w(TAG, "Could not decode sms pdu")
            return 500
        }
        Rlog.d(TAG, "Decoded SMS type ${sms.type}, ${sms.pdu?.toString()}")
        when (sms.type) {
            SmsType.RP_DATA_FROM_NETWORK -> {
                val receivedCb = onSmsReceived
                if (receivedCb == null) {
                    Rlog.d(TAG, "No onSmsReceived callback!")
                    return 500
                }

                val token = smsLock.withLock { smsToken++ }
                // the acknowledgement goes to the SMS gateway (TS 24.341)
                val sender = (request.headers["p-asserted-identity"] ?: request.headers["from"]!!)[0]
                val dest = Regex("<([^>]+)>").find(sender)?.groupValues?.get(1) ?: sender.substringBefore(';').trim()
                val callId = request.headers["call-id"]!![0]
                val cseq = request.headers["cseq"]!![0]
                smsHeadersMap[token] = smsHeaders(dest, callId, cseq, sms.ref)
                try {
                    // message type 2: delivery report of a message we sent
                    val pdu = sms.pdu!!
                    if ((pdu[1 + pdu[0]].toInt() and 3) == 2) onSmsStatusReportReceived?.invoke(token, "3gpp", pdu)
                    else receivedCb(token, "3gpp", pdu)
                } catch(t: Throwable) {
                    Rlog.d(TAG, "Failed sending SMS to framework", t);
                }
            }
            SmsType.RP_ACK_FROM_NETWORK -> sentSms.remove(sms.ref)?.invoke(true)
            SmsType.RP_ERROR_FROM_NETWORK -> {
                Rlog.d(TAG, "SMS error from network")
                sentSms.remove(sms.ref)?.invoke(false)
            }
            else -> return 500
        }
        return 200
    }

    // sent messages the SMS centre has not confirmed yet, by reference
    private val sentSms = ConcurrentHashMap<Byte, (Boolean) -> Unit>()
    private var smsRef = SystemClock.elapsedRealtime().toInt() and 0xff

    /** The framework gives the SMS centre as hex: length, type, digits in BCD. */
    private fun decodeSmsc(hex: String?): String? = try {
        val bytes = hex!!.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        PhoneNumberUtils.calledPartyBCDToString(bytes, 1, bytes[0].toInt(),
            PhoneNumberUtils.BCD_EXTENDED_TYPE_CALLED_PARTY)?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() }
    } catch (t: Throwable) { null }

    /** successCb gets the message reference that a later delivery report will carry. */
    fun sendSms(
        smsSmsc: String?,
        pdu: ByteArray,
        successCb: ((Int) -> Unit),
        failCb: ((retryOnCellular: Boolean) -> Unit)
    ) {
        val frameworkSmsc = decodeSmsc(smsSmsc)
        val smsManager =
            SmsManager.getSmsManagerForSubscriptionId(subId)
        val smscIdentity = try {
            val i = smsManager
                .javaClass.getMethod("getSmscIdentity")
                .invoke(smsManager) as Uri
            if (i.host == null) null else i
        } catch (t: Throwable) { null }
        Rlog.d(TAG, "Got smscIdentity $smscIdentity")
        // make ref up?
        val smsc =
            if (frameworkSmsc != null) frameworkSmsc
            else if (forceSmsc != null) forceSmsc
            else {
                try {
                    Rlog.d(TAG, "Got smsc $smscIdentity // host is ${smscIdentity?.host} // ${smscIdentity?.scheme} // ${smscIdentity?.path}")
                    smscIdentity!!.host!!
                } catch(t: Throwable) {
                    try {
                        Rlog.d(TAG, "getSmscIdentity failed", t)
                        val smscStr = smsManager.smscAddress
                        val smscMatchRegex = Regex("([0-9]+)")
                        Rlog.d(TAG, "Got smsc $smscStr, match ${smscMatchRegex.find(smscStr!!)}")
                        val match = smscMatchRegex.find(smscStr!!)!!
                        match.groupValues[1]
                    } catch(t: Throwable) {
                        Rlog.d(TAG, "smscAddress failed", t)
                        null
                    }
                }
            }

        if (smsc == null) {
            Rlog.w(TAG, "No SMS centre known")
            failCb(true)
            return
        }
        // our own reference, in the message too: the framework always uses 0
        val ref = smsLock.withLock { smsRef = (smsRef + 1) and 0xff; smsRef }
        if (pdu.size > 1) pdu[1] = ref.toByte()
        val data = SipSmsEncodeSms(ref.toByte(), "+$smsc", pdu)
        val dest =
            if(smscIdentity != null)
                "sip:$smscIdentity"
            else
                "sip:+$smsc@$realm"

        // "sip:ipsmgw.lte-lguplus.co.kr",
        val msg =
            SipRequest(
                SipMethod.MESSAGE,
                dest,
                commonHeaders +
                    """
                    From: <$mySip>
                    To: <$dest>
                    P-Preferred-Identity: <$mySip>
                    Expires: 600000
                    Content-Type: application/vnd.3gpp.sms
                    Supported: sec-agree, path
                    Require: sec-agree
                    Proxy-Require: sec-agree
                    Allow: MESSAGE
                    Accept-Contact: *;+g.3gpp.smsip;require;explicit
                    Request-Disposition: no-fork
                    """.toSipHeadersMap(),
                data
            )
        val done = AtomicBoolean(false)
        val accepted = AtomicBoolean(false)
        fun finish(ok: Boolean, retryOnCellular: Boolean) {
            if (done.getAndSet(true)) return
            if (ok) successCb(ref) else failCb(retryOnCellular)
        }
        // the SMS centre confirms or refuses in a message of its own
        val confirmed = { ok: Boolean -> finish(ok, true) }
        sentSms[ref.toByte()] = confirmed
        setResponseCallback(
            msg.headers["call-id"]!![0],
            { resp: SipResponse ->
                if (resp.statusCode in 200..299) accepted.set(true)
                else if (resp.statusCode >= 300) {
                    sentSms.remove(ref.toByte(), confirmed)
                    finish(false, true)
                }
                resp.statusCode >= 200
            }
        )
        myHandler.postDelayed({
            sentSms.remove(ref.toByte(), confirmed)
            // unknown when nothing came back: no automatic second try, it could arrive twice
            finish(accepted.get(), false)
        }, 30_000)
        try {
            send(msg)
        } catch (t: Throwable) {
            Rlog.w(TAG, "Could not send the SMS", t)
            sentSms.remove(ref.toByte(), confirmed)
            finish(false, true)
        }
    }

    fun sendSmsAck(token: Int, error: Boolean): Unit {
        Rlog.d(TAG, "sending sms ack")
        val headers = smsHeadersMap.remove(token)
        if (headers == null) {
            // XXX return error?
            return
        }
        // the reference of the message being acknowledged, or the network sends it again
        val body = SipSmsEncodeAck(headers.ref)
        // do not send ack on error
        // Should we send an error report?
        if (error) {
            return
        }
        val msg =
            SipRequest(
                SipMethod.MESSAGE,
                headers.dest,
                commonHeaders +
                    """
                    Cseq: ${headers.cseq}
                    In-Reply-To: ${headers.callId}
                    Content-Type: application/vnd.3gpp.sms
                    Proxy-Require: sec-agree
                    Require: sec-agree
                    Allow: MESSAGE
                    Supported: path, gruu, sec-agree
                    Request-Disposition: no-fork
                    Accept-Contact: *;+g.3gpp.smsip
                    """.toSipHeadersMap(),
                body
            )
        // ignore response
        setResponseCallback(msg.headers["call-id"]!![0], { true })
        safeThread { send(msg) }
    }
}
