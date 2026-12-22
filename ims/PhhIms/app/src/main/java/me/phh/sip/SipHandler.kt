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
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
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
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private data class smsHeaders(
    val dest: String,
    val callId: String,
    val cseq: String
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
    private val smsHeadersMap = mutableMapOf<Int, smsHeaders>()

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
        Rlog.d(TAG, "RObject() message $msg")
        if (msg is SipResponse) {
            return handleResponse(msg)
        }
        if (msg !is SipRequest) {
            // invalid message, stop trying
            Rlog.d(TAG, "Got invalid message! Closing socket (except main)")
            return false
        }

        val requestCb = cbLock.withLock { requestCallbacks[msg.method] }
        var status = 200
        // XXX default requestCb = notification?
        if (requestCb != null) {
            status = requestCb(msg)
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

    @Synchronized
    private fun closeSession(): Int {
        sessionId++
        connectedInterface = null
        imsReady = false
        fun quietly(body: () -> Unit) { try { body() } catch (t: Throwable) { } }
        if (this::plainSocket.isInitialized) quietly { plainSocket.close() }
        if (this::socket.isInitialized) quietly { socket.close() }
        if (this::serverSocket.isInitialized) quietly { serverSocket.serverSocket.close() }
        if (this::serverSocketUdp.isInitialized) quietly { serverSocketUdp.socket.close() }
        if (this::ipsecSettings.isInitialized) {
            quietly { ipsecSettings.clientSpiC.close() }
            quietly { ipsecSettings.clientSpiS.close() }
            quietly { ipsecSettings.serverSpiC?.close() }
            quietly { ipsecSettings.serverSpiS?.close() }
        }
        akaDigest = initialAkaDigest()
        registerHeaders = initialRegisterHeaders()
        commonHeaders = "".toSipHeadersMap()
        return sessionId
    }

    private fun startSession(initialDelayMs: Long) {
        val id = closeSession()
        thread {
            var delay = initialDelayMs
            var retry = 30_000L
            while (true) {
                Thread.sleep(delay)
                if (id != sessionId) return@thread
                val done = try {
                    connect(id)
                } catch (t: Throwable) {
                    Rlog.w(TAG, "SIP connection failed", t)
                    false
                }
                if (done || id != sessionId) return@thread
                imsFailureCallback?.invoke()
                Rlog.d(TAG, "Not registered, next try in ${retry / 1000}s")
                delay = retry
                retry = minOf(retry * 2, 1_800_000L)
            }
        }
    }

    /* The network drops the registration when it expires (2 hours at Free). Renew it in time with a
     * new session: the same +sip.instance replaces the old binding. Uses a wakeup alarm, as threads
     * do not run while the phone sleeps. */
    private val renewAction = "me.phh.ims.RENEW_REGISTRATION"
    private val alarmManager = ctxt.getSystemService(AlarmManager::class.java)
    private val renewWakeLock = ctxt.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PhhIms:renew")
    @Volatile private var renewSession = -1
    init {
        ctxt.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (renewSession != sessionId) return
                if (currentCall != null && !callStopped.get()) {
                    Rlog.d(TAG, "In a call, renewing the registration later")
                    scheduleRenewal(60)
                    return
                }
                Rlog.d(TAG, "Renewing the registration")
                renewWakeLock.acquire(60_000)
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
        startSession(10_000)
    }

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
            pcscfs[0] as InetAddress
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
            val found = resolved.sortedBy { if(it is Inet6Address) 0 else 1 }.firstOrNull()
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

        localAddr = lp.linkAddresses.map { it.address }.sortedBy { if(it is Inet6Address) 0 else 1 }.first()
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

        setResponseCallback(registerHeaders["call-id"]!![0], ::registerCallback)
        setRequestCallback(SipMethod.MESSAGE, ::handleSms)
        setRequestCallback(SipMethod.INVITE, ::handleCall)
        setRequestCallback(SipMethod.PRACK, ::handlePrack)
        setRequestCallback(SipMethod.CANCEL, ::handleCancel)
        setRequestCallback(SipMethod.BYE, ::handleCancel)
        setRequestCallback(SipMethod.UPDATE, ::handleUpdate)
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
                    // there can only be a single client at a time because
                    // both source and destination ports are fixed
                    val reader = client.getInputStream().sipReader()
                    val writer = client.getOutputStream()
                    while (parseMessage(reader, writer)) { }
                    client.close()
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
                        startSession(1000)
                    }
                }

                override fun onAvailable(_network: Network) {
                    Rlog.d(TAG, "Got IMS network.")
                    network = _network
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
        // 3GPP TS 24.229: 10 minutes before the end, or halfway when it is short
        val renewIn = maxOf(60L, if (expiry > 1200) expiry - 600 else expiry / 2)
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
            while (prAckWait.contains(v)) {
                prAckWaitLock.wait(1000)
            }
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

    fun handleUpdate(request: SipRequest): Int {
        val call = currentCall!!
        val ipType = if(call.rtpRemoteAddr is Inet6Address) "IP6" else "IP4"
        val allTracks = listOf(call.amrTrack, call.dtmfTrack).sorted()
        val mySdp = """
v=0
o=- 1 2 IN $ipType ${socket.gLocalAddr().hostAddress}
s=phh voice call
c=IN $ipType ${socket.gLocalAddr().hostAddress}
b=AS:38
b=RS:0
b=RR:0
t=0 0
m=audio ${call.rtpSocket.localPort} RTP/AVP ${allTracks.joinToString(" ")}
b=AS:38
b=RS:0
b=RR:0
a=rtpmap:${call.amrTrack} AMR/8000/1
a=rtpmap:${call.dtmfTrack} telephone-event/8000
a=${call.amrTrackDesc}
a=ptime:20
a=maxptime:240
a=${call.dtmfTrackDesc}
a=curr:qos local sendrecv
a=curr:qos remote sendrecv
a=des:qos mandatory local sendrecv
a=des:qos mandatory remote sendrecv
a=sendrecv
                       """.trim().toByteArray()

        currentCall = Call(
            outgoing =  call.outgoing,
            amrTrack = call.amrTrack,
            amrTrackDesc = call.amrTrackDesc,
            dtmfTrack = call.dtmfTrack,
            dtmfTrackDesc = call.dtmfTrackDesc,
            callHeaders = call.callHeaders,
            rtpRemoteAddr = call.rtpRemoteAddr,
            rtpRemotePort = call.rtpRemotePort,
            rtpSocket = call.rtpSocket,
            sdp = request.body,
            hasEarlyMedia = call.hasEarlyMedia
            )

        val reply =
            SipResponse(
                statusCode = 200,
                statusString = "OK",
                headersParam =
                request.headers.filter { (k, _) ->
                    k in listOf("cseq", "via", "from", "to", "call-id")
                } + """
                    Content-Type: application/sdp
                    Supported: 100rel, replaces, timer
                    Require: precondition
                    Call-ID: ${currentCall!!.callHeaders["call-id"]!![0]}
                """.toSipHeadersMap(),
                body = mySdp
            )
        Rlog.d(TAG, "Replying back with $reply")
        synchronized(socket.gWriter()) { socket.gWriter().write(reply.toByteArray()) }

        if(call?.outgoing == false) {
            val myHeaders2 = call.callHeaders - "rseq" - "content-type" - "require"
            val msg2 =
                SipResponse(
                    statusCode = 180,
                    statusString = "Ringing",
                    headersParam = myHeaders2
                )
            Rlog.d(TAG, "Sending $msg2")
            synchronized(socket.gWriter()) { socket.gWriter().write(msg2.toByteArray()) }
        }

        return 0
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

    private fun resetCall(outgoing: Boolean) {
        callStopped.set(false)
        callStarted.set(false)
        mediaStarted.set(false)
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

    private fun send(msg: SipMessage) {
        Rlog.d(TAG, "Sending $msg")
        synchronized(socket.gWriter()) { socket.gWriter().write(msg.toByteArray()) }
    }

    fun handleCancel(request: SipRequest): Int {
        val call = currentCall
        val callId = request.headers["call-id"]?.get(0)
        if (call != null && call.callHeaders["call-id"]?.get(0) != callId) return 481
        val answered = callStarted.get()
        callStopped.set(true)
        Rlog.d(TAG, "Cancelled call $callId")

        if (request.method == SipMethod.CANCEL && call != null && !call.outgoing && !answered) {
            safeThread {
                send(SipResponse(
                    statusCode = 487,
                    statusString = "Request Terminated",
                    headersParam = call.callHeaders - "rseq"))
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
        val hasEarlyMedia: Boolean
    )


    @SuppressLint("MissingPermission")
    fun callEncodeThread() {
        val call = currentCall!!
        safeThread {
            var sequenceNumber = 0

            val encoder = MediaCodec.createEncoderByType("audio/3gpp")
            val mediaFormat = MediaFormat.createAudioFormat("audio/3gpp", 8000, 1)
            mediaFormat.setInteger(MediaFormat.KEY_BIT_RATE, 12200)
            encoder.configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            while(!callStarted.get() && !callStopped.get()) {
                val timestamp = sequenceNumber * 160
                Thread.sleep(20)
                val rtpHeader = listOf(
                    // RTP
                    0x80, //rtp version
                    call.amrTrack, //payload type
                    (sequenceNumber shr 8), (sequenceNumber and 0xff),
                    (timestamp shr 24), ((timestamp shr 16) and 0xff), ((timestamp shr 8) and 0xff), (timestamp and 0xff),
                    0x03, 0x00, 0xd2, 0x00 //SSRC
                )
                val amrNothing = listOf(0x77, 0xc0) // CMR = 12.2kbps, F=0, FT=15=No TX/No RX, Q=1

                val buf = (rtpHeader + amrNothing).map { it.toUByte() }.toUByteArray().toByteArray()

                val dgramPacket =
                    DatagramPacket(buf, buf.size, call.rtpRemoteAddr, call.rtpRemotePort)
                call.rtpSocket.send(dgramPacket)
                sequenceNumber++
            }

            if (callStopped.get()) {
                encoder.stop()
                encoder.release()
                return@safeThread
            }

            val rnnNoise = Rnnoise()

            // DANGER: Don't open the mic before the user acknowledged opening the call!

            val minBufferSize = AudioRecord.getMinBufferSize(8000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val audioRecord = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 8000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBufferSize)

            audioRecord.startRecording()

            var firstPacket = true

            val bufferSize = ((minBufferSize + (rnnNoise.getFrameSize() - 1 )) / rnnNoise.getFrameSize()).toInt() * rnnNoise.getFrameSize()
            val buffer = ByteArray(bufferSize)
            val bufferPostRnnoise = ByteArray(bufferSize)
            while (true) {
                if (callStopped.get()) break
                val nRead = audioRecord.read(buffer,0, buffer.size)
                if (nRead <= 0) continue
                // Convert buffer from ByteArray to ShortArray
                rnnNoise.processFrame(buffer, bufferPostRnnoise)

                val inBufIdx = encoder.dequeueInputBuffer(20_000)
                if (inBufIdx < 0) continue
                val inBuf = encoder.getInputBuffer(inBufIdx)!!
                inBuf.clear()
                inBuf.put(bufferPostRnnoise, 0, nRead)

                // Fake timestamp but it is not appearing in the output stream anyway
                encoder.queueInputBuffer(inBufIdx, 0, nRead, System.nanoTime() / 1000, 0)

                val outBufInfo = MediaCodec.BufferInfo()
                while (true) {
                    val outBufIdx = encoder.dequeueOutputBuffer(outBufInfo, 0)
                    if (outBufIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (outBufIdx < 0) continue // format or buffers changed
                    val outBuf = encoder.getOutputBuffer(outBufIdx)!!

                    val encoderData = ByteArray(outBufInfo.size)
                    outBuf.get(encoderData)
                    encoder.releaseOutputBuffer(outBufIdx, false)

                    var bufPos = 0
                    while(bufPos < outBufInfo.size) {
                        val frameSize = 32 // Read from encoderData[0]

                        // Every 20ms, at 8kHz, we have 160 samples
                        val timestamp = sequenceNumber * 160
                        val rtpHeader = listOf(
                            // RTP
                            0x80, //rtp version
                            ( if(firstPacket) 0x80 else 0 ) or call.amrTrack, //payload type
                            (sequenceNumber shr 8), (sequenceNumber and 0xff),
                            (timestamp shr 24), ((timestamp shr 16) and 0xff), ((timestamp shr 8) and 0xff), (timestamp and 0xff),
                            0x03, 0x00, 0xd2, 0x00 //SSRC
                        )
                        firstPacket = false

                        val ft = (encoderData[bufPos + 0].toUInt().toInt() shr 3) and 0xf
                        val cmr = 7 // we want to announce we want the 12.2kbps profile
                        val f = 0
                        val q = 1
                        val firstByte = (cmr shl 4) or (f shl 3) or (ft shr 1)
                        val secondByte = ( (ft and 1) shl 7) or (q shl 6) or (encoderData[bufPos + 1].toUInt().toInt() shr 2)

                        val nextBytes = (1 until (frameSize - 1)).map { i ->
                            // Take 2 bits left, 6 bits right
                            val left = (encoderData[bufPos + i].toUByte().toUInt().toInt() and 0x3) shl 6
                            val right = (encoderData[bufPos + i + 1].toUByte().toUInt().toInt() shr 2) and 0x3f
                            left or right
                        }
                        // Need to know the size in **bits** to know whether we include the lastByte or not
                        // Anyway in mode = 7 = 12.2KHz, we don't.
                        //val lastByte = (encoderData[bufPos + frameSize - 1].toUByte().toUInt().toInt() and 0x3) shl 6

                        val buf = (rtpHeader + firstByte + secondByte + nextBytes /*+ lastByte*/).map { it.toUByte() }.toUByteArray().toByteArray()

                        val dgramPacket =
                            DatagramPacket(buf, buf.size, call.rtpRemoteAddr, call.rtpRemotePort)
                        call.rtpSocket.send(dgramPacket)

                        sequenceNumber++
                        bufPos += frameSize
                    }
                }
            }
            audioRecord.stop()
            audioRecord.release()
            encoder.stop()
            encoder.release()
        }
    }

    var currentCall: Call? = null
    fun acceptCall() {
        safeThread {

            val local =
                if(socket.gLocalAddr() is Inet6Address)
                    "[${socket.gLocalAddr().hostAddress}]:${serverSocket.localPort}"
                else
                    "${socket.gLocalAddr().hostAddress}:${serverSocket.localPort}"
            val sipInstance = "<urn:gsma:imei:${imei.substring(0, 8)}-${imei.substring(8, 14)}-0>"
            val transport = if (socket is SipConnectionTcp) "tcp" else "udp"
            val evolvedContact =
                """<sip:$imsi@$local;transport=$transport>;expires=600000;+sip.instance="$sipInstance";+g.3gpp.icsi-ref="urn%3Aurn-7%3A3gpp-service.ims.icsi.mmtel";+g.3gpp.smsip;+g.3gpp.mid-call;+g.3gpp.srvcc-alerting;+g.3gpp.ps2cs-srvcc-orig-pre-alerting"""

            Rlog.d(TAG, "Accepting call")
            val call = currentCall!!
            val myHeaders = call.callHeaders
            val myHeaders3 = myHeaders - "rseq" - "security-verify" + """
                Session-Expires: 900;refresher=uas
                P-Preferred-Identity: <$mySip>
                Contact: $evolvedContact
                Content-Type: application/sdp
                """.toSipHeadersMap()

            // Normally we shouldn't send again the SDP. With "precondition" feature flag, the SDP in 183 Session Progress (then updated in UPDATE) should be used instead
            // But for some yet unknown reason, I need to do it (even though it contradicts my pcaps)
            val msg3 =
                SipResponse(
                    statusCode = 200,
                    statusString = "OK",
                    headersParam = myHeaders3,
                    body = call.sdp
                )
            Rlog.d(TAG, "Sending $msg3")
            synchronized(socket.gWriter()) { socket.gWriter().write(msg3.toByteArray()) }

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
            val headers = call.callHeaders
            val mySeqCounter = reliableSequenceCounter++
            val myHeaders = headers + "RSeq: $mySeqCounter".toSipHeadersMap()
            val msg =
                SipResponse(
                    statusCode = 486,
                    statusString = "Busy Here",
                    headersParam = myHeaders
                )
            Rlog.d(TAG, "Sending $msg")
            synchronized(socket.gWriter()) { socket.gWriter().write(msg.toByteArray()) }

            callStopped.set(true)
            onCancelledCall?.invoke(Object(), "", emptyMap())
        }
    }

    fun terminateCall() {
        val call = currentCall
        val invite = outgoingInvite
        val answered = callStarted.get()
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
        if (!outgoing) onCancelledCall?.invoke(Object(), "", emptyMap())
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
    fun call(phoneNumber: String) {
        resetCall(outgoing = true)
        safeThread {

            val rtpSocket = DatagramSocket(0, localAddr)
            val fakeRtcpSocket = DatagramSocket(0, localAddr) //useless but annoying ImsMediaManager
            network.bindSocket(rtpSocket)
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
                    """.toSipHeadersMap() + generateCallId() - "p-asserted-identity"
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
            setResponseCallback(msg.headers["call-id"]!![0]) { r: SipResponse ->
                var resp = r
                var cseq = resp.headers["cseq"]!![0]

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

                resp.headers["contact"]?.getOrNull(0)?.let {
                    if (it.contains("<sip:")) remoteTarget = extractDestinationFromContact(it)
                }
                recordedRoute(resp.headers)?.let { dialogRoute = it.reversed() }

                if (cseq.contains("INVITE") && (resp.statusCode == 200 || resp.statusCode == 202)) {
                    // TODO Send UI that call started
                    // ACK C-Seq must be the same as INVITE C-Seq
                    // Extract C-Seq
                    val cseqLine = resp.headers["cseq"]!![0]
                    val cseq = cseqLine.split(" ")[0].toInt()
                    val newTo = resp.headers["to"]!![0]
                    val newFrom = resp.headers["from"]!![0]
                    val msg2 =
                        SipRequest(
                            SipMethod.ACK,
                            remoteTarget ?: to,
                            myHeaders - "content-type" + """
                                CSeq: $cseq ACK
                                To: $newTo
                                From: $newFrom
                                """.toSipHeadersMap() +
                                (dialogRoute?.let { mapOf("route" to it) } ?: emptyMap())
                        )
                    synchronized(socket.gWriter()) { socket.gWriter().write(msg2.toByteArray()) }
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
                        callStopped.set(true)
                        val code = when (resp.statusCode) {
                            486, 600 -> ImsReasonInfo.CODE_SIP_BUSY
                            404 -> ImsReasonInfo.CODE_SIP_NOT_FOUND
                            else -> ImsReasonInfo.CODE_NETWORK_REJECT
                        }
                        if (outgoingActive) notifyCallEnded(ImsReasonInfo(code, resp.statusCode, resp.statusString))
                        // The whole call failed, so drop that call-id
                        return@setResponseCallback true
                    }
                }

                if(resp.headers["rseq"]?.isNotEmpty() == true && !rseqHandled) {
                    prack(resp)
                    respInFlight = resp
                    return@setResponseCallback false
                }

                val isSdp = resp.headers["content-type"]?.get(0) == "application/sdp"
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
                    hasEarlyMedia = resp.headers["p-early-media"]?.isNotEmpty() == true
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
            Rlog.d(TAG, "Sending $msg")
            synchronized(socket.gWriter()) { socket.gWriter().write(msg.toByteArray()) }
        }
    }

    fun callDecodeThread() {
        // Receiving thread
        safeThread {
            currentCall!!.rtpSocket.soTimeout = 500
            val minBufferSize = AudioTrack.getMinBufferSize(8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val audioTrack = AudioTrack(AudioManager.STREAM_VOICE_CALL, 8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT, minBufferSize * 2, AudioTrack.MODE_STREAM)
            audioTrack.play()
            var received = 0
            var decoded = 0
            var played = 0

            val decoder = MediaCodec.createDecoderByType("audio/3gpp")
            val mediaFormat = MediaFormat.createAudioFormat("audio/3gpp", 8000, 1)
            decoder.configure(mediaFormat, null, null, 0)
            decoder.start()

            while(true) {
                if(callStopped.get()) break
                val dgramBuf = ByteArray(2048)
                val dgram = DatagramPacket(dgramBuf, dgramBuf.size)
                try {
                    currentCall!!.rtpSocket.receive(dgram)
                } catch (e: SocketTimeoutException) {
                    continue
                }
                if (dgram.length < 14) continue

                // Check RTP payload type
                val pt = dgramBuf[1].toUByte().toInt() and 0x7f
                if (pt != currentCall!!.amrTrack) continue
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
            Rlog.d(TAG, "Call audio in: $received packets, $decoded decoded, $played samples played")
            audioTrack.stop()
            audioTrack.release()
            decoder.stop()
            decoder.release()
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
    fun handleCall(request: SipRequest): Int {
        val contentType = request.headers["content-type"]?.get(0)
        if (contentType != "application/sdp") return 404
        if (currentCall != null && callStarted.get() && !callStopped.get()) return 486
        resetCall(outgoing = false)
        request.headers["contact"]?.getOrNull(0)?.let {
            if (it.contains("<sip:")) remoteTarget = extractDestinationFromContact(it)
        }
        dialogRoute = recordedRoute(request.headers)
        // all our answers must carry the same tag, or the BYE does not match the call
        val taggedTo = request.headers["to"]!!.map {
            if (it.contains(";tag=")) it else "$it;tag=${randomBytes(6).toHex()}"
        }

        val f = request.headers["from"]
        val r = Regex(".*(sip|tel):([^@]*).*")
        val m = r.find(f!![0]!!)!!.groups[2]!!.value
        Rlog.d(TAG, "Incoming call from $m")
        onIncomingCall?.invoke(Object(), m, mapOf("call-id" to request.headers["call-id"]!![0]))

        // We'll have three states:
        // - 100 Trying (this will be done by returning 100 in this function)
        // - 183 Session Progress network-wise we're ready to receive data
        // - 180 Ringing Notification's AudioTrack is playing, the user can hear its phone -- Note: Ringing doesn't give SDP
        // - 200 User has accepted the call

        val sdp = request.body.toString(Charsets.UTF_8).split("[\r\n]+".toRegex()).toList()
        Rlog.d(TAG, "Split SDP into $sdp")
        fun sdpElement(command: String): String? {
            val v = sdp.firstOrNull { it.startsWith("$command=")} ?: return null
            return v.substring(2)
        }
        val sdpConnectionData = sdpElement("c")
        val sdpOrigin = sdpElement("o")
        val sdpSessionName = sdpElement("s")
        val sdpTiming = sdpElement("t")
        val sdpBandwidth = sdpElement("b")
        val sdpMedia = sdpElement("m")

        Rlog.d(TAG, "Got sdpTiming $sdpTiming")

        if (sdpTiming != "0 0")
            Rlog.d(TAG, "Uh-oh, unknown timing mode")


        val rtpRemote = sdpConnectionData!!.split(" ")[2] //c=IN IP6 xxx
        val rtpRemoteAddr = InetAddress.getByName(rtpRemote)
        val rtpRemotePort = sdpMedia!!.split(" ")[1] //m=audio 30798 RTP/AVP 96 97 98 8 18 101 100 99

        val attributes = sdp.filter { it.startsWith("a=") }.map { it.substring(2)}

        fun lookTrackMatching(codec: String, additional: String = "", notAdditional: String = ""): Pair<Int,String>? {
            //TODO: also match on fmtp
            val maps = attributes.filter { it.startsWith("rtpmap") && it.contains(codec) }
            val matches = maps.map { m ->
                val track = m.split("[: ]+".toRegex())[1].toInt()
                val desc = m
                Pair(track, desc)
            }
            Rlog.d(TAG, "Matching $codec, got $matches")
            val matches2 = if(matches.size > 1) {
                matches.sortedBy { m ->
                    val fmtp = attributes.filter { it.startsWith("fmtp:${m.first}") }[0]
                    Rlog.d(TAG, "Matching $codec, for match $m got fmtp $fmtp")
                    if(fmtp.contains(additional))
                        0
                    else if (notAdditional.isNotEmpty() && !fmtp.contains(notAdditional))
                        1
                    else
                        2
                }
            } else {
                matches
            }
            Rlog.d(TAG, "Matching2 $codec, got $matches2")
            return matches2.firstOrNull()
        }

        fun trackRequirements(track: Int): String? {
            return attributes.firstOrNull() { it.startsWith("fmtp:$track") }
        }

        val hasEarlyMedia = request.headers["p-early-media"]?.isNotEmpty() == true

        // Look for an AMR/8000 mode
        // TODO: Select which one? SFR has two, one with mode-set=7 one without it. This would require reading the fmtp lines
        val (amrTrack, amrTrackDesc) = lookTrackMatching("AMR/8000", "octet-align=0", "octet-align=1")!!
        val amrTrackRequirements = trackRequirements(amrTrack)

        // Look for a DTMF track, use the 8000Hz-based one to match AMR timestamps
        val (dtmfTrack, dtmfTrackDesc) = lookTrackMatching("telephone-event/8000")!!

        val allTracks = listOf(amrTrack, dtmfTrack).sorted()
        // destination is sip:<owner>@realm, extract owner
        val owner = request.destination.substringAfter("sip:").substringBefore("@")

        safeThread {
            // Need to sleep a bit so that our 100 Trying is sent first. Kinda weird.
            Thread.sleep(500)
            val rtpSocket = DatagramSocket(0, localAddr)
            network.bindSocket(rtpSocket)
            rtpSocket.connect(rtpRemoteAddr, rtpRemotePort.toInt())

            val local =
                if(socket.gLocalAddr() is Inet6Address)
                    "[${socket.gLocalAddr().hostAddress}]:${serverSocket.localPort}"
                else
                    "${socket.gLocalAddr().hostAddress}:${serverSocket.localPort}"
            val sipInstance = "<urn:gsma:imei:${imei.substring(0,8)}-${imei.substring(8,14)}-0>"
            val contactTel =
                """<sip:$myTel@$local;transport=tcp>;expires=600000;+sip.instance="$sipInstance";+g.3gpp.icsi-ref="urn%3Aurn-7%3A3gpp-service.ims.icsi.mmtel";+g.3gpp.smsip;audio"""
            val mySeqCounter = reliableSequenceCounter++
            val ipType = if(socket.gLocalAddr() is Inet6Address) "IP6" else "IP4"
            val mySdp = """
v=0
o=$owner 1 2 IN $ipType ${socket.gLocalAddr().hostAddress}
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
a=$amrTrackDesc
a=ptime:20
a=maxptime:240
a=$dtmfTrackDesc
a=fmtp:$amrTrack mode-set=7;octet-align=0;max-red=0
a=fmtp:$dtmfTrack 0-15
a=curr:qos local none
a=curr:qos remote none
a=des:qos mandatory local sendrecv
a=des:qos mandatory remote sendrecv
a=conf:qos remote sendrecv
a=sendrecv
                       """.trim().toByteArray()

            val myHeaders = commonHeaders + //Require: precondition
                """
                        Contact: $contactTel
                        Allow: INVITE, ACK, CANCEL, BYE, UPDATE, REFER, NOTIFY, INFO, MESSAGE, PRACK, OPTIONS
                        Content-Type: application/sdp
                        Require: 100rel, precondition
                        RSeq: $mySeqCounter
                        P-Access-Network-Info: ${accessNetworkInfo()}
                        """.toSipHeadersMap() +
                            request.headers.filter { (k, _) -> k in listOf("cseq", "via", "from", "to", "call-id", "record-route") } +
                            ("to" to taggedTo) -
                "route" - "security-verify"

            currentCall = Call(
                outgoing = false,
                amrTrack = amrTrack,
                amrTrackDesc = amrTrackDesc,
                dtmfTrack = dtmfTrack,
                dtmfTrackDesc = dtmfTrackDesc,
                callHeaders = myHeaders - "require" - "content-type" + "Supported: 100rel, replaces, timer".toSipHeadersMap(),
                rtpRemoteAddr = rtpRemoteAddr,
                rtpRemotePort = rtpRemotePort.toInt(),
                rtpSocket =  rtpSocket,
                sdp = mySdp,
                hasEarlyMedia = hasEarlyMedia
            )

            startMedia()

            synchronized(prAckWaitLock) {
                prAckWait.add(mySeqCounter)
            }
            if (hasEarlyMedia) {
                val msg =
                    SipResponse(
                        statusCode = 183,
                        statusString = "Session Progress",
                        headersParam = myHeaders,
                        body = mySdp
                    )
                Rlog.d(TAG, "Sending $msg")
                synchronized(socket.gWriter()) { socket.gWriter().write(msg.toByteArray()) }
                waitPrack(mySeqCounter)
            }
            if (!hasEarlyMedia) {
                val myHeaders2 = myHeaders - "rseq" - "content-type" - "require" +
                    """
Supported: 100rel, replaces, timer
P-Access-Network-Info: ${accessNetworkInfo()}

""".toSipHeadersMap()
                val msg2 =
                    SipResponse(
                        statusCode = 180,
                        statusString = "Ringing",
                        headersParam = myHeaders2
                    )
                Rlog.d(TAG, "Sending $msg2")
                synchronized(socket.gWriter()) { socket.gWriter().write(msg2.toByteArray()) }
            }
        }

        // Next step is 180 Ringing, handled in the thread
        if (!hasEarlyMedia)
            return 0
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
                val dest =
                    request.headers["from"]!![0]
                        .getParams()
                        .component1()
                        .trimStart('<')
                        .trimEnd('>')
                val callId = request.headers["call-id"]!![0]
                val cseq = request.headers["cseq"]!![0]
                smsHeadersMap[token] = smsHeaders(dest, callId, cseq)
                try {
                    receivedCb(token, "3gpp", sms.pdu!!)
                } catch(t: Throwable) {
                    Rlog.d(TAG, "Failed sending SMS to framework", t);
                }
            }
            SmsType.RP_ACK_FROM_NETWORK -> {
                try {
                    onSmsStatusReportReceived?.invoke(sms.ref.toInt(), "3gpp", ByteArray(2))
                } catch(t: Throwable) {
                    Rlog.d(TAG, "Failed sending SMS ACK to framework", t)
                }
            }
            SmsType.RP_ERROR_FROM_NETWORK -> {
                Rlog.d(TAG, "SMS error from network")
            }
            else -> return 500
        }
        return 200
    }

    fun sendSms(
        smsSmsc: String?,
        pdu: ByteArray,
        ref: Int,
        successCb: (() -> Unit),
        failCb: (() -> Unit)
    ) {
        val decodableSmsc = try {
            PhoneNumberUtils.numberToCalledPartyBCD(smsSmsc, PhoneNumberUtils.BCD_EXTENDED_TYPE_CALLED_PARTY); true
        } catch (t:Throwable) { false }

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
            if (smsSmsc != null && decodableSmsc) smsSmsc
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

        // smsc
        val data = SipSmsEncodeSms(ref.toByte(), if(smsc == null) "" else "+$smsc", pdu)
        Rlog.d(TAG, "sending sms ${data.toHex()} to smsc $smsc")
        val dest =
            if(smscIdentity != null)
                "sip:$smscIdentity"
            else
                "sip:+$smsc@$realm"

        // "sip:ipsmgw.lte-lguplus.co.kr",
        val msg =
            SipRequest(
                SipMethod.MESSAGE,
                "sip:${smscIdentity ?: realm}",
                commonHeaders +
                    """
                    From: <$mySip>
                    To: <$dest>
                    P-Preferred-Identity: <$mySip>
                    P-Asserted-Identity: <$mySip>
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
        setResponseCallback(
            msg.headers["call-id"]!![0],
            { resp: SipResponse ->
                if (resp.statusCode == 200 || resp.statusCode == 202) {
                    successCb()
                } else {
                    failCb()
                }
                true
            }
        )
        Rlog.d(TAG, "Sending $msg")
        synchronized(socket.gWriter()) { socket.gWriter().write(msg.toByteArray()) }
    }

    fun sendSmsAck(token: Int, ref: Int, error: Boolean): Unit {
        Rlog.d(TAG, "sending sms ack")
        val body = SipSmsEncodeAck(ref.toByte())
        val headers = smsHeadersMap.remove(token)
        if (headers == null) {
            // XXX return error?
            return
        }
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
        Rlog.d(TAG, "Sending $msg")
        synchronized(socket.gWriter()) { socket.gWriter().write(msg.toByteArray()) }
    }
}
