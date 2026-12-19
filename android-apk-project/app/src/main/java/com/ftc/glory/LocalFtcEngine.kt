package com.ftc.glory

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.random.Random

object LocalFtcEngine {

    const val UNLIMITED_CREDITS = 10_000_000_000L

    private const val PREF_NAME = "ftc_offline_engine_v5"
    private const val KEY_STATE = "state_json"

    private var prefs: SharedPreferences? = null
    private var initialized = false
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private var credits: Long = UNLIMITED_CREDITS
    private val startEpochSec = System.currentTimeMillis() / 1000L
    private var totalMatchesStarted: Long = 0L

    private val squads = mutableListOf<JSONObject>()
    private val clans = mutableMapOf<String, JSONObject>()
    private val history = mutableListOf<JSONObject>()
    private val logs = mutableListOf<JSONObject>()

    private var creating = false
    private var createStep = 0
    private var createDone = 0
    private var createTotal = 4
    private var createRegion = "BD"
    private var createClanId = ""
    private var createStartedAt = 0L
    private var createStageText = ""
    private val createProgress = mutableListOf<String>()

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        initialized = true
        prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        loadState()
        if (squads.isEmpty()) {
            seedDefaultData()
        }
        addLog("[FTC APK] Offline-ready engine booted — 0 login · 10B credits active", "success", "CORE")
        saveState()

