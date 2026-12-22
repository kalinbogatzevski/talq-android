package talq.core.smoke

import kotlinx.coroutines.runBlocking
import talq.core.folders.DavGet
import talq.core.folders.FolderRemote
import talq.core.folders.FolderSyncClock
import talq.core.folders.FolderSyncPause
import talq.core.folders.SelfInconsistent412Tracker
import talq.core.settingssync.ANDROID_OWNED_KEYS
import talq.core.settingssync.EVERY_STICKER_KEY
import talq.core.settingssync.MAX_STICKER_KEYS
import talq.core.settingssync.isStickerKey
import talq.core.settingssync.stickerKey
import talq.core.settingssync.stickerSetOf
import talq.core.settingssync.settingsPushPending
import talq.core.settingssync.SETTINGS_KEYS
import talq.core.settingssync.SETTING_CALL_BACKGROUND
import talq.core.settingssync.SETTING_CHAT_BACKGROUND
import talq.core.settingssync.SETTING_COUNT_MUTED
import talq.core.settingssync.SETTING_LIST_FILTER
import talq.core.settingssync.SETTING_LIST_SORT
import talq.core.settingssync.SETTING_MESSAGE_SOUND
import talq.core.settingssync.SETTING_RINGTONE
import talq.core.settingssync.SETTING_THEME
import talq.core.settingssync.SettingType
import talq.core.settingssync.SettingValue
import talq.core.settingssync.SettingsCycleEnd
import talq.core.settingssync.SettingsCycleResult
import talq.core.settingssync.SettingsEntry
import talq.core.settingssync.SettingsFileKind
import talq.core.settingssync.SettingsLocal
import talq.core.settingssync.SettingsSidecarEntry
import talq.core.settingssync.SettingsSnapshot
import talq.core.settingssync.WIRE_CUSTOM
import talq.core.settingssync.androidCanShow
import talq.core.settingssync.decodeSettingsFile
import talq.core.settingssync.decodeSettingsSidecar
import talq.core.settingssync.deviceIdFrom
import talq.core.settingssync.encodeSettingsFile
import talq.core.settingssync.encodeSettingsSidecar
import talq.core.settingssync.isDeviceId
import talq.core.settingssync.mergeSettings
import talq.core.settingssync.runSettingsSyncCycle
import talq.core.settingssync.settingKeyDef
import talq.core.settingssync.settingsSyncCycleLine
import talq.core.settingssync.takeSettingsSnapshot
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.system.exitProcess

/**
 * Offline checks of settings sync (talq.core.settingssync). No network, no env file, nothing written:
 *
 *   ./gradlew :shared:settingsSyncCheck
 *
 * The cases are the interop contract shared with TalQ for desktop, whose own test holds the same ones:
 * the golden file both ways, the hostile inputs H1-H17 and the merge vectors V1-V16 (V1-V8, V10-V15 run
 * as desktop: every key owned, desktop's canShow; V9 and V16 as this app, and V14 once more as this app
 * while a call rings), the call background's vocabulary, and a few cycles against an in-memory server.
 * Device ids and times are invented.
 * Prints one [ok]/[FAIL] line per check and exits non-zero on any failure.
 */
object SettingsSyncCheck {
    private var failures = 0
    private var passes = 0

    private const val T1 = 1796637600000L   // 2026-12-07 10:00 UTC
    private const val T2 = 1796641200000L   // 11:00
    private const val T3 = 1796644800000L   // 12:00
    private const val NOW = 1796648400000L  // 13:00
    private const val T4 = 1796650200000L   // 13:30
    private const val D = "0123456789abcdef"   // a desktop (this app when run as desktop)
    private const val P = "fedcba9876543210"   // a phone
    private const val A = "a0a1a2a3a4a5a6a7"   // this phone (V9)

    private const val GOLDEN_SHA256 = "c48af30dd995d086ba3824351d5e00a53e884602e82d5c2a41a7a22c5e63dac3"
    private const val EMPTY_SHA256 = "8de14af78a9802346b56854a472a299e9d3cc7247a1dacb39fa518b753a7082f"

    /** The golden file, line by line, so its bytes do not depend on this source file's line ends. */
    private val GOLDEN: String = listOf(
        "{",
        "    \"keys\": {",
        "        \"chat_background\": {",
        "            \"by\": \"0123456789abcdef\",",
        "            \"t\": 1796637600000,",
        "            \"v\": \"nature\"",
        "        },",
        "        \"count_muted\": {",
        "            \"by\": \"0123456789abcdef\",",
        "            \"t\": 1796637600000,",
        "            \"v\": true",
        "        },",
        "        \"list_filter\": {",
        "            \"by\": \"fedcba9876543210\",",
        "            \"t\": 1796641200000,",
        "            \"v\": \"unread\"",
        "        },",
        "        \"list_sort\": {",
        "            \"by\": \"0123456789abcdef\",",
        "            \"t\": 1796637600000,",
        "            \"v\": \"name\"",
        "        },",
        "        \"message_sound\": {",
        "            \"by\": \"fedcba9876543210\",",
        "            \"t\": 1796641200000,",
        "            \"v\": \"custom\"",
        "        },",
        "        \"ringtone\": {",
        "            \"by\": \"0123456789abcdef\",",
        "            \"t\": 1796637600000,",
        "            \"v\": \"uk\"",
        "        },",
        "        \"theme\": {",
        "            \"by\": \"fedcba9876543210\",",
        "            \"t\": 1796644800000,",
        "            \"v\": \"system\"",
        "        },",
        "        \"x_example\": {",
        "            \"by\": \"fedcba9876543210\",",
        "            \"t\": 1796644800000,",
        "            \"v\": 7",
        "        }",
        "    },",
        "    \"v\": 1",
        "}",
    ).joinToString("\n", postfix = "\n")

    /** The empty-keys file: valid to read, never written. */
    private val EMPTY: String = listOf(
        "{",
        "    \"keys\": {",
        "    },",
        "    \"v\": 1",
        "}",
    ).joinToString("\n", postfix = "\n")

    private val ALL: Set<String> = SETTINGS_KEYS.map { it.name }.toSet()

    private fun tok(s: String): SettingValue = SettingValue.Token(s)

    private fun en(v: SettingValue, t: Long, by: String) = SettingsEntry(v, t, by)

    private fun en(v: String, t: Long, by: String) = SettingsEntry(tok(v), t, by)

    private fun sc(v: String, t: Long, by: String, local: String?) = SettingsSidecarEntry(en(v, t, by), local?.let { tok(it) })

