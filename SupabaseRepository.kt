package com.proca.launcher.auth

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.proca.launcher.data.ProcaConfig
import com.proca.launcher.data.SchoolInfo
import com.proca.launcher.data.StudentSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class SupabaseRepository(context: Context) {
    private val client = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val prefs = EncryptedSharedPreferences.create(
        context,
        "proca_secure_session",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    private fun request(path: String, method: String = "GET", body: JSONObject? = null, bearer: String? = null): JSONObject {
        val builder = Request.Builder().url(ProcaConfig.SUPABASE_URL + path)
            .header("apikey", ProcaConfig.SUPABASE_ANON_KEY)
            .header("Accept", "application/json")
        if (bearer != null) builder.header("Authorization", "Bearer $bearer")
        else builder.header("Authorization", "Bearer ${ProcaConfig.SUPABASE_ANON_KEY}")
        when (method) {
            "POST" -> builder.post((body ?: JSONObject()).toString().toRequestBody(jsonType))
            "PATCH" -> builder.patch((body ?: JSONObject()).toString().toRequestBody(jsonType))
            else -> builder.get()
        }
        client.newCall(builder.build()).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val message = runCatching { JSONObject(raw).optString("msg").ifBlank { JSONObject(raw).optString("message").ifBlank { JSONObject(raw).optString("error_description").ifBlank { raw } } } }.getOrDefault(raw)
                throw IllegalStateException(message.ifBlank { "Supabase request failed (${response.code})" })
            }
            return if (raw.startsWith("[")) JSONObject().put("_array", JSONArray(raw)) else if (raw.isBlank()) JSONObject() else JSONObject(raw)
        }
    }

    suspend fun signIn(email: String, password: String, schoolId: String): StudentSession = withContext(Dispatchers.IO) {
        val token = request("/auth/v1/token?grant_type=password", "POST", JSONObject().put("email", email).put("password", password))
        val user = token.optJSONObject("user") ?: throw IllegalStateException("Supabase did not return a user.")
        val access = token.optString("access_token")
        val refresh = token.optString("refresh_token")
        if (access.isBlank() || refresh.isBlank()) throw IllegalStateException("Supabase did not return a valid session.")
        val uid = user.optString("id")
        val memberships = request("/rest/v1/memberships?select=id,role,student_identifier,is_active&user_id=eq.${enc(uid)}&school_id=eq.${enc(schoolId)}&is_active=eq.true", bearer = access).optJSONArray("_array") ?: JSONArray()
        var studentIdentifier = ""
        var isStudent = false
        for (i in 0 until memberships.length()) {
            val row = memberships.getJSONObject(i)
            if (row.optString("role") == "student") {
                isStudent = true
                studentIdentifier = row.optString("student_identifier")
                break
            }
        }
        if (!isStudent) throw IllegalStateException("This account is not an active student at this school. Ask your school administrator for access.")
        val profileRows = request("/rest/v1/profiles?select=full_name&id=eq.${enc(uid)}&limit=1", bearer = access).optJSONArray("_array")
        val profileName = profileRows?.optJSONObject(0)?.optString("full_name").orEmpty()
        val metadata = user.optJSONObject("user_metadata")
        val displayName = profileName.ifBlank { metadata?.optString("full_name").orEmpty() }
            .ifBlank { studentIdentifier }.ifBlank { email.substringBefore("@") }
        val session = StudentSession(uid, user.optString("email", email), displayName, access, refresh,
            System.currentTimeMillis() + token.optLong("expires_in", 3600) * 1000)
        saveSession(session)
        session
    }

    suspend fun restoreSession(): StudentSession? = withContext(Dispatchers.IO) {
        val refresh = prefs.getString("refresh_token", null) ?: return@withContext null
        var access = prefs.getString("access_token", null).orEmpty()
        var expires = prefs.getLong("expires_at", 0L)
        if (access.isBlank() || expires < System.currentTimeMillis() + 60_000) {
            val refreshed = request("/auth/v1/token?grant_type=refresh_token", "POST", JSONObject().put("refresh_token", refresh))
            access = refreshed.optString("access_token")
            val newRefresh = refreshed.optString("refresh_token", refresh)
            expires = System.currentTimeMillis() + refreshed.optLong("expires_in", 3600) * 1000
            prefs.edit().putString("access_token", access).putString("refresh_token", newRefresh).putLong("expires_at", expires).apply()
        }
        val user = request("/auth/v1/user", bearer = access)
        val uid = user.optString("id")
        val email = user.optString("email")
        val savedSchoolId = prefs.getString("school_id", null) ?: return@withContext null
        val rows = request("/rest/v1/memberships?select=role,student_identifier&user_id=eq.${enc(uid)}&school_id=eq.${enc(savedSchoolId)}&is_active=eq.true", bearer = access).optJSONArray("_array") ?: JSONArray()
        var student = false
        var studentIdentifier = ""
        for (i in 0 until rows.length()) if (rows.getJSONObject(i).optString("role") == "student") {
            student = true; studentIdentifier = rows.getJSONObject(i).optString("student_identifier"); break
        }
        if (!student) { clearSession(); return@withContext null }
        val profile = request("/rest/v1/profiles?select=full_name&id=eq.${enc(uid)}&limit=1", bearer = access).optJSONArray("_array")?.optJSONObject(0)
        val name = profile?.optString("full_name").orEmpty().ifBlank { user.optJSONObject("user_metadata")?.optString("full_name").orEmpty() }.ifBlank { studentIdentifier }.ifBlank { email.substringBefore("@") }
        StudentSession(uid, email, name, access, prefs.getString("refresh_token", refresh).orEmpty(), expires)
    }

    suspend fun loadSchool(schoolId: String, deviceToken: String): SchoolInfo = withContext(Dispatchers.IO) {
        val rows = request("/rest/v1/school_branding?school_id=eq.${enc(schoolId)}&select=*,schools(name)&limit=1", bearer = deviceToken).optJSONArray("_array")
        val row = rows?.optJSONObject(0) ?: return@withContext SchoolInfo(schoolId)
        val schoolName = row.optJSONObject("schools")?.optString("name").orEmpty().ifBlank { row.optString("school_name").ifBlank { "Your School" } }
        SchoolInfo(schoolId, schoolName, row.optString("welcome_title").ifBlank { "Welcome to $schoolName" }, row.optString("tagline").ifBlank { "Managed by PROCA" }, row.optString("primary_color").ifBlank { "#1D63ED" }, row.optString("accent_color").ifBlank { "#38BDF8" })
    }

    suspend fun loadPolicy(schoolId: String, deviceToken: String): com.proca.launcher.data.AppPolicy = withContext(Dispatchers.IO) {
        val rows = request("/rest/v1/app_policies?school_id=eq.${enc(schoolId)}&is_active=eq.true&select=version,mode,allowed_packages,blocked_packages,signed_payload&order=version.desc&limit=1", bearer = deviceToken).optJSONArray("_array")
        val row = rows?.optJSONObject(0) ?: throw IllegalStateException("No active school application policy was found. Ask your school administrator to publish one.")
        fun stringSet(key: String): Set<String> {
            val a = row.optJSONArray(key) ?: row.optJSONObject("signed_payload")?.optJSONArray(key) ?: JSONArray()
            return (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) }.toSet()
        }
        com.proca.launcher.data.AppPolicy(row.optInt("version", 1), row.optString("mode", "allowlist"), stringSet("allowed_packages"), stringSet("blocked_packages"), true)
    }

    fun saveEnrollment(deviceId: String, schoolId: String, label: String) {
        prefs.edit().putString("device_id", deviceId).putString("school_id", schoolId).putString("device_label", label).apply()
    }
    fun deviceId(): String? = prefs.getString("device_id", null)
    fun schoolId(): String? = prefs.getString("school_id", null)
    fun deviceLabel(): String = prefs.getString("device_label", "PROCA Student Device") ?: "PROCA Student Device"
    fun saveDeviceToken(token: String, expiresAt: Long) { prefs.edit().putString("device_token", token).putLong("device_token_expiry", expiresAt).apply() }
    fun cachedDeviceToken(): Pair<String, Long> = (prefs.getString("device_token", "") ?: "") to prefs.getLong("device_token_expiry", 0L)
    fun saveSession(s: StudentSession) {
        prefs.edit().putString("access_token", s.accessToken).putString("refresh_token", s.refreshToken).putLong("expires_at", s.expiresAt).putString("school_id", prefs.getString("school_id", null)).apply()
    }
    fun setSchoolId(id: String) { prefs.edit().putString("school_id", id).apply() }
    fun clearSession() { prefs.edit().remove("access_token").remove("refresh_token").remove("expires_at").apply() }
    suspend fun signOut() = withContext(Dispatchers.IO) {
        val access = prefs.getString("access_token", null)
        if (!access.isNullOrBlank()) runCatching { request("/auth/v1/logout?scope=local", "POST", JSONObject(), access) }
        clearSession()
    }
    fun signOutLocal() = clearSession()
    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")
}
