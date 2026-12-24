package com.vnlator.suite

import org.junit.Assert.*
import org.junit.Test

/** Synthetic lines of the form Wine writes them. */
class CrashFactsTest {
    private val facts = CrashFacts()

    private fun feed(vararg lines: String) = lines.forEach { facts.onLine(it) }

    /** The verdict a while after the last line. */
    private fun later(ms: Long = 60_000): HangVerdict? {
        facts.verdict(1_000)
        return facts.verdict(1_000 + ms)
    }

    private val load = """100.000:00e8:00ec:trace:loaddll:build_module Loaded L"C:\\Game\\game.exe" at 0000000000400000: native"""

    @Test fun anUnhandledPageFaultIsACrashWithAddressAndModule() {
        feed(load,
            """100.100:00e8:00ec:trace:loaddll:build_module Loaded L"C:\\Game\\plugin.dll" at 0000000010000000: native""",
            "wine: Unhandled page fault on read access to 00000010 at address 10001234 (thread 00ec), starting debugger...",
            """100.200:00e8:00ec:trace:seh:start_debugger Starting debugger L"winedbg --auto 100 200"""")
        assertNull(facts.verdict(5_000))
        val verdict = facts.verdict(6_100)!!
        assertEquals(HangVerdict.Kind.CRASHED, verdict.kind)
        assertTrue(verdict.why.contains("page fault"))
        assertTrue(verdict.evidence.any { it.contains("in plugin.dll, offset 1234") })
        assertTrue(verdict.evidence.any { it.contains("winedbg --auto") })
        assertTrue(verdict.evidence.size <= 8)
    }

    @Test fun exceptionsTheProgramHandlesAreNotACrash() {
        feed(load,
            "100.000:00e8:00ec:trace:seh:dispatch_exception code=c0000005 (EXCEPTION_ACCESS_VIOLATION) flags=0 addr=00401000",
            "100.000:00e8:00ec:trace:seh:call_seh_handlers calling handler at 00531D10 code=c0000005 flags=0",
            "100.000:00e8:00ec:trace:seh:dispatch_exception code=c0000096 (EXCEPTION_PRIV_INSTRUCTION) flags=0 addr=00A01000",
            "100.000:00e8:00ec:trace:seh:dispatch_exception code=406d1388 flags=0 addr=7B00F000",
            "100.000:00e8:00ec:trace:seh:dispatch_exception code=e06d7363 (EXCEPTION_WINE_CXX_EXCEPTION) flags=1 addr=7B00F000",
            "100.000:00e8:00ec:warn:virtual:virtual_setup_exception exception outside of stack limits addr 0x7f0000 stack 0x7e0000",
            "XIO:  fatal IO error 13 (Permission denied) on X server \":0\"",
            "info:  DXVK: v2.3.1",
            "[vnsummary]   wine: Unhandled page fault on read access to 00000010 at address 10001234 (thread 00ec), starting debugger...")
        assertNull(later())
    }

    @Test fun aHelperProgramMayCrash() {
        feed(load,
            """100.000:0120:0124:trace:loaddll:build_module Loaded L"C:\\Game\\UnityCrashHandler32.exe" at 00400000: native""",
            "wine: Unhandled page fault on read access to 00000000 at address 00401000 (thread 0124), starting debugger...",
            """100.000:0130:0134:err:module:LdrInitializeThunk Importing dlls for L"C:\\windows\\system32\\conhost.exe" failed, status c0000135""")
        assertNull(later())
    }

    @Test fun aStackThatRanOutIsACrash() {
        feed(load, "100.000:00e8:00ec:err:virtual:virtual_setup_exception stack overflow 1536 bytes in thread 00ec addr 0x401000 stack 0x10f000")
        assertTrue(later()!!.why.contains("stack"))
    }

    @Test fun aMissingDllAtStartNamesTheDll() {
        feed("""100.000:00e8:00ec:err:module:import_dll Library mfc140u.dll (which is needed by L"C:\\Game\\game.exe") not found""")
        // A plugin that does not load is the game's business.
        assertNull(later())
        feed("""100.000:00e8:00ec:err:module:LdrInitializeThunk Importing dlls for L"C:\\Game\\game.exe" failed, status c0000135""")
        val verdict = facts.verdict(100_000).let { facts.verdict(120_000) }!!
        assertTrue(verdict.evidence.any { it.contains("mfc140u.dll") })
    }

    private fun box(text: String) = "100.000:00e0:00e4:trace:msgbox:MSGBOX_OnInit L\"$text\""

    @Test fun anErrorBoxThatStaysIsTheEnd() {
        // "an error occurred", as Wine writes Japanese text.
        feed(box("""\30a8\30e9\30fc\304c\767a\751f\3057\307e\3057\305f\3002"""))
        assertNull(facts.verdict(1_000))
        assertNull(facts.verdict(9_000))
        assertEquals(HangVerdict.Kind.ERROR_BOX, facts.verdict(11_000)!!.kind)
    }

    @Test fun aClosedBoxAQuestionAndANoticeAreNot() {
        feed(box("Error: could not open the movie"), "103.000:00e0:00e4:trace:dialog:EndDialog 0001005C 1")
        assertNull(later())
        feed(box("""Failed to switch to full screen. Continue?"""), box("Saved."),
            box("""\7d42\4e86\3057\307e\3059\304b\ff1f"""))
        assertNull(later())
    }

    @Test fun aRuntimeErrorTitleCounts() {
        feed("""100.000:00e0:00e4:trace:dialog:DIALOG_ParseTemplate32  CAPTION L"Microsoft Visual C++ Runtime Library"""",
            box("R6025 - pure virtual function call"))
        assertEquals(HangVerdict.Kind.ERROR_BOX, later()!!.kind)
    }
}