    /** The golden file's entries; x_example is a key no app knows (carried). */
    private val GOLDEN_ENTRIES: Map<String, SettingsEntry> = mapOf(
        SETTING_CHAT_BACKGROUND to en("nature", T1, D),
        SETTING_COUNT_MUTED to en(SettingValue.Flag(true), T1, D),
        SETTING_LIST_FILTER to en("unread", T2, P),
        SETTING_LIST_SORT to en("name", T1, D),
        SETTING_MESSAGE_SOUND to en(WIRE_CUSTOM, T2, P),
        SETTING_RINGTONE to en("uk", T1, D),
        SETTING_THEME to en("system", T3, P),
        "x_example" to en(SettingValue.Whole(7), T3, P),
    )

    /** V4's sidecar, also V5's and V11's. */
    private val V4_SIDECAR: Map<String, SettingsSidecarEntry> = mapOf(SETTING_THEME to sc("ember", 1796648460000L, D, "ember"))

    /** V2's settings before the cycle (as desktop). */
    private val V2_LOCAL: Map<String, SettingValue> = mapOf(
        SETTING_THEME to tok("paper"),
        SETTING_LIST_SORT to tok("recent"),
        SETTING_LIST_FILTER to tok("all"),
        SETTING_MESSAGE_SOUND to tok("chime"),
        SETTING_RINGTONE to tok("classic"),
        SETTING_COUNT_MUTED to SettingValue.Flag(false),
    )

    /** Desktop's canShow: its vocabulary but a theme or ringtone "system", and "custom". */
    private fun desktopCanShow(key: String, v: SettingValue): Boolean {
        val def = settingKeyDef(key) ?: return false
        return when (v) {
            is SettingValue.Flag -> def.type == SettingType.Flag
            is SettingValue.Token -> def.type == SettingType.Token && v.text in def.vocabulary && v.text != WIRE_CUSTOM &&
                !(key == SETTING_THEME && v.text == "system") && !(key == SETTING_RINGTONE && v.text == "system")
            is SettingValue.Whole -> false
        }
    }

    private val asDesktop: (String, SettingValue) -> Boolean = { k, v -> desktopCanShow(k, v) }

    @JvmStatic
    fun main(args: Array<String>) {
        val code = try {
            testGolden()
            testHostile()
            testMergeVectors()
            testStickers()
            testCycles()
            testSidecarAndDeviceId()
            if (failures == 0) 0 else 1
        } catch (e: Throwable) {
            println("SETTINGS SYNC CHECK ABORTED: " + e::class.simpleName + ": " + e.message)
            e.printStackTrace()
            2
        }
        println(
            if (code == 0) "\nSETTINGS SYNC CHECK OK ($passes checks)"
            else "\nSETTINGS SYNC CHECK FAILED ($failures of " + (passes + failures) + " checks failed)",
        )
        exitProcess(code)
    }

    // -----------------------------------------------------------------------------------------
    // helpers

    private fun section(title: String) = println(title)

    private fun check(name: String, ok: Boolean, detail: String = "") {
        if (ok) passes++ else failures++
        println("  [" + (if (ok) "ok" else "FAIL") + "] " + name + (if (!ok && detail.isNotEmpty()) "  -- $detail" else ""))
    }

    private fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun kind(text: String): SettingsFileKind = decodeSettingsFile(text.encodeToByteArray()).kind

    /** One entry as compact JSON; [v] and [t] are raw JSON. */
    private fun ent(key: String, v: String, by: String = D, t: String = T1.toString()): String =
        "\"" + key + "\":{\"by\":\"" + by + "\",\"t\":" + t + ",\"v\":" + v + "}"

    private fun fileOf(vararg entries: String): String = "{\"keys\":{" + entries.joinToString(",") + "},\"v\":1}"

    private fun desktopSnap(
        local: Map<String, SettingValue>,
        sidecar: Map<String, SettingsSidecarEntry>?,
        changedAt: Map<String, Long> = emptyMap(),
        device: String = D,
    ): SettingsSnapshot = takeSettingsSnapshot(ALL, local, sidecar, changedAt, device, NOW)

    private fun mergeAsDesktop(remote: Map<String, SettingsEntry>?, snap: SettingsSnapshot) = mergeSettings(remote, snap, asDesktop)

    // -----------------------------------------------------------------------------------------

    private fun testGolden() {
        section("the golden file")
        val golden = GOLDEN.encodeToByteArray()
        check("the fixture is the spec's 1067 bytes", golden.size == 1067 && sha256(golden) == GOLDEN_SHA256, "size " + golden.size)
        val written = encodeSettingsFile(GOLDEN_ENTRIES)
        check("encoding the golden entries gives the golden bytes, byte for byte", written.contentEquals(golden), written.decodeToString())
        val read = decodeSettingsFile(golden)
        check("decoding the golden bytes gives the golden entries", read.kind == SettingsFileKind.Present && read.entries == GOLDEN_ENTRIES)
        val empty = EMPTY.encodeToByteArray()
        check("the empty-keys fixture is the spec's 36 bytes", empty.size == 36 && sha256(empty) == EMPTY_SHA256)
        check("encoding no entries gives those 36 bytes", encodeSettingsFile(emptyMap()).contentEquals(empty))
        val e = decodeSettingsFile(empty)
        check("which read as Present with no entries", e.kind == SettingsFileKind.Present && e.entries.isEmpty())
    }

