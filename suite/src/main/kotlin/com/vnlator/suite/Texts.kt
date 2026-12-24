package com.vnlator.suite

import android.content.Context
import java.util.Locale

/** Every text the suite shows, English or Portuguese: the package has no Android resources at run time. */
object Texts {
    @Volatile var language: String = Locale.getDefault().language

    /** The language the app shows, which the user can set apart from the phone's. */
    fun use(context: Context) { language = context.resources.configuration.locales[0].language }

    private fun t(en: String, pt: String) = if (language == "pt") pt else en

    val title get() = t("Compatibility test", "Teste de compatibilidade")
    val intro get() = t("Each picked game is started, played to a movie of its story (or the time limit) and closed, one after the other. Leave the phone plugged in and do not touch it.",
        "Cada jogo escolhido é iniciado, jogado até um filme da história (ou até o limite de tempo) e fechado, um após o outro. Deixe o telefone na tomada e não toque nele.")
    val selectAll get() = t("All", "Todos")
    val selectNone get() = t("None", "Nenhum")
    val selectUntested get() = t("Untested", "Não testados")
    fun selected(checked: Int, all: Int) = t("$checked of $all selected", "$checked de $all selecionados")
    val noGames get() = t("There are no games in the library yet.", "Ainda não há jogos na biblioteca.")
    val minutes get() = t("Minutes per game", "Minutos por jogo")
    val tries get() = t("Starts per game if it fails", "Tentativas por jogo se falhar")
    val afterMovie get() = t("After a movie of the story", "Depois de um filme da história")
    val afterNext get() = t("Next game", "Próximo jogo")
    val afterGoOn get() = t("Go on playing", "Continuar jogando")
    val dim get() = t("Low screen brightness", "Brilho da tela baixo")
    val start get() = t("Start testing", "Iniciar teste")
    fun warnBattery(percent: Int) = t("Battery at $percent % and not charging: plug the phone in.",
        "Bateria em $percent % e sem carregar: ligue o telefone na tomada.")
    val warnStorage get() = t("Less than 1 GB of free storage.", "Menos de 1 GB de armazenamento livre.")
    fun warnHeat(degrees: String) = t("The battery is warm ($degrees °C); the run pauses above 43 °C.",
        "A bateria está quente ($degrees °C); o teste pausa acima de 43 °C.")
    val warnFiles get() = t("The app has no access to all files.", "O app não tem acesso a todos os arquivos.")
    val overlay get() = t("Optional: allow 'display over other apps'", "Opcional: permitir 'sobrepor a outros apps'")
    val overlayDesc get() = t("If the app itself crashes during a test, this lets it start again on its own. Without it the test goes on when you open the app.",
        "Se o próprio app fechar durante um teste, isto permite que ele reabra sozinho. Sem isso o teste continua quando você abrir o app.")
    val allow get() = t("Allow", "Permitir")
    val pastRuns get() = t("Earlier tests", "Testes anteriores")
    fun nextGame(number: Int, count: Int, name: String) = t("Game $number of $count: $name", "Jogo $number de $count: $name")
    fun startingIn(seconds: Int) = t("Starting in $seconds s", "Começando em $seconds s")
    val preparing get() = t("Preparing (backing up saves)…", "Preparando (backup dos saves)…")
    fun cooling(degrees: String) = t("Cooling down: battery at $degrees °C", "Esfriando: bateria em $degrees °C")
    val packing get() = t("Writing the report…", "Gerando o relatório…")
    val stop get() = t("Stop", "Parar")
    val paused get() = t("Paused, tap to go on", "Pausado, toque para continuar")
    val pause get() = t("Pause", "Pausar")
    val goOn get() = t("Go on", "Continuar")
    val manual get() = t("Play myself", "Jogar eu mesmo")
    val manualOn get() = t("You are playing", "Você está jogando")
    val auto get() = t("Hand back", "Devolver ao teste")
    val skip get() = t("Skip game", "Pular jogo")
    fun status(game: Int, games: Int, seconds: Int, stage: String) =
        t("Game ", "Jogo ") + "$game/$games · ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')} · $stage"

