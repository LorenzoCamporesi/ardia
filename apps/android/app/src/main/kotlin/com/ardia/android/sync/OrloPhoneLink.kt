package com.ardia.android.sync

import android.content.Context
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.ardia.mobile.OrloPhonePairing
import com.ardia.mobile.OrloVaultOffer
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal class OrloPairingCode private constructor(
    val origin: String,
    val id: String,
    val phone: String,
    val key: String,
) {
    companion object {
        private const val PREFIX = "orlo-pair-v1."

        fun parse(text: String, expectedOrigin: String): OrloPairingCode? = runCatching {
            require(text.length <= 2048 && text.startsWith(PREFIX))
            val encoded = text.removePrefix(PREFIX)
            val doc = JSONObject(Base64.getUrlDecoder().decode(encoded).toString(Charsets.UTF_8))
            val origin = doc.getString("origin")
            require(origin == expectedOrigin && origin == OrloSyncServer.normalize(origin))
            OrloPairingCode(origin, checkedId(doc, "id"), checkedId(doc, "phone"), checkedId(doc, "key"))
        }.getOrNull()
    }
}

private fun validId(value: String): Boolean {
    if (value.length != 43) return false
    val decoded = runCatching { Base64.getUrlDecoder().decode(value) }.getOrNull() ?: return false
    return try {
        decoded.size == 32 && Base64.getUrlEncoder().withoutPadding().encodeToString(decoded) == value
    } finally {
        decoded.fill(0)
    }
}

private fun checkedId(doc: JSONObject, field: String): String = doc.getString(field).also {
    require(validId(it))
}

private fun newToken(): String {
    val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
    return try { Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) } finally { bytes.fill(0) }
}

internal class OrloPhoneLink(private val context: Context, internal val origin: String) {
    private val store = OrloPhoneCredentialStore(context.applicationContext, origin)
    private val http = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    internal suspend fun <T> withNativeCredential(
        run: suspend (root: String, origin: String, account: String, token: String, epoch: ULong, key: ByteArray) -> T,
    ): T = withContext(Dispatchers.IO) {
        val credential = store.read() ?: error("Pair this device first.")
        check(credential.optBoolean("connected"))
        val key = Base64.getUrlDecoder().decode(checkedId(credential, "key"))
        try {
            run(
                File(context.noBackupFilesDir, "orlo-saved-links").absolutePath,
                origin, checkedId(credential, "account"), checkedId(credential, "token"),
                credential.getLong("epoch").toULong(), key,
            )
        } finally {
            key.fill(0)
        }
    }

    suspend fun syncLinks(command: JSONObject): JSONObject = withNativeCredential { root, localOrigin, account, token, epoch, key ->
        JSONObject(com.ardia.mobile.orloSyncLinks(root, localOrigin, account, token, epoch, key, command.toString()))
    }

    suspend fun browserDataSettings(change: JSONObject? = null): JSONObject =
        withNativeCredential { root, localOrigin, account, token, epoch, key ->
            JSONObject(com.ardia.mobile.orloBrowserDataSettings(root, localOrigin, account, token, epoch, key, change?.toString()))
        }

    suspend fun readOpenTabs(profile: String?, refresh: Boolean): JSONObject =
        withNativeCredential { root, localOrigin, account, token, epoch, key ->
            JSONObject(com.ardia.mobile.orloReadOpenTabs(root, localOrigin, account, token, epoch, key, profile, refresh))
        }

    suspend fun profileLink(profile: String, action: String = "read", code: String? = null): String? =
        withNativeCredential { root, localOrigin, account, token, epoch, key ->
            val command = JSONObject().put("action", action).apply { if (code != null) put("code", code) }
            val result = com.ardia.mobile.orloProfileLink(root, localOrigin, account, token, epoch, key, profile, command.toString())
            org.json.JSONTokener(result).nextValue() as? String
        }

    suspend fun syncBookmarks(bookmarks: com.ardia.mobile.Bookmarks, profile: String?): String =
        withNativeCredential { root, localOrigin, account, token, epoch, key ->
            org.json.JSONTokener(bookmarks.orloSyncProfile(root, localOrigin, account, token, epoch, key, profile, false)).nextValue() as String
        }

    suspend fun state(): String? = withContext(Dispatchers.IO) {
        store.read()?.let { if (it.optBoolean("connected")) "connected" else "pending" }
    }

    suspend fun run(
        code: OrloPairingCode,
        compare: suspend (String) -> Unit,
    ) {
        require(code.origin == origin && origin.isNotEmpty())
        check(withContext(Dispatchers.IO) { store.read() == null }) { "This installation already has an account or a pending pairing." }
        val path = "/pairings/${code.id}"
        val end = SystemClock.elapsedRealtime() + 300_000
        OrloPhonePairing.fromCode(origin, code.id, code.key).use { peer ->
            sendFrame(path, code.phone, 1, peer.firstFrame())
            val compareCode = peer.verifyDesktop(frame(path, code.phone, 1, end))
            compare(compareCode)
            check(SystemClock.elapsedRealtime() < end) { "This pairing code has expired." }
            val claim = newToken()
            sendFrame(path, code.phone, 2, peer.confirmCode(claim))
            val offer: OrloVaultOffer = peer.readVault(frame(path, code.phone, 2, end))
            try {
                check(validId(offer.accountId) && offer.vaultKey.size == 32 && offer.keyEpoch > 0uL)
                val pending = JSONObject()
                    .put("account", offer.accountId)
                    .put("epoch", offer.keyEpoch.toLong())
                    .put("key", Base64.getUrlEncoder().withoutPadding().encodeToString(offer.vaultKey))
                    .put("token", newToken())
                    .put("pairing", code.id)
                    .put("phone", code.phone)
                    .put("claim", claim)
                withContext(Dispatchers.IO) { store.write(pending) }
                finish(pending)
            } finally {
                offer.vaultKey.fill(0)
            }
        }
    }