    private fun testHostile() {
        section("reading: hostile and edge inputs")
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val unreadable = SettingsFileKind.Unreadable
        val present = SettingsFileKind.Present
        check("H1 zero bytes: Absent", decodeSettingsFile(ByteArray(0)).kind == SettingsFileKind.Absent)
        check("H1 only whitespace: Absent", kind("  \n") == SettingsFileKind.Absent)
        check("H1 a lone byte-order mark: Absent", decodeSettingsFile(bom).kind == SettingsFileKind.Absent)
        check("a form feed is no JSON whitespace: Unreadable, never Absent", kind("\u000C") == unreadable)
        val h2 = decodeSettingsFile(bom + GOLDEN.encodeToByteArray())
        check("H2 the golden file behind a byte-order mark: Present, same entries", h2.kind == present && h2.entries == GOLDEN_ENTRIES)
        check("H2 the golden file behind two byte-order marks: Unreadable (only one is skipped)", decodeSettingsFile(bom + bom + GOLDEN.encodeToByteArray()).kind == unreadable)
        check("H3 v 2: Newer", kind("{\"keys\":{},\"v\":2}") == SettingsFileKind.Newer)
        check("H3 v 2 with any shape: Newer", kind("{\"v\":2,\"anything\":[]}") == SettingsFileKind.Newer)
        check("H3 a \".\" inside a string is text: Newer", kind("{\"v\":2,\"note\":\"\\\"1.\"}") == SettingsFileKind.Newer)
        // A byte from 0x80 up (here the UTF-8 of an e with an acute accent) is no control character.
        check("H3 non-ASCII text (UTF-8) inside a string: Newer", kind("{\"v\":2,\"note\":\"caf\u00e9\"}") == SettingsFileKind.Newer)
        for (bad in listOf("{\"keys\":{},\"v\":0}", "{\"keys\":{},\"v\":\"1\"}", "{\"keys\":{},\"v\":1.5}", "{\"keys\":{}}")) {
            check("H4 $bad: Unreadable", kind(bad) == unreadable)
        }
        // Rule 4 comes before the version: a v 2 file that is not RFC 8259 JSON is not "newer".
        check("H4 v 2 with a raw TAB inside a string: Unreadable", kind("{\"v\":2,\"note\":\"a\tb\"}") == unreadable)
        check("H4 v 2 with the escape \\w inside a string: Unreadable", kind("{\"v\":2,\"note\":\"\\w\"}") == unreadable)
        check("H5 another root member: Unreadable", kind("{\"keys\":{},\"v\":1,\"extra\":true}") == unreadable)
        // The spec's entry: by 0123456789abcdef, t 1796637600000 (ent's defaults), v 5.
        check("H6 a number for a known string key: Unreadable", kind(fileOf(ent("theme", "5"))) == unreadable)
        for (bad in listOf("\"Ember\"", "\"a b\"", "\"" + "a".repeat(33) + "\"")) {
            check("H7 theme $bad: Unreadable", kind(fileOf(ent("theme", bad))) == unreadable)
        }
        // An escape RFC 8259 does not have (Qt alone would read it as "warm").
        check("H7 theme \"\\warm\": Unreadable", kind(fileOf(ent("theme", "\"\\warm\""))) == unreadable)
        check("a 32-character token is fine", kind(fileOf(ent("theme", "\"" + "a".repeat(32) + "\""))) == present)
        val h8 = decodeSettingsFile(fileOf(ent("theme", "\"midnight\"")).encodeToByteArray())
        check(
            "H8 a theme from a future app: Present, and neither app can show it",
            h8.kind == present && h8.entries[SETTING_THEME]?.v == tok("midnight") &&
                !desktopCanShow(SETTING_THEME, tok("midnight")) && !androidCanShow(SETTING_THEME, tok("midnight")),
        )
        for (by in listOf("0123456789ABCDEF", "0123")) {
            check("H9 by $by: Unreadable", kind(fileOf(ent("theme", "\"paper\"", by))) == unreadable)
        }
        // The last five are not RFC 8259 numbers (a digit must follow "." and "e"; no "+"; no leading zero).
        for (t in listOf(
            "0", "4102444800001", "1.5", "\"1796637600000\"",
            "1796637600000.", "179663760000.e1", "1796637600000e", "+1796637600000", "01796637600000",
        )) {
            check("H10 t $t: Unreadable", kind(fileOf(ent("theme", "\"paper\"", D, t))) == unreadable)
        }
        check("t 1 and t 4102444800000 are in range", kind(fileOf(ent("theme", "\"paper\"", D, "1"), ent("list_sort", "\"name\"", D, "4102444800000"))) == present)
        val h11 = decodeSettingsFile(fileOf(ent("theme", "\"paper\"", D, "1796637600000.0")).encodeToByteArray())
        check(
            "H11 t 1796637600000.0: Present, written back as digits",
            h11.kind == present && h11.entries[SETTING_THEME]?.t == T1 &&
                encodeSettingsFile(h11.entries).decodeToString().contains("\"t\": 1796637600000,\n"),
        )
        check("t 1.7966376e12 reads as the same time", decodeSettingsFile(fileOf(ent("theme", "\"paper\"", D, "1.7966376e12")).encodeToByteArray()).entries[SETTING_THEME]?.t == T1)
        check("H12 an entry with a fourth member: Unreadable", kind(fileOf("\"theme\":{\"by\":\"" + D + "\",\"t\":" + T1 + ",\"v\":\"paper\",\"w\":1}")) == unreadable)
        check("H12 an entry without by: Unreadable", kind(fileOf("\"theme\":{\"t\":" + T1 + ",\"v\":\"paper\"}")) == unreadable)
        check("H13 key Theme: Unreadable", kind(fileOf(ent("Theme", "\"paper\""))) == unreadable)
        check("H13 key 9lives: Unreadable", kind(fileOf(ent("9lives", "true"))) == unreadable)
        for ((raw, value) in listOf("-7" to SettingValue.Whole(-7), "true" to SettingValue.Flag(true), "\"abc\"" to tok("abc"))) {
            val d = decodeSettingsFile(fileOf(ent("x_example", raw, P, "1")).encodeToByteArray())
            val again = decodeSettingsFile(encodeSettingsFile(d.entries))
            check(
                "H14 an unknown key with $raw: Present, carried exactly through a write",
                d.kind == present && d.entries["x_example"] == en(value, 1, P) && again.entries == d.entries,
            )
        }
        val minus7 = decodeSettingsFile(fileOf(ent("x_example", "-7", P, "1")).encodeToByteArray())
        check("H14 ... and -7 is written back as -7", encodeSettingsFile(minus7.entries).decodeToString().contains("\"v\": -7\n"))
        for (raw in listOf("1.5", "null", "[]", "{}", "9007199254740992", "0.", "-.0")) {
            check("H15 an unknown key with $raw: Unreadable", kind(fileOf(ent("x_example", raw, P, "1"))) == unreadable)
        }
        val keys64 = (0 until 64).map { ent("k$it", "true", P, "1") }
        check("64 keys: Present", kind(fileOf(*keys64.toTypedArray())) == present)
        check("H16 65 keys: Unreadable", kind(fileOf(*(keys64 + ent("k64", "true", P, "1")).toTypedArray())) == unreadable)
        val small = "{\"keys\":{},\"v\":1}"
        check("65536 bytes: Present", kind(small + " ".repeat(65536 - small.length)) == present)
        check("H16 65537 bytes: Unreadable", kind(small + " ".repeat(65537 - small.length)) == unreadable)
        val h17 = decodeSettingsFile(small.encodeToByteArray())
        check("H17 the compact empty file: Present, no entries", h17.kind == present && h17.entries.isEmpty())
        check("a repeated root member: Unreadable", kind("{\"keys\":{},\"keys\":{},\"v\":1}") == unreadable)
        check("a repeated member in an entry: Unreadable", kind(fileOf("\"theme\":{\"by\":\"" + D + "\",\"by\":\"" + D + "\",\"t\":1,\"v\":\"paper\"}")) == unreadable)
        check("a trailing comma: Unreadable", kind("{\"keys\":{},\"v\":1,}") == unreadable)
        val badUtf8 = fileOf(ent("theme", "\"paper\"")).encodeToByteArray() + byteArrayOf(0x20, 0xFF.toByte())
        check("bytes that are not UTF-8: Unreadable", decodeSettingsFile(badUtf8).kind == unreadable)
    }

