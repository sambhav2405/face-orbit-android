package com.facesorter.core

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Encryption for shared groups. The key lives only on members' phones and inside the invite. */
object GroupCrypto {
    private val random = SecureRandom()

    fun newKey(): ByteArray = ByteArray(16).also { random.nextBytes(it) }
    fun keyText(key: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(key)
    fun keyFrom(text: String): ByteArray = Base64.getUrlDecoder().decode(text).also { require(it.size == 16) }

    /** AES-GCM. `kind` is checked on opening, so the server cannot pass one sort of file off as another. */
    fun seal(key: ByteArray, plain: ByteArray, kind: String): ByteArray {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        return iv + cipher(Cipher.ENCRYPT_MODE, key, iv, kind).doFinal(plain)
    }

    fun open(key: ByteArray, data: ByteArray, kind: String): ByteArray =
        cipher(Cipher.DECRYPT_MODE, key, data.copyOfRange(0, 12), kind).doFinal(data, 12, data.size - 12)

    private fun cipher(mode: Int, key: ByteArray, iv: ByteArray, kind: String) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        updateAAD(kind.toByteArray())
    }

    /** Same photo -> same text inside one group (to skip duplicates), meaningless to the server. */
    fun fingerprint(key: ByteArray, bytes: ByteArray): String =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(bytes).joinToString("") { "%02x".format(it) }

    /**
     * Turns face numbers with a secret rotation taken from the group key. Likeness between two faces stays the same,
     * so the server can still match them, but the numbers cannot be compared with faces from anywhere else.
     */
    fun scramble(key: ByteArray, emb: FloatArray, label: String = "face-rotation"): FloatArray {
        require(emb.size == 512)
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        var block = ByteArray(0); var used = 0; var counter = 0
        fun byte(): Int {
            if (used == block.size) { block = mac.doFinal("$label-${counter++}".toByteArray()); used = 0 }
            return block[used++].toInt() and 0xFF
        }
        var v = emb.copyOf()
        repeat(3) {
            for (i in v.indices) if (byte() and 1 == 1) v[i] = -v[i]
            val order = IntArray(512) { it }
            for (i in 511 downTo 1) {
                val j = ((byte() shl 16) or (byte() shl 8) or byte()) % (i + 1)
                order[i] = order[j].also { order[j] = order[i] }
            }
            val moved = FloatArray(512) { v[order[it]] }
            var h = 1                                    // Walsh-Hadamard mixing: every number touches every other
            while (h < 512) {
                for (start in 0 until 512 step 2 * h) for (i in start until start + h) {
                    val a = moved[i]; val b = moved[i + h]
                    moved[i] = a + b; moved[i + h] = a - b
                }
                h *= 2
            }
            val scale = (1.0 / Math.sqrt(512.0)).toFloat()
            for (i in moved.indices) moved[i] *= scale
            v = moved
        }
        return v
    }

    /** Scrambled face numbers, 512 signed bytes per face. Several faces (views of one person) are joined. */
    /**
     * The server compares raw numbers at one fixed limit (0.45) and cannot know which model made them.
     * SFace numbers therefore use their own secret rotation, so they never match numbers from the other model, and
     * carry one extra value (+ for a member, - for a face in a photo) that raises the limit between them to SFace's
     * equal of 0.45, which is 0.53. SFace leaves places 128..511 empty, so place 511 is free for it.
     */
    private fun forServer(emb: FloatArray, member: Boolean): FloatArray {
        val c = 0.052f
        val v = FloatArray(512) { emb[it] * kotlin.math.sqrt(1 - c) }
        v[511] = if (member) kotlin.math.sqrt(c) else -kotlin.math.sqrt(c)
        return v
    }

    fun faceText(key: ByteArray, faces: List<FloatArray>, member: Boolean = true): String {
        val out = ByteArray(512 * faces.size)
        faces.forEachIndexed { n, f ->
            val s = if (FaceEngine.sfaceScale) scramble(key, forServer(f, member), "face-rotation-sface") else scramble(key, f)
            for (i in 0 until 512) out[n * 512 + i] = Math.round(s[i] * 500f).coerceIn(-127, 127).toByte()
        }
        return Base64.getEncoder().encodeToString(out)
    }