    suspend fun finishPending() {
        val pending = withContext(Dispatchers.IO) { store.read() } ?: error("No pending pairing.")
        if (!pending.optBoolean("connected")) finish(pending)
    }

    suspend fun discardUnclaimed() {
        val pending = withContext(Dispatchers.IO) { store.read() } ?: return
        check(!pending.optBoolean("connected")) { "This device is already paired." }
        val token = checkedId(pending, "token")
        try {
            request("/devices", token, null, 200).getJSONArray("devices")
            finish(pending)
        } catch (rejected: PairingHttpError) {
            if (rejected.status != 401) throw rejected
            withContext(Dispatchers.IO) { store.removePending() }
        }
    }

    private suspend fun finish(pending: JSONObject) {
        val id = checkedId(pending, "pairing")
        val role = checkedId(pending, "phone")
        val token = checkedId(pending, "token")
        val account = checkedId(pending, "account")
        val epoch = pending.getLong("epoch")
        val claim = JSONObject()
            .put("claim_secret", checkedId(pending, "claim"))
            .put("device_name", "Volta Android")
            .put("device_token", token)
        val receipt = try {
            request("/pairings/$id/claim", role, claim, 201)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (problem: Exception) {
            try {
                request("/devices", token, null, 200).getJSONArray("devices")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                throw problem
            }
            null
        }
        if (receipt != null) {
            check(checkedId(receipt, "account_id") == account && receipt.getLong("key_epoch") == epoch) {
                "The server returned a different account or vault version."
            }
            pending.put("device", checkedId(receipt, "device_id"))
        }
        pending.remove("phone")
        pending.remove("claim")
        pending.remove("pairing")
        pending.put("connected", true)
        withContext(Dispatchers.IO) { store.write(pending) }
    }

    private suspend fun sendFrame(path: String, role: String, sequence: Int, bytes: ByteArray) {
        request("$path/frames", role, JSONObject().put("sequence", sequence).put("body", Base64.getEncoder().encodeToString(bytes)), 204)
    }

    private suspend fun frame(path: String, role: String, sequence: Int, end: Long): ByteArray {
        while (SystemClock.elapsedRealtime() < end) {
            val frames = request("$path/frames?after=${sequence - 1}", role, null, 200).getJSONArray("frames")
            for (index in 0 until frames.length()) {
                val frame = frames.getJSONObject(index)
                if (frame.getInt("sequence") == sequence) {
                    return Base64.getDecoder().decode(frame.getString("body"))
                }
            }
            delay(1000)
        }
        error("This pairing code has expired.")
    }

    private suspend fun request(path: String, token: String, body: JSONObject?, expected: Int): JSONObject =
        withContext(Dispatchers.IO) {
            require(validId(token))
            val builder = Request.Builder().url("$origin/api/v1$path")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer $token")
            if (body != null) builder.post(body.toString().toRequestBody("application/json".toMediaType()))
            http.newCall(builder.build()).execute().use { reply ->
                if (reply.code != expected) throw PairingHttpError(reply.code)
                if (expected == 204) return@use JSONObject()
                val source = reply.body?.source() ?: error("The server sent an empty reply.")
                check(!source.request(14_001)) { "The server reply was too large." }
                JSONObject(source.readUtf8())
            }
        }
}

private class PairingHttpError(val status: Int) : IllegalStateException("The Volta server declined pairing.")

private class OrloPhoneCredentialStore(context: Context, origin: String) {
    private val scope = MessageDigest.getInstance("SHA-256").digest(origin.toByteArray())
    private val file = File(context.noBackupFilesDir, "orlo-link/${Base64.getUrlEncoder().withoutPadding().encodeToString(scope)}.sealed")

    private fun key(create: Boolean): SecretKey {
        val db = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val entry = db.getEntry("Volta Account Pairing v1", null) as? KeyStore.SecretKeyEntry
        if (entry != null) return entry.secretKey
        check(create) { "Volta couldn't unlock this device credential." }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("Volta Account Pairing v1",
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build())
            generateKey()
        }
    }

    fun read(): JSONObject? {
        if (!file.exists()) return null
        val bytes = DurableFile.read(file, 8192) ?: error("Volta couldn't read the protected account.")
        check(bytes.size > 29 && bytes[0] == 1.toByte())
        val clear = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 1, 12))
            updateAAD(scope)
            doFinal(bytes, 13, bytes.size - 13)
        }
        return try { JSONObject(clear.toString(Charsets.UTF_8)) } finally { clear.fill(0) }
    }

    fun removePending() {
        check(read()?.optBoolean("connected") != true)
        check(DurableFile.remove(file))
    }

    fun write(doc: JSONObject) {
        val clear = doc.toString().toByteArray(Charsets.UTF_8)
        try {
            val box = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.ENCRYPT_MODE, key(true))
                updateAAD(scope)
                val sealed = doFinal(clear)
                check(iv.size == 12)
                byteArrayOf(1) + iv + sealed
            }
            check(DurableFile.write(file, box)) { "Couldn't save the protected account on this phone." }
        } finally {
            clear.fill(0)
        }
    }
}