    private fun testMergeVectors() {
        section("merge vectors (as desktop unless they say Android)")
        run {
            val snap = desktopSnap(mapOf(SETTING_THEME to tok("paper"), SETTING_LIST_SORT to tok("name"), SETTING_MESSAGE_SOUND to tok("chime")), null)
            val m = mergeAsDesktop(null, snap)
            val want = mapOf(SETTING_LIST_SORT to en("name", NOW, D), SETTING_MESSAGE_SOUND to en("chime", NOW, D), SETTING_THEME to en("paper", NOW, D))
            check("V1 no file: exactly the three set values go up, stamped now by this device", m.upload && m.output == want && m.applies.isEmpty())
            check("V1 the sidecar: those three, local = the value", m.sidecar == want.mapValues { SettingsSidecarEntry(it.value, it.value.v) })
        }
        val m2 = mergeAsDesktop(GOLDEN_ENTRIES, desktopSnap(V2_LOCAL, null))
        check("V2 first contact with the golden file: no PUT, x_example carried", !m2.upload && m2.output == GOLDEN_ENTRIES)
        check(
            "V2 the file's showable values that differ are applied",
            m2.applies == mapOf(
                SETTING_CHAT_BACKGROUND to tok("nature"),
                SETTING_COUNT_MUTED to SettingValue.Flag(true),
                SETTING_LIST_FILTER to tok("unread"),
                SETTING_LIST_SORT to tok("name"),
                SETTING_RINGTONE to tok("uk"),
            ),
        )
        val v2Locals: Map<String, SettingValue> = mapOf(
            SETTING_CHAT_BACKGROUND to tok("nature"),
            SETTING_COUNT_MUTED to SettingValue.Flag(true),
            SETTING_LIST_FILTER to tok("unread"),
            SETTING_LIST_SORT to tok("name"),
            SETTING_MESSAGE_SOUND to tok("chime"),
            SETTING_RINGTONE to tok("uk"),
            SETTING_THEME to tok("paper"),
        )
        check(
            "V2 the sidecar: the file's seven entries; custom and system leave the settings here as they were",
            m2.sidecar == GOLDEN_ENTRIES.filterKeys { it in ALL }.mapValues { SettingsSidecarEntry(it.value, v2Locals[it.key]) },
        )
        run {
            val local = V2_LOCAL + m2.applies + (SETTING_THEME to tok("ember"))
            val m = mergeAsDesktop(GOLDEN_ENTRIES, desktopSnap(local, m2.sidecar, mapOf(SETTING_THEME to 1796648460000L)))
            check(
                "V3 a theme picked here after the file's beats it: PUT with only the theme replaced",
                m.upload && m.output == GOLDEN_ENTRIES + (SETTING_THEME to en("ember", 1796648460000L, D)) && m.applies.isEmpty(),
            )
        }
        val warmT4 = mapOf(SETTING_THEME to en("warm", T4, P))
        run {
            val m = mergeAsDesktop(warmT4, desktopSnap(mapOf(SETTING_THEME to tok("ember")), V4_SIDECAR))
            check(
                "V4 a newer theme from the phone is applied; no PUT",
                !m.upload && m.applies == mapOf(SETTING_THEME to tok("warm")) && m.sidecar == mapOf(SETTING_THEME to sc("warm", T4, P, "warm")),
            )
        }
        run {
            val m = mergeAsDesktop(warmT4, desktopSnap(mapOf(SETTING_THEME to tok("paper")), V4_SIDECAR, mapOf(SETTING_THEME to 1796649600000L)))
            check("V5 the file's theme is newer than the change here: it is applied; no PUT", !m.upload && m.applies == mapOf(SETTING_THEME to tok("warm")))
        }
        run {
            val m = mergeAsDesktop(
                warmT4,
                desktopSnap(mapOf(SETTING_THEME to tok("paper")), mapOf(SETTING_THEME to sc("warm", T4, P, "warm")), mapOf(SETTING_THEME to 1796600000000L)),
            )
            check(
                "V6 a clock 14 h behind: the change is stamped T4 + 1 and goes up",
                m.upload && m.output == mapOf(SETTING_THEME to en("paper", 1796650200001L, D)) && m.applies.isEmpty(),
            )
        }
        run {
            val side = mapOf(SETTING_THEME to sc("system", T3, P, "paper"))
            val m = mergeAsDesktop(mapOf(SETTING_THEME to en("system", T3, P)), desktopSnap(mapOf(SETTING_THEME to tok("paper")), side))
            check("V7 a theme this app cannot show, kept since: nothing applied, nothing sent", !m.upload && m.applies.isEmpty() && m.sidecar == side)
        }
        run {
            val m = mergeAsDesktop(warmT4, desktopSnap(mapOf(SETTING_THEME to tok("paper")), mapOf(SETTING_THEME to sc("ember", T2, D, "ember")), mapOf(SETTING_THEME to T4)))
            check("V8 the same time: the larger device id (the phone's) wins and is applied", !m.upload && m.applies == mapOf(SETTING_THEME to tok("warm")))
            val swapped = mergeAsDesktop(
                mapOf(SETTING_THEME to en("warm", T4, D)),
                desktopSnap(mapOf(SETTING_THEME to tok("paper")), mapOf(SETTING_THEME to sc("ember", T2, P, "ember")), mapOf(SETTING_THEME to T4), device = P),
            )
            check(
                "V8 with the two ids swapped, the change here wins and goes up",
                swapped.upload && swapped.output == mapOf(SETTING_THEME to en("paper", T4, P)) && swapped.applies.isEmpty(),
            )
        }
        run {
            val snap = takeSettingsSnapshot(ANDROID_OWNED_KEYS, mapOf(SETTING_RINGTONE to tok(WIRE_CUSTOM)), null, emptyMap(), A, NOW)
            val m = mergeSettings(GOLDEN_ENTRIES, snap, ::androidCanShow)
            check(
                "V9 Android, first contact: the file's showable values are applied, uk over a picked phone sound",
                m.applies == mapOf(
                    SETTING_THEME to tok("system"),
                    SETTING_LIST_SORT to tok("name"),
                    SETTING_LIST_FILTER to tok("unread"),
                    SETTING_CHAT_BACKGROUND to tok("nature"),
                    SETTING_RINGTONE to tok("uk"),
                ),
            )
            check("V9 no PUT; count_muted and x_example carried untouched", !m.upload && m.output == GOLDEN_ENTRIES)
            check(
                "V9 the custom message sound is not applied, and count_muted is not this app's",
                m.sidecar[SETTING_MESSAGE_SOUND] == SettingsSidecarEntry(en(WIRE_CUSTOM, T2, P), null) && SETTING_COUNT_MUTED !in m.sidecar,
            )
        }
        run {
            val side = mapOf(SETTING_THEME to sc("warm", T4, P, "warm"), SETTING_LIST_SORT to sc("name", T1, D, "name"))
            val m = mergeAsDesktop(null, desktopSnap(mapOf(SETTING_THEME to tok("warm"), SETTING_LIST_SORT to tok("name")), side))
            check(
                "V10 the file was deleted: it is recreated from the sidecar's entries, unchanged",
                m.upload && m.output == mapOf(SETTING_THEME to en("warm", T4, P), SETTING_LIST_SORT to en("name", T1, D)) && m.applies.isEmpty(),
            )
        }
        run {
            val empty = decodeSettingsFile("{\"keys\":{},\"v\":1}".encodeToByteArray())
            val m = mergeAsDesktop(empty.entries, desktopSnap(mapOf(SETTING_THEME to tok("vivid")), null))
            check("V12 a present but empty file takes this app's set values", m.upload && m.output == mapOf(SETTING_THEME to en("vivid", NOW, D)))
        }
        // call_background (added 2026-12-12, #225).
        run {
            val local = V2_LOCAL + m2.applies + (SETTING_CALL_BACKGROUND to tok("beach"))
            val m = mergeAsDesktop(GOLDEN_ENTRIES, desktopSnap(local, m2.sidecar, mapOf(SETTING_CALL_BACKGROUND to 1796648405000L)))
            check(
                "V15 a call background picked here, missing from the file: PUT with golden plus it, nothing applied",
                m.upload && m.output == GOLDEN_ENTRIES + (SETTING_CALL_BACKGROUND to en("beach", 1796648405000L, D)) && m.applies.isEmpty(),
            )
        }
        run {
            val custom = GOLDEN_ENTRIES + (SETTING_CALL_BACKGROUND to en(WIRE_CUSTOM, T1, D))
            val m = mergeSettings(custom, takeSettingsSnapshot(ANDROID_OWNED_KEYS, emptyMap(), null, emptyMap(), A, NOW), ::androidCanShow)
            check(
                "V16 Android, a call background \"custom\" from desktop: not applied, carried, recorded with local null, no PUT",
                SETTING_CALL_BACKGROUND !in m.applies && m.output[SETTING_CALL_BACKGROUND] == en(WIRE_CUSTOM, T1, D) &&
                    m.sidecar[SETTING_CALL_BACKGROUND] == SettingsSidecarEntry(en(WIRE_CUSTOM, T1, D), null) && !m.upload,
            )
            val library = GOLDEN_ENTRIES + (SETTING_CALL_BACKGROUND to en("library", T1, D))
            val l = mergeSettings(library, takeSettingsSnapshot(ANDROID_OWNED_KEYS, emptyMap(), null, emptyMap(), A, NOW), ::androidCanShow)
            check(
                "V16 the same file with \"library\": applied, no PUT",
                l.applies[SETTING_CALL_BACKGROUND] == tok("library") && !l.upload &&
                    l.sidecar[SETTING_CALL_BACKGROUND] == SettingsSidecarEntry(en("library", T1, D), tok("library")),
            )
        }
        run {
            val pictures = listOf("office", "home", "abstract", "beach", "park", "theater", "library", "space_station")
            check(
                "call_background: off, blur and the eight pictures are showable on both apps; custom on neither",
                (listOf("off", "blur") + pictures).all { androidCanShow(SETTING_CALL_BACKGROUND, tok(it)) && desktopCanShow(SETTING_CALL_BACKGROUND, tok(it)) } &&
                    !androidCanShow(SETTING_CALL_BACKGROUND, tok(WIRE_CUSTOM)) && !desktopCanShow(SETTING_CALL_BACKGROUND, tok(WIRE_CUSTOM)) &&
                    !androidCanShow(SETTING_CALL_BACKGROUND, tok("aquarium")),
            )
            check(
                "call_background is a known string key: a boolean there is Unreadable, a future picture is Present",
                kind(fileOf(ent("call_background", "true"))) == SettingsFileKind.Unreadable &&
                    kind(fileOf(ent("call_background", "\"aquarium\""))) == SettingsFileKind.Present,
            )
        }
    }

