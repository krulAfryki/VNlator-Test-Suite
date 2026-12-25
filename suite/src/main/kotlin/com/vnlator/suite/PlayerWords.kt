package com.vnlator.suite

import java.text.Normalizer

/* What the words on a screen mean for the player. Matching forgives what OCR gets wrong: width, case, spaces. */
object PlayerWords {
    /** Width, case, punctuation and the characters OCR mixes up (the same folding as the text reader's). */
    fun normalize(text: String): String {
        val n = Normalizer.normalize(text, Normalizer.Form.NFKC).uppercase()
        val out = StringBuilder(n.length)
        for (c in n) {
            val alike = ALIKE[c]
            if (alike != null) out.append(alike) else if (c.isLetterOrDigit()) out.append(c)
        }
        return out.toString()
    }

    private val ALIKE: Map<Char, Char> = HashMap<Char, Char>().apply {
        fun fold(from: String, to: String) = from.forEachIndexed { i, c -> put(c, to[i]) }
        fold("ぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮヵヶ", "あいうえおつやゆよわアイウエオツヤユヨワカケ")
        "一-‐‑‒–—―−─━ｰ~〜".forEach { put(it, 'ー') }
        fold("力口工夕二卜八", "カロエタニトハ")
        fold("へべぺりッ", "ヘベペリツ")
        // The recognizer often answers a Japanese kanji with the simplified Chinese one.
        fold("书录錄设开记终读", "書録録設開記終読")
        put('0', 'O')
    }

    private fun list(vararg words: String) = words.map { normalize(it) }

    /** Menu entries that begin a new game, best first. */
    val NEW_GAME = list(
        "はじめから", "最初から", "初めから", "始めから", "はじめる", "NEW GAME", "NEWGAME", "ニューゲーム", "ゲームスタート", "GAME START",
        "ゲーム開始", "ゲームを始める", "ゲームを開始", "物語を始める", "START", "スタート", "BEGIN", "PROLOGUE", "プロローグ",
        "开始游戏", "開始遊戲", "从头开始", "從頭開始", "新的游戏", "新遊戲", "新游戏", "开始新游戏", "새 게임", "새로 시작", "처음부터", "PLAY",
        // The bookish words of themed menus, often written downwards.
        "開始", "開幕", "序幕", "開演", "序章", "本編", "本篇", "始める", "開始する", "開始新遊戲", "开始阅读", "開始閱讀", "시작",
        "NEW STORY", "NUEVA PARTIDA", "NOUVELLE PARTIE", "NEUES SPIEL", "NOVO JOGO", "NOVA PARTIDA", "НОВАЯ ИГРА"
    )
    /** Buttons of launcher windows. */
    val LAUNCH = list("起動", "ゲームを起動", "ゲーム起動", "ゲーム開始", "プレイ", "PLAY", "LAUNCH", "START GAME", "启动游戏", "啟動遊戲", "게임 시작", "INICIAR", "JUGAR", "JOUER", "STARTEN", "СТАРТ", "실행",
        "ウィンドウ", "ウインドウモード", "ウィンドウモード", "WINDOW MODE", "WINDOWED")
    val LOAD = list("ロード", "つづきから", "続きから", "つづき", "LOAD", "CONTINUE", "コンティニュー", "读取", "讀取", "继续", "불러오기", "QUICK LOAD",
        "覚書", "覚え書き", "記録", "再開", "読込", "読み込み", "しおり", "读档", "讀檔", "读取进度", "讀取進度", "继续游戏", "繼續遊戲", "이어하기",
        "CARGAR", "CONTINUAR", "CHARGER", "LADEN", "CARREGAR", "ЗАГРУЗИТЬ")
    val CONFIG = list("コンフィグ", "環境設定", "システム設定", "設定", "CONFIG", "OPTION", "OPTIONS", "SETTINGS", "SYSTEM", "设置", "설정",
        "調整", "環境", "CONFIGURATION", "PREFERENCES", "选项", "選項", "系統設定", "系统设置", "AJUSTES", "OPCIONES", "EINSTELLUNGEN", "НАСТРОЙКИ")
    val EXIT = list("終了", "ゲーム終了", "ゲームを終了", "EXIT", "QUIT", "END", "退出", "结束", "結束", "종료", "やめる",
        "出口", "終幕", "閉幕", "終劇", "幕引き", "退場", "退出游戏", "退出遊戲", "结束游戏", "結束遊戲", "离开", "離開", "SALIR", "QUITTER", "BEENDEN",
        "SAIR", "ВЫХОД")
    val EXTRA = list("EXTRA", "おまけ", "ギャラリー", "GALLERY", "CG MODE", "CGモード", "回想", "MUSIC", "鑑賞", "REPLAY",
        "記録集", "資料", "資料室", "特典", "追憶", "付録", "後書き", "画廊", "畫廊", "鉴赏", "鑒賞", "갤러리", "EXTRAS", "BONUS", "ALBUM", "SCENE")
    /** Never chosen. */
    val FORBIDDEN = EXIT + LOAD + list(
        "削除", "消去", "DELETE", "アンインストール", "UNINSTALL", "ホームページ", "公式サイト", "WEBSITE", "OFFICIAL", "SHOP", "購入", "体験版を購入",
        "マニュアル", "MANUAL", "README", "セーブ", "SAVE", "アップデート", "UPDATE"
    )
    val YES = list("はい", "YES", "OK", "是", "确定", "確定", "確認", "예", "確认")
    val NO = list("いいえ", "NO", "キャンセル", "CANCEL", "否", "取消", "아니오")
    val OK = list("OK", "決定", "確定", "はい", "確認", "进入", "確认", "次へ", "NEXT", "进行", "開始")
    val AGREE = list("同意する", "同意します", "AGREE", "I AGREE", "ACCEPT", "18歳以上", "はい、18歳以上です", "I AM OVER 18")
    val SKIP = list("SKIP", "スキップ", "早送り", "快进", "跳过", "스킵")
    val AUTO = list("AUTO", "オート", "自動", "自动", "오토")
    val BACK = list("戻る", "BACK", "RETURN", "閉じる", "CLOSE", "返回", "やめる", "CANCEL", "キャンセル")

