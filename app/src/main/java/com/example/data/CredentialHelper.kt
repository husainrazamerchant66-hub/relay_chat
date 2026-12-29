package com.example.data

import android.app.Activity
import android.util.Log
import androidx.credentials.CreatePasswordRequest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPasswordOption
import androidx.credentials.PasswordCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException

object CredentialHelper {
    private const val TAG = "RelayCredentials"

    suspend fun savePassword(
        activity: Activity,
        username: String,
        password: String
    ): Boolean {
        if (username.isBlank() || password.isBlank()) return false
        return try {
            val manager = CredentialManager.create(activity)
            val request = CreatePasswordRequest(
                id = username,
                password = password
            )
            manager.createCredential(activity, request)
            true
        } catch (_: CreateCredentialCancellationException) {
            false
        } catch (e: CreateCredentialException) {
            Log.d(TAG, "Save password skipped: ${e.message}")
            false
        } catch (e: Throwable) {
            Log.w(TAG, "Save password error: ${e.message}")
            false
        }
    }

    suspend fun getSavedPassword(activity: Activity): Pair<String, String>? {
        return try {
            val manager = CredentialManager.create(activity)
            val request = GetCredentialRequest(listOf(GetPasswordOption()))
            val response = manager.getCredential(activity, request)
            val cred = response.credential as? PasswordCredential ?: return null
            val id = SupabaseClient.normalizeUsername(cred.id).ifBlank { cred.id.trim() }
            if (id.isBlank() || cred.password.isBlank()) null else id to cred.password
        } catch (_: NoCredentialException) {
            null
        } catch (_: GetCredentialCancellationException) {
            null
        } catch (e: GetCredentialException) {
            Log.d(TAG, "Get password unavailable: ${e.message}")
            null
        } catch (e: Throwable) {
            Log.w(TAG, "Get password error: ${e.message}")
            null
        }
    }
}