    // -----------------------------------------------------------------------------------------
    // added sticker sets: one boolean key each (V17-V21, the same in desktop's settings_sync_logic_test.cpp)

    private fun testStickers() {
        val loop = "stickers_loop"
        val sea = "stickers_sea_1"
        val yes = SettingValue.Flag(true)
        val no = SettingValue.Flag(false)
        fun run(local: Map<String, SettingValue>, sidecar: Map<String, SettingsSidecarEntry>?, remote: Map<String, SettingsEntry>, at: Map<String, Long> = emptyMap()) =
            mergeSettings(remote, takeSettingsSnapshot(ANDROID_OWNED_KEYS, local, sidecar, at, A, NOW), ::androidCanShow)
        check("a set's key and back", stickerKey("sea-1") == sea && stickerSetOf(sea) == "sea-1")
        check(
            "what is no set's key",
            !isStickerKey("stickers_a") && !isStickerKey(EVERY_STICKER_KEY) && !isStickerKey("stickers__ab") && !isStickerKey("stickers_12345678901234567"),
        )
        check("a set's key holds a boolean", kind(fileOf(ent(loop, "\"yes\""))) == SettingsFileKind.Unreadable)
        run {
            val m = run(mapOf(loop to yes), emptyMap(), GOLDEN_ENTRIES, mapOf(loop to T3))
            check(
                "V17 an added set goes up beside everything else",
                m.upload && m.output == GOLDEN_ENTRIES + (loop to en(yes, T3, A)) && loop !in m.applies && m.sidecar[loop]?.local == yes,
            )
        }
        run {
            val remote = mapOf(loop to en(no, T2, P))
            val m = run(mapOf(loop to yes), mapOf(loop to SettingsSidecarEntry(en(yes, T1, D), yes)), remote)
            check("V18 removed on another device: removed here, nothing sent", !m.upload && m.applies[loop] == no)
            val again = run(mapOf(loop to no), m.sidecar, remote)
            check("V18 the next cycle is quiet", !again.upload && again.applies.isEmpty())
            val back = run(mapOf(loop to yes), m.sidecar, remote)
            check("V18 added again here: it goes up, newer", back.upload && back.output[loop]?.v == yes && back.output[loop]?.by == A)
        }
        run {
            val m = run(emptyMap(), null, mapOf(loop to en(yes, T2, P)))
            check("V19 a set added elsewhere is added here", !m.upload && m.applies[loop] == yes)
        }
        run {
            val m = run(mapOf(sea to yes), emptyMap(), mapOf(loop to en(yes, T2, P)), mapOf(sea to T3))
            check(
                "V20 two devices, two sets: both are kept",
                m.upload && m.output.size == 2 && m.output[loop]?.v == yes && m.output[sea]?.v == yes && m.applies == mapOf(loop to yes),
            )
            val scope = "a".repeat(40)
            check("the record holds both, and reads back", m.sidecar.size == 2 && decodeSettingsSidecar(encodeSettingsSidecar(scope, m.sidecar), scope) == m.sidecar)
            check("nothing is pending then", !settingsPushPending(ANDROID_OWNED_KEYS, mapOf(sea to yes, loop to yes), m.sidecar))
            check("a set removed since is pending", settingsPushPending(ANDROID_OWNED_KEYS, mapOf(sea to no, loop to yes), m.sidecar))
        }
        run {
            val remote = (0 until MAX_STICKER_KEYS).associate { "stickers_s" + it.toString().padStart(2, '0') to en(no, T2, P) }
            val m = run(mapOf(loop to yes), emptyMap(), remote)
            check("V21 one too many stays on this device", !m.upload && m.output == remote && loop !in m.sidecar)
            val known = run(mapOf("stickers_s00" to yes), emptyMap(), remote, mapOf("stickers_s00" to T3))
            check("V21 one of those still changes", known.upload && known.output["stickers_s00"]?.v == yes)
        }
    }

