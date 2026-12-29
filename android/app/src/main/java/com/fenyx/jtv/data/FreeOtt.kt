package com.fenyx.jtv.data

import androidx.compose.runtime.Immutable

/**
 * Videos Jio gives every JioTV account, whatever its plan. Jio's directory only has raw ids for them
 * ("jiotv_News18_Bihar_Jharkhand"), so their names are written here. Jio lists some 40 more, but has let them go
 * stale: on 2026-12-29 the newest video of Aaj Tak was 16 months old, of CNN-News18 8 months. Only the news services
 * updated in the last six months are here, and the two that don't age. (A video's address starts with the id Jio
 * gave it, whose first 8 hex digits are the time it was made.)
 */
object FreeOtt {
    @Immutable
    data class Service(val id: String, val name: String, val language: String)

    val services: List<Service> = listOf(
        Service("310016", "ABP News", "Hindi"),
        Service("310060", "CNBC Awaaz", "Hindi"),
        Service("310061", "News18 Rajasthan", "Hindi"),
        Service("310015", "Brahma Kumaris", "Hindi"),
        Service("310059", "News18 Bihar Jharkhand", "Hindi"),
        Service("310018", "ABP Majha", "Marathi"),
        Service("310062", "News18 Lokmat", "Marathi"),
        Service("310020", "ABP Sanjha", "Punjabi"),
        Service("310017", "ABP Ananda", "Bengali"),
        Service("310058", "News18 Kerala", "Malayalam"),
        Service("310057", "News18 Tamil Nadu", "Tamil"),
        Service("310043", "World Chess Show", "English"),
    )

    val providers: List<OttProvider> = services.map { OttProvider("free:${it.id}", it.id, it.name, null, isFree = true) }

    private val languages = services.associate { it.id to it.language }
    fun languageOf(providerId: String?): String? = languages[providerId]
    fun isFree(providerId: String): Boolean = providerId in languages

    /** Languages with a service, the most services first. */
    val allLanguages: List<String> = services.groupingBy { it.language }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
}
