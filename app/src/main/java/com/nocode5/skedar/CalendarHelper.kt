package com.nocode5.skedar

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.*

object CalendarHelper {
    private val ignoredSummaries = setOf(
        "hiteshharidevan@gmail.com", "hiteshharidevan@gmail.com family",
        "hkh.ucod", "hkh2502", "hiteshh.private@gmail.com", "hiteshh.private@gmail.com family"
    )

    private fun normalizeCore(title: String): String =
        title.replace(Regex("^\\[[^\\]]+\\]\\s*"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .lowercase()

    private fun isJunkHeader(title: String): Boolean = normalizeCore(title) in ignoredSummaries

    private fun entryKey(title: String, category: String, year: Int, month: Int, day: Int): String {
        val core = normalizeCore(title)
        val isAnnual = category in listOf("Birthday", "Anniversary") || core.contains("birthday") || core.contains("anniversary")
        return if (isAnnual) "ANNUAL|$core|$month|$day" else "$core|$year|$month|$day"
    }

    fun addEntry(context: Context, title: String, category: String, year: Int, monthZeroBased: Int, day: Int): Boolean {
        val formattedTitle = "[$category] $title"
        val prefs = context.getSharedPreferences("skedar_entries", Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString("items", "[]"))
        arr.put(JSONObject().apply {
            put("title", formattedTitle); put("category", category); put("year", year); put("month", monthZeroBased); put("day", day)
        })
        prefs.edit().putString("items", arr.toString()).apply()
        return true
    }

    fun importIcsContent(context: Context, rawText: String): Int {
        val unfolded = rawText.replace("\r\n ", "").replace("\n ", "").replace("\r\n\t", "").replace("\n\t", "")
        val prefs = context.getSharedPreferences("skedar_entries", Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString("items", "[]"))
        val existing = mutableSetOf<String>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            existing.add(entryKey(o.getString("title"), o.optString("category", "Event"), o.getInt("year"), o.getInt("month"), o.getInt("day")))
        }
        var added = 0
        for (block in unfolded.split("BEGIN:VEVENT").drop(1)) {
            val body = block.substringBefore("END:VEVENT")
            var summary = ""; var dtStart = ""; var isYearly = false
            for (line in body.lines()) {
                when {
                    line.startsWith("SUMMARY") -> summary = line.substringAfter(":").replace("\\,", ",").replace("\\n", " ").trim()
                    line.startsWith("DTSTART") -> dtStart = line.substringAfter(":").trim()
                    line.startsWith("RRULE") && line.contains("FREQ=YEARLY") -> isYearly = true
                }
            }
            if (summary.isEmpty() || isJunkHeader(summary)) continue
            val digits = dtStart.filter { it.isDigit() }
            if (digits.length >= 8) {
                val y = digits.substring(0, 4).toIntOrNull() ?: continue
                val m = (digits.substring(4, 6).toIntOrNull() ?: 1) - 1
                val d = digits.substring(6, 8).toIntOrNull() ?: 1
                val cat = if (isYearly || summary.contains("birthday", true)) "Birthday" else if (summary.contains("anniversary", true)) "Anniversary" else "Event"
                val title = if (summary.startsWith("[")) summary else "[$cat] $summary"
                val key = entryKey(title, cat, y, m, d)
                if (existing.add(key)) {
                    arr.put(JSONObject().apply { put("title", title); put("category", cat); put("year", y); put("month", m); put("day", d) })
                    added++
                }
            }
        }
        prefs.edit().putString("items", arr.toString()).apply()
        return added
    }

    fun deduplicateEntries(context: Context): Int {
        val prefs = context.getSharedPreferences("skedar_entries", Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString("items", "[]"))
        val kept = JSONArray()
        val seen = mutableSetOf<String>()
        var removed = 0
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val rawTitle = o.getString("title").trim()
            if (isJunkHeader(rawTitle)) { removed++; continue }
            val key = entryKey(rawTitle, o.optString("category", "Event"), o.getInt("year"), o.getInt("month"), o.getInt("day"))
            if (seen.add(key)) kept.put(o) else removed++
        }
        prefs.edit().putString("items", kept.toString()).apply()
        return removed
    }

    fun exportBackupJson(context: Context): String = context.getSharedPreferences("skedar_entries", Context.MODE_PRIVATE).getString("items", "[]") ?: "[]"