    // -----------------------------------------------------------------------------------------
    // cycles against an in-memory server

    private class Clock : FolderSyncClock {
        var now = 0L

        override fun nowMs(): Long = now

        override suspend fun sleep(ms: Long) {
            if (ms > 0) now += ms
        }
    }

    /** One file, with an ETag that changes on every write, as a real server does; every request takes 40 ms. */
    private class Remote(val clock: Clock) : FolderRemote {
        override val accountKnown: Boolean = true
        var body: ByteArray? = null
        var etag = ""

        /** Answer every create with 412 while the file stays missing: a server that cannot make one. */
        var refuseCreates = false

        /** When set, the next GET answers this instead of the file (once). */
        var nextGet: DavGet? = null
        private var next = 1
        val log = ArrayList<String>()
        val sentAt = ArrayList<Long>()

        fun store(b: ByteArray) {
            body = b.copyOf()
            etag = "\"e" + next++ + "\""
        }

        override suspend fun get(name: String): DavGet {
            sentAt.add(clock.now)
            clock.now += 40
            val b = body
            val forced = nextGet
            nextGet = null
            val answer = forced ?: if (b == null) DavGet(404) else DavGet(200, etag, b.copyOf())
            log.add("GET:" + answer.status)
            return answer
        }

        override suspend fun put(name: String, body: ByteArray, ifMatch: String?): Int {
            sentAt.add(clock.now)
            clock.now += 40
            val status = when {
                ifMatch == null -> if (this.body != null || refuseCreates) 412 else 201
                this.body == null || ifMatch != etag -> 412
                else -> 204
            }
            if (status == 201 || status == 204) store(body)
            log.add("PUT:" + status + ":" + (ifMatch ?: "*"))
            return status
        }

        override suspend fun delete(name: String): Int = 405
    }

    private class Local(var values: Map<String, SettingValue>) : SettingsLocal {
        val applied = LinkedHashMap<String, SettingValue>()
        var holdAll = false

        /** Keys whose apply does not land (a write that failed): nothing is stored for them. */
        var refuse: Set<String> = emptySet()

        /** Keys whose keepStored fails (a write that failed): held although the value already shows. */
        var keepRefuse: Set<String> = emptySet()

        /** Every keepStored asked for, in order. */
        val kept = ArrayList<String>()

        /** Runs as each apply starts: a pick the user makes while that apply waits for its write. */
        var onApply: ((String) -> Unit)? = null

        override fun isAttached(): Boolean = true

        override fun readLocal(): Map<String, SettingValue> = values

        override fun applyHeld(key: String): Boolean = holdAll

        override suspend fun apply(key: String, value: SettingValue): Boolean {
            onApply?.invoke(key)
            if (key in refuse) return false
            applied[key] = value
            values = values + (key to value)
            return true
        }

        override suspend fun keepStored(key: String, value: SettingValue): Boolean {
            kept.add(key)
            return key !in keepRefuse
        }
    }

    private fun cycle(remote: Remote, local: Local, snap: SettingsSnapshot, canShow: (String, SettingValue) -> Boolean = asDesktop): SettingsCycleResult =
        runBlocking { runSettingsSyncCycle(remote, local, snap, canShow, SelfInconsistent412Tracker(), clock = remote.clock, random = Random(7)) }

