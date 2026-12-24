package com.vnlator.suite

import androidx.appcompat.app.AppCompatActivity
import com.winlator.cmod.suite.RunningGame
import com.winlator.cmod.suite.SuiteHost
import com.winlator.cmod.suite.SuiteScreen
import com.winlator.cmod.suite.SuiteSession
import com.winlator.cmod.suite.TestSuite
import com.winlator.cmod.suite.WatchState

/**
 * What the app creates from the downloaded package (SuiteApi.ENTRY). The app and its watchdog process each have one
 * instance; everything they share lives in [SuiteHost.dataDir].
 */
class Suite : TestSuite {
    private lateinit var host: SuiteHost
    private val store by lazy { RunController.store(host) }

    override fun attach(host: SuiteHost) {
        this.host = host
        Texts.use(host.context)
    }

    override fun needsScreen(): Boolean = RunController.needsScreen(host)

    override fun screen(activity: AppCompatActivity): SuiteScreen {
        Texts.use(activity)
        return TestScreen(host, activity)
    }

    override fun session(game: RunningGame, runId: String): SuiteSession? {
        Texts.use(game.activity)
        return TestSession.attach(host, game, runId)
    }

    override fun watch(): WatchState? {
        val state = store.load() ?: return null
        return WatchState(state.active, state.done, state.games.size, store.lastBeat())
    }

    override fun requestStop(appAlive: Boolean) {
        // The running game (or the screen between games) sees this within seconds.
        store.requestStop()
        if (!appAlive) store.update { TestRun.stop(it, "stopped from the notification") }
    }

    override fun markStalled() = store.markStalled()
}