    fun importBackupJson(context: Context, jsonStr: String): Int {
        val incoming = JSONArray(jsonStr)
        val prefs = context.getSharedPreferences("skedar_entries", Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString("items", "[]"))
        val existing = mutableSetOf<String>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            existing.add(entryKey(o.getString("title"), o.optString("category", "Event"), o.getInt("year"), o.getInt("month"), o.getInt("day")))
        }
        var added = 0
        for (i in 0 until incoming.length()) {
            val o = incoming.getJSONObject(i)
            val title = o.getString("title")
            if (isJunkHeader(title)) continue
            val key = entryKey(title, o.optString("category", "Event"), o.getInt("year"), o.getInt("month"), o.getInt("day"))
            if (existing.add(key)) { arr.put(o); added++ }
        }
        prefs.edit().putString("items", arr.toString()).apply()
        return added
    }

    fun deleteSingleLocalEntry(context: Context, year: Int, monthZeroBased: Int, day: Int, titleToRemove: String): Boolean {
        val prefs = context.getSharedPreferences("skedar_entries", Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString("items", "[]"))
        val kept = JSONArray()
        var removed = false
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val isAnnual = o.optString("category", "") in listOf("Birthday", "Anniversary")
            val matchesDate = o.getInt("month") == monthZeroBased && o.getInt("day") == day && (isAnnual || o.getInt("year") == year)
            if (!removed && matchesDate && o.getString("title") == titleToRemove) {
                removed = true
            } else {
                kept.put(o)
            }
        }
        prefs.edit().putString("items", kept.toString()).apply()
        return removed
    }

    fun deleteLocalEntriesForDate(context: Context, year: Int, monthZeroBased: Int, day: Int): Int {
        val prefs = context.getSharedPreferences("skedar_entries", Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString("items", "[]"))
        val kept = JSONArray(); var removed = 0
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val isAnnual = o.optString("category", "") in listOf("Birthday", "Anniversary")
            if (o.getInt("month") == monthZeroBased && o.getInt("day") == day && (isAnnual || o.getInt("year") == year)) removed++ else kept.put(o)
        }
        prefs.edit().putString("items", kept.toString()).apply()
        return removed
    }

    fun getLocalEntriesForDate(context: Context, year: Int, monthZeroBased: Int, day: Int): List<String> {
        val list = mutableListOf<String>()
        val arr = JSONArray(context.getSharedPreferences("skedar_entries", Context.MODE_PRIVATE).getString("items", "[]"))
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val title = o.getString("title")
            if (isJunkHeader(title)) continue
            val isAnnual = o.optString("category", "") in listOf("Birthday", "Anniversary")
            if (o.getInt("month") == monthZeroBased && o.getInt("day") == day && (isAnnual || o.getInt("year") == year)) list.add(title)
        }
        return list
    }

    fun getGoogleEventsForDate(context: Context, year: Int, monthZeroBased: Int, day: Int): List<String> = emptyList()

    fun getEventDaysInMonth(context: Context, year: Int, month: Int): Set<Int> {
        val days = mutableSetOf<Int>()
        val arr = JSONArray(context.getSharedPreferences("skedar_entries", Context.MODE_PRIVATE).getString("items", "[]"))
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (isJunkHeader(o.getString("title"))) continue
            val isAnnual = o.optString("category", "") in listOf("Birthday", "Anniversary")
            if (o.getInt("month") == month && (isAnnual || o.getInt("year") == year)) days.add(o.getInt("day"))
        }
        return days
    }

    fun getNextEventSummary(context: Context): String {
        val cal = Calendar.getInstance()
        val y = cal.get(Calendar.YEAR); val m = cal.get(Calendar.MONTH); val d = cal.get(Calendar.DAY_OF_MONTH)
        val combined = (getLocalEntriesForDate(context, y, m, d) + HolidayRepository.getHolidaysForDate(y, m, d).map { it.title }).distinct()
        val sb = StringBuilder()
        if (combined.isNotEmpty()) {
            sb.append("TODAY'S AGENDA & OBSERVANCES:\n")
            combined.forEach { sb.append("• $it\n") }; sb.append("\n")
        }
        val arr = JSONArray(context.getSharedPreferences("skedar_entries", Context.MODE_PRIVATE).getString("items", "[]"))
        sb.append("STORED LOCAL ENTRIES: ${arr.length()} items")
        return sb.toString().trim()
    }
}