    private fun testCycles() {
        section("cycles")
        run {
            val remote = Remote(Clock())
            val snap = desktopSnap(mapOf(SETTING_THEME to tok("paper"), SETTING_LIST_SORT to tok("name"), SETTING_MESSAGE_SOUND to tok("chime")), null)
            val r = cycle(remote, Local(snap.local), snap)
            val s = r.end as? SettingsCycleEnd.Synced
            check("V1 GET 404, then one PUT with If-None-Match: *", s != null && s.uploaded && remote.log == listOf("GET:404", "PUT:201:*"), remote.log.toString())
            val body = remote.body
            check("V1 the file holds the three entries", body != null && decodeSettingsFile(body).entries == mergeAsDesktop(null, snap).output)
            check(
                "V1 its log line",
                settingsSyncCycleLine(r.outcomeName, "switch-on", r.lastStatus, r.requests, r.elapsedMs, 0, 0)
                    .startsWith("SettingsSync: cycle outcome=uploaded origin=switch-on http=2xx requests=2 ms="),
            )
        }
        run {
            val remote = Remote(Clock())
            val side = mapOf(SETTING_THEME to sc("warm", T4, P, "warm"), SETTING_LIST_SORT to sc("name", T1, D, "name"))
            val snap = desktopSnap(mapOf(SETTING_THEME to tok("warm"), SETTING_LIST_SORT to tok("name")), side)
            val s = cycle(remote, Local(snap.local), snap).end as? SettingsCycleEnd.Synced
            check("V10 the deleted file is recreated with If-None-Match: *", s != null && s.uploaded && remote.log == listOf("GET:404", "PUT:201:*"), remote.log.toString())
        }
        run {
            val remote = Remote(Clock())
            remote.store(encodeSettingsFile(mapOf(SETTING_THEME to en("warm", T4, P))))
            val snap = desktopSnap(mapOf(SETTING_THEME to tok("ember")), V4_SIDECAR)
            val local = Local(mapOf(SETTING_THEME to tok("paper")))   // changed here after the snapshot
            val s = cycle(remote, local, snap).end as? SettingsCycleEnd.Synced
            check(
                "V11 a theme changed here during the cycle is not applied over",
                s != null && local.applied.isEmpty() && s.held == setOf(SETTING_THEME) && remote.log == listOf("GET:200"),
            )
            check("V11 and its sidecar entry stays as it was", s != null && s.sidecar[SETTING_THEME] == V4_SIDECAR[SETTING_THEME])
            if (s != null) {
                // The next cycle stamps the user's paper with its own time, and it beats the phone's warm.
                val s2 = cycle(remote, local, desktopSnap(local.values, s.sidecar, mapOf(SETTING_THEME to T4 + 60000))).end as? SettingsCycleEnd.Synced
                val body = remote.body
                check(
                    "V11 the next cycle uploads the user's paper",
                    s2 != null && s2.uploaded && body != null && decodeSettingsFile(body).entries == mapOf(SETTING_THEME to en("paper", T4 + 60000, D)),
                    remote.log.toString(),
                )
            }
        }
        run {
            // V11 at a first contact (no sidecar at all): the held theme gets no entry.
            val remote = Remote(Clock())
            remote.store(encodeSettingsFile(mapOf(SETTING_THEME to en("warm", T4, P))))
            val local = Local(mapOf(SETTING_THEME to tok("paper")))   // changed here after the snapshot
            val s = cycle(remote, local, desktopSnap(mapOf(SETTING_THEME to tok("ember")), null)).end as? SettingsCycleEnd.Synced
            check(
                "V11 a held key with no old entry has none",
                s != null && local.applied.isEmpty() && s.held == setOf(SETTING_THEME) && SETTING_THEME !in s.sidecar,
            )
        }
        run {
            // M8 is judged when the sidecar is recorded: the ringtone's apply did not land while its stored value
            // was still the snapshot's, then the user picked another ringtone while a later apply (count_muted,
            // after the ringtone in the key order) waited for its write. By the record it MOVED: (b), and at a
            // first contact that is no entry, so the next cycle stamps the user's pick.
            val remote = Remote(Clock())
            remote.store(GOLDEN.encodeToByteArray())
            val local = Local(V2_LOCAL)
            local.refuse = setOf(SETTING_RINGTONE)
            local.onApply = { k -> if (k == SETTING_COUNT_MUTED) local.values = local.values + (SETTING_RINGTONE to tok("bright")) }
            val s = cycle(remote, local, desktopSnap(V2_LOCAL, null)).end as? SettingsCycleEnd.Synced
            check(
                "M8 a held key the user changed after its own attempt, before the record, is (b): no entry",
                s != null && s.held == setOf(SETTING_RINGTONE) && SETTING_RINGTONE !in s.sidecar && SETTING_COUNT_MUTED in local.applied,
            )
        }
        run {
            // V14 held at first contact (M8): V2's cycle, but two applies are held. The ringtone's while its stored
            // value stays classic (a: not the user's doing; here the apply does not land, on a phone also a ringing
            // call); the list sort's because the user picked unread during the cycle (b).
            val remote = Remote(Clock())
            remote.store(GOLDEN.encodeToByteArray())
            val local = Local(V2_LOCAL + (SETTING_LIST_SORT to tok("unread")))   // the user's pick, after the snapshot
            local.refuse = setOf(SETTING_RINGTONE)
            val s = cycle(remote, local, desktopSnap(V2_LOCAL, null)).end as? SettingsCycleEnd.Synced
            val v2Sidecar = mergeAsDesktop(GOLDEN_ENTRIES, desktopSnap(V2_LOCAL, null)).sidecar
            check(
                "V14 (a) the held ringtone is recorded as the file's entry with local = the snapshot's classic; " +
                    "(b) the list sort the user changed has no entry; the other five as in V2",
                s != null && s.held == setOf(SETTING_LIST_SORT, SETTING_RINGTONE) && !s.uploaded &&
                    s.sidecar == v2Sidecar - SETTING_LIST_SORT +
                    (SETTING_RINGTONE to SettingsSidecarEntry(GOLDEN_ENTRIES.getValue(SETTING_RINGTONE), tok("classic"))),
            )
            if (s != null) {
                // The next cycle: nothing changed here for the ringtone, so the file's uk is applied, never pushed
                // over; the user's unread is stamped at its change (13:00:05) and uploaded.
                local.refuse = emptySet()
                local.applied.clear()
                val again = desktopSnap(local.values, s.sidecar, mapOf(SETTING_LIST_SORT to 1796648405000L))
                val s2 = cycle(remote, local, again).end as? SettingsCycleEnd.Synced
                check("V14 next cycle: (a) the file's uk is applied, and nothing else", s2 != null && local.applied == mapOf(SETTING_RINGTONE to tok("uk")))
                val body = remote.body
                check(
                    "V14 next cycle: (b) the user's unread is uploaded, the file otherwise unchanged",
                    s2 != null && s2.uploaded && body != null &&
                        decodeSettingsFile(body).entries == GOLDEN_ENTRIES + (SETTING_LIST_SORT to en("unread", 1796648405000L, D)),
                    remote.log.toString(),
                )
            }
        }
        // Ringtone uk from a phone in the file; classic here.
        val ukFile = encodeSettingsFile(mapOf(SETTING_RINGTONE to en("uk", T3, P)))
        val classic = mapOf(SETTING_RINGTONE to tok("classic"))
        run {
            val remote = Remote(Clock())
            remote.store(ukFile)
            val local = Local(classic)
            local.holdAll = true
            val snap = takeSettingsSnapshot(ANDROID_OWNED_KEYS, classic, null, emptyMap(), A, NOW)
            val s = cycle(remote, local, snap, ::androidCanShow).end as? SettingsCycleEnd.Synced
            check(
                "V14 (a) as Android while a call rings: the file's entry, local = the snapshot's classic",
                s != null && s.held == setOf(SETTING_RINGTONE) && s.sidecar == mapOf(SETTING_RINGTONE to sc("uk", T3, P, "classic")),
            )
        }
        run {
            // M8 (a) also when an old entry exists: the file's entry replaces it, local = the snapshot's.
            val remote = Remote(Clock())
            remote.store(encodeSettingsFile(mapOf(SETTING_THEME to en("warm", T4, P))))
            val local = Local(mapOf(SETTING_THEME to tok("ember")))
            local.refuse = setOf(SETTING_THEME)
            val s = cycle(remote, local, desktopSnap(local.values, V4_SIDECAR)).end as? SettingsCycleEnd.Synced
            check("M8 held with an old entry, the value unchanged: the file's entry, local = the snapshot's", s != null && s.sidecar == mapOf(SETTING_THEME to sc("warm", T4, P, "ember")))
        }
        run {
            // Re-read equal to the value being applied (picked here meanwhile, or applied by another install
            // sharing the same storage): applied, never held, nothing to set.
            val remote = Remote(Clock())
            remote.store(ukFile)
            val local = Local(mapOf(SETTING_RINGTONE to tok("uk")))
            val s = cycle(remote, local, desktopSnap(classic, null)).end as? SettingsCycleEnd.Synced
            check(
                "M8 a re-read value already equal to the one being applied counts as applied (once kept stored), never held",
                s != null && s.held.isEmpty() && s.applied == 1 && local.applied.isEmpty() && local.kept == listOf(SETTING_RINGTONE) &&
                    s.sidecar == mapOf(SETTING_RINGTONE to sc("uk", T3, P, "uk")),
            )
        }
        run {
            // The user picked exactly the file's sort during the cycle, but writing it durably failed: no apply,
            // so the key is held, and as it moved since the snapshot (b) its old entry stays. Recording it as
            // applied would let a sidecar naming "name" reach disk ahead of the setting.
            val remote = Remote(Clock())
            remote.store(encodeSettingsFile(mapOf(SETTING_LIST_SORT to en("name", T4, P))))
            val side = mapOf(SETTING_LIST_SORT to sc("recent", T1, D, "recent"))
            val local = Local(mapOf(SETTING_LIST_SORT to tok("name")))   // the user's pick, after the snapshot
            local.keepRefuse = setOf(SETTING_LIST_SORT)
            val s = cycle(remote, local, desktopSnap(mapOf(SETTING_LIST_SORT to tok("recent")), side)).end as? SettingsCycleEnd.Synced
            check(
                "a value already shown but not kept stored is held, never counted as applied",
                s != null && s.applied == 0 && s.held == setOf(SETTING_LIST_SORT) && local.kept == listOf(SETTING_LIST_SORT) &&
                    s.sidecar == side,
            )
        }
        run {
            val remote = Remote(Clock())
            remote.body = "{\"keys\":{},\"v\":1}".encodeToByteArray()
            remote.etag = "\"e9\""
            val snap = desktopSnap(mapOf(SETTING_THEME to tok("vivid")), null)
            cycle(remote, Local(snap.local), snap)
            check("V12 the present empty file is replaced with If-Match, the GET's ETag", remote.log == listOf("GET:200", "PUT:204:\"e9\""), remote.log.toString())
            check("V12 the replace went out 1200 ms after the GET's answer", remote.sentAt.size == 2 && remote.sentAt[1] - (remote.sentAt[0] + 40) == 1200L)
            val body = remote.body
            check("V12 the file holds the theme", body != null && decodeSettingsFile(body).entries == mapOf(SETTING_THEME to en("vivid", NOW, D)))
        }
        run {
            val remote = Remote(Clock())
            remote.body = ByteArray(0)
            remote.etag = "\"e0\""
            val s = cycle(remote, Local(emptyMap()), desktopSnap(emptyMap(), null)).end as? SettingsCycleEnd.Synced
            check("V13 a zero-byte file and nothing set here: nothing is sent", s != null && !s.uploaded && remote.log == listOf("GET:200"))
            val remote2 = Remote(Clock())
            remote2.body = ByteArray(0)
            remote2.etag = "\"e0\""
            val snap2 = desktopSnap(mapOf(SETTING_THEME to tok("paper")), null)
            cycle(remote2, Local(snap2.local), snap2)
            check("V13 with a value set here, the zero-byte file is replaced with If-Match \"e0\"", remote2.log == listOf("GET:200", "PUT:204:\"e0\""), remote2.log.toString())
        }
        run {
            val remote = Remote(Clock())
            remote.refuseCreates = true
            val snap = desktopSnap(mapOf(SETTING_THEME to tok("paper")), null)
            val r = cycle(remote, Local(snap.local), snap)
            check(
                "a server that refuses every create of a missing file: Paused(ServerUnsupported) after 3 PUTs",
                (r.end as? SettingsCycleEnd.Paused)?.pause == FolderSyncPause.ServerUnsupported &&
                    remote.log == listOf("GET:404", "PUT:412:*", "GET:404", "PUT:412:*", "GET:404", "PUT:412:*"),
                remote.log.toString(),
            )
        }
        run {
            val remote = Remote(Clock())
            remote.store("{\"keys\":{},\"v\":2}".encodeToByteArray())
            val snap = desktopSnap(mapOf(SETTING_THEME to tok("paper")), null)
            val r = cycle(remote, Local(snap.local), snap)
            check(
                "a newer file pauses (RemoteNewer) and is never written over",
                (r.end as? SettingsCycleEnd.Paused)?.pause == FolderSyncPause.RemoteNewer && remote.log == listOf("GET:200"),
            )
        }
        run {
            // The size cap is the file's: only a 2xx over it is a damaged file. Any other answer is judged by its
            // status whatever its body (a proxy's large error page on a 503 is a retry, as on desktop).
            val snap = desktopSnap(mapOf(SETTING_THEME to tok("paper")), null)
            val remote = Remote(Clock())
            remote.nextGet = DavGet(200, "\"e1\"", oversize = true)
            val r = cycle(remote, Local(snap.local), snap)
            check(
                "a 2xx body over the cap pauses (RemoteUnreadable), nothing sent",
                (r.end as? SettingsCycleEnd.Paused)?.pause == FolderSyncPause.RemoteUnreadable && remote.log == listOf("GET:200"),
                remote.log.toString(),
            )
            val remote2 = Remote(Clock())
            remote2.nextGet = DavGet(503, oversize = true)
            val r2 = cycle(remote2, Local(snap.local), snap)
            check(
                "a 503 with an error page over the cap is a retry (Failed), never RemoteUnreadable",
                r2.end is SettingsCycleEnd.Failed && remote2.log == listOf("GET:503"),
                remote2.log.toString(),
            )
            val remote3 = Remote(Clock())
            remote3.nextGet = DavGet(401, oversize = true)
            val r3 = cycle(remote3, Local(snap.local), snap)
            check(
                "a 401 with an error page over the cap pauses as AuthRefused",
                (r3.end as? SettingsCycleEnd.Paused)?.pause == FolderSyncPause.AuthRefused && remote3.log == listOf("GET:401"),
                remote3.log.toString(),
            )
            // FolderDav reports "no status yet" as 0 (never below), so desktop's -1 case cannot arise here.
            val remote4 = Remote(Clock())
            remote4.nextGet = DavGet(0, oversize = true)
            val r4 = cycle(remote4, Local(snap.local), snap)
            check(
                "a body past the cap before any status was known is a retry (Failed), never a pause",
                r4.end is SettingsCycleEnd.Failed && remote4.log == listOf("GET:0"),
                remote4.log.toString(),
            )
        }
    }

    private fun testSidecarAndDeviceId() {
        section("sidecar and device id")
        val scope = "00112233445566aa"
        val side = mapOf(
            SETTING_THEME to sc("system", T3, P, "paper"),
            SETTING_MESSAGE_SOUND to SettingsSidecarEntry(en(WIRE_CUSTOM, T2, P), null),
            SETTING_COUNT_MUTED to SettingsSidecarEntry(en(SettingValue.Flag(true), T1, D), SettingValue.Flag(false)),
        )
        val text = encodeSettingsSidecar(scope, side)
        check("the sidecar reads back as written, a null local included", decodeSettingsSidecar(text, scope) == side, text)
        check("another account's sidecar is not used", decodeSettingsSidecar(text, "ffffffffffffffff") == null)
        check("a damaged sidecar is not used (the next cycle is a first contact)", decodeSettingsSidecar(text.dropLast(1), scope) == null)
        check(
            "a device id is 16 lowercase hex digits made from 8 bytes",
            deviceIdFrom(byteArrayOf(0, 1, 2, 3, 4, 5, 6, -1)) == "00010203040506ff" && isDeviceId(deviceIdFrom(ByteArray(8))),
        )
    }
}
