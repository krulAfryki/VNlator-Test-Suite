package com.vnlator.suite

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.winlator.cmod.R
import com.winlator.cmod.ui.theme.WinZTheme
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Pictures of the screens of the test mode: `VN_SHOTS=<dir>`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class, qualifiers = "w800dp-h400dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TestScreensTest {
    private fun shot(name: String, content: @Composable () -> Unit) {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).apply {
            get().setTheme(R.style.AppTheme_Dark)
        }.setup().get()
        activity.setContent { LocalContext.current; WinZTheme { content() } }
        shadowOf(Looper.getMainLooper()).idle()
        val view = activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val dir = System.getenv("VN_SHOTS") ?: return
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val setupActions = object : SetupActions {
        override fun toggle(key: String) {}
        override fun selectAll(on: Boolean) {}
        override fun selectUntested() {}
        override fun options(options: RunOptions) {}
        override fun start() {}
        override fun allowOverlay() {}
        override fun openRun(id: String) {}
    }

    private val resultActions = object : ResultActions {
        override fun export() {}
        override fun upload() {}
        override fun retryFailed() {}
        override fun resume() {}
        override fun done() {}
    }

    private val games = listOf(
        GameChoice("a", "Sabbat of the Witch", "KiriKiri", null, true),
        GameChoice("b", "White Album 2", "", null, false))

    private val report = TestReport(DeviceInfo("Phone", "SM8750", "Adreno 830", "15"), AppBuild("90", "abc", "57"),
        "2026-12-24T10:00:00Z", "2026-12-24T11:00:00Z", listOf(
            GameReport("Sabbat of the Witch", outcome = Outcome.PLAYS, engine = "KiriKiri", stage = Stage.STORY),
            GameReport("Broken game", outcome = Outcome.NO_START, reason = "no window after 150 s", starts = 3,
                setup = "FEXCore", problems = listOf("Missing component: mfc140u.dll"), exe = "game.exe"),
            GameReport("Not yet", outcome = Outcome.NOT_TESTED)))

    @Test fun setup() = shot("testlab-setup") {
        SetupScreen(SetupModel(games, RunOptions(), listOf("Battery at 18 % and not charging: plug the phone in."), false,
            listOf(PastRun("1", "2026-12-23 21:00"))), setupActions) {}
    }

    @Config(qualifiers = "w800dp-h1400dp-xhdpi")
    @Test fun setupTall() = shot("testlab-setup-tall") {
        SetupScreen(SetupModel(games, RunOptions(), emptyList(), true, listOf(PastRun("1", "2026-12-23 21:00"))), setupActions) {}
    }

    @Test fun progress() = shot("testlab-progress") {
        ProgressScreen("Game 2 of 3: White Album 2", "Starting in 8 s", listOf("Sabbat of the Witch" to Outcome.PLAYS)) {}
    }

    @Test fun result() = shot("testlab-result") {
        ResultScreen(report, emptyMap(), "", false, false, resultActions)
    }

    @Config(qualifiers = "w400dp-h800dp-port-xhdpi")
    @Test fun resultPortrait() = shot("testlab-result-port") {
        ResultScreen(report, emptyMap(), "stopped from the notification", true, false, resultActions, "Broken game")
    }
}