    /** An invite is "CODE.KEY", alone or after the '#' of a link. */
    fun parseInvite(text: String): Pair<String, ByteArray>? {
        val m = Regex("([2-9A-HJKMNP-Za-hjkmnp-z]{12})\\.([A-Za-z0-9_-]{22})(?![A-Za-z0-9_-])").find(text) ?: return null
        return try { m.groupValues[1].uppercase() to keyFrom(m.groupValues[2]) } catch (_: Exception) { null }
    }

    fun invite(code: String, key: ByteArray) = "$code.${keyText(key)}"
}

/** Keys made from the password on the phone: `auth` proves who you are, `vault` locks your group list and stays here. */
class AccountKeys(val user: String, val auth: String, val vault: ByteArray) {
    companion object {
        fun from(user: String, password: String): AccountKeys {
            val u = user.trim().lowercase()
            val spec = javax.crypto.spec.PBEKeySpec(password.toCharArray(), "faceorbit:$u".toByteArray(), 210_000, 512)
            val all = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return AccountKeys(u, Base64.getUrlEncoder().withoutPadding().encodeToString(all.copyOfRange(0, 32)), all.copyOfRange(32, 64))
        }
    }
}

class GroupError(val status: Int, message: String) : IOException(message)

class UploadResult(val id: String, val duplicate: Boolean)
class RemotePhoto(val id: String, val thumb: ByteArray, val own: Boolean, val video: Int = 0)
class PhotoPage(val photos: List<RemotePhoto>, val next: String?)

/** Calls to the group server. Blocking: use from a background thread. */
class GroupApi(private val server: String, private val token: String? = null) {

    private fun call(method: String, path: String, body: ByteArray? = null): ByteArray {
        val c = URL(server.trimEnd('/') + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15_000
            c.readTimeout = 60_000
            c.useCaches = false
            c.instanceFollowRedirects = false
            token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/octet-stream")
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val status = c.responseCode
            if (status in 200..299) return c.inputStream.use { it.readBytes() }
            val text = c.errorStream?.use { it.readBytes().decodeToString() } ?: ""
            val message = try { JSONObject(text).getString("error") } catch (_: Exception) { "Server error $status" }
            throw GroupError(status, message)
        } finally {
            c.disconnect()
        }
    }

    private fun json(method: String, path: String, body: JSONObject? = null) =
        JSONObject(call(method, path, body?.toString()?.toByteArray()).decodeToString())

    fun create(options: JSONObject, account: AccountKeys? = null): JSONObject =
        json("POST", "/v1/groups", if (account == null) options else options.put("user", account.user).put("auth", account.auth))

    private fun who(a: AccountKeys) = JSONObject().put("user", a.user).put("auth", a.auth)
    fun signUp(a: AccountKeys) { json("POST", "/v1/account/new", who(a)) }

    /** Returns the saved group list (decrypted), or null if nothing is saved yet. */
    fun logIn(a: AccountKeys): String? {
        val r = json("POST", "/v1/account/login", who(a))
        if (r.isNull("vault")) return null
        return String(GroupCrypto.open(a.vault, Base64.getDecoder().decode(r.getString("vault")), "vault"))
    }

    fun saveVault(a: AccountKeys, text: String) {
        json("POST", "/v1/account/vault", who(a).put("vault", Base64.getEncoder().encodeToString(GroupCrypto.seal(a.vault, text.toByteArray(), "vault"))))
    }

    fun deleteAccount(a: AccountKeys) {
        do { val r = json("POST", "/v1/account/delete", who(a)) } while (r.optBoolean("more"))
    }

    fun join(code: String, name: String, sealedSelfie: ByteArray, key: ByteArray, views: List<FloatArray>): JSONObject =
        json("POST", "/v1/join", JSONObject().put("code", code).put("name", name)
            .put("selfie", Base64.getEncoder().encodeToString(sealedSelfie)).put("emb", GroupCrypto.faceText(key, views)))

    fun info(): JSONObject = json("GET", "/v1/group")
    fun change(settings: JSONObject): JSONObject = json("POST", "/v1/group", settings)
    fun approve(memberId: String, key: ByteArray, views: List<FloatArray>) { json("POST", "/v1/members/$memberId/approve", JSONObject().put("emb", GroupCrypto.faceText(key, views))) }
    fun allowUpload(memberId: String, yes: Boolean) { json("POST", "/v1/members/$memberId", JSONObject().put("canUpload", yes)) }

