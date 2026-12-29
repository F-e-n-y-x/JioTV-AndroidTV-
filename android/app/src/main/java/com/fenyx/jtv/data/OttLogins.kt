package com.fenyx.jtv.data

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** Another Jio number of the user's, signed in for OTT only. Live TV stays on the app's own login. */
@Immutable
data class OttLogin(
    val id: String,
    val mobile: String,
    val auth: JioApiClient.AuthData,
    /** What its plan opens, as last looked up. */
    val services: List<OttProvider> = emptyList(),
    val checkedAt: Long = 0L,
    /** Jio ended this sign-in: only a new code helps. */
    val expired: Boolean = false,
) {
    /** Never the tokens: this ends up in logs. */
    override fun toString() = "OttLogin($id, services=${services.size}, expired=$expired)"
    fun has(providerId: String) = services.any { p -> p.allContentProviderIds.any { it.equals(providerId, ignoreCase = true) } }
}

/**
 * The extra OTT logins and which login each service uses. On this device only: not in backups, not synced, and
 * removed when the user signs out.
 */
object OttLogins {
    /** The app's own login (a Jio number or the JTV server). */
    const val MAIN = "main"

    @Immutable
    data class State(
        val logins: List<OttLogin> = emptyList(),
        /** Service id to login id; a service not in it is automatic. */
        val choices: Map<String, String> = emptyMap(),
    ) {
        fun choiceOf(providerId: String): String? = choices[providerId.lowercase()]?.takeIf { c -> c == MAIN || logins.any { it.id == c } }
    }

    private val LOGINS = stringPreferencesKey("ott_logins")
    private val CHOICES = stringPreferencesKey("ott_login_choices")
    private const val RECHECK_MS = 6 * 60 * 60 * 1000L

    private val renewing = ConcurrentHashMap<String, Mutex>()
    /** Service id to the login that last played it, so a token renewed mid-video comes from the same one. */
    private val lastGood = ConcurrentHashMap<String, String>()

    fun flow(context: Context): Flow<State> =
        context.applicationContext.dataStore.data.map { it[LOGINS] to it[CHOICES] }.distinctUntilChanged().map { (l, c) -> State(parseLogins(l), parseChoices(c)) }

    private suspend fun update(context: Context, change: (State) -> State) {
        context.applicationContext.dataStore.edit { p ->
            val next = change(State(parseLogins(p[LOGINS]), parseChoices(p[CHOICES])))
            p[LOGINS] = write(next.logins)
            p[CHOICES] = JSONObject(next.choices as Map<*, *>).toString()
        }
    }

    internal fun clear(p: MutablePreferences) { p.remove(LOGINS); p.remove(CHOICES); lastGood.clear() }

    /** Keeps a new sign-in; the same number again replaces the old one. [forService]: that service uses it from now on. */
    suspend fun add(context: Context, mobile: String, auth: JioApiClient.AuthData, forService: String? = null) {
        val id = idOf(mobile)
        lock(id).withLock {
            update(context) { s ->
                val new = OttLogin(id, mobile, auth, s.logins.firstOrNull { it.id == id }?.services.orEmpty())
                val logins = if (s.logins.any { it.id == id }) s.logins.map { if (it.id == id) new else it } else s.logins + new
                State(logins, if (forService == null) s.choices else s.choices + (forService.lowercase() to id))
            }
        }
        lastGood.clear()
        checkServices(context, id)
    }

    suspend fun remove(context: Context, id: String) {
        lock(id).withLock { update(context) { s -> State(s.logins.filterNot { it.id == id }, s.choices.filterValues { it != id }) } }
        lastGood.clear()
    }

    /** null = automatic. */
    suspend fun choose(context: Context, providerId: String, loginId: String?) {
        update(context) { s -> s.copy(choices = if (loginId == null) s.choices - providerId.lowercase() else s.choices + (providerId.lowercase() to loginId)) }
        lastGood.remove(providerId.lowercase())
    }

    /** Looks up what a login's plan opens. False when it couldn't be read; the last known list stays. */
    suspend fun checkServices(context: Context, id: String): Boolean {
        // "Expired" may have been a bad connection: asking again starts afresh.
        if (find(context, id)?.expired == true) update(context) { s -> s.copy(logins = s.logins.map { if (it.id == id) it.copy(expired = false) else it }) }
        val r = OttRepository.servicesOf(context, coordinator(context, id))
        if (r !is OttResult.Success) return false
        update(context) { s -> s.copy(logins = s.logins.map { if (it.id == id) it.copy(services = r.data, checkedAt = JioClock.nowMs()) else it }) }
        return true
    }

    /** Logins not looked at for some hours. */
    suspend fun recheckOld(context: Context) {
        val now = JioClock.nowMs()
        flow(context).first().logins.filter { !it.expired && now - it.checkedAt > RECHECK_MS }.forEach { checkServices(context, it.id) }
    }

    internal fun coordinator(context: Context, id: String): OttRepository.AuthCoordinator = object : OttRepository.AuthCoordinator {
        override suspend fun currentAuth(): JioApiClient.AuthData? {
            val login = find(context, id) ?: return null
            if (login.expired) return null
            return if (JioApiClient.needsRenewal(login.auth)) renew(context, id, login.auth.authToken) ?: login.auth else login.auth
        }

        override suspend fun refreshAuth(failedToken: String?): JioApiClient.AuthData? = renew(context, id, failedToken)
    }

    private suspend fun find(context: Context, id: String) = flow(context).first().logins.firstOrNull { it.id == id }