    fun stage(stage: Stage) = when (stage) {
        Stage.STARTING -> t("starting", "iniciando")
        Stage.INTRO -> t("intro", "abertura")
        Stage.TITLE -> t("title screen", "tela inicial")
        Stage.STORY -> t("story", "história")
        Stage.FINISHED -> t("done", "concluído")
    }

    val results get() = t("Test results", "Resultados do teste")
    fun count(games: Int, works: Int, minor: Int, broken: Int, untested: Int) = t(
        "$games games · works: $works · problems: $minor · broken: $broken · not tested: $untested",
        "$games jogos · funcionam: $works · com problemas: $minor · quebrados: $broken · não testados: $untested")

    fun status(status: TestStatus) = when (status) {
        TestStatus.WORKS -> t("Works", "Funciona")
        TestStatus.MINOR -> t("Problems", "Problemas")
        TestStatus.BROKEN -> t("Broken", "Quebrado")
        TestStatus.NOT_TESTED -> t("Not tested", "Não testado")
    }

    fun outcome(outcome: Outcome) = when (outcome) {
        Outcome.NOT_TESTED -> t("Not tested", "Não testado")
        Outcome.NO_START -> t("Does not start", "Não inicia")
        Outcome.NO_PICTURE -> t("No picture", "Sem imagem")
        Outcome.CRASHED -> t("Crashes", "Fecha sozinho")
        Outcome.HUNG -> t("Freezes", "Trava")
        Outcome.STARTS -> t("Starts, title not reached", "Inicia, não chegou ao menu")
        Outcome.REACHES_TITLE -> t("Reaches the title screen", "Chega à tela inicial")
        Outcome.PLAYS -> t("Plays", "Roda")
    }

    fun movies(state: MovieState) = when (state) {
        MovieState.WORKS -> t("Movies play", "Filmes rodam")
        MovieState.BROKEN -> t("Movies broken", "Filmes com defeito")
        MovieState.NONE -> t("No movies", "Sem filmes")
        MovieState.UNKNOWN -> t("No movie seen", "Nenhum filme visto")
    }

    fun setup(setup: String) = t("Setup: $setup", "Configuração: $setup")
    val export get() = t("Export logs", "Exportar logs")
    val publish get() = t("Update the list", "Atualizar a lista")
    fun publishText(title: String, result: TestStatus, movies: MovieState, note: String) =
        t("Write this to the public list for everybody?", "Gravar isto na lista pública para todos?") +
            "\n\n$title: ${status(result)}, ${movies(movies)}" + if (note.isEmpty()) "" else "\n$note"
    fun listSays(status: TestStatus) = if (status == TestStatus.NOT_TESTED) t("Public list: not on it yet", "Lista pública: ainda não está nela")
        else t("Public list: ${status(status)}", "Lista pública: ${status(status)}")
    val listNeedsKey get() = t("Results stay on this phone. To update the list, save its token in the app: Settings → Compatibility list (owner).",
        "Os resultados ficam neste telefone. Para atualizar a lista, salve o token no app: Configurações → Lista de compatibilidade (dono).")
    val published get() = t("The list was updated.", "A lista foi atualizada.")
    fun publishFailed(why: String) = t("The list could not be updated: $why", "Não foi possível atualizar a lista: $why")
    val publishYes get() = t("Publish", "Publicar")
    val cancel get() = t("Cancel", "Cancelar")
    val retryFailed get() = t("Test failed ones again", "Testar de novo os que falharam")
    val resume get() = t("Continue the test", "Continuar o teste")
    val done get() = t("Done", "Concluir")
    fun savedDownload(name: String) = t("Saved to Download: $name", "Salvo em Download: $name")
    fun exportFailed(why: String) = t("The log pack could not be written: $why", "Não foi possível gerar o pacote de logs: $why")
    fun stopped(why: String) = t("The test was stopped: $why", "O teste foi interrompido: $why")
    val screenOff get() = t("The screen is off or locked: unlock the phone.", "A tela está apagada ou bloqueada: desbloqueie o telefone.")
}