    fun removeMember(memberId: String, withPhotos: Boolean) {
        do { val r = json("DELETE", "/v1/members/$memberId" + if (withPhotos) "?photos=1" else "") } while (r.optBoolean("more"))
    }

    fun deleteGroup() {
        do { val r = json("DELETE", "/v1/group") } while (r.optBoolean("more"))
    }

    fun setMyFace(key: ByteArray, views: List<FloatArray>) { json("POST", "/v1/me/face", JSONObject().put("emb", GroupCrypto.faceText(key, views))) }

    /** Compares my face with every photo already in the group (the server does it a page at a time). */
    fun findMe() {
        var rounds = 0
        while (!json("POST", "/v1/me/match", JSONObject()).optBoolean("done") && ++rounds < 200) Unit
    }

    fun upload(key: ByteArray, original: ByteArray, jpeg: ByteArray, thumbJpeg: ByteArray, faces: List<FloatArray>): UploadResult {
        val meta = JSONObject()
            .put("hash", GroupCrypto.fingerprint(key, original))
            .put("thumb", Base64.getEncoder().encodeToString(GroupCrypto.seal(key, thumbJpeg, "thumb")))
            .put("faces", org.json.JSONArray().also { a -> faces.take(60).forEach { a.put(GroupCrypto.faceText(key, listOf(it), member = false)) } })
            .toString().toByteArray()
        val sealed = GroupCrypto.seal(key, jpeg, "photo")
        val body = ByteArrayOutputStream(4 + meta.size + sealed.size)
        DataOutputStream(body).apply { writeInt(meta.size); write(meta); write(sealed); flush() }
        val r = JSONObject(call("POST", "/v1/photos", body.toByteArray()).decodeToString())
        return UploadResult(r.getString("id"), r.optBoolean("duplicate"))
    }

    /** The first piece of a video, with its small picture. `sealed` is already encrypted. */
    fun startVideo(key: ByteArray, hash: String, parts: Int, thumbJpeg: ByteArray, sealed: ByteArray): UploadResult {
        val meta = JSONObject().put("hash", hash).put("video", parts).put("faces", org.json.JSONArray())
            .put("thumb", Base64.getEncoder().encodeToString(GroupCrypto.seal(key, thumbJpeg, "thumb"))).toString().toByteArray()
        val body = ByteArrayOutputStream(4 + meta.size + sealed.size)
        DataOutputStream(body).apply { writeInt(meta.size); write(meta); write(sealed); flush() }
        val r = JSONObject(call("POST", "/v1/photos", body.toByteArray()).decodeToString())
        return UploadResult(r.getString("id"), r.optBoolean("duplicate"))
    }

    fun videoPart(id: String, k: Int, sealed: ByteArray) { call("POST", "/v1/photos/$id/part?n=$k", sealed) }
    fun videoBytes(id: String, k: Int): ByteArray = call("GET", "/v1/photos/$id?part=$k")

    fun photos(key: ByteArray, onlyMine: Boolean, before: String?): PhotoPage {
        val q = listOfNotNull(if (onlyMine) "mine=1" else null, before?.let { "before=$it" }).joinToString("&")
        val r = json("GET", "/v1/photos" + if (q.isEmpty()) "" else "?$q")
        val a = r.getJSONArray("photos")
        val list = (0 until a.length()).map { i ->
            val p = a.getJSONObject(i)
            val thumb = try { GroupCrypto.open(key, Base64.getDecoder().decode(p.getString("thumb")), "thumb") } catch (_: Exception) { ByteArray(0) }
            RemotePhoto(p.getString("id"), thumb, p.optBoolean("own"), p.optInt("video"))
        }
        return PhotoPage(list, if (r.isNull("next")) null else r.getString("next"))
    }

    fun photo(key: ByteArray, id: String): ByteArray = GroupCrypto.open(key, call("GET", "/v1/photos/$id"), "photo")
    fun deletePhoto(id: String) { json("DELETE", "/v1/photos/$id") }
    fun report(id: String, reason: String) { json("POST", "/v1/photos/$id/report", JSONObject().put("reason", reason)) }
}
