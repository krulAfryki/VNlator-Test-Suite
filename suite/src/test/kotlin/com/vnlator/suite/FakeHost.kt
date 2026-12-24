package com.vnlator.suite

import android.app.Activity
import android.content.Context
import androidx.appcompat.app.AppCompatActivity
import com.winlator.cmod.suite.AppFacts
import com.winlator.cmod.suite.CompatResult
import com.winlator.cmod.suite.HostGame
import com.winlator.cmod.suite.HostSaves
import com.winlator.cmod.suite.MovieFacts
import com.winlator.cmod.suite.SavesBackup
import com.winlator.cmod.suite.SetupHints
import com.winlator.cmod.suite.SuiteHost
import java.io.File

/** A shortcut as the app would give it: settings in a map, saves in a folder. */
class FakeGame(override val name: String, root: File) : HostGame {
    val saves = File(root, "saves/$name").apply { mkdirs() }
    val kept = ArrayList<File>()
    val extras = linkedMapOf<String, String?>("emulator" to "Box64", "enableRelativeMouse" to null, "useDisplayX" to null)
    var gone = false
    var hints: SetupHints? = null

    override val shortcutPath = File(root, "$name.desktop").path
    override val containerId = 1
    override val containerName = "VN"
    override val exe: File? = File(root, "$name/game.exe")
    override val gameDir: File? = File(root, name)
    override val engineId = "kirikiri"
    override val engineName = "KiriKiri"
    override val vndb = ""
    override val status = "untested"
    override val protection: String? = null
    override fun cover() = null
    override fun movies() = MovieFacts("NONE_FOUND", 0, emptySet())
    override fun settings(): Map<String, String?> = LinkedHashMap(extras)
    override fun restoreSettings(values: Map<String, String?>) { extras.putAll(values) }
    override fun makePlayable(): String {
        extras["enableRelativeMouse"] = "0"
        if (extras["useDisplayX"] != "1") return ""
        extras["useDisplayX"] = "0"
        return "Tested with the normal renderer."
    }
    override fun describeSetup() = "as configured"
    override fun nextSetup(hints: SetupHints): String? { this.hints = hints; return null }

    override fun backupSaves(): SavesBackup {
        val old = saves.parentFile!!.listFiles { f -> f.name.startsWith("$name.backup") }.orEmpty().firstOrNull()
        val files = saves.listFiles().orEmpty()
        if (files.isEmpty()) return SavesBackup(HostSaves.NOTHING_TO_SAVE, keptCopy = old?.name.orEmpty())
        val copy = File(saves.parentFile, "$name.backup-${++copies}")
        copy.writeText(files.first().readText())
        return SavesBackup(HostSaves.BACKED_UP, copy.path, keptCopy = old?.name.orEmpty())
    }
    override fun restoreSaves(path: String): String? {
        File(saves, "slot.sav").writeText(File(path).readText())
        return null
    }
    override fun saveFiles() = saves.listFiles().orEmpty().map { it.name }.sorted()
    override fun settingsFiles() = mapOf("shortcut.desktop" to "[Extra Data]", "container.json" to "{}")

    private companion object { var copies = 0 }
}

class FakeHost(override val context: Context, root: File) : SuiteHost {
    override val suiteDir = File(root, "suite")
    override val dataDir = File(root, "data")
    override val app = AppFacts("90", "abc", "set 70", "Test GPU")
    val list = ArrayList<FakeGame>()
    val preferences = HashMap<String, Boolean>()
    val recorded = ArrayList<CompatResult>()
    var popups: ((String, String) -> Unit)? = null

    override fun games(): List<HostGame> = list.filter { !it.gone }
    override fun game(shortcutPath: String, containerId: Int): HostGame? =
        list.firstOrNull { !it.gone && it.shortcutPath == shortcutPath && it.containerId == containerId }
    override fun launch(activity: Activity, game: HostGame, runId: String) {}
    override fun restartApp() {}
    override fun startWatchdog() {}
    override fun stopWatchdog() {}
    override fun debugSwitches(): Map<String, Boolean?> = listOf("full_debug", "winlator_logs").associateWith { preferences[it] }
    override fun setDebugSwitches(values: Map<String, Boolean?>) {
        for ((key, value) in values) if (value == null) preferences.remove(key) else preferences[key] = value
    }
    override fun logs(gameName: String, since: Long): List<File> = emptyList()
    override fun info(activity: AppCompatActivity, title: String, message: String, done: (() -> Unit)?) {}
    override fun confirm(activity: AppCompatActivity, title: String, message: String, yes: String, no: String, onYes: () -> Unit) {}
    override fun swallowPopups(sink: ((title: String, message: String) -> Unit)?) { popups = sink }
    override fun share(activity: Activity, file: File) {}
    override fun saveToDownloads(file: File): File? = null
    override fun recordResults(results: List<CompatResult>) { recorded.addAll(results) }
    override val canPublish = false
    override fun publish(results: List<CompatResult>, done: (error: String?) -> Unit) = done(null)
}