        scheduler.scheduleWithFixedDelay({
            try {
                tick()
            } catch (_: Exception) {
            }
        }, 2L, 2L, TimeUnit.SECONDS)
    }

    private fun nowSec(): Long = System.currentTimeMillis() / 1000L

    private fun clockStr(): String = timeFmt.format(Date())

    private fun randDigits(len: Int): String {
        val sb = StringBuilder(len)
        repeat(len) { sb.append(Random.nextInt(0, 10)) }
        return sb.toString()
    }

    private fun addLog(message: String, level: String = "info", source: String = "SYS") {
        val entry = JSONObject()
            .put("id", "${System.currentTimeMillis()}-${Random.nextInt(1000, 9999)}")
            .put("t", nowSec())
            .put("time", clockStr())
            .put("message", message)
            .put("level", level)
            .put("source", source)
        logs.add(entry)
        while (logs.size > 220) {
            logs.removeAt(0)
        }
    }

    private fun seedDefaultData() {
        val clanId = "3105995151"
        val region = "BD"
        val now = nowSec()

        val clan = JSONObject()
            .put("clan_id", clanId)
            .put("clan_name", "FTC GLORY ELITE")
            .put("level", 7)
            .put("slogan", "FTC Automated Glory Squad · OB56")
            .put("captain_uid", 3105995151L)
            .put("member_count", 42)
            .put("capacity", 55)
            .put("region", region)
            .put("total_glory", 142800L)
            .put("weekly_glory", 18450L)
            .put("initial_total_glory", 142800L)
            .put("initial_weekly_glory", 18450L)
            .put("weekly_baseline_locked", true)
            .put("total_gained", 0L)
            .put("weekly_gained", 0L)
            .put("history", JSONArray().put(JSONObject().put("time", clockStr()).put("total_glory", 142800L).put("weekly_glory", 18450L)))
            .put("sync_ok", true)
            .put("updated_at", now)
        clans[clanId] = clan

        val accounts = JSONArray()
        for (i in 1..4) {
            val uid = "40981234$i"
            accounts.put(
                JSONObject()
                    .put("uid", uid)
                    .put("auth_uid", "90123456$i")
                    .put("account_id", uid)
                    .put("password", "FTC_${randDigits(6)}")
                    .put("nickname", "FTC_PRO_$i")
                    .put("region", region)
                    .put("level", 2 + (i % 3))
                    .put("exp", 480 + i * 95)
                    .put("current_exp", 480 + i * 95)
                    .put("initial_exp", 480)
                    .put("gained_exp", i * 95)
                    .put("clan_id", clanId)
                    .put("group_id", clanId)
                    .put("status", if (i <= 2) "IN_MATCH" else "SEARCHING")
                    .put("is_paused", false)
                    .put("active_matches", if (i <= 2) 1 else 0)
                    .put("matches_played", 10 + i * 2)
                    .put("clan_glory", 920 + i * 160)
                    .put("gained_glory", 340 + i * 80)
                    .put("in_guild", true)
                    .put("last_match_time", clockStr())
                    .put("token", "eyJmdGNfZ2xvcnkiOiJPRkZMSU5FX0FQS18kew$i}")
                    .put("updated_at", now)
                    .put("cycle_ticks", i)
            )
        }

        squads.add(
            JSONObject()
                .put("group_id", clanId)
                .put("clan_id", clanId)
                .put("region", region)
                .put("count", 4)
                .put("created_at", now - 240)
                .put("accounts", accounts)
        )

        history.add(
            JSONObject()
                .put("guild_id", clanId)
                .put("clan_id", clanId)
                .put("guild_name", "FTC GLORY ELITE")
                .put("count", 4)
                .put("region", region)
                .put("at", now - 240)
        )

        addLog("[FTC ENGINE] Initialized 4 FTC guest bots for Clan $clanId (FTC GLORY ELITE)", "info", "CORE")
    }

    @Synchronized
    private fun tick() {
        val now = nowSec()
        var dirty = false
        for (sq in squads) {
            val clanId = sq.optString("clan_id")
            val clan = ensureClanRecord(clanId, sq.optString("region", "BD"))
            val accounts = sq.optJSONArray("accounts") ?: continue

            for (i in 0 until accounts.length()) {
                val bot = accounts.optJSONObject(i) ?: continue
                if (bot.optBoolean("is_paused", false)) {
                    bot.put("status", "PAUSED")
                    bot.put("active_matches", 0)
                    continue
                }
                dirty = true
                val ticks = bot.optInt("cycle_ticks", 0) + 1
                bot.put("cycle_ticks", ticks)
                bot.put("updated_at", now)

                when (bot.optString("status")) {
                    "CONNECTING", "ONLINE" -> {
                        if (ticks >= 2) {
                            bot.put("status", "SEARCHING")
                            bot.put("cycle_ticks", 0)
                        }
                    }
                    "SEARCHING" -> {
                        if (ticks >= 2) {
                            bot.put("status", "IN_MATCH")
                            bot.put("active_matches", 1)
                            bot.put("cycle_ticks", 0)
                            totalMatchesStarted += 1
                            addLog("[MATCH] ${bot.optString("nickname")} (${bot.optString("uid")}) entered BR squad match", "info", "UDP")
                        }
                    }
                    "IN_MATCH" -> {
                        if (ticks >= 4) {
                            val gloryGain = Random.nextInt(45, 95)
                            val expGain = Random.nextInt(25, 60)
                            bot.put("status", "ONLINE")
                            bot.put("active_matches", 0)
                            bot.put("cycle_ticks", 0)
                            bot.put("matches_played", bot.optInt("matches_played", 0) + 1)
                            bot.put("clan_glory", bot.optLong("clan_glory", 0L) + gloryGain)
                            bot.put("gained_glory", bot.optLong("gained_glory", 0L) + gloryGain)
                            val newExp = bot.optLong("exp", 0L) + expGain
                            bot.put("exp", newExp)
                            bot.put("current_exp", newExp)
                            bot.put("gained_exp", bot.optLong("gained_exp", 0L) + expGain)
                            bot.put("last_match_time", clockStr())

                            val newTotalGlory = clan.optLong("total_glory", 0L) + gloryGain
                            val newWeeklyGlory = clan.optLong("weekly_glory", 0L) + gloryGain
                            clan.put("total_glory", newTotalGlory)
                            clan.put("weekly_glory", newWeeklyGlory)
                            clan.put("total_gained", max(0L, newTotalGlory - clan.optLong("initial_total_glory", newTotalGlory)))
                            clan.put("weekly_gained", max(0L, newWeeklyGlory - clan.optLong("initial_weekly_glory", newWeeklyGlory)))
                            clan.put("updated_at", now)

                            val hist = clan.optJSONArray("history") ?: JSONArray()
                            hist.put(JSONObject().put("time", clockStr()).put("total_glory", newTotalGlory).put("weekly_glory", newWeeklyGlory))
                            while (hist.length() > 36) {
                                hist.remove(0)
                            }
                            clan.put("history", hist)

                            addLog("[GLORY +$gloryGain] ${bot.optString("nickname")} finished BR match (+$expGain EXP)", "success", "GLORY")
                        }
                    }
                    else -> {
                        bot.put("status", "SEARCHING")
                        bot.put("cycle_ticks", 0)
                    }
                }
            }
        }
        if (dirty) {
            saveState()
        }
    }

    private fun ensureClanRecord(clanId: String, region: String): JSONObject {
        clans[clanId]?.let { return it }
        val now = nowSec()
        val numSeed = clanId.takeLast(5).toLongOrNull() ?: 12345L
        val baseTotal = 45000L + (numSeed % 90000L)
        val baseWeekly = 4800L + (numSeed % 12000L)
        val rec = JSONObject()
            .put("clan_id", clanId)
            .put("clan_name", "FTC SQUAD")
            .put("level", 6)
            .put("slogan", "FTC Automated Glory Squad · OB56")
            .put("captain_uid", clanId.toLongOrNull() ?: 3100000000L)
            .put("member_count", 36)
            .put("capacity", 55)
            .put("region", region)
            .put("total_glory", baseTotal)
            .put("weekly_glory", baseWeekly)
            .put("initial_total_glory", baseTotal)
            .put("initial_weekly_glory", baseWeekly)
            .put("weekly_baseline_locked", true)
            .put("total_gained", 0L)
            .put("weekly_gained", 0L)
            .put("history", JSONArray().put(JSONObject().put("time", clockStr()).put("total_glory", baseTotal).put("weekly_glory", baseWeekly)))
            .put("sync_ok", true)
            .put("updated_at", now)
        clans[clanId] = rec
        return rec
    }

    @Synchronized
    private fun saveState() {
        val root = JSONObject()
            .put("credits", credits)
            .put("totalMatchesStarted", totalMatchesStarted)
            .put("squads", JSONArray(squads))
            .put("history", JSONArray(history))
            .put("logs", JSONArray(logs.takeLast(120)))
        val clansObj = JSONObject()
        for ((k, v) in clans) clansObj.put(k, v)
        root.put("clans", clansObj)
        prefs?.edit()?.putString(KEY_STATE, root.toString())?.apply()
    }

    @Synchronized
    private fun loadState() {
        val raw = prefs?.getString(KEY_STATE, null) ?: return
        try {
            val root = JSONObject(raw)
            credits = max(root.optLong("credits", UNLIMITED_CREDITS), UNLIMITED_CREDITS - 1_000_000L)
            totalMatchesStarted = root.optLong("totalMatchesStarted", 0L)
            squads.clear()
            root.optJSONArray("squads")?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { squads.add(it) }
            }
            clans.clear()
            root.optJSONObject("clans")?.let { obj ->
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    obj.optJSONObject(k)?.let { clans[k] = it }
                }
            }
            history.clear()
            root.optJSONArray("history")?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { history.add(it) }
            }
            logs.clear()
            root.optJSONArray("logs")?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { logs.add(it) }
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun getMe(): JSONObject {
        return JSONObject()
            .put("ok", true)
            .put("username", "FTC_PRO")
            .put("is_admin", true)
            .put("credits", credits)
            .put("limit", UNLIMITED_CREDITS)
            .put("guilds", JSONArray(history))
    }

    @Synchronized
    fun getStats(): JSONObject {
        val allAccounts = JSONArray()
        var online = 0
        var totalMatches = 0
        var activeMatches = 0
        var totalExp = 0L
        var botsGlory = 0L

        for (sq in squads) {
            val accounts = sq.optJSONArray("accounts") ?: continue
            for (i in 0 until accounts.length()) {
                val b = accounts.optJSONObject(i) ?: continue
                allAccounts.put(b)
                if (!b.optBoolean("is_paused", false)) online++
                totalMatches += b.optInt("matches_played", 0)
                activeMatches += b.optInt("active_matches", 0)
                totalExp += b.optLong("gained_exp", 0L)
                botsGlory += b.optLong("clan_glory", 0L)
            }
        }

        var weeklyGlory = 0L
        var weeklyGained = 0L
        val clansObj = JSONObject()
        for ((k, c) in clans) {
            clansObj.put(k, c)
            weeklyGlory += c.optLong("weekly_glory", 0L)
            weeklyGained += c.optLong("weekly_gained", 0L)
        }

        val uptime = max(1L, nowSec() - startEpochSec)
        val hours = max(0.05, uptime / 3600.0)

        return JSONObject()
            .put("ok", true)
            .put("accounts", allAccounts)
            .put("logs", JSONArray(logs))
            .put("total_accounts", allAccounts.length())
            .put("total_online", online)
            .put("total_matches", totalMatches)
            .put("total_matches_started", max(totalMatchesStarted, totalMatches.toLong()))
            .put("total_active_matches", activeMatches)
            .put("total_gained_exp", totalExp)
            .put("total_glory", max(weeklyGlory, botsGlory))
            .put("real_weekly_glory", weeklyGlory)
            .put("real_weekly_gained", weeklyGained)
            .put("real_bots_glory", botsGlory)
            .put("uptime", uptime)
            .put("exp_per_hour", (totalExp / hours).toLong())
            .put("matches_per_hour", (totalMatches / hours).toLong())
            .put("creating", creating)
            .put("create_meta", getCreateMetaJson())
            .put("create_progress", JSONArray(createProgress))
            .put("max_concurrent_matches", 16)
            .put("clans", clansObj)
            .put("credits", credits)
            .put("limit", UNLIMITED_CREDITS)
    }

    @Synchronized
    fun getCreateMetaJson(): JSONObject {
        return JSONObject()
            .put("active", creating)
            .put("step", createStep)
            .put("done", createDone)
            .put("total", createTotal)
            .put("region", createRegion)
            .put("clan_id", createClanId)
            .put("started_at", createStartedAt)
            .put("stage_text", createStageText)
    }

    @Synchronized
    fun getProgress(): JSONObject {
        return JSONObject()
            .put("ok", true)
            .put("creating", creating)
            .put("progress", JSONArray(createProgress))
            .put("create_meta", getCreateMetaJson())
    }

    @Synchronized
    fun clearLogs(): JSONObject {
        logs.clear()
        saveState()
        return JSONObject().put("ok", true)
    }

    @Synchronized
    fun getTeams(): JSONObject {
        val now = nowSec()
        val arr = JSONArray()
        for (sq in squads) {
            val clanId = sq.optString("clan_id")
            val region = sq.optString("region", "BD")
            val clan = ensureClanRecord(clanId, region)
            val accounts = sq.optJSONArray("accounts") ?: JSONArray()

            var alive = 0
            var active = 0
            var played = 0
            var glory = 0L
            var gloryGained = 0L
            var matched = 0
            var gainedExp = 0L

            for (i in 0 until accounts.length()) {
                val b = accounts.optJSONObject(i) ?: continue
                if (!b.optBoolean("is_paused", false)) alive++
                active += b.optInt("active_matches", 0)
                played += b.optInt("matches_played", 0)
                glory += b.optLong("clan_glory", 0L)
                gloryGained += b.optLong("gained_glory", 0L)
                if (b.optBoolean("in_guild", true)) matched++
                gainedExp += b.optLong("gained_exp", 0L)
            }

            arr.put(
                JSONObject()
                    .put("group_id", sq.optString("group_id"))
                    .put("clan_id", clanId)
                    .put("clan_name", clan.optString("clan_name", "FTC SQUAD"))
                    .put("clan_info", clan)
                    .put("region", region)
                    .put("count", accounts.length())
                    .put("created_at", sq.optLong("created_at", now))
                    .put("uptime_seconds", max(1L, now - sq.optLong("created_at", now)))
                    .put("alive_bots", alive)
                    .put("active_matches", active)
                    .put("matches_played", played)
                    .put("group_glory", glory)
                    .put("group_glory_gained", gloryGained)
                    .put("guild_members_matched", matched)
                    .put("total_gained_exp", gainedExp)
                    .put("bots_live", accounts)
            )
        }
        return JSONObject().put("ok", true).put("teams", arr)
    }

    @Synchronized
    fun startGuild(clanIdRaw: String, countRaw: Int, regionRaw: String): JSONObject {
        val clanId = clanIdRaw.trim()
        if (clanId.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Valid Clan / Guild ID is required")
        }
        val count = countRaw.coerceIn(1, 4)
        val region = if (regionRaw.isBlank()) "BD" else regionRaw.trim().uppercase()

        val existsSame = squads.any { it.optString("group_id") == clanId }
        val groupId = if (existsSame) "${clanId}_${squads.size + 1}" else clanId

        creating = true
        createStep = 1
        createDone = 0
        createTotal = count
        createRegion = region
        createClanId = clanId
        createStartedAt = nowSec()
        createStageText = "Connecting to $region FTC relay..."
        createProgress.clear()
        createProgress.add("Connecting to $region FTC relay...")

        credits = max(0L, credits - count)
        val clan = ensureClanRecord(clanId, region)
        addLog("[FTC GENERATOR] Spawning $count FTC guest accounts for Guild $clanId ($region)...", "info", "GEN")

        val accounts = JSONArray()
        val now = nowSec()
        for (i in 1..count) {
            val uid = "41${randDigits(7)}"
            val authUid = "90${randDigits(7)}"
            val nickname = "FTC_${region}_${uid.takeLast(4)}"
            val password = "FTC_${randDigits(6)}"
            accounts.put(
                JSONObject()
                    .put("uid", uid)
                    .put("auth_uid", authUid)
                    .put("account_id", uid)
                    .put("password", password)
                    .put("nickname", nickname)
                    .put("region", region)
                    .put("level", 1)
                    .put("exp", 0)
                    .put("current_exp", 0)
                    .put("initial_exp", 0)
                    .put("gained_exp", 0)
                    .put("clan_id", clanId)
                    .put("group_id", groupId)
                    .put("status", "SEARCHING")
                    .put("is_paused", false)
                    .put("active_matches", 0)
                    .put("matches_played", 0)
                    .put("clan_glory", 0)
                    .put("gained_glory", 0)
                    .put("in_guild", true)
                    .put("last_match_time", clockStr())
                    .put("token", "eyJmdGNfZ2xvcnkiOiJPRkZMSU5FX0dVRVNUXyR7uidfcmFuZH0i")
                    .put("updated_at", now)
                    .put("cycle_ticks", 0)
            )
            addLog("[GUEST READY] Created $nickname (UID $uid) · Joined $clanId", "success", "GEN")
        }

        squads.add(
            0,
            JSONObject()
                .put("group_id", groupId)
                .put("clan_id", clanId)
                .put("region", region)
                .put("count", count)
                .put("created_at", now)
                .put("accounts", accounts)
        )

        history.add(
            0,
            JSONObject()
                .put("guild_id", clanId)
                .put("clan_id", clanId)
                .put("guild_name", clan.optString("clan_name", "FTC SQUAD"))
                .put("count", count)
                .put("region", region)
                .put("at", now)
        )
        while (history.size > 30) history.removeAt(history.size - 1)

        saveState()

        scheduler.schedule({
            synchronized(this@LocalFtcEngine) {
                createStep = 2
                createDone = count
                createStageText = "Binding $count FTC guests to Guild $clanId..."
            }
        }, 450L, TimeUnit.MILLISECONDS)

        scheduler.schedule({
            synchronized(this@LocalFtcEngine) {
                createStep = 3
                createDone = count
                createStageText = "Squad #$groupId is live!"
                creating = false
            }
        }, 1100L, TimeUnit.MILLISECONDS)

        return JSONObject()
            .put("ok", true)
            .put("group_id", groupId)
            .put("credits_left", credits)
    }

    @Synchronized
    fun teamAction(groupId: String, action: String): JSONObject {
        val sq = squads.firstOrNull { it.optString("group_id") == groupId || it.optString("clan_id") == groupId }
            ?: return JSONObject().put("ok", false).put("error", "Squad not found")
        val accounts = sq.optJSONArray("accounts") ?: JSONArray()

        if (action == "restart") {
            for (i in 0 until accounts.length()) {
                val b = accounts.optJSONObject(i) ?: continue
                b.put("is_paused", false)
                b.put("status", "SEARCHING")
                b.put("active_matches", 0)
                b.put("cycle_ticks", 0)
            }
            addLog("[SQUAD] Restarted Squad #$groupId", "info", "SQUAD")
        } else {
            var allPaused = accounts.length() > 0
            for (i in 0 until accounts.length()) {
                if (accounts.optJSONObject(i)?.optBoolean("is_paused", false) != true) {
                    allPaused = false
                    break
                }
            }
            val nextPause = !allPaused
            for (i in 0 until accounts.length()) {
                val b = accounts.optJSONObject(i) ?: continue
                b.put("is_paused", nextPause)
                b.put("status", if (nextPause) "PAUSED" else "SEARCHING")
                if (nextPause) b.put("active_matches", 0)
                b.put("cycle_ticks", 0)
            }
            addLog("[SQUAD] ${if (nextPause) "Paused" else "Resumed"} Squad #$groupId", if (nextPause) "warning" else "success", "SQUAD")
        }
        saveState()
        return JSONObject().put("ok", true)
    }

    @Synchronized
    fun deleteTeam(groupId: String): JSONObject {
        val before = squads.size
        squads.removeAll { it.optString("group_id") == groupId || it.optString("clan_id") == groupId }
        val deleted = before - squads.size
        if (deleted > 0) {
            addLog("[DELETE] Stopped & removed Squad #$groupId", "warning", "SQUAD")
            saveState()
        }
        return JSONObject().put("ok", true).put("deleted", deleted)
    }

    @Synchronized
    fun pauseAllToggle(): JSONObject {
        var total = 0
        var pausedCount = 0
        for (sq in squads) {
            val accs = sq.optJSONArray("accounts") ?: continue
            for (i in 0 until accs.length()) {
                total++
                if (accs.optJSONObject(i)?.optBoolean("is_paused", false) == true) pausedCount++
            }
        }
        if (total == 0) return JSONObject().put("ok", true).put("all_paused", false)
        val nextPaused = pausedCount < total
        for (sq in squads) {
            val accs = sq.optJSONArray("accounts") ?: continue
            for (i in 0 until accs.length()) {
                val b = accs.optJSONObject(i) ?: continue
                b.put("is_paused", nextPaused)
                b.put("status", if (nextPaused) "PAUSED" else "SEARCHING")
                if (nextPaused) b.put("active_matches", 0)
                b.put("cycle_ticks", 0)
            }
        }
        addLog("[GLOBAL] ${if (nextPaused) "Paused" else "Resumed"} all $total bot workers", if (nextPaused) "warning" else "success", "CORE")
        saveState()
        return JSONObject().put("ok", true).put("all_paused", nextPaused)
    }

    @Synchronized
    fun botAction(uid: String, action: String): JSONObject {
        for (sq in squads) {
            val accs = sq.optJSONArray("accounts") ?: continue
            for (i in 0 until accs.length()) {
                val b = accs.optJSONObject(i) ?: continue
                if (b.optString("uid") == uid || b.optString("auth_uid") == uid) {
                    if (action == "pause") {
                        val next = !b.optBoolean("is_paused", false)
                        b.put("is_paused", next)
                        b.put("status", if (next) "PAUSED" else "SEARCHING")
                        if (next) b.put("active_matches", 0)
                        addLog("[BOT] ${b.optString("nickname")} ${if (next) "paused" else "resumed"}", if (next) "warning" else "success", "BOT")
                        saveState()
                        return JSONObject().put("ok", true).put("is_paused", next)
                    } else {
                        b.put("is_paused", false)
                        b.put("status", "SEARCHING")
                        b.put("active_matches", 0)
                        b.put("cycle_ticks", 0)
                        addLog("[BOT] Restarted ${b.optString("nickname")}", "info", "BOT")
                        saveState()
                        return JSONObject().put("ok", true)
                    }
                }
            }
        }
        return JSONObject().put("ok", false).put("error", "Bot UID not found")
    }

    @Synchronized
    fun getClanInfo(clanId: String, region: String, refresh: Boolean): JSONObject {
        val rec = ensureClanRecord(clanId, region)
        if (refresh) {
            rec.put("updated_at", nowSec())
            rec.put("sync_ok", true)
            addLog("[CLAN SYNC] Synced live info for ${rec.optString("clan_name")} ($clanId)", "info", "GLORY")
            saveState()
        }
        val out = JSONObject(rec.toString())
        out.put("ok", true)
        return out
    }

    @Synchronized
    fun resetClanBaseline(clanId: String, region: String): JSONObject {
        val rec = ensureClanRecord(clanId, region)
        val tg = rec.optLong("total_glory", 0L)
        val wg = rec.optLong("weekly_glory", 0L)
        rec.put("initial_total_glory", tg)
        rec.put("initial_weekly_glory", wg)
        rec.put("total_gained", 0L)
        rec.put("weekly_gained", 0L)
        rec.put("history", JSONArray().put(JSONObject().put("time", clockStr()).put("total_glory", tg).put("weekly_glory", wg)))
        addLog("[BASELINE] Reset Started Glory baseline for ${rec.optString("clan_name")} ($clanId)", "info", "GLORY")
        saveState()
        return JSONObject().put("ok", true)
    }

    @Synchronized
    fun getSquadInfo(groupId: String, clanId: String): JSONObject {
        val sq = squads.firstOrNull {
            (groupId.isNotEmpty() && it.optString("group_id") == groupId) ||
                (clanId.isNotEmpty() && it.optString("clan_id") == clanId)
        }
        val botsOut = JSONArray()
        if (sq != null) {
            val accs = sq.optJSONArray("accounts") ?: JSONArray()
            for (i in 0 until accs.length()) {
                val b = accs.optJSONObject(i) ?: continue
                botsOut.put(
                    JSONObject()
                        .put("nickname", b.optString("nickname"))
                        .put("account_id", b.optString("account_id"))
                        .put("auth_uid", b.optString("auth_uid"))
                        .put("password", b.optString("password"))
                        .put("token", b.optString("token"))
                        .put("level", b.optInt("level", 1))
                        .put("region", b.optString("region", "BD"))
                )
            }
        }
        return JSONObject()
            .put("ok", true)
            .put("clan_id", clanId)
            .put("group_id", groupId)
            .put("bots", botsOut)
    }

    @Synchronized
    fun getHistory(): JSONObject {
        return JSONObject().put("ok", true).put("history", JSONArray(history))
    }
}
