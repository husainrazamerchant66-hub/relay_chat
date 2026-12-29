package com.example.calls

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.R
import com.example.data.CallType
import com.example.data.SecureSessionStore
import com.example.data.SupabaseClient
import com.zegocloud.uikit.prebuilt.call.ZegoUIKitPrebuiltCallConfig
import com.zegocloud.uikit.prebuilt.call.ZegoUIKitPrebuiltCallFragment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ZegoCallActivity : AppCompatActivity() {

    private var callRecordId: String? = null
    private var isGroupCall: Boolean = false
    private var isCaller: Boolean = false
    private var callLaunchedSuccessfully: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_zego_call)

        findViewById<Button>(R.id.zego_error_close_button)?.setOnClickListener {
            finish()
        }

        val appId = ZegoConfig.appId
        val appSign = ZegoConfig.appSign
        if (appId <= 0L || appSign.isBlank() || appSign.contains("YOUR_ZEGO", ignoreCase = true)) {
            val msg = getString(R.string.zego_config_missing) +
                "\n(appID=$appId, appSignLength=${appSign.length})"
            Toast.makeText(this, getString(R.string.zego_config_missing), Toast.LENGTH_LONG).show()
            showErrorOverlay(msg)
            return
        }

        val rawChatId = intent.getStringExtra(EXTRA_CHAT_ID)
        val rawUserId = intent.getStringExtra(EXTRA_USER_ID)
        val sanitizedCallId = ZegoConfig.sanitizeId(rawChatId)
        val sanitizedUserId = ZegoConfig.sanitizeId(rawUserId)
        val userName = intent.getStringExtra(EXTRA_USER_NAME)?.trim().orEmpty()
            .ifEmpty { "Relay User" }
        val callType = CallType.fromWire(intent.getStringExtra(EXTRA_CALL_TYPE))
        val isVideo = callType == CallType.VIDEO
        isGroupCall = intent.getBooleanExtra(EXTRA_IS_GROUP, false)
        isCaller = intent.getBooleanExtra(EXTRA_IS_CALLER, false)
        callRecordId = intent.getStringExtra(EXTRA_CALL_RECORD_ID)?.takeIf { it.isNotBlank() }

        if (sanitizedCallId.isEmpty() || sanitizedUserId.isEmpty()) {
            val msg = "Invalid call identifiers after sanitization " +
                "(callID='$sanitizedCallId', userID='$sanitizedUserId')."
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            showErrorOverlay(msg)
            return
        }

        if (savedInstanceState == null) {
            try {
                val config = when {
                    isGroupCall && isVideo -> ZegoUIKitPrebuiltCallConfig.groupVideoCall()
                    isGroupCall -> ZegoUIKitPrebuiltCallConfig.groupVoiceCall()
                    isVideo -> ZegoUIKitPrebuiltCallConfig.oneOnOneVideoCall()
                    else -> ZegoUIKitPrebuiltCallConfig.oneOnOneVoiceCall()
                }.apply {
                    turnOnCameraWhenJoining = isVideo
                    turnOnMicrophoneWhenJoining = true
                }

                val fragment = ZegoUIKitPrebuiltCallFragment.newInstance(
                    appId,
                    appSign,
                    sanitizedUserId,
                    userName,
                    sanitizedCallId,
                    config
                )

                supportFragmentManager.beginTransaction()
                    .replace(R.id.zego_call_fragment_container, fragment)
                    .commitNow()
                callLaunchedSuccessfully = true
            } catch (t: Throwable) {
                callLaunchedSuccessfully = false
                val details = buildString {
                    append(t::class.java.simpleName)
                    val msg = t.message?.takeIf { it.isNotBlank() }
                    if (msg != null) {
                        append(": ")
                        append(msg)
                    }
                    t.cause?.let { cause ->
                        append("\nCaused by: ")
                        append(cause::class.java.simpleName)
                        cause.message?.takeIf { it.isNotBlank() }?.let {
                            append(": ")
                            append(it)
                        }
                    }
                }
                Log.e(TAG, "Failed to launch Zego call fragment", t)
                Toast.makeText(this, details, Toast.LENGTH_LONG).show()
                showErrorOverlay(details)
            }
        } else {
            callLaunchedSuccessfully = true
        }
    }

    private fun showErrorOverlay(message: String) {
        findViewById<View>(R.id.zego_call_fragment_container)?.visibility = View.GONE
        findViewById<TextView>(R.id.zego_error_message)?.text = message
        findViewById<View>(R.id.zego_error_container)?.visibility = View.VISIBLE
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing && callLaunchedSuccessfully) {
            val recordId = callRecordId
            val shouldMarkEnded = !recordId.isNullOrBlank() && (!isGroupCall || isCaller)
            if (shouldMarkEnded) {
                val appContext = applicationContext
                cleanupScope.launch {
                    runCatching {
                        val supabase = SupabaseClient(SecureSessionStore(appContext))
                        if (supabase.isConfigured) {
                            supabase.updateCallStatus(recordId, "ended")
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "ZegoCallActivity"
        private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private const val EXTRA_CALL_RECORD_ID = "extra_call_record_id"
        private const val EXTRA_CHAT_ID = "extra_chat_id"
        private const val EXTRA_USER_ID = "extra_user_id"
        private const val EXTRA_USER_NAME = "extra_user_name"
        private const val EXTRA_CALL_TYPE = "extra_call_type"
        private const val EXTRA_IS_GROUP = "extra_is_group"
        private const val EXTRA_IS_CALLER = "extra_is_caller"

        fun createIntent(
            context: Context,
            callRecordId: String?,
            chatId: String,
            userId: String,
            userName: String,
            callType: CallType,
            isGroup: Boolean,
            isCaller: Boolean
        ): Intent {
            return Intent(context, ZegoCallActivity::class.java).apply {
                putExtra(EXTRA_CALL_RECORD_ID, callRecordId)
                putExtra(EXTRA_CHAT_ID, ZegoConfig.sanitizeId(chatId))
                putExtra(EXTRA_USER_ID, ZegoConfig.sanitizeId(userId))
                putExtra(EXTRA_USER_NAME, userName.trim().ifEmpty { "Relay User" })
                putExtra(EXTRA_CALL_TYPE, callType.wireValue)
                putExtra(EXTRA_IS_GROUP, isGroup)
                putExtra(EXTRA_IS_CALLER, isCaller)
            }
        }
    }
}
