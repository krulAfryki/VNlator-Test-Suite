package com.vnlator.suite

/**
 * Finds in Wine's output that the game crashed or shows a fatal error. Only what ends a program counts: an
 * exception nobody handled, a stack that ran out, a DLL missing at start, a lost graphics device, an error box.
 * Exceptions a program raises and handles itself (protections, C++ throws, thread names) are normal. Crashes of
 * helper programs are left out. Called from many threads. No Android code; one instance per start.
 */
class CrashFacts {
    private class Found(val why: String, val kind: HangVerdict.Kind, val delayMs: Long, val thread: String?) {
        val evidence = ArrayList<String>()
        var seenAt = -1L
    }

    private var crash: Found? = null
    private var box: Found? = null
    private var caption = ""
    private val threadPrograms = HashMap<String, String>()
    private val programs = HashMap<String, String>()
    private val modules = HashMap<String, ArrayList<Pair<Long, String>>>()
    private val missing = ArrayList<String>()
    private var lastThread: String? = null
    private var lockedIn: String? = null

    /**
     * Where the lock is that a thread of the game waits for in vain: the emulator's or system's DLL, "" elsewhere,
     * null without such a wait. Alone it proves nothing (idle workers wait like that in games that run fine).
     */
    @Synchronized
    fun lockWait(): String? = lockedIn

    /** Null while nothing fatal was seen; the delay lets the lines that explain it arrive. */
    @Synchronized
    fun verdict(nowMs: Long): HangVerdict? {
        for (found in listOfNotNull(crash, box)) {
            if (found.seenAt < 0) found.seenAt = nowMs
            if (nowMs - found.seenAt >= found.delayMs) return HangVerdict(found.why, found.kind, found.evidence.toList())
        }
        return null
    }

    @Synchronized
    fun onLine(line: String) {
        // The app's own lines quote Wine's; they were seen already.
        if (line.startsWith("[")) return
        val prefix = PREFIX.find(line)
        var process: String? = null
        var thread: String? = null
        if (prefix != null) {
            process = prefix.groups[1]?.value
            thread = prefix.groupValues[2]
            if (process != null) {
                if (threadPrograms.size < 4000) threadPrograms[thread] = process
                thread = "$process:$thread"
            }
        }
        if (line.contains("trace:loaddll:")) loaded(process, line)
        when {
            line.startsWith("wine: ") -> wine(line)
            line.contains("err:sync:RtlpWaitForCriticalSection") -> lockWaited(line, process)
            line.contains("Unhandled exception code ") && line.contains("err:seh:") ->
                fatal("the game crashed: an exception nobody handled", line, process)
            line.contains("err:virtual:") && line.contains("stack overflow") || line.contains("err:seh:") && line.contains("stack overflow") ->
                fatal("the game crashed: its stack overflowed", line, process)
            line.contains("err:module:import_dll ") && line.contains(" not found") -> {
                if (missing.size < 4) missing.add(short(line))
            }
            line.contains("Importing dlls for ") && line.contains(" failed") -> importFailed(line)
            line.contains("VK_ERROR_DEVICE_LOST") -> fatal("the graphics device was lost", line, process)
            line.contains("OUTPUTTING STACK TRACE") || line.startsWith("Crash!!!") -> fatal("the engine reported a crash", line, process)
            line.contains("Starting debugger L\"winedbg") -> crash?.let { add(it, line) }
            line.contains("trace:msgbox:MSGBOX_OnInit") -> message(line, thread)
            line.contains("trace:dialog:") && line.contains(" CAPTION L\"") -> caption = VnLogText.wideString(line).orEmpty()
            line.contains("trace:dialog:EndDialog") -> if (thread != null && box?.thread == thread) box = null
        }
    }

    private fun lockWaited(line: String, process: String?) {
        if (process == null || programs[process]?.let(::isHelper) == true) return
        val address = SECTION.find(line)?.groupValues?.get(1)?.toLongOrNull(16) ?: return
        val name = find(process, address)?.second?.lowercase(java.util.Locale.ROOT)
        if (name != null && name in EMULATOR) lockedIn = name
        else if (lockedIn == null) lockedIn = ""
    }

    /** Names of programs and the places of their DLLs, to say who crashed and where. */
    private fun loaded(process: String?, line: String) {
        if (process == null) return
        val match = LOADED.find(line) ?: return
        val name = match.groupValues[1].substringAfterLast('\\')
        val base = match.groupValues[2].toLongOrNull(16) ?: return
        if (name.endsWith(".exe", true)) programs[process] = name
        val list = modules.getOrPut(process) { ArrayList() }
        if (list.size < 300) list.add(base to name)
    }

    private fun wine(line: String) {
        val unimplemented = line.contains("unimplemented function") || line.startsWith("wine: Unimplemented function")
        val unhandled = line.startsWith("wine: Unhandled ")
        val failed = line.startsWith("wine: could not load") || line.startsWith("wine: failed to start")
        if (!unimplemented && !unhandled && !failed) return
        val thread = THREAD.find(line)?.let { it.groups[1] ?: it.groups[2] }?.value
        val process = thread?.let { threadPrograms[it] }
        val why = when {
            unimplemented -> "the game called a function Wine does not have"
            failed -> "Wine could not start the program"
            line.startsWith("wine: Unhandled page fault") -> "the game crashed: page fault (c0000005)"
            else -> "the game crashed: " + line.removePrefix("wine: Unhandled ").substringBefore(" at address").substringBefore(" in ")
        }
        val found = fatal(why, line, process) ?: return
        val address = ADDRESS.find(line)?.groupValues?.get(1)?.toLongOrNull(16)
        if (address != null && process != null) module(process, address)?.let { add(found, it) }
    }