    /** Headings of the save and load screens. */
    val SLOT_HEADING = list("ロード", "セーブ", "LOAD", "SAVE", "データロード", "データセーブ", "LOAD DATA", "SAVE DATA", "读取进度", "保存进度")

    val ASKS_RIGHT_CLICK = list("右クリックでゲーム", "右クリックで戻", "右クリックで閉じ", "RIGHT CLICK TO", "RIGHTCLICK TO")
    /** Entries only a menu inside the game has. */
    val IN_GAME = list("SAVE", "セーブ", "QUICK SAVE", "Q.SAVE", "BACK LOG", "BACKLOG", "バックログ", "TITLE BACK", "タイトルに戻る", "タイトルへ戻る", "保存进度",
        "保存", "履歴", "早送", "早送り")

    /** Buttons of a text window: two of them say that a story is on the screen. */
    val TOOLS = list("SKIP", "スキップ", "AUTO", "オート", "LOG", "BACK LOG", "バックログ", "Q.SAVE", "QUICK SAVE", "Q.LOAD", "QUICK LOAD",
        "SAVE", "セーブ", "BACKWARD", "FORWARD", "HIDE", "HISTORY", "VOICE", "早送", "早送り", "履歴", "CLOSE")

    /** Words of a settings screen, anywhere in a line. */
    val SETTINGS_SIGNS = list("SETTING", "TEXT SPEED", "MESSAGE SPEED", "VOLUME", "SCREEN MODE", "FULL SCREEN", "FULLSCREEN",
        "AUTO MODE", "TEXT COLOR", "設定", "音量", "文字速度", "メッセージ速度", "画面モード", "フルスクリーン")

    private val SLOT_NUMBER = normalize("No.0")
    private val NUMBERED = Regex("^\\s*No\\s*\\.\\s*\\d{1,3}\\s*$", RegexOption.IGNORE_CASE)

    /** The label of a slot on a save or load screen. */
    fun slotLabel(text: String): Boolean {
        val t = normalize(text)
        return t == "NONE" || t.startsWith(SLOT_NUMBER) || NUMBERED.matches(text) || t.length >= 2 && t.all { it == 'ー' } ||
            t.length <= 24 && (t.contains("NODATA") || t.contains("EMPTY") || t.contains("データがありません") || t.contains("空き"))
    }

    val ASKS_NAME = list("名前", "NAME", "NOME", "姓名", "名字", "이름")

    /** Questions that must be answered with no. */
    val ASKS_EXIT = list("終了しますか", "終了してもよろしい", "終了してよろしい", "ゲームを終了", "終了します", "quit the game", "exit the game",
        "do you want to quit", "do you want to exit", "are you sure you want to quit", "are you sure you want to exit", "退出游戏吗", "确定要退出")
    val ASKS_NO = list("タイトルに戻りますか", "タイトル画面に戻り", "return to the title", "返回标题", "上書き", "overwrite", "削除しますか",
        "delete", "セーブしますか", "ロードしますか", "ホームページ", "ブラウザ")

    /**
     * How well [text] (a box of the screen) is the menu entry [word]: 0 not at all, 2 exactly. Contained words count 1,
     * but only when they are most of the box, so that a sentence with "start" in it is not an entry.
     */
    fun match(text: String, word: String): Int {
        val t = normalize(text)
        if (t.isEmpty()) return 0
        if (t == word) return 2
        val latin = word.all { it.code < 128 }
        if (word.length >= 5 && distanceOne(t, word)) return 1
        if (latin && word.length < 5) return 0
        if (word.length >= 2 && t.contains(word) && t.length <= word.length * 2 + 2) return 1
        return 0
    }

    fun matchAny(text: String, words: List<String>) = words.maxOfOrNull { match(text, it) } ?: 0

    /** [sentence] appears somewhere in the text of the screen. */
    fun says(screen: String, sentences: List<String>) = sentences.any { screen.contains(it) }

    private fun distanceOne(a: String, b: String): Boolean {
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        var i = 0
        while (i < a.length && i < b.length && a[i] == b[i]) i++
        return when {
            a.length == b.length -> a.substring(minOf(i + 1, a.length)) == b.substring(minOf(i + 1, b.length))
            a.length > b.length -> a.substring(minOf(i + 1, a.length)) == b.substring(i)
            else -> a.substring(i) == b.substring(minOf(i + 1, b.length))
        }
    }
}
