package com.nrcm.attendance

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Faithful Kotlin port of portal.py `parse_attendance` + `_stat_block`.
 * All selectors were verified against the live portal on 2026-12-22
 * (see dev-server/EXTRACTION_SPEC.md). Do not invent new selectors.
 */
object PortalParser {

    private fun statBlock(attended: Int, conducted: Int): JSONObject {
        val pct = if (conducted > 0) attended * 100.0 / conducted else 0.0
        val safe = conducted > 0 && pct >= 75.0
        val additional =
            if (safe) 0
            else if (conducted > 0) maxOf(0, ceil((0.75 * conducted - attended) / 0.25).toInt())
            else 0
        val maxMissable =
            if (conducted > 0) maxOf(0, floor(attended / 0.75 - conducted).toInt()) else 0
        return JSONObject()
            .put("present", attended)
            .put("total", conducted)
            .put("missed", maxOf(0, conducted - attended))
            .put("percentage", Math.round(pct * 100.0) / 100.0)
            .put("safe", safe)
            .put("additionalToReach75", additional)
            .put("maxMissable", maxMissable)
    }

    private fun stat(chunk: String, label: String): String {
        val re = Regex(
            "<h6>\\s*" + Regex.escape(label) + "\\s*</h6>\\s*" +
                "<div class=\"stat-value[^\"]*\"[^>]*>\\s*([\\d.,]+)\\s*%?\\s*</div>",
            RegexOption.DOT_MATCHES_ALL
        )
        val raw = re.find(chunk)?.groupValues?.get(1)?.replace(",", "")?.trim() ?: ""
        return raw.ifEmpty { "0" }
    }

    fun parseAttendance(html: String): JSONObject {
        val title = Regex("Semester Attendance[^<]*?from\\s+([^<]+?)\\s*</h4>", RegexOption.DOT_MATCHES_ALL)
            .find(html)
        val semesterStart = title?.groupValues?.get(1)?.trim() ?: ""

        data class MonthRec(val id: String, val present: Int, val total: Int, val pct: Double)

        val months = mutableListOf<MonthRec>()
        val days = JSONArray()

        for (chunk in html.split("<div class=\"tab-pane").drop(1)) {
            val idm = Regex("id=\"([A-Za-z]+-\\d{4})\"").find(chunk) ?: continue
            val monthId = idm.groupValues[1]

            months.add(
                MonthRec(
                    monthId,
                    stat(chunk, "Present").toDoubleOrNull()?.toInt() ?: 0,
                    stat(chunk, "Total Classes").toDoubleOrNull()?.toInt() ?: 0,
                    stat(chunk, "Percentage").toDoubleOrNull() ?: 0.0
                )
            )

            for (rowMatch in Regex("<tr>(.*?)</tr>", RegexOption.DOT_MATCHES_ALL).findAll(chunk)) {
                val row = rowMatch.groupValues[1]
                val dm = Regex("<strong>\\s*([^<]+?)\\s*</strong>").find(row) ?: continue
                val wm = Regex("<small[^>]*>\\s*([A-Za-z]+)\\s*</small>").find(row)
                val periods = JSONArray()
                for (clsMatch in Regex("<td[^>]*class=\"([^\"]*)\"[^>]*>").findAll(row)) {
                    val c = " " + clsMatch.groupValues[1] + " "
                    periods.put(if (" Present " in c) "P" else if (" absent " in c) "A" else "-")
                }
                days.put(
                    JSONObject()
                        .put("date", dm.groupValues[1].trim())
                        .put("weekday", wm?.groupValues?.get(1)?.trim() ?: "")
                        .put("monthId", monthId)
                        .put("periods", periods)
                )
            }
        }

        if (months.isEmpty()) {
            throw PortalClient.PortalException("parse_error", "No attendance data found on the page.")
        }
        if (months.all { it.total == 0 } && days.length() == 0) {
            throw PortalClient.PortalException("parse_error", "The attendance page contains no class records.")
        }

        val overallPresent = months.sumOf { it.present }
        val overallTotal = months.sumOf { it.total }

        // cross-check stat cards against the individual P/A cells
        var cellPresent = 0
        var cellTotal = 0
        for (i in 0 until days.length()) {
            val ps = days.getJSONObject(i).getJSONArray("periods")
            for (j in 0 until ps.length()) {
                when (ps.getString(j)) {
                    "P" -> { cellPresent++; cellTotal++ }
                    "A" -> cellTotal++
                }
            }
        }

        var periodCount = 0
        for (i in 0 until days.length()) {
            periodCount = maxOf(periodCount, days.getJSONObject(i).getJSONArray("periods").length())
        }
        val periods = JSONArray()
        for (i in 0 until periodCount) {
            var p = 0
            var t = 0
            for (k in 0 until days.length()) {
                val ps = days.getJSONObject(k).getJSONArray("periods")
                if (i < ps.length()) {
                    when (ps.getString(i)) {
                        "P" -> { p++; t++ }
                        "A" -> t++
                    }
                }
            }
            periods.put(statBlock(p, t).put("name", "P" + (i + 1)))
        }

        val monthsJson = JSONArray()
        for (m in months) {
            monthsJson.put(
                statBlock(m.present, m.total)
                    .put("label", m.id.replace("-", " "))
                    .put("id", m.id)
                    .put("portalPercentage", m.pct)
            )
        }

        return JSONObject()
            .put("semesterStart", semesterStart)
            .put("overall", statBlock(overallPresent, overallTotal))
            .put("months", monthsJson)
            .put("days", days)
            .put("periods", periods)
            .put(
                "crossCheck",
                JSONObject()
                    .put("statCards", JSONArray().put(overallPresent).put(overallTotal))
                    .put("tableCells", JSONArray().put(cellPresent).put(cellTotal))
                    .put("ok", overallPresent == cellPresent && overallTotal == cellTotal)
            )
    }
}
