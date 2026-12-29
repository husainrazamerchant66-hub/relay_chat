package com.example.calls

import android.content.Context
import android.content.Intent
import android.os.Bundle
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_zego_call)

        if (!ZegoConfig.isConfigured) {
            Toast.makeText(
                this,
                getString(R.string.zego_config_missing),
                Toast.LENGTH_LONG
            ).show()
            finish()
            return
        }

        val chatId = intent.getStringExtra(EXTRA_CHAT_ID)?.trim().orEmpty()
        val userId = intent.getStringExtra(EXTRA_USER_ID)?.trim().orEmpty()
        val userName = intent.getStringExtra(EXTRA_USER_NAME)?.trim().orEmpty()
            .ifEmpty { "Relay User" }
        val callType = CallType.fromWire(intent.getStringExtra(EXTRA_CALL_TYPE))
        val isVideo = callType == CallType.VIDEO
        isGroupCall = intent.getBooleanExtra(EXTRA_IS_GROUP, false)
        isCaller = intent.getBooleanExtra(EXTRA_IS_CALLER, false)
        callRecordId = intent.getStringExtra(EXTRA_CALL_RECORD_ID)?.takeIf { it.isNotBlank() }

        if (chatId.isEmpty() || userId.isEmpty()) {
            finish()
            return
        }

        if (savedInstanceState == null) {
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
                ZegoConfig.appId,
                ZegoConfig.appSign,
                userId,
                userName,
                chatId,
                config
            )

            supportFragmentManager.beginTransaction()
                .replace(R.id.zego_call_fragment_container, fragment)
                .commitNow()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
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
                putExtra(EXTRA_CHAT_ID, chatId)
                putExtra(EXTRA_USER_ID, userId)
                putExtra(EXTRA_USER_NAME, userName)
                putExtra(EXTRA_CALL_TYPE, callType.wireValue)
                putExtra(EXTRA_IS_GROUP, isGroup)
                putExtra(EXTRA_IS_CALLER, isCaller)
            }
        }
    }
}
