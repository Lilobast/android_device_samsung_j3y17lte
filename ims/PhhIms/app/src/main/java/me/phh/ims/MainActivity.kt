//SPDX-License-Identifier: GPL-2.0
package me.phh.ims

import android.annotation.SuppressLint
import android.content.Context
import android.net.*
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.system.OsConstants.AF_INET
import android.system.OsConstants.AF_INET6
import android.telephony.Rlog
import android.telephony.SmsMessage
import android.telephony.TelephonyManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.net.*
import me.phh.sip.*

class MainActivity : AppCompatActivity() {
    // var na: NetworkAgent? = null

    fun updateStatus(str: String) {
        Rlog.d("PHH", str)
        runOnUiThread {
            val status = findViewById<TextView>(R.id.status)
            status.text = str + "\n" + status.text
        }
    }
    /*
        if (false) {
            val targetPhoneNumber = "XXXXXXX"

            val smsManager =
                getSystemService(SmsManager::class.java).createForSubscriptionId(subId)
            val smscStr = smsManager.smscAddress
            val smscMatchRegex = Regex("([0-9]+)")
            val smsc = smscMatchRegex.find(smscStr!!)!!.groupValues[1]

            val sms = encodeSms(smsc, targetPhoneNumber, "not hello")
            val msg4 =
                """
            MESSAGE sip:+$smsc@$realm SIP/2.0
            Via: SIP/2.0/TCP [$myAddr2]:${socketInIpsec.localPort};branch=$branch;rport
            From: <sip:$mySip>;tag=$tag
            Max-Forwards: 70
            Expires: 600000
            To: <sip:+$smsc@$realm>
            Content-Type: application/vnd.3gpp.sms
            Call-ID: $callId
            CSeq: 4 MESSAGE
            User-Agent: Xiaomi__Android_12_MIUI220208
            Security-Verify: $securityServer
            P-Preferred-Identity: <sip:$mySip>
            Route: $route
            Allow: INVITE, ACK, CANCEL, BYE, UPDATE, REFER, NOTIFY, MESSAGE, PRACK, OPTIONS
            P-Asserted-Identity: <sip:$mySip>
            Content-Length: ${sms!!.size}
            """.trimIndent()

            updateStatus("Sending SMS")
    */
    fun encodeSms(scAddress: String, destinationAddress: String, message: String): ByteArray? {
        val t = SmsMessage.getSubmitPdu(scAddress, destinationAddress, message, false)
        val pdu = t.encodedMessage
        val headerSize = 3
        val scSize = t.encodedScAddress?.size ?: 0
        val v = ByteArray(pdu.size + headerSize + scSize + 1)
        v[0] = 0
        v[1] = 0x22 // What is that?!? RP Message Reference
        v[2] = 0
        if (t.encodedScAddress != null) System.arraycopy(t.encodedScAddress, 0, v, 3, scSize)
        v[3 + scSize] = pdu.size.toByte()
        System.arraycopy(pdu, 0, v, 3 + scSize + 1, pdu.size)
        return v
    }

    fun parseSms(msg: ByteArray) {
        var currentMsg = msg.toList()
        val msgType = msg[0]
        if (msgType != 1.toByte()) return
        val msgRef = msg[1]
        currentMsg = currentMsg.drop(2)
        val originatorScLength = currentMsg[0].toInt() // Network to MS
        currentMsg = currentMsg.drop(1)

        val originatorSc = currentMsg.take(originatorScLength).toByteArray()
        currentMsg = currentMsg.drop(originatorScLength)

        val destinationLength = currentMsg[0].toInt()
        currentMsg = currentMsg.drop(1)

        val destination = currentMsg.take(destinationLength).toByteArray()
        currentMsg = currentMsg.drop(destinationLength)
        val pduSize = currentMsg[0]
        currentMsg = currentMsg.drop(1)

        // Prepend fake 0 for 0 scAddress ?!?
        val msg = SmsMessage.createFromPdu((listOf(0.toByte()) + currentMsg).toByteArray())
        Rlog.d(
            "PHH",
            "Received SMS from ${msg.originatingAddress} also ${msg.displayOriginatingAddress} val ${msg.messageBody}"
        )
        updateStatus("Received SMS from ${msg.displayOriginatingAddress} val ${msg.messageBody}")
    }

    @SuppressLint("MissingPermission")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        /*thread {
            connectIke(this)
        }*/
    }
}