    private fun module(process: String, address: Long): String? {
        val (base, name) = find(process, address) ?: return null
        return "address ${address.toString(16)} is in $name, offset ${(address - base).toString(16)}"
    }

    /** The load lines carry no size: a module far below is not the one. */
    private fun find(process: String, address: Long): Pair<Long, String>? = modules[process].orEmpty()
        .filter { it.first <= address && address - it.first < MODULE_REACH }.maxByOrNull { it.first }

    private fun importFailed(line: String) {
        val exe = VnLogText.wideString(line)?.substringAfterLast('\\') ?: return
        if (isHelper(exe)) return
        val found = fatal("the game cannot start: a DLL is missing ($exe)", line, null) ?: return
        missing.forEach { add(found, it) }
    }

    /** The first fatal line counts; returns it, or null when it was a helper program's. */
    private fun fatal(why: String, line: String, process: String?): Found? {
        val program = process?.let { programs[it] }
        if (program != null && isHelper(program)) return null
        crash?.let { add(it, line); return it }
        val found = Found(why, HangVerdict.Kind.CRASHED, CRASH_DELAY_MS, null)
        add(found, line)
        if (program != null) add(found, "program $program")
        crash = found
        return found
    }

    private fun message(line: String, thread: String?) {
        val title = caption
        caption = ""
        val process = thread?.substringBefore(':')
        if (process != null && programs[process]?.let(::isHelper) == true) return
        val text = VnLogText.wideString(line)?.trim() ?: return
        // A question offers a way on.
        if (QUESTION.containsMatchIn(text)) return
        if (!ERROR.containsMatchIn(text) && !ERROR_TITLE.containsMatchIn(title)) return
        val shown = text.replace('\n', ' ').take(200)
        val found = Found("the game shows an error: $shown", HangVerdict.Kind.ERROR_BOX, BOX_DELAY_MS, thread)
        if (title.isNotBlank()) add(found, "title: $title")
        add(found, "message box: $shown")
        box = found
    }

    private fun add(found: Found, line: String) {
        val text = short(line)
        if (found.evidence.size < 8 && text !in found.evidence) found.evidence.add(text)
    }

    private fun short(line: String) = line.replaceFirst(PREFIX, "").take(240)

    private fun isHelper(exe: String): Boolean {
        val name = exe.lowercase(java.util.Locale.ROOT)
        return name in HELPERS || HELPER_WORDS.any { it in name }
    }

    private companion object {
        const val CRASH_DELAY_MS = 1_000L
        /** An error box the player closes, after which the game goes on, is not the end. */
        const val BOX_DELAY_MS = 10_000L
        const val MODULE_REACH = 0x2000000L
        val PREFIX = Regex("""^(?:\d+\.\d+:)?(?:([0-9a-f]{4}):)?([0-9a-f]{4}):(?=(?:err|warn|fixme|trace):)""")
        val THREAD = Regex("""\(thread ([0-9a-f]{4})\)|in thread ([0-9a-f]{4})""")
        val SECTION = Regex("""section (?:0x)?([0-9A-Fa-f]{4,16}) """)
        /** Where a lock that never comes free is the emulator's fault, not the game's. */
        val EMULATOR = setOf("wowbox64.dll", "libwow64fex.dll", "libarm64ecfex.dll", "ntdll.dll", "wow64.dll")
        val ADDRESS = Regex("""at address (?:0x)?([0-9A-Fa-f]{4,16})""")
        val LOADED = Regex("""Loaded L"([^"]+)" at (?:0x)?([0-9A-Fa-f]+)""")
        /** Wine's own programs and the app's helpers. */
        val HELPERS = setOf("explorer.exe", "services.exe", "winedevice.exe", "plugplay.exe", "svchost.exe", "rpcss.exe", "wineboot.exe",
            "winemenubuilder.exe", "winhandler.exe", "conhost.exe", "start.exe", "tabtip.exe", "wfm.exe", "vnclip.exe", "vnopen.exe",
            "wineconsole.exe", "winedbg.exe", "winebrowser.exe", "rundll32.exe", "regsvr32.exe", "reg.exe", "cmd.exe", "vndisc.exe")
        val HELPER_WORDS = listOf("crashhandler", "crashpad", "crashreport", "errorreport", "unins")
        val ERROR = Regex("""(?i)\berror\b|\bfatal\b|\bexception\b|access violation|failed to|\bcannot\b|can't |could not|unable to|""" +
            """abnormal program|runtime library|not found|""" +
            """エラー|失敗|できません|出来ません|見つかりません|開けません|例外|再インストール""")
        val ERROR_TITLE = Regex("""(?i)\berror\b|\bfatal\b|exception|runtime library|エラー|例外""")
        val QUESTION = Regex("""[?？][\s）)」』]*$|(ですか|ますか|ませんか|しょうか)[。．.？?]?\s*$""")
    }
}