    /** One at a time per login. Not cancellable: Jio's old tokens are dead once it has sent new ones. */
    private suspend fun renew(context: Context, id: String, failedToken: String?): JioApiClient.AuthData? = withContext(NonCancellable + Dispatchers.IO) {
        lock(id).withLock {
            val login = find(context, id) ?: return@withLock null
            if (failedToken != null && login.auth.authToken != failedToken) return@withLock login.auth
            if (login.expired) return@withLock null
            val r = JioApiClient.renewLogin(login.auth, login.mobile)
            val fresh = r.getOrNull()
            if (fresh != null || r.exceptionOrNull() is JioApiClient.SessionExpiredException)
                update(context) { s -> s.copy(logins = s.logins.map { if (it.id != id) it else if (fresh != null) it.copy(auth = fresh) else it.copy(expired = true) }) }
            fresh
        }
    }

    private fun lock(id: String) = renewing.getOrPut(id) { Mutex() }

    // ── Which login plays a service ──

    internal suspend fun orderFor(context: Context, providerId: String): List<String> {
        if (FreeOtt.isFree(providerId)) return listOf(MAIN)
        val s = flow(context).first()
        if (s.logins.isEmpty()) return listOf(MAIN)
        val onMain = OttRepository.peekCachedProviders(context)?.data.orEmpty().any { p -> p.allContentProviderIds.any { it.equals(providerId, ignoreCase = true) } }
        return order(s, providerId, onMain, lastGood[providerId.lowercase()])
    }

    /** The chosen login only; automatic: the one that last played it, then every login whose plan lists the service. */
    internal fun order(s: State, providerId: String, onMain: Boolean, last: String?): List<String> {
        s.choiceOf(providerId)?.let { return listOf(it) }
        val having = listOfNotNull(MAIN.takeIf { onMain }) + s.logins.filter { !it.expired && it.has(providerId) }.map { it.id }
        return (listOfNotNull(last?.takeIf { it in having }) + having).distinct().ifEmpty { listOf(MAIN) }
    }

    /** Tries [order] until a login plays it; only "not on this plan" or a lost sign-in moves on to the next. */
    internal suspend fun <T> playWithLogins(order: List<String>, providerId: String, play: suspend (String) -> OttResult<T>): OttResult<T> {
        var first: OttResult<T>? = null
        for (login in order) {
            val r = play(login)
            if (r is OttResult.Success) { lastGood[providerId.lowercase()] = login; return r }
            val error = (r as OttResult.Failure).error
            if (error !is OttError.SubscriptionDenied && error !is OttError.AuthExpired) return first ?: r
            if (first == null) first = r
        }
        return first ?: OttResult.Failure(OttError.AuthExpired("Authentication required"))
    }

    /** The main login's services, then what the other logins add. */
    fun merge(main: List<OttProvider>, logins: List<OttLogin>): List<OttProvider> {
        val seen = main.flatMap { it.allContentProviderIds }.mapTo(HashSet()) { it.lowercase() }
        return main + logins.filter { !it.expired }.flatMap { it.services }.filter { p -> p.primaryBrowsableId?.let { seen.add(it.lowercase()) } == true }
    }

    // ── Storage ──

    internal fun idOf(mobile: String) = "m" + mobile.filter { it.isDigit() }.takeLast(10)

    internal fun write(logins: List<OttLogin>): String = JSONArray().apply {
        logins.forEach { l ->
            put(JSONObject().put("mobile", l.mobile).put("checkedAt", l.checkedAt).put("expired", l.expired)
                .put("sso", l.auth.ssoToken).put("token", l.auth.authToken).put("refresh", l.auth.refreshToken)
                .put("crmid", l.auth.crmid).put("unique", l.auth.uniqueId).put("device", l.auth.deviceId).put("user", l.auth.userId)
                .put("services", JSONArray().apply {
                    l.services.forEach { p ->
                        put(JSONObject().put("ent", p.entitlementId).put("id", p.primaryBrowsableId).put("name", p.name).put("status", p.entitlementStatus.name))
                    }
                }))
        }
    }.toString()

    internal fun parseLogins(json: String?): List<OttLogin> {
        if (json.isNullOrBlank()) return emptyList()
        val a = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val mobile = o.optString("mobile").ifEmpty { return@mapNotNull null }
            val sv = o.optJSONArray("services") ?: JSONArray()
            OttLogin(
                idOf(mobile), mobile,
                JioApiClient.AuthData(o.optString("sso"), o.optString("token"), o.optString("crmid"), o.optString("unique"), o.optString("device"), o.optString("user"), o.optString("refresh")),
                (0 until sv.length()).mapNotNull { k ->
                    val s = sv.optJSONObject(k) ?: return@mapNotNull null
                    val id = s.optString("id").ifEmpty { return@mapNotNull null }
                    OttProvider(s.optString("ent"), id, s.optString("name"), null,
                        entitlementStatus = OttEntitlementStatus.entries.firstOrNull { it.name == s.optString("status") } ?: OttEntitlementStatus.UNKNOWN)
                },
                o.optLong("checkedAt"), o.optBoolean("expired"),
            )
        }
    }

    internal fun parseChoices(json: String?): Map<String, String> {
        val o = runCatching { JSONObject(json ?: "{}") }.getOrNull() ?: return emptyMap()
        return o.keys().asSequence().associateWith { o.optString(it) }.filterValues { it.isNotEmpty() }
    }
}
