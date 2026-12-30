package com.uroboros

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.Manifest
import android.content.pm.PackageManager
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.LeadingMarginSpan
import android.text.style.LineBackgroundSpan
import android.text.style.StyleSpan
import android.text.style.URLSpan
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import com.uroboros.documents.ChatDocuments
import com.uroboros.documents.DocumentText
import com.uroboros.stand.PhoneStand
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import com.dark.gguf_lib.GGMLEngine
import com.dark.gguf_lib.models.DecodingMetrics
import com.dark.gguf_lib.models.GenerationEvent
import androidx.core.widget.doAfterTextChanged
import com.uroboros.access.PresenceLock
import com.uroboros.audio.MicLine
import com.uroboros.audio.MicTurn
import com.uroboros.audio.android.AgentVoice
import com.uroboros.audio.android.MicRecorder
import com.uroboros.audio.android.MicWav
import com.uroboros.audio.android.VoiceStore
import com.uroboros.audio.android.SpeechMode
import com.uroboros.audio.android.SpeechOnPhone
import com.uroboros.audio.android.WhisperStore
import com.uroboros.databinding.ActivityMainBinding
import com.uroboros.llm.ModelFolder
import com.uroboros.llm.ResidentMemory
import com.uroboros.llm.ConversationJournal
import com.uroboros.llm.ResultExpansion
import com.uroboros.llm.resultSource
import com.uroboros.initiative.LocalTools
import com.uroboros.initiative.DeskInitiative
import com.uroboros.initiative.InitiativeHolder
import com.uroboros.memory.nav.RecallRequest
import com.uroboros.memory.nav.OwnCorrection
import com.uroboros.llm.EchoCheck
import com.uroboros.llm.BibleSoftWall
import com.uroboros.llm.Glance
import com.uroboros.llm.BuildSelfDescription
import com.uroboros.llm.GlanceDesk
import com.uroboros.llm.EvalCores
import com.uroboros.llm.EngineLines
import com.uroboros.llm.AnswerLadder
import com.uroboros.llm.ConversationTurns
import com.uroboros.llm.ConversationTimes
import com.uroboros.llm.CONTEXT_SIZE
import com.uroboros.llm.GenerationEnd
import com.uroboros.llm.ReplyBudget
import com.uroboros.llm.JournalArchiveTurn
import com.uroboros.llm.JournalStore
import com.uroboros.llm.GenerationThreads
import com.uroboros.llm.LlmEngine
import com.uroboros.llm.TurnHolder
import com.uroboros.llm.RecordSplit
import com.uroboros.llm.RecordChunkStore
import com.uroboros.memory.RecallLines
import com.uroboros.memory.RecordChunks
import com.uroboros.llm.WordDamageHolder
import com.uroboros.memory.AcceptCheck
import com.uroboros.memory.ConfidenceLevel
import com.uroboros.memory.DatabaseExporter
import com.uroboros.memory.DisputeCluster
import com.uroboros.memory.DisputeNotice
import com.uroboros.memory.DolmenCircle
import com.uroboros.initiative.StudySession
import com.uroboros.memory.EmergencyStop
import com.uroboros.project.ProjectPanel
import com.uroboros.project.ProbeClient
import com.uroboros.will.forge.ProbePlan
import com.uroboros.memory.ActionProvenance
import com.uroboros.project.ProjectGraph
import com.uroboros.project.ProjectInquiry
import com.uroboros.will.forge.ForgeOrder
import com.uroboros.move.MoveState
import com.uroboros.memory.HourglassMemory
import com.uroboros.memory.MemoryDatabase
import com.uroboros.memory.Prism
import com.uroboros.memory.ProvenanceLabels
import com.uroboros.memory.RecordNumber
import com.uroboros.memory.RejectOutcome
import com.uroboros.memory.RejectPath
import com.uroboros.memory.RequestCensus
import com.uroboros.memory.dream.DreamTopic
import com.uroboros.memory.judge.CourtScreen
import com.uroboros.memory.judge.JudgeRunStatus
import com.uroboros.memory.judge.SelfJudgeDecision
import com.uroboros.memory.RetrievalPurpose
import com.uroboros.memory.RiskTrigger
import com.uroboros.memory.SaveResult
import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.StopCause
import com.uroboros.memory.TrustedMediator
import com.uroboros.memory.clusterDisputes
import com.uroboros.memory.dream.DreamRecall
import com.uroboros.memory.dream.AgentRecall
import com.uroboros.memory.dream.AgentRecaller
import com.uroboros.memory.dream.DreamDoor
import com.uroboros.memory.dream.CuriosityAsk
import com.uroboros.memory.dream.CuriosityFollowUp
import com.uroboros.memory.dream.CuriosityFollowUpStore
import com.uroboros.memory.dream.Gaps
import com.uroboros.memory.dream.SelfGap
import com.uroboros.memory.dream.SelfGapReader
import com.uroboros.memory.dream.CuriosityAskMarker
import com.uroboros.memory.dream.CuriosityGauge
import com.uroboros.memory.dream.CuriosityPressure
import com.uroboros.memory.dream.DreamPickup
import com.uroboros.memory.dream.DreamPickupMarker
import com.uroboros.memory.dream.DreamView
import com.uroboros.memory.dream.DreamPlot
import com.uroboros.memory.dream.SelfClaim
import com.uroboros.memory.dream.SelfClaimReader
import com.uroboros.memory.dream.checker
import com.uroboros.memory.dream.FactsReader
import com.uroboros.memory.dream.ConclusionView
import com.uroboros.memory.desk.Desk
import com.uroboros.memory.desk.DeskView
import com.uroboros.memory.desk.Promises
import com.uroboros.gate.ChatFeed
import com.uroboros.gate.ChatOwnSpeech
import com.uroboros.gate.ChatPromises
import com.uroboros.gate.CrossChannel
import com.uroboros.gate.TgWords
import com.uroboros.gate.link.ChatPrefs
import com.uroboros.gate.link.LinkFollow
import com.uroboros.llm.ChatDatabase
import com.uroboros.memory.nav.AddressSorter
import com.uroboros.safety.BodyLine
import com.uroboros.memory.dream.MirrorChecker
import com.uroboros.memory.dream.MirrorView
import com.uroboros.memory.dream.PassportReader
import com.uroboros.memory.dream.UnpromptedLeaderGauge
import com.uroboros.memory.judge.JudgeLauncher
import com.uroboros.memory.judge.JudgeUi
import com.uroboros.memory.nav.Clouds
import com.uroboros.memory.nav.Coordinates
import com.uroboros.memory.nav.Drift
import com.uroboros.memory.nav.Episodes
import com.uroboros.memory.nav.MirrorFilter
import com.uroboros.memory.nav.Meaning
import com.uroboros.memory.nav.MeaningHolder
import com.uroboros.memory.nav.NameClaim
import com.uroboros.memory.nav.OwnSpeech
import com.uroboros.memory.nav.Prochnost
import com.uroboros.memory.nav.Razvilka
import com.uroboros.memory.nav.RazvilkaHolder
import com.uroboros.memory.nav.ForeignSpeech
import com.uroboros.memory.nav.PersonFacts
import com.uroboros.memory.nav.PersonKey
import com.uroboros.memory.nav.Portrait
import com.uroboros.memory.nav.Retelling
import com.uroboros.memory.nav.LemmaHolder
import com.uroboros.memory.nav.ConversationEdges
import com.uroboros.memory.nav.RetellHolder
import com.uroboros.memory.nav.WindowMap
import com.uroboros.safety.DeviceSafetyWatchdog
import com.uroboros.safety.HomeEventStore
import com.uroboros.safety.MemoryWatch
import com.uroboros.safety.StallWatch
import com.uroboros.initiative.HomeSource
import com.uroboros.safety.SafetyZone
import com.uroboros.util.wordSpots
import com.uroboros.will.SimplePendingQuerySource
import com.uroboros.will.TermuxKotlinCompiler
import com.uroboros.will.tasks.KotlinCodingTask
import com.uroboros.will.tasks.ForgeTask
import com.uroboros.will.tasks.ChatTaskPlan
import com.uroboros.gate.TaskConversation
import com.uroboros.will.forge.ForgeAdmission
import com.uroboros.will.forge.ForgeChoice
import com.uroboros.will.forge.StagePlan
import com.uroboros.will.forge.ForgeIntake
import com.uroboros.will.forge.ForgeLayout
import com.uroboros.will.forge.ForgeArchive
import com.uroboros.will.forge.ExpenseProject
import com.uroboros.will.forge.ForgeBoard
import android.content.ContentValues
import android.provider.MediaStore
import com.uroboros.will.forge.ForgeRun
import com.uroboros.search.LinkOrigin
import com.uroboros.search.MAX_QUERY_LENGTH
import com.uroboros.search.SearchCommand
import com.uroboros.search.DeferredSearchScheduler
import com.uroboros.search.SearchIntent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var presenceLock: PresenceLock
    private lateinit var processObjects: ProcessObjects.Held
    private lateinit var mediator: TrustedMediator
    private lateinit var llmEngine: LlmEngine
    private lateinit var watchdog: DeviceSafetyWatchdog
    private lateinit var termuxCompiler: TermuxKotlinCompiler
    private lateinit var codingTask: KotlinCodingTask
    private lateinit var pendingQuerySource: SimplePendingQuerySource

    private var isToteRunning = false

    /**
     * Почему последняя попытка поднять тело агента не удалась; null — удалась
     * или ещё не делалась. Смысл — в [AgentLife.line].
     */
    private var bodyFailure: String? = null

    /**
     * Лента разговора. Живёт столько же, сколько экран: переживает поворот
     * не сама по себе, а потому что процесс тот же — граница названа в
     * [ConversationJournal].
     *
     * Агентский цикл ленту НЕ ведёт. Он ходит своим путём, через
     * [LlmEngine.generateFlow], и там каждый запрос по-прежнему сам по
     * себе. Мешать разговор человека с работой цикла в одной ленте нельзя:
     * это два разных собеседника в одном тексте, и модель прочитала бы
     * чужие реплики как свои.
     */
    private val journal = ConversationJournal.shared

    /** Ход разговора, лента и её хранилище — одни на процесс, см. ConversationTurns. */
    private val turns get() = processObjects.turns

    /**
     * Хранилище ленты на диске — одно на процесс (см. ConversationTurns). Ходы
     * на диск пишет оно само; экран через него только читает счёт, отрезает
     * ход и закрывает разговор.
     */
    private val journalStore get() = turns.store

    // Ссылка на корутину идущего TOTE-цикла. Нужна ровно для одного:
    // аварийный стоп должен прервать уже начатую работу, а не только запретить
    // будущую. Флаг EmergencyStop закрывает гейт — но цикл, который уже крутится,
    // от закрытого гейта не останавливается: он продолжает генерировать текст и
    // получать отказы, пока не кончится энергия. Это минуты работы после нажатия
    // кнопки с надписью "Стоп". Поэтому слоя два: флаг (запрет) + cancel (обрыв).
    private var toteJob: Job? = null

    // Панель метрик собирается из четырёх независимых кусков, у каждого своя
    // частота обновления: строка про железо меняется сама по себе из потоков,
    // строка параметров движка — один раз за загрузку модели, строка кэша —
    // при загрузке и после каждой генерации, строка чисел — после каждой
    // генерации. Держать их отдельно и склеивать при отрисовке проще, чем
    // гонять один текст и бояться затереть чужую половину.
    private var engineParamsLine: String? = null
    private var promptCacheLine: String? = null
    // Что код дописал к стене в «О себе». Меняется только с загрузкой модели,
    // как и строка параметров, поэтому читается там же.
    private var buildSelfLine: String? = null
    // Накладка (LoRA) при этой загрузке — меняется только с загрузкой модели.
    private var adapterLine: String? = null

    /**
     * Что стало с сохранённым на диске разговором — строка для человека.
     *
     * Три состояния, а не два: поднят (сколько ходов), отказано (почему),
     * не сохранился очередной ход. Без неё пустая лента после запуска
     * выглядит одинаково и когда сохранять было нечего, и когда сохранение
     * сломано. null прячет строку — на чистом запуске сообщать не о чем.
     */
    private var journalRestoreLine: String? = null

    /**
     * Что лежит на диске прямо сейчас: активная лента и архив закрытых
     * разговоров.
     *
     * ДВА ЧИСЛА, А НЕ СУММА. Сумма скрыла бы, что активная лента пуста, —
     * то есть ровно то, что человеку и надо видеть после закрытия
     * разговора. Про архив строка молчит, пока он пуст: сообщать о
     * хранилище, в которое ещё ничего не клали, нечего.
     *
     * ПОЧЕМУ ОТДЕЛЬНО ОТ [journalLine]. Та строка описывает ленту в памяти
     * процесса, эта — таблицу на диске. Величины разные и расходятся
     * законно: лента пуста после запуска, пока разговор не поднят, а на
     * диске он при этом есть. Слить их в одну значило бы, что «поднимать
     * нечего» и «есть что поднять, но не подняли» выглядят одинаково.
     *
     * Тот же разрез, что у двух строк о контрольной точке ниже, и заведён
     * он по той же причине.
     *
     * ЧЕГО ЭТА СТРОКА НЕ ГОВОРИТ. Только есть ли материал, но не
     * поднимется ли он: на это отвечает [journalRestoreLine], и ответ у
     * него бывает отрицательным при непустом диске. В частности, ход,
     * записанный до загрузки модели, ложится с пустым отпечатком и делает
     * подъём невозможным навсегда — здесь он считается наравне с
     * остальными, потому что на диске он есть.
     *
     * null прячет строку — до первого чтения показывать нечего, а ноль
     * означал бы «на диске пусто», то есть измеренную величину вместо
     * незнания.
     */
    private var journalDiskLine: String? = null
    private var lastMetricsLine: String? = null
    private val replyMeter = ReplyBudget.Meter(ReplyBudget.SCREEN)

    /**
     * Прибор «Записи:» последнего хода — разрез записей на подписи и
     * содержание (см. [RecordSplit]). Живёт и стирается вместе с числами хода.
     */
    private var recordsLine: String? = null

    /**
     * Что сказала сверка на последнем ходе — о записях между собой и о записи
     * с репликой человека.
     *
     * ТРИ ЗНАЧЕНИЯ, А НЕ ДВА: «расхождений нет», «сверять было нечего» и сами
     * расхождения. Механизм, у которого «нашлось» и «не нашлось» — весь
     * словарь, молчит одинаково и когда ловить нечего, и когда он мёртв.
     *
     * ЧЕТВЁРТОЕ ЗНАЧЕНИЕ — ОТСУТСТВИЕ САМОЙ СТРОКИ, и его надо уметь читать:
     * строки нет вовсе только тогда, когда сверку не звали. Поэтому во всех
     * трёх исходах строка печатается, включая пустые.
     *
     * Когда расхождение нашлось, под строкой стоит ДОСЛОВНО тот текст, что
     * ушёл в модель, а не его пересказ. Иначе экран и лента разошлись бы
     * молча, и увидеть это было бы нечем.
     */
    private var disputeNoticeLine: String? = null

    /**
     * Строка проверки на прочность к последнему ходу этого экрана
     * (memory.nav.Prochnost.meter). Стирается с числами хода — по той же
     * причине, что строка сверки.
     */
    private var prochnostLine: String? = null

    /**
     * Строка прибора развилки к последнему ходу этого экрана
     * (memory.nav.Razvilka.meterLine). Стирается с числами хода — по той же
     * причине, что строка сверки.
     */
    private var razvilkaLine: String? = null

    /**
     * Строка «чья речь» к последнему ходу этого экрана (memory.nav.ForeignSpeech.meter):
     * своя ли реплика или в ней подпись, пересказ, цитата. Стирается с числами
     * хода — по той же причине, что строка сверки.
     */
    private var foreignSpeechLine: String? = null

    /**
     * Строка перехвата повтора к последнему ходу этого экрана (см.
     * AnswerLadder.Intercept): что поймано, без каких ходов шла вторая
     * попытка, чем кончилась. Живёт, пока открыт экран; после пересоздания
     * экрана строка собирается по ленте беднее — см. [interceptMeter].
     */
    private var interceptLine: String? = null

    /**
     * Глянул ли агент на приборы сам в последнем ходе (llm.Glance) — отдельно
     * от поправки навигации (строка «Дрейф:»): по двум строкам видно, растёт ли
     * привычка смотреть самому или ответ держится на поправке. null — хода на
     * этом экране не было.
     */
    private var glanceLine: String? = null

    /**
     * Сколько записей отбор дал к последнему ответу и сколько из них — одни
     * вопросы. Прибор без механизма: по нему решается, что делать с записями-
     * вопросами при выдаче, и пока решение не принято, он ничего не меняет.
     *
     * ЗАЧЕМ. Автозапись кладёт в память каждую отправленную реплику, вопросы
     * тоже. Модели запись подаётся со своей подписью источника (см.
     * ProvenanceLabels.recordForModel), и для вопроса это правда, а не ложный
     * факт. Подозревается другое: на повторный вопрос
     * отбор по общим словам находит прежние формулировки того же вопроса, и
     * они занимают места в выдаче, не неся сведений. Это правдоподобно, но не
     * наблюдалось; строка нужна, чтобы увидеть, так ли это.
     *
     * Считается весь отбор: он весь и уходит модели (см.
     * ConversationJournal.messagesFor), а места в нём ограничены.
     *
     * Просьбы (RiskTrigger.isOnlyRequests) отсеиваются там же и считаются
     * отдельно от вопросов.
     *
     * ЧЕГО НЕ УМЕЕТ: вопрос узнаётся только по знаку, тем же признаком, что у
     * судьи (RiskTrigger.isOnlyQuestions), со всеми его промахами. Вопрос без
     * знака считается утверждением.
     *
     * null прячет строку: отбора на этом ходе не было.
     */
    private var recordsQuestionsLine: String? = null

    /**
     * Круг дольменов к последнему ответу: чем кончилось каждое окно отбора, а
     * после ответа — сколько холода агент использовал (см. DolmenCircle.meter).
     * Отдельно от «Записей к ответу»: та считает итог, эта — откуда он.
     *
     * null прячет строку: отбора на этом ходе не было.
     */
    private var circleLine: String? = null

    /**
     * Прибор «смысл» к последнему ответу (см. nav.Meaning): что прибавил бы к
     * кругу поиск по смыслу. null — хода ещё не было или прибор не досчитал.
     * [meaningTurn] — номер хода, чья строка ждётся: досчитавший позже прошлый
     * ход строку нового не перепишет.
     */
    private var meaningLine: String? = null
    private var meaningTurn = 0

    /**
     * Зеркало в отборе к последнему ответу: адрес вопроса и сколько записей с
     * чужим «я» снято (см. MirrorFilter). null — отбора на этом ходе не было.
     */
    private var mirrorSelectionLine: String? = null

    /**
     * Поправка на дрейф показаний в своей речи к последнему ответу (см.
     * Drift.meterLine). null — отбора на этом ходе не было или экран создан
     * заново.
     */
    private var driftLine: String? = null

    /**
     * Пробелы в знании агента к последнему ходу (см. Gaps.meterLine). null —
     * хода не было или экран создан заново.
     */
    private var gapsLine: String? = null

    /**
     * Ассоциация к последнему ответу: сколько снов подходило, сколько записей
     * принесено, а если ноль — почему (см. [DreamRecall.meter]). Отдельной
     * строкой: «Записей к ответу» говорит, сколько записей легло, эта — что
     * ассоциация делала и почему молчала.
     *
     * null прячет строку: отбора на этом ходе не было.
     */
    private var dreamsLine: String? = null

    /** Слух с экрана (кнопка-микрофон): строка прибора для ленты, не ход. */
    private var screenHeardLine: String? = null

    /**
     * Вспомнил ли агент то, что принесла ему ассоциация на последнем ходе (см.
     * AgentRecall.meter). Отдельно от строки ассоциаций: та говорит, что
     * принесено, эта — что агент из принесённого взял. null прячет строку:
     * ассоциация ничего не принесла.
     */
    private var recallLine: String? = null

    /**
     * Пружина любопытства (см. CuriosityPressure): последнее прочитанное
     * давление и сны, подхваченные репликой последнего хода.
     *
     * Давление описывает базу, а не ход, поэтому в [clearRunMetrics] не
     * стирается — стирается только подхват этого хода. Строка печатается
     * всегда: до первого чтения и при сбое она говорит об этом словами.
     */
    private var curiosity: CuriosityPressure.Result? = null
    private var curiosityFailure: String? = null
    private var curiosityPickupFailure: String? = null
    private var curiosityPickedThisTurn: List<CuriosityPressure.Brief> = emptyList()
    private var curiosityAnsweredThisTurn: List<CuriosityPressure.Brief> = emptyList()

    /**
     * Выход «спросить» на этом ходе (см. CuriosityAsk): строка прибора и
     * отказ отметки «спрошен». Живут один ход; null в строке — решение ещё
     * не принималось.
     */
    private var curiosityAskLine: String? = null
    private var curiosityAskFailure: String? = null

    /** Строка состояния агента на последнем ходе, для экрана (см. SelfState). */
    private var selfStateLine: String? = null

    /**
     * Сон в зеркале к последнему ответу: сколько раз описание ночи рассказано за
     * сутки и почему молчит в этом ходе (см. DreamTopic.meter). null — хода не было.
     */
    private var dreamInMirrorLine: String? = null

    /** Строка «Выдумки:» последнего хода (dream.SelfClaim.meter); null — хода не было. */
    private var selfClaimLine: String? = null

    /**
     * Последняя реплика пользователя, собранная для движка, — целиком и
     * дословно.
     *
     * ЗАЧЕМ. Панель называет состав запроса числами, а самого текста не видно
     * нигде. `ConversationJournal.Turn.userContent` хранит его только у
     * СОСТОЯВШЕГОСЯ хода: ход, на котором движок выдал ноль, в ленту не идёт,
     * и разобрать по ней нечего. Строка держится здесь, отдельно от ленты,
     * именно затем, чтобы пережить несостоявшийся ход.
     *
     * СТАВИТСЯ В МОМЕНТ СБОРКИ, а не по итогам хода, и это несущее. Между
     * сборкой реплики и концом хода стоят два выхода — переполненная лента и
     * слишком длинная реплика, — оба кончаются диалогом, и отчёта о прогоне
     * на них не бывает. Прибор, повешенный на отчёт, молчал бы ровно там, где
     * спрашивают, из чего сложилась длина.
     *
     * ТОЛЬКО ЧТЕНИЕ. Показывается та же строка, что ушла в движок, а не её
     * копия для экрана: правило дословности ленты запрещает второй текст,
     * который может разойтись с первым. Отсюда граница — причёсывать этот
     * текст для показа нельзя; понадобится причёсанный, его придётся развести
     * с этим явно.
     *
     * ЧЕГО НЕ ПОКРЫВАЕТ: путь цикла TOTE и вопрос, поданный агенту во время
     * цикла. Там реплика собирается не здесь, и этой строки для неё не
     * появится.
     *
     * Живёт один ход (стирается в [clearRunMetrics]) и перезапуска приложения
     * не переживает. Для состоявшихся ходов та же строка лежит в ленте и на
     * диске — прибор для неё отдельный и ещё не построен.
     */
    private var lastComposedContent: String? = null

    /**
     * Сколько реплик этого разговора память приняла сама, без кнопки, и
     * сколько отвергла дословным повтором.
     *
     * Два числа, а не одно: «легло» и «повтор» — разные исходы, и слитые в
     * сумму они скрыли бы самый частый способ сломаться молча. Механизм,
     * который перестал писать, даёт нули в обоих; механизм, который пишет в
     * пустоту, даёт рост повторов при неподвижном первом числе.
     *
     * Печатаются ВСЕГДА, включая ноль-ноль: строка, появляющаяся только при
     * успехе, неотличима от несработавшей автозаписи — экран выглядел бы в
     * точности как раньше.
     *
     * Живут разговор, а не ход, поэтому стираются вместе с лентой, а не в
     * [clearRunMetrics]: числа отвечают на вопрос «сколько сказанного осело за
     * этот разговор», и обнулять их после каждого ответа значило бы отвечать
     * на другой вопрос.
     */
    private var autoSavedCount = 0
    private var autoSavedRepeats = 0

    /**
     * Последняя поправка о себе (nav.OwnCorrection): что сняла последняя
     * автозапись, которая хоть что-то сняла. null — в этом разговоре не было.
     * Живёт как счёт автозаписи — разговор.
     */
    private var correctionLine: String? = null

    /**
     * Две строки о контрольной точке, намеренно НЕ слитые в одну.
     *
     * Первая — что лежит на диске: размер и насколько отстала. Читается при
     * загрузке модели, то есть отвечает на вопрос «а прошлая запись вообще
     * состоялась». Вторая — что случилось при последней попытке в этом
     * запуске.
     *
     * Слить их было бы соблазнительно: обе про точку, обе короткие. Но
     * пропало бы ровно то, ради чего они заводятся. Точка пишется при уходе
     * приложения в фон, и приложение может умереть раньше, чем запись
     * кончится. Одна строка сказала бы «не пробовали» и после чистого
     * запуска, и после неудавшейся записи — то есть молчала бы именно в том
     * случае, который надо увидеть.
     */
    private var checkpointDiskLine: String? = null
    private var checkpointActionLine: String? = null

    /**
     * Возврат движка после чужой работы (см. LlmEngine.conversationDisplaced).
     * Своя строка, а не третья доля строки точки: запись при уходе с экрана
     * затирала бы её раньше, чем человек её прочтёт.
     */
    private var engineReturnLine: String? = null

    // Палитра совпадает с activity_main.xml. Смысл цвета, а не украшение:
    // бирюзовый = обычное главное действие, фиолетовый = канал речи агента
    // (тем же цветом помечен блок "Ответ агента"). Красный нигде, кроме
    // аварийного стопа, не используется.
    // У погашенной стрелки свой, бледный цвет: пока идёт ответ, она должна
    // выглядеть недоступной, а не просто не отзываться.
    private val colorIdle = sendArrowTint("#17697B")
    private val colorToteRunning = sendArrowTint("#5B4B9E")

    private val prefs by lazy { getSharedPreferences(ModelPrefs.NAME, Context.MODE_PRIVATE) }

    /**
     * Смещения в тексте [renderJournal], с которых начинается каждая
     * реплика человека. По ним прыгают кнопки хода.
     *
     * Считаются при отрисовке, а не ищутся поиском по готовому тексту:
     * подпись «Вы: » может встретиться и внутри ответа модели — сегодня
     * она уже цитировала разговор целиком, — и поиск наткнулся бы на
     * цитату. Здесь же смещение известно точно, потому что мы сами
     * собираем строку.
     */
    private val turnOffsets = mutableListOf<Int>()

    /** На каком ходе стоит взгляд. -1 — ещё никуда не прыгали. */
    private var navTurnIndex = -1

    /**
     * Ходы, у которых блок записей развёрнут.
     *
     * Свёрнуто по умолчанию: подробности нужны, когда ответ удивил, а это
     * не каждый ход. Развёрнутая по умолчанию лента стала бы вчетверо
     * длиннее, и прыжки кнопками хода поехали бы вместе с ней.
     *
     * Живёт на активности, а не в журнале: это состояние экрана, а не
     * разговора. После поворота всё свернётся обратно — потеря, которую
     * не жалко, в отличие от самой ленты.
     */
    private val expandedTurns = mutableSetOf<Int>()
    private val expandedResults = ResultExpansion()

    /**
     * Развёрнуты ли пояснения над очередью на проверке.
     *
     * Свёрнуто по умолчанию и живёт на активности: пояснения читают один раз,
     * а список разбирают много раз, и после первого прочтения текст мешает.
     *
     * ЦЕНА ЭТОГО РЕШЕНИЯ, чтобы она была названа. Под ссылкой лежит в том
     * числе то, что спор и сбой проверки в этом списке неразличимы, — а это
     * меняет то, КАК человек читает очередь. Кто не нажмёт, тот не узнает.
     * Поэтому ссылка названа не "подробнее", а тем, что под ней: обещание
     * должно быть видно, не раскрывая.
     */
    private var pendingHelpExpanded = false

    /**
     * Развёрнуто ли пояснение к прибору очереди на показе памяти.
     *
     * Прячется ТОЛЬКО пояснение. Сами показания прибора видны всегда: их
     * сверяет человек с соседним снимком памяти, и спрятать их значило бы
     * отменить то, ради чего два отчёта стоят рядом.
     */
    private var witnessNoteExpanded = false

    /**
     * Цвет кликабельной части строки записей. Бирюзовый — цвет обычного
     * действия в приложении; фиолетовый занят речью агента, красный —
     * аварийным стопом.
     */
    private val colorRecordsLink = Color.parseColor("#17697B")

    // Судья памяти. Собирается лениво: движок к моменту создания активности
    // ещё не назначен, а раньше первого обращения к разбору он и не нужен.
    private val judgeLauncher by lazy { JudgeLauncher(this, llmEngine, watchdog) { ChatPrefs.owner(applicationContext)?.key?.id } }
    /** Раздел «Сны» в «Показать». Только чтение, см. DreamView. */
    private val dreamView by lazy {
        DreamView(applicationContext) { DreamPlot.Words.of(LemmaHolder.loaded, ChatPrefs.names(applicationContext)) }
    }

    /** Ассоциация к ответу через сны, см. DreamRecall. */
    private val dreamRecall by lazy { DreamRecall(applicationContext) }

    /** Вспоминание агентом того, что принёс сон, см. AgentRecall. */
    private val agentRecaller by lazy { AgentRecaller(applicationContext) }

    /** Подхват сна владельцем, см. DreamPickup. */
    private val dreamPickupMarker by lazy { DreamPickupMarker(applicationContext) }

    /** Давление пружины любопытства, см. CuriosityPressure. */
    private val curiosityGauge by lazy { CuriosityGauge(applicationContext) }

    /** Выход «спросить» в базе, см. CuriosityAsk. */
    private val curiosityAskMarker by lazy { CuriosityAskMarker(applicationContext) }
    private val curiosityFollowUps by lazy { CuriosityFollowUpStore(applicationContext) }

    /** Прибор «Нажитое о себе», см. UnpromptedLeader. */
    private val unpromptedLeaderGauge by lazy { UnpromptedLeaderGauge(applicationContext) }

    /**
     * Строка «Нажитое о себе:», прочитанная из базы при последнем показе;
     * null — ещё не читалась. Поле — только место, куда кладётся прочитанное:
     * сама строка считается из базы (см. UnpromptedLeaderGauge).
     */
    private var selfLeaderLine: String? = null

    /** Перечитать «Нажитое о себе». Сбой чтения называется в самой строке. */
    private suspend fun refreshSelfLeader() {
        selfLeaderLine = runCatching { unpromptedLeaderGauge.line() }
            .getOrElse { "Нажитое о себе: не прочиталось — ${it.javaClass.simpleName}" }
        refreshPassport()
    }

    /** Паспорт агента: чтение и укладка строк (dream.Passport). */
    private val passportReader by lazy { PassportReader(applicationContext, mediator) }

    /**
     * Строка «Паспорт:», посчитанная при последнем показе; null — ещё не
     * считалась. Считается из базы и архива ленты (см. PassportReader).
     */
    private var passportLine: String? = null

    /**
     * Положить недостающие строки паспорта и перечитать строку прибора —
     * вместе с «Нажитым о себе»: тем же движением и по тем же поводам. Сбой
     * называется в самой строке. Встала новая строка — стена перечитывается
     * сразу, как после решения человека ([refreshWallLearned]).
     */
    private suspend fun refreshPassport() {
        // Лента — здесь, на главном потоке, где она и меняется; разбор архива — в стороне.
        val ribbon = journal.history()
        passportLine = runCatching {
            val outcome = withContext(Dispatchers.Default) { passportReader.placeAndMeter(journalStore.readArchive(), ribbon) }
            if (outcome.changed > 0) refreshWallLearned()
            outcome.line
        }.getOrElse { "Паспорт: не прочитался — ${it.javaClass.simpleName}" }
    }

    /** Раздел «Зеркало» в «Показать» и строка «Зеркало:». Только чтение, см. MirrorView. */
    private val mirrorView by lazy { MirrorView(applicationContext) }

    /** Сверка реплики владельца с вариантами зеркала, см. MirrorChecker. */
    private val mirrorChecker by lazy { MirrorChecker(applicationContext) }

    /**
     * Строка «Зеркало:», прочитанная из базы при последнем показе; null — ещё
     * не читалась. Считается из базы (см. MirrorView), поле — только место.
     */
    private var mirrorLine: String? = null

    /**
     * Почему последняя реплика не сверена с зеркалом; null — сверена или
     * сверки ещё не было. Сбой сверки ход не срывает, но называется в строке.
     */
    private var mirrorCheckFailure: String? = null

    /** Перечитать строку «Зеркало:». Сбой чтения называется в самой строке. */
    private suspend fun refreshMirror() {
        mirrorLine = runCatching { mirrorView.meter() }
            .getOrElse { "Зеркало: не прочиталось — ${it.javaClass.simpleName}" } +
            (mirrorCheckFailure?.let { " · последняя реплика не сверена — $it" } ?: "")
    }

    /** Чтение пробела о себе и облака агента — общее с телом агента (SelfGapReader). */
    private val selfGapReader by lazy { SelfGapReader(applicationContext, journalStore) }

    /** Источники облаков — см. SelfGapReader.cloudSources. */
    private suspend fun cloudSources(archive: List<JournalArchiveTurn>?): Clouds.Gathered =
        selfGapReader.cloudSources(archive)

    /** Раздел «ОБЛАКА» в «Показать»: считается при открытии. Сбой — словами. */
    private suspend fun cloudsSection(): String = runCatching {
        val gathered = cloudSources(journalStore.readArchive())
        val now = System.currentTimeMillis()
        val dictionary = LemmaHolder.loaded
        Clouds.section(
            Clouds.of(PersonKey.OWNER, gathered.sources, now, dictionary),
            Clouds.of(PersonKey.AGENT, gathered.sources, now, dictionary),
            gathered,
        )
    }.getOrElse { "ОБЛАКА\nне посчитались — ${it.javaClass.simpleName}" }

    /**
     * Строка хода «Облако адреса:» к последнему ответу (Clouds.addressLine).
     * null — хода в этом запуске не было.
     */
    private var cloudLine: String? = null

    /**
     * Строка хода «О собеседнике:» к последнему ответу (Portrait.meterLine) и
     * предложения портрета, как они пошли бы модели. null — хода в этом
     * запуске не было; строк нет и тогда, когда у хода нет повода для
     * портрета (Portrait.reasonOf).
     */
    private var portraitLine: String? = null
    private var portraitShown: List<String>? = null

    /**
     * Строка хода «Имя собеседника:» (NameClaim.meterLine) — ищется вместе с
     * портретом, на тех же записях. null — хода в этом запуске не было.
     */
    private var nameLine: String? = null

    /**
     * Строка «Края разговоров:» (nav.ConversationEdges.meterLine) — по архиву
     * ленты, считается на ходе, где архив уже прочитан. null — хода в этом
     * запуске не было.
     */
    private var edgesLine: String? = null

    /**
     * Строка хода «Карта окна:» (nav.WindowMap.meterLine) — по ленте, на ход
     * не влияет. null — хода в этом запуске не было.
     */
    private var windowMapLine: String? = null

    /** Строка прибора «Между каналами:» последнего хода (gate.CrossChannel); null — хода на экране не было. */
    private var crossChannelLine: String? = null

    /**
     * Строка хода «Записи хода:» — из каких источников сложились записи хода
     * (DolmenCircle.sourcesLine). null — хода в этом запуске не было.
     */
    private var recordsSourcesLine: String? = null

    /** Раздел «Выводы» в «Показать» и строка «Выводы:». Только чтение, см. ConclusionView. */
    private val conclusionView by lazy { ConclusionView(applicationContext) }

    /**
     * Строка «Выводы:», прочитанная из базы при последнем показе; null — ещё
     * не читалась. Считается из базы (см. ConclusionView), поле — только место.
     */
    private var conclusionsLine: String? = null

    /** Перечитать строку «Выводы:». Сбой чтения называется в самой строке. */
    private suspend fun refreshConclusions() {
        conclusionsLine = runCatching { conclusionView.meter() }
            .getOrElse { "Выводы: не прочиталось — ${it.javaClass.simpleName}" }
    }

    /** Доска агента, см. Desk. Только чтение. */
    /**
     * Ходы своей речи агента из чатов телеграма — для окна своей речи экрана
     * (gate.ChatOwnSpeech); лента чатов не прочиталась — сбой с причиной,
     * своя речь ищется без неё, прибор говорит об этом.
     */
    private suspend fun chatOwnTurns(): Result<List<OwnSpeech.Turn>> = runCatching {
        val rings = AddressSorter.Ring.entries.filter(AddressSorter::modelReads).map { it.name }
        val lines = withContext(Dispatchers.IO) {
            ChatDatabase.getInstance(applicationContext).chatLineDao().readLast(rings, ChatOwnSpeech.READ_LINES)
        }.asReversed()
        ChatOwnSpeech.turns(
            lines.map(ChatPromises::lineOf), ChatOwnSpeech.Viewer(scope = null),
            ChatPrefs.owner(applicationContext)?.key?.id, ChatFeed.selfLines(llmEngine.wallFor()),
        )
    }

    /**
     * Строка между каналами для хода экрана (gate.CrossChannel): текст модели
     * или null; строку прибора кладёт в [crossChannelLine]. [archive] — архив
     * ленты, уже прочитанный ходом (null — не прочитался: ходы архива не
     * видны, «прошлая реплика здесь» — из открытой ленты). Сбой чтения ленты
     * чатов ход не роняет.
     */
    private suspend fun crossChannelFor(archive: List<JournalArchiveTurn>?): String? {
        val now = System.currentTimeMillis()
        val hhmm: (Long) -> String = { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(it)) }
        return try {
            val rings = AddressSorter.Ring.entries.filter(AddressSorter::modelReads).map { it.name }
            val rows = withContext(Dispatchers.IO) {
                ChatDatabase.getInstance(applicationContext).chatLineDao().readLast(rings, ChatOwnSpeech.READ_LINES)
            }.asReversed()
            val turns = archive.orEmpty().map { Triple(it.question, it.agentContent, it.at) } +
                journal.history().map { Triple(it.question, it.agentContent, it.at) }
            val hereLastAt = turns.lastOrNull { it.first.isNotBlank() && it.third != null }?.third
            val result = CrossChannel.find(
                CrossChannel.Viewer.SCREEN, CrossChannel.SCREEN_KEY, hereLastAt, now,
                CrossChannel.chatPlaces(rows, ChatPrefs.owner(applicationContext)?.key?.id) + CrossChannel.screenPlace(turns),
                LemmaHolder.loaded, ChatPrefs.names(applicationContext),
            )
            crossChannelLine = CrossChannel.meter(result, null, hhmm)
            (result as? CrossChannel.Result.Fed)?.let { CrossChannel.text(CrossChannel.Viewer.SCREEN, it.seen, now) }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            crossChannelLine = CrossChannel.meter(null, t.javaClass.simpleName, hhmm)
            null
        }
    }

    private val deskView by lazy { DeskView(applicationContext, { since -> deskTurns(since) }, { since -> deskChatPromises(since) }) }

    /**
     * Обещания в чатах телеграма за время с [since] — для доски
     * (gate.ChatPromises); лента чатов не прочиталась — null, доска говорит об
     * этом словами.
     */
    private suspend fun deskChatPromises(since: Long): Promises.Found? = runCatching {
        val rings = AddressSorter.Ring.entries.filter(AddressSorter::modelReads).map { it.name }
        val lines = withContext(Dispatchers.IO) { ChatDatabase.getInstance(applicationContext).chatLineDao().readSince(since, rings) }
        ChatPromises.find(
            lines.map(ChatPromises::lineOf), System.currentTimeMillis(), LemmaHolder.loaded,
            ChatPrefs.owner(applicationContext)?.key?.id, ChatFeed.selfLines(llmEngine.wallFor()),
            runCatching { SelfClaimReader.checker(applicationContext) }.getOrNull(),
        )
    }.getOrNull()

    /**
     * Ходы для обещаний на доске (memory.desk.Promises): архив, закрытый не
     * раньше [since], и открытая лента. Время старого хода — как у своей речи
     * (Coordinates.turnTime): не позже закрытия разговора. Архив не
     * прочитался — null, доска говорит об этом словами.
     */
    private suspend fun deskTurns(since: Long): List<OwnSpeech.Turn>? {
        val archive = journalStore.readArchiveSince(since) ?: return null
        val turns = archive.map { row ->
            OwnSpeech.Turn(
                answer = row.agentContent,
                question = row.question,
                records = journalStore.recordTexts(row),
                at = Coordinates.turnTime(row.at, row.question, row.archivedAt) { null }.at,
                serviceBlocks = journalStore.serviceBlocks(row),
                dreamNote = row.dreamNote,
            )
        } + journal.history().map { turn ->
            OwnSpeech.Turn(
                answer = turn.agentContent,
                question = turn.question,
                records = turn.records.map { it.text },
                at = turn.at,
                serviceBlocks = EchoCheck.serviceBlocks(turn),
                dreamNote = turn.dreamNote,
            )
        }
        // Обещания из хода с выдумкой о себе не считаются (dream.SelfClaim);
        // сверка не прочиталась — обещания как прежде, без неё.
        val checker = runCatching { SelfClaimReader.checker(applicationContext) }.getOrNull()
        return checker?.mark(turns) ?: turns
    }

    /**
     * Строка «Доска:», прочитанная из базы при последнем показе; null — ещё не
     * читалась. Собирается из базы (см. Desk), поле — только место.
     */
    private var deskLine: String? = null

    private val study by lazy { StudySession(applicationContext) }

    private fun renderStudy() {
        val status = study.status()
        val waiting = if (study.enabled()) " · ${AgentService.studyLine.value}" else ""
        binding.buttonStudy.text = "Исследования · $status$waiting"
    }

    private fun showStudy() {
        if (!presenceLock.isUnlocked || !boardVisible) return
        lifecycleScope.launch {
            val previous = try { study.results() } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                "Не удалось прочитать отчёты"
            }
            if (presenceLock.isUnlocked && boardVisible) showStudyDialog(previous)
        }
    }

    private fun showStudyDialog(previous: String) {
        val running = study.enabled()
        val plan = "В свободное время в зоне нормы сверю до 128 прогнозов Зеркала. Выберу открытый вопрос из последних " +
            "96 ходов и просмотрю до шести сохранённых страниц. Для одной связи из трёх последних ночей сверю до 192 записей. " +
            "Сохраню итоги, вопрос и выдержки. Для сна останутся только номера записей и ночи."
        val auto = "В авторежиме проверю и свой последний ответ на примерах из задачи или составлю их сам по знакомому правилу. " +
            "При повторной жалобе могу вместо этого проверить пару учебных входов " +
            "на встроенном коде. Без запуска файлов и правки программы. Новый цикл — не чаще раза в сутки после нового " +
            "разговора в приложении, до отключения. О находке могу сам рассказать в приложении и, если включено «Первым», " +
            "в личке владельца. Отзыв не меняет отдельное расписание веб-обновлений."
        val dialog = AlertDialog.Builder(this).setTitle("Исследования · ${study.status()}")
            .setMessage(listOf(previous, if (!running) plan else "", if (study.repeating() || !running) auto else "")
                .filter { it.isNotBlank() }.joinToString("\n\n"))
            .setNegativeButton("Закрыть", null)
        if (!running) dialog.setPositiveButton("Выбрать режим") { _, _ ->
            if (presenceLock.isUnlocked && boardVisible && !study.enabled()) chooseStudyMode()
        }
        if (running || previous.isNotEmpty() || study.repeating()) {
            dialog.setNeutralButton("Отозвать и очистить") { _, _ ->
                if (presenceLock.isUnlocked && boardVisible) {
                    study.clear()
                    renderStudy()
                }
            }
        }
        dialog.show()
    }

    private fun chooseStudyMode() {
        val options = mutableListOf("Один цикл без сети · срок сутки", "Автоматически без сети")
        val hint = if (study.indexAvailable()) {
            options.add("Автоматически с плановым индексом")
            "С индексом смогу выбрать до двух технических тем для следующего планового обновления " +
                "и повторно проверить вопрос. Выбор страниц может выдать интерес к теме. Текст вопроса сайтам не передаётся."
        } else "Для приоритета тем в индексе сначала отдельно разрешите плановые обновления в чате приложения (/search_auto_on)."
        AlertDialog.Builder(this).setTitle("Выберите режим").setItems(options.toTypedArray()) { _, which ->
            val message = when (which) {
                0 -> "Один цикл. Без автопроверки кода и сообщений."
                1 -> "Циклы с проверкой кода до отключения. Исследования используют только сохранённые страницы." +
                    if (options.size == 2) " $hint" else ""
                else -> "Циклы с проверкой кода до отключения. $hint"
            }
            AlertDialog.Builder(this).setTitle(options[which])
                .setMessage("$message\nНовый цикл заменит прежний отчёт.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Разрешить") { _, _ ->
                    if (presenceLock.isUnlocked && boardVisible && !study.enabled() && !EmergencyStop.isActive() &&
                        MoveState.holdReason(this) == null && watchdog.zone.value != SafetyZone.CRITICAL &&
                        study.grant(repeat = which > 0, withIndex = which == 2)) renderStudy()
                    else Toast.makeText(this, "Сейчас нельзя начать исследование", Toast.LENGTH_SHORT).show()
                }.show()
        }.setNegativeButton("Отмена", null).show()
    }

    private var deskReason = "Предложение · жду доску"
    // Связь со строкой экрана нужна только до следующей реплики в этой же ленте.
    private var promiseQuestion: Pair<ConversationJournal.DocumentReply, Promises.Promise>? = null
    private var waitingTool: kotlinx.coroutines.Job? = null

    private fun diagnostics(choice: LocalTools.Choice, now: Long) = LocalTools.ordered(choice,
        { curiosityFollowUps.preference(it, now) }, { curiosityFollowUps.missed(it, now) })

    /** Для чтения двух доступных приборов не требуется отдельного решения человека. */
    private fun inspectLocal(question: String, choice: LocalTools.Choice, generation: Int) {
        fun current() = generation == deskGeneration && boardVisible && presenceLock.isUnlocked &&
            !isToteRunning && !EmergencyStop.isActive() && MoveState.holdReason(this) == null &&
            processObjects.documentDraft.value == null && !processObjects.forge.dialogue.active
        waitingTool?.cancel()
        waitingTool = lifecycleScope.launch {
            val ordered = diagnostics(choice, System.currentTimeMillis())
            for (tool in ordered) {
                if (!current()) return@launch
                if (!toolAllowed(tool)) {
                    val power = watchdog.power.value
                    val reason = watchdog.longRunBlockReason() ?: when {
                        watchdog.zone.value != SafetyZone.COMFORT -> "телефон остывает"
                        watchdog.zoneObservation().powerLastAtMs == null -> "жду показания питания"
                        else -> "жду завершения текущей работы"
                    }
                    val state = if (power.temperatureKnown) " · ${power.temperatureCelsius} °C" else ""
                    journal.showDocumentReply("", "Отложил проверку «${tool.title}», $reason$state. Сам продолжу на этом экране.", null)
                    combine(watchdog.zone, watchdog.power, turns.busy, processObjects.forge.observation,
                        journal.screenTurns) { _, _, _, _, _ -> !current() || toolAllowed(tool) }.first { it }
                }
                if (!current() || !toolAllowed(tool)) return@launch
                binding.textProjectStudy.text = "Проверяю · ${tool.title}"
                val answer = readTool(tool, ::current) ?: return@launch
                if (!current()) return@launch
                binding.textProjectStudy.text = answer.lineSequence().first()
                journal.showDocumentReply(if (tool == ordered.first()) question else "", answer, null, lead = answer)
            }
        }
    }

    private fun toolAllowed(tool: LocalTools.Tool) = boardVisible && presenceLock.isUnlocked &&
        !isToteRunning && !EmergencyStop.isActive() && MoveState.holdReason(this) == null &&
        !turns.busy.value && journal.pendingWeb == null && processObjects.documentDraft.value == null &&
        !processObjects.forge.dialogue.active && (tool == LocalTools.Tool.BODY || localProjectSafe())

    // Показания читаем даже без загруженной модели. В ответе нет содержимого
    // доски обещаний. Снятие допуска во время чтения отменяет и обучение.
    private suspend fun readTool(tool: LocalTools.Tool, current: () -> Boolean): String? {
        if (!current() || !toolAllowed(tool)) return null
        val fact = try {
            if (tool == LocalTools.Tool.BODY) {
                val power = watchdog.power.value
                if (power.percentKnown && power.temperatureKnown)
                    BodyLine.of(power, watchdog.zone.value) else null
            } else {
                val live = when (tool) {
                    LocalTools.Tool.FORGE -> {
                        val status = processObjects.forge.observation.value
                            .takeIf { it.phase != ForgeTask.Phase.IDLE }?.chatStatus()
                        val board = withContext(Dispatchers.IO) {
                            if (!localProjectSafe()) null else ForgeBoard.load(filesDir)
                        }
                        listOfNotNull(status, board?.status, board?.cards?.firstOrNull()?.line).joinToString("\n").ifBlank { null }
                    }
                    LocalTools.Tool.MIRROR -> mirrorLine
                    LocalTools.Tool.INTEREST -> curiosity?.let { curiosityLine() }
                    else -> null
                }
                if (!current() || !toolAllowed(tool)) return null
                val path = processObjects.project.inspect(tool.symbol)
                listOfNotNull(live, path?.let { "Граф сборки · $it" }).joinToString("\n").ifBlank { null }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (!current() || !toolAllowed(tool)) return null
            runCatching { curiosityFollowUps.observed(tool, false, System.currentTimeMillis()) }
            return "Проверка недоступна. Не удалось прочитать данные."
        }
        if (!current() || !toolAllowed(tool)) return null
        runCatching { curiosityFollowUps.observed(tool, fact != null, System.currentTimeMillis()) }
        return when {
            fact == null -> "Проверка «${tool.title}» не дала однозначных данных. Стоит проверить источник."
            tool == LocalTools.Tool.BODY -> "Я на связи. $fact\n${tool.next}"
            else -> "Проверил · ${tool.title}\n$fact"
        }
    }

    private suspend fun localIdea(text: String, previous: String?, recent: List<String>,
                                  generation: Int, now: Long): DeskInitiative.Offer? {
        fun current() = generation == deskGeneration && deskOffer == null && testOfferAllowed()
        if (curiosityAskMarker.awaiting() || !current()) return null
        val choice = LocalTools.initiative(text, previous, recent,
            { curiosityFollowUps.preference(it, now) }, { curiosityFollowUps.missed(it, now) }) ?: return null
        val tool = diagnostics(choice, now).firstOrNull { !curiosityFollowUps.alreadyShown(it, now) }
            ?: return null
        val detail = readTool(tool, ::current) ?: return null
        return DeskInitiative.Offer(DeskInitiative.Kind.LOCAL, "local/$tool", detail, tool = tool)
    }

    private var deskOffer: DeskInitiative.Offer? = null
    private var deskGeneration = 0
    private var forgeBoardRead = false

    private fun clearDeskOffer() {
        promiseQuestion = null
        waitingTool?.cancel()
        deskGeneration++
        deskOffer = null
        binding.buttonDeskOffer.visibility = View.GONE
        binding.buttonDeskOffer.setOnClickListener(null)
    }

    /** Снимок уже нужен прибору. Не опрашиваем память по таймеру или на каждом показании батареи. */
    private suspend fun refreshDesk(reply: DeskInitiative.Reply? = null, suggest: Boolean = false,
                                    previous: String? = null, recent: List<String> = emptyList()) {
        val generation = deskGeneration
        try {
            val now = System.currentTimeMillis()
            val snapshot = deskView.snapshot(now)
            val alert = processObjects.search.deferredProgress()?.attention
            if (generation != deskGeneration) return
            deskLine = listOfNotNull(Desk.meter(snapshot.projection), alert).joinToString("\n")
            if (deskOffer != null) return
            if (!suggest) {
                deskReason = "Предложение · жду нового хода без встречного вопроса"
                return
            }
            val usual = DeskInitiative.choose(reply, snapshot.promises, snapshot.curiosity, now) {
                curiosityFollowUps.offered(CuriosityFollowUp.SCREEN, it)
            }
            if (usual?.kind == DeskInitiative.Kind.GAP && usual.query != null) {
                investigateGap(usual, generation)
                return
            }
            // Только после завершённого хода владельца. Другие поводы и
            // ожидающий ответа вопрос не вытесняем новой проверкой кода.
            val idea = if (usual == null && reply?.before != null && reply.searchAllowed &&
                testOfferAllowed()) {
                DeskInitiative.suggestTest(reply.turn.question, previous, recent,
                    { curiosityFollowUps.weight(it, now) }) { owner, helper ->
                    if (curiosityAskMarker.awaiting() || generation != deskGeneration || !testOfferAllowed()) null
                    else processObjects.project.testChange(owner, helper)
                } ?: localIdea(reply.turn.question, previous, recent, generation, now)
            } else null
            if (generation != deskGeneration || deskOffer != null) return
            deskOffer = usual ?: idea?.takeIf { testOfferAllowed() }
            deskReason = if (deskOffer == null) "Предложение · нет нового повода" else "Предложение · жду допуска"
            renderDeskOffer()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            deskLine = "Доска: не прочиталось — ${e.javaClass.simpleName}"
            deskReason = "Предложение · доска недоступна"
        }
    }

    /** Поиск привязан к уже заданному вопросу. Переписка, догадка и найденная цитата не уходят в запрос. */
    private suspend fun investigateGap(offer: DeskInitiative.Offer, generation: Int) {
        val question = offer.query ?: return
        fun current() = generation == deskGeneration && boardVisible && presenceLock.isUnlocked &&
            !processObjects.search.cancelled() && !isToteRunning && journal.pendingWeb == null &&
            processObjects.documentDraft.value == null && !processObjects.forge.dialogue.active
        if (!current() || SearchIntent.forbidsSearch(question) || SearchIntent.hasLink(question)) return
        val public = SearchIntent.afterGap(question)
        val local = if (processObjects.search.powerReason() == null)
            processObjects.search.localGapEvidence(question) else null
        if (!current()) return
        if (local == null && public == null && processObjects.search.powerReason() != null) {
            val reason = processObjects.search.powerReason() ?: return
            journal.showDocumentReply("", "Отложил местную сверку, $reason. Продолжу в этом разговоре.", null)
            lifecycleScope.launch {
                combine(watchdog.zone, watchdog.power, turns.busy) { _, _, busy ->
                    !current() || !busy && processObjects.search.powerReason() == null
                }.first { it }
                if (current()) investigateGap(offer, generation)
            }
            return
        }
        if (!curiosityFollowUps.claim(offer)) return
        if (local != null || public == null) {
            journal.showDocumentReply("", local ?: "Проверил сохранённые страницы. Надёжного ответа пока нет.", null)
            return
        }
        val feed = journal
        val row = feed.beginWebTurn("Сверяю · $public", "Проверяю источники…", public) ?: return
        lifecycleScope.launch {
            processObjects.search.fromApp(SearchCommand.Find(public)) { reply ->
                feed.finishWebTurn(row, reply.chatText, reply.sourceUrls, lead = reply.screenLead)
            }
        }
    }

    private fun testOfferAllowed() = boardAllowed() && localProjectSafe() && feedShowsConversation() &&
        !isToteRunning && !processObjects.forge.dialogue.active && binding.editTextInput.text.isBlank() &&
        journal.pendingWeb == null && processObjects.documentDraft.value == null

    private fun renderDeskOffer() {
        val offer = deskOffer ?: return
        val button = binding.buttonDeskOffer
        if (!forgeBoardRead || !boardAllowed() || turns.busy.value) {
            button.visibility = View.GONE
            deskReason = "Предложение · жду свободного экрана в зоне нормы"
            return
        }
        if (button.visibility == View.VISIBLE) return
        val promise = offer.promise
        if (promise != null && (!feedShowsConversation() || binding.editTextInput.text.isNotBlank() || journal.pendingWeb != null ||
                processObjects.documentDraft.value != null)) return
        if ((offer.check != null || offer.tool != null) && !testOfferAllowed()) return
        val fresh = runCatching { curiosityFollowUps.claim(offer) }.getOrNull()
        if (fresh != true) {
            clearDeskOffer()
            deskReason = if (fresh == false) "Предложение · этот повод уже показан" else "Предложение · отметки недоступны"
            return
        }
        if (promise != null) {
            clearDeskOffer()
            journal.showDocumentReply("", DeskInitiative.question(promise), null)
            val row = journal.screenTurns.value.lastOrNull() as? ConversationJournal.DocumentReply ?: return
            promiseQuestion = row to promise
            deskReason = "Обещание · спросил в разговоре"
            if (feedShowsConversation()) backToConversation()
            return
        }
        if (offer.check != null && offer.outcome != null) {
            curiosityFollowUps.measured(offer.check, offer.outcome, System.currentTimeMillis())
        }
        if (offer.kind == DeskInitiative.Kind.RECALL || offer.kind == DeskInitiative.Kind.CLAIM) {
            clearDeskOffer()
            journal.showDocumentReply("", offer.detail, null)
            deskReason = "Сверка показана в разговоре"
            return
        }
        if (offer.check != null || offer.tool != null) journal.showDocumentReply("", offer.detail, null)
        deskReason = "Предложение · ${offer.kind.title}"
        button.text = "${offer.kind.title} →"
        button.setOnClickListener {
            if (boardAllowed() && deskOffer == offer && !turns.busy.value) {
                clearDeskOffer()
                openDeskOffer(offer, deskGeneration)
            }
        }
        button.visibility = View.VISIBLE
    }

    private fun openDeskOffer(offer: DeskInitiative.Offer, generation: Int) {
        fun current() = generation == deskGeneration && boardAllowed() && !turns.busy.value
        lifecycleScope.launch {
            if (!current()) return@launch
            val message = if (offer.kind != DeskInitiative.Kind.CURIOSITY) offer.detail else {
                // Проверяем карантин повторно. В карточке не держим тексты записей сна.
                val leader = try {
                    val decision = CuriosityAsk.decide(curiosityGauge.read(), curiosityAskMarker.awaiting())
                    (decision as? CuriosityAsk.Decision.Ask)?.leader
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (leader == null || "${leader.dream.nightAt}/${leader.dream.recordIds}" != offer.identity) {
                    "Связь уже недоступна или вопрос задан."
                } else "${DreamView.brief(leader.brief.kind, leader.brief.texts)}\n\n${offer.detail}"
            }
            if (!current()) return@launch
            val dialog = AlertDialog.Builder(this@MainActivity).setTitle(offer.kind.title)
                .setMessage(message).setNegativeButton("Закрыть", null)
            if (offer.check != null || offer.tool != null) {
                if (!testOfferAllowed()) return@launch
                fun rate(useful: Boolean) {
                    if (!current() || !testOfferAllowed()) return
                    val saved = runCatching { curiosityFollowUps.rate(offer, useful) }.getOrDefault(false)
                    deskReason = if (saved) "Предложение · оценка учтена для этой темы"
                        else "Предложение · оценку не удалось записать"
                    renderMetricsPanel()
                }
                dialog.setPositiveButton("Полезно") { _, _ -> rate(true) }
                    .setNeutralButton("Не подходит") { _, _ -> rate(false) }
            }
            dialog.show()
        }
    }

    /**
     * Решение человека могло изменить набор принятых строк о себе — перечитать
     * нажитое в стене (LlmEngine.refreshLearned). Зовётся после каждого такого
     * решения без проверки метки записи: одинаковая стена ничего не ожидает.
     * Не на главном потоке — просьба стены может подождать запись точки.
     */
    private fun refreshWallLearned() {
        val engine = llmEngine
        lifecycleScope.launch(Dispatchers.IO) {
            val why = engine.refreshLearned() ?: return@launch
            withContext(Dispatchers.Main) {
                Toast.makeText(this@MainActivity, why, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Когда владелец писал последним — на диске, см. ConversationTimes. */
    private val conversationTimes by lazy { ConversationTimes(applicationContext) }

    /** Строка пружины любопытства — всегда, см. [curiosity]. */
    private fun curiosityLine(): String {
        val pickup = curiosityPickupFailure?.let { " · подхват не проверен — $it" } ?: ""
        curiosityFailure?.let { return "Любопытство: не прочиталось — $it$pickup" }
        val result = curiosity ?: return "Любопытство: ещё не прочитано$pickup"
        return CuriosityPressure.meter(result, curiosityPickedThisTurn, curiosityAnsweredThisTurn) + pickup
    }

    /** Строка выхода «спросить» — всегда, см. [curiosityAskLine]. */
    private fun curiosityAskMeter(): String {
        val line = curiosityAskLine ?: "Спросить: на этом ходе ещё не решалось"
        return line + (curiosityAskFailure?.let { " · отметка «спрошен» не записана — $it" } ?: "")
    }

    /**
     * Перечитать давление. Сбой чтения не срывает ход: строка называет его, а
     * прежнее число не показывается — его свежесть уже неизвестна.
     */
    private suspend fun refreshCuriosity() {
        runCatching { curiosityGauge.read() }
            .onSuccess { curiosity = it; curiosityFailure = null }
            .onFailure { curiosity = null; curiosityFailure = it.javaClass.simpleName }
    }

    private val judgeUi by lazy {
        JudgeUi(this, judgeLauncher, colorRecordsLink, lifecycleScope,
            unlocked = { boardVisible && presenceLock.isUnlocked }) { id ->
            (mediator.reject(id, RejectPath.DISPUTE) == RejectOutcome.DONE)
                .also { refreshWallLearned() }
        }
    }

    /**
     * Чем судим — в части модели. Ссылка на файл, а не подпись на экране:
     * подпись человек видит, а различать судей надо по тому, что загружено.
     */
    private fun modelIdentity(): String =
        prefs.getString(KEY_LAST_MODEL_URI, null) ?: "модель неизвестна"

    /**
     * Подложка блока одной записи в очереди. Очень светлая намеренно: она
     * делит список на блоки, а не красит их. Цвет здесь ничего не означает —
     * все записи в очереди равны, и подложка у всех одна.
     */
    private val colorRecordBlock = Color.parseColor("#EDF3F4")

    /**
     * Черта между текстом записи и её служебными строками. Темнее подложки,
     * но заметно светлее текста: она делит блок, а не спорит с содержимым.
     */
    private val colorRecordRule = Color.parseColor("#9BB0B5")

    /**
     * Заливка под словом, за которое зацепилось правило противоречия.
     *
     * ФОН, А НЕ ЦВЕТ БУКВ, и это не вкусовое. В приложении цвет букв означает
     * КАНАЛ: бирюзовый — действие, фиолетовый — речь агента, красный —
     * аварийный стоп. Признак спора ни о чём таком не говорит, он говорит
     * «вот здесь», то есть указывает место. Место красится фоном, канал —
     * буквами, и тогда набор канальных цветов остаётся закрытым.
     *
     * Светлая заливка ещё и единственная, что здесь читается: тёмный текст
     * `#123540` остаётся на месте, а жёлтым по белому написать нельзя.
     */
    private val colorDisputeMark = Color.parseColor("#FCE8B8")

    /**
     * Толщина черты в пикселях — один dp, а не один пиксель.
     *
     * Пиксель на плотном экране даёт волосок, который на глаз неотличим от
     * края строки: черта была, а разделения видно не было.
     */
    private val ruleThickness: Float
        get() = resources.displayMetrics.density.coerceAtLeast(1f)

    /**
     * Лента в том виде, в каком её читает человек.
     *
     * Показывается ВОПРОС, а не реплика целиком: записи памяти уходят в
     * модель, но читать разговор вперемешку с цитатами, которых человек
     * не писал, невозможно. Разделение держится тем, что оба текста лежат
     * в одном ходе, см. [ConversationJournal.Turn].
     *
     * С 28.08.2026 записи всё же видны — но отдельной строкой и свёрнуто.
     * Это не отмена прежнего решения, а другой читатель: в реплику они по
     * прежнему не возвращаются, разговор остаётся разговором, а рядом
     * стоит признак того, на чём ответ стоял. Повод — за час живого
     * разговора настоящее воспоминание и выдумка четырежды оказались
     * неотличимы на глаз.
     *
     * Подписи, а не цвет: поле результата — обычный текст, и раскрасить
     * в нём куски по-разному стоило бы отдельной работы со стилями. Цвет
     * речи агента в приложении уже занят и означает канал целиком, а не
     * отдельную реплику.
     */
    private fun renderJournal(pendingQuestion: String? = null): CharSequence {
        turnOffsets.clear()
        val out = SpannableStringBuilder()
        // Отступ у строк записей держит тот же спан, что на экране очереди и в
        // показе памяти, а не пробелы в тексте. Пробелы отодвигают только первую
        // строку: перенесённая цитата возвращалась к левому краю и читалась как
        // начало новой. Ширина меряется по шрифту панели там же, где и везде.
        val recordRanges = mutableListOf<Pair<Int, Int>>()
        val recordColumn = labelColumn(2)

        // Строка записей стоит МЕЖДУ вопросом и ответом — в том порядке, в
        // каком всё и произошло: человек спросил, отбор подложил записи,
        // модель ответила. Под ответом она читалась бы как его часть.
        fun addRecordsBlock(index: Int, turn: ConversationJournal.Turn) {
            if (turn.records.isEmpty()) {
                // Говорится прямо, а не пропускается. Пустой отбор — это и
                // есть главный признак того, что ответ ни на чём не стоял;
                // молчание в этом месте читалось бы как "всё в порядке".
                out.append("\n[записей нет]")
                return
            }
            // Строки сна есть только у старых ходов (новые их не несут, см.
            // DreamRecall): там они лежат одним списком с записями, но
            // считаются отдельно — «записей 3» не должно значить «2 записи и сон».
            val (dreamUses, recordUses) = turn.records.partition { DreamRecall.isDreamLine(it.text) }
            val fresh = recordUses.count { it.firstSeenTurn == index }
            val expanded = index in expandedTurns
            // Считаются строки сна: сны с одной записью ответа ложатся одной
            // строкой, и сколько их в ней, говорит прибор хода.
            val dreamsTail = if (dreamUses.isEmpty()) "" else ", строк сна ${dreamUses.size}"
            out.append("\n[записей ${recordUses.size}, новых $fresh$dreamsTail] ")
            val start = out.length
            out.append(if (expanded) "скрыть" else "показать")
            out.setSpan(
                object : ClickableSpan() {
                    override fun onClick(widget: View) = toggleTurnRecords(index)
                    override fun updateDrawState(ds: TextPaint) {
                        ds.color = colorRecordsLink
                        ds.isUnderlineText = false
                    }
                },
                start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            if (!expanded) return
            for (use in turn.records) {
                // "снова, с хода N": запись подана и на этом ходе, но
                // засчитана на том, где подана впервые (см.
                // ConversationJournal.RecordUse.firstSeenTurn).
                val origin =
                    if (use.firstSeenTurn == index) "новая"
                    else "снова, с хода ${use.firstSeenTurn + 1}"
                out.append("\n")
                val lineStart = out.length
                out.append("• ").append(origin).append(": ").append(use.text)
                // «Кто → о ком» (Coordinates.mark) — после текста записи.
                use.mark?.let { out.append("  [").append(it).append("]") }
                recordRanges += lineStart to out.length
            }
        }

        fun addTurn(
            question: String, answer: String?, turn: ConversationJournal.Turn?, index: Int,
            sourceUrls: List<String> = emptyList(), row: ConversationJournal.ScreenTurn? = null,
        ) {
            if (out.isNotEmpty()) out.append("\n\n")
            turnOffsets += out.length
            // Пустой вопрос — ход, начатый агентом (AgentService, «пишет
            // первым»): владелец ничего не писал, и показывать от его имени
            // нечего. Служебная строка, ушедшая модели вместо реплики, на
            // экран не выводится, как и записи в обычной реплике; строки
            // записей у такого хода тоже нет — отбора не было.
            // Строки о себе и о сне (Turn.selfNote, Turn.dreamNote) уходят
            // модели отдельными сообщениями перед репликой, но в ленту не
            // выводятся: это служебные строки, собранные кодом, и в разговоре
            // они забивали его. Цена решения: их текста на экране не видно
            // нигде, от рассказа о сне остаётся только счёт в строке «Сон в
            // зеркале». Ответ, опирающийся на них, по ленте не проверить.
            if (question.isNotEmpty()) {
                out.append("Вы: ").append(question)
                if (turn != null) addRecordsBlock(index, turn)
                out.append("\n\n")
            }
            out.append("Агент: ")
            if (answer != null) {
                val preview = row?.preview
                if (row != null && preview != null) {
                    val expanded = expandedResults.isOpen(row)
                    out.append(preview).append("\n")
                    val linkStart = out.length
                    out.append(if (expanded) "Скрыть" else "Показать")
                    out.setSpan(
                        object : ClickableSpan() {
                            override fun onClick(widget: View) {
                                // Не стираем дописываемый ответ. Для чтения отчёта модель не нужна.
                                if (!presenceLock.isUnlocked || turns.busy.value || !feedShowsConversation()) return
                                if (expandedResults.toggle(row, journal.screenTurns.value)) {
                                    binding.textResults.text = renderJournal()
                                }
                            }
                            override fun updateDrawState(ds: TextPaint) {
                                ds.color = colorRecordsLink
                                ds.isUnderlineText = false
                            }
                        },
                        linkStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    if (!expanded) return
                    out.append("\n\n")
                }
                val start = out.length
                out.append(answer)
                if (sourceUrls.isNotEmpty()) {
                    var lineStart = start
                    for (line in answer.lineSequence()) {
                        resultSource(line, sourceUrls)?.let { url ->
                            val end = lineStart + line.length
                            out.setSpan(URLSpan(url), end - url.length, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        lineStart += line.length
                        if (out.getOrNull(lineStart) == '\r') lineStart++
                        if (out.getOrNull(lineStart) == '\n') lineStart++
                    }
                }
            }
        }

        // Скрытые ходы (ConversationJournal.Hidden) встают на своё место среди
        // ходов ленты: вопрос и заглушка, без строки записей — записи этого
        // хода модели не ушли. Скрытый ход агента (пустой вопрос) не выводится:
        // заглушка без вопроса ничего бы не значила.
        // Вопрос о личном обещании начинается со слов агента, у него нет реплики владельца.
        val screenRows = journal.screenTurns.value
        expandedResults.retain(screenRows)
        val screenByPlace = screenRows.filter {
            it.visible
        }.groupBy { it.afterTurn }
        fun addScreenTurns(afterTurn: Int) {
            screenByPlace[afterTurn]?.forEach { row ->
                when (row) {
                    is ConversationJournal.Hidden -> addTurn(row.question, com.uroboros.llm.ReplyLanguage.stub(row.question), null, -1)
                    is ConversationJournal.Web -> addTurn(row.question, row.answer, null, -1, row.sourceUrls, row)
                    is ConversationJournal.DocumentReply -> addTurn(row.question, row.answer, null, -1, row = row)
                }
            }
        }
        journal.history().forEachIndexed { index, turn ->
            addScreenTurns(index)
            addTurn(ChatDocuments.chatLabel(turn.question, ChatDocuments.attachmentName(turn.userContent)), turn.agentContent, turn, index)
        }
        addScreenTurns(journal.turnCount)
        // У начатого хода записей ещё нет: они помечаются уложенными только
        // после того, как ответ получен.
        if (pendingQuestion != null) addTurn(pendingQuestion, null, null, -1)
        // Слух с экрана (кнопка-микрофон, docs/audio.md п.8): показание
        // прибора у ленты, не ход — в модель и память не идёт. Стоит до
        // следующего вопроса владельца.
        screenHeardLine?.let { out.append("\n\n").append(it) }
        // Подложки и черты у ленты нет намеренно: она не список записей, а
        // разговор, и блоки в ней держит пустая строка между ходами.
        applyRecordSpans(out, emptyList(), emptyList(), recordRanges, recordColumn)
        lastJournalText = out.toString()
        return out
    }

    /**
     * Текст последней собранной ленты — чтобы отличать разговор от всего
     * прочего, что выводится на то же место (показ памяти, отчёты, лог).
     * Поле результата одно, и отдельного признака «что сейчас на экране» у
     * него нет; сверка по тексту заменяет его, не требуя помечать каждое из
     * мест, где поле перезаписывается.
     */
    private var lastJournalText = ""

    /**
     * Разговор ли сейчас на экране.
     *
     * Сверка по началу, а не по равенству: во время генерации ответ
     * дописывается в поле по токену поверх ленты, и сообщения об ошибке
     * тоже дописываются к ней. Такой экран — всё ещё разговор, и уводить с
     * него «назад» нельзя: перерисовка стёрла бы показанную часть ответа
     * (см. toggleTurnRecords).
     *
     * Чего не умеет: при пустой ленте сверять не с чем, и разговором
     * считается только пустое поле.
     */
    private fun feedShowsConversation(): Boolean {
        val shown = binding.textResults.text.toString()
        return if (lastJournalText.isEmpty()) shown.isEmpty() else shown.startsWith(lastJournalText)
    }

    /** Вернуть на место ленты разговор — из показа памяти, отчёта или лога. */
    private fun backToConversation() {
        binding.textResults.text = renderJournal()
        binding.scrollResults.post { binding.scrollResults.fullScroll(View.FOCUS_DOWN) }
        renderTurnNavVisibility()
    }

    /**
     * Системная «назад»: из показа памяти, очереди, отчёта или лога — обратно
     * в разговор. Когда на экране разговор, «назад» ведёт себя как обычно.
     *
     * Кнопка «Показать» при этом не меняется и всегда открывает показ
     * заново: так его можно обновить одним нажатием, например после нового
     * запроса в поле ввода.
     */
    private val backToConversationCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = backToConversation()
    }

    /** Включить «назад» в разговор, только когда на месте ленты не разговор. */
    private fun syncBackToConversation() {
        backToConversationCallback.isEnabled = !feedShowsConversation()
    }

    // ------------------------------------------------------------------ слух с экрана

    /** Нажатие кнопки-микрофона: идёт запись — остановить и услышать, нет — начать. */
    private fun micTapped() {
        // Идущая речь агента перебивается этим же нажатием: жест один —
        // «замолчи, хочу сказать», каким бы ни было состояние слуха.
        if (AgentVoice.speaking) AgentVoice.stop("нажатие")
        if (MicRecorder.isRecording) stopScreenHearing() else startScreenHearing()
    }

    /** Начать запись: разрешение микрофона спрашивает экран, отказ механизма — тостом с причиной. */
    private fun startScreenHearing() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askMicPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        MicRecorder.begin(this)?.let {
            Toast.makeText(this, it, Toast.LENGTH_LONG).show()
            return
        }
        binding.buttonMic.setImageResource(R.drawable.ic_stop_record)
        Toast.makeText(this, "Слушаю экран — нажмите ещё раз, чтобы услышать", Toast.LENGTH_SHORT).show()
    }

    /**
     * Остановить запись: прибор услышит PCM, вердикт — и при «речь» слова
     * записи — строкой в ленту приложения. Распознаватель общий с голосовыми врат.
     * Распознавание долго — строка
     * приезжает, когда слова дочитаны, не сразу.
     */
    private fun stopScreenHearing() {
        binding.buttonMic.setImageResource(R.drawable.ic_mic)
        lifecycleScope.launch(Dispatchers.Default) {
            val heard = MicRecorder.end()
            // Корпус шумных записей (PR #254, F5): настройка «wav: вкл» в
            // mikrofon.txt сохраняет запись в папку моделей файлом
            // «zapis-…wav»; сбой молчит — запись и строка не роняются.
            if (MicRecorder.lastTuning.wav) {
                heard?.let { MicWav.save(this@MainActivity, it.first) }
            }
            val read = heard?.let {
                MicLine.read(
                    it.first, it.second,
                    SpeechOnPhone.asr(this@MainActivity),
                    MicRecorder.lastTuning,
                )
            }
            withContext(Dispatchers.Main) {
                read?.let(::handleMicRead)
            }
        }
    }

    /** Реплика идёт через тот же обработчик отправки, что и набранный текст. */
    private fun handleMicRead(read: MicLine.Read) {
        when (val decision = MicTurn.of(read.metered, read.words, AgentVoice.hasHeadphones(this), read.opinion)) {
            is MicTurn.Read.Turn -> {
                val existing = binding.editTextInput.text.toString().trimEnd()
                val text = if (existing.isBlank()) decision.text else "$existing\n${decision.text}"
                binding.editTextInput.setText(text)
                binding.buttonSend.performClick()
            }
            is MicTurn.Read.NotTurn -> {
                screenHeardLine = "${read.line} · не реплика: ${decision.why}"
                backToConversation()
            }
        }
    }

    // ------------------------------------------------------------------ голос агента

    /** Слово-ссылка строки голоса — вычисляется из самой строки, как у склейки. */
    private fun voiceLinkWord(voiceMeter: String): String = voiceMeter.substringAfterLast(" — ")

    /**
     * Скачать модель голоса (73 МБ, filesDir — VoiceStore). Прогресс —
     * тостом начала и конца: «Подробно» перерисовывается не само, а по
     * действию. Скачивание переживёт экран — файлы ложатся в filesDir
     * полностью или никак.
     */
    private fun downloadVoiceModel() {
        Toast.makeText(this, "Качаю голос — ${VoiceStore.totalBytes() / 1_000_000} МБ", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val why = withContext(Dispatchers.IO) {
                val result = VoiceStore.download(applicationContext)
                // Стена узнаёт о голосе сразу по готовности, не со следующего
                // вопроса: строка сборки — правда «сейчас».
                runCatching { llmEngine.refreshBuildLines() }
                result
            }
            Toast.makeText(
                this@MainActivity,
                if (why == null) "Голос скачан — говорит руслан" else "Голос не скачался: $why",
                Toast.LENGTH_LONG,
            ).show()
            renderMetricsPanel()
        }
    }

    /** Короткое нажатие по-прежнему управляет записью. */
    private fun chooseSpeech() {
        if (!presenceLock.isUnlocked || MicRecorder.isRecording) return
        if (SpeechOnPhone.busy()) {
            Toast.makeText(this, "Подготовка TinyASR ещё идёт", Toast.LENGTH_SHORT).show()
            return
        }
        val modes = SpeechMode.entries
        val current = SpeechOnPhone.current(this)
        AlertDialog.Builder(this)
            .setTitle("Распознавание речи")
            .setSingleChoiceItems(modes.map { it.label }.toTypedArray(), modes.indexOf(current)) { dialog, index ->
                dialog.dismiss()
                val choice = modes[index]
                if (choice.language == null || SpeechOnPhone.installed(this)) {
                    selectSpeech(choice, download = false)
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("Скачать TinyASR и включить?")
                        .setMessage(
                            "Модель и детектор речи с GitHub займут 35,3 МБ при загрузке и 40,5 МБ на телефоне. " +
                                "Один комплект для трёх языков. Выбранный язык действует и для Telegram.\n\n" +
                                "Речь распознаётся на телефоне. TinyASR · GPL-3.0.",
                        )
                        .setPositiveButton("Скачать") { _, _ -> selectSpeech(choice, download = true) }
                        .setNegativeButton("Отмена", null)
                        .show()
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun selectSpeech(choice: SpeechMode, download: Boolean) {
        if (!presenceLock.isUnlocked || MicRecorder.isRecording) return
        if (download) Toast.makeText(this, "Загружаю TinyASR…", Toast.LENGTH_SHORT).show()
        val app = applicationContext
        lifecycleScope.launch {
            val why = withContext(Dispatchers.IO) { SpeechOnPhone.select(app, choice, download) }
            val message = if (why == null) "Выбрано — ${choice.label}" else "Оставил прежний выбор. $why"
            Toast.makeText(app, message, Toast.LENGTH_LONG).show()
            renderMetricsPanel()
        }
    }

    /**
     * Скачать модель слов (WhisperStore, filesDir): по кнопке владельца, как голос.
     * Тост начала и конца; слух включается сам, когда придёт следующее голосовое.
     */
    private fun downloadWhisperModel() {
        Toast.makeText(this, "Качаю модель слов — ${WhisperStore.totalBytes() / 1_000_000} МБ", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val why = withContext(Dispatchers.IO) { WhisperStore.download(applicationContext) }
            Toast.makeText(
                this@MainActivity,
                if (why == null) "Модель слов скачана — слух включится с ближайшим голосовым" else "Модель слов не скачалась: $why",
                Toast.LENGTH_LONG,
            ).show()
            renderMetricsPanel()
        }
    }

    /**
     * Пересчитать строку сборки после смены голоса: «Я умею отвечать голосом:
     * в приложении мои ответы звучат вслух» стоит в стене, только пока это
     * правда (BuildSelfDescription).
     */
    private fun refreshWallAfterVoiceChange() {
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { llmEngine.refreshBuildLines() }
        }
    }

    /**
     * Развернуть или свернуть записи одного хода.
     *
     * Во время генерации ничего не делает. Причина: токены дописываются
     * прямо в поле по одному, и в нём в этот момент лежит текст, которого
     * в ленте ещё нет. Перерисовка стёрла бы уже показанную часть ответа —
     * молча, и человек решил бы, что генерация сорвалась.
     */
    private fun toggleTurnRecords(index: Int) {
        if (!binding.buttonSend.isEnabled) return
        if (!expandedTurns.remove(index)) expandedTurns += index
        binding.textResults.text = renderJournal()
    }

    /**
     * Очередь карантина в том виде, в каком её разбирает человек.
     *
     * ОТДЕЛЬНЫЙ ЭКРАН, А НЕ ЧАСТЬ ПОКАЗА ПАМЯТИ, и слить их нельзя. Все три
     * запроса пути чтения начинаются с `reviewPending = 0`: для отбора спорной
     * записи не существует. Показать её в том же списке значило бы сделать
     * невидимым главное — что запись СКРЫТА, а не просто лежит последней.
     *
     * ЧЕГО ЭТОТ РАЗБОР НЕ УМЕЕТ, и это важнее того, что умеет. В очередь
     * ведут два разных пути, и по базе они неразличимы: запись либо разошлась
     * с другой записью того же тега, либо проверка над ней не состоялась
     * вовсе — сбой проверки прячет запись, а не пропускает (полное объяснение
     * в HourglassMemory.saveEvent). Отсюда следствие для того, кто смотрит на
     * экран: растущая очередь означает либо всплеск споров, либо мёртвую
     * проверку. ИЗ ЭТОГО СПИСКА различить их нечем — различает счёт входов,
     * он печатается отдельным отчётом на показе памяти (см. ReviewWitness).
     *
     * Он не показывает и того, С ЧЕМ запись спорила. Причина постановки бита вычисляется в
     * RiskTrigger.evaluate и никуда не сохраняется: id противника и список
     * причин уходят в лог и пропадают. Человек решает по одной половине спора,
     * и знать об этом он должен, поэтому сказано прямо на экране, а не только
     * здесь. Хранение причины сознательно не заводилось: очередь до сих пор
     * пополнялась единицами записей, и городить под это колонку в схеме — та
     * же трата, что и её отсутствие под наблюдавшуюся надобность.
     *
     * Пустая очередь и сломанный показ обязаны выглядеть по-разному: пустая
     * говорит о себе словами. Молчащий прибор неотличим от прибора, которого
     * нет.
     *
     * ЧТО ОБЪЯСНЯЕТСЯ НЕ ЗДЕСЬ. Необратимость приёма и сегодняшний результат
     * сверки печатает [showAcceptRecordDialog]. Дописывать их сюда не надо,
     * сколько бы ни казалось, что список без них непонятен: это объяснение
     * действия, и место ему там, где действие начинается.
     *
     * Потолок [PENDING_REVIEW_LIMIT] — объявленная граница, а не догадка о
     * поведении: длинный список на телефоне не разбирается, а перерисовка
     * после каждого приёма стоит тем дороже, чем он длиннее. Остаток назван
     * числом, иначе обрезка была бы неотличима от конца очереди.
     */
    private suspend fun renderPendingReview(pending: List<Sticker>): CharSequence {
        val out = SpannableStringBuilder("ОЧЕРЕДЬ НА ПРОВЕРКЕ")
        if (pending.isEmpty()) {
            out.append("\n\nВ очереди пусто: записей, ждущих решения, нет.")
            appendRejected(out)
            return out
        }
        // Отчёты о спорах собираются ДО сборки текста, а не по ходу цикла.
        // Причина одна: строка связности стоит в шапке, а считается по тем же
        // отчётам, что печатаются ниже у каждой записи. Запросов от этого не
        // прибавилось — на каждую показанную запись он по-прежнему один.
        val shown = pending.take(PENDING_REVIEW_LIMIT)
        val reports = shown.map { mediator.disputesOf(it) }
        // Дела собираются из тех же отчётов — нового обращения к базе
        // группировка не стоит. Что она умеет и чего нет, сказано в KDoc
        // clusterDisputes; повторять здесь незачем, две копии разойдутся.
        val clusters = clusterDisputes(shown, reports)
        // Отчёт ищется по номеру записи, а не по месту в списке: порядок
        // задают дела, и совпадение с порядком shown больше не гарантировано.
        val reportById = shown.indices.associate { shown[it].id to reports[it] }
        out.append("\n\n").append(clusterLine(reports, clusters))
        // ЧЕГО ЗДЕСЬ НЕТ НАМЕРЕННО. Что приём необратим и что при нажатии
        // запись сверяется заново, здесь НЕ говорится: то и другое печатает
        // showAcceptRecordDialog в момент действия. Две копии одного
        // объяснения со временем расходятся, и не видно, какая врёт; эти уже
        // разошлись — в диалоге было сказано про устаревшего противника, а
        // здесь нет. Предупреждение о необратимом действии нужно тому, кто
        // это действие начал, а не всякому, кто открыл список.
        //
        // Остальное сокращено до двух абзацев по другому доводу: текст читают
        // один раз, а список разбирают. Прежние шесть абзацев занимали экран
        // телефона с половиной ДО первой записи.
        out.append("\n\n")
        val helpStart = out.length
        out.append(if (pendingHelpExpanded) "скрыть" else "чего в этом списке не видно")
        out.setSpan(
            object : ClickableSpan() {
                override fun onClick(widget: View) = togglePendingHelp()
                override fun updateDrawState(ds: TextPaint) {
                    ds.color = colorRecordsLink
                    ds.isUnderlineText = false
                }
            },
            helpStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        if (pendingHelpExpanded) {
            out.append("\n\nПочему запись здесь — не записано нигде: причина ")
            out.append("постановки не сохраняется. Сюда ведут два пути, спор и ")
            out.append("сбой самой проверки, и в этом списке они неразличимы.")
            // Пояснение к строке связности из шапки. Стоит здесь, а не у
            // самой строки: показание видно всегда, проза к нему — под катом.
            out.append("\n\nсвязность — сколько записей ЭТОГО списка спорят ")
            out.append("с другой скрытой записью. Она отвечает на вопрос, одно ")
            out.append("это дело, разложенное на несколько записей, или разные ")
            out.append("дела. Видимая сторона спора в счёт не входит: бит ")
            out.append("поднимается только пришедшей позже, и запись, с которой ")
            out.append("всё началось, в очереди не лежит.")
            out.append("\n\nдело — записи, связанные спорами через общего ")
            out.append("противника. Видимая сторона в дело входит, в связность ")
            out.append("нет, поэтому числа рядом расходятся законно. Дело ")
            out.append("собрано по показанной части списка: что осталось за ")
            out.append("потолком, названо в его шапке числом.")
            // Подписи к трём полям строки записи, в том же порядке, в каком
            // поля идут ниже. Строчные названия полей — не небрежность: они
            // повторяют то, как поле подписано в самой строке.
            out.append("\n\nжёлтым закрашено то, за что зацепилось правило: ")
            out.append("отрицание с одной стороны или разошедшееся число. В ")
            out.append("тексте самой записи это объединение по всем её ")
            out.append("противникам — какие слова участвовали хоть в одном ")
            out.append("споре, а не с кем именно. С кем именно — в строках ")
            out.append("ниже, и там закрашено уже по паре. Незакрашенное не ")
            out.append("значит, что там не спорят: пересказ другими словами ")
            out.append("правило не берёт вовсе.")
            out.append("\n\nтег — пул, с которым сверяли: только горячие ")
            out.append("записи того же тега. время — когда запись создана. ")
            out.append("последняя строка — с кем запись спорит СЕЙЧАС; ")
            out.append("прячется всегда пришедшая позже, потому что проверка ")
            out.append("стоит на входе.")
        }
        // Границы блоков собираются здесь, а подложка навешивается после
        // цикла: абзацный спан требует границы абзаца с обеих сторон, а
        // перевод строки за последней строкой блока пишется только тогда,
        // когда начинается следующий блок.
        val blockRanges = mutableListOf<Pair<Int, Int>>()
        // Абзацы служебных строк: у них будет висячий отступ, у первого из
        // них — ещё и черта. Тем же способом и по той же причине, что и
        // подложка: границы копятся, спаны навешиваются после сборки.
        val disputeRanges = mutableListOf<Pair<Int, Int>>()
        val ruleRanges = mutableListOf<Pair<Int, Int>>()
        // Ширина колонки НЕ назначена числом, а измерена по шрифту самой
        // панели: столько, сколько занимает самая длинная подпись с отбивкой.
        // Тогда её не надо не забыть подкрутить при смене шрифта или его
        // размера. Область: перенесённые строки встают под значение при любом
        // шрифте, а вот САМА колонка держится на том, что шрифт панели
        // моноширинный (задано в разметке). Сменят шрифт — подписи разъедутся
        // по первой строке, и это видно глазом сразу.
        val disputeLabel = "спорит".length + 2
        val disputeColumn = labelColumn(disputeLabel)
        for (cluster in clusters) {
            // ШАПКА ТОЛЬКО У ДЕЛА ИЗ НЕСКОЛЬКИХ ЗАПИСЕЙ. У пары всё, что она
            // сказала бы, уже стоит в строках самой записи: с кем спорит и
            // сколько сторон. Лишняя строка на каждую запись — ровно то, от
            // чего этот экран чистили.
            if (cluster.queueMembers.size > 1) {
                out.append("\n\n")
                val caseStart = out.length
                out.append("дело: записей ${cluster.queueMembers.size}")
                out.append(" · видимых сторон ${cluster.visibleOpponents.size}")
                // Неполнота дела называется числом, а не молчанием: человек,
                // убравший видимые стороны, иначе уйдёт уверенным, что по
                // этому предмету в выдаче не осталось ничего.
                if (cluster.failedMembers > 0) {
                    out.append(" · проверка не состоялась у ${cluster.failedMembers}")
                }
                if (cluster.hiddenOutsideList > 0) {
                    out.append(" · за потолком списка ещё ${cluster.hiddenOutsideList}")
                }
                if (cluster.visibleOpponents.isNotEmpty()) {
                    out.append("\n")
                    val caseHideStart = out.length
                    out.append("убрать видимые стороны (${cluster.visibleOpponents.size})")
                    out.setSpan(
                        object : ClickableSpan() {
                            // Признаки сюда НЕ передаются: противники собраны
                            // из отчётов нескольких записей, и какая из них с
                            // кем спорит — в этом списке не сказано. Почему
                            // это запрет, а не недоделка — в KDoc диалога.
                            override fun onClick(widget: View) = showHideOpponentsDialog(
                                cluster.visibleOpponents,
                                "Записи этого дела спорят с тем, что СЕЙЧАС видно в памяти:",
                            )
                            override fun updateDrawState(ds: TextPaint) {
                                ds.color = colorRecordsLink
                                ds.isUnderlineText = false
                            }
                        },
                        caseHideStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
                ruleRanges += caseStart to out.length
            }
            for (sticker in cluster.queueMembers) {
                val report = reportById.getValue(sticker.id)
                out.append("\n\n")
                val blockStart = out.length
                // Маркера "•" здесь больше нет: границу между записями держит
                // подложка, и две границы подряд — это одна лишняя. Пометка
                // источника осталась, она не оформление: без неё не видно, чьё
                // это утверждение.
                out.append(ProvenanceLabels.forScreen(sticker.source)).append(" ")
                val contentStart = out.length
                out.append(sticker.content)
                val ownWords = recordSideWords(report)
                val ownPainted = highlightWords(out, contentStart, out.length, ownWords)
                out.append(missingMarkNote(ownWords, ownPainted))
                // ЦИТАТА ПРОТИВНИКА СТОИТ ВПЛОТНУЮ К ТЕКСТУ ЗАПИСИ, и порядок
                // здесь несущий, а не оформительский. Спорящие фразы читаются
                // сличением, а сличать можно только соседнее: служебная строка
                // между ними разводила две половины спора на разные концы
                // блока. Слой, тег и время отвечают на другой вопрос — «что это
                // за запись», а не «в чём спор», — и ждут внизу.
                //
                // Рядом их ставит порядок, а не колонки: панель узкая, и две
                // колонки дали бы по двадцать знаков на сторону, то есть рваный
                // текст против рваного.
                for (line in disputeLines(report)) {
                    out.append("\n")
                    val lineStart = out.length
                    out.append(line.label.padEnd(disputeLabel))
                    val valueStart = out.length
                    out.append(line.value)
                    val painted = highlightWords(out, valueStart, out.length, line.marked)
                    out.append(line.tail)
                    out.append(missingMarkNote(line.marked, painted))
                    disputeRanges += lineStart to out.length
                }
                out.append("\n")
                val serviceStart = out.length
                out.append("[").append(sticker.layer).append("] тег: ")
                out.append(sticker.tag).append(" · ").append(fmtMoment(sticker.createdAt))
                // Строка, предложенная агентом, — на чём стоит (см. SelfLine.originLine).
                // Экран, а не прибор очереди, отличает её от записи по спору.
                runCatching { unpromptedLeaderGauge.originLine(sticker) }
                    .getOrElse { "предложил агент · основание не прочиталось — ${it.javaClass.simpleName}" }
                    ?.let { out.append("\n").append(it) }
                // Черта ложится по верху служебной строки: она отделяет спор от
                // паспорта записи и заодно служит признаком того, что абзацные
                // спаны применились.
                ruleRanges += serviceStart to out.length
                // Действие стоит СВОЕЙ строкой, а не в хвосте строки слоя. В одной
                // строке с меткой оно читается как ещё одна подпись записи: цвет
                // один это не вытягивает, потому что метка и ссылка оказываются в
                // одном ритме. Цена промаха здесь мала — случайное нажатие ловит
                // диалог подтверждения, — но список для того и строится, чтобы по
                // нему можно было водить глазом, не разбирая, где текст, а где
                // кнопка.
                //
                // В ЛЕНТЕ (renderJournal) тот же приём оставлен как есть: там
                // "показать" стоит в хвосте строки записей, и спутать его не с
                // чем — вся строка служебная, текста самой записи рядом нет.
                // Расхождение намеренное, а не недоделанная правка.
                out.append("\n")
                val start = out.length
                out.append("принять")
                out.setSpan(
                    object : ClickableSpan() {
                        override fun onClick(widget: View) = showAcceptRecordDialog(sticker)
                        override fun updateDrawState(ds: TextPaint) {
                            ds.color = colorRecordsLink
                            ds.isUnderlineText = false
                        }
                    },
                    start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                // Второй рычаг встал на ту же строку действия, а не на свою:
                // экран от него не растёт ни на строку, и место здесь уже
                // объявлено местом действия.
                //
                // ТРОГАЕТ ТОЛЬКО СТОРОНЫ ЭТОЙ ЗАПИСИ — те самые, что названы в
                // её строке спора выше. Расширить его на всё дело нельзя:
                // человек нажал бы здесь и убрал запись, названную в чужом
                // блоке ниже, которую он не читал. Действие над делом целиком
                // живёт в шапке дела, где перечислено, что именно уйдёт.
                if (report.visible.isNotEmpty()) {
                    out.append(" · ")
                    val hideStart = out.length
                    out.append(
                        if (report.visible.size == 1) "убрать вторую сторону"
                        else "убрать видимые стороны (${report.visible.size})"
                    )
                    out.setSpan(
                        object : ClickableSpan() {
                            override fun onClick(widget: View) = showHideOpponentsDialog(
                                report.visible,
                                "Запись из очереди спорит с тем, что СЕЙЧАС видно в памяти:",
                                report.marks,
                            )
                            override fun updateDrawState(ds: TextPaint) {
                                ds.color = colorRecordsLink
                                ds.isUnderlineText = false
                            }
                        },
                        hideStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
                blockRanges += blockStart to out.length
            }
        }
        // Конец абзаца — до перевода строки включительно, иначе спан кончался
        // бы в середине абзаца и Android выбросил бы его целиком, молча.
        applyRecordSpans(out, blockRanges, ruleRanges, disputeRanges, disputeColumn)
        if (pending.size > shown.size) {
            out.append("\n\nПоказаны первые ${shown.size} из ${pending.size}. ")
            out.append("Остальные появятся здесь, когда эти будут разобраны.")
        }
        appendRejected(out)
        return out
    }

    /**
     * Отвергнутые записи под очередью — текстом, без действий.
     *
     * Список нужен, чтобы ошибку отвержения было чем заметить: отвергнутая
     * запись в ответы не попадает, и без этого списка она исчезла бы из виду
     * совсем. Действий у строк нет: вернуть отвергнутую нажатием нельзя, почему
     * — в KDoc HourglassMemory.reject.
     *
     * Пусто — раздела нет вовсе: число отвергнутых всегда стоит на канарейке, в
     * том числе ноль, так что отсутствие раздела с «сломалось» не спутать.
     */
    private suspend fun appendRejected(out: SpannableStringBuilder) {
        val rejected = mediator.getRejected()
        if (rejected.isEmpty()) return
        out.append("\n\nОТВЕРГНУТЫ: ${rejected.size}")
        for (sticker in rejected.take(PENDING_REVIEW_LIMIT)) {
            val preview = sticker.content.take(DROP_PREVIEW_CHARS).replace("\n", " ")
            val tail = if (sticker.content.length > DROP_PREVIEW_CHARS) "…" else ""
            out.append("\n№${sticker.id} «$preview$tail»")
            sticker.rejectedAt?.let { out.append(" · ").append(fmtMoment(it)) }
            out.append(" · ").append(rejectPathLabel(sticker.rejectedVia))
        }
        if (rejected.size > PENDING_REVIEW_LIMIT) {
            out.append("\n… и ещё ${rejected.size - PENDING_REVIEW_LIMIT}")
        }
    }

    /**
     * Строка связности: сколько записей очереди спорят с другой записью
     * очереди.
     *
     * ЗАЧЕМ. Число «На проверке: N» не отличает N разных дел от ОДНОГО дела,
     * разложенного на N записей. Близкие утверждения об одном предмете
     * попадают в память по нескольку штук, и проверка стоит на входе: первая
     * остаётся видимой, каждая следующая уходит в очередь. Человек разбирает
     * их поштучно, и что это одно дело, с экрана не видно — родня у каждой
     * записи названа своей строкой, но сложить эти строки глазами можно
     * только сличая цитаты.
     *
     * СЧИТАЕТСЯ ДАРОМ. Отчёт о спорах всё равно запрашивается на каждую
     * показанную запись, чтобы напечатать её строку «спорит». Здесь берутся
     * те же самые отчёты; нового обращения к базе строка не стоит.
     *
     * ТРИ ЗНАЧЕНИЯ, А НЕ ДВА. «Ни одна не спорит» и «проверить не удалось» —
     * разные вещи: при сбое запроса отчёт приходит пустым, и молчание такой
     * строки не значит ничего. Записи с несостоявшейся проверкой поэтому
     * считаются отдельно и в связанные не попадают.
     *
     * ЧЕГО ЧИСЛО НЕ ЗНАЧИТ:
     *  - это счёт ЗАПИСЕЙ, а не групп: пять связанных записей могут быть одной
     *    гроздью, а могут быть двумя. Различает их число дел, которое печатается
     *    рядом; считается оно обходом связей в clusterDisputes, из тех же самых
     *    отчётов. Два числа расходятся законно: в связность входят только споры
     *    записей очереди между собой, а в дело — ещё и видимая сторона. Три
     *    записи, спорящие с одной видимой и не спорящие между собой, дают
     *    связность ноль и одно дело;
     *  - видимая сторона спора в счёт не входит никогда. Бит поднимается
     *    только пришедшей позже, поэтому запись, с которой началось, лежит в
     *    памяти, а не в очереди, и группой не считается. Счёт связности всегда
     *    на одну запись меньше, чем сторон у дела;
     *  - связь считается по ПОКАЗАННОЙ части очереди, а противники берутся из
     *    всей горячей памяти того же тега. Запись может спорить со скрытой
     *    записью, до которой список не дошёл из-за потолка
     *    [PENDING_REVIEW_LIMIT]: она попадёт в счёт связанных, а её противник
     *    нет;
     *  - пул горячий и по одному тегу, как и везде на этом пути: остывший
     *    член грозди не найдётся вовсе.
     */
    private fun clusterLine(
        reports: List<HourglassMemory.DisputeReport>,
        clusters: List<DisputeCluster>,
    ): String {
        val total = reports.size
        val failed = reports.count { it.failed }
        val linked = reports.count { !it.failed && it.hidden.isNotEmpty() }
        // Дело из одной записи без единого противника делом не считается:
        // иначе на очереди, где никто ни с кем не спорит, число дел равнялось
        // бы числу записей и не говорило бы ничего.
        val cases = clusters.count { it.queueMembers.size + it.visibleOpponents.size > 1 }
        val casesTail = if (cases > 0) " · дел: $cases" else ""
        val tail = if (failed > 0) " · проверка не состоялась у $failed" else ""
        val head = if (linked == 0) {
            "связность: ни одна из $total не спорит с другой записью очереди"
        } else {
            val verb = if (linked == 1) "спорит" else "спорят"
            "связность: $linked из $total $verb с другой записью очереди"
        }
        return head + casesTail + tail
    }

    /**
     * Черта над первой строкой абзаца, к которому спан привешен.
     *
     * ЗАЧЕМ ЗДЕСЬ НОМЕР НАЧАЛА. Отрисовка зовётся на каждую экранную строку
     * абзаца, и без сравнения черта появилась бы над каждым переносом. Спан
     * знает, где начинается его абзац, и рисует только там.
     *
     * ЧЕРТА — ЭТО ЕЩЁ И ПРИЗНАК, и убирать её как украшение нельзя. Она и
     * висячий отступ ставятся одним способом (абзацным спаном) на одни и те
     * же абзацы. Абзацный спан, поставленный мимо границы абзаца, Android
     * выбрасывает молча — экран тогда выглядит ровно так, как до всей этой
     * правки, и отличить "не применилось" от "не сделано" было бы нечем.
     * Черты нет на экране — значит не применилось ничего.
     */
    private class RecordRuleSpan(
        private val color: Int,
        private val paragraphStart: Int,
        private val thickness: Float,
        /**
         * По центру строки вместо её верха. Нужно, когда черта стоит на
         * ПУСТОМ абзаце-разделителе: воздух тогда получается с обеих сторон,
         * а вплотную к тексту черта тонет в нём. Внутри блока записи
         * наоборот: там строка не пустая, и черта обязана лечь по её верху,
         * иначе перечеркнёт буквы.
         */
        private val centered: Boolean = false
    ) : LineBackgroundSpan {
        override fun drawBackground(
            canvas: Canvas,
            paint: Paint,
            left: Int,
            right: Int,
            top: Int,
            baseline: Int,
            bottom: Int,
            text: CharSequence,
            start: Int,
            end: Int,
            lineNumber: Int
        ) {
            if (start != paragraphStart) return
            val previous = paint.color
            paint.color = color
            val y = if (centered) (top + bottom) / 2f else top.toFloat()
            canvas.drawRect(
                left.toFloat(), y, right.toFloat(), y + thickness, paint
            )
            paint.color = previous
        }
    }

    /**
     * Полоса фона во всю ширину строки — под всеми строками одной записи.
     *
     * ПОЧЕМУ НЕ BackgroundColorSpan. Тот красит только под буквами, и блок из
     * строк разной длины получается рваным по правому краю: границы блока из
     * такой заливки не видно, видно форму текста.
     *
     * Это абзацный спан, и Android применит его, только если он начинается на
     * границе абзаца и кончается на ней же. Отсюда способ, которым он ставится
     * в [renderPendingReview]: границы блоков запоминаются при сборке, а
     * навешиваются после — когда перевод строки за блоком уже написан.
     *
     * Кисть здесь общая с текстом, поэтому цвет возвращается на место: иначе
     * следующая строка нарисуется цветом подложки.
     */
    private class BlockBackgroundSpan(private val color: Int) : LineBackgroundSpan {
        override fun drawBackground(
            canvas: Canvas,
            paint: Paint,
            left: Int,
            right: Int,
            top: Int,
            baseline: Int,
            bottom: Int,
            text: CharSequence,
            start: Int,
            end: Int,
            lineNumber: Int
        ) {
            val previous = paint.color
            paint.color = color
            canvas.drawRect(
                left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), paint
            )
            paint.color = previous
        }
    }

    /**
     * То же для пояснения к прибору очереди на показе памяти: устроено как
     * [togglePendingHelp] и по тем же доводам, включая цену пересборки.
     */
    private fun toggleWitnessNote() {
        if (!binding.buttonSend.isEnabled) return
        witnessNoteExpanded = !witnessNoteExpanded
        openMemoryView()
    }

    /**
     * Развернуть или свернуть пояснения над очередью.
     *
     * Перерисовывается ВЕСЬ экран очереди, а не одна строка: текст в панели
     * единый, вставить кусок в середину нечем. Это стоит повторного чтения
     * базы и повторной сверки каждой записи — по одному запросу на запись.
     * Цена принята сознательно: очередь измеряется единицами записей, а
     * нажатие здесь редкое. Если очередь начнёт расти десятками, это место
     * станет заметным первым.
     *
     * Во время генерации ничего не делает — по той же причине, что и
     * [toggleTurnRecords]: в панели в этот момент дописывается ответ, и
     * перерисовка стёрла бы показанную его часть.
     */
    private fun togglePendingHelp() {
        if (!binding.buttonSend.isEnabled) return
        pendingHelpExpanded = !pendingHelpExpanded
        openPendingReview()
    }

    /**
     * Показ памяти: два прибора, итог отбора и срез записей.
     *
     * ВЫНЕСЕНО ИЗ ОБРАБОТЧИКА КНОПКИ, чтобы экран можно было собрать заново
     * не только нажатием: пояснение к прибору очереди сворачивается ссылкой,
     * а текст в панели единый — вставить кусок в середину нечем.
     *
     * Пересборка стоит повторного отбора и повторного обхода очереди. Цена
     * та же, что у нажатия самой кнопки, и принята по той же причине: отбор
     * здесь просмотровый, пользы записям не засчитывает и состояния не меняет.
     */
    private fun openMemoryView() {
        // Вывод идёт в ленту — открытая шторка закрыла бы его (см. setDetailsExpanded).
        setDetailsExpanded(false)

        binding.buttonShow.isEnabled = false
        lifecycleScope.launch {
            try {
                val query = binding.editTextInput.text.toString().ifBlank { null }
                // Запрос вида «№75» — одна запись по номеру, а не поиск: отбор
                // тогда не зовётся вовсе, потому что он засчитал бы обращение.
                // Где граница между номером и поиском — в KDoc RecordNumber.
                val lookupId = RecordNumber.parse(query)
                // Item 6, подшаг 1c (2026-08-22): снимок канарейки в шапке.
                // Только чтение. Прежний вызов totalStickers() убран: канарейка
                // уже печатает "Всего записей", а два независимых запроса к базе
                // могли бы показать два разных числа на одном экране.
                val canaryReport = mediator.memoryCanaryReport()
                // Второй отчёт стоит рядом с первым и в него НЕ вложен:
                // числа приходят с разных сторон и служат проверкой друг
                // другу, а заметить расхождение может только человек, глядя
                // на оба сразу. Что с чем сверяется и почему без порога —
                // в шапке ReviewWitness.
                val witnessReport = mediator.reviewWitnessReport()
                // Просмотр, а не ответ: записи никому ни в чём не помогли,
                // их показали. Этой кнопкой пользуются как диагностическим
                // прибором, и засчитывать пользу за каждый осмотр памяти
                // значило бы портить то самое число, по которому потом
                // назначать пороги.
                val shown = if (lookupId != null) null else mediator.getContextWithSummary(
                    purpose = RetrievalPurpose.BROWSING,
                    query = query,
                    limit = 20,
                    recentQuestions = emptyList(),
                    // Просмотр ленты не знает: человек ищет запись по своим
                    // словам, и совпадающую с репликой исключать нельзя.
                    excludedTexts = emptyList(),
                )
                // Построчный разбор отбора печатает ЭТОТ слой, а не память:
                // класс уровня памяти не зовёт android.util.Log, иначе его не
                // запустить в юнит-тесте (см. KDoc MemoryCanary, п. 2).
                // На экран разбор не идёт — там его несколько десятков строк,
                // и он нужен только при калибровке порогов.
                shown?.trace?.forEach { Log.d("MemorySelect", it) }
                // Итог отбора печатается ВСЕГДА, а не только когда показывать
                // нечего. Прибор, молчащий при благополучном исходе, своей
                // поломкой выглядел бы как нормальная работа.
                //
                // Он отвечает на вопрос, которого прежняя фраза "(записей для
                // показа нет)" не различала вовсе: искать было не по чему,
                // искали и не нашли, или нашли и всё отсеяли. Лечится это
                // тремя разными способами.
                //
                // Чего в этих числах НЕТ: записи, до которой поиск не
                // дотянулся. Она не попадает ни в кандидатов, ни в отсеянных
                // (см. KDoc SelectionSummary).
                // Экран собирается теми же блоками, что и очередь, и той
                // же общей навеской: подложка отделяет предмет от
                // предмета, черта внутри блока — заголовок от показаний.
                // Строки-подписи копятся при сборке, а не ищутся потом по
                // тексту.
                val out = SpannableStringBuilder()
                val blocks = mutableListOf<Pair<Int, Int>>()
                val rules = mutableListOf<Pair<Int, Int>>()
                val hangs = mutableListOf<Pair<Int, Int>>()
                val markLabel = "поправка".length + 2
                val markColumn = labelColumn(markLabel)

                // Отчёты приходят готовыми строками с заголовком в первой
                // строке. Черта ставится под ним, и только если за
                // заголовком что-то есть: у блока в одну строку делить
                // нечего.
                fun section(text: CharSequence, headed: Boolean) {
                    if (out.isNotEmpty()) out.append("\n\n")
                    val start = out.length
                    out.append(text)
                    blocks += start to out.length
                    if (!headed) return
                    val firstBreak = text.indexOf('\n')
                    if (firstBreak < 0) return
                    rules += (start + firstBreak + 1) to out.length
                }

                section(canaryReport, headed = true)
                // Прибор очереди собирается вручную, а не через section:
                // ссылка и текст пояснения входят в ТОТ ЖЕ блок, что и числа.
                // Вынеси их за подложку — и стало бы не видно, к чему это
                // пояснение относится, а блоков на экране шесть.
                if (out.isNotEmpty()) out.append("\n\n")
                val witnessStart = out.length
                out.append(witnessReport)
                val witnessBreak = witnessReport.indexOf('\n')
                out.append("\n")
                val noteLinkStart = out.length
                out.append(if (witnessNoteExpanded) "скрыть" else "как это читать")
                out.setSpan(
                    object : ClickableSpan() {
                        override fun onClick(widget: View) = toggleWitnessNote()
                        override fun updateDrawState(ds: TextPaint) {
                            ds.color = colorRecordsLink
                            ds.isUnderlineText = false
                        }
                    },
                    noteLinkStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                if (witnessNoteExpanded) {
                    out.append("\n").append(mediator.reviewWitnessNote())
                }
                if (witnessBreak >= 0) {
                    rules += (witnessStart + witnessBreak + 1) to out.length
                }
                blocks += witnessStart to out.length
                // Строка круга — рядом с итогом отбора: просмотр идёт тем же
                // кругом, что и ответ, только без темы (ленты здесь нет), —
                // иначе прибор показывал бы отбор, который в ответ не идёт.
                section(
                    shown?.let { it.summary + "\n" + it.circle }
                        ?: "Запись по номеру №$lookupId. Поиска по словам не было, " +
                            "и обращением к записи просмотр не считается.",
                    headed = false
                )
                section(judgeUi.section(modelIdentity()) { openMemoryView() }, headed = true)
                // Сны идут ОТДЕЛЬНЫМ блоком после судьи и без единой нажимаемой
                // строки: сон ничего не утверждает, соглашаться с ним нечем.
                // Почему не рядом со спорными парами — в шапке DreamView.
                section(dreamView.section(), headed = true)
                // Зеркало — своим разделом сразу за снами и тоже без кнопок:
                // варианты сочинила модель, и рядом со снами видно, что это не
                // сны (см. MirrorVariant).
                section(mirrorView.section(), headed = true)
                // Выводы — сразу за зеркалом и тоже без кнопок: их сочинила
                // модель, и они никуда не подаются (см. ConclusionRow).
                section(conclusionView.section(), headed = true)
                // Доска — сразу за выводами: собирается и из них, и тоже без
                // кнопок — пункты не хранятся, вычёркивать нечего (см. Desk).
                val desk = runCatching { deskView.section() }.getOrElse { "ДОСКА\nне собралась — ${it.javaClass.simpleName}" }
                val progress = processObjects.search.deferredProgress()?.line
                section(listOfNotNull(desk, progress, boardLine).filter { it.isNotBlank() }.joinToString("\n"), headed = true)
                // Облака — после выводов: считаются из записей при открытии
                // раздела, в модель не идут (см. Clouds).
                section(cloudsSection(), headed = true)
                // Просьбы — отдельным разделом: это память, а не сны. Зачем тексты,
                // а не число, — в шапке RequestCensus.
                section(RequestCensus.section(MemoryDatabase.getInstance(applicationContext).stickerDao()), headed = true)
                if (lookupId != null) {
                    appendLookedUpRecord(out, lookupId, blocks, rules)
                } else if (shown == null || shown.stickers.isEmpty()) {
                    section("(записей для показа нет)", headed = false)
                } else {
                    // Пары считаются ОТ ОЧЕРЕДИ, а не от списка памяти:
                    // скрытых записей единицы, показанных два десятка, а
                    // ответ один и тот же. Обратный порядок стоил бы
                    // запроса к базе на каждую показанную запись.
                    //
                    // Что означает пометка: у этой записи есть скрытая
                    // поправка. Чего она НЕ означает: её отсутствие не
                    // говорит, что поправки нет. Противник скрытой записи
                    // мог не попасть в показанные два десятка, и тогда
                    // помечать нечего.
                    val pending = mediator.getPendingReview()
                    var comparisons = 0
                    var checkFailed = false
                    val correctedIds = mutableSetOf<Long>()
                    for (hidden in pending) {
                        val report = mediator.disputesOf(hidden)
                        comparisons += report.comparisons
                        if (report.failed) checkFailed = true
                        correctedIds += report.visible.map { it.id }
                    }
                    // Счёт тегов идёт по ПОКАЗАННЫМ записям, а не по базе, и
                    // на экране назван именно так. Выдача сужена трижды: по
                    // limit, по словам запроса и по карантинному биту — все
                    // три запроса пути чтения начинаются с reviewPending = 0,
                    // поэтому скрытых записей в этом счёте нет вовсе.
                    // Подписать число "в базе" значило бы назвать под ним не
                    // ту величину.
                    //
                    // Зачем оно на экране. Тег выбирает пул сравнения на
                    // проверке противоречий (getByTagInLayers): запись
                    // сверяется только с горячими записями того же тега. В
                    // самом отборе тег не участвует — поиск идёт по словам и
                    // слоям, — поэтому из выдачи никак не видно, разделяет тег
                    // память или у всех записей он один. Пока он один, пул
                    // равен всей горячей памяти, и проверка на противоречие
                    // ничем не сужена.
                    val tagCounts = shown.stickers.groupingBy { it.tag }.eachCount()
                        .entries.sortedByDescending { it.value }
                        .joinToString(", ") { "${it.key} — ${it.value}" }
                    // Счёт сравнений печатается всегда. Без него ноль
                    // поправок означал бы и "спорить не с чем", и
                    // "сопоставление не работает".
                    val marked = shown.stickers.count { it.id in correctedIds }
                    val pairLine = when {
                        checkFailed ->
                            "Скрытые поправки: проверить не удалось — ноль ниже не значит ничего."
                        pending.isEmpty() ->
                            "Скрытых поправок нет: очередь пуста, сравнивать нечего."
                        else ->
                            "Скрытых поправок к показанным записям: $marked " +
                                "(сравнено пар: $comparisons)"
                    }
                    val tagLine = "Теги среди показанных записей: $tagCounts\n" +
                        "Скрытые карантином не входят. Время — создания, порядок — по рангу.\n" +
                        pairLine
                    section(tagLine, headed = false)
                    for (sticker in shown.stickers) {
                        out.append("\n\n")
                        val blockStart = out.length
                        out.append(ProvenanceLabels.forScreen(sticker.source)).append(" ")
                        out.append(sticker.content)
                        out.append("\n")
                        val serviceStart = out.length
                        appendRecordService(out, sticker)
                        if (sticker.id in correctedIds) {
                            out.append("\n")
                            val markStart = out.length
                            out.append("поправка".padEnd(markLabel))
                            out.append("есть скрытая, она в очереди")
                            hangs += markStart to out.length
                        }
                        out.append("\n")
                        appendRejectMistakeLink(out, sticker.id)
                        rules += serviceStart to out.length
                        blocks += blockStart to out.length
                    }
                }
                applyRecordSpans(out, blocks, rules, hangs, markColumn)
                binding.textResults.text = withPendingReviewLink(out)
            } finally {
                binding.buttonShow.isEnabled = true
            }
        }
    }

    /**
     * Служебная строка записи: номер, слой, тег, время, обращения. Одна на
     * список и на запись по номеру, чтобы две строки одного устройства не
     * разошлись.
     *
     * Номер стоит первым: по нему запись достаётся запросом «№…» (см.
     * RecordNumber), и взять его человеку больше неоткуда.
     */
    private fun appendRecordService(out: SpannableStringBuilder, sticker: Sticker) {
        out.append("№").append(sticker.id.toString()).append(" · ")
        out.append("[").append(sticker.layer).append("] тег: ")
        out.append(sticker.tag).append(" · ")
        out.append(fmtMoment(sticker.createdAt))
        out.append(" (обращений: ${sticker.accessCount})")
    }

    /**
     * Одна запись по номеру — тем же блоком, что в списке, и со строкой
     * состояния: в список попадают только видимые записи, а по номеру
     * приходит любая — в очереди, отвергнутая.
     *
     * Три исхода говорятся словами порознь: записи нет, память не ответила,
     * запись есть. «Нет» и «не ответила» лечатся по-разному.
     */
    private suspend fun appendLookedUpRecord(
        out: SpannableStringBuilder,
        id: Long,
        blocks: MutableList<Pair<Int, Int>>,
        rules: MutableList<Pair<Int, Int>>,
    ) {
        val sticker = try {
            mediator.getRecord(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            out.append("\n\n")
            val start = out.length
            out.append("Запись №$id: память не ответила, проверить не удалось.")
            blocks += start to out.length
            return
        }
        out.append("\n\n")
        val blockStart = out.length
        if (sticker == null) {
            out.append("Записи №$id в памяти нет.")
            blocks += blockStart to out.length
            return
        }
        out.append(ProvenanceLabels.forScreen(sticker.source)).append(" ")
        out.append(sticker.content)
        out.append("\n")
        val serviceStart = out.length
        appendRecordService(out, sticker)
        out.append("\n").append(recordStateLine(sticker))
        if (sticker.rejectedAt == null) {
            out.append("\n")
            appendRejectMistakeLink(out, sticker.id)
        }
        rules += serviceStart to out.length
        blocks += blockStart to out.length
    }

    /** Где запись сейчас — для записи, пришедшей по номеру. */
    private fun recordStateLine(sticker: Sticker): String {
        val rejectedAt = sticker.rejectedAt
        return when {
            rejectedAt != null ->
                "отвергнута ${fmtMoment(rejectedAt)} · ${rejectPathLabel(sticker.rejectedVia)}"
            sticker.reviewPending -> "в очереди проверки: в ответы не попадает, ждёт решения"
            else -> "видна: может попасть в ответ агента"
        }
    }

    /**
     * Путь отвержения словами. Незнакомое имя печатается как есть, а не
     * прячется: база могла прийти от более новой версии приложения, и молча
     * показать «путь не записан» значило бы соврать о записанном.
     */
    private fun rejectPathLabel(via: String?): String = when (via) {
        null -> "путь не записан"
        RejectPath.QUEUE.name -> "из очереди"
        RejectPath.DISPUTE.name -> "из спора"
        RejectPath.MISTAKE.name -> "как ошибочная"
        RejectPath.CORRECTED.name -> "поправлена в разговоре"
        "ADDRESS" -> "нет подтверждения адресата"
        else -> "путь «$via»"
    }

    /**
     * Ссылка «отвергнуть как ошибочную» под записью. Сама ничего не решает —
     * открывает диалог подтверждения: одного касания для необратимого мало.
     */
    private fun appendRejectMistakeLink(out: SpannableStringBuilder, id: Long) {
        val start = out.length
        out.append("отвергнуть как ошибочную")
        out.setSpan(
            object : ClickableSpan() {
                override fun onClick(widget: View) = showRejectMistakeDialog(id)
                override fun updateDrawState(ds: TextPaint) {
                    ds.color = colorRecordsLink
                    ds.isUnderlineText = false
                }
            },
            start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
    }

    /**
     * Подтверждение отвержения записи как ошибочной.
     *
     * Путь для записи, попавшей в память по ошибке: опечатка, случайно
     * отправленный черновик, испытательный текст. Отличается от отвержения из
     * очереди и из спора только записанным путём (см. RejectPath); механизм
     * один — HourglassMemory.reject.
     *
     * ЗАПИСЬ ЧИТАЕТСЯ ЗАНОВО перед показом: экран мог устареть, и отвергать
     * по старому виду нельзя. Уже отвергнутую диалог не предлагает — первое
     * решение остаётся, второе его не перетрёт (см. StickerDao.reject).
     *
     * Кнопка «Отвергнуть» — правая: для левой руки это дальний край диалога.
     *
     * Чего путь не умеет: он не спрашивает, почему запись неверна, и не
     * проверяет, что она не сторона спора. Диалог только говорит, что для
     * спора есть свой путь, — выбор остаётся за человеком.
     */
    private fun showRejectMistakeDialog(id: Long) {
        lifecycleScope.launch {
            val sticker = try {
                mediator.getRecord(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(
                    this@MainActivity,
                    "Запись №$id: память не ответила. Ничего не отвергнуто.",
                    Toast.LENGTH_LONG
                ).show()
                return@launch
            }
            if (sticker == null) {
                Toast.makeText(this@MainActivity, "Записи №$id в памяти нет.", Toast.LENGTH_LONG).show()
                openMemoryView()
                return@launch
            }
            val rejectedAt = sticker.rejectedAt
            if (rejectedAt != null) {
                Toast.makeText(
                    this@MainActivity,
                    "Запись №$id уже отвергнута ${fmtMoment(rejectedAt)} · " +
                        rejectPathLabel(sticker.rejectedVia),
                    Toast.LENGTH_LONG
                ).show()
                openMemoryView()
                return@launch
            }
            val preview = sticker.content.take(DROP_PREVIEW_CHARS).replace("\n", " ")
            val tail = if (sticker.content.length > DROP_PREVIEW_CHARS) "…" else ""
            val queueNote = if (sticker.reviewPending) {
                "\n\nСейчас она стоит в очереди проверки; отсюда решение запишется " +
                    "как ошибка ввода, а не как исход проверки."
            } else ""
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Отвергнуть запись №$id?")
                .setMessage(
                    "«$preview$tail»\n\n" +
                        "Для записи, попавшей в память по ошибке: опечатка, случайно " +
                        "отправленный черновик, испытательный текст. Запись уйдёт из " +
                        "ответов агента, из проверки и от судьи навсегда; из памяти она " +
                        "не стирается, но вернуть её нажатием нельзя.\n\n" +
                        "Если запись неверна потому, что спорит с другой, отвергайте её " +
                        "из спора или из очереди: там решение запишется как исход спора." +
                        queueNote
                )
                .setPositiveButton("Отвергнуть") { _, _ ->
                    lifecycleScope.launch { rejectAsMistake(id) }
                }
                .setNegativeButton("Отмена", null)
                .show()
        }
    }

    /**
     * Собственно отвержение как ошибочной. Экран пересобирается после любого
     * исхода: при удаче запись уходит из списка (или по номеру показывается
     * отвергнутой), и это второй признак рядом с сообщением.
     */
    private suspend fun rejectAsMistake(id: Long) {
        val outcome = mediator.reject(id, RejectPath.MISTAKE)
        refreshWallLearned()
        Toast.makeText(
            this@MainActivity,
            when (outcome) {
                RejectOutcome.DONE -> "Отвергнута запись №$id как ошибочная"
                RejectOutcome.UNCHANGED ->
                    "Ничего не изменилось: записи №$id нет или она уже отвергнута."
                RejectOutcome.FAILED ->
                    "Не отвергнуто: память не ответила. Запись осталась, где была."
            },
            Toast.LENGTH_LONG
        ).show()
        openMemoryView()
    }

    /**
     * Ширина колонки подписей в знаках шрифта панели.
     *
     * Меряется, а не назначается: при смене шрифта или его размера
     * подкручивать нечего. Сколько знаков — говорит вызывающий, у каждого
     * экрана своя самая длинная подпись.
     */
    private fun labelColumn(chars: Int): Int =
        binding.textResults.paint.measureText("".padEnd(chars)).toInt()

    /**
     * Разметка списка: подложка блоков, черта по верху поданного отрезка,
     * висячий отступ у строк с подписью.
     *
     * ОДНА НА ВСЕ ЭКРАНЫ намеренно. Приём один, и два его экземпляра
     * разошлись бы молча: подложка на одном экране осталась бы без черты на
     * другом, и читалось бы это как разное устройство списков, а не как
     * недоделка.
     *
     * ГРАНИЦЫ ПЕРЕДАЮТСЯ ГОТОВЫМИ, а не ищутся здесь по тексту. Разбирать
     * собранный текст обратно на куски значило бы завести второе описание
     * того же устройства — первое уже есть у того, кто его собирал.
     *
     * Конец отрезка захватывает перевод строки, если он там есть: без него
     * спан кончался бы в середине абзаца.
     *
     * ЧЕГО НЕ УМЕЕТ. Все три спана абзацные, и Android применит их, только
     * если отрезок начинается и кончается на границе абзаца. Поданный мимо
     * неё — выбрасывается молча, без единого признака. Признак поэтому
     * заведён снаружи: это черта, и её отсутствие на экране означает, что не
     * применилось ничего.
     */
    private fun applyRecordSpans(
        styledText: SpannableStringBuilder,
        blocks: List<Pair<Int, Int>>,
        rules: List<Pair<Int, Int>>,
        hangs: List<Pair<Int, Int>>,
        hangColumn: Int
    ) {
        fun paragraphEnd(end: Int): Int =
            if (end < styledText.length && styledText[end] == '\n') end + 1 else end
        for ((from, to) in hangs) {
            // Первая строка идёт от края — её левую часть занимает подпись;
            // перенесённые встают под значение. Без этого длинная цитата
            // возвращается к краю и читается как начало новой записи.
            styledText.setSpan(
                LeadingMarginSpan.Standard(0, hangColumn),
                from, paragraphEnd(to), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        for ((from, to) in rules) {
            styledText.setSpan(
                RecordRuleSpan(colorRecordRule, from, ruleThickness),
                from, paragraphEnd(to), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        for ((from, to) in blocks) {
            styledText.setSpan(
                BlockBackgroundSpan(colorRecordBlock),
                from, paragraphEnd(to), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
    }

    /**
     * Закрасить в отрезке текста слова, названные правилом противоречия.
     *
     * ЧТО ЗДЕСЬ ЕСТЬ, А ЧЕГО НЕТ. Здесь только назначение заливки. Какие
     * слова выделять, решает правило противоречия; ГДЕ они стоят, отвечает
     * wordSpots — вместе с границей слова, регистром и всем, что к поиску
     * относится. Разобрано порознь затем, что поиск проверяется тестом, а
     * этот метод — нет: он внутри Activity и без экрана не запускается.
     *
     * Отрезок задаётся от [from] до [to], а места приходят от начала
     * поданного куска, поэтому к ним прибавляется [from].
     *
     * @return сколько мест закрашено. Ноль при непустом списке слов означает,
     *         что слова в отрезок не попали, а не что признаков не было.
     */
    private fun highlightWords(
        out: SpannableStringBuilder,
        from: Int,
        to: Int,
        words: Set<String>,
    ): Int {
        if (words.isEmpty() || to <= from) return 0
        val spots = wordSpots(out.subSequence(from, to), words)
        for (spot in spots) {
            out.setSpan(
                BackgroundColorSpan(colorDisputeMark),
                from + spot.start, from + spot.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        return spots.size
    }

    /**
     * Слова САМОЙ записи, за которые зацепилось правило, по всем её
     * противникам сразу.
     *
     * ОБЪЕДИНЕНИЕ, И ЭТО НАДО ЗНАТЬ ЧИТАЮЩЕМУ ЭКРАН. Запись может спорить с
     * одним противником числом, а с другим отрицанием; подсветка в её тексте
     * не говорит, с кем именно — она говорит, какие слова участвовали хоть в
     * одном споре. С кем именно, сказано строками ниже, где противник назван
     * поимённо.
     */
    private fun recordSideWords(report: HourglassMemory.DisputeReport): Set<String> =
        report.marks.values.flatMapTo(HashSet()) { pair -> pair.flatMap { it.first } }

    /** Слова названного противника, за которые зацепилось правило в паре с ним. */
    private fun opponentSideWords(
        report: HourglassMemory.DisputeReport,
        opponentId: Long,
    ): Set<String> =
        report.marks[opponentId]?.flatMapTo(HashSet()) { it.second } ?: emptySet()

    /**
     * Открыть очередь. Список читается из базы каждый раз, а не держится в
     * поле активности: единственный источник правды — таблица, и показанный
     * список не должен переживать чужую правку той же строки.
     */
    private fun openPendingReview() {
        lifecycleScope.launch {
            binding.textResults.text = renderPendingReview(mediator.getPendingReview())
        }
    }

    /**
     * Подтверждение приёма. Одного касания здесь мало намеренно.
     *
     * Механизм терминальный: ниже никого нет, кто отсеял бы лишнее — судьи
     * памяти не существует. Значит промах в сторону "принять спорное"
     * невосстановим, а промах в сторону "не принять" стоит ровно того, что
     * запись останется в очереди до следующего раза. Настройка
     * несимметричная, и случайный тап по списку не должен ничего решать.
     *
     * Оптового снятия на экране нет и не будет: clearAllPendingReview() на
     * фасаде существует с прежних времён и отсюда не зовётся — кнопка "принять
     * всё" промахивается ровно в невосстановимую сторону.
     *
     * Длина обрезки взята общая с диалогом отрезания хода: величина
     * косметическая, разойтись ей незачем.
     *
     * ПЕРЕД ПОКАЗОМ ЗАПИСЬ СВЕРЯЕТСЯ ЗАНОВО. Причина постановки бита нигде не
     * сохраняется, поэтому человек решал вслепую: спорная запись и запись,
     * попавшая сюда из-за сбоя проверки, выглядели одинаково. Перепроверка
     * отвечает на другой вопрос — спорит ли запись СЕГОДНЯ и с чем, — и для
     * записи, попавшей сюда по сбою, это её единственная вторая попытка:
     * сравнение зовётся один раз за жизнь записи.
     *
     * СПОР ПРИЁМУ НЕ МЕШАЕТ. Запись, попавшая в очередь по настоящему спору,
     * будет спорить и завтра — противная запись никуда не делась. Запрет сделал
     * бы очередь неразбираемой ровно для тех записей, ради которых она заведена.
     * Механизм показывает, решает человек.
     *
     * Единственный исход, при котором приёма нет, — несостоявшаяся проверка.
     * Отказ живёт на фасаде, где его не обойти; здесь кнопка приёма просто не
     * предлагается, чтобы человек не жал в пустоту.
     */
    private fun showAcceptRecordDialog(sticker: Sticker) {
        lifecycleScope.launch {
            val check = mediator.checkBeforeAccept(sticker)
            val preview = sticker.content.take(DROP_PREVIEW_CHARS).replace("\n", " ")
            val tail = if (sticker.content.length > DROP_PREVIEW_CHARS) "…" else ""

            val verdict = when (check) {
                is AcceptCheck.Disputes -> {
                    val other = check.opponentContent
                        .take(DROP_PREVIEW_CHARS).replace("\n", " ")
                    val otherTail = if (check.opponentContent.length > DROP_PREVIEW_CHARS) "…" else ""
                    "Сейчас спорит с записью:\n«$other$otherTail»"
                }
                AcceptCheck.Clean ->
                    "Сейчас ни с чем не спорит. Это не значит, что спора не было " +
                        "при сохранении: противник мог устареть и уйти из горячей памяти."
                AcceptCheck.CheckFailed ->
                    "Проверка не состоялась, и принять сейчас нельзя. Это говорит " +
                        "не о записи, а о том, что сверить её не с чем: память не " +
                        "ответила. Попробуйте ещё раз."
            }

            // Отвергнуть можно при любом исходе проверки: это решение человека
            // о записи, и сверка ему не нужна. Принять — только при состоявшейся.
            val rejectNote = "«Отвергнуть» уберёт запись из очереди и из ответов агента " +
                "навсегда; из памяти она не стирается, но вернуть её нажатием нельзя."
            // Строка о себе, предложенная агентом, в ответ не идёт — она идёт в
            // стену (см. dream.SelfLine), и прежний абзац для неё неверен.
            val selfLine = sticker.tag == Prism.IDENTITY_TAG && sticker.basedOnId != null
            // Строка паспорта (dream.Passport) — тоже в стену, но вечной строкой «кто я».
            val isPassport = sticker.tag == Prism.IDENTITY_TAG && sticker.basedOnId == null
            val acceptNote = if (isPassport) {
                "«Принять»: строка встанет в паспорт агента — в стену, которую он " +
                    "читает перед каждым ответом, и в телеграме тоже. Она будет там, " +
                    "пока её не отвергнуть. Права она не даёт: права даёт код."
            } else if (selfLine) {
                "«Принять»: строка встанет в стену — текст, который агент читает " +
                    "перед каждым разговором. Она будет там, пока её не отвергнуть. " +
                    "Её тема перестанет засчитываться в касания без подсказки."
            } else {
                "«Принять»: запись перестанет быть скрытой и снова сможет попасть в " +
                    "ответ агента. Вернуть её в очередь нечем — только сохранить " +
                    "спорное утверждение заново."
            }
            val message = if (check.allowsAccept) {
                "«$preview$tail»\n\n$verdict\n\n$acceptNote\n\n$rejectNote"
            } else {
                "«$preview$tail»\n\n$verdict\n\n$rejectNote"
            }

            val builder = AlertDialog.Builder(this@MainActivity)
                .setTitle("Принять или отвергнуть?")
                .setMessage(message)

            if (check.allowsAccept) {
                builder.setPositiveButton("Принять") { _, _ ->
                    lifecycleScope.launch { acceptRecord(sticker) }
                }
                builder.setNegativeButton("Отмена", null)
            } else {
                builder.setPositiveButton("Проверить снова") { _, _ ->
                    showAcceptRecordDialog(sticker)
                }
                builder.setNegativeButton("Закрыть", null)
            }
            builder.setNeutralButton("Отвергнуть") { _, _ ->
                lifecycleScope.launch { rejectRecord(sticker) }
            }
            builder.show()
        }
    }

    /**
     * Отвергнуть запись из очереди. Число остатка называется вслух — ради
     * него отвержение и заведено: без него очередь с настоящим спором не
     * убывала (см. HourglassMemory.reject).
     */
    private suspend fun rejectRecord(sticker: Sticker) {
        val outcome = mediator.reject(sticker.id, RejectPath.QUEUE)
        refreshWallLearned()
        val pending = mediator.getPendingReview()
        binding.textResults.text = renderPendingReview(pending)
        Toast.makeText(
            this@MainActivity,
            when (outcome) {
                RejectOutcome.DONE -> "Отвергнута · в очереди осталось ${pending.size}"
                RejectOutcome.UNCHANGED ->
                    "Ничего не изменилось: запись №${sticker.id} уже отвергнута или её нет. " +
                        "В очереди ${pending.size}."
                RejectOutcome.FAILED -> "Не отвергнуто: память не ответила. Запись осталась в очереди."
            },
            Toast.LENGTH_LONG
        ).show()
    }

    /**
     * Собственно приём.
     *
     * Проверка идёт ЗАНОВО внутри фасада, а не берётся с экрана: между показом
     * диалога и нажатием проходит время, и необратимое действие решается по
     * свежему состоянию. Поэтому отказ возможен и здесь — тогда бит остаётся,
     * и об этом надо сказать, иначе несработавший приём выглядит как приём.
     */
    private suspend fun acceptRecord(sticker: Sticker) {
        val result = mediator.acceptFromReview(sticker)
        if (!result.allowsAccept) {
            Toast.makeText(
                this@MainActivity,
                "Не принято: проверка не состоялась. Запись осталась в очереди.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        refreshWallLearned()
        // Список перечитывается, а не правится на месте: после записи в базу
        // на экране должно стоять то, что в базе, а не то, что мы
        // рассчитывали туда положить.
        val pending = mediator.getPendingReview()
        binding.textResults.text = renderPendingReview(pending)
        // Вторая сторона спора ищется ПОСЛЕ приёма и по свежему состоянию.
        // Принятая запись в свой же отчёт не попадает — она исключается по id.
        //
        // Исходов три, и третий не лишний: несостоявшаяся проверка даёт пустой
        // отчёт, то есть выглядит как "спорить не с чем". Молча проглотить её
        // значило бы сказать человеку, что второй стороны нет, когда о ней
        // просто не удалось узнать.
        val report = mediator.disputesOf(sticker)
        // Число остатка называется вслух: без него приём и несработавший
        // приём выглядят одинаково.
        val tail = if (report.failed) " · вторую сторону проверить не удалось" else ""
        Toast.makeText(
            this@MainActivity,
            "Принято · в очереди осталось ${pending.size}$tail",
            Toast.LENGTH_SHORT
        ).show()
        if (report.visible.isNotEmpty()) showHideOpponentsDialog(
            report.visible,
            "Принятая запись спорит с тем, что СЕЙЧАС видно в памяти:",
            report.marks,
        )
    }

    /**
     * Второй вопрос: что делать со стороной спора, которая осталась видимой.
     *
     * ЗАЧЕМ ОТДЕЛЬНЫЙ ДИАЛОГ, А НЕ ТРЕТЬЯ КНОПКА В ПЕРВОМ. Приём — решение про
     * принимаемую запись, скрытие противника — решение про другую. Слитые в
     * один выбор, они читаются как вердикт о том, кто прав, и тогда человек,
     * принявший запись по постороннему поводу, молча выносит приговор той, о
     * которой не думал. Два вопроса подряд, каждый про одну запись.
     *
     * ПОЧЕМУ ОПТОМ ЗДЕСЬ МОЖНО, А "ПРИНЯТЬ ВСЁ" НЕЛЬЗЯ. Скрытие обратимо:
     * запись цела, попадает в очередь и принимается назад тем же путём.
     * Приём необратим, и запрет на оптовое действие поставлен именно этим, а
     * не числом записей.
     *
     * ОТМЕНА НЕ ДЕЛАЕТ НИЧЕГО, и это направление промаха выбрано: закрыв
     * диалог, человек оставляет память ровно в том виде, в каком она была
     * секунду назад.
     *
     * ЧЕГО ЭТОТ ВОПРОС НЕ ПОКРЫВАЕТ:
     *  - пары, сошедшиеся мимо приёма. Вопрос задаётся только в момент, когда
     *    человек принимает запись; две видимые записи, переставшие ладить по
     *    другой причине, так и останутся в выдаче, и спросить о них негде;
     *  - всё, чего не берёт само правило. Оно грубое намеренно: пересказ теми
     *    же по смыслу, но другими словами не ловится вовсе, поэтому третья
     *    сторона того же спора может спокойно остаться видимой и в списке не
     *    появиться;
     *  - остывших противников и противников под другим тегом здесь нет:
     *    показываются только видимые из того же горячего пула, что у проверки.
     *
     * ПРИЗНАКИ ТОЖЕ ПРИХОДЯТ ПАРАМЕТРОМ, И У НИХ УМОЛЧАНИЕ ПУСТОЕ. Признак
     * принадлежит ПАРЕ, а не противнику: одна и та же видимая запись может
     * спорить с одной записью очереди числом, а с другой отрицанием. Там, где
     * противники собраны из нескольких отчётов сразу — в шапке дела, — пара не
     * названа, и заливка указывала бы на признак из спора, которого на экране
     * нет. Поэтому оттуда признаки не передаются вовсе, и пустая карта здесь
     * означает «подсвечивать нечем», а не «признаков не нашлось».
     *
     * ПЕРВАЯ ФРАЗА ПРИХОДИТ ПАРАМЕТРОМ, И УМОЛЧАНИЯ У НЕЁ НЕТ. Сюда ведут три
     * входа: приём записи, рычаг у записи в списке и рычаг у шапки дела. Фраза
     * "принятая запись спорит" верна только для первого, а забытое умолчание
     * соврало бы молча — человек читал бы про приём, которого не было.
     */
    private fun showHideOpponentsDialog(
        opponents: List<Sticker>,
        lead: String,
        marks: Map<Long, List<RiskTrigger.ContradictionMark>> = emptyMap(),
    ) {
        val message = SpannableStringBuilder(lead).append("\n\n")
        opponents.forEachIndexed { index, opponent ->
            if (index > 0) message.append("\n\n")
            val text = opponent.content.take(DROP_PREVIEW_CHARS).replace("\n", " ")
            val cut = if (opponent.content.length > DROP_PREVIEW_CHARS) "…" else ""
            message.append("«")
            val textStart = message.length
            message.append(text)
            // Заливка ложится только на цитату: кавычки, время и служебные
            // слова вокруг — не текст записи, и правило про них ничего не
            // говорило.
            highlightWords(
                message, textStart, message.length,
                marks[opponent.id]?.flatMapTo(HashSet()) { it.second } ?: emptySet(),
            )
            message.append(cut).append("» ").append(fmtMoment(opponent.createdAt))
        }
        message.append("\n\n")
            .append("Пока они видны, агент читает их как факты наравне с ")
            .append("остальными и может опереться на любую. Убрать в очередь?\n\n")
            .append("Это обратимо: записи целы и принимаются назад тем же способом, ")
            .append("что и всё, что в очереди уже лежит.")
        val title =
            if (opponents.size == 1) "Вторая сторона спора"
            else "Другие стороны спора: ${opponents.size}"
        AlertDialog.Builder(this@MainActivity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Убрать в очередь") { _, _ ->
                lifecycleScope.launch { hideOpponents(opponents) }
            }
            .setNegativeButton("Оставить", null)
            .show()
    }

    /**
     * Собственно скрытие. Записи обходятся по одной, потому что запрос
     * поштучный и упасть может на любой из них.
     *
     * Исход называется числом, а не словом "готово": скрыть три и скрыть одну
     * из трёх — разные вещи, и вторую человек обязан увидеть, иначе он уйдёт
     * уверенным, что в выдаче не осталось ничего спорного.
     */
    private suspend fun hideOpponents(opponents: List<Sticker>) {
        var hidden = 0
        for (opponent in opponents) {
            if (mediator.hideForReview(opponent.id)) hidden++
        }
        refreshWallLearned()
        val pending = mediator.getPendingReview()
        binding.textResults.text = renderPendingReview(pending)
        val message =
            if (hidden == opponents.size) "Убрано в очередь: $hidden · в очереди ${pending.size}"
            else "Убрано $hidden из ${opponents.size} · остальные остались в выдаче"
        Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
    }

    /**
     * Как выглядит спор записи на экране очереди.
     *
     * Исходов четыре, и четвёртый не лишний: «спора нет» и «противник остыл»
     * — разные вещи, а «проверить не удалось» не значит ни того, ни другого.
     * Что стоит за каждым — в KDoc HourglassMemory.disputesOf.
     *
     * Показывается ВСЯ найденная родня, а не один противник. Правило, по
     * которому запись попала в очередь, устроено иначе: там поиск
     * останавливается на первом подошедшем. Поэтому экран здесь шире базы, и
     * запись может спорить с тремя, а в очередь попасть из-за одной из них.
     *
     * ВОЗВРАЩАЕТСЯ ПОДПИСЬ И ЗНАЧЕНИЕ, а не готовая фраза. Подпись уходит в
     * колонку на экране, значение — за неё; у второй и третьей строки подпись
     * ПУСТАЯ намеренно, они продолжают ту же самую. Повторять "спорит" у
     * каждой значило бы, что это разные сведения об одном, тогда как это одно
     * перечисление.
     *
     * Ширину колонки здесь не знают и знать не должны: она меряется по шрифту
     * там, где строится экран.
     */
    private fun disputeLines(report: HourglassMemory.DisputeReport): List<DisputeLine> {
        if (report.failed) {
            return listOf(
                DisputeLine("спор", "проверить не удалось — это НЕ значит, что спора нет")
            )
        }
        val previews = mutableListOf<Pair<String, Sticker>>()
        if (report.visible.isNotEmpty()) {
            previews += ("с записью, которая ВИДНА в памяти: " +
                opponentPreview(report.visible)) to report.visible.first()
        }
        if (report.hidden.isNotEmpty()) {
            previews += ("со скрытой записью, тоже в очереди: " +
                opponentPreview(report.hidden)) to report.hidden.first()
        }
        if (report.cooled.isNotEmpty()) {
            previews += ("с противником, который остыл и вышел из горячих слоёв: " +
                opponentPreview(report.cooled)) to report.cooled.first()
        }
        if (previews.isEmpty()) {
            return listOf(
                DisputeLine("спорит", "сейчас ни с чем (сравнено пар: ${report.comparisons})")
            )
        }
        return previews.mapIndexed { index, (value, shown) ->
            val marks = report.marks[shown.id]
            DisputeLine(
                label = if (index == 0) "спорит" else "",
                value = value,
                // Признак НАЗЫВАЕТСЯ, а не считается. Счёт был неверной
                // меркой: у отрицания слова есть только с одной стороны, и
                // «признаков: 1» при чистой цитате противника читалось как
                // поломка, хотя это устройство самого признака. Имя объясняет
                // чистую сторону само.
                //
                // Признак у названного противника всегда есть: правило
                // признаёт спор только по признаку. Пусто здесь — поломка, и
                // сказать о ней надо словами.
                tail = if (marks.isNullOrEmpty()) " · признаков нет, и это поломка"
                else " · " + marks.joinToString(", ") { markName(it) },
                marked = opponentSideWords(report, shown.id),
            )
        }
    }

    /**
     * Имя признака для экрана.
     *
     * Живёт здесь, а не у правила: правило отвечает на вопрос механизма, а это
     * слово читает человек, и меняться оно может независимо от того, как
     * признак устроен внутри.
     *
     * У отрицания два имени — по слою (см. RiskTrigger.ContradictionMark).
     * «Всё остальное совпало» говорит человеку, что искать спор в других
     * словах незачем; простое «отрицание» — что спор может оказаться ложным.
     */
    private fun markName(mark: RiskTrigger.ContradictionMark): String = when (mark.kind) {
        RiskTrigger.MarkKind.NEGATION ->
            if (mark.exactRemainder) "отрицание, всё остальное совпало" else "отрицание"
        RiskTrigger.MarkKind.NUMBER -> "число"
        RiskTrigger.MarkKind.SWAP -> "другое слово"
    }

    /**
     * Приписка, которая молчит, когда всё сошлось.
     *
     * ЧТО ОНА ЛОВИТ. Правило назвало слова, а в показанном куске текста их не
     * нашлось ни одного — чаще всего потому, что цитата обрезана по длине и
     * нужное слово осталось за обрезкой. Без приписки этот случай выглядит
     * ровно как чистая вторая сторона у отрицания, то есть как норма.
     *
     * ЧЕГО ОНА НЕ ЛОВИТ, и на это опираться нельзя: заливка могла быть
     * назначена и не нарисоваться. Здесь считаются назначенные места, а не
     * увиденные глазом; расхождение между этим числом и экраном не видно
     * ничему в программе.
     */
    private fun missingMarkNote(words: Set<String>, painted: Int): String =
        if (words.isNotEmpty() && painted == 0) " · слов признака в этом тексте нет" else ""

    /**
     * Одна строка спора: подпись, значение, хвост и слова под заливку.
     *
     * ХВОСТ ОТДЕЛЁН ОТ ЗНАЧЕНИЯ НЕ ДЛЯ КРАСОТЫ. Подсветка ищет слово по всему
     * отрезку, который ей дали, а в хвосте стоят обычные русские слова — в
     * том числе «нет», которое правило считает отрицанием. Отдай ему весь
     * отрезок, и служебная приписка закрасилась бы наравне с цитатой.
     */
    private data class DisputeLine(
        val label: String,
        val value: String,
        val tail: String = "",
        val marked: Set<String> = emptySet(),
    )

    /**
     * Первый противник текстом плюс счёт остальных. Длина обрезки взята общая
     * с диалогом приёма: величина косметическая, расходиться ей незачем.
     *
     * Время печатается рядом с текстом не для полноты. Записи с близким
     * текстом попадают в память по нескольку штук — набраны в разное время,
     * различаются знаком препинания, — и часть их скрыта, часть нет. Без
     * времени такие близнецы на экране неразличимы, и верное показание
     * выглядит как ошибка механизма: одна и та же с виду запись оказывается
     * разом и видимой, и лежащей в очереди.
     */
    private fun opponentPreview(opponents: List<Sticker>): String {
        val first = opponents.first()
        val text = first.content.take(DROP_PREVIEW_CHARS).replace("\n", " ")
        val tail = if (first.content.length > DROP_PREVIEW_CHARS) "…" else ""
        val more = if (opponents.size > 1) " (и ещё ${opponents.size - 1})" else ""
        return "«$text$tail» ${fmtMoment(first.createdAt)}$more"
    }

    /**
     * Ссылка на разбор очереди, дописываемая в конец показа памяти.
     *
     * Своего жеста у разбора нет намеренно. Все короткие нажатия заняты, а
     * единственное свободное долгое — на кнопке генерации, откуда опасное
     * действие когда-то убрали сознательно; возвращать туда скрытый жест
     * значит отменять то решение.
     *
     * Числа в ссылке нет: "На проверке: N" уже печатает канарейка, и второй
     * независимый запрос к базе показал бы на одном экране два числа, которые
     * законно расходятся во времени. Тот же довод, по которому отсюда убрали
     * totalStickers().
     */
    private fun withPendingReviewLink(body: CharSequence): CharSequence {
        val out = SpannableStringBuilder(body)
        out.append("\n\n")
        val start = out.length
        out.append("Разобрать очередь на проверке")
        out.setSpan(
            object : ClickableSpan() {
                override fun onClick(widget: View) = openPendingReview()
                override fun updateDrawState(ds: TextPaint) {
                    ds.color = colorRecordsLink
                    ds.isUnderlineText = false
                }
            },
            start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        return out
    }

    /**
     * Прыжок на начало реплики: её первая строка встаёт под верх экрана.
     *
     * `post` нужен потому, что сразу после смены текста разметка ещё не
     * пересчитана и `layout` пуст — прыжок ушёл бы в никуда.
     */
    private fun scrollToTurn(index: Int) {
        if (index !in turnOffsets.indices) return
        navTurnIndex = index
        binding.textResults.post {
            val layout = binding.textResults.layout ?: return@post
            val line = layout.getLineForOffset(turnOffsets[index])
            binding.scrollResults.smoothScrollTo(0, binding.textResults.top + layout.getLineTop(line))
        }
    }

    /**
     * Видимость строки хода. У кнопок в ней условия РАЗНЫЕ, и в этом всё
     * дело.
     *
     * Прыжки показываются, только когда прыгать есть куда. Порог в
     * [TURN_NAV_MIN_TURNS] хода взят как наименьший, при котором кнопка
     * делает что-то, чего не делает взмах. На меньшем разговоре они бы
     * только отнимали высоту у самого разговора.
     *
     * Отрезание показывается, как только в ленте есть хоть один ход:
     * плохой ответ бывает и первым, и прятать от него единственное
     * лекарство нельзя. Свести оба условия к одному значило бы спрятать
     * отрезание ровно там, где оно нужнее всего.
     *
     * Сама строка видна, если видна хоть одна кнопка в ней.
     */
    private fun renderTurnNavVisibility() {
        // Считаются ходы на экране — вместе со скрытыми: прыжки и «Убрать ход»
        // работают по тому, что видно.
        val turns = journal.turnCount + journal.screenTurns.value.count { it.visible }
        val jumps = if (turns >= TURN_NAV_MIN_TURNS) View.VISIBLE else View.GONE
        binding.buttonTurnPrev.visibility = jumps
        binding.buttonTurnNext.visibility = jumps
        binding.buttonDropTurn.visibility = if (turns >= 1) View.VISIBLE else View.GONE
        binding.rowTurnNav.visibility = if (turns >= 1) View.VISIBLE else View.GONE
    }

    /**
     * Доехать вниз, но только если человек и так внизу.
     *
     * Пока идёт ответ, поле должно ехать за текстом — иначе человек
     * смотрит в неподвижный экран, а ответ растёт за его нижним краем.
     * Но если он в этот момент отлистал вверх перечитать прошлый ход,
     * дёргать экран нельзя: это отняло бы у него место, куда он смотрел.
     * Поэтому едем только из положения «уже внизу».
     *
     * Запас в [AUTOSCROLL_BOTTOM_SLACK] пикселей нужен, потому что
     * «внизу» на глаз и «внизу» до пикселя — разные вещи: строка
     * дорисовалась, и человек уже формально не внизу, хотя не двигался.
     */
    private fun autoScrollIfAtBottom() {
        val scroll = binding.scrollResults
        val child = scroll.getChildAt(0) ?: return
        val distanceToBottom = child.bottom - (scroll.height + scroll.scrollY)
        if (distanceToBottom <= AUTOSCROLL_BOTTOM_SLACK) {
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    /**
     * Заполненность ленты для панели чисел.
     *
     * Показывается ЗАНЯТОЕ, а не оставшееся: занятое — измеренный движком
     * размер прошлого запроса, оставшееся пришлось бы предсказывать, а
     * длины следующего вопроса и ответа мы не знаем. Первое число честное,
     * второе было бы гаданием с видом факта.
     *
     * До первого прогона счётчик пуст: числа ещё нет, а подставлять ноль
     * значило бы показать пустую ленту как измеренную.
     */
    private fun journalLine(): String {
        if (journal.isEmpty) return "Лента: пуста"
        val used = journal.lastPromptTokens
        // Размер снимка состояния — разовое измерение, а не постоянная
        // метрика: оно решает, идти в контрольные точки или в постоянное
        // уведомление. Спрашивается у движка при каждой отрисовке, потому
        // что растёт вместе с лентой, и интересна как раз эта зависимость.
        // Защита на lateinit нужна: панель рисуется и до создания движка.
        val state = if (::llmEngine.isInitialized) {
            val mb = llmEngine.stateSizeBytes / (1024 * 1024)
            if (mb > 0) " · снимок $mb МБ" else ""
        } else ""
        // Ноль при НЕПУСТОЙ ленте означает "не измерено", а не "пусто", и
        // показывать его как измеренную величину нельзя: правило написано
        // абзацем выше, а случай появился, когда лента научилась
        // подниматься с диска. Ход, сохранённый до отчёта движка, и строки
        // старее столбца дают тот же ноль.
        //
        // Молчание здесь дороже удобства: на этом же числе стоит проверка
        // "влезет ли следующий ход". Ноль сказал бы, что места полно, ход
        // ушёл бы в движок, и тот молча выбросил бы половину разговора.
        // Признать незнание — единственный честный вид.
        val fill = if (used > 0) {
            "занято $used из $CONTEXT_SIZE ток. (${journal.fillPercent(CONTEXT_SIZE)}%)"
        } else {
            "занято: неизвестно до первого ответа"
        }
        return "Лента: ходов ${journal.turnCount} · $fill$state"
    }

    /**
     * Перечитывает с диска число сохранённых ходов и обновляет панель.
     *
     * ЧИТАЕТСЯ ПО СОБЫТИЮ, А НЕ ПРИ КАЖДОЙ ОТРИСОВКЕ — в отличие от
     * [journalLine], которая целиком выводится из ленты в памяти. Здесь
     * обращение к базе, а панель перерисовывается на каждое изменение
     * зоны сторожа, то есть постоянно.
     *
     * Отсюда обязанность: вызывать после КАЖДОГО действия, меняющего
     * диск, — записи хода, стирания ленты, отрезания. Забытое место не
     * упадёт и не промолчит, а покажет старое число, то есть соврёт. Это
     * хуже отсутствия строки, и потому список мест назван здесь, а не
     * оставлен на память.
     *
     * ОБА ЧИСЛА БЕРУТСЯ ОДНИМ ВЫЗОВОМ. Прочитай их порознь — между
     * чтениями могло бы пролезть закрытие разговора, и на экран попала бы
     * пара, которой на диске не было ни в один момент: ходов 2, в архиве
     * 0. Причина подробнее в KDoc `JournalStore.counts`.
     *
     * ОТКАЗ ЧТЕНИЯ ГОВОРИТСЯ СЛОВАМИ, а не показывается нулями. Показать
     * «в архиве 0» на нечитаемой базе значило бы объявить потерю обычной
     * работой — а после закрытия разговора архив это единственное место,
     * где ходы остались.
     */
    private suspend fun refreshJournalDiskLine() {
        val counts = journalStore.counts()
        journalDiskLine = when {
            counts == null -> "Лента на диске: не читается"
            counts.active > 0 && counts.archived > 0 ->
                "Лента на диске: ходов ${counts.active} · в архиве ${counts.archived}"
            counts.active > 0 -> "Лента на диске: ходов ${counts.active}"
            counts.archived > 0 -> "Лента на диске: пусто · в архиве ${counts.archived}"
            else -> "Лента на диске: пусто"
        } + (journalStore.setAsideLine?.let { "\n$it" } ?: "")
        renderMetricsPanel()
    }

    /** При отказе переноса нельзя предлагать очистить ту же ленту. */
    private fun showJournalFullDialog() {
        AlertDialog.Builder(this)
            .setTitle("Не удалось продолжить разговор")
            .setMessage(
                "Не удалось безопасно закрыть заполненную ленту. Разговор и набранный текст остались на месте. " +
                    "Вопрос не отправлен. Проверьте запись ленты на диск в разделе «Подробно»."
            )
            .setPositiveButton("Понятно", null)
            .show()
    }

    /** Только явное «Начать заново». Автоматический переход сохраняет поручения. */
    private fun closeConversation() {
        processObjects.forge.dialogue.clear()
        inquiryJob?.cancel()
        waitingInquiry?.cancel()
        waitingProbe?.cancel()
        journal.clear()
        processObjects.lastSentDocument = null
        expandedTurns.clear()
        expandedResults.retain(emptyList())
        // Счёт автозаписи ведётся по разговору, значит кончается
        // вместе с ним. Записи из памяти при этом никуда не деваются —
        // обнуляется показание, а не память.
        autoSavedCount = 0
        correctionLine = null
        autoSavedRepeats = 0
        binding.textResults.text = ""
        renderMetricsPanel()
    }

    /** Порог оценочный. При отказе даже пустая страница не вмещает весь запрос. */
    private fun showQuestionTooLongDialog(contentChars: Int, maxChars: Int) {
        AlertDialog.Builder(this)
            .setTitle("Запрос слишком длинный для одной страницы")
            .setMessage(
                "Вместе с подсказками и памятью получилось $contentChars знаков. " +
                    "На новой странице доступно до $maxChars.\n\n" +
                    "Текст остался в поле. Ход не потрачен, в память ничего не записано. " +
                    "Сократите запрос или отправьте его по частям."
            )
            .setPositiveButton("Понятно", null)
            .show()
    }

    private fun sendArrowTint(enabled: String): ColorStateList = ColorStateList(
        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf(Color.parseColor("#C9DAE0"), Color.parseColor(enabled)),
    )

    private fun setToteRunningState(running: Boolean) {
        isToteRunning = running
        // У стрелки нет подписи: во время цикла она отправляет вопрос циклу, и
        // это видно по цвету, а не по слову. С экрана цикл сейчас не
        // запускается, но ветка оставлена живой — отправка её не меняет.
        binding.buttonSend.backgroundTintList = if (running) colorToteRunning else colorIdle
    }

    // Числа форматируются через Locale.US намеренно: на экране рядом стоят
    // значения из разных источников, и разделитель у них должен быть один.
    private fun fmt1(value: Double): String = String.format(Locale.US, "%.1f", value)

    private fun fmt0(value: Double): String = String.format(Locale.US, "%.0f", value)

    private fun fmtSec(millis: Double): String = fmt1(millis / 1000.0)

    /**
     * Сказать человеку, чем кончилось сохранение.
     *
     * ПОЧЕМУ НЕ ОДИН TOAST НА ВСЁ. Раньше здесь стояло безусловное
     * «Сохранено»: показание печаталось до того, как исход был известен, и
     * после появления отсева повторов стало бы прямой ложью — память не
     * прибавляется, а экран сообщает, что прибавилась. Обычное сохранение
     * остаётся Toast'ом, два остальных исхода идут диалогом: в них есть что
     * читать — чужой текст и время, — а Toast обрезается на двух строках.
     *
     * ЧЕГО ЗДЕСЬ НЕТ И ПОЧЕМУ. Ни один диалог не предлагает убрать лишнюю
     * запись: пути удаления записи в проекте не существует вовсе, и кнопка,
     * обещающая его, обещала бы механизм, которого нет.
     */
    private fun showSaveResult(result: SaveResult) {
        fun preview(content: String): String {
            val head = content.take(DROP_PREVIEW_CHARS).replace("\n", " ")
            val tail = if (content.length > DROP_PREVIEW_CHARS) "…" else ""
            return "«$head$tail»"
        }

        when (result) {
            is SaveResult.Saved ->
                Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show()

            is SaveResult.SavedNearDuplicate ->
                AlertDialog.Builder(this)
                    .setTitle("Сохранено, рядом почти такое же")
                    .setMessage(
                        "От ${fmtMoment(result.similarToCreatedAt)} уже лежит:\n\n" +
                            preview(result.similarToContent) + "\n\n" +
                            "Тексты сходятся всюду, кроме знаков и разделителей. " +
                            "Различие могло быть значащим, поэтому сохранены обе."
                    )
                    .setPositiveButton("Понятно", null)
                    .show()

            is SaveResult.Duplicate ->
                AlertDialog.Builder(this)
                    .setTitle("Такое уже записано")
                    .setMessage(
                        "От ${fmtMoment(result.existingCreatedAt)} лежит дословно то же:\n\n" +
                            preview(result.existingContent) + "\n\n" +
                            "Новой записи не появилось. Лежащей засчитано обращение — " +
                            "повтор той же мысли продлевает ей жизнь в горячей памяти.\n\n" +
                            "Набранный текст оставлен в поле: если он должен был быть " +
                            "другим, поправьте и сохраните."
                    )
                    .setPositiveButton("Понятно", null)
                    .show()
        }
    }


    /**
     * Момент времени для экрана.
     *
     * С секундами намеренно: записи сохраняются подряд, в одну минуту их
     * попадает несколько, и без секунд порядок сохранения — то единственное,
     * ради чего момент и печатается, — не восстанавливается.
     *
     * Год не печатается: на экране это всегда недавнее, а строка и без того
     * стоит в одном ряду со слоем и тегом.
     *
     * Формат создаётся на каждый вызов, а не хранится в поле:
     * SimpleDateFormat не потокобезопасен, а вызывают его из нескольких
     * корутин. Цена — один короткоживущий объект на строку списка.
     */
    private fun fmtMoment(millis: Long): String =
        SimpleDateFormat("dd.MM HH:mm:ss", Locale.US).format(Date(millis))

    /**
     * Зона сторожа по-русски. На экран не должно попадать слово FATIGUE:
     * человек, который читает этот экран, не обязан знать, как названа
     * константа в коде.
     */
    private fun zoneLabel(zone: SafetyZone): String = BodyLine.zoneWord(zone)

    /**
     * Исход сверки — строкой для человека.
     *
     * Числа здесь считает не экран: они приходят из самого исхода. Посчитать
     * их заново значило бы завести второе мнение о том же, а разошлись бы они
     * молча.
     *
     * Слова «спорят» в этой строке нет намеренно, как нет его и в тексте для
     * модели: правило отвечает, что тексты РАЗОШЛИСЬ по механическому
     * признаку, и о том, кто прав, не знает ничего.
     *
     * СЛОВА «ЗАПИСЕЙ» В ЗАГОЛОВКЕ ТОЖЕ НЕТ, и это не сокращение. Сверяются два
     * разных вида пар — записи между собой и запись с репликой человека, — а
     * общий заголовок обязан покрывать оба. Какой именно вид сработал, сказано
     * ниже, в самом тексте: там у каждой строки своё подлежащее.
     */
    private fun disputeNoticeLabel(result: DisputeNotice.Result): String = when (result) {
        DisputeNotice.Result.NothingToCompare -> "Сверка: сверять было нечего"
        DisputeNotice.Result.Clean -> "Сверка: расхождений нет"
        is DisputeNotice.Result.Found ->
            "Сверка: расхождений ${result.pairsFound}, названо ${result.pairsShown}\n" +
                result.text
    }

    /**
     * Строка прибора автозаписи. Печатается всегда — см. [autoSavedCount].
     *
     * «Повтор» здесь означает ровно одно: память отказала дословному совпадению
     * и новой записи не появилось. Это не ошибка и не потеря — лежащей записи
     * засчитано обращение. Число растёт, когда человек повторяет одну и ту же
     * фразу, и это само по себе показание.
     */
    private fun autoSaveLine(): String =
        "В память само: записей $autoSavedCount · повторов $autoSavedRepeats" +
            "\n" + (correctionLine ?: "Поправка: в этом разговоре ничего не снято")

    private fun renderMetricsPanel() {
        val zone = watchdog.zone.value
        val power = watchdog.power.value

        val charge = if (power.percentKnown) "${power.percent}%" else "?"
        val plug = if (power.charging) " (заряжается)" else ""
        // Температура печатается по тому же правилу, что и заряд строкой выше:
        // «?» вместо числа, когда показания в сообщении не было. Ноль на этом
        // месте читался бы как настоящие 0.0 °C и был бы неотличим от
        // холодного телефона — то есть врал бы в благополучную сторону ровно
        // там, где смотрят на перегрев. Что именно молчит, разбирается по
        // строке наблюдения за зоной внутри шторки.
        val temp = if (power.temperatureKnown) "${fmt1(power.temperatureCelsius)}°C" else "?"
        val hardware = "Зона: ${zoneLabel(zone)} · батарея $charge$plug · $temp\n" +
            // Жизнь агента — под строкой железа и всегда на виду, по той же
            // причине: кома, увиденная только в раскрытой шторке, не увидена.
            AgentLife.line(
                alive = AgentService.alive.value,
                record = AgentLife.read(applicationContext),
                batteryOptimized = AgentLife.batteryOptimized(applicationContext),
                failure = bodyFailure,
            )
        // Отчего прерывалась жизнь (ComaCause) — в шторке, группой «Комы»: на
        // главном экране счёт подъёмов виден всегда, а ряд ком в несколько
        // строк отнимал бы место у поля разговора, которое снизу и так
        // закрывает клавиатура.
        binding.textHardware.text = hardware

        // Внутрь шторки — всё, что нужно при разборе. Строка железа выше сюда
        // больше не входит: она обязана быть видна независимо от того,
        // раскрыта шторка или нет.
        //
        // ГРУППЫ РАЗДЕЛЕНЫ ЧЕРТОЙ, у каждой короткий заголовок, чтобы в
        // длинной шторке было видно, где что. ГРАНИЦА ПРОВЕДЕНА НЕ ПО ТЕМАМ.
        // Деление по темам (память, скорость, модель) разлучило бы строки, которые стоят
        // рядом затем, чтобы сверять друг друга: "Лента" и "Лента на диске"
        // интересны разницей между тем, что в памяти процесса, и тем, что
        // переживёт перезапуск, а наблюдение за зоной и опрос источников — тем,
        // сходятся ли подписка и прямой опрос. Поэтому группы отвечают на
        // разные вопросы: что останется от разговора, чем он считается, чем
        // меряется железо.
        //
        // Строка ленты стоит ВЫШЕ чисел прогона намеренно: она отвечает на
        // вопрос "сколько разговора ещё поместится", и увидеть её надо до
        // того, как упрёшься. Это и определило порядок групп. Считается при
        // каждой отрисовке, а не хранится отдельной переменной, как соседи:
        // она целиком выводится из ленты, и второе место, где она может
        // разойтись с лентой, заводить незачем.
        val metrics = SpannableStringBuilder()
        val metricRules = mutableListOf<Int>()
        // Пустая группа не оставляет ни черты, ни заголовка, ни пустой строки:
        // черта над пустотой читалась бы как "здесь что-то не напечаталось".
        fun group(title: String, vararg lines: String?) {
            val present = lines.filterNotNull()
            if (present.isEmpty()) return
            if (metrics.isNotEmpty()) {
                // Пустой абзац между группами: на нём и лежит черта, по его
                // центру. Это и есть воздух — вплотную к строкам черта
                // читается как край текста, а не как граница.
                metrics.append("\n")
                metricRules += metrics.length
                metrics.append("\n")
            }
            val titleStart = metrics.length
            metrics.append(title)
            metrics.setSpan(StyleSpan(Typeface.BOLD), titleStart, metrics.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            metrics.append("\n")
            metrics.append(present.joinToString("\n"))
        }
        group(
            "Лента и точки",
            journalLine(), journalDiskLine, journalRestoreLine,
            checkpointDiskLine, checkpointActionLine, engineReturnLine,
            // Автозапись стоит в одной группе с лентой, а не с числами прогона:
            // она описывает разговор целиком и живёт столько же, сколько он.
            autoSaveLine(),
        )
        // Строки о себе печатаются числом, а тексты открываются по ссылке в
        // конце строки: целиком они занимали полэкрана (см. showBuildSelfDialog).
        // Ссылка — в конце первой строки: за ней может стоять строка о сбое
        // чтения нажитого, и ссылка в её конце читалась бы как относящаяся к ней.
        val buildSelfLinked = ::llmEngine.isInitialized && llmEngine.buildSelfLines.isNotEmpty()
        val buildSelf = buildSelfLine?.let {
            if (!buildSelfLinked) return@let it
            val head = it.substringBefore('\n')
            val tail = it.substringAfter('\n', missingDelimiterValue = "")
            head + BUILD_SELF_LINK + (if (tail.isEmpty()) "" else "\n$tail")
        }
        // Накладка читается у движка при каждом показе, а не берётся из
        // запомненной при загрузке экраном: модель перезагружает и тело агента
        // (ночная накладка, AgentService.loadForNight), и запомненная строка
        // показывала бы прошлую загрузку. До первой загрузки экраном — пусто.
        val adapterNow = adapterLine?.let { llmEngine.getAdapterReport() }
        // Выключатель склейки — ссылкой в конце строки, как «показать» у строк
        // о себе: склейка меняет ответы, и включает её человек.
        val chunkStore = RecordChunkStore.get(applicationContext)
        val spliceLink = if (chunkStore.on) SPLICE_OFF_WORD else SPLICE_ON_WORD
        val spliceLine = (if (chunkStore.on) "Склейка записей: включена" else "Склейка записей: выключена") + " — $spliceLink"
        val chunksNight = chunkStore.nightLine ?: "Куски ночи: ещё не собирала"
        // Шаблон — у движка, общего с телеграмом: строка сверяет запросы обоих.
        val templateLine = if (::llmEngine.isInitialized) llmEngine.templateLine else null
        // Потоки на выдачу — ссылкой «сменить», как склейка: число ищется
        // замером по строке «выдача … ток/с» (llm.GenerationThreads, зачем).
        val genChosen = GenerationThreads.get(applicationContext)
        val genActual = if (::llmEngine.isInitialized) llmEngine.generationThreadsNow() else 0
        val genLine = GenerationThreads.line(genChosen, genActual) + " — $GEN_THREADS_WORD"
        group("Движок и стена", engineParamsLine, genLine, adapterNow, promptCacheLine, templateLine, buildSelf, turns.wallChangeLine, spliceLine, chunksNight)
        run {
            val at = metrics.lastIndexOf(genLine)
            if (at >= 0 && ::llmEngine.isInitialized) {
                val end = at + genLine.length
                metrics.setSpan(
                    object : ClickableSpan() {
                        override fun onClick(widget: View) {
                            val next = GenerationThreads.next(GenerationThreads.get(applicationContext))
                            // Движок ждёт конца идущей генерации — не на главном потоке.
                            lifecycleScope.launch(Dispatchers.IO) {
                                llmEngine.setGenerationThreads(next)
                                withContext(Dispatchers.Main) { renderMetricsPanel() }
                            }
                        }
                        override fun updateDrawState(ds: TextPaint) {
                            ds.color = colorRecordsLink
                            ds.isUnderlineText = false
                        }
                    },
                    end - GEN_THREADS_WORD.length, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
        run {
            val at = metrics.lastIndexOf(spliceLine)
            if (at >= 0) {
                val end = at + spliceLine.length
                metrics.setSpan(
                    object : ClickableSpan() {
                        override fun onClick(widget: View) {
                            chunkStore.on = !chunkStore.on
                            renderMetricsPanel()
                        }
                        override fun updateDrawState(ds: TextPaint) {
                            ds.color = colorRecordsLink
                            ds.isUnderlineText = false
                        }
                    },
                    end - spliceLink.length, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
        if (buildSelf != null && buildSelfLinked) {
            val end = metrics.lastIndexOf(BUILD_SELF_LINK) + BUILD_SELF_LINK.length
            val start = end - BUILD_SELF_LINK_WORD.length
            metrics.setSpan(
                object : ClickableSpan() {
                    override fun onClick(widget: View) = showBuildSelfDialog()
                    override fun updateDrawState(ds: TextPaint) {
                        ds.color = colorRecordsLink
                        ds.isUnderlineText = false
                    }
                },
                start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        // Числа прогона — своя группа «Ход»: после ответа их приходит больше
        // десятка строк, и слитые с параметрами движка они превращали шторку в
        // простыню. Параметры отвечают на "с чем запущено", прогон — на "как
        // прошло"; это разные вопросы и разная свежесть.
        // Сверка и эхо стоят в группе «Ход», за числами прогона: обе живут один
        // ход и стираются вместе с ним — сверка проверяет записи, ушедшие в
        // модель на этом ходе, эхо — её ответ.
        // Ссылка на собранную реплику стоит в ОДНОЙ группе с числами прогона
        // и последней строкой в ней: числа называют состав запроса, ссылка
        // открывает сам текст, о котором они говорят. Разлучать их чертой
        // значило бы развести вопрос и ответ на него.
        //
        // Печатается ВСЕГДА, включая случай «реплики ещё не было»: прибор,
        // появляющийся только при удаче, неотличим от неработающего. Поэтому
        // строка-заглушка говорит словами, почему показывать нечего.
        //
        // Начало участка вычисляется вычитанием, а не запоминается до вызова:
        // group дописывает разделитель между группами, поэтому длина ДО вызова
        // началом строки не является. Верно это ровно потому, что строка в
        // группе последняя.
        val composedLine = composedContentLine()
        // Эхо считается по ленте при каждой отрисовке, как строка ленты, —
        // второго места, где оно может разойтись с лентой, нет (см. EchoCheck).
        val echoLine = EchoCheck.meter(EchoCheck.ofLast(journal.history())) +
            "\n" + com.uroboros.llm.EchoForecast.screen.summary()
        // Касания — рядом с кругом: круг говорит, откуда записи, касания — кому
        // из них засчитан интерес владельца. Строка лежит у посредника, а не
        // полем экрана, и потому переживает пересоздание экрана (см.
        // TrustedMediator.touchesLine).
        val touchesLine = mediator.touchesLine ?: "Касания: в этом запуске ответа ещё не было"
        // Нажитое о себе — сразу за касаниями: из них оно и считается.
        val selfLeader = selfLeaderLine ?: "Нажитое о себе: ещё не прочитано"
        val passportMeter = passportLine ?: "Паспорт: ещё не прочитан"
        val mirror = mirrorLine ?: "Зеркало: ещё не прочитано"
        val conclusions = conclusionsLine ?: "Выводы: ещё не прочитано"
        // Зеркало в отборе и облако печатаются всегда: пустая строка на экране
        // не отличалась бы от сломанного прибора.
        // Строки хода живут, пока открыт экран: после выгрузки или возврата в
        // приложение экран создаётся заново, и они пусты, хотя ход был. Адрес
        // пересчитывается по ленте (Coordinates.lastRibbonAddress), а числа
        // хода — сколько снято, веса облака — не восстановить, и строка так и
        // говорит. Пуста строка и в начале нового хода: прежние числа стёрты
        // (clearRunMetrics), адрес пока показан от последнего хода ленты.
        val ribbonAddress = if (mirrorSelectionLine != null && cloudLine != null) null else
            Coordinates.lastRibbonAddress(journal.history().map { it.question to it.at }, System.currentTimeMillis())
        val lostNote = ribbonAddress?.let {
            "чисел хода на экране нет · адрес последнего хода ленты — " +
                Coordinates.addressLabel(it) + " (пересчитан по ленте)"
        } ?: "в ленте нет хода с вопросом владельца"
        val mirrorSelection = mirrorSelectionLine ?: "Зеркало в отборе: $lostNote"
        val cloud = cloudLine ?: "Облако адреса: $lostNote"
        val drift = driftLine ?: "Дрейф: чисел хода на экране нет"
        val portraitMeter = portraitLine ?: "О собеседнике: чисел хода на экране нет"
        val nameMeter = nameLine ?: "Имя собеседника: чисел хода на экране нет"
        val recordsSources = recordsSourcesLine ?: DolmenCircle.SOURCES_LOST
        // Строка таблицы глаголов печатается всегда: по ней и разворот, и лицо
        // глаголов на -у/-ю в адресе (nav.RetellHolder.meterLine).
        group(
            "Память", recordsQuestionsLine, circleLine, meaningLine ?: "Смысл: чисел хода на экране нет",
            windowMapLine ?: "Карта окна: чисел хода на экране нет",
            crossChannelLine ?: "Между каналами: чисел хода на экране нет", recordsSources, mirrorSelection, drift, portraitMeter,
            nameMeter, RetellHolder.meterLine(), LemmaHolder.meterLine(), MeaningHolder.meterLine(),
            edgesLine ?: "Края разговоров: чисел хода на экране нет", cloud,
            touchesLine, selfLeader, passportMeter,
        )
        // Портрет — отдельной группой: здесь видно, что прошло отбор портрета
        // и откуда (давность, касания, архив); в раскрытом списке хода — что
        // из этого ушло модели.
        portraitShown?.let { group("Портрет собеседника", *it.toTypedArray()) }
        // Инициатива — сразу за «Первым:»: та пишет, когда владелец молчит,
        // эта говорит, у кого ход, когда он пишет. Считается по ленте при каждой
        // отрисовке, как эхо (см. InitiativeHolder).
        val initiativeHolderLine = InitiativeHolder.meter(InitiativeHolder.read(journal.history()))
        // Голос — тоже про ход: показание последнего озвученного ответа,
        // выключенный/недокачанный — причина строкой (как «Взгляд: чисел нет»).
        // Ссылка в конце — по образцу склейки: включить/выключить/скачать.
        val voiceMeter = AgentVoice.line(this) + " — " + when {
            !AgentVoice.enabled(this) -> VOICE_ON_WORD
            !VoiceStore.downloaded(this) -> VOICE_DOWNLOAD_WORD
            else -> VOICE_OFF_WORD
        }
        val telegramVoiceOn = ChatPrefs.voiceReplies(this)
        val telegramVoiceMeter = "Голосовые ответы Telegram: " +
            (if (telegramVoiceOn) "включены" else "выключены") + " — " +
            (if (telegramVoiceOn) TG_VOICE_OFF_WORD else TG_VOICE_ON_WORD)
        val recognizer = SpeechOnPhone.current(this)
        val speechMeter = "Распознавание речи · ${recognizer.label} — изменить"
        val whisperMeter = when {
            SpeechOnPhone.busy() -> "Слух · подготовка распознавателя"
            recognizer == SpeechMode.WHISPER -> WhisperStore.line(this)
            SpeechOnPhone.installed(this) -> "Слух · TinyASR на телефоне"
            else -> "Слух · выберите язык TinyASR ещё раз для загрузки файлов"
        }
        group(
            "Сны, любопытство, зеркало",
            dreamsLine, recallLine, mirror, conclusions, curiosityLine(), curiosityAskMeter(),
            deskLine ?: "Доска: ещё не прочитано", deskReason,
            if (boardAllowed()) curiosityFollowUps.mirrorLine() else "Обещания · жду допуска к доске",
            AgentService.initiativeLine.value, *AgentService.initiativeTallyLines.value.toTypedArray(),
            initiativeHolderLine, selfStateLine,
            gapsLine ?: "Пробелы: чисел хода на экране нет",
            dreamInMirrorLine ?: "Сон в зеркале: в этом запуске хода ещё не было",
        )
        group(
            "Ход", lastMetricsLine, recordsLine ?: "Записи: чисел хода на экране нет", echoLine, interceptMeter(),
            selfClaimLine ?: "Выдумки: чисел хода на экране нет",
            glanceLine ?: "Взгляд: чисел хода на экране нет",
            voiceMeter, telegramVoiceMeter, speechMeter, whisperMeter,
            SpeechOnPhone.lastWhisper, SpeechOnPhone.lastTiny, SpeechOnPhone.lastProbe,
            WordDamageHolder.meterLine(), disputeNoticeLine,
            foreignSpeechLine ?: "Чья речь: чисел хода на экране нет",
            prochnostLine ?: "Прочность: чисел хода на экране нет",
            razvilkaLine ?: "Развилка: чисел хода на экране нет", composedLine,
        )
        val composed = lastComposedContent
        if (composed != null) {
            val start = metrics.length - composedLine.length
            metrics.setSpan(
                object : ClickableSpan() {
                    override fun onClick(widget: View) = showComposedContentDialog(composed)
                    override fun updateDrawState(ds: TextPaint) {
                        ds.color = colorRecordsLink
                        ds.isUnderlineText = false
                    }
                },
                start, metrics.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        // Ссылка голоса — последним словом строки, как у склейки: действие
        // одно и зависит от состояния (включить / скачать / выключить).
        run {
            val at = metrics.lastIndexOf(voiceMeter)
            if (at >= 0) {
                val end = at + voiceMeter.length
                metrics.setSpan(
                    object : ClickableSpan() {
                        override fun onClick(widget: View) {
                            when {
                                !AgentVoice.enabled(this@MainActivity) -> {
                                    AgentVoice.toggle(this@MainActivity)
                                    refreshWallAfterVoiceChange()
                                }
                                !VoiceStore.downloaded(this@MainActivity) -> downloadVoiceModel()
                                else -> {
                                    AgentVoice.toggle(this@MainActivity)
                                    refreshWallAfterVoiceChange()
                                }
                            }
                            renderMetricsPanel()
                        }
                        override fun updateDrawState(ds: TextPaint) {
                            ds.color = colorRecordsLink
                            ds.isUnderlineText = false
                        }
                    },
                    end - voiceLinkWord(voiceMeter).length, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
        // Отдельное разрешение Telegram не меняет переключатель голоса в приложении.
        run {
            val at = metrics.lastIndexOf(telegramVoiceMeter)
            if (at >= 0) {
                val end = at + telegramVoiceMeter.length
                val linkLength = telegramVoiceMeter.substringAfterLast(" — ").length
                metrics.setSpan(
                    object : ClickableSpan() {
                        override fun onClick(widget: View) {
                            ChatPrefs.toggleVoiceReplies(this@MainActivity)
                            renderMetricsPanel()
                        }
                        override fun updateDrawState(ds: TextPaint) {
                            ds.color = colorRecordsLink
                            ds.isUnderlineText = false
                        }
                    },
                    end - linkLength, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
        val speechAt = metrics.lastIndexOf(speechMeter)
        if (speechAt >= 0) {
            metrics.setSpan(
                object : ClickableSpan() {
                    override fun onClick(widget: View) = chooseSpeech()
                    override fun updateDrawState(ds: TextPaint) {
                        ds.color = colorRecordsLink
                        ds.isUnderlineText = false
                    }
                },
                speechAt, speechAt + speechMeter.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        // Ссылка слуха: есть, только пока модели слов нет и она не качается.
        run {
            val at = metrics.lastIndexOf(whisperMeter)
            if (at >= 0 && whisperMeter.endsWith(WhisperStore.LINK_WORD)) {
                val end = at + whisperMeter.length
                metrics.setSpan(
                    object : ClickableSpan() {
                        override fun onClick(widget: View) = downloadWhisperModel()
                        override fun updateDrawState(ds: TextPaint) {
                            ds.color = colorRecordsLink
                            ds.isUnderlineText = false
                        }
                    },
                    end - WhisperStore.LINK_WORD.length, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
        group(
            "Комы",
            AgentLife.comaLines(applicationContext) + "\n" + AgentLife.hangLine() + "\n" + MemoryWatch.meterLine(applicationContext),
            // Простои процесса (safety.StallWatch): кома — процесс умер, простой — жил, но не шёл.
            StallWatch.meterLine(applicationContext),
            // Экран суда (memory.judge.CourtScreen) — ответ на простои при суде, самостоятельном и по кнопке.
            CourtScreen.line(AgentService.courtScreen.value, ::fmtMoment),
            JudgeRunStatus.line(
                applicationContext, AgentService.state.value is AgentService.RunState.Running, ::fmtMoment,
            ).orEmpty(),
            MoveState.meterLine(applicationContext),
        )
        // Сводка и подробности берутся из одного снимка. Сама история форматируется по нажатию.
        val home = runCatching { HomeSource(HomeEventStore(applicationContext).read(), ::zoneLabel, ::fmtMoment) }
        val homeLink = "показать события"
        val source = home.getOrNull()
        group(
            "Сторож",
            // Наблюдение за зоной стоит последним: смотрят на него не при
            // каждом ответе, а когда показания железа выглядят странно.
            // Печатается ВСЕГДА, включая случай "событий не было": прибор,
            // молчащий при нуле, неотличим от неподключённого.
            watchdog.formatZoneObservation(::zoneLabel),
            home.fold(
                { it.line(System.currentTimeMillis()) + if (it.hasEvents) " · $homeLink" else "" },
                { "Дом: запись не прочиталась — ${it.javaClass.simpleName}" },
            ),
        )
        if (source != null && source.hasEvents) {
            metrics.setSpan(
                object : ClickableSpan() {
                    override fun onClick(widget: View) {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("Дом · события телефона")
                            .setMessage(source.history())
                            .setPositiveButton("Закрыть", null)
                            .show()
                    }
                    override fun updateDrawState(ds: TextPaint) {
                        ds.color = colorRecordsLink
                        ds.isUnderlineText = false
                    }
                },
                metrics.length - homeLink.length, metrics.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        for (start in metricRules) {
            metrics.setSpan(
                RecordRuleSpan(colorRecordRule, start, ruleThickness, centered = true),
                start, metrics.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        binding.textMetrics.text = metrics
    }

    /**
     * Доска для агента (llm.Glance): выжимка шторки, по строке на то, о чём
     * спрашивают чаще всего. Числа берутся из тех же мест, что и шторка, —
     * сверка ответа агента со шторкой сверяет одни и те же величины; строки
     * короче шторочных намеренно, почему — у llm.Glance.
     *
     * Строка ленты — та же, что в шторке ([journalLine]): она и так коротка.
     * Скорость — прошлого хода, другой нет. Записи памяти считаются в базе
     * при каждом взгляде; не прочитались — строки нет.
     */
    private suspend fun deskSummary(): String {
        val records = runCatching {
            withContext(Dispatchers.IO) { MemoryDatabase.getInstance(applicationContext).stickerDao().count() }
        }.getOrNull()
        // Доска одна с телеграмом (GlanceDesk); здесь — место владельца.
        return GlanceDesk.of(
            GlanceDesk.Readings(
                body = BodyLine.of(watchdog.power.value, watchdog.zone.value),
                ribbon = journalLine(),
                model = "Модель: ${processObjects.loadedModelName ?: "?"}, контекст $CONTEXT_SIZE",
                records = records,
                speed = lastSpeed,
                // Обещания — строками доски (Desk.forAgent); сбой сборки сказан словами.
                promises = runCatching { deskView.forAgent() }
                    .getOrElse { listOf("Обещания мне сейчас не видны: доска не собралась.") } +
                    listOfNotNull(processObjects.search.deferredProgress()?.line),
            ),
            GlanceDesk.Trust.OWNER,
        )
    }

    /** Скорость выдачи прошлого хода для доски агента ([deskSummary]); null — не было. */
    private var lastSpeed: String? = null

    /**
     * Подпись к ссылке на собранную реплику — или объяснение, почему её нет.
     *
     * Длина названа в знаках, а не в токенах: пересчёт знаков в токены мы не
     * умеем, движок отдаёт настоящее число только по итогам прогона. На
     * экране рядом стоит «Токенов: запрос N» от движка, и числа эти РАЗНЫЕ по
     * смыслу — здесь одна реплика, там весь запрос со стеной и лентой.
     */
    /**
     * Строки о себе, которые код добавил к стене при этой загрузке, — целиком.
     * В шторке от них остаётся число (см. LlmEngine.getBuildSelfReport).
     * Нажитое о себе здесь не показывается: его строки видны в разделе
     * памяти, откуда они пришли.
     */
    private fun showBuildSelfDialog() {
        val lines = llmEngine.buildSelfLines
        AlertDialog.Builder(this)
            .setTitle("О себе от сборки")
            .setMessage(lines.joinToString("\n\n"))
            .setPositiveButton("Закрыть", null)
            .show()
    }

    /**
     * Строка «Перехват:» для «Подробно». Печатается всегда: прибор, молчащий
     * при нуле, неотличим от неподключённого. Подробности хода (без каких
     * ходов, сколько шла вторая попытка) живут только в памяти экрана; после
     * его пересоздания остаётся то, что лежит в ленте, — отброшенный ответ.
     */
    private fun interceptMeter(): String {
        interceptLine?.let { return it }
        val last = journal.history().lastOrNull() ?: return "Перехват: ответа ещё нет"
        val rejected = last.rejected ?: return "Перехват: на последнем ходе не было"
        return "Перехват: был на последнем ходе (подробности на экране не сохранились) · " +
            "отброшено: «${oneLine(rejected)}»"
    }

    /** Строка перехвата по исходу хода; null у [intercept] — перехвата не было. */
    private fun interceptLineOf(
        intercept: AnswerLadder.Intercept?,
        rejected: String?,
        hidden: ConversationJournal.Hidden? = null,
    ): String {
        if (intercept == null) return "Перехват: на этом ходе не было"
        val tokens = intercept.secondTokens?.let { "$it ток." } ?: "токенов движок не назвал"
        val cause = when (val c = intercept.cause) {
            // Номера ходов — как на экране, с единицы.
            is AnswerLadder.Cause.Repeat ->
                "повтор «${c.sentence}» → вторая попытка без " + listOfNotNull(
                    c.without.takeIf { it.isNotEmpty() }?.sorted()?.joinToString(", ", prefix = "ходов ") { (it + 1).toString() },
                    c.withoutRecall.takeIf { it.isNotEmpty() }?.let { "записей своей речи: ${it.size}" },
                ).joinToString(" и ")
            is AnswerLadder.Cause.Damage ->
                "порча слов «${c.words.joinToString(", ")}» → повторная выборка"
            is AnswerLadder.Cause.Mirror ->
                "зеркало «${c.sentence}» → вторая попытка, DRY против реплики"
            is AnswerLadder.Cause.Appropriated ->
                "чужое «я» «${c.sentence}» → вторая попытка, DRY против ваших слов из записей"
        }
        // Что тогда значат время и токены — у AnswerLadder.Intercept.secondGlanced.
        val look = if (intercept.secondGlanced) " · вторая глянула на приборы" else ""
        val head = "Перехват: $cause$look · ${"%.1f".format(intercept.secondMs / 1000.0)} с, $tokens"
        val secondFaults = buildList {
            if (intercept.secondRepeats) add("тоже повтор")
            if (intercept.secondMirrors) add("тоже зеркало")
            if (intercept.secondAppropriates) add("тоже чужое «я»")
            if (intercept.secondDamage.isNotEmpty()) add("порча «${intercept.secondDamage.joinToString(", ")}»")
        }.joinToString(", ")
        val third = intercept.third
        if (third != null) {
            val list = third.variants.mapIndexed { i, (v, why) ->
                "№${i + 1} «${oneLine(v)}» — ${why ?: "годен"}"
            }.joinToString("; ").ifEmpty { "вариантов нет" }
            val thirdTokens = third.tokens?.let { "$it ток." } ?: "токенов движок не назвал"
            val dry = if (third.dryFed > 0) "DRY видел ${third.dryFed} ток. прошлых ответов" else "DRY прошлых ответов НЕ видел"
            val thirdHead = "$head · вторая: $secondFaults → три варианта · " +
                "${"%.1f".format(third.ms / 1000.0)} с, $thirdTokens, $dry · $list"
            if (third.hidden) {
                // Варианты уже в строке выше; здесь — первый ответ и вторая попытка.
                val earlier = hidden?.rejected?.take(2)?.joinToString("; ") { "${it.label} «${oneLine(it.text)}»" }
                return "$thirdHead · годного нет — ход скрыт от агента, на экране заглушка" +
                    (earlier?.let { " · отброшено: $it" } ?: "")
            }
            return if (third.chosen != null) {
                val pick = third.sentenceNumber?.let { "сохранено предложение из варианта №$it" } ?: "взят годный"
                "$thirdHead · $pick · отброшено: «${oneLine(rejected ?: "")}»"
            } else {
                val kept = if (intercept.replaced) "оставлена вторая, с пометкой" else "оставлен первый ответ"
                val why = if (third.end == GenerationEnd.COMPLETED) "годного нет" else "выдача не дошла до конца"
                "$thirdHead · $why — $kept"
            }
        }
        if (!intercept.replaced) {
            val why = when {
                secondFaults.isNotEmpty() -> "вторая не лучше: $secondFaults"
                else -> when (intercept.secondEnd) {
                    GenerationEnd.WATCHDOG_CRITICAL, GenerationEnd.WATCHDOG_TIMEOUT -> "оборвана сторожем"
                    GenerationEnd.CANCELLED, GenerationEnd.STOPPED_BY_CALLER -> "остановлена"
                    GenerationEnd.ENGINE_ERROR -> "сбой движка"
                    GenerationEnd.COMPLETED -> "пустая"
                    else -> "неясно, чем кончилась"
                }
            }
            return "$head · не заменила ($why) — оставлен первый ответ"
        }
        intercept.sentenceSource?.let { return "$head · вторая попытка — $secondFaults · ${it.note}" }
        if (intercept.letterRestored) return "$head · во второй попытке восстановлена буква по реплике автора"
        val again = if (secondFaults.isNotEmpty()) " · вторая: $secondFaults — оставлена" else ""
        return "$head$again · отброшено: «${oneLine(rejected ?: "")}»"
    }

    // Ответ в строке прибора — в одну строку: переводы строк разорвали бы её.
    private fun oneLine(text: String): String = text.trim().replace(Regex("\\s+"), " ")

    private fun composedContentLine(): String {
        val content = lastComposedContent
            ?: return "Реплика: на этом запуске ещё не собиралась"
        return "Показать реплику целиком (${content.length} зн.)"
    }

    /**
     * Реплика пользователя, ушедшая в движок, — целиком и дословно.
     *
     * ЗАЧЕМ ОТДЕЛЬНОЕ ОКНО, А НЕ СТРОКА В ПАНЕЛИ. Реплика бывает в тысячи
     * знаков; вывалив её в шторку, мы утопили бы в ней все остальные
     * показания. Смотрят на неё по поводу, а не при каждом ответе.
     *
     * ЧЕГО ЭТО ОКНО НЕ ПОКАЗЫВАЕТ, и это сказано в нём самом, а не только
     * здесь: системной стены (ставится отдельно — при загрузке модели и при
     * смене на лету) и
     * прошлых ходов ленты (уходят своими сообщениями). Поэтому число знаков
     * здесь МЕНЬШЕ того, что движок называет размером запроса, и сверять их
     * между собой нельзя.
     *
     * Текст не режется и не причёсывается: смысл прибора в том, что показано
     * ровно ушедшее. Длинное окно прокручивается само.
     */
    private fun showComposedContentDialog(content: String) {
        AlertDialog.Builder(this)
            .setTitle("Реплика, ушедшая в модель")
            .setMessage(
                "Ниже — то, что ушло в движок на этом ходе. Если были записи " +
                    "памяти, первым идёт вспоминание агента — записи его голосом, " +
                    "отдельным сообщением. За ним реплика пользователя целиком: " +
                    "пометка об ответе без опоры (если была), блок сверки, вопрос — " +
                    "через пустую строку.\n\n" +
                    "ЭТО НЕ ВЕСЬ ЗАПРОС. Здесь нет системной стены: она ставится " +
                    "отдельно при загрузке модели и может смениться на лету, без " +
                    "перезагрузки модели. Нет и прошлых ходов разговора: " +
                    "они уходят в движок своими сообщениями. Поэтому знаков здесь " +
                    "меньше, чем говорит счётчик размера запроса.\n\n" +
                    "— — —\n\n" +
                    content
            )
            .setPositiveButton("Закрыть", null)
            .show()
    }

    /**
     * Ход текущей работы отдельной строкой вне шторки.
     *
     * Отделено от панели метрик намеренно. Обсчёт длинного запроса идёт
     * минутами, и всё это время строка процентов — единственное, что отличает
     * работающую программу от зависшей. Убери она под свёрнутую шторку, и
     * человек остался бы перед неподвижным экраном.
     *
     * null прячет строку целиком: пустая строка занимала бы место и читалась
     * бы как «что-то сломалось и не написало».
     */
    /**
     * Дождаться, пока разбор уступит разговору и отпустит модель. По пределу
     * [JUDGE_YIELD_WAIT_MS] ответ идёт как есть: ждать дольше потолка сторожа
     * значит, что прогон завис, и ответ не должен висеть вместе с ним.
     */
    private suspend fun awaitJudgeYield() {
        showProgress("Разбор памяти уступает разговору…")
        withTimeoutOrNull(JUDGE_YIELD_WAIT_MS) {
            AgentService.state.first { it !is AgentService.RunState.Running }
            while (llmEngine.activity.busy) delay(200)
        }
        showProgress("Идёт генерация...")
    }

    private var turnProgress: String? = null

    private fun showProgress(text: String?) {
        turnProgress = text
        renderProgress()
    }

    private fun renderProgress() {
        // Замок хода один. Если его держит не экран, а наш ход уже нажат
        // (turnProgress), то наш ход стоит в очереди и не генерирует:
        // «Идёт генерация…» было бы неправдой. Веб-поиск замка не берёт, его
        // строка остаётся как есть.
        val other = turns.holder.value?.takeIf { it.who != TurnHolder.SCREEN }
        val web = journal.pendingWeb?.progress
        val text = if (other != null) {
            val line = other.line(waiting = turnProgress != null) {
                SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(it))
            }
            if (web != null) "$line\n$web" else line
        } else {
            turnProgress ?: web
        }
        if (text == null) {
            binding.textProgress.visibility = View.GONE
            binding.textProgress.text = ""
        } else {
            binding.textProgress.visibility = View.VISIBLE
            binding.textProgress.text = text
        }
    }

    private fun ownerSearch(text: String) = SearchCommand.fromOwnerWords(
        text, journal.recentWebQuery, refreshOffered = SearchIntent.recent(journal.refreshOfferedAt),
    )

    private fun submitWebSearch(command: SearchCommand, question: String) {
        val progress = when (command) {
            is SearchCommand.Find -> "Ищу в интернете…"
            SearchCommand.Refresh -> "Обновляю источники…"
            is SearchCommand.AutoRefresh -> "Проверяю автообновление…"
            SearchCommand.Last -> "Читаю последний результат…"
            SearchCommand.History -> "Читаю историю поиска…"
            is SearchCommand.Deferred -> "Ставлю поиск в расписание…"
        }
        val feed = journal
        val turn = feed.beginWebTurn(question, progress, (command as? SearchCommand.Find)?.query) ?: return
        setDetailsExpanded(false)
        backToConversation()
        renderProgress()
        val ownerPresent: () -> Boolean = if (command == SearchCommand.AutoRefresh.Enable) {
            { presenceLock.isUnlocked }
        } else {
            { false }
        }
        lifecycleScope.launch {
            processObjects.search.fromApp(command, ownerPresent) { reply ->
                val offeredAt = if (reply.offersRefresh) System.nanoTime() else null
                feed.finishWebTurn(turn, reply.chatText, reply.sourceUrls, offeredAt, reply.screenLead)
            }
        }
    }

    /**
     * Открытие ссылки из чата приложения: ход в ленте как у веб-поиска, ответ —
     * пересказ страницы (или причина отказа). Ссылка без сопроводительных слов
     * читается вопросом по умолчанию; слова вокруг ссылки становятся вопросом.
     *
     * Голый домен без схемы («nplus1.ru») ссылкой здесь не считается — см.
     * LinkFollow.plainTextUrl.
     */
    private fun submitLinkOpen(url: String, message: String) {
        val feed = journal
        val turn = feed.beginWebTurn(message, "Открываю ссылку…") ?: return
        setDetailsExpanded(false)
        backToConversation()
        renderProgress()
        lifecycleScope.launch {
            val reply = processObjects.search.followLink(
                LinkOrigin.APP, url, question = LinkFollow.question(message, url),
            )
            feed.finishWebTurn(turn, reply.chatText, reply.sourceUrls, lead = reply.screenLead)
        }
    }

    // Строка выбора владельца остаётся только в ленте. Поздний ответ Termux
    // не должен вернуть её после очистки разговора или удаления результата.
    private fun apkStatus(name: String, status: String, start: Boolean = false) {
        journal.showTask("apk:$name", "Собрать APK · Расходы", status, updateOnly = !start)
    }

    private fun archiveAction(apkName: String? = null, action: suspend () -> Unit) {
        lifecycleScope.launch {
            apkName?.let { apkStatus(it, "Проверяю условия сборки…", start = true) }
            try {
                checkArchiveAccess()
                action()
            } catch (e: CancellationException) {
                apkName?.let { apkStatus(it, "Ожидание прервано. Проверьте «Загрузки».") }
                throw e
            } catch (e: Exception) {
                val reason = e.message ?: e.javaClass.simpleName
                apkName?.let {
                    val detail = if (e is IllegalStateException) reason.take(300) else "Проверьте Termux и доступ к «Загрузкам»."
                    apkStatus(it, "Не удалось выдать APK. $detail")
                }
                Toast.makeText(this@MainActivity, "Архив Кузницы: $reason",
                    Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun checkArchiveAccess() {
        check(!EmergencyStop.isActive() && MoveState.holdReason(this) == null &&
            watchdog.zone.value != SafetyZone.CRITICAL) { "Работа с файлами остановлена" }
    }

    private var deferredSearchJob: Job? = null

    // При возврате из выбора файла замок мог остаться открытым.
    // Начало показа тоже даёт шанс выдать готовое, без таймера и поиска.
    private fun observeDeferredSearch() = lifecycleScope.launch {
        val inbox = DeferredSearchScheduler(applicationContext)
        val search = processObjects.search
        fun available() = boardVisible && presenceLock.isUnlocked && !turns.busy.value &&
            search.deferredSearchAllowed()
        combine(presenceLock.unlocked, turns.busy, DeferredSearchScheduler.arrivals,
            EmergencyStop.active, watchdog.zone) { open, busy, _, stopped, zone ->
            open && !busy && !stopped && zone != SafetyZone.CRITICAL
        }.collect { ready ->
            if (!ready || !available()) return@collect
            val replies = withContext(Dispatchers.IO) { runCatching { inbox.pendingApp() }.getOrDefault(emptyList()) }
            for (request in replies) {
                if (!available()) break
                val placed = search.placeInApp(request) { answer ->
                    available() && journal.showDeferredSearch(request.id, request.query, answer)
                }
                if (placed) withContext(Dispatchers.IO) { runCatching { inbox.finishApp(request) } }
            }
        }
    }

    // Событие прогона и открытие экрана вместо таймера. Карточка не является
    // сообщением в ленте и не создаёт разрешения на действие.
    private var boardJob: Job? = null
    private var boardVisible = false
    private var boardReady = false
    private var boardLine = ""
    private var offeredCheck: ForgeBoard.Card? = null

    private fun boardAllowed() = boardVisible && presenceLock.isUnlocked &&
        !EmergencyStop.isActive() && MoveState.holdReason(this) == null &&
        watchdog.zone.value == SafetyZone.COMFORT && watchdog.zoneObservation().powerLastAtMs != null &&
        processObjects.forge.observation.value.phase != ForgeTask.Phase.RUNNING

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && boardVisible && !boardReady && boardAllowed()) refreshForgeBoard()
    }

    private fun refreshForgeBoard() {
        boardJob?.cancel()
        forgeBoardRead = false
        boardReady = boardAllowed()
        if (!boardReady) {
            binding.buttonForgeOffer.visibility = View.GONE
            renderDeskOffer()
            return
        }
        boardJob = lifecycleScope.launch {
            try {
                val board = withContext(Dispatchers.IO) { ForgeBoard.load(filesDir) }
                if (!boardAllowed()) return@launch
                boardLine = board.status + board.cards.firstOrNull()?.let { "\n${it.line}" }.orEmpty()
                binding.buttonForgeChecks.text = board.status
                val next = board.cards.firstOrNull()
                val visible = next != null && (next == offeredCheck ||
                    withContext(Dispatchers.IO) { ForgeBoard.claim(next) })
                if (!boardAllowed()) return@launch
                forgeBoardRead = true
                offeredCheck = next.takeIf { visible }
                binding.buttonForgeOffer.visibility = if (visible) View.VISIBLE else View.GONE
                renderDeskOffer()
                if (visible && next != null) {
                    binding.buttonForgeOffer.text = "Кузница · ${next.step.title} →"
                    binding.buttonForgeOffer.setOnClickListener { showForgeCheck(next) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                binding.buttonForgeChecks.text = "Не удалось прочитать проверки Кузницы"
                binding.buttonForgeOffer.visibility = View.GONE
                forgeBoardRead = true
                renderDeskOffer()
            }
        }
    }

    private fun browseForgeChecks() = archiveAction {
        check(boardAllowed()) { "Доска доступна в зоне нормы после завершения прогона" }
        val board = withContext(Dispatchers.IO) { ForgeBoard.load(filesDir) }
        if (!boardAllowed()) return@archiveAction
        if (board.cards.isEmpty()) {
            Toast.makeText(this, board.status, Toast.LENGTH_SHORT).show()
            return@archiveAction
        }
        AlertDialog.Builder(this).setTitle(board.status)
            .setItems(board.cards.map { it.line }.toTypedArray()) { _, i -> showForgeCheck(board.cards[i]) }
            .setNegativeButton("Закрыть", null).show()
    }

    private fun showForgeCheck(card: ForgeBoard.Card) = archiveAction {
        check(boardAllowed()) { "Нет допуска к проверке" }
        if (offeredCheck != card) {
            withContext(Dispatchers.IO) { ForgeBoard.claim(card) }
            if (!boardAllowed()) return@archiveAction
        } else {
            offeredCheck = null
            binding.buttonForgeOffer.visibility = View.GONE
            renderDeskOffer()
        }
        AlertDialog.Builder(this).setTitle(card.step.title)
            .setMessage("${card.label}\n\n${card.step.plan}\n\nОткрытие архива не закрывает проверку.")
            .setNeutralButton("Архив") { _, _ -> showForgeArchive(card.archive()) }
            .setNegativeButton("Позже", null)
            .setPositiveButton("Есть результат") { _, _ -> recordForgeCheck(card) }
            .show()
    }

    private fun recordForgeCheck(card: ForgeBoard.Card) {
        if (!boardAllowed()) return
        val note = android.widget.EditText(this).apply {
            hint = "Что проверили и что получили"
            setSingleLine()
        }
        fun save(passed: Boolean) = archiveAction {
            check(boardAllowed()) { "Нет допуска к записи" }
            val text = note.text.toString()
            withContext(Dispatchers.IO) {
                checkArchiveAccess()
                ForgeBoard.record(card, passed, text)
            }
            Toast.makeText(this, "Результат владельца сохранён в архиве", Toast.LENGTH_SHORT).show()
            refreshForgeBoard()
        }
        AlertDialog.Builder(this).setTitle(card.step.title)
            .setMessage("${card.label}\nЗапишите фактический итог. Это отметка владельца. Код не запускается.")
            .setView(note)
            .setNegativeButton("Отмена", null)
            .setNeutralButton("Ошибка") { _, _ -> save(false) }
            .setPositiveButton("Прошло") { _, _ -> save(true) }.show()
    }

    private fun browseForgeArchive() = archiveAction {
        val history = withContext(Dispatchers.IO) { ForgeArchive.history(filesDir) }
        if (history.isEmpty()) {
            Toast.makeText(this, "В архиве пока нет прогонов", Toast.LENGTH_SHORT).show()
            return@archiveAction
        }
        val stamp = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault())
        val choices = history.map { entry ->
            val name = entry.dir.name
            val date = name.substringBefore('-').toLongOrNull()?.let { stamp.format(Date(it)) } ?: "?"
            "${entry.dir.parentFile?.name} · $date · ${name.takeLast(6)}"
        }
        AlertDialog.Builder(this).setTitle("Прогоны Кузницы")
            .setItems(choices.toTypedArray()) { _, index -> showForgeArchive(history[index]) }
            .setNegativeButton("Закрыть", null).show()
    }

    private fun showForgeArchive(entry: ForgeArchive) = archiveAction {
        val (text, available) = withContext(Dispatchers.IO) {
            entry.describe() to entry.canExport()
        }
        val dialog = AlertDialog.Builder(this).setTitle("Кузница · ${entry.dir.name.takeLast(6)}")
            .setNegativeButton("Закрыть", null)
        if (available) {
            val contents = when {
                entry.isLinked -> "весь изменённый комплект, различия и отчёт"
                entry.isFileRepair -> "копию, различия и краткий отчёт"
                else -> "последний испытанный код и краткий отчёт"
            }
            dialog.setMessage("$text\n\nСохранить в Download $contents? " +
                "Код может содержать ошибки. Логи и переписка останутся на устройстве.")
            dialog.setPositiveButton("Сохранить ZIP") { _, _ -> exportForgeArchive(entry) }
        } else dialog.setMessage("$text\n\nНет итогового файла для выдачи.")
        dialog.show()
    }

    private fun exportForgeArchive(entry: ForgeArchive) =
        saveForgeFile("forge-${entry.dir.parentFile?.name}-${entry.dir.name.takeLast(8)}.zip") { entry.exportZip() }

    // Только из диалога владельца. Согласие на сохранение не разрешает
    // установку, запуск кода или передачу проекта в другой канал.
    private fun offerExpenseProject(project: ExpenseProject) {
        if (!presenceLock.isUnlocked || isToteRunning || EmergencyStop.isActive()) return
        AlertDialog.Builder(this).setTitle("Расходы · Android")
            .setMessage(project.summary + "\n\nВыберите файл для «Загрузок». Переписка в него не войдёт. " +
                "Для APK запущу сборку в подготовленном Termux и подпишу ключом владельца. " +
                "Установка вручную. До окончания сборки оставьте приложение открытым.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить ZIP") { _, _ ->
                if (!presenceLock.isUnlocked || isToteRunning) return@setPositiveButton
                saveForgeFile("forge-expenses-${System.currentTimeMillis()}.zip", ownerOnly = true) {
                    project.zip { path -> assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() } }
                }
            }
            .setNeutralButton("Собрать APK") { _, _ ->
                if (!presenceLock.isUnlocked || isToteRunning) return@setNeutralButton
                saveForgeFile("expenses-${System.currentTimeMillis()}.apk", ownerOnly = true, apk = true) {
                    termuxCompiler.buildExpenseApk(project)
                }
            }.show()
    }

    private fun saveForgeFile(
        name: String, ownerOnly: Boolean = false, apk: Boolean = false, produce: suspend () -> ByteArray,
    ) = archiveAction(apkName = if (apk) name else null) {
        suspend fun allowed() {
            checkArchiveAccess()
            if (ownerOnly) withContext(Dispatchers.Main.immediate) {
                check(presenceLock.isUnlocked && !isToteRunning) { "Сохранение приостановлено" }
                if (apk) check(localProjectSafe()) { "Нужны зона нормы и свободная Кузница" }
            }
        }
        if (apk) {
            allowed()
            apkStatus(name, "Собираю APK в Termux. Оставьте агент открытым. Жду ответ до 225 секунд.")
            Toast.makeText(this, "Собираю APK в Termux. Это может занять несколько минут.", Toast.LENGTH_LONG).show()
        }
        val saved = withContext(Dispatchers.IO) {
            allowed()
            val bytes = produce()
            allowed()
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, if (apk) "application/vnd.android.package-archive" else "application/zip")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = contentResolver
            val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)) {
                "Система отказала в записи"
            }
            try {
                checkNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
                allowed()
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                check(resolver.update(uri, values, null, null) == 1) { "Не удалось опубликовать файл" }
                runCatching {
                    resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                }.getOrNull() ?: name
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
        }
        if (apk) apkStatus(name, "APK готов. Откройте «Загрузки» и нажмите на файл $saved для установки.")
        Toast.makeText(this, "Сохранено в «Загрузки» · $saved", Toast.LENGTH_LONG).show()
    }

    /** Только явное согласие в приложении. В очереди ChatTasks согласие не хранится. */
    private fun confirmForge(
        text: String, id: String? = ForgeOrder.selectedId(text), selected: Uri? = null, task: String? = null,
        stagedFile: Boolean = false, question: StagePlan.Question? = null, originalHash: String? = null,
    ) {
        val forge = processObjects.forge
        lifecycleScope.launch {
            fun blocked() = isToteRunning || EmergencyStop.isActive() ||
                MoveState.holdReason(this@MainActivity) != null || ((selected != null || task != null) && !presenceLock.isUnlocked)
            fun readSelected() = selected?.let { uri ->
                checkArchiveAccess()
                require(uri.scheme == "content")
                requireNotNull(contentResolver.openInputStream(uri)).use {
                    ForgeAdmission.selectedFile(DocumentText.bounded(it, ForgeRun.MAX_DRAFT_BYTES))
                }
            }
            fun notifyUser(message: String) {
                val label = when {
                    task == null -> text
                    selected != null -> "Кузница · ремонт копии"
                    else -> "Кузница · новая задача Kotlin"
                }
                if (selected == null || task != null) {
                    journal.showDocumentReply(label, message, null)
                    backToConversation()
                } else Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
            }
            if (blocked()) {
                notifyUser("Кузница не запущена. Проверьте стоп, переезд и активный прогон.")
                return@launch
            }
            if (id == null) {
                val choices = withContext(Dispatchers.IO) {
                    try {
                        assets.list("forge-orders").orEmpty().filter { it.endsWith(".md") }
                            .map { it.removeSuffix(".md") }.filter(ForgeLayout::validOrderId)
                            .filterNot { it == ForgeAdmission.FILE_ORDER || it == ForgeAdmission.REPAIR_ORDER }.sorted()
                    } catch (_: java.io.IOException) { emptyList() }
                }
                if (choices.isEmpty()) {
                    journal.showDocumentReply(text, "Не удалось найти заказы в этой сборке. Кузница не запущена.", null)
                } else {
                    val report = withContext(Dispatchers.IO) { forge.assess(text, choices) }
                    if (blocked() || !presenceLock.isUnlocked) return@launch
                    val first = report.first
                    val ordered = choices.sortedBy { it != first }
                    val detail = first?.let { report.details[it] }
                    journal.showDocumentReply(text, listOfNotNull(report.reason, detail,
                        "Сборку не запускал.").joinToString("\n"), null)
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Какой заказ проверить для сборки?")
                        .setItems(ordered.map { item ->
                            val label = when (item) {
                                ForgeAdmission.TASK_ORDER -> "Новая задача Kotlin"
                                first -> "Предлагаю · $item"
                                else -> item
                            }
                            listOfNotNull(label, report.details[item]).joinToString("\n")
                        }.toTypedArray()) { _, index -> confirmForge(text, ordered[index]) }
                        .setNegativeButton("Отмена", null).show()
                }
                return@launch
            }
            val repairing = id == ForgeAdmission.REPAIR_ORDER
            if (repairing && selected == null) {
                notifyUser("Для ремонта выберите файл .kt через «+» в чате.")
                return@launch
            }
            if ((id == ForgeAdmission.TASK_ORDER || repairing) && task == null) {
                val question = forge.dialogue.askGoal(selected?.toString(), stagedFile)
                journal.showDocumentReply(if (repairing) "Кузница · ремонт копии" else "Кузница · новая задача",
                    question.message, null)
                backToConversation()
                return@launch
            }
            val input = try {
                withContext(Dispatchers.IO) {
                    forge.prepare(id, readSelected(), task, question, selected?.toString(), originalHash)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (repairing && e is StagePlan.Question && selected != null && task != null) {
                    if (question == null && !blocked() && !forge.dialogue.active) {
                        notifyUser(forge.dialogue.askStage(task, selected.toString(), e).message)
                    } else notifyUser("Ремонт остановлен. Повторите выбор файла.")
                    return@launch
                }
                if (repairing && e is IllegalArgumentException) {
                    notifyUser(e.message ?: "Проверьте исходник и задачу")
                    return@launch
                }
                if (selected != null) {
                    notifyUser("Сборка остановлена. Проверьте доступ к файлу .kt, UTF-8 и размер до 6000 байт.")
                    return@launch
                }
                val reason = if (e is java.io.FileNotFoundException) "В сборке отсутствует файл: ${e.message}"
                    else e.message ?: e.javaClass.simpleName
                notifyUser("Кузница · $id. Пауза до запуска.\n$reason")
                return@launch
            }
            if (blocked()) {
                notifyUser("Запуск Кузницы приостановлен. Проверьте допуск и повторите выбор.")
                return@launch
            }
            if (!repairing && task != null && !llmEngine.isLoaded && input.stages == null) {
                notifyUser("Для создания кода загрузите локальную модель и повторите запрос.")
                return@launch
            }
            val summary = buildString {
                val label = if (selected == null && task == null) "Снимок" else "Правила из APK"
                appendLine("$label ${input.intake.orderSha?.take(12)} · ${input.source}")
                appendLine(input.material)
                appendLine("Порядок: " + input.plan.joinToString(" → "))
                input.estimate?.let { appendLine(ForgeChoice.plan(text, it)) }
                if (input.pending.isNotEmpty()) appendLine("Открытая приёмка: " + input.pending.joinToString())
                ForgeIntake.warnings(input.intake).forEach { appendLine(it) }
                if (repairing) {
                    appendLine("Сначала проверю исходник. До двух компиляций в Termux. Код не исполняется.")
                    val patch = input.stageRepair
                    if (patch != null) {
                        appendLine("План — ${patch.plan.description}.")
                        if (question != null) {
                            val order = when {
                                question.transferred -> "по опыту похожей первой функции"
                                question.reordered -> "с учётом опыта"
                                else -> "в обычном порядке"
                            }
                            appendLine("Проверил входов ${question.probes} $order.")
                            if (question.hit != null) appendLine("После успешной проверки учту номер полезной пробы.")
                        }
                        if (patch.changes.isEmpty()) appendLine("Все части совпали. Проверю файл без правок.")
                        else {
                            appendLine(patch.diagnosis())
                            appendLine(if (patch.changes.size > 1) "Внесу все правки в одну копию. Число правок — ${patch.changes.size}."
                                else "Заменю одно выражение в копии.")
                            appendLine(patch.diff)
                        }
                        appendLine("Без модели. Проверю каждую часть и итог, затем отдельный контроль.")
                    } else if (input.searchRepair) {
                        if (input.participants.isNotEmpty()) input.search?.program?.let {
                            appendLine("При расхождении предложу связку фрагментов — ${it.description}.")
                        }
                        appendLine("При ошибке подберу выражение по открытым примерам без модели. Проверю контроль отдельно.")
                        if (input.spec?.type == "Int") appendLine("У очень больших чисел возможно переполнение Int.")
                    } else {
                        if (input.spec?.type == "Int" && input.controlCount > 0 && input.exampleCount >= 2)
                            appendLine("Сначала проверю заданные действия и прошлую замену числа. После проверки могу сохранить на телефоне число и отпечатки функции.")
                        appendLine("При необходимости локальная модель получит функцию, открытую задачу и диагностику. Один запрос.")
                        if (!llmEngine.isLoaded) appendLine("Модель не загружена. Доступны проверка и локальная замена букв.")
                    }
                    appendLine("Правки только после знака =. Оригинал останется на месте.")
                    appendLine("Примеры: ${input.exampleCount}. Скрытый контроль: ${input.controlCount}.")
                    appendLine("Задача, код и диагностика сохранятся в архиве Кузницы.")
                    appendLine(task)
                    appendLine(ForgeIntake.checklistRef(input.initialDraft))
                    append(input.initialDraft)
                } else if (task != null) {
                    input.search?.let { appendLine(it.evidence()) }
                    input.localSteps?.let {
                        appendLine("Действия по порядку — $it.")
                        if (input.spec?.type == "Int") appendLine("У очень больших чисел возможна смена знака из-за переполнения Int.")
                    }
                    if (input.stages != null) {
                        val groups = input.module?.groups?.size ?: 0
                        if (groups > 0) {
                            appendLine("Соберу групп — $groups, затем общий вход. До ${groups + 1} обращений к Termux без модели. Перед каждым проверю допуск.")
                            appendLine("В Termux останутся промежуточные JAR. При повторе сверю их с отпечатками, заново проверю итог.")
                        } else appendLine("Число частей — ${input.stages?.count}. Общий вход один. Проверю каждую часть и весь результат. Одна компиляция в Termux без модели. При ошибке остановлюсь.")
                    } else {
                        appendLine(if (input.localFirst) "Первый черновик соберу без модели. При ошибке возможен один ремонт с моделью."
                            else "Локальная модель создаст код. Возможен один ремонт.")
                        appendLine("До двух компиляций в Termux.")
                    }
                    val type = input.spec?.type
                    if (input.exampleCount > 0) appendLine("Сверка выражения $type → $type, примеров ${input.exampleCount}. " +
                        "Неподдерживаемая форма остановит проверку.")
                    if (input.controlCount > 0) {
                        appendLine("Скрытых входов: ${input.controlCount}. Модель их не увидит.")
                        if (type == "Int" && input.stages == null) {
                            appendLine("Кузница может запомнить и повторно проверить замену одного числа.")
                        }
                        if (input.localFirst && input.stages == null && input.exampleCount >= 2)
                            appendLine("Проверенная цепочка сможет участвовать в новых задачах этой сборки.")
                    }
                    appendLine("Задача, код и диагностика сохранятся в архиве. Код не исполняется.")
                    appendLine()
                    append(task)
                } else if (selected != null) {
                    appendLine("Одна компиляция в Termux. Без модели, правок и исполнения кода.")
                    appendLine("Код и диагностика сохранятся в архиве приложения. Проверьте исходник перед передачей в Termux.")
                    appendLine(ForgeIntake.checklistRef(input.initialDraft))
                    appendLine()
                    append(input.initialDraft)
                } else if (input.linked != null) {
                    appendLine(input.linked.summary())
                    appendLine("Изменения только в копиях. Одна общая сборка в Termux без модели и запуска кода.")
                    append(input.linked.changes())
                } else if (input.dependencies.isNotEmpty()) {
                    input.dependencies.forEachIndexed { index, dep ->
                        appendLine("dep-" + (index + 1) + " · " + dep.path)
                    }
                    append("Одна совместная компиляция в Termux. Без модели, правок и исполнения кода.")
                } else if (id == com.uroboros.will.forge.ShortlistStudy.ORDER) {
                    append("К учебной копии LocalContinuation добавится часть LexemeSpectrum. " +
                        "Одна компиляция в Termux, без модели и запуска кода. Копия не предназначена для установки в проект.")
                } else if (id == com.uroboros.will.forge.Counterexamples.CORE_ORDER) {
                    append("Локальное ядро изменит только учебный шаблон. Одна компиляция в Termux, без генерации и запуска кода.")
                } else {
                    if (id == com.uroboros.will.forge.Counterexamples.ORDER)
                        appendLine("Учебный шаблон. Даже после чистой сборки расхождение на шести буквах может вызвать один ремонт моделью.")
                    appendLine("Компиляция в Termux, при ошибке возможен ремонт моделью. Код не исполняется.")
                    append("При ремонте в закрытом архиве может сохраниться вектор начала ответа. В ZIP он не входит.")
                }
            }
            val approval = AlertDialog.Builder(this@MainActivity)
                .setTitle(if (repairing) "Кузница · ремонт копии" else "Кузница · $id")
                .setMessage(summary)
                .setNegativeButton("Отмена", null)
                .setPositiveButton(if (repairing) "Подтвердить ремонт" else "Собрать") { _, _ ->
                    lifecycleScope.launch {
                        val watch = if (input.searchRepair && selected != null && originalHash == null && !blocked())
                            forge.dialogue.watchRepair(selected.toString()) else null
                        val reread = try {
                            if (selected != null && !blocked()) withContext(Dispatchers.IO) { readSelected() } else null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        val lostAccess = selected != null && reread == null
                        val started = !lostAccess && !blocked() && withContext(Dispatchers.IO) { forge.start(input, reread, task, watch) }
                        val answer = when {
                            started -> "Заказ $id передан Кузнице. Ход работы и результат — на экране Кузницы."
                            blocked() -> "Кузница не запущена. Проверьте стоп, переезд и активный прогон."
                            lostAccess -> "Не удалось повторно прочитать файл. Выберите его заново."
                            else -> forge.observation.value.reason ?: "Другой прогон ещё не завершён."
                        }
                        if (!started || task == null) notifyUser(answer)
                    }
                }
            if (id == ForgeAdmission.FILE_ORDER && selected != null) {
                approval.setNeutralButton("Исправить копию") { _, _ ->
                    confirmForge(text, ForgeAdmission.REPAIR_ORDER, selected,
                        stagedFile = StagePlan.looksStaged(input.initialDraft))
                }
            }
            approval.show()
        }
    }

    /** Отдельные показания в существующей диагностике, не текст прогресса чата. */
    private fun renderForge(state: ForgeTask.Observation) {
        val report = state.report
        binding.textForgeIntake.text = buildString {
            append("Постановка: ")
            append(when {
                state.phase == ForgeTask.Phase.IDLE -> "не передана; реальный прогон не запущен"
                state.intakeMissing.isEmpty() -> "условия запуска выполнены"
                else -> "отказ до запуска: " + state.intakeMissing.joinToString("; ")
            })
            if (state.pending.isNotEmpty()) append("\nПриёмка на старте: " + state.pending.joinToString())
            state.intakeWarnings.forEach { append("\nПредупреждение: $it") }
        }
        binding.textForgeGates.text = "Ворота: " + when {
            state.intakeMissing.isNotEmpty() -> "нет допуска"
            report == null -> "нет отчёта прогона"
            report.refused.isNotEmpty() -> "отказов ${report.refused.size}: " + report.refused.joinToString("; ")
            else -> "пройдены · отказов 0"
        }
        binding.textForgeCompile.text = if (report == null) "Компиляция: не начата" else {
            val status = when (report.compilation) {
                ForgeRun.Compilation.NOT_STARTED -> "не начата"
                ForgeRun.Compilation.RUNNING -> if (state.phase == ForgeTask.Phase.STOPPED) "вызов прерван, результат не получен" else "идёт"
                ForgeRun.Compilation.SUCCEEDED -> "скомпилировано чисто"
                ForgeRun.Compilation.FAILED -> if (report.stop == ForgeRun.Stop.LIMIT) "исчерпаны попытки" else "ошибка компиляции"
                ForgeRun.Compilation.UNRECOGNIZED -> "АНОМАЛИЯ: лог без распознанных ошибок"
                ForgeRun.Compilation.REFUSED -> "инструмент отказал"
            }
            "Компиляция: $status · попыток ${report.attempts}/${report.attemptLimit}" +
                " · ошибок сохранённого черновика ${report.errors.size}"
        }
        binding.textForgeThermal.text = "Тепловой гейт: " + when (state.thermal) {
            ForgeTask.Thermal.NOT_CHECKED -> "не проверен"
            ForgeTask.Thermal.WAITING -> "жду остывания"
            ForgeTask.Thermal.ALLOWED -> "допуск получен"
            ForgeTask.Thermal.REFUSED -> "отказ"
        }
        binding.textForgeReport.text = buildString {
            appendLine("Кузница: " + when (state.phase) {
                ForgeTask.Phase.IDLE -> "прогон не запущен"
                ForgeTask.Phase.RUNNING -> "прогон идёт"
                ForgeTask.Phase.FINISHED -> "прогон завершён"
                ForgeTask.Phase.STOPPED -> "прогон остановлен"
            })
            state.reason?.let { appendLine(it) }
            state.nextStep()?.let { appendLine(it) }
            if (report != null) {
                report.learning?.let { appendLine("Опыт ремонта: $it") }
                report.pace?.takeIf { state.thermal != ForgeTask.Thermal.WAITING &&
                    (state.phase != ForgeTask.Phase.STOPPED || report.stop != null) }?.let { appendLine(it) }
                report.mirror?.let { appendLine(it) }
                report.samples.forEach { appendLine("Проверка · $it") }
                appendLine("План: " + report.plan.joinToString(" → ").ifEmpty { "не получен" })
                report.stopReason?.let { appendLine("Причина остановки: $it") }
                report.errors.forEach { appendLine("${it.file}:${it.line}:${it.col}: ${it.message}") }
                report.diagnosticLog?.let {
                    appendLine("stderr последнего вызова kotlinc:\n$it")
                }
                appendLine("Черновик: " + if (report.draft.isBlank()) "нет" else if (report.draftTested) "1, последний испытанный" else "1, ещё не испытан")
                appendLine(report.draft)
            }
            append("CI и проверка поведения программы — отдельно.")
        }
    }

    /**
     * Раскрыть или свернуть шторку с диагностикой.
     *
     * Состояние запоминается между запусками: тот, кто разбирается с
     * поломкой, не должен раскрывать её заново после каждого перезапуска
     * приложения, а перезапусков при работе с моделью много.
     *
     * ШТОРКА ВСТАЁТ НА МЕСТО ЛЕНТЫ, А ЛЕНТА ТОЛЬКО ПРЯЧЕТСЯ — INVISIBLE, НЕ
     * GONE. Лента при этом не пересоздаётся и не теряет положения прокрутки,
     * а её разметка продолжает считаться.
     *
     * СВОРАЧИВАЮТ ШТОРКУ те, кто пишет в ленту: отправка реплики, «Показать» и
     * «Разбор памяти» с их долгими нажатиями. Иначе их вывод лёг бы в
     * спрятанную ленту, и нажатие выглядело бы как ничего не сделавшее.
     */
    private fun setDetailsExpanded(expanded: Boolean) {
        binding.scrollDetails.visibility = if (expanded) View.VISIBLE else View.GONE
        binding.scrollResults.visibility = if (expanded) View.INVISIBLE else View.VISIBLE
        binding.buttonDetails.text = if (expanded) "Свернуть ▴" else "Подробно ▾"
        prefs.edit().putBoolean(KEY_DETAILS_EXPANDED, expanded).apply()
    }

    /**
     * Стереть числа прошлого прогона.
     *
     * Вызывается ПЕРВОЙ строкой каждого обработчика запуска, до всех проверок.
     * Причина (хвост 20, 27.08.2026): если запуск не состоялся — пустое поле
     * ввода, взведённый стоп, незагруженная модель, — на экране оставались
     * числа предыдущего прогона и читались как относящиеся к нынешнему. Из
     * трёх подряд замеров два были испорчены именно так.
     *
     * Строка кэша стены здесь НЕ трогается намеренно: она описывает состояние
     * файла на диске, а не прогон, и обнулять её значило бы врать, что кэша
     * нет. Строка параметров движка не трогается по той же причине.
     */
    /**
     * Строки о себе для проверки на прочность (nav.Prochnost.note): стена в
     * том виде, в каком её получает модель, без описания инструментов — оно
     * не о том, каков агент. Модель ещё не загружена — стена человека.
     */
    private fun prochnostSelfLines(): List<String> {
        val wall = if (::llmEngine.isInitialized) llmEngine.wallFor() else BibleSoftWall.TEXT
        return wall.substringBefore(Glance.WALL_BLOCK).lines().map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun clearRunMetrics() {
        lastMetricsLine = null
        recordsLine = null
        // Строка сверки стирается вместе с числами и по той же причине: она
        // описывает ход, который может не состояться, и оставшись на экране,
        // читалась бы как относящаяся к следующему.
        disputeNoticeLine = null
        prochnostLine = null
        razvilkaLine = null
        foreignSpeechLine = null
        // Строка перехвата — по той же причине, что и строка сверки.
        interceptLine = null
        glanceLine = null
        // Строка отбора — по той же причине, что и строка сверки.
        recordsQuestionsLine = null
        circleLine = null
        meaningLine = null
        windowMapLine = null
        crossChannelLine = null
        mirrorSelectionLine = null
        driftLine = null
        gapsLine = null
        cloudLine = null
        portraitLine = null
        portraitShown = null
        nameLine = null
        recordsSourcesLine = null
        // Строка снов — по той же причине, что и строка отбора.
        dreamsLine = null
        recallLine = null
        curiosityPickedThisTurn = emptyList()
        curiosityAnsweredThisTurn = emptyList()
        curiosityPickupFailure = null
        curiosityAskLine = null
        curiosityAskFailure = null
        selfStateLine = null
        dreamInMirrorLine = null
        selfClaimLine = null
        // Собранная реплика стирается здесь же и по той же причине: оставшись
        // на экране после несостоявшегося запуска, она читалась бы как
        // относящаяся к нынешнему. Это тот самый хвост 20, из-за которого
        // стираются числа выше, — текст подделывается под свежий так же
        // охотно, как число.
        lastComposedContent = null
        showProgress(null)
        renderMetricsPanel()
    }

    /**
     * Вытаскивает из лога библиотеки строку с фактическими параметрами загрузки.
     *
     * Зачем вообще: контекст, число потоков и размер батча в нашем коде не
     * задаются — LlmEngine берёт их из getRecommendedParams(), а та выбирает
     * уровень по объёму памяти телефона. Прочитать код библиотеки и вывести
     * ожидаемые значения можно, но это будет вывод, а не факт. Лог движка —
     * единственное место, где написано, что получилось на самом деле.
     *
     * Ищем сначала по "ctx=" — это те данные, ради которых всё затевалось, и
     * такой поиск переживёт переименование самой строки. Если не нашли, честно
     * говорим об этом, а не показываем пустоту: молчащий экран невозможно
     * отличить от сломанного.
     */
    private fun extractEngineParams(log: String): String {
        val lines = log.lines().map { it.trim() }.filter { it.isNotEmpty() }
        lines.lastOrNull { it.contains("ctx=") }?.let { return "Движок: " + EngineLines.engineParams(it) }
        lines.lastOrNull { it.contains("Loading model", ignoreCase = true) }
            ?.let { return "Движок: $it" }
        return "Движок: строка параметров в логе не найдена (нет ни ctx=, ни Loading model)"
    }

    /**
     * Фактический режим потоков движка плюс состояние его собственного
     * теплового регулятора.
     *
     * Важно, что показывается именно фактический, а не заданный: у библиотеки
     * есть свой тепловой авто-режим, который может понизить режим сам. Если
     * когда-нибудь мы зададим «производительность», а на экране останется
     * «баланс» — значит нас понизили, и мерить мы будем не то, что задали.
     */
    /**
     * С какими командами процессора собран движок: «Процессор: NEON, DOTPROD,
     * KLEIDIAI…» — включённые из строки llama_print_system_info, и отдельно
     * «нет DOTPROD», если её нет: без скалярного произведения обсчёт запроса
     * идёт почти по токену (см. gguf_lib/src/main/cpp/CMakeLists.txt).
     * Строка не разобралась — показывается как есть.
     */
    private fun cpuLine(): String {
        val raw = runCatching { llmEngine.systemInfo() }.getOrElse { return "Процессор: не прочитано — ${it.javaClass.simpleName}" }
        val flags = Regex("""([A-Z0-9_]+) = (\d+)""").findAll(raw).map { it.groupValues[1] to it.groupValues[2] }.toList()
        if (flags.isEmpty()) return "Процессор: ${raw.trim()}"
        val on = flags.filter { it.second != "0" }.map { it.first }.distinct()
        val noDot = if (flags.any { it.first == "DOTPROD" && it.second == "0" }) " · нет DOTPROD" else ""
        return "Процессор: ${on.joinToString(", ")}$noDot"
    }

    private fun threadModeLine(): String {
        val mode = llmEngine.getEffectiveThreadMode()
        val modeName = when (mode) {
            0 -> "экономия"
            1 -> "баланс"
            2 -> "производительность"
            else -> "неизвестный"
        }
        val auto = if (llmEngine.isEngineAutoModeEnabled()) "вкл" else "выкл"
        return "Режим потоков: $mode ($modeName) · авто-режим движка: $auto"
    }

    /**
     * Разбивка времени генерации по стадиям, в долях от общего.
     *
     * Читается так: если почти всё лежит в «прямой проход», упор в память или
     * в число потоков, и лечится это настройками движка. Если заметная доля
     * ушла в сэмплер, детокенизацию или стоп-строки — тормозит не железо, а
     * обвязка, и лечится это в другом месте.
     */
    /**
     * Обсчёт запроса — отдельно от выдачи: сколько новых токенов (сверх
     * совпавшего начала) посчитано, за сколько и на скольких потоках. По ней
     * сверяется, быстрее ли обсчёт на одних быстрых ядрах (gguf_lib.cpp,
     * apply_thread_mode). Ноль новых — строка так и говорит: всё взято готовым.
     * Хвост «Ядра: …» — где шёл обсчёт и сколько ядер дала система ([EvalCores]).
     */
    private fun promptEvalLine(b: GGMLEngine.DecodeBreakdown): String? {
        if (b.batchThreads < 0 && b.promptTokens == 0L) return null
        val threads = if (b.batchThreads > 0) " · потоков обсчёта ${b.batchThreads}" else ""
        val cores = " · " + EvalCores.of(b)
        if (b.promptTokens == 0L) return "Обсчёт запроса: новых токенов нет — всё взято готовым$threads$cores"
        val sec = b.promptUs / 1_000_000.0
        val speed = if (b.promptUs > 0) " — ${fmt1(b.promptTokens / sec)} ток/с" else ""
        return "Обсчёт запроса: ${b.promptTokens} новых ток. за ${fmtSec(b.promptUs / 1000.0)} с$speed$threads$cores"
    }

    private fun breakdownLine(b: GGMLEngine.DecodeBreakdown): String? {
        if (b.totalUs <= 0L || b.tokens <= 0L) return null

        val total = b.totalUs.toDouble()
        fun share(part: Long): String = "${fmt0(part * 100.0 / total)}%"

        val perTokenMs = total / 1000.0 / b.tokens
        return "Разбивка: прямой проход ${share(b.decodeUs)}, " +
            "сэмплер ${share(b.sampleUs)}, детокенизация ${share(b.detokUs)}, " +
            "стоп-строки ${share(b.stopUs)} · ${fmt1(perTokenMs)} мс на токен"
    }

    /**
     * Строка об иероглифах в ответе; `null` — сказать нечего.
     *
     * Что делают перевод в скобках и запрет и чего они не умеют — у
     * `gloss_grammar` и `build_script_ban` в `gguf_lib.cpp`; здесь только
     * перевод состояния в слова.
     *
     * Когда всё в порядке и иероглифов не было, строка молчит: переведённые
     * места и так видны в ответе. Кричит она о поломке перевода — её видно
     * только в ответе с иероглифом, а он бывает редко, и до тех пор «перевода
     * не было, потому что нечего переводить» и «перевод сломан» на экране
     * неотличимы.
     */
    private fun hieroglyphLine(b: GGMLEngine.DecodeBreakdown?): String? {
        if (b == null) return "ВНИМАНИЕ: об иероглифах неизвестно — движок не отдал отчёт"
        if (b.glossState == 2) {
            return "ВНИМАНИЕ: перевод иероглифов выключен — правило не собралось, " +
                "иероглифы пойдут без перевода. Это ошибка в программе, сообщите о ней."
        }
        if (b.glossState == -1) {
            return "ВНИМАНИЕ: библиотека не сообщила о переводе иероглифов — " +
                "похоже, собрана старая версия"
        }
        // Запрет включается только переключателем в библиотеке; пока он
        // выключен (banState 4), о нём говорить нечего.
        if (b.banState == 1 && b.banHits > 0) {
            return "Иероглифы: запрет перехватил ${b.banHits} раз"
        }
        if (b.glossSpans > 0) {
            return "Иероглифы: мест в ответе — ${b.glossSpans}" +
                if (b.glossState == 1) ", перевод в скобках" else ""
        }
        return null
    }

    /**
     * Отчёт по одной генерации.
     *
     * Два секундомера здесь не дублируют друг друга. Движок меряет себя
     * изнутри и НЕ видит задержек, которые добавляет наша же обёртка
     * LlmEngine.generateFlow при утомлении. Поэтому расхождение между
     * "Движок" и "Секундомер" — это ровно та часть, которую тратим мы сами.
     */
    private fun metricsReport(
        metrics: DecodingMetrics?,
        breakdown: GGMLEngine.DecodeBreakdown?,
        wallMs: Long,
        firstTokenAtMs: Long?,
        worstZone: SafetyZone,
        generationEnd: GenerationEnd,
        tokenLimit: Int,
        promptShape: String,
        reuseLine: String
    ): String {
        val lines = mutableListOf<String>()

        // Первой строкой: из ЧЕГО состоял запрос. Стоит перед секундомером
        // потому, что все остальные числа читаются только вместе с ней —
        // "до 1-го токена 19 с" ничего не значит, пока неизвестно, что
        // обсчитывалось.
        lines += promptShape
        // Второй — сколько из этого было взято готовым. По той же причине:
        // долгое "до 1-го токена" при совпавшей стене и при пересчитанной —
        // два разных случая.
        lines += reuseLine

        val ttft = firstTokenAtMs?.let { fmtSec(it.toDouble()) } ?: "—"
        lines += "Секундомер: всего ${fmtSec(wallMs.toDouble())} с, до 1-го токена $ttft с"

        if (metrics == null) {
            lines += "Движок метрик не прислал"
        } else {
            lines += "Движок: ${fmt1(metrics.tokensPerSecond.toDouble())} ток/с, " +
                "до 1-го токена ${fmtSec(metrics.timeToFirstTokenMs.toDouble())} с"
            lines += "Токенов: запрос ${metrics.tokensEvaluated}, " +
                "ответ ${metrics.tokensPredicted}"
            lines += "Память: пик ${fmt0(metrics.peakMemoryMB.toDouble())} МБ " +
                "(${fmt0(metrics.memoryUsagePercent.toDouble())}%)"
            lines += ResidentMemory.line(ResidentMemory.read())
        }

        breakdown?.let { breakdownLine(it) }?.let { lines += it }
        breakdown?.let { promptEvalLine(it) }?.let { lines += it }
        hieroglyphLine(breakdown)?.let { lines += it }

        // Ответ, упёршийся в потолок, обрывается на полуслове и внешне
        // неотличим от законченного — человек читает огрызок как ответ. Здесь
        // это называется прямо. Сравнение только на равенство: перебрать
        // потолок движок не может, а меньшее значение означает, что модель
        // закончила сама.
        if (metrics != null && tokenLimit > 0 && metrics.tokensPredicted >= tokenLimit) {
            lines += "ВНИМАНИЕ: ответ ОБРЕЗАН на потолке $tokenLimit токенов — " +
                "последняя фраза оборвана, и продолжения не будет. Это наш " +
                "предел длины, а не конец мысли модели."
        }

        // Чем кончился прогон. Стоит рядом с предупреждением о потолке
        // намеренно: обе строки об одном — целый ответ на экране или огрызок.
        // Разница в том, что потолок мы ставим сами и знаем заранее, а обрыв
        // защитой случается по состоянию устройства, и до этой строки на
        // экране он не отличался от законченного ответа никак.
        lines += llmEngineEndLine(generationEnd)

        // Что барьер сделал по дороге. Стоит СРАЗУ ПОД причиной завершения и
        // над зонами намеренно: причина говорит, чем кончилось, эта строка —
        // тормозил ли барьер, пока шло, а зоны ниже объясняют, с чего бы ему
        // тормозить. Сверху вниз читается как один рассказ.
        //
        // Без крика: задержка — не поломка, а работа предохранителя по
        // назначению. Кричит только причина, если ответ оборван.
        lines += llmEngine.getBarrierReport()

        lines += "Худшая зона за прогон: ${zoneLabel(worstZone)}"
        if (worstZone == SafetyZone.FATIGUE || worstZone == SafetyZone.CRITICAL) {
            lines += "ВНИМАНИЕ: в этой зоне тормозим МЫ САМИ — по 100 мс на каждый " +
                "токен, это потолок 10 ток/с независимо от модели."
        }

        return lines.joinToString("\n")
    }

    /**
     * Строка о том, чем кончился прогон.
     *
     * Текст берётся у движка ([LlmEngine.getGenerationEndReport]), а не
     * собирается здесь заново: два места, называющие одно и то же своими
     * словами, со временем разойдутся, и по экрану будет не понять, какое
     * из них врёт. Здесь решается только одно — надо ли кричать.
     *
     * Кричим на всём, кроме нормального завершения, включая неназванную
     * причину: прибор, который сам не знает, что случилось, должен быть
     * заметен, а не спрятан среди обычных чисел.
     */
    private fun llmEngineEndLine(end: GenerationEnd): String {
        val report = llmEngine.getGenerationEndReport()
        return if (end == GenerationEnd.COMPLETED) report else "ВНИМАНИЕ: $report"
    }

    /**
     * Текст красной полосы. Пишется для человека, который не читает код: что
     * встало, почему встало и что сделать дальше — в трёх строках.
     */
    private fun stopReasonText(cause: StopCause?): String = when (cause) {
        is StopCause.ByUser -> cause.note
        // Эта ветка сегодня недостижима: ActionGate проверяет флаг, но сам его
        // нигде не взводит (и не должен — обычный отказ гейта не повод вешать
        // глобальный незакрывающийся стоп). Ветка написана заранее, потому что
        // when по sealed-типу всё равно требует её, а дописывать текст в спешке,
        // когда автоматический взвод появится, — худший момент для этого.
        is StopCause.ByGate ->
            "Система сама заблокировала действие.\n${cause.verdict.reason}"
        // Стоп без причины — это уже баг: причина ставится в том же вызове, что
        // и флаг. Врать "всё в порядке" тут нельзя, поэтому говорим прямо.
        null -> "Причина не записана — это ошибка в самой программе, сообщите о ней."
    }

    private fun renderStopState(active: Boolean) {
        if (!active) {
            binding.textStopBanner.visibility = View.GONE
            return
        }
        binding.textStopBanner.visibility = View.VISIBLE
        binding.textStopBanner.text =
            "АВАРИЙНЫЙ СТОП\n\n" +
                stopReasonText(EmergencyStop.lastCause()) +
                "\n\nДействия агента заблокированы. Нажмите на эту полосу, чтобы снять стоп."
    }

    /**
     * Снятие стопа — только через диалог, где причина показана ещё раз.
     * Смысл не в лишнем касании, а в том, что флаг не самосбрасывается: человек
     * должен увидеть, ПОЧЕМУ всё встало, прежде чем разрешить продолжить.
     */
    private fun showClearStopDialog() {
        AlertDialog.Builder(this)
            .setTitle("Снять аварийный стоп?")
            .setMessage(
                stopReasonText(EmergencyStop.lastCause()) +
                    "\n\nПосле снятия агент снова сможет выполнять действия."
            )
            .setPositiveButton("Снять стоп") { _, _ -> EmergencyStop.clear() }
            .setNegativeButton("Оставить стоп", null)
            .show()
    }

    /** Модели папки на выбор; файлы накладок в список не идут (см. ModelFolder). */
    private fun scanModelFolder(folderUri: Uri): List<DocumentFile> =
        ModelFolder.models(ModelFolder.scan(this, folderUri))

    private fun loadModelAndUpdateUi(uri: Uri, displayName: String) {
        binding.textModelStatus.text = "Загрузка модели \"$displayName\"..."
        binding.buttonLoadModel.isEnabled = false
        lifecycleScope.launch {
            val ok = llmEngine.loadModelFromUri(uri)
            binding.buttonLoadModel.isEnabled = true
            if (ok) {
                prefs.edit().putString(KEY_LAST_MODEL_URI, uri.toString()).apply()
                showLoadedModel(displayName)
            } else {
                binding.textModelStatus.text = "Ошибка загрузки модели \"$displayName\"" +
                    (llmEngine.lastLoadRefusal?.let { ": $it" } ?: "")
            }
        }
    }

    /**
     * Всё, что экран показывает о загруженной модели. Отдельно от загрузки,
     * потому что экран, созданный заново, застаёт модель уже загруженной (движок
     * один на процесс, см. ProcessObjects) и должен показать то же самое, не
     * загружая её второй раз.
     */
    private fun showLoadedModel(displayName: String) {
        processObjects.tasks.recover()
        binding.textModelStatus.text = "Модель загружена: $displayName"
        binding.buttonSend.isEnabled = true
        // Момент выбран не случайно: строка про ctx/threads/batch
        // пишется библиотекой ровно при загрузке и за прогон не
        // меняется. Читать её здесь — значит не заводить ради неё
        // отдельный жест и не отнимать долгое нажатие у другой кнопки.
        // На экране, созданном заново при уже загруженной модели, лог мог
        // эту строку уже потерять (он кольцевой) — тогда строка честно
        // скажет, что параметры не найдены.
        engineParamsLine = extractEngineParams(llmEngine.getDebugLog()) +
            "\n" + EngineLines.engineMemory(llmEngine.getDebugLog()) +
            "\n" + threadModeLine() + "\n" + cpuLine()
        // Кэш обсчитанной системной стены. Читается сразу после загрузки
        // намеренно: на ВТОРОМ холодном запуске файл кэша уже лежит на
        // диске, и его размер виден ещё до первого вопроса. То есть
        // "кэш подхватился" видно раньше, чем это подтвердит секундомер.
        promptCacheLine = llmEngine.getPromptCacheReport()
        buildSelfLine = llmEngine.getBuildSelfReport() +
            (llmEngine.learnedFailure?.let { "\n$it" } ?: "")
        adapterLine = llmEngine.getAdapterReport()
        // Тот же момент и по той же причине: путь к точке считается от
        // отпечатка загрузки, до неё его просто нет. Заодно это первое,
        // что человек увидит после перезапуска, — успела ли вчерашняя
        // запись при уходе в фон.
        checkpointDiskLine = llmEngine.getStateCheckpointDiskReport()
        renderMetricsPanel()
        // Только теперь: до загрузки модели отпечатка ещё нет, а
        // без него сохранённой ленте не с чем сверяться.
        maybeOfferRestore()
    }

    /**
     * Поднимает сохранённый разговор сам, без спроса: агент живёт постоянно, и
     * закрытое приложение для него — кома, а не конец разговора. Закрыть
     * разговор может только владелец — кнопкой «Начать заново».
     *
     * Путь подъёма один с телом агента (ConversationTurns.resumeSaved): кто бы
     * ни поднял процесс, лента поднимается одинаково и не дважды.
     *
     * Ничего не делает при непустой ленте: подъём поверх живого разговора
     * сбил бы нумерацию ходов.
     *
     * ЧЕГО НЕ УМЕЕТ: цену подъёма заранее не называет. Обсчитанное движком
     * начало с диска не поднимается, если сохранённая точка не подошла, и
     * тогда первый ход после подъёма пересчитывает разговор целиком — при
     * длинном разговоре это минуты. Что вышло, видно строкой «Точка:».
     */
    private fun maybeOfferRestore() {
        if (!journal.isEmpty) return
        lifecycleScope.launch {
            journalRestoreLine = when (val result = turns.resumeSaved()) {
                is ConversationTurns.Resume.Raised -> "Разговор поднят с диска сам: ходов ${result.count}" +
                    if (llmEngine.wallChangedAtLoad) " · под новой стеной" else ""
                is ConversationTurns.Resume.Refused -> "Разговор: ${result.reason}"
                // Пусто на диске или ленту уже подняло тело агента —
                // прежняя строка остаётся.
                else -> journalRestoreLine
            }
            showRaisedJournal()
        }
    }

    /** Лента только что поднята с диска (или не поднята): показать её и исход точки. */
    private fun showRaisedJournal() {
        binding.textResults.text = renderJournal()
        binding.scrollResults.post {
            binding.scrollResults.fullScroll(View.FOCUS_DOWN)
        }
        renderTurnNavVisibility()
        checkpointActionLine = llmEngine.getStateCheckpointReport()
        checkpointDiskLine = llmEngine.getStateCheckpointDiskReport()
        renderMetricsPanel()
    }

    /**
     * Закрыть сохранённый, но не поднятый разговор: лента в памяти пуста, её
     * ходы лежат только на диске и уходят в архив прямо оттуда — путь кнопки
     * «Начать заново» при пустой ленте.
     */
    private fun archiveSavedConversation() {
        // Точка уходит вместе с лентой. Останься она — при следующем
        // запуске она описывала бы разговор, которого больше нет, то
        // есть обгоняла бы пустую ленту.
        //
        // Лента при этом не стирается, а уходит в архив: человек
        // отказался ПРОДОЛЖАТЬ разговор, а не велел его уничтожить.
        // Смешивать эти два решения нельзя — второго он не принимал.
        journalRestoreLine = null
        renderMetricsPanel()
        lifecycleScope.launch {
            journalRestoreLine = when (val result = journalStore.archive()) {
                is JournalStore.ArchiveResult.Archived ->
                    "Разговор закрыт: ${result.count} ходов ушли в архив"
                // Из диалога: подъём только что прочитал с диска непустую
                // ленту, значит пустота здесь означает, что она исчезла между
                // двумя обращениями. С кнопки — что закрывать было нечего.
                // Молчать об этом нельзя ни в том, ни в другом случае.
                is JournalStore.ArchiveResult.Empty ->
                    "Разговор: закрывать было нечего, на диске уже пусто"
                is JournalStore.ArchiveResult.Refused -> result.reason
            }
            llmEngine.clearStateCheckpoint()
            checkpointActionLine = llmEngine.getStateCheckpointReport()
            checkpointDiskLine = llmEngine.getStateCheckpointDiskReport()
            // Перерисовку делает он же, последним действием.
            refreshJournalDiskLine()
        }
    }

    /**
     * Кнопка «Начать заново»: владелец по своей воле закрывает разговор и
     * начинает с чистой ленты. Без неё при настройке «продолжать сам» чистую
     * ленту было бы не получить: диалога после комы больше нет.
     *
     * Закрытие — тем же путём, что в диалогах: живая лента — [closeConversation],
     * пустая в памяти, но лежащая на диске — [archiveSavedConversation]. Своего
     * пути закрытия у кнопки нет.
     *
     * Посреди хода недоступно: реплика собрана под нынешнюю ленту, и закрыть
     * ленту под ней значило бы положить ход в чужой разговор.
     */
    private fun showRestartDialog() {
        if (restartBlocked()) return
        AlertDialog.Builder(this)
            .setTitle("Начать заново")
            .setMessage("Разговор уйдёт в архив, агент начнёт с чистой ленты. Начать заново?")
            .setPositiveButton("Начать заново") { _, _ ->
                // Спрашивается ещё раз: пока диалог висел, мог начаться ход.
                if (restartBlocked()) return@setPositiveButton
                if (journal.isEmpty && journal.screenTurns.value.isEmpty() && journal.carry == null)
                    archiveSavedConversation() else closeConversation()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    /**
     * Идёт ход — чей угодно. Замок хода ([ConversationTurns.busy]) держит сам
     * ход; сборка реплики экраном идёт раньше замка, и её выдаёт погашенная
     * стрелка отправки при загруженной модели. Говорится словами, а не
     * молчанием.
     */
    private fun restartBlocked(): Boolean {
        val busy = journal.pendingWeb != null || turns.busy.value ||
            (llmEngine.isLoaded && !binding.buttonSend.isEnabled)
        if (busy) Toast.makeText(this, "Идёт ход — начать заново можно, когда он кончится", Toast.LENGTH_SHORT).show()
        return busy
    }

    /**
     * Убрать скрытый ход, стоящий последним на экране (ConversationJournal.Hidden).
     * Модели он не подавался и на диске его нет, поэтому лента, диск и точка
     * движка не трогаются — уходят только вопрос и заглушка с экрана.
     */
    private fun showDropHiddenDialog(hidden: ConversationJournal.Hidden) {
        val preview = hidden.question.take(DROP_PREVIEW_CHARS).replace("\n", " ")
        val tail = if (hidden.question.length > DROP_PREVIEW_CHARS) "…" else ""
        AlertDialog.Builder(this)
            .setTitle("Убрать последний вопрос?")
            .setMessage(
                "Уйдёт вопрос без ответа:\n\n«$preview$tail»\n\n" +
                    "Агенту он не был подан, разговор для него не изменится. " +
                    "Вопрос стирается с экрана, вернуть его нечем."
            )
            .setPositiveButton("Убрать") { _, _ ->
                journal.dropLastHidden()
                navTurnIndex = -1
                journalRestoreLine = "Разговор: вопрос без ответа убран"
                binding.textResults.text = renderJournal()
                renderTurnNavVisibility()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    /**
     * Спрашивает и убирает последний ход из ленты.
     *
     * ПОДТВЕРЖДЕНИЕ ОБЯЗАТЕЛЬНО. Механизм терминальный: ниже нет никого,
     * кто отсеял бы лишнее, а отменить отрезание нечем. Поэтому диалог
     * показывает начало ответа, который уйдёт, — человек должен видеть,
     * тот ли это ход, а не помнить.
     *
     * ПОРЯДОК: СНАЧАЛА ДИСК, ПОТОМ ПАМЯТЬ. При отказе диска лента в памяти
     * остаётся нетронутой, и оба хранилища по-прежнему говорят одно.
     * Обратный порядок при том же отказе оставил бы на диске ход, которого
     * в памяти уже нет, и следующий запуск поднял бы отрезанное обратно.
     *
     * ВО ВРЕМЯ ГЕНЕРАЦИИ НЕДОСТУПНО. В поле в этот момент лежит текст,
     * которого в ленте ещё нет, а закрытие хода произойдёт после. Отрезать
     * в этот момент значит отрезать не тот ход.
     */
    private fun showDropTurnDialog() {
        if (turns.busy.value || (llmEngine.isLoaded && !binding.buttonSend.isEnabled) || journal.pendingWeb != null) return
        // Последним на экране стоит скрытый ход — убирается он, а не ход
        // ленты перед ним.
        val screenTurn = journal.screenTurns.value.lastOrNull()
            ?.takeIf { it.afterTurn == journal.turnCount && it.question.isNotEmpty() }
        when (screenTurn) {
            is ConversationJournal.Hidden -> {
                showDropHiddenDialog(screenTurn)
                return
            }
            is ConversationJournal.Web -> {
                AlertDialog.Builder(this)
                    .setTitle(if (screenTurn.taskId != null) "Убрать статус задачи из ленты?" else "Убрать результат поиска из ленты?")
                    .setPositiveButton("Убрать") { _, _ -> journal.dropLastWeb(screenTurn) }
                    .setNegativeButton("Отмена", null)
                    .show()
                return
            }
            is ConversationJournal.DocumentReply -> {
                AlertDialog.Builder(this)
                    .setTitle("Убрать сообщение из ленты?")
                    .setPositiveButton("Убрать") { _, _ ->
                        val removed = journal.dropLastDocumentReply(screenTurn)
                        if (removed) processObjects.forge.dialogue.clear()
                        if (removed && screenTurn.attachmentName != null &&
                            screenTurn.attachmentName == processObjects.lastSentDocument?.document?.name) {
                            processObjects.lastSentDocument = null
                        }
                        backToConversation()
                        refreshSendWithoutModel()
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
                return
            }
            null -> Unit
        }
        val last = journal.history().lastOrNull() ?: return
        val index = journal.turnCount - 1
        val preview = last.agentContent.take(DROP_PREVIEW_CHARS).replace("\n", " ")
        val tail = if (last.agentContent.length > DROP_PREVIEW_CHARS) "…" else ""

        AlertDialog.Builder(this)
            .setTitle("Убрать последний ход?")
            .setMessage(
                "Уйдёт ход ${index + 1} — вопрос и ответ на него:\n\n" +
                    "«$preview$tail»\n\n" +
                    "Ход стирается и с экрана, и с диска, вернуть его нечем. " +
                    "Записи памяти, сохранённые на этом ходе, остаются: лента и " +
                    "память — разные слои."
            )
            .setPositiveButton("Убрать") { _, _ ->
                lifecycleScope.launch {
                    when (val result = journalStore.dropFrom(index)) {
                        is JournalStore.DropResult.Refused -> {
                            journalRestoreLine = "Разговор: ${result.reason}"
                        }
                        else -> {
                            // Пустой исход (на диске хода уже нет) отрезание в
                            // памяти НЕ отменяет: расхождение двух хранилищ
                            // чинится тем, что лента становится короче, а не
                            // тем, что лишний ход остаётся на экране.
                            journal.dropLastTurn()
                            if (ChatDocuments.attachmentName(last.userContent) == processObjects.lastSentDocument?.document?.name) {
                                processObjects.lastSentDocument = null
                            }
                            navTurnIndex = -1
                            journalRestoreLine =
                                if (result is JournalStore.DropResult.Empty) {
                                    "Разговор: ход убран с экрана, на диске его уже не было"
                                } else {
                                    "Разговор: ход ${index + 1} убран"
                                }
                            binding.textResults.text = renderJournal()
                            renderTurnNavVisibility()
                            // Лента стала короче — значит точка теперь знает
                            // ход, которого в ленте нет, то есть обгоняет её.
                            // Ноля токенов это не даёт: движок берёт из
                            // обсчитанного только общее с запросом начало и не
                            // больше запроса без одного токена (reusable_prefix
                            // в gguf_lib.cpp), так что обгоняющая точка годилась
                            // бы на всё, что в ленте осталось. Стирается она,
                            // чтобы на диске не лежало состояние разговора,
                            // которого больше нет; цена — один пересчёт ленты
                            // на следующем запуске.
                            llmEngine.clearStateCheckpoint()
                            checkpointActionLine = llmEngine.getStateCheckpointReport()
                            checkpointDiskLine = llmEngine.getStateCheckpointDiskReport()
                        }
                    }
                    // И при отказе тоже: отказ говорит, что ход остался,
                    // а не что диск не изменился — проверить дешевле, чем
                    // предполагать.
                    refreshJournalDiskLine()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showModelChooser(models: List<DocumentFile>) {
        val names = models.map { it.name ?: "(без имени)" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Выберите модель")
            .setItems(names) { _, which ->
                val chosen = models[which]
                loadModelAndUpdateUi(chosen.uri, chosen.name ?: "(без имени)")
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun tryAutoLoadOnStartup() {
        // Экран создан заново, а модель в этом процессе уже загружена: второй
        // загрузки не нужно, нужен только её показ.
        if (llmEngine.isLoaded) {
            showLoadedModel(processObjects.loadedModelName ?: "(имя не сохранилось)")
            return
        }
        val folderUriString = prefs.getString(KEY_MODEL_FOLDER_URI, null)
        if (folderUriString == null) {
            binding.textModelStatus.text = "Модель не загружена"
            return
        }
        val folderUri = Uri.parse(folderUriString)

        val models = try {
            scanModelFolder(folderUri)
        } catch (e: SecurityException) {
            binding.textModelStatus.text =
                "Не удалось получить доступ к сохранённой папке (права утеряны) — выберите папку заново"
            return
        } catch (e: Exception) {
            binding.textModelStatus.text =
                "Не удалось прочитать сохранённую папку (${e.javaClass.simpleName}) — выберите папку заново"
            return
        }

        if (models.isEmpty()) {
            binding.textModelStatus.text =
                "В сохранённой папке не найдено файлов моделей (.gguf) — выберите другую папку или добавьте файл"
            return
        }

        val lastUriString = prefs.getString(KEY_LAST_MODEL_URI, null)
        val remembered = models.firstOrNull { it.uri.toString() == lastUriString }
        when {
            remembered != null -> loadModelAndUpdateUi(remembered.uri, remembered.name ?: "(без имени)")
            models.size == 1 -> loadModelAndUpdateUi(models[0].uri, models[0].name ?: "(без имени)")
            else -> {
                binding.textModelStatus.text = "Найдено несколько моделей — выберите вручную"
                showModelChooser(models)
            }
        }
    }

    /** Разрешение микрофона для слуха с экрана (кнопка-микрофон): без него прибор честно молчит. */
    private val askMicPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startScreenHearing() else Toast.makeText(this, "Без микрофона слух с экрана не работает", Toast.LENGTH_LONG).show()
    }

    private var inquiryJob: kotlinx.coroutines.Job? = null

    private val pickDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        presenceLock.endExternalPicker()
        if (uri != null) lifecycleScope.launch {
            binding.buttonDocument.isEnabled = false
            val asking = ProjectInquiry.targets(binding.editTextInput.text.toString()) != null
            try {
                val document = withContext(Dispatchers.IO) {
                    check(!EmergencyStop.isActive() && MoveState.holdReason(this@MainActivity) == null) { "Работа с файлами остановлена" }
                    val name = requireNotNull(DocumentFile.fromSingleUri(this@MainActivity, uri)?.name) { "Имя файла недоступно" }
                    // Через «+» код открывается отдельно. Для ремонта нужно ещё одно подтверждение.
                    val code = ProjectInquiry.sourceExtension(name)
                    if (code == "kt" && !asking) return@withContext null
                    val bytes = requireNotNull(contentResolver.openInputStream(uri)) { "Файл недоступен" }
                        .use { DocumentText.bounded(it, if (code != null) ProjectInquiry.MAX_BYTES else DocumentText.MAX_BYTES) }
                    if (code != null) ChatDocuments.Attachment(name, code, bytes.decodeToString(throwOnInvalidSequence = true))
                    else ChatDocuments.read(name, bytes)
                }
                if (document == null) confirmForge("", ForgeAdmission.FILE_ORDER, uri)
                else processObjects.documentDraft.value = document
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "Не удалось приложить файл. ${e.message.orEmpty()}", Toast.LENGTH_LONG).show()
            } finally {
                binding.buttonDocument.isEnabled = true
            }
        }
    }

    private var computerTxtRunning = false

    private fun showComputerTxt(draft: ChatDocuments.Attachment, receiptOnly: Boolean) {
        if (computerTxtRunning) {
            Toast.makeText(this, "Компьютер уже обрабатывает TXT", Toast.LENGTH_SHORT).show()
            return
        }
        val fields = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        fun field(hint: String) = android.widget.EditText(this).apply {
            this.hint = hint
            setSingleLine()
            fields.addView(this)
        }
        val address = field("Адрес компьютера и порт")
        val pin = field("Отпечаток TLS")
        val token = field("Ключ телефона").apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this)
            .setTitle(if (receiptOnly) "Забрать сводку" else "Отправить TXT на компьютер")
            .setMessage((if (receiptOnly) "Запрошу результат для «${draft.name}» по номеру, без отправки текста. "
                else "На стенд уйдёт текст файла «${draft.name}». ") +
                "Нужна общая локальная сеть. Сверьте отпечаток с терминалом компьютера.")
            .setView(fields)
            .setNegativeButton("Отмена", null)
            .setPositiveButton(if (receiptOnly) "Забрать" else "Сделать сводку") { _, _ ->
                val rawAddress = address.text.toString()
                val rawPin = pin.text.toString()
                val rawToken = token.text.toString()
                computerTxtRunning = true
                Toast.makeText(this, if (receiptOnly) "Проверяю номер поручения" else "Отправляю TXT на компьютер",
                    Toast.LENGTH_SHORT).show()
                lifecycleScope.launch {
                    try {
                        val summary = withContext(Dispatchers.IO) {
                            check(!EmergencyStop.isActive() && MoveState.holdReason(this@MainActivity) == null &&
                                    watchdog.zone.value != SafetyZone.CRITICAL) { "Работа устройства остановлена" }
                            val pair = PhoneStand.pairing(rawAddress, rawPin, rawToken)
                            val fingerprint = PhoneStand.fingerprint(pair, draft.text)
                            val state = getSharedPreferences("computer_txt_pilot", MODE_PRIVATE)
                            val requestId = PhoneStand.requestId(state.getString(fingerprint, null), receiptOnly) {
                                state.edit().putString(fingerprint, it).commit()
                            }
                            check(processObjects.documentDraft.value == draft) { "Вложение изменилось. Запрос отменён." }
                            val text = if (receiptOnly) PhoneStand.receipt(pair, requestId)
                                else PhoneStand.send(pair, requestId, draft.text)
                            ChatDocuments.read("computer-summary.txt", text.toByteArray())
                        }
                        if (EmergencyStop.isActive() || MoveState.holdReason(this@MainActivity) != null ||
                            watchdog.zone.value == SafetyZone.CRITICAL) return@launch
                        AlertDialog.Builder(this@MainActivity).setTitle("Сводка компьютера").setMessage(summary.text)
                            .setNegativeButton("Закрыть", null)
                            .setPositiveButton("Приложить как TXT") { _, _ ->
                                if (!EmergencyStop.isActive() && MoveState.holdReason(this@MainActivity) == null &&
                                    watchdog.zone.value != SafetyZone.CRITICAL &&
                                    processObjects.documentDraft.value == draft) {
                                    processObjects.documentDraft.value = summary
                                } else {
                                    Toast.makeText(this@MainActivity, "Вложение изменилось или работа остановлена", Toast.LENGTH_LONG).show()
                                }
                            }.show()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: javax.net.ssl.SSLException) {
                        Toast.makeText(this@MainActivity, "Защищённое соединение не установлено. Проверьте отпечаток и время.",
                            Toast.LENGTH_LONG).show()
                    } catch (e: java.io.IOException) {
                        Toast.makeText(this@MainActivity, "Нет ответа. Проверьте локальную сеть и выберите «Забрать сводку» с тем же TXT.",
                            Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        Toast.makeText(this@MainActivity,
                            e.localizedMessage ?: "Проверить ответ компьютера не удалось.",
                            Toast.LENGTH_LONG).show()
                    } finally {
                        computerTxtRunning = false
                    }
                }
            }.show()
    }

    private fun documentFor(question: String): ChatDocuments.Attachment? =
        processObjects.documentDraft.value ?: processObjects.lastSentDocument?.forQuestion(question)

    private fun markDocumentSent(document: ChatDocuments.Attachment, awaitingQuestion: Boolean = false) {
        processObjects.lastSentDocument = ChatDocuments.SentAttachment(document, awaitingQuestion)
        processObjects.documentDraft.compareAndSet(document, null)
    }

    private fun refreshSendWithoutModel() {
        if (llmEngine.isLoaded || turns.busy.value) return
        val phrase = binding.editTextInput.text.toString()
        binding.buttonSend.isEnabled = (processObjects.forge.dialogue.active && phrase.isNotBlank()) ||
            ProjectInquiry.pasted(phrase) != null ||
            documentFor(phrase) != null || ForgeOrder.requested(phrase) != null || ProjectGraph.accepts(phrase) ||
            ProjectInquiry.inline(phrase) != null || ChatTaskPlan.projectDiscussion(phrase) != null ||
            LocalTools.request(phrase) != null || LocalTools.withoutModel(phrase) != null ||
            processObjects.tasks.accepts(phrase) ||
            ownerSearch(phrase) != null ||
            (!SearchIntent.forbidsSearch(phrase) && (LinkFollow.plainTextUrl(phrase) != null || processObjects.search.repositoryFile("app", phrase) != null)) ||
            (promiseQuestion != null && DeskInitiative.resolution(phrase) != null)
    }

    private val exportDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        presenceLock.endExternalPicker()
        val pending = java.io.File(cacheDir, "document-export")
        if (uri == null) pending.delete()
        else lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    check(!EmergencyStop.isActive() && MoveState.holdReason(this@MainActivity) == null) { "Работа с файлами остановлена" }
                    pending.inputStream().use { input ->
                        requireNotNull(contentResolver.openOutputStream(uri, "wt")).use { input.copyTo(it) }
                    }
                    pending.delete()
                }
                Toast.makeText(this@MainActivity, "Файл сохранён", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) { Toast.makeText(this@MainActivity, e.message, Toast.LENGTH_LONG).show() }
        }
    }

    private var projectPanel: ProjectPanel? = null
    private var waitingInquiry: kotlinx.coroutines.Job? = null
    private var waitingProbe: kotlinx.coroutines.Job? = null

    private fun localProjectSafe() = !EmergencyStop.isActive() && MoveState.holdReason(applicationContext) == null &&
        watchdog.zone.value == SafetyZone.COMFORT && watchdog.zoneObservation().powerLastAtMs != null &&
        watchdog.longRunBlockReason() == null && !turns.busy.value &&
        processObjects.forge.observation.value.phase != ForgeTask.Phase.RUNNING

    private fun projectWaitReason(): String {
        val power = watchdog.power.value
        return when {
            watchdog.zoneObservation().powerLastAtMs == null -> "нет показаний питания"
            !power.charging && power.percentKnown && power.percent < DeviceSafetyWatchdog.START_RUN_MIN_PERCENT ->
                "заряд ${power.percent}% без зарядки"
            watchdog.zone.value != SafetyZone.COMFORT -> if (power.temperatureKnown)
                "телефон остывает (${power.temperatureCelsius} °C)" else "телефон остывает"
            else -> "устройство занято"
        }
    }

    /** Буфер действует только до ухода с экрана. Исходник в расписание Android не пишем. */
    private fun checkExpression(plan: ProbePlan, origin: ActionProvenance) {
        if (!boardVisible || !presenceLock.isUnlocked || EmergencyStop.isActive() ||
            MoveState.holdReason(applicationContext) != null || isToteRunning) return
        val version = journal.turnCount
        val row = journal.screenTurns.value.lastOrNull()
        fun current() = boardVisible && presenceLock.isUnlocked && !EmergencyStop.isActive() &&
            MoveState.holdReason(applicationContext) == null && !isToteRunning &&
            version == journal.turnCount && journal.screenTurns.value.lastOrNull() === row
        waitingProbe?.cancel()
        waitingProbe = lifecycleScope.launch {
            if (!current()) return@launch
            if (!localProjectSafe()) {
                val reason = projectWaitReason()
                Toast.makeText(this@MainActivity, "Отложил сверку, $reason. Продолжу сам, пока этот ход открыт.", Toast.LENGTH_LONG).show()
                combine(watchdog.zone, watchdog.power, turns.busy, processObjects.forge.observation) { _, _, _, _ ->
                    !current() || localProjectSafe()
                }.first { it }
            }
            if (!current() || !localProjectSafe()) return@launch
            val result = ProbeClient.check(applicationContext, plan, origin) { current() && localProjectSafe() }
            if (current()) {
                journal.showDocumentReply("", "Кузница · $result", null)
                binding.textResults.text = renderJournal()
            }
        }
    }

    private fun closeLocalProject() {
        projectPanel?.close()
        projectPanel = null
    }

    private fun canOpenProject(): Boolean {
        if (!boardVisible || !presenceLock.isUnlocked) return false
        if (localProjectSafe()) return true
        Toast.makeText(this, "Нужны зона нормы, питание и свободная Кузница без остановки", Toast.LENGTH_LONG).show()
        return false
    }

    private val pickProjectLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        presenceLock.endExternalPicker()
        if (uri != null) binding.buttonLocalProject.post {
            if (canOpenProject()) {
                closeLocalProject()
                projectPanel = ProjectPanel(this, uri, { boardVisible && presenceLock.isUnlocked }, ::localProjectSafe)
                projectPanel?.open()
            }
        }
    }

    private fun chooseLocalProject() {
        if (!canOpenProject()) return
        AlertDialog.Builder(this).setTitle("Второй проект Kotlin")
            .setMessage("Выберите локальную папку с исходниками. Прочитаю до 128 файлов .kt в UTF-8, до 256 КиБ каждый и 2 МиБ всего. Пропущу скрытые пути, build, out, target и node_modules. " +
                "Покажу возможные вызовы. Без запуска кода, записи файлов и передачи в чат. При закрытии окна или уходе в фон снимок удаляется.")
            .setPositiveButton("Выбрать папку") { _, _ ->
                if (canOpenProject()) {
                    presenceLock.beginExternalPicker()
                    try {
                        pickProjectLauncher.launch(null)
                    } catch (_: Exception) {
                        presenceLock.endExternalPicker()
                        Toast.makeText(this, "Выбор папки недоступен", Toast.LENGTH_LONG).show()
                    }
                }
            }.setNegativeButton("Отмена", null).show()
    }

    private val pickFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            prefs.edit().putString(KEY_MODEL_FOLDER_URI, uri.toString()).apply()

            val models = try {
                scanModelFolder(uri)
            } catch (e: Exception) {
                binding.textModelStatus.text = "Не удалось прочитать выбранную папку (${e.javaClass.simpleName})"
                return@registerForActivityResult
            }

            when {
                models.isEmpty() -> binding.textModelStatus.text =
                    "В выбранной папке не найдено файлов моделей (.gguf)"
                models.size == 1 -> loadModelAndUpdateUi(models[0].uri, models[0].name ?: "(без имени)")
                else -> {
                    binding.textModelStatus.text = "Найдено несколько моделей — выберите"
                    showModelChooser(models)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Замок встаёт раньше всего остального: до первого кадра экрана.
        // Стоп с экрана замка нажимает ту же кнопку, что и главный экран, —
        // порядок «запрет, потом обрыв» живёт в одном месте, в её обработчике.
        presenceLock = PresenceLock(this) { binding.buttonStop.performClick() }
        // Память, сторож и движок — одни на процесс, см. ProcessObjects. Экран,
        // созданный заново, получает те же объекты, а не заводит свои.
        processObjects = ProcessObjects.get(applicationContext)
        lifecycleScope.launch {
            processObjects.forge.observation.collect {
                renderForge(it)
                it.chatId?.let { id ->
                    val question = processObjects.forge.dialogue.questionFor(id)
                    journal.showTask(id, "Кузница · задача Kotlin", question ?: it.chatStatus(),
                        finished = question == null && it.phase == ForgeTask.Phase.FINISHED)
                    if (question != null) refreshSendWithoutModel()
                }
                if (boardVisible && (it.phase != ForgeTask.Phase.RUNNING || boardReady)) refreshForgeBoard()
            }
        }
        lifecycleScope.launch {
            processObjects.tasks.appStatus.collect { task ->
                if (task != null && task.unseen.isNotEmpty()) {
                    task.unseen.forEach { journal.showTask(it.id, it.question, it.answer, finished = true) }
                    withContext(Dispatchers.IO) { processObjects.tasks.shown(task.unseen.map { it.id }.toSet()) }
                }
                if (task != null) journal.showTask(task.id, task.question, task.answer,
                    updateOnly = task.updateOnly, finished = task.finished)
                binding.textTaskTrajectory.text = task?.trajectory ?: "Траектория: нет поручения"
                binding.saveChatDocument.visibility = if (processObjects.tasks.hasAppFile()) View.VISIBLE else View.GONE
            }
        }
        mediator = processObjects.mediator
        watchdog = processObjects.watchdog
        llmEngine = processObjects.llmEngine
        termuxCompiler = TermuxKotlinCompiler(applicationContext)
        pendingQuerySource = SimplePendingQuerySource()
        codingTask = KotlinCodingTask(
            compiler = termuxCompiler,
            model = KotlinCodingTask.Model(
                llmEngine::generateFlow, { llmEngine.lastGenerationEnd },
                llmEngine::getGenerationEndReport, llmEngine::getBarrierReport,
            ),
            memory = KotlinCodingTask.Memory(
                mediator::saveStableSnapshot,
                { mediator.getStableSnapshot() != null },
                { text, source, confidence -> mediator.saveEvent(text, source, confidence) },
            ),
            watchdog = watchdog,
            pendingQuerySource = pendingQuerySource,
            onAnswer = { answer ->
                binding.textAnswerLabel.visibility = View.VISIBLE
                binding.textAnswer.visibility = View.VISIBLE
                binding.textAnswer.text = answer
            }
        )

        setToteRunningState(false)

        // ---- Шторка с диагностикой (2026-08-27) ----
        //
        // Свёрнута по умолчанию при самом первом запуске, дальше — как оставил
        // человек. Место, освобождённое десятком строк метрик, уходит области
        // ответа: она и есть то, ради чего экран существует.
        setDetailsExpanded(prefs.getBoolean(KEY_DETAILS_EXPANDED, false))
        // Долгое нажатие — экран врат (токен бота, связь с другими агентами):
        // случайно не открыть, а главный экран ради него не меняется.
        binding.buttonDetails.setOnLongClickListener {
            startActivity(android.content.Intent(this, com.uroboros.gate.link.GateActivity::class.java))
            true
        }
        binding.buttonDetails.setOnClickListener {
            val expanding = binding.scrollDetails.visibility != View.VISIBLE
            setDetailsExpanded(expanding)
            // Разворачивание шторки САМО пересчитывает показания, и это не
            // удобство, а условие исправности прибора.
            //
            // Панель перерисовывается подпиской на зону и питание, то есть по
            // событиям источников. Значит у источника, который замолчал,
            // обновлять её некому — ровно в том случае, ради которого прибор и
            // поставлен. Открытая шторка показывала бы тогда бодрое «последнее
            // 6 с назад» неизвестной свежести. Жест «я смотрю» и есть запрос
            // свежего показания, поэтому пересчёт висит здесь.
            //
            // Сворачивание не пересчитывает: смотреть не на что.
            //
            // ЧЕГО ЭТО НЕ ЧИНИТ: пока шторка остаётся открытой, числа снова
            // застывают до следующего события. В покое само по себе меняется
            // ровно одно показание — срок молчания источника, — и обновления
            // по часам ради него здесь нет намеренно: отдельный цикл со своей
            // отменой заводится, когда надобность в непрерывном наблюдении
            // окажется наблюдавшейся, а не предполагаемой.
            if (expanding) {
                renderMetricsPanel()
                // «Нажитое о себе» читается из базы, поэтому приходит вторым
                // движением: ночь, прошедшая в теле агента, экрану о себе не
                // сообщает, и узнать о ней можно только перечитав.
                lifecycleScope.launch {
                    refreshSelfLeader()
                    refreshMirror()
                    refreshConclusions()
                    refreshDesk()
                    renderMetricsPanel()
                }
            }
        }

        // ---- Аварийный стоп (2026-08-24) ----
        //
        // Кнопка теперь действительно работает, поэтому прежнее isEnabled = false
        // убрано. Подтверждения перед остановкой НЕТ намеренно: диалог "вы
        // уверены?" в аварийной ситуации стоит секунды и лишнее касание. Защита
        // от случайного нажатия здесь другая, физическая — кнопка стоит в дальнем
        // верхнем правом углу, самой труднодостижимой точке для большого пальца
        // левой руки. Осознанно дотянуться можно, задеть — почти нет.
        binding.buttonLocalProject.setOnClickListener { chooseLocalProject() }
        binding.buttonForgeArchive.setOnClickListener { browseForgeArchive() }
        binding.buttonForgeChecks.setOnClickListener { browseForgeChecks() }
        binding.buttonStudy.setOnClickListener { showStudy() }
        lifecycleScope.launch { AgentService.studyLine.collect { renderStudy() } }
        binding.buttonStop.setOnClickListener {
            // Порядок важен: сначала запрет, потом обрыв. Если оборвать корутину
            // первой, между обрывом и взводом флага остаётся окно, в котором
            // что-то ещё успело бы пройти через гейт.
            EmergencyStop.triggerManual("Остановлено вручную кнопкой на экране.")
            toteJob?.cancel()
            processObjects.forge.dialogue.clear()
            processObjects.forge.stop()
            AgentService.stop(applicationContext)
            Toast.makeText(this, "Аварийный стоп взведён", Toast.LENGTH_SHORT).show()
        }

        binding.textStopBanner.setOnClickListener { showClearStopDialog() }

        // Состояние читается из потока, а не выставляется в обработчике кнопки.
        // Разница принципиальная: так полоса появится и в том случае, если стоп
        // взведёт что-то внутри системы, а не палец пользователя.
        lifecycleScope.launch {
            EmergencyStop.active.collect { active ->
                if (active) closeLocalProject()
                renderStopState(active)
                if (boardVisible && boardReady != boardAllowed()) refreshForgeBoard()
            }
        }

        // Строка про железо обновляется из потоков, а не по нажатию. Разница
        // важная: уход в утомление видно в тот момент, когда он произошёл, а
        // не задним числом при следующем отчёте.
        renderMetricsPanel()

        // Давление любопытства — с запуска, а не с первого ответа: строка
        // печатается всегда, и до первого хода в ней должно быть число.
        lifecycleScope.launch {
            refreshCuriosity()
            refreshSelfLeader()
            refreshMirror()
            refreshConclusions()
            refreshDesk(suggest = true)
            renderMetricsPanel()
        }

        // Таблица разворота смешанных записей владельца (nav.RetellHolder):
        // один раз за процесс, не в главном потоке. Пока она не загружена или
        // не загрузилась, зеркало снимает смешанные записи, как без разворота;
        // причина видна в строке «Зеркало в отборе:».
        lifecycleScope.launch(Dispatchers.IO) {
            RetellHolder.load { assets.open(RetellHolder.ASSET) }
            withContext(Dispatchers.Main) { renderMetricsPanel() }
        }

        // Словарь начальных форм (nav.LemmaHolder): один раз за процесс, не в
        // главном потоке. Пока не загружен, портрет по теме не ищется
        // (Portrait.topic), причина видна в строке «О собеседнике:».
        lifecycleScope.launch(Dispatchers.IO) {
            LemmaHolder.load { assets.open(LemmaHolder.ASSET) }
            withContext(Dispatchers.Main) { renderMetricsPanel() }
        }

        // Векторы смысла (nav.MeaningHolder) для прибора и веб-поиска: один
        // раз за процесс, не в главном потоке. Пока не загружены, прибор говорит
        // об этом строкой, а веб-поиск работает по словам.
        lifecycleScope.launch(Dispatchers.IO) {
            MeaningHolder.load { assets.open(MeaningHolder.ASSET) }
            withContext(Dispatchers.Main) { renderMetricsPanel() }
        }

        // Детектор порчи слов (llm.WordDamageHolder): один раз за процесс, не в
        // главном потоке. Пока не загружен или не загрузился, перехват ловит
        // только повтор; строка детектора в «Подробно» говорит, какой случай.
        lifecycleScope.launch(Dispatchers.IO) {
            WordDamageHolder.load { assets.open(WordDamageHolder.ASSET) }
            withContext(Dispatchers.Main) { renderMetricsPanel() }
        }

        // Лента переживает пересоздание активности (она одна на процесс), а
        // поле результата — нет: оно создаётся заново и приходит пустым.
        // Поэтому разговор надо отрисовать здесь, иначе после поворота
        // человек увидит чистый экран при живой ленте — и решит, что
        // разговор потерян, хотя в модель по-прежнему уходит вся история.
        // Это хуже настоящей потери: расхождение между тем, что видно, и
        // тем, что происходит.
        // Без этого кликабельная часть строки записей не отзовётся на
        // касание вовсе. Поле ленты лежит внутри прокрутки и растёт по
        // содержимому, поэтому собственная прокрутка у него пустая и с
        // внешней не спорит; если всё же начнёт дёргаться при взмахе —
        // виновата эта строка.
        binding.textResults.movementMethod = LinkMovementMethod.getInstance()

        // То же самое для шторки: без этой строки ссылка на собранную реплику
        // не отзовётся на касание вовсе. Поле шторки лежит в своей прокрутке и
        // растёт по содержимому, как поле ленты, поэтому с внешней не спорит —
        // но если панель начнёт дёргаться при взмахе, виновата эта строка, как
        // и соседняя.
        binding.textMetrics.movementMethod = LinkMovementMethod.getInstance()

        if (!journal.isEmpty || journal.screenTurns.value.isNotEmpty()) {
            binding.textResults.text = renderJournal()
            binding.scrollResults.post { binding.scrollResults.fullScroll(View.FOCUS_DOWN) }
        }
        renderTurnNavVisibility()

        lifecycleScope.launch {
            var previousWeb = journal.screenTurns.value.filterIsInstance<ConversationJournal.Web>()
            var previousLocal = journal.screenTurns.value.lastOrNull() as? ConversationJournal.DocumentReply
            journal.screenTurns.collect { rows ->
                val web = rows.filterIsInstance<ConversationJournal.Web>()
                renderProgress()
                // Местное чтение может завершиться уже после отрисовки вопроса.
                // Сравниваем саму строку, два одинаковых ответа бывают подряд.
                val local = rows.lastOrNull() as? ConversationJournal.DocumentReply
                val newLocal = local != null && local !== previousLocal && !turns.busy.value &&
                    boardVisible && presenceLock.isUnlocked
                previousLocal = local
                if ((web != previousWeb || newLocal) && feedShowsConversation()) {
                    autoScrollIfAtBottom()
                    binding.textResults.text = renderJournal()
                    renderTurnNavVisibility()
                }
                previousWeb = web
            }
        }

        // Прыжок на реплику, а не на пиксель. Счётчик navTurnIndex живёт
        // между нажатиями, поэтому повторные касания идут по ходам подряд,
        // а не возвращают в одно и то же место.
        binding.buttonTurnPrev.setOnClickListener {
            val from = if (navTurnIndex < 0) turnOffsets.size else navTurnIndex
            scrollToTurn((from - 1).coerceAtLeast(0))
        }
        binding.buttonTurnNext.setOnClickListener {
            val from = if (navTurnIndex < 0) -1 else navTurnIndex
            scrollToTurn((from + 1).coerceAtMost(turnOffsets.size - 1))
        }
        binding.buttonDropTurn.setOnClickListener { showDropTurnDialog() }
        binding.buttonRestart.setOnClickListener { showRestartDialog() }
        // Гаснет на время любого хода — и экрана, и тела агента: замок хода
        // один (см. restartBlocked).
        lifecycleScope.launch {
            turns.busy.collect { busy ->
                binding.buttonRestart.isEnabled = !busy
                if (busy) clearDeskOffer() else renderDeskOffer()
            }
        }
        // Чей ход держит замок — в строке хода под строкой железа (см.
        // renderProgress): серая «Начать заново» сама причину не называет.
        lifecycleScope.launch {
            turns.holder.collect { renderProgress() }
        }
        // Строка «Первым:» приходит от тела агента (AgentService.initiativeLine).
        lifecycleScope.launch {
            AgentService.initiativeLine.collect { renderMetricsPanel() }
        }
        // Счёт «Первым» за сутки — оттуда же (AgentService.initiativeTallyLines).
        lifecycleScope.launch {
            AgentService.initiativeTallyLines.collect { renderMetricsPanel() }
        }
        // Строка «Экран суда» — оттуда же (AgentService.courtScreen).
        lifecycleScope.launch {
            AgentService.courtScreen.collect { renderMetricsPanel() }
        }
        lifecycleScope.launch {
            combine(watchdog.zone, watchdog.power) { _, _ -> Unit }
                .collect {
                    if (projectPanel != null && !localProjectSafe()) closeLocalProject()
                    renderMetricsPanel()
                    if (boardVisible && boardReady != boardAllowed()) refreshForgeBoard()
                }
        }

        // Ходы на диск пишет ConversationTurns сам, и без экрана тоже. Экран
        // только показывает исход: отказ записи — словами, и после любого
        // исхода перечитывает счёт на диске.
        lifecycleScope.launch {
            turns.diskEvents.collect { write ->
                if (!write.ok) {
                    journalRestoreLine = "Разговор: ход ${write.index + 1} на диск не записался"
                    renderMetricsPanel()
                }
                // Перечитывается и после неудачи тоже: строка описывает
                // диск, а не исход попытки. Показать после сбоя прежнее
                // число значило бы утверждать, чего мы не проверяли.
                refreshJournalDiskLine()
            }
        }
        // Ход с пустым вопросом провело тело агента (написал первым), и экран
        // о нём иначе не узнает. Ждётся конец хода, а не запись на диск: запись
        // может кончиться раньше, чем ход отпустит замок, и тогда перерисовка
        // не случилась бы (см. ConversationTurns.closedEvents).
        //
        // Свои ходы экран перерисовывает сам, закрыв их, — здесь их не трогать:
        // к ленте он дописывает строки, которых в ней нет. И не посреди идущего
        // хода: в поле дописываются токены, и перерисовка стёрла бы их. Если
        // ход экрана успел начаться, пропуск безвреден: закрыв свой ход, экран
        // перерисует ленту целиком, вместе с ходом агента.
        lifecycleScope.launch {
            turns.closedEvents.collect { index ->
                val byAgent = journal.history().getOrNull(index)?.question?.isEmpty() == true
                if (byAgent && !turns.busy.value) {
                    binding.textResults.text = renderJournal()
                    binding.scrollResults.post { binding.scrollResults.fullScroll(View.FOCUS_DOWN) }
                    renderTurnNavVisibility()
                }
            }
        }
        // Закрытая лента не должна оставаться в активной таблице: иначе
        // следующий запуск предложит поднять разговор, который человек
        // только что закрыл. Но и стирать её нельзя — ходы уходят в архив,
        // и это единственное место на устройстве, где ответы агента
        // остаются после закрытия.
        //
        // ОЧЕРЁДНОСТЬ БЕЗОПАСНА, ХОТЯ ВЫГЛЯДИТ ОПАСНО. Оповещение приходит
        // ПОСЛЕ того, как лента в памяти очищена, — но архив читает ходы с
        // диска, а там они ещё целы. Начни он читать из памяти, закрытие
        // сохраняло бы пустоту.
        journal.onCleared = {
            clearDeskOffer()
            journalRestoreLine = null
            // Новый разговор: подхватывать поданное в закрытом нечего.
            DreamPickup.forget()
            renderMetricsPanel()
            lifecycleScope.launch {
                journalRestoreLine = when (val result = journalStore.archive()) {
                    is JournalStore.ArchiveResult.Archived ->
                        "Разговор закрыт: ${result.count} ходов ушли в архив"
                    // Лента в памяти была, а на диске её нет. Это расхождение
                    // двух хранилищ, и молчать о нём нельзя: значит ходы не
                    // записывались, и архив пуст не потому, что нечего было
                    // класть.
                    is JournalStore.ArchiveResult.Empty ->
                        "Разговор закрыт, но на диске его уже не было"
                    is JournalStore.ArchiveResult.Refused -> result.reason
                }
                // Точка уходит вместе с лентой — то же, что делает «Начать
                // заново» в диалоге восстановления, и по той же причине:
                // иначе на диске остаётся снимок разговора, которого больше
                // нет. Вреда от него нет (точка поднимается только вслед за
                // поднятой лентой, а её уже не будет), но строка «Точка на
                // диске» описывала бы пустоту, и десять мегабайт лежали бы
                // мёртвыми. Два пути закрытия должны кончаться одинаково.
                //
                // Проверка на движок нужна: оповещение приходит от ленты,
                // которая живёт дольше экрана, и модель может быть ещё не
                // загружена.
                if (::llmEngine.isInitialized) {
                    llmEngine.clearStateCheckpoint()
                    checkpointActionLine = llmEngine.getStateCheckpointReport()
                    checkpointDiskLine = llmEngine.getStateCheckpointDiskReport()
                }
                // Перерисовку делает он же, последним действием.
                refreshJournalDiskLine()
            }
        }

        // Первое чтение диска — здесь, а не после загрузки модели. Путь
        // ленты от отпечатка не зависит (в отличие от пути контрольной
        // точки), поэтому число известно всегда, и строка появится даже
        // когда модель не загрузилась вовсе.
        lifecycleScope.launch { refreshJournalDiskLine() }

        tryAutoLoadOnStartup()

        // Два разовых ремонта данных при старте. Оба идемпотентны, у каждого свой
        // флаг в prefs, и оба сознательно ОДНОРАЗОВЫЕ и видимые на экране.
        //
        // Почему не тихо при каждом запуске: молчаливое самолечение маскировало бы
        // новые баги того же класса — если записи снова начнут портиться,
        // автопочинка подчистит следы, и канарейка ничего не покажет. Инструмент
        // наблюдения и невидимый ремонтник в одной системе не уживаются.
        //
        // Каждый флаг ставится ТОЛЬКО после успешного прогона своего ремонта:
        // упавший ремонт повторится при следующем запуске, а не запишется
        // в выполненные.
        //
        // Оба идут последовательно в ОДНОЙ корутине и печатают общий отчёт.
        // Два параллельных launch писали бы в textResults наперегонки, и один
        // результат молча затирал бы другой.
        lifecycleScope.launch {
            val report = mutableListOf<String>()

            // Item 6 (2026-08-22): возвращает в спектр записи, застрявшие в RED
            // без expiryTime из-за прежнего храповика прогрева.
            if (!prefs.getBoolean(KEY_LAYER_REPAIR_DONE, false)) {
                try {
                    val repaired = mediator.repairStuckLayers()
                    prefs.edit().putBoolean(KEY_LAYER_REPAIR_DONE, true).apply()
                    report += if (repaired > 0) {
                        "Ремонт слоёв: $repaired записей возвращено в спектр.\n" +
                            "Нажмите \"Показать память\" — в снимке \"Без срока вообще\" должно уменьшиться."
                    } else {
                        "Ремонт слоёв: застрявших записей не найдено."
                    }
                } catch (e: Exception) {
                    report +=
                        "Ремонт слоёв не выполнен (${e.javaClass.simpleName}) — будет повторён при следующем запуске"
                }
            }

            // Дыра №4, ремонт данных (2026-08-24): исторические вакцина-строки
            // помечены как сказанное пользователем. Из-за этого модель пересказывала
            // человеку его же словами отчёты, которые писал сам агент.
            if (!prefs.getBoolean(KEY_PROVENANCE_REPAIR_DONE, false)) {
                try {
                    val fixed = mediator.repairToteProvenance()
                    prefs.edit().putBoolean(KEY_PROVENANCE_REPAIR_DONE, true).apply()
                    report += if (fixed > 0) {
                        "Ремонт провенанса: $fixed записей агента больше не выдаются за ваши слова."
                    } else {
                        "Ремонт провенанса: неверных пометок не найдено."
                    }
                } catch (e: Exception) {
                    report +=
                        "Ремонт провенанса не выполнен (${e.javaClass.simpleName}) — будет повторён при следующем запуске"
                }
            }

            if (report.isNotEmpty()) {
                binding.textResults.text = report.joinToString("\n\n")
            }
        }

        // Миграция на новое устройство (2026-08-21): buttonSave двухрежимная —
        // короткое нажатие сохраняет, долгое экспортирует память. Долгое нажатие
        // раньше показывало debug-лог модели — убрано по согласованию
        // (сохранность реальных данных важнее).
        //
        // Подпись и цвет этой кнопки здесь больше НЕ задаются: они живут в
        // разметке. Прежние две строки перекрывали её оттуда и возвращали
        // двухэтажный текст поверх новой вёрстки.

        binding.buttonSave.setOnClickListener {
            MoveState.holdReason(this)?.let {
                Toast.makeText(this, "Не сохраняю: $it", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val text = binding.editTextInput.text.toString()
            if (text.isBlank()) {
                Toast.makeText(this, "Введите текст", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            lifecycleScope.launch {
                // Дыра №4: провенанс задаётся явно. Это ручной ввод пользователя —
                // единственное место в проекте, где USER_STATED действительно верен.
                val result = mediator.saveEvent(
                    content = text,
                    source = SourceKind.USER_STATED,
                    confidence = ConfidenceLevel.OBSERVED
                )
                // Поле пустеет только когда запись действительно прибавилась. На
                // дословном повторе в памяти не появилось ничего, и стереть
                // набранное значило бы забрать текст, не дав ничего взамен, —
                // причём именно в том случае, когда человек, возможно, хотел
                // написать другое и промахнулся.
                if (result.stored) binding.editTextInput.text.clear()
                showSaveResult(result)
            }
        }

        binding.buttonSave.setOnLongClickListener {
            binding.buttonSave.isEnabled = false
            binding.textResults.text = "Выгружаю базы (чекпоинт + копирование)..."
            lifecycleScope.launch {
                // Последний запрос разговора — отдельным файлом рядом с базами:
                // это не база, и в счёт «Выгружено баз» он не входит. Пишется
                // ПЕРВЫМ: он живёт только в памяти процесса, а копирование баз
                // идёт долго, и если процесс за это время убьют (на телефоне
                // на грани памяти это бывает), базы на диске уцелеют, а запрос
                // пропадёт насовсем.
                val prompt = DatabaseExporter.exportTextToDownloads(
                    applicationContext, "последний запрос", "posledniy_zapros",
                    llmEngine.lastConversationPrompt,
                )
                // Отчёт по каждой базе отдельно: одна выгруженная база и все
                // выгруженные базы обязаны выглядеть по-разному, иначе пропуск
                // неотличим от успеха. Текст собирает DatabaseExporter.describe.
                val outcomes = DatabaseExporter.exportAllToDownloads(applicationContext)
                binding.buttonSave.isEnabled = true
                binding.textResults.text = DatabaseExporter.describe(outcomes) + "\n" +
                    (if (prompt.ok) "${prompt.label}: ${prompt.exportedName}" else "${prompt.label}: ${prompt.failure}")
            }
            true
        }

        binding.buttonShow.setOnClickListener { openMemoryView() }
        onBackPressedDispatcher.addCallback(this, backToConversationCallback)
        // Любая перезапись поля — и показ памяти, и лента, и токены ответа —
        // проходит здесь, поэтому состояние выхода не нужно помечать в каждом
        // из мест, где поле перезаписывается.
        binding.textResults.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = syncBackToConversation()
        })

        binding.buttonShow.setOnLongClickListener {
            setDetailsExpanded(false)
            binding.textResults.text = codingTask.getDebugLog()
            true
        }

        binding.buttonDocument.setOnClickListener {
            fun chooseFile() {
                presenceLock.beginExternalPicker()
                // Формат проверяется после выбора по имени и содержимому.
                pickDocument.launch(arrayOf("*/*"))
            }
            val draft = processObjects.documentDraft.value
            if (draft == null || draft.format != "txt") {
                chooseFile()
            } else {
                AlertDialog.Builder(this).setItems(arrayOf("Выбрать файл", "Сводка на компьютере", "Забрать сводку")) { _, item ->
                    if (item == 0) chooseFile() else showComputerTxt(draft, receiptOnly = item == 2)
                }.show()
            }
        }
        binding.removeDocument.setOnClickListener { processObjects.documentDraft.value = null }
        lifecycleScope.launch {
            processObjects.documentDraft.collect { draft ->
                binding.attachedDocument.text = draft?.name.orEmpty()
                binding.documentDraft.visibility = if (draft == null) View.GONE else View.VISIBLE
                refreshSendWithoutModel()
            }
        }
        // Кнопка-микрофон (docs/audio.md п.8): записать звук с экрана теми же
        // приборами, строка вердикта — в ленту приложения. Не ход: показание
        // прибора на экране, в модель и память не идёт.
        binding.buttonMic.setOnClickListener { micTapped() }
        binding.buttonMic.setOnLongClickListener {
            if (MicRecorder.isRecording) false else {
                chooseSpeech()
                true
            }
        }
        if (MicRecorder.isRecording) binding.buttonMic.setImageResource(R.drawable.ic_stop_record)

        // Голосовое прерывание (docs/audio.md п.9): строку о перебивании
        // собирают те же приборы и тот же движок слов, что у кнопки, —
        // разницы между «сказал в микрофон» и «нажал кнопку» слух не видит;
        // показывается строка так же — в ленту приложения.
        AgentVoice.hearing = AgentVoice.Hearing { pcm, millis ->
            MicLine.read(pcm, millis, SpeechOnPhone.asr(this@MainActivity), MicRecorder.lastTuning)
        }
        AgentVoice.onHeardLine = { read -> handleMicRead(read) }

        binding.saveChatDocument.setOnClickListener {
            presenceLock.beginExternalPicker()
            lifecycleScope.launch {
                try {
                    val name = withContext(Dispatchers.IO) {
                        val output = requireNotNull(processObjects.tasks.appFile()) { "Файл недоступен" }
                        java.io.File(cacheDir, "document-export").writeBytes(output.second)
                        output.first
                    }
                    exportDocument.launch(name)
                } catch (e: Exception) {
                    presenceLock.endExternalPicker()
                    Toast.makeText(this@MainActivity, e.message, Toast.LENGTH_LONG).show()
                }
            }
        }

        binding.buttonLoadModel.setOnClickListener {
            val folderUriString = prefs.getString(KEY_MODEL_FOLDER_URI, null)
            if (folderUriString == null) {
                pickFolderLauncher.launch(null)
                return@setOnClickListener
            }
            val folderUri = Uri.parse(folderUriString)
            val models = try {
                scanModelFolder(folderUri)
            } catch (e: Exception) {
                Toast.makeText(this, "Папка недоступна (${e.javaClass.simpleName}) — выберите заново", Toast.LENGTH_LONG).show()
                pickFolderLauncher.launch(null)
                return@setOnClickListener
            }
            if (models.isEmpty()) {
                Toast.makeText(this, "В папке нет файлов .gguf", Toast.LENGTH_SHORT).show()
            } else {
                showModelChooser(models)
            }
        }

        binding.buttonLoadModel.setOnLongClickListener {
            pickFolderLauncher.launch(null)
            true
        }

        binding.editTextInput.doAfterTextChanged { refreshSendWithoutModel() }

        // Короткое нажатие — обычный текстовый разговор. Аварийный стоп его НЕ
        // глушит намеренно: этот путь не проходит через ActionGate и вообще
        // ничего не делает с устройством, зато остаётся единственным способом
        // что-то спросить у системы, пока она стоит.
        binding.buttonSend.setOnClickListener {
            // Голос договорить не должен: новая реплика — инициатива
            // владельца, она перебивает речь с затуханием (audio.AgentVoice).
            AgentVoice.stop("новый вопрос")
            // Переезд (move.MoveState): память должна остаться той, что уехала или едет.
            MoveState.holdReason(this)?.let {
                Toast.makeText(this, "Не отвечаю: $it", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            // Хвост 20: числа прошлого прогона стираются ДО всех проверок.
            // Иначе несостоявшийся запуск оставляет их на экране, и они
            // читаются как относящиеся к нынешнему.
            // Строка слуха с экрана — показание прибора, она выполнена: к
            // следующему вопросу отношения не имеет.
            screenHeardLine = null
            clearRunMetrics()

            val userText = binding.editTextInput.text.toString()
            processObjects.forge.dialogue.dropWatch()
            if (inquiryJob?.isActive == true) {
                Toast.makeText(this, "Ещё идёт местная проверка", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            waitingTool?.cancel()
            val askedPromise = promiseQuestion?.takeIf { (row, _) ->
                row === journal.screenTurns.value.lastOrNull() && row.afterTurn == journal.turnCount
            }?.second
            clearDeskOffer()
            if (askedPromise != null && boardAllowed() && !turns.busy.value && processObjects.documentDraft.value == null) {
                val answer = runCatching { curiosityFollowUps.resolve(askedPromise, userText) }
                    .getOrElse {
                        deskReason = "Не удалось записать ответ об обещании."
                        if (DeskInitiative.resolution(userText) != null) deskReason else null
                    }
                if (answer != null) {
                    binding.editTextInput.text.clear()
                    journal.showDocumentReply(userText, answer, null)
                    backToConversation()
                    lifecycleScope.launch { refreshDesk() }
                    return@setOnClickListener
                }
            }
            val draft = processObjects.documentDraft.value
            val document = documentFor(userText)
            val documentQuestion = ChatDocuments.chatLabel(userText, draft?.name)
            if (userText.isBlank() && draft == null) {
                val hint = if (isToteRunning) "Введите вопрос" else "Введите запрос для генерации"
                Toast.makeText(this, hint, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (journal.pendingWeb != null) {
                Toast.makeText(this, "Поиск уже идёт", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            // Только текущий вопрос и его источник. Ни прошлый документ,
            // ни проект самого агента в снимок не входят.
            val inquiry = if (draft != null) ProjectInquiry.attachment(
                if (userText.isBlank() && draft.format in setOf("kt", "py")) "Разбери код" else userText,
                draft.name, draft.text
            )
                else ProjectInquiry.inline(userText)?.takeUnless {
                    !it.isPython && ProjectGraph.snippet(userText) != null &&
                        ProjectInquiry.targets(it.header).isNullOrEmpty() && it.probe() == null
                } ?: ProjectInquiry.pasted(userText)
            if (inquiry == null && (draft?.format == "kt" || draft?.format == "py")) {
                Toast.makeText(this, "Задайте вопрос о коде или уберите вложение", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (inquiry != null) {
                if (!presenceLock.isUnlocked || isToteRunning || EmergencyStop.isActive() ||
                    MoveState.holdReason(applicationContext) != null || inquiryJob?.isActive == true) {
                    Toast.makeText(this, "Сейчас разбор запрещён или уже выполняется задача.", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                processObjects.forge.dialogue.clear()
                binding.editTextInput.text.clear()
                if (draft != null) processObjects.documentDraft.compareAndSet(draft, null)
                waitingInquiry?.cancel()
                waitingInquiry = lifecycleScope.launch {
                    fun valid() = presenceLock.isUnlocked && boardVisible && !isToteRunning &&
                        !EmergencyStop.isActive() && MoveState.holdReason(applicationContext) == null
                    if (!localProjectSafe() && valid()) {
                        val why = projectWaitReason()
                        journal.showDocumentReply(inquiry.header, "Разбор отложен, $why. Сам продолжу на открытом экране.", draft?.name)
                        backToConversation()
                        combine(watchdog.zone, watchdog.power, turns.busy, processObjects.forge.observation) { _, _, _, _ ->
                            !valid() || localProjectSafe()
                        }.first { it }
                    }
                    if (!valid() || !localProjectSafe() || inquiryJob?.isActive == true) return@launch
                    val active = coroutineContext[kotlinx.coroutines.Job]!!
                    inquiryJob = active
                    val result = withContext(Dispatchers.Default) {
                        inquiry.answer { active.isActive && localProjectSafe() }
                    }
                    if (presenceLock.isUnlocked && !isToteRunning && localProjectSafe() && result != null) {
                        journal.showDocumentReply(inquiry.header, result, draft?.name,
                            lead = ProjectInquiry.lead(result))
                        backToConversation()
                        inquiry.probe()?.let { checkExpression(it, ActionProvenance.CODE) }
                    } else Toast.makeText(this@MainActivity, "Разбор остановлен", Toast.LENGTH_SHORT).show()
                }
                return@setOnClickListener
            }
            val outputFile = ChatDocuments.requestsAppFile(userText)
            if (document != null && isToteRunning && !outputFile) {
                Toast.makeText(this, "Дождитесь завершения прогона, чтобы отправить документ", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val dialogue = processObjects.forge.dialogue
            val plain = draft == null && document == null && !outputFile
            if (!plain || !presenceLock.isUnlocked || EmergencyStop.isActive() || isToteRunning) dialogue.clear()
            if (plain) {
                val project = if (dialogue.active) null else ChatTaskPlan.projectDiscussion(userText)
                val build = project != null || ChatTaskPlan.forgeBuildRequest(userText)
                if (dialogue.active || build) {
                    if (!presenceLock.isUnlocked || EmergencyStop.isActive() || isToteRunning) {
                        Toast.makeText(this, "Диалог Кузницы приостановлен. Проверьте допуск и текущий прогон.", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    val reply = if (project == null) ChatTaskPlan.receiveForge(dialogue, userText, build)
                        else dialogue.receive(project, true, com.uroboros.will.tasks.ForgeDialogue.ProjectTurn.START)
                    if (reply != null) {
                        binding.editTextInput.text.clear()
                        journal.showDocumentReply(userText, reply.message, null)
                        backToConversation()
                        reply.project?.let { offerExpenseProject(it) }
                        reply.task?.let { task ->
                            val uri = reply.selected?.let { Uri.parse(it) }
                            val id = if (uri == null) ForgeAdmission.TASK_ORDER else ForgeAdmission.REPAIR_ORDER
                            confirmForge(userText, id, uri, task, question = reply.question, originalHash = reply.originalHash)
                        }
                        return@setOnClickListener
                    }
                }
                if (ChatTaskPlan.forgeRunRequest(userText)) {
                    binding.editTextInput.text.clear()
                    backToConversation()
                    confirmForge(userText)
                    return@setOnClickListener
                }
            }
            val orderId = ForgeOrder.requested(userText)
            if (orderId != null && draft == null && document == null && !outputFile) {
                if (isToteRunning) {
                    Toast.makeText(this, "Дождитесь завершения прогона для проверки постановки", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                binding.editTextInput.text.clear()
                backToConversation()
                lifecycleScope.launch {
                    val answer = withContext(Dispatchers.IO) {
                        try {
                            ForgeOrder.read(orderId) { name ->
                                assets.open("forge-orders/$name").use {
                                    it.readBytes().decodeToString(throwOnInvalidSequence = true)
                                }
                            }.summary()
                        } catch (e: CancellationException) { throw e }
                        catch (_: java.io.FileNotFoundException) {
                            "Постановка $orderId не проверена. Заказ или источник отсутствует в снимке этой сборки."
                        } catch (e: Exception) {
                            "Постановка $orderId не проверена. " + (e.message ?: e.javaClass.simpleName).take(200)
                        }
                    }
                    journal.showDocumentReply(userText, answer, null)
                }
                return@setOnClickListener
            }
            if (draft == null && document == null && !outputFile && !isToteRunning &&
                ProjectGraph.accepts(userText)) {
                binding.editTextInput.text.clear()
                binding.textProjectStudy.text = "Анализирую код на устройстве"
                backToConversation()
                lifecycleScope.launch {
                    val answer = processObjects.project.answer(userText)
                    binding.textProjectStudy.text = answer.lineSequence().take(2).joinToString("\n")
                    journal.showDocumentReply(userText, answer, null, lead = answer)
                }
                return@setOnClickListener
            }
            if (plain && !dialogue.active && !isToteRunning) {
                val choice = LocalTools.request(userText)
                    ?: if (!llmEngine.isLoaded) LocalTools.withoutModel(userText) else null
                if (choice != null) {
                    if (!boardVisible || !presenceLock.isUnlocked || EmergencyStop.isActive() ||
                        MoveState.holdReason(this) != null) {
                        Toast.makeText(this, "Проверка запрещена до снятия блокировки.", Toast.LENGTH_LONG).show()
                        return@setOnClickListener
                    }
                    binding.editTextInput.text.clear()
                    backToConversation()
                    inspectLocal(userText, choice, deskGeneration)
                    return@setOnClickListener
                }
            }
            val repositoryUrl = if (document == null && !SearchIntent.forbidsSearch(userText))
                processObjects.search.repositoryFile("app", userText) else null
            if (repositoryUrl != null) {
                submitLinkOpen(repositoryUrl, userText)
                binding.editTextInput.text.clear()
                return@setOnClickListener
            }
            if (outputFile || (document == null && processObjects.tasks.accepts(userText))) {
                val history = journal.history()
                val carry = journal.carry
                val askedAt = System.currentTimeMillis()
                lifecycleScope.launch {
                    val desk = try { withContext(Dispatchers.IO) { deskView.forAgent() } }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { listOf("Доска обещаний и пробелов сейчас недоступна.") }
                    val initiative = InitiativeHolder.meter(InitiativeHolder.read(journal.history()))
                    val previousId = processObjects.tasks.appStatus.value?.id
                    val context = withContext(Dispatchers.Default) {
                        TaskConversation.screen(history, askedAt, desk + initiative, carry)
                    }
                    val reply = processObjects.tasks.submit(userText, context,
                        appDocument = document, newAppAttachment = draft != null)
                    if (outputFile && previousId != processObjects.tasks.appStatus.value?.id) {
                        draft?.let { markDocumentSent(it) }
                        if (binding.editTextInput.text.toString() == userText) binding.editTextInput.text.clear()
                    }
                    if (reply != processObjects.tasks.appStatus.value?.answer) {
                        Toast.makeText(this@MainActivity, reply, Toast.LENGTH_LONG).show()
                    }
                }
                if (!outputFile) binding.editTextInput.text.clear()
                backToConversation()
                return@setOnClickListener
            }
            if (document != null && (userText.isBlank() || !llmEngine.isLoaded)) {
                val answer = if (userText.isBlank()) "Документ получен. Можете задать вопрос о его содержимом."
                else {
                    val excerpt = TgWords.cut(document.text, 1500)
                    "Вижу файл «${document.name}». Для ответа по содержимому загрузите модель.\n\nФрагмент текста\n$excerpt"
                }
                journal.showDocumentReply(documentQuestion, answer, draft?.name,
                    lead = if (userText.isBlank()) null else "Вижу документ. Чтобы ответить по нему, нужно загрузить модель.")
                markDocumentSent(document, awaitingQuestion = userText.isBlank())
                binding.editTextInput.text.clear()
                backToConversation()
                return@setOnClickListener
            }
            val searchCommand = if (document == null) ownerSearch(userText) else null
            searchCommand?.let { command ->
                submitWebSearch(command, userText)
                if (command !is SearchCommand.Find || command.query.length <= MAX_QUERY_LENGTH) {
                    binding.editTextInput.text.clear()
                }
                return@setOnClickListener
            }
            // Ссылка в тексте — ход «открываю и пересказываю», как у веб-поиска:
            // она не идёт ни в разговор с моделью, ни в очередь вопросов цикла.
            LinkFollow.plainTextUrl(userText)?.takeIf { document == null && !SearchIntent.forbidsSearch(userText) }?.let { url ->
                submitLinkOpen(url, userText)
                binding.editTextInput.text.clear()
                return@setOnClickListener
            }
            if (!llmEngine.isLoaded && !isToteRunning) {
                Toast.makeText(this, "Модель не загружена", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            // Модель одна, и разговор важнее суда: идущий разбор уступает, а
            // ответ ждёт, пока он отпустит модель (awaitJudgeYield). Вопрос
            // поверх идущего разбора сбил бы разбору его повторяемые настройки
            // выдачи, а ответу — разговорные, поэтому именно ждёт, а не идёт
            // рядом.
            val judgeRunning = AgentService.state.value is AgentService.RunState.Running
            if (judgeRunning) AgentService.yieldToConversation(applicationContext)

            if (isToteRunning) {
                // Ёмкость канала к циклу — ОДИН вопрос (см.
                // SimplePendingQuerySource). Раньше второй вопрос молча затирал
                // первый: на экране оба выглядели отправленными, а до агента
                // доходил только последний.
                //
                // Отказ показывается человеку, и текст в поле при отказе НЕ
                // стирается. Стереть значило бы заставить набирать заново то,
                // что мы отказались принять.
                val accepted = pendingQuerySource.submit(userText)
                if (accepted) {
                    binding.editTextInput.text.clear()
                    Toast.makeText(this, "Вопрос отправлен агенту", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(
                        this,
                        "Предыдущий вопрос ещё не обработан — дождитесь ответа",
                        Toast.LENGTH_LONG
                    ).show()
                }
                return@setOnClickListener
            }

            binding.buttonSend.isEnabled = false
            showProgress("Идёт генерация...")
            // Реплика ушла — ответ должен быть виден: открытая шторка стоит на
            // месте ленты и закрыла бы его.
            setDetailsExpanded(false)

            lifecycleScope.launch {
                if (judgeRunning) awaitJudgeYield()
                // Записи уйдут в промпт и будут участвовать в ответе — это
                // единственное обращение, за которое засчитывается польза.
                //
                // Реплики владельца из ленты — источник окна темы (см.
                // DolmenCircle): короткое «да, давай» находит записи по тому,
                // о чём говорили последние ходы.
                //
                // Реплики, которые модель увидит в этом запросе — вся лента и
                // текущая, — в исключении: запись того же текста дала бы одну
                // реплику дважды (см. excludedTexts у getContextWithSummary).
                // Текущая нужна отдельно: в ленте её ещё нет, а старая запись
                // того же текста нашлась бы окном вопроса первой.
                //
                // Прошлый ответ агента — по нему касание признаётся
                // подсказанным (см. promptedStems в HourglassMemory.kt).
                val ribbonQuestions = journal.history().map { it.question }
                // Строка карты окна; по той же карте ищет окно темы круга
                // (nav.WindowMap, DolmenCircle.themeWords).
                windowMapLine = runCatching {
                    val started = System.currentTimeMillis()
                    val map = WindowMap.of(
                        journal.history().map { WindowMap.Turn(it.question, it.at) },
                        userText, started, LemmaHolder.loaded,
                    )
                    WindowMap.meterLine(map, System.currentTimeMillis() - started)
                }.getOrElse { WindowMap.meterLine(null, null, it.javaClass.simpleName) }
                // Архив ленты — для своей речи агента и счёта рассказанных снов.
                // null — не читается: оба молчат с этой причиной, ход идёт.
                val archive = journalStore.readArchive()
                // Слова на краях разговоров — прибор для словаря обычая
                // (nav.ConversationEdges); на ход не влияет.
                edgesLine = runCatching {
                    val ribbons = archive?.groupBy { it.archiveIndex }?.values
                        ?.map { rows -> rows.sortedBy { it.turnIndex }.map { it.question } }
                    ConversationEdges.meterLine(
                        ribbons?.let { ConversationEdges.of(it, LemmaHolder.loaded) }, ribbons?.size ?: 0,
                    )
                }.getOrElse { "Края разговоров: не посчитались (${it.javaClass.simpleName})" }
                // Пробелы (Gaps) — прибор и второй источник выхода «спросить»
                // (CuriosityAsk.decideGap ниже). Собираются по архиву и открытой
                // ленте заново на каждом ходе; ход идёт, что бы с ними ни
                // случилось. Не собрались — null: о пробеле не спрашивается.
                val gapsFound: Result<List<Gaps.Gap>>? = archive?.let {
                    runCatching {
                        Gaps.of(
                            it.map { a -> Gaps.Turn(a.question, a.agentContent, a.archiveIndex) } +
                                journal.history().map { t -> Gaps.Turn(t.question, t.agentContent, -1) }
                        )
                    }
                }
                // Пробел о себе (SelfGap) — имя: на вопрос владельца об имени
                // агента, когда тот упирался в отсутствие имени не впервые,
                // агенту предлагается выбрать имя самому. Строка выхода идёт
                // первой из выходов любопытства (ниже). Не собрался — не
                // предлагается, ход идёт.
                val selfGapState: Result<SelfGap.State>? = archive?.let {
                    runCatching { SelfGap.of(selfGapReader.turns(it, journal.history())) }
                }
                val selfGapDecision: SelfGap.Decision = when {
                    selfGapState == null -> SelfGap.Decision.Refuse("архив ленты не прочитался")
                    selfGapState.isFailure -> SelfGap.Decision.Refuse("не собрался")
                    else -> SelfGap.decide(selfGapState.getOrThrow(), userText)
                }
                // Слова облака читаются, только когда строка пойдёт; не
                // посчитались — строка без перечня (SelfGap.line).
                val selfGapLine = if (selfGapDecision !is SelfGap.Decision.Offer) null else SelfGap.line(
                    runCatching { selfGapReader.cloudWords(archive) }.getOrDefault(emptyList())
                )
                val selfGapPart = selfGapState?.getOrNull()?.let { SelfGap.meterPart(it, selfGapDecision) }
                    ?: ("о себе: " + (selfGapDecision as SelfGap.Decision.Refuse).reason)
                gapsLine = when {
                    gapsFound == null -> "Пробелы: архив ленты не прочитался"
                    gapsFound.isFailure -> "Пробелы: не собрались (${gapsFound.exceptionOrNull()?.javaClass?.simpleName})"
                    else -> Gaps.meterLine(gapsFound.getOrThrow(), userText)
                } + " · " + selfGapPart
                // Адрес вопроса — о ком он (Coordinates.addressInRibbon). На
                // адрес «агент» зеркало снимает записи с чужим «я»
                // (MirrorFilter) — в отборе до раздачи мест и ниже, на стыке
                // с дверью сна и ассоциацией.
                val address = Coordinates.addressInRibbon(
                    journal.history().map { it.question to it.at }, userText, System.currentTimeMillis(),
                )
                // Реплики владельца нынешнего разговора — тема для окна темы и
                // зацепка для просьбы вспомнить без якоря. После часа тишины
                // прежний разговор их не держит (nav.WindowMap.episodeOf).
                val episodeQuestions = WindowMap.episodeOf(
                    journal.history().map { WindowMap.Turn(it.question, it.at) }, System.currentTimeMillis(),
                ).map { it.question }
                // Просьба вспомнить давнее (nav.RecallRequest): холод и своя речь
                // садятся первыми, своя речь ищется на любой вопрос.
                val recallPlan = RecallRequest.plan(userText, episodeQuestions, LemmaHolder.loaded, address)
                // Своя речь агента — окно архива ленты, на вопрос к агенту или
                // с просьбой вспомнить (см. OwnSpeech, RecallRequest). Время
                // старого хода — не позже закрытия разговора (Coordinates.turnTime).
                // Туда же — ответы агента в телеграме (gate.ChatOwnSpeech).
                val ownAsked = address == Coordinates.Address.AGENT || recallPlan != null
                val chatOwn = if (ownAsked && archive != null) chatOwnTurns() else null
                // Сверка заявок о себе с памятью (dream.SelfClaim): одна на ход —
                // для своей речи ниже и для строки о прошлом ответе в реплике.
                // Не прочиталась — сверки нет, строка «Выдумки:» говорит почему.
                val claimRead = runCatching { SelfClaimReader.checker(applicationContext) }
                val claimChecker = claimRead.getOrNull()
                val ownSifted =
                    if (!ownAsked || archive == null) null
                    else OwnSpeech.sift((archive.map { row ->
                        OwnSpeech.Turn(
                            answer = row.agentContent,
                            question = row.question,
                            records = journalStore.recordTexts(row),
                            at = Coordinates.turnTime(row.at, row.question, row.archivedAt) { null }.at,
                            serviceBlocks = journalStore.serviceBlocks(row),
                            dreamNote = row.dreamNote,
                        )
                    } + chatOwn?.getOrNull().orEmpty()).let { claimChecker?.mark(it) ?: it })
                val ownSaid =
                    if (ownSifted == null) emptyList()
                    else OwnSpeech.search(ownSifted.said, RecallRequest.topicText(userText, recallPlan))
                // Прибор: что из телеграма дошло до окна своей речи. Встаёт в
                // конец строки круга; не искалась — строки нет.
                val chatOwnPart = chatOwn?.let { read ->
                    " · из телеграма — " + ChatOwnSpeech.screenMeter(
                        read.exceptionOrNull()?.javaClass?.simpleName,
                        ownSifted?.said.orEmpty().count { it.where != null },
                        ownSaid.count { it.where != null },
                    )
                }.orEmpty()
                // Проверка на прочность (nav.Prochnost). Реплику с экрана
                // набрал владелец, но от него она, только если вся — его своя
                // речь: подпись или пересказ («Клод: тебя зовут Вася») —
                // чужая заявка, и наречением её не считать (граница —
                // ForeignSpeech.ownSentences). Свою речь для «ты сам говорил» ищет по всему
                // архиву и открытой ленте, а не только на вопрос к агенту:
                // ссылка на прежние слова бывает в любом вопросе. Архив не
                // прочитался — найденное null: строка о прежних словах молчит,
                // прибор говорит почему.
                foreignSpeechLine = ForeignSpeech.meter(userText)
                val prochnostTrigger = Prochnost.trigger(userText, fromOwner = ForeignSpeech.allOwn(userText), painShift = null)
                val prochnostOwnWords = prochnostTrigger is Prochnost.Trigger.Active &&
                    Prochnost.Kind.OWN_WORDS in prochnostTrigger.kinds
                val prochnostSaid: List<String>? = when {
                    !prochnostOwnWords -> emptyList()
                    archive == null -> null
                    else -> runCatching {
                        // Выдумка о себе не в счёт и здесь (dream.SelfClaim).
                        OwnSpeech.sift(
                            (archive.map { row ->
                                OwnSpeech.Turn(
                                    answer = row.agentContent,
                                    question = row.question,
                                    records = journalStore.recordTexts(row),
                                    at = null,
                                    serviceBlocks = journalStore.serviceBlocks(row),
                                    dreamNote = row.dreamNote,
                                )
                            } + journal.history().map { turn ->
                                OwnSpeech.Turn(
                                    answer = turn.agentContent,
                                    question = turn.question,
                                    records = turn.records.map { it.text },
                                    at = turn.at,
                                    serviceBlocks = EchoCheck.serviceBlocks(turn),
                                    dreamNote = turn.dreamNote,
                                )
                            }).let { claimChecker?.mark(it) ?: it }
                        ).said.map { it.sentence }
                    }.getOrNull()
                }
                val prochnostNote = Prochnost.note(
                    prochnostTrigger, userText, prochnostSelfLines(), prochnostSaid?.let { Prochnost.foundIn(it, userText) },
                )
                prochnostLine = Prochnost.meter(prochnostTrigger, prochnostNote, archiveRead = prochnostSaid != null)
                // Портрет собеседника — его слова о себе по провенансу
                // (Portrait). Ищется на каждом ходе, модели идёт по поводу:
                // на вопрос о собеседнике — весь, на тему реплики — строки
                // темы, иначе ничего (Portrait, «КОГДА ИДЁТ МОДЕЛИ»). Только
                // чтение базы: записи не греются. Сбой поиска — словами в
                // строке прибора, ход идёт без портрета.
                // Имя собеседника (NameClaim) — тем же чтением, по тем же записям.
                // Ключ владельца в телеграме — чьи записи из канала его (Coordinates.speakerOf).
                val ownerKey = ChatPrefs.owner(applicationContext)?.key?.id
                val portraitFound: Result<Triple<Portrait.Result, List<Sticker>, NameClaim.Result>> =
                    runCatching {
                        val db = MemoryDatabase.getInstance(applicationContext)
                        // Горячий путь читает только записи владельца, а не всю
                        // базу (разбор §2.1): портрет и имя смотрят записи одной
                        // персоны — SQL-предфильтр по говорящему (StickerDao.
                        // recordsOf, параметры из Coordinates.speakerQuery —
                        // обратного к speakerOf), вместо полного морфологического
                        // разбора всей базы на каждом ходе.
                        val mine = Coordinates.speakerQuery(PersonKey.OWNER, ownerKey)
                            .let { db.stickerDao().recordsOf(it.speaker, it.noSpeakerSource) }
                        // Ночные отметки: факты первыми, устаревшее — вон из
                        // портрета (dream.FactsReader). Пары устаревания строятся
                        // внутри одной персоны (FactAgingStep), поэтому пары
                        // чужих людей в этот список не входят и владельцевому
                        // портрету их не видно.
                        val night = FactsReader.read(db, mine)
                        Triple(
                            Portrait.of(mine, current = userText, ownerKey = ownerKey, marks = night.marks, outdated = night.outdated),
                            mine, NameClaim.of(mine, ownerKey = ownerKey),
                        )
                    }
                val portrait = portraitFound.getOrNull()?.first
                val portraitAsks = Portrait.asksAbout(userText)
                // Тема — по словарю начальных форм (LemmaHolder); не загружен —
                // по теме не ищется, вопрос о собеседнике работает.
                val lemmaDictionary = LemmaHolder.loaded
                val portraitTopicFound: Result<Portrait.Topic>? =
                    if (portraitAsks || portrait == null || lemmaDictionary == null) null else runCatching {
                        Portrait.topic(portrait, portraitFound.getOrThrow().second, userText, lemmaDictionary, ownerKey = ownerKey)
                    }
                val portraitTopic = portraitTopicFound?.getOrNull()
                val portraitReason = Portrait.reasonOf(portraitAsks, portraitTopic)
                val portraitFed = Portrait.fedLines(portraitReason, portrait, portraitTopic)
                // Имя идёт только с ответом на вопрос о собеседнике (Portrait.recall).
                val ownName = portraitFound.getOrNull()?.third?.takeIf { portraitReason == Portrait.Reason.QUESTION }
                // Запись из портрета общим отбором этого хода не подаётся
                // (см. Portrait, «КАК ИДЁТ МОДЕЛИ»).
                val portraitIds = portraitFed.mapTo(HashSet()) { it.recordId }
                // Строки портрета — пересказом, по таблице разворота мимо
                // выключателя смешанных (RetellHolder.loaded). Нет таблицы —
                // портрет модели не подаётся, прибор говорит почему.
                // Пересказ считается здесь, до круга: сколько строк портрета
                // уйдёт модели, столько мест общего потолка он и занимает
                // (DolmenCircle.circleSeats — почему круг садится после).
                val portraitTable = RetellHolder.loaded
                val portraitRetold: List<Pair<Sticker, String>> =
                    if (portraitFed.isEmpty() || portraitTable == null) emptyList() else {
                        val byId = portraitFound.getOrThrow().second.associateBy { it.id }
                        portraitFed.mapNotNull { line ->
                            val sticker = byId[line.recordId] ?: return@mapNotNull null
                            Retelling.retell(line.sentence, portraitTable).text?.let { sticker to it }
                        }.take(DolmenCircle.RECORDS_CEILING)
                    }
                val missedTopic = gapsFound?.getOrNull()?.lastOrNull {
                    it.missed.isNotEmpty() && Gaps.touches(it, userText)
                }
                val contextResult = mediator.getContextWithSummary(
                    purpose = RetrievalPurpose.ANSWERING_USER,
                    query = userText,
                    limit = 5,
                    recentQuestions = episodeQuestions + listOfNotNull(missedTopic?.question),
                    excludedTexts = ribbonQuestions + userText,
                    previousAnswer = journal.history().lastOrNull()?.agentContent,
                    address = address,
                    ownSpeechFound = if (address == Coordinates.Address.AGENT || recallPlan != null) ownSaid.size else null,
                    ownSpeechServiceDropped = ownSifted?.serviceDropped ?: 0,
                    seats = DolmenCircle.circleSeats(portraitRetold.size),
                    recall = recallPlan,
                )
                // Облако адреса — прибор хода; в отбор и в модель не идёт (Clouds).
                cloudLine = if (address == Coordinates.Address.UNDEFINED) {
                    Clouds.addressLine(address, null, null)
                } else {
                    runCatching {
                        val sources = cloudSources(archive).sources
                        val now = System.currentTimeMillis()
                        val dictionary = LemmaHolder.loaded
                        Clouds.addressLine(
                            address,
                            Clouds.of(PersonKey.OWNER, sources, now, dictionary),
                            Clouds.of(PersonKey.AGENT, sources, now, dictionary),
                        )
                    }.getOrElse { Clouds.addressLine(address, null, null, it.javaClass.simpleName) }
                }
                circleLine = contextResult.circle + chatOwnPart
                // Прибор «смысл» (nav.Meaning): что прибавил бы к кругу поиск по
                // смыслу. Модели не подаётся, отбор не меняет. Считается в
                // стороне от ответа, чтобы не задерживать его, — строка встанет
                // в «Подробно», когда досчитается. Записи — те же, что уже
                // прочитал портрет: второго чтения базы нет.
                val meaningFor = ++meaningTurn
                val meaningAll = portraitFound.getOrNull()?.second
                val meaningTaken = contextResult.stickers.mapTo(HashSet()) { it.id } + portraitIds
                val meaningFree = (DolmenCircle.circleSeats(portraitRetold.size) - contextResult.stickers.size -
                    contextResult.ownSpeechSeated).coerceAtLeast(0)
                val meaningExcluded = ribbonQuestions + userText
                val meaningAddress = address
                lifecycleScope.launch(Dispatchers.Default) {
                    val line = if (meaningAll == null) "Смысл (модели не подаётся): записи не прочитались — см. «О собеседнике:»"
                    else Meaning.meter(
                        userText, meaningAll, meaningTaken, meaningFree, meaningExcluded, meaningAddress,
                        RetellHolder.table, MeaningHolder.loaded, LemmaHolder.loaded, ownerKey,
                    )
                    withContext(Dispatchers.Main) {
                        if (meaningFor == meaningTurn) {
                            meaningLine = line
                            renderMetricsPanel()
                        }
                    }
                }
                // Дверь сна: записи, принесённые снами последних ходов, видны
                // отбору и из холодных слоёв, если вопрос их задевает (см.
                // DreamDoor). Чтение по номеру ничего не греет. Сбой чтения
                // одной записи закрывает для неё дверь на этот ход, а не ход.
                val behindDoor = DreamDoor.openIds().mapNotNull { id ->
                    runCatching { mediator.getRecord(id) }.getOrNull()
                }
                // Разворот смешанных записей владельца (nav.Retelling): таблица
                // берётся один раз на ход — для зеркала и для строк модели.
                val retell = RetellHolder.table
                val (doorPassed, doorMirrored) =
                    MirrorFilter.apply(DreamDoor.pick(behindDoor, contextResult.stickers, userText), address, retell, ownerKey)
                // Дверь и ассоциация берут остаток общего потолка после
                // портрета и круга (DolmenCircle.circleSeats — порядок и почему).
                val doorFit = doorPassed.filterNot { it.id in portraitIds }
                val circleFed = contextResult.stickers.count { it.id !in portraitIds } + contextResult.ownSpeechSeated
                val doorRecords = doorFit.take(DolmenCircle.left(portraitRetold.size + circleFed))
                val answerStickers = (contextResult.stickers + doorRecords).filterNot { it.id in portraitIds }
                // Автозаписи здесь БОЛЬШЕ НЕТ, и место это важнее самого
                // вызова: она переехала вниз, за отправку в движок (см.
                // хвост генерации). Причина — сказанным считается то, что
                // дошло до собеседника, а отсюда реплика ещё может не уйти:
                // ниже стоят два отказа по размеру, и оба кончаются диалогом.
                //
                // Прежний довод «после отбора» при этом не потерян, а усилен:
                // новое место стоит ещё ниже, значит свежая запись по-прежнему
                // не находится отбором на своём же ходе и утверждение не
                // уезжает в модель дважды — репликой и цитатой рядом с ней.

                // Ассоциация: сны последней ночи приносят записи, связанные с
                // записями этого ответа (см. DreamRecall). Отбор только
                // читает: ни записи, ни сны здесь не меняются, а отметка
                // «подан» ставится ниже, когда реплика ушла в движок.
                // Принесённое встаёт после записей ответа, как записи двери.
                val answerIds = answerStickers.map { it.id }.toSet()
                val dreamOffer = dreamRecall.offer(answerIds)
                val (associated, associatedMirrored) = MirrorFilter.apply(dreamOffer.brought, address, retell, ownerKey)
                val associatedFit = associated.filterNot { it.id in portraitIds }
                val associatedShown =
                    associatedFit.take(DolmenCircle.left(portraitRetold.size + circleFed + doorRecords.size))
                val notFitted = (doorFit.size - doorRecords.size) + (associatedFit.size - associatedShown.size)
                val stickers = answerStickers + associatedShown
                // Строка записи — кто, когда и что; одно место на все подписи
                // для модели, там же и чего подпись времени не умеет.
                val recordsAt = System.currentTimeMillis()
                // Своя речь — после записей и принесённого ассоциацией: индексы
                // принесённого ниже считаются от начала списка.
                val ownSeated = ownSaid.take(contextResult.ownSpeechSeated)
                // Поправка на дрейф показаний своей речи (Drift): точка
                // отправления — этот ход, показания — те же, что у шторки.
                val power = watchdog.power.value
                val origin = Drift.Origin(
                    at = recordsAt,
                    chargePercent = power.percent.takeIf { power.percentKnown },
                    charging = power.charging,
                    temperatureC = power.temperatureCelsius.takeIf { power.temperatureKnown },
                    clock = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(recordsAt)),
                )
                val drifts = ownSeated.map { Drift.of(it.sentence, it.at, origin) }
                driftLine = Drift.meterLine(
                    ownSeated.size,
                    ownSeated.zip(drifts).mapNotNull { (said, c) -> c?.let { said.sentence to it } },
                )
                val ownLines = ownSeated.mapIndexed { i, said ->
                    ProvenanceLabels.ownSpeechForModel(
                        said.sentence, said.at, recordsAt, drift = drifts[i]?.forModel.orEmpty(), where = said.where,
                    )
                }
                // Эпизод записи — по часам эпизодов из времён ходов ленты и
                // архива и закрытий лент (Episodes.Clock): запись из прошлого
                // разговора подписывается «в прошлом разговоре».
                val episodeClock = Episodes.Clock(
                    moments = journal.history().mapNotNull { it.at } +
                        archive.orEmpty().mapNotNull {
                            Coordinates.turnTime(it.at, it.question, it.archivedAt) { null }.at
                        } + recordsAt,
                    closures = archive.orEmpty().map { it.archivedAt }.distinct(),
                )
                val currentEpisode = episodeClock.episodeAt(recordsAt)
                // Текст записи для модели решает зеркало (MirrorFilter.shown):
                // на вопрос о собеседнике — без предложений, обращённых к
                // агенту; смешанная — пересказом, если разворот смешанных
                // включён. Сама запись не меняется — счёт пользы, пометка «кто →
                // о ком» и сны берут её текст как есть.
                var retoldCount = 0
                // Части строк, ушедших модели, — ночной сборке готовых кусков
                // (RecordChunks): те же части, из которых собраны строки ниже.
                val chunkCandidates = ArrayList<RecordChunks.Candidate>()
                // Строка — общим правилом с личкой владельца в телеграме
                // (memory.RecallLines), с ключом владельца: чужие персоны на
                // вопросе о собеседнике сняты отбором и зеркалом ещё до сюда,
                // и null здесь — не строка, а снятая запись: в ход она не идёт
                // ни текстом, ни числом.
                val drawn = stickers.mapNotNull { sticker ->
                    val line = RecallLines.of(
                        sticker, address, retell, recordsAt,
                        recordEpisode = episodeClock.episodeAt(sticker.createdAt), currentEpisode = currentEpisode,
                        ownerKey = ownerKey,
                    ) ?: return@mapNotNull null
                    RecordChunks.candidate(line.parts, sticker.createdAt)?.let { chunkCandidates += it }
                    if (line.retold) retoldCount++
                    sticker to line
                }
                val stickerLines = drawn.map { it.second.text }
                val portraitNotFed: String? = when {
                    portraitReason == Portrait.Reason.NONE -> null
                    portraitTable == null -> "таблица разворота не готова"
                    else -> null
                }
                val portraitLines = portraitRetold.map { (sticker, retold) ->
                    RecordChunks.candidate(ProvenanceLabels.retoldParts(retold), sticker.createdAt)?.let { chunkCandidates += it }
                    ProvenanceLabels.retoldForModel(
                        sticker, retold, recordsAt,
                        recordEpisode = episodeClock.episodeAt(sticker.createdAt), currentEpisode = currentEpisode,
                    )
                }
                // Портрет первым: так его строки и собираются в сообщение
                // (Portrait.recall).
                val allRecords = portraitLines + stickerLines + ownLines
                // Запомнить сразу: строки ушли модели, каким бы ни вышел ответ.
                // Кэш — сбой записи ход не трогает (RecordChunkStore.remember).
                lifecycleScope.launch { RecordChunkStore.get(applicationContext).remember(chunkCandidates, recordsAt) }
                // Из чего сложилась сумма (DolmenCircle.sourcesLine). Части
                // считаются по тем же спискам, из которых собран allRecords,
                // а дверь сна записей круга не берёт (DreamDoor.pick), так что
                // сумма в строке равна числу записей хода.
                recordsSourcesLine = DolmenCircle.sourcesLine(
                    portrait = portraitLines.size,
                    circle = contextResult.stickers.count { it.id !in portraitIds } + ownLines.size,
                    ownSpeech = ownLines.size,
                    door = doorRecords.size,
                    association = associatedShown.size,
                    notFitted = notFitted,
                )
                nameLine = NameClaim.meterLine(
                    ownName, age = { ProvenanceLabels.ageForModel(it, recordsAt) },
                    fed = portraitLines.isNotEmpty(),
                    failure = portraitFound.exceptionOrNull()?.javaClass?.simpleName,
                )
                portraitLine = "О собеседнике: " + Portrait.meterLine(
                    portraitReason, portrait, portraitTopic,
                    fed = portraitReason != Portrait.Reason.NONE && portraitNotFed == null,
                    failure = (portraitFound.exceptionOrNull() ?: portraitTopicFound?.exceptionOrNull())
                        ?.javaClass?.simpleName,
                    whyNotFed = portraitNotFed,
                    topicOff = when {
                        portraitAsks -> null
                        lemmaDictionary == null -> "словарь начальных форм не загружен"
                        else -> null
                    },
                )
                portraitShown = portraitFed.takeIf { it.isNotEmpty() }?.map {
                    "№${it.recordId} · ${ProvenanceLabels.ageForModel(it.createdAt, recordsAt)}" +
                        " · касаний ${it.touches} · ${PersonFacts.label(it)}" +
                        (if (it.fromArchive) " · из архива" else "") + " · ${it.sentence}"
                }
                mirrorSelectionLine = "Зеркало в отборе: " + MirrorFilter.meterLine(
                    address, contextResult.mirrorRemoved + doorMirrored + associatedMirrored,
                    retoldCount, RetellHolder.state,
                )
                // Пометка «кто → о ком» к строке записи — для раскрытого списка хода.
                val recordMarks = portraitLines.associateWith { "владелец → владелец · портрет" } +
                    drawn.indices.associate { i ->
                        val speaker = Coordinates.speakerOf(drawn[i].first, ownerKey)
                        stickerLines[i] to Coordinates.mark(speaker, Coordinates.aboutRecord(drawn[i].first, ownerKey))
                    } + ownSeated.indices.associate { i ->
                    ownLines[i] to Coordinates.mark(
                        PersonKey.AGENT, Coordinates.aboutOf(ownSeated[i].sentence, PersonKey.AGENT),
                    )
                }
                // Сверка идёт по ТЕКСТАМ записей, а не по готовым строкам
                // выше: строка несёт провенанс и кавычки, которых правило не
                // видело и видеть не должно.
                //
                // Сверяются ВСЕ найденные отбором: все они уходят модели в
                // этом ходе (см. ConversationJournal.messagesFor), и промолчать
                // о расхождении записи, поданной не впервые, значило бы
                // соврать умолчанием.
                //
                // База здесь не трогается: disputesOf берёт одну запись и весь
                // горячий пул по тегу, а нужна попарная сверка тех пяти, что
                // уже на руках.
                //
                // РЕПЛИКА ПЕРЕДАЁТСЯ ВТОРЫМ ДОВОДОМ, и это не украшение. Спор
                // двух старых записей между собой редок; обычное дело — когда
                // человек говорит сейчас то, что расходится с лежащим. Сверка
                // одних записей такую пару не видит вовсе и молчит ровно там,
                // где нужнее всего.
                //
                // Передаётся именно userText, а не строка ленты: правило
                // сравнивает речь, а не обрамление. И передаётся ПОСЛЕ
                // автозаписи выше — но сверяется всё равно с тем, что нашёл
                // отбор ДО неё, поэтому реплика не сверяется сама с собой.
                val notice = DisputeNotice.of(
                    stickers.map { DisputeNotice.Record(it.content, it.source, it.speaker) },
                    userText,
                    ownerKey,
                )
                disputeNoticeLine = disputeNoticeLabel(notice)
                // После отсева вопросов в памяти stickers их уже не несёт,
                // поэтому count { isOnlyQuestions } давал бы постоянный ноль.
                // Счётчик берётся из итога отбора, где он считался до обрезки.
                val questionsFiltered = contextResult.questionsFiltered
                val requestsFiltered = contextResult.requestsFiltered
                recordsQuestionsLine = "Записей к ответу: ${stickers.size}" +
                    (if (associatedShown.isNotEmpty() || doorRecords.isNotEmpty()) {
                        " (по ассоциации: ${associatedShown.size}, через дверь: ${doorRecords.size})"
                    } else "") +
                    (if (ownLines.isNotEmpty()) " · своей речи: ${ownLines.size}" else "") +
                    (if (questionsFiltered > 0) " · отсеяно вопросов: $questionsFiltered" else "") +
                    (if (requestsFiltered > 0) " · отсеяно просьб: $requestsFiltered" else "") +
                    (if (contextResult.socialFiltered > 0) " · отсеяно обычаев: ${contextResult.socialFiltered}" else "") +
                    " · дверей открыто: ${behindDoor.size}"
                renderMetricsPanel()
                val disputeText = (notice as? DisputeNotice.Result.Found)?.text

                // Модели уходят ВСЕ найденные записи (записи прошлых ходов
                // ей не подаются, см. ConversationJournal.messagesFor). Новые —
                // ещё не подававшиеся в этом разговоре — нужны только для
                // счёта: подача засчитывается один раз за разговор (см.
                // ConversationJournal.unseenRecords).
                val newRecords = journal.unseenRecords(allRecords)
                // Принесённое ассоциацией, засчитываемое в этом ходе: запись,
                // подававшаяся раньше, засчитана тогда — тем же отсевом.
                // Строки принесённого стоят в allRecords за записями ответа,
                // в том же порядке.
                val newLines = newRecords.toHashSet()
                val broughtNow = stickers.drop(answerStickers.size).filterIndexed { i, _ ->
                    stickerLines[answerStickers.size + i] in newLines
                }
                val broughtNowIds = broughtNow.mapTo(HashSet()) { it.id }
                // Сон подан, если хоть одна запись, которую принёс именно
                // он, ушла в движок.
                val servedDreams = dreamOffer.picked.filter { p -> p.brought.any { it.id in broughtNowIds } }
                dreamsLine = DreamRecall.meter(dreamOffer, alreadyInRibbon = associatedShown.size - broughtNow.size)
                // Состояние агента — только когда что-то сдвинулось с прошлого
                // показа (см. SelfState). Модели оно идёт отдельным сообщением
                // перед репликой (голос и место — у
                // ConversationJournal.messagesFor). Сбой чтения приборов не
                // срывает ход: строки просто нет, а на экране сказано почему.
                val selfSnapshot = runCatching {
                    SelfState.read(applicationContext, journal.fillPercent(CONTEXT_SIZE))
                }
                val selfLine = selfSnapshot.getOrNull()?.let { SelfState.line(SelfState.lastShown(), it) }
                selfStateLine = when {
                    selfSnapshot.isFailure -> "О себе сейчас: приборы не ответили — " +
                        (selfSnapshot.exceptionOrNull()?.javaClass?.simpleName ?: "?")
                    selfLine == null -> "О себе сейчас: без перемен"
                    else -> "О себе сейчас (модели — отдельным сообщением): $selfLine"
                }
                // Описание последней ночи — узкое исключение для вопроса к
                // агенту (см. DreamTopic): код собирает фразу из тем, принятых
                // ночью, и подаёт её за строкой о себе, по её правилам голоса и
                // места. Не второй раз в той же ленте.
                val lastNight = runCatching { MemoryDatabase.getInstance(applicationContext).dreamDao().lastNight() }
                val lastNightTopics = lastNight.map { it?.dreamTopics }
                // Вывод этой ночи идёт за темами с подписью сна (см. DreamTopic.line).
                // Не прочитался — описание без него: вывод тут дополнение, не повод молчать.
                val lastNightThought = lastNight.getOrNull()?.let { night ->
                    runCatching {
                        MemoryDatabase.getInstance(applicationContext).conclusionDao().lastAcceptedText(night.nightAt)
                    }.getOrNull()
                }
                val dreamCandidate = DreamTopic.line(DreamTopic.load(lastNightTopics.getOrNull()), lastNightThought)
                val dreamRefusal =
                    if (lastNightTopics.isFailure) "последняя ночь не прочиталась"
                    else DreamTopic.refusal(
                        dreamCandidate,
                        toAgent = address == Coordinates.Address.AGENT,
                        alreadyInRibbon = journal.history().any { it.dreamNote == dreamCandidate },
                        stored = lastNightTopics.getOrNull(),
                    )
                val requestedNote = if (dreamRefusal == null) dreamCandidate else null
                val toldBefore = journal.history().filter { it.dreamNote != null }.map { it.at } +
                    archive.orEmpty().filter { it.dreamNote != null }.map { it.at }
                // Ночь без вопроса — как несказанное (DreamTopic, «НЕСКАЗАННАЯ
                // НОЧЬ»): в теме её снов или когда набралось. Решается здесь,
                // подаётся ниже — только если в этом ходе не рассказывается мысль.
                val lastToldNightAt = toldBefore.filterNotNull().maxOrNull()
                val lastNightAt = lastNight.getOrNull()?.nightAt
                val nightUnpromptedRefusal = if (requestedNote != null) null else runCatching {
                    val withTopics = MemoryDatabase.getInstance(applicationContext).dreamDao().nightsWithTopics().map { it.nightAt }
                    DreamTopic.unpromptedRefusal(
                        dreamCandidate,
                        DreamTopic.load(lastNightTopics.getOrNull()),
                        lastNightUntold = lastNightAt != null && (lastToldNightAt == null || lastNightAt > lastToldNightAt),
                        untold = DreamTopic.untoldNights(withTopics, lastToldNightAt),
                        reply = userText,
                    )
                }.getOrElse { "ночи не прочитались (${it.javaClass.simpleName})" }
                // Выход пружины любопытства (см. CuriosityAsk): давление
                // перечитывается к этой реплике. Сбой чтения — не спрашивать:
                // выход терминальный, и сомнение решается в сторону молчания.
                refreshCuriosity()
                val pressure = curiosity
                val askDecision = if (pressure == null) {
                    CuriosityAsk.Decision.Refuse("давление не прочиталось")
                } else {
                    runCatching {
                        CuriosityAsk.decideOnReply(
                            pressure, curiosityAskMarker.awaiting(), userText,
                            journal.history().lastOrNull()?.agentContent,
                        )
                    }
                        .getOrElse {
                            CuriosityAsk.Decision.Refuse(
                                "не прочиталось, ждёт ли прошлый вопрос ответа (${it.javaClass.simpleName})"
                            )
                        }
                }
                // Второй источник — пробел, коснувшийся реплики; спрошенный, он
                // перебивает сон (почему — у CuriosityAsk). Ожидание ответа о
                // сне не прочиталось — о пробеле тоже не спрашивается.
                val gapDecision = when {
                    gapsFound == null -> CuriosityAsk.GapDecision.Refuse("архив ленты не прочитался")
                    gapsFound.isFailure -> CuriosityAsk.GapDecision.Refuse("пробелы не собрались")
                    else -> runCatching {
                        CuriosityAsk.decideGap(
                            gapsFound.getOrThrow(), userText,
                            journal.history().lastOrNull()?.agentContent,
                            curiosityAskMarker.awaiting(),
                        )
                    }.getOrElse {
                        CuriosityAsk.GapDecision.Refuse(
                            "не прочиталось, ждёт ли прошлый вопрос ответа (${it.javaClass.simpleName})"
                        )
                    }
                }
                // Третий источник — рассказ вывода сна; порядок: пробел,
                // рассказ, вопрос (почему — у CuriosityAsk, «ТРЕТИЙ ИСТОЧНИК»).
                val tellDecision = if (pressure == null) {
                    CuriosityAsk.TellDecision.Refuse("давление не прочиталось")
                } else {
                    runCatching { CuriosityAsk.decideTell(pressure, curiosityAskMarker.awaiting(), userText) }
                        .getOrElse {
                            CuriosityAsk.TellDecision.Refuse(
                                "не прочиталось, ждёт ли прошлый вопрос ответа (${it.javaClass.simpleName})"
                            )
                        }
                }
                // Выбор имени (SelfGap) — первым из выходов: вопрос владельца об
                // имени и есть повод. Предложен — остальные молчат в этом ходе,
                // и сон не отмечается спрошенным.
                val gapCandidate = if (selfGapLine != null) null
                else (gapDecision as? CuriosityAsk.GapDecision.Ask)?.gap
                val previousForCuriosity = journal.history().lastOrNull()?.agentContent
                // Контекст заданного вопроса занимает место новой подсказки.
                // Иначе второе обещание помечалось показанным, не попав в запрос.
                val promiseChoice = if (
                    askedPromise == null && selfGapLine == null && requestedNote == null &&
                    prochnostNote == null && claimChecker != null &&
                    CuriosityFollowUp.mayAsk(userText, previousForCuriosity)
                ) {
                    try {
                        val now = System.currentTimeMillis()
                        val found = Promises.find(deskTurns(now - Promises.TERM_MS), now, LemmaHolder.loaded)
                        CuriosityFollowUp.screenPromise(userText, previousForCuriosity,
                            (found as? Promises.Found.Ok)?.promises.orEmpty(), now) {
                            curiosityFollowUps.screenMark(it, now)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                } else null
                val promiseFollowUp = promiseChoice?.promise
                val askedGap = gapCandidate.takeIf { promiseFollowUp == null }
                val gapEvidence = askedGap?.takeUnless { it.aboutOwner || SearchIntent.forbidsSearch(userText) }
                    ?.let { processObjects.search.localGapEvidence(it.question) }
                curiosityAskLine = when {
                    promiseFollowUp != null -> "Спросить: предложена сверка обещания по теме разговора"
                    selfGapLine != null -> "Спросить: в этой реплике предложено выбрать себе имя"
                    else -> CuriosityAsk.meter(gapDecision, tellDecision, askDecision)
                } + (promiseChoice?.reason?.let { " · $it" } ?: "")
                val toldTeller = if (askedGap != null || promiseFollowUp != null || selfGapLine != null) null
                else (tellDecision as? CuriosityAsk.TellDecision.Tell)?.teller
                // Рассказ в ходе один: мысль из сна раньше ночи (DreamTopic,
                // «НЕСКАЗАННАЯ НОЧЬ»). Ночь по вопросу владельца — не рассказ
                // без спроса, ей мысль не помеха.
                val dreamNote = requestedNote
                    ?: if (nightUnpromptedRefusal == null && toldTeller == null && promiseFollowUp == null) dreamCandidate else null
                dreamInMirrorLine = DreamTopic.meter(
                    DreamTopic.toldWithinDay(toldBefore, System.currentTimeMillis()) + (if (dreamNote != null) 1 else 0),
                    when {
                        dreamNote != null -> null
                        dreamRefusal != null && nightUnpromptedRefusal == null ->
                            "в этом ходе рассказывается мысль из сна"
                        else -> listOfNotNull(dreamRefusal, nightUnpromptedRefusal?.let { "без вопроса: $it" }).joinToString(" · ")
                    },
                )
                // Ночь, рассказанная с мыслью, отмечает рассказанной и мысль
                // (DreamTopic, «НЕСКАЗАННАЯ НОЧЬ»).
                val nightThoughtTeller = if (dreamNote != null && lastNightThought != null)
                    pressure?.toTell?.firstOrNull { it.text == lastNightThought } else null
                // Рассказанный сон отмечается так же, как спрошенный, и ждёт
                // ответа тем же путём: дальше по ходу это просто «сон выхода».
                val askedLeader = when {
                    selfGapLine != null -> null
                    askedGap != null || promiseFollowUp != null -> null
                    toldTeller != null -> toldTeller.leader
                    else -> (askDecision as? CuriosityAsk.Decision.Ask)?.leader
                }
                // Строки о себе здесь нет: она уходит отдельным сообщением
                // (selfNote в turns.run ниже).
                // Где ещё я говорил с прошлой реплики на экране (gate.CrossChannel).
                val crossChannel = crossChannelFor(archive)
                // Прошлый ответ: заявки о себе без опоры в памяти (dream.SelfClaim).
                // Окно — реплики владельца в ленте и записи прошлого хода (почему без
                // ответов — SelfClaim.Turn).
                val ribbonNow = journal.history()
                val previousTurn = ribbonNow.lastOrNull()
                val claimFound = if (previousTurn == null || claimChecker == null) null else runCatching {
                    claimChecker.unsupported(
                        SelfClaim.Turn(
                            answer = previousTurn.agentContent,
                            at = previousTurn.at,
                            theirWords = ribbonNow.map { it.question },
                            window = ribbonNow.map { it.question } + previousTurn.records.map { it.text },
                            dreamNote = ribbonNow.lastOrNull { it.dreamNote != null }?.dreamNote,
                            person = null,
                        )
                    )
                }
                selfClaimLine = when {
                    previousTurn == null -> SelfClaim.meter(null, "прошлого ответа в ленте нет")
                    claimRead.isFailure -> SelfClaim.meter(null, "память не прочиталась (${claimRead.exceptionOrNull()?.javaClass?.simpleName})")
                    claimChecker == null -> SelfClaim.meter(null, SelfClaimReader.NO_DICTIONARY)
                    claimFound == null || claimFound.isFailure ->
                        SelfClaim.meter(null, "сверка сорвалась (${claimFound?.exceptionOrNull()?.javaClass?.simpleName})")
                    else -> SelfClaim.meter(claimFound.getOrThrow())
                }
                val documentBlock = document?.promptBlock(newAttachment = draft != null)
                val pageAt = System.currentTimeMillis()
                fun composeForPage(previous: String?) = journal.composeUserContent(
                    userText, disputeText,
                    selfClaims = listOfNotNull(
                        claimFound?.getOrNull()?.let { SelfClaim.note(it) },
                        BuildSelfDescription.appForgeHint(userText),
                    ).joinToString("\n"),
                    crossChannel = crossChannel,
                    prochnost = prochnostNote,
                    recallAsk = RecallRequest.ASK_BACK.takeIf { recallPlan?.askBack == true },
                    curiosityAsk = askedPromise?.takeIf { document == null && userText.length <= 100 }
                        ?.let { "Перед репликой я спросил, актуально ли моё обещание «${it.sentence.take(180)}». " +
                            "Это контекст, не разрешение на действие. Если человек сменил тему, следуй новой теме." }
                        ?: selfGapLine
                        ?: gapEvidence
                        ?: askedGap?.let { CuriosityAsk.gapLine(it) }
                        ?: promiseFollowUp?.let(CuriosityFollowUp::promiseLine)
                        ?: toldTeller?.let { CuriosityAsk.tellLine(it) }
                        ?: askedLeader?.let { CuriosityAsk.line(it) },
                    document = documentBlock,
                    previousConditions = previous,
                )
                // Записи — не в реплике, а сообщением агента перед ней (см.
                // ConversationJournal.recallOf).
                // С поводом портрета — его строки под своей подписью, затем
                // остальные записи (Portrait.recall); без повода — как прежде.
                val recall = if (portraitReason == Portrait.Reason.NONE) journal.recallOf(allRecords) else Portrait.recall(
                    allRecords, portraitLines.toSet(),
                    nothing = portraitReason == Portrait.Reason.QUESTION &&
                        portrait != null && portrait.chosen.isEmpty() && portraitNotFed == null,
                    name = ownName?.found?.name,
                    topic = portraitReason == Portrait.Reason.TOPIC,
                )
                val request = TaskConversation.prepareScreen(journal, ribbonNow, pageAt, recall, ::composeForPage)
                val userContent = request.content
                // Прибор ставится ЗДЕСЬ, сразу за сборкой, а не по итогам
                // хода: ниже стоят два выхода по return@launch, и на них
                // отчёта о прогоне не будет, а реплика уже собрана. Перерисовка
                // нужна тем же движением — панель обновляется по событиям, и
                // на обоих ранних выходах её обновить больше некому.
                lastComposedContent = recall?.let { "$COMPOSED_RECALL_HEAD\n$it\n\n$COMPOSED_USER_HEAD\n$userContent" }
                    ?: userContent
                renderMetricsPanel()

                // Состав запроса, показанный человеку. Причина появления
                // (26.08.2026): счётчик "Токенов: запрос" давал числа, которые не
                // сходились ни с одной версией происходящего — 1075 утром и 485-495
                // вечером на тех же вопросах, — и три догадки подряд оказались
                // неверны. Догадки строились потому, что СОСТАВ запроса нигде не
                // виден: подтянулась память или нет, сколько она весит, каков
                // вопрос. Здесь это названо прямо, в знаках, которые можно
                // сверить глазами с сохранёнными записями.
                //
                // Знаки, а не токены, намеренно: токенов отсюда не видно, они
                // считаются внутри движка, а выдумывать их пересчёт значило бы
                // добавить к непонятному счётчику второй такой же. Знаки —
                // то, что мы знаем точно.
                //
                // Системной стены здесь нет и быть не может: она задаётся
                // отдельно — при загрузке модели (LlmEngine.configureAfterLoad)
                // и при смене на лету (LlmEngine.requestWall) — и в этот текст
                // не входит. Если счётчик токенов окажется больше того, что
                // здесь показано, разница — стена, лента и то, что движок
                // поднял из кэша.
                //
                // Числа до 27.08.2026 с новыми напрямую не сравнивать: там
                // "память" включала старую рамку целиком. И с 28.08 рамки
                // "Вопрос:" здесь больше нет: на вопрос, чья это речь, отвечает
                // роль сообщения, а не текст.
                // Пометка об ответе без опоры проверяется по САМОМУ тексту,
                // уходящему в движок, а не по условию, из которого журнал её
                // ставит. Строка отвечает на вопрос «что реально ушло»:
                // повторение здесь того же условия сделало бы её согласной с
                // журналом даже тогда, когда журнал ошибся.
                val noteTail =
                    if (userContent.startsWith(ConversationJournal.ANSWER_WITHOUT_SUPPORT)) {
                        " · пометка: прошлый ответ без опоры"
                    } else {
                        ""
                    }
                // Знаки записей считаются по САМОМУ блоку записей, той же
                // склейкой, какой его собирает журнал. Прежний счёт — длина
                // реплики минус длина вопроса — относил к записям ещё и
                // пометку об ответе без опоры, и блок сверки, и пустые строки
                // между блоками. То есть завышал ровно на тех ходах, где
                // сверка сработала, а смотрят на эту строку именно там.
                val recordsChars =
                    if (allRecords.isEmpty()) 0 else allRecords.joinToString("\n").length
                // Всё остальное в реплике, что не вопрос: пометка, блок
                // сверки, разделители между блоками. ОДНИМ числом намеренно —
                // разложить его по слагаемым значило бы завести на панели три
                // счётчика вместо одного, а что именно там лежит, показывает
                // сама реплика по ссылке ниже. Записей в реплике нет — они во
                // вспоминании агента (см. ConversationJournal.recallOf), —
                // поэтому вычитается только вопрос. Отрицательной величина
                // стать не может: вопрос входит в реплику целиком.
                val otherChars = userContent.length - userText.length
                val otherPart = if (otherChars > 0) " · прочее $otherChars зн." else ""
                val promptShape = if (allRecords.isEmpty()) {
                    "Запрос: записей нет$otherPart · " +
                        "вопрос ${userText.length} зн.$noteTail"
                } else {
                    val before = allRecords.size - newRecords.size
                    val tail = if (before > 0) " (подавались раньше в этом разговоре: $before)" else ""
                    "Запрос: записей ${allRecords.size} на $recordsChars зн.$tail$otherPart · " +
                        "вопрос ${userText.length} зн.$noteTail"
                }

                // Всё, что экран делает, когда реплика ушла в движок: зовётся
                // ходом (ConversationTurns.run) после выдачи и до закрытия хода
                // в ленте — то же место, где это стояло, пока ход жил здесь.
                suspend fun afterSent() {
                    // АВТОЗАПИСЬ РЕПЛИКИ. Место выбрано по определению
                    // сказанного: сказано то, что дошло до собеседника.
                    // Сюда попадают только ходы, пережившие обе проверки
                    // размера, то есть реплика ушла в движок.
                    //
                    // ВЫШЕ ветки нулевого ответа НАМЕРЕННО. Ноль токенов
                    // означает, что собеседник не ответил, а не что человек
                    // промолчал: запрос обсчитан, реплика услышана, и в
                    // памяти ей место. Лента в этом случае не растёт — там
                    // хранится ход разговора, а он не состоялся. Это два
                    // разных предмета, и граница у них проходит в разных
                    // местах.
                    //
                    // ПОСЛЕ ОТБОРА, как и прежде: свежая запись не находится
                    // отбором на своём же ходе, и утверждение не уезжает в
                    // модель дважды — репликой и цитатой рядом с ней.
                    //
                    // ЧЕГО ЭТО МЕСТО НЕ РАЗЛИЧАЕТ: обсчитанный запрос от
                    // запроса, на котором движок упал на входе. Сюда приходят
                    // оба, и оба записываются. Промах тут в сторону лишнего, и
                    // он ограничен отказом движка — случаем редким и видимым
                    // на экране; отличить их нечем, потому что метрики движок
                    // присылает не всегда.
                    //
                    // ЧЕГО НЕ ПОКРЫВАЕТ: реплики других путей — цикл задачи и
                    // вопрос, поданный агенту во время цикла, — сюда не
                    // заходят и в память сами не ложатся.
                    //
                    // ЧЕГО НЕ ПЕРЕЖИВАЕТ: отмену корутины (уход активности).
                    // Тогда не запишется ни память, ни лента — оба конца хода
                    // теряются вместе, и это лучше, чем порознь.
                    //
                    // Разбора, стоит ли это помнить, здесь по-прежнему нет:
                    // ступень «нужно/не нужно» снята сознательно, её работа за
                    // фоновым разбором памяти. Нет и различения вопроса от
                    // утверждения — в память идёт речь целиком, как сказана.
                    // Речь — это набранное (userText), а не собранная реплика:
                    // строки состояния, записей и выхода любопытства в память
                    // не попадают.
                    val autoSaved = mediator.saveEvent(
                        content = userText,
                        source = SourceKind.USER_STATED,
                        confidence = ConfidenceLevel.OBSERVED
                    )
                    if (autoSaved.stored) autoSavedCount++ else autoSavedRepeats++
                    val corrected = when (autoSaved) {
                        is SaveResult.Saved -> autoSaved.corrected
                        is SaveResult.SavedNearDuplicate -> autoSaved.corrected
                        is SaveResult.Duplicate -> emptyList()
                    }
                    if (corrected.isNotEmpty()) correctionLine = OwnCorrection.meter(userText, corrected)

                    // Отметка «подан» — там же и по той же мерке, что автозапись:
                    // сон подан, когда реплика с принесённым им ушла в движок.
                    // Ноль токенов этого не отменяет. Цена названа: ноль
                    // токенов на точном повторе прошлого запроса не растит
                    // ленту, и тот же сон при повторной отправке отметится ещё
                    // раз.
                    dreamRecall.markServed(servedDreams, System.currentTimeMillis())

                    // Реплика владельца ушла в движок — она снимает ожидание
                    // ответа на прошлый вопрос и сообщение, написанное агентом
                    // первым, и с неё считается молчание (см. ConversationTimes).
                    // Отметка «спрошен» — там же и по той же мерке, что
                    // «подан», и временем не раньше реплики: сама реплика с
                    // предложением спросить ответом на него не считается.
                    // Неудачная запись времени не срывает ход: чтение после
                    // неё отказывает само, и оба выхода её назовут.
                    val repliedAt = System.currentTimeMillis()
                    conversationTimes.noteOwnerReply(repliedAt)
                    promiseFollowUp?.let { promise ->
                        runCatching { curiosityFollowUps.note(CuriosityFollowUp.SCREEN, promise, repliedAt) }
                    }
                    askedLeader?.let { leader ->
                        runCatching { curiosityAskMarker.markAsked(leader, repliedAt) }
                            .onFailure { curiosityAskFailure = it.javaClass.simpleName }
                    }
                    nightThoughtTeller?.takeIf { it.leader != askedLeader }?.let { teller ->
                        runCatching { curiosityAskMarker.markAsked(teller.leader, repliedAt) }
                            .onFailure { curiosityAskFailure = it.javaClass.simpleName }
                    }

                    // Подхват сна владельцем — там же и по той же мерке: реплика
                    // сказана, когда ушла в движок. Сверяется со снами,
                    // поданными на предыдущем ходе; проверка тратится одна на
                    // ход (см. DreamPickup). Сбой не срывает ход — строка
                    // любопытства называет его.
                    DreamPickup.take()?.let { previous ->
                        runCatching { dreamPickupMarker.pickUp(previous, userText) }
                            .onSuccess { caught ->
                                curiosityPickedThisTurn = caught.pickedUp.map { (dream, records) ->
                                    CuriosityPressure.Brief(dream.kind, records.map { it.content })
                                }
                                curiosityAnsweredThisTurn = caught.answered.map { (dream, records) ->
                                    CuriosityPressure.Brief(dream.kind, records.map { it.content })
                                }
                            }
                            .onFailure { curiosityPickupFailure = it.javaClass.simpleName }
                    }
                    refreshCuriosity()

                    // Сверка «сбылось» с вариантами зеркала — там же и по той же
                    // мерке: реплика сказана, когда ушла в движок. Пишет только
                    // таблицу зеркала (см. MirrorChecker). Сбой не срывает ход —
                    // его называет строка «Зеркало:».
                    mirrorCheckFailure = runCatching { mirrorChecker.check(userText, repliedAt) }
                        .exceptionOrNull()?.javaClass?.simpleName

                    // Здесь, в конце хода при любом его исходе, а не по событию
                    // Done: раньше кнопка включалась только если поток
                    // закончился ожидаемым событием, и любой другой выход
                    // оставлял её навсегда серой.
                    binding.buttonSend.isEnabled = true
                    showProgress(null)
                }

                // Мгновенная зона в конце прогона соврала бы: устройство может
                // уйти в утомление на середине генерации и остыть к концу.
                // Запоминаем худшее из виденного.
                var worstZone: SafetyZone = watchdog.zone.value
                var startMs = System.currentTimeMillis()
                var firstTokenShown = false
                // Прибор развилки (memory.nav.Razvilka): отвод слоя по реплике
                // взводится на первый проход хода; модели ничего не подаётся.
                val razvilkaPlan = Razvilka.plan(userText, RazvilkaHolder.direction, RazvilkaHolder.etalon)
                val razvilkaOrder = (razvilkaPlan as? Razvilka.Plan.Read)?.order
                val outcome = turns.run(
                    page = request.page,
                    onArchived = { count ->
                        expandedTurns.clear()
                        expandedResults.retain(journal.screenTurns.value)
                        navTurnIndex = -1
                        journalRestoreLine = "Разговор продолжен. В архиве ещё $count ходов."
                        checkpointActionLine = llmEngine.getStateCheckpointReport()
                        checkpointDiskLine = llmEngine.getStateCheckpointDiskReport()
                        lifecycleScope.launch { refreshJournalDiskLine() }
                    },
                    content = userContent,
                    question = userText,
                    // ВСЕ найденные отбором — те же, что ушли модели. Новизну журнал
                    // считает сам по своему отображению: если считать её в двух
                    // местах, экран однажды разойдётся с засчитанным.
                    // Подававшиеся раньше записи от этого не задваиваются — их номер
                    // хода в журнале остаётся прежним.
                    // Принесённое ассоциацией лежит здесь же: по этому
                    // списку лента засчитывает подачу.
                    records = allRecords,
                    selfNote = selfLine,
                    recordMarks = recordMarks,
                    dreamNote = dreamNote,
                    recall = recall,
                    liveRead = razvilkaOrder,
                    onAccepted = {
                        // Экран показывает всю ленту плюс начатый ход. Поле НЕ
                        // очищается: разговор копится, а не заменяется. Токены ниже
                        // дописываются в конец, поэтому последней строкой стоит
                        // пустой "Агент: ".
                        binding.textResults.text = renderJournal(pendingQuestion = documentQuestion)
                        document?.let { markDocumentSent(it) }

                        // Поле стирается здесь, когда реплика прошла все проверки и
                        // уходит в движок, а не по нажатию: на отказе выше («не
                        // влезет», «лента заполнена») набранное остаётся в поле, и
                        // перенабирать его не придётся. Сама реплика уже собрана из
                        // userText и от поля больше не зависит.
                        binding.editTextInput.text.clear()
                    },
                    onStarted = { at, engineReturn ->
                        startMs = at
                        worstZone = watchdog.zone.value
                        // Возврат движка после чужой работы — своя строка (см.
                        // ConversationTurns.run); не было возврата — прежняя.
                        engineReturn?.let { engineReturnLine = it }
                    },
                    onEvent = { event ->
                        val nowZone = watchdog.zone.value
                        if (nowZone.ordinal > worstZone.ordinal) worstZone = nowZone
                        when (event) {
                            is GenerationEvent.Token -> {
                                if (!firstTokenShown) {
                                    firstTokenShown = true
                                    showProgress(null)
                                }
                                binding.textResults.append(event.text)
                                autoScrollIfAtBottom()
                            }
                            is GenerationEvent.Progress -> {
                                // Это обсчёт запроса (prefill) — ровно та часть,
                                // которую секундомером от нажатия до ответа
                                // невозможно было отделить от генерации.
                                showProgress(
                                    "Обсчёт запроса: ${(event.progress * 100).toInt()}%"
                                )
                            }
                            is GenerationEvent.Error -> {
                                binding.textResults.append("\n\n[Ошибка: ${event.message}]")
                            }
                            // Метрики и ответ копит сам ход; Done и VLM-события
                            // экрану не нужны.
                            else -> Unit
                        }
                    },
                    afterSend = { afterSent() },
                    onRetry = { cause ->
                        // Первый ответ пойман: он уже на экране, а вторая
                        // попытка допишется следом. Лента перерисовывается
                        // с пустым «Агент: », как при начале хода, — иначе два
                        // ответа слились бы в один. Отброшенный виден в
                        // «Подробно» (строка «Перехват:»).
                        binding.textResults.text = renderJournal(pendingQuestion = documentQuestion)
                        firstTokenShown = false
                        showProgress(
                            when (cause) {
                                is AnswerLadder.Cause.Repeat -> "Повтор — вторая попытка"
                                is AnswerLadder.Cause.Damage -> "Испорчено слово — повторная выборка"
                                is AnswerLadder.Cause.Mirror -> "Повторил ваши слова — вторая попытка"
                                is AnswerLadder.Cause.Appropriated -> "Сказал ваши слова о вас от себя — вторая попытка"
                            }
                        )
                        autoScrollIfAtBottom()
                    },
                    // Доска — выжимка на момент взгляда.
                    desk = { deskSummary() },
                    questionForScreen = documentQuestion,
                    onGlance = {
                        // Агент позвал приборы: вызов на экран не выводился, но
                        // текст до вызова мог успеть. Ответ допишется вторым
                        // проходом. Служебного в ленте нет — только строка хода.
                        binding.textResults.text = renderJournal(pendingQuestion = documentQuestion)
                        firstTokenShown = false
                        showProgress("Смотрю на приборы")
                        autoScrollIfAtBottom()
                    },
                    onThird = {
                        // Вторая попытка тоже не годна: её текст убирается, а три
                        // варианта на экран не идут — ход покажется закрытым,
                        // когда код выберет вариант. Что выбрано и почему —
                        // в «Подробно» (строка «Перехват:»).
                        binding.textResults.text = renderJournal(pendingQuestion = documentQuestion)
                        firstTokenShown = false
                        showProgress("Подбираю ответ без повтора — три варианта")
                        autoScrollIfAtBottom()
                    },
                )
                val ran = when (outcome) {
                    ConversationTurns.Outcome.JournalFull -> {
                        binding.buttonSend.isEnabled = true
                        showProgress(null)
                        showJournalFullDialog()
                        return@launch
                    }
                    is ConversationTurns.Outcome.TooLong -> {
                        binding.buttonSend.isEnabled = true
                        showProgress(null)
                        showQuestionTooLongDialog(outcome.contentChars, outcome.maxChars)
                        return@launch
                    }
                    is ConversationTurns.Outcome.Ran -> outcome
                }
                val elapsed = System.currentTimeMillis() - startMs
                val generationEnd = ran.generationEnd
                val tokensSeen = ran.tokensSeen
                val engineMetrics = ran.metrics
                val firstTokenAtMs = ran.firstTokenAtMs
                // Ответ, легший в ленту (при перехвате — не первая попытка, см.
                // Outcome.Ran.kept). Ход в ленту не лёг — ниже ответ не читается.
                val answerText = ran.kept ?: ran.answer
                // Озвучивается ТОЛЬКО легший в ленту: лестница может отбросить
                // показанную по токенам попытку, а голос сказанного назад не
                // берёт (почему — у audio.android.AgentVoice). Ход не лёг —
                // говорить нечего.
                ran.kept?.let { AgentVoice.say(it, applicationContext) }
                val loopAt = ran.loopAt
                val loopSentence = ran.loopSentence
                interceptLine = if (loopAt != null && loopSentence != null) {
                    // Петля до потолка — ход скрыт без второй попытки
                    // (ConversationTurns.loopAtCeiling).
                    ConversationTurns.loopCutLine(loopAt, loopSentence)
                } else if (ran.hidden) {
                    interceptLineOf(ran.intercept, null, journal.hidden().lastOrNull())
                } else {
                    interceptLineOf(ran.intercept, journal.history().lastOrNull()?.rejected)
                }
                glanceLine = when {
                    ran.intercept?.secondGlanced == true -> "Взгляд: вторая попытка глянула на приборы"
                    ran.glanceRetried -> "Взгляд: глянул на приборы сам; после доски ответа не было — проход повторён"
                    ran.glanced -> "Взгляд: глянул на приборы сам"
                    else -> "Взгляд: не глядел"
                }

                // Хвост 19 (27.08.2026): движок отдаёт ноль токенов при
                // ТОЧНОМ, до последнего знака, повторе предыдущего запроса.
                // На экране при этом не появлялось ничего: пустая область
                // ответа и секундомер 0.0 с. Дважды принято за "кнопка не
                // работает", оба раза стоило перезапуска и потерянного
                // замера.
                //
                // Сказано ПОСЛЕ прогона, по факту, а не предсказано до
                // него. Причину пустого ответа мы знаем по наблюдениям, а
                // не из кода библиотеки; предупреждать заранее значило бы
                // выдавать свою догадку за знание — ровно та ошибка, на
                // которой мы уже обожглись с кэшем.
                //
                // ПРИЧИН У НУЛЯ НЕ ОДНА, И РАНЬШЕ НАЗЫВАЛАСЬ ТОЛЬКО ОДНА.
                // Вторая наблюдалась: запрос, не поместившийся в окно, даёт
                // тот же ноль и то же пустое место на экране. Разница
                // существенная — повтор лечится дописанным знаком, а
                // непоместившийся запрос от этого лечения не меняется
                // вовсе, и человек по прежней подсказке лечил не ту
                // болезнь.
                //
                // Различитель точный и дармовой: реплика предыдущего хода
                // лежит в ленте ДОСЛОВНО (см. `JournalTurn`), поэтому
                // повтор проверяется сравнением строк. Ход с нулём в ленту
                // не пошёл, лента между попытками не выросла, значит
                // совпадение последней реплики означает совпадение всего
                // запроса.
                //
                // Это НЕ предсказание: сравнение делается после отказа,
                // чтобы назвать причину, а не до отправки, чтобы её
                // предугадать. Прежнее решение не отменяется.
                if (tokensSeen == 0) {
                    // Ход не состоялся, в ленту он не идёт: ноль токенов
                    // это отказ движка, а не реплика разговора. Записи,
                    // подобранные под этот вопрос, тоже НЕ помечаются
                    // уложенными — они никуда не ушли.
                    val sameAsPrevious =
                        journal.history().lastOrNull()?.userContent == userContent
                    // Числа только измеренные. Занятость — отчёт движка,
                    // длина вопроса — сосчитанные знаки. Вес вопроса в
                    // токенах не называется: измерить его нечем, движок
                    // отдаёт это число лишь по итогам прогона, а прогона
                    // не было. Названная оценка попала бы на экран
                    // наравне с замером.
                    // ПОРЯДОК ВЕТОК ЗДЕСЬ РЕШАЕТ. Обе догадки ниже — про
                    // запрос: повтор или переполнение окна. Но ноль знаков
                    // бывает и оттого, что прогон оборвали, и тогда с
                    // запросом всё в порядке, а человека посылают лечить
                    // здоровое. Поэтому названная причина завершения
                    // перебивает обе догадки, и неназванная тоже: сказать
                    // "не знаю, чем кончилось" честнее, чем уверенно
                    // указать не на то.
                    val explanation = if (ran.glanced &&
                        (generationEnd == GenerationEnd.COMPLETED || generationEnd == GenerationEnd.CANCELLED)
                    ) {
                        // Взгляд на приборы: ответа не было ни после доски, ни
                        // при повторе (ConversationTurns, ветка взгляда). Обе
                        // догадки ниже — про запрос, а он здесь ни при чём.
                        // Отмена тут — наш обрез на повторном вызове приборов:
                        // остановка человеком до этого места не доходит.
                        "Агент глянул на приборы, но после доски не ответил и со " +
                            "второго раза" +
                            (if (generationEnd == GenerationEnd.CANCELLED) " — снова позвал приборы." else " — выдача пустая.")
                    } else if (generationEnd != GenerationEnd.COMPLETED) {
                        llmEngine.getGenerationEndReport() + "\n\n" +
                            "Ход прервался, не начавшись, поэтому о самом запросе " +
                            "по этому нулю судить нельзя — ни о повторе, ни о " +
                            "переполнении окна."
                    } else if (sameAsPrevious) {
                        // Следствие названо прямо, потому что оно неприятное:
                        // лента не выросла, значит повтор того же вопроса даст
                        // тот же запрос до последнего знака и тот же ноль.
                        // Дописать знак за человека нельзя — тогда в движок
                        // уйдёт не то, что он набрал.
                        "Запрос совпал с предыдущим до последнего знака — сверено " +
                            "дословно. Допишите любой знак в САМЫЙ КОНЕЦ текста и " +
                            "нажмите снова: этого хватает, и уже обсчитанное начало " +
                            "запроса при этом не теряется."
                    } else {
                        "Это не повтор: запрос сверен с предыдущим дословно и " +
                            "отличается. Значит совет «допишите знак» здесь не " +
                            "поможет.\n\n" +
                            "Занято ${journal.lastPromptTokens} из $CONTEXT_SIZE токенов, " +
                            "вопрос — ${userText.length} зн. Сколько токенов весит сам " +
                            "вопрос, измерить нечем. Известно другое: запрос, не " +
                            "поместившийся в окно, даёт такой же ноль. Проверяется это " +
                            "одним способом — задать вопрос заметно короче."
                    }
                    // В ленте — не объяснение, а скрытый ход: вопрос и
                    // заглушка, как у хода, на который перехват не нашёл
                    // годного ответа (см. ConversationJournal.Hidden). Лента —
                    // разговор, служебное в ней не печатается; объяснение
                    // нуля — в «Подробно», строка «Перехват:». Скрытый ход
                    // модели не подаётся и записи не помечает уложенными —
                    // ровно то, что нужно ходу с нулём; убирается он кнопкой
                    // «Убрать ход».
                    journal.hideTurn(documentQuestion, "модель не выдала ни одного знака", emptyList())
                    // Первый шаг модели различает «модель уверенно закончила»
                    // и «модель посчитала мусор» — см. first_step_report в
                    // gguf_lib.cpp. Движок не ждёт: занятый — так и скажет.
                    val firstStep = " · Первый шаг модели: " + llmEngine.firstStepReport
                    interceptLine = "Перехват: модель не выдала ни одного знака — ход скрыт от " +
                        "агента, на экране заглушка · " + explanation.replace("\n\n", " ") +
                        firstStep + " · В ленту не записан, записи не помечены уложенными."
                    binding.textResults.text = renderJournal()
                } else if (ran.hidden) {
                    // Ход скрыт (ConversationJournal.Hidden): годного ответа
                    // нет, модели не ушло ничего. Поэтому и дела закрытого хода
                    // ниже не делаются — как у хода с нулём токенов: греть
                    // записи, старить двери и ждать подхвата за ответ, которого
                    // не было, нечестно. На экране — вопрос и заглушка.
                    binding.textResults.text = renderJournal()
                } else {
                    // Вспомнил ли агент принесённое ассоциацией — по готовому
                    // ответу, после закрытия хода: вспоминание греет
                    // записи, и греть их за ответ, который не лёг в ленту,
                    // было бы нечестно. Правила — в AgentRecall.
                    //
                    // Принесённое стоит среди записей хода, но его слова НЕ
                    // вычитаются как слова найденных — иначе оно вычло бы
                    // само себя и не вспоминалось бы никогда. Сверяется, как
                    // холод ниже: принесённое — против остальных записей хода.
                    val brought = broughtNow
                    val recalled = AgentRecall.recalled(
                        brought,
                        stickers.filter { it.id !in broughtNowIds },
                        userText,
                        answerText.toString(),
                    )
                    val recallOutcome = agentRecaller.recall(recalled.map { it.id })
                    // Сны, чьё принесённое вспомнено, — притоки реки на
                    // следующую ночь (см. DreamRiver).
                    agentRecaller.markDreams(
                        AgentRecall.recalledDreams(
                            servedDreams.map { it.dream to it.records },
                            recalled.mapTo(HashSet()) { it.id },
                        )
                    )
                    recallLine = AgentRecall.meter(brought.size, recallOutcome)
                    // Холод греется, только если агент его использовал: теми же
                    // правилами и тем же путём, что сны, но счёт отдельный —
                    // слитый со снами, он скрыл бы, чьё это вспоминание.
                    // Остальные записи хода вычитаются: их слова агент знал и
                    // без холода.
                    val coldRecords = stickers.filter { it.id in contextResult.coldIds }
                    if (coldRecords.isNotEmpty()) {
                        val coldUsed = AgentRecall.recalled(
                            coldRecords,
                            stickers.filter { it.id !in contextResult.coldIds },
                            userText,
                            answerText.toString(),
                        )
                        val coldOutcome = agentRecaller.recall(coldUsed.map { it.id })
                        DolmenCircle.coldUse(coldRecords.size, coldOutcome.recalled, coldOutcome.warmed)
                            ?.let { circleLine = contextResult.circle + chatOwnPart + " · " + it }
                    }
                    // Ход закрыт: поданное на нём владелец может подхватить
                    // следующей репликой (см. DreamPickup). Спрошенный сон
                    // идёт туда же: следующая реплика проверит, ответил ли
                    // о нём владелец. Давление перечитывается —
                    // вспоминание только что его сжало.
                    DreamPickup.afterTurn(
                        userText,
                        servedDreams.map { it.dream } + listOfNotNull(askedLeader?.dream),
                    )
                    refreshCuriosity()
                    // Ход мог добавить касание без подсказки — лидер мог смениться.
                    refreshSelfLeader()
                    // Реплика этого хода могла сбыть вариант зеркала.
                    refreshMirror()
                    refreshConclusions()
                    val closed = journal.history().lastOrNull()
                    val plain = closed != null && closed !== previousTurn && closed.question == userText &&
                        document == null && !closed.agentContent.trimEnd().endsWith('?')
                    if (plain && closed != null && generationEnd == GenerationEnd.COMPLETED &&
                        ran.kept == closed.agentContent) {
                        ProbePlan.answer(userText, closed.agentContent)?.let {
                            checkExpression(it, ActionProvenance.MODEL_OUTPUT)
                        }
                    }
                    val reflection = if (!plain || closed == null) null else DeskInitiative.Reply(
                        Gaps.Turn(closed.question, closed.agentContent, -1), gapsFound?.getOrNull(),
                        !SearchIntent.forbidsSearch(userText), claimFound?.getOrNull()?.firstOrNull(),
                    )
                    refreshDesk(reflection, suggest = plain && promiseFollowUp == null && askedGap == null &&
                        askedLeader == null && toldTeller == null && selfGapLine == null,
                        previous = previousForCuriosity, recent = ribbonQuestions.takeLast(4))
                    // Ход состоялся: двери стареют на ход, принесённое
                    // этим ходом получает свою (см. DreamDoor).
                    DreamDoor.afterTurn(brought.map { it.id })
                    // Состояние показано, если перемен не было или строка ушла
                    // модели (тогда она лежит в закрытом ходе). Ход не лёг —
                    // показ не отмечается, и следующий ход скажет всё, что правда.
                    if (selfLine == null || journal.history().lastOrNull()?.selfNote != null) {
                        selfSnapshot.getOrNull()?.let { SelfState.markShown(it) }
                    }
                    renderMetricsPanel()
                    // Ход закрыт — перерисовываем ленту целиком.
                    //
                    // Во время генерации ход рисовался как начатый
                    // (turn = null), то есть БЕЗ строки записей: пока
                    // ответа нет, отбор не считается уложенным. Без
                    // перерисовки здесь строка появлялась бы только при
                    // следующей отрисовке, то есть на следующем ходе, и
                    // человек читал бы свежий ответ, не видя, была ли под
                    // ним опора, — то есть в тот момент, когда признак
                    // нужнее всего.
                    //
                    // Тем же движением возвращаются кликабельные участки:
                    // в тексте, дописанном по токенам, их нет, и записи
                    // только что закрытого хода иначе не развернуть.
                    binding.textResults.text = renderJournal()
                }
                // Ход закрыт: ходов стало больше, кнопки хода могли
                // впервые понадобиться. Смещения уже пересчитаны — обе
                // ветки выше перерисовывают ленту.
                renderTurnNavVisibility()
                // Читается сразу после завершения: движок хранит разбивку
                // ПОСЛЕДНЕЙ генерации, и следующий запуск её затрёт.
                val breakdown = runCatching { llmEngine.getLastDecodeBreakdown() }.getOrNull()
                // Тем же моментом и по той же причине: строка собирается из
                // хвоста лога движка, и следующий запрос её вытеснит. Но
                // только если генерация точно дошла до обсчёта — иначе
                // последним в логе окажется ПРОШЛЫЙ запрос, и его числа
                // показались бы как числа этого.
                val reuseLine = if (engineMetrics != null || tokensSeen > 0) {
                    llmEngine.promptReuseReport()
                } else {
                    "Стена: не известно — генерация не дошла до ответа"
                }
                // Перечитываем после генерации: запись кэша делает сама
                // библиотека по ходу обсчёта, и на ПЕРВОМ холодном запуске
                // строка меняется с "пуст" на размер файла именно здесь.
                // Если она осталась пустой — кэш не пишется, и это надо
                // видеть сразу, а не через сутки по неизменившемуся времени.
                promptCacheLine = llmEngine.getPromptCacheReport()
                // Тем же моментом, что разбивка: движок хранит разрез только
                // последней генерации разговора. Не дошла генерация до
                // обсчёта — разреза этого хода нет, и строка так и скажет.
                recordsLine = if (engineMetrics != null || tokensSeen > 0) {
                    RecordSplit.meterLine(llmEngine.recordReport)
                } else {
                    "Записи: не известно — генерация не дошла до ответа"
                }
                // Итог отвода лежит у движка по заданию этого хода; не дошёл
                // ход до движка — итога нет, и строка так и скажет.
                razvilkaLine = Razvilka.meterLine(razvilkaPlan, razvilkaOrder?.let { llmEngine.liveReadFor(it) })
                lastSpeed = engineMetrics?.let { fmt1(it.tokensPerSecond.toDouble()) }
                val sample = ReplyBudget.sample(ReplyBudget.SCREEN, engineMetrics?.tokensEvaluated,
                    engineMetrics?.tokensPredicted, firstTokenAtMs, elapsed,
                    com.uroboros.safety.DeviceSafetyWatchdog.HARD_TIMEOUT_MS, generationEnd,
                    ran.glanced || ran.intercept != null)
                lastMetricsLine = metricsReport(
                    metrics = engineMetrics,
                    breakdown = breakdown,
                    wallMs = elapsed,
                    firstTokenAtMs = firstTokenAtMs,
                    worstZone = worstZone,
                    generationEnd = generationEnd,
                    tokenLimit = ConversationTurns.ANSWER_TOKEN_LIMIT,
                    promptShape = promptShape,
                    reuseLine = reuseLine
                ) + "\n" + replyMeter.record(llmEngine.loadFingerprint, sample)
                renderMetricsPanel()
                // Сбой посреди выдачи бросается после всех дел экрана — там же,
                // где его бросил бы ход, пока жил здесь.
                ran.failure?.let { throw it }
            }
        }

        // Кнопки запуска TOTE-цикла на экране нет: запускать цикл будет сам
        // агент. Код цикла и его состояние (isToteRunning, toteJob) остались —
        // стоп по-прежнему обрывает цикл, если тот идёт.
        //
        // Разбор памяти судьёй. Короткое нажатие показывает уже найденное,
        // долгое запускает разбор: разбор это часы работы и нагрева, и
        // удержание — физическая защита от случайного запуска (см. пояснение в
        // разметке). Разбор не пускается поверх цикла —
        // модель одна, и настройки её выдачи на время разбора меняются на
        // повторяемые (см. LlmEngine.withDeterministicSampling).
        binding.buttonJudge.setOnClickListener { openMemoryView() }

        // Жизнь тела агента: служба поднимается не сразу после команды, и
        // строка под железом перерисовывается, когда она действительно ожила
        // или умерла, а не когда её позвали.
        lifecycleScope.launch {
            AgentService.alive.collect { renderMetricsPanel() }
        }

        // Ход и итог разбора из службы. Итог показывается один раз и после
        // показа снимается: разбор, кончившийся ночью, ждёт здесь, пока экран
        // откроют, но не всплывает заново при каждом следующем открытии.
        lifecycleScope.launch {
            AgentService.state.collect { st ->
                when (st) {
                    // Свой прогон агент ведёт в уведомлении: экран в это время
                    // показывает разговор, и ход суда поверх стёр бы его.
                    is AgentService.RunState.Running -> if (!st.self) {
                        val last = st.lastProgressAt?.let {
                            ", последняя в " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(it))
                        } ?: ", первая пара ещё идёт"
                        binding.textResults.text =
                            "Разбираю память в фоне. Разобрано пар: ${st.done}$last.\n" +
                                "Прогон идёт, пока хватает времени и пока не нагрелось; " +
                                "экран можно гасить."
                    }
                    is AgentService.RunState.Finished -> {
                        binding.textResults.text = st.report
                        AgentService.acknowledgeFinished()
                        showJudgeReportPairs(st.report)
                    }
                    AgentService.RunState.Idle -> Unit
                }
            }
        }

        binding.buttonJudge.setOnLongClickListener {
            if (isToteRunning) {
                // Ночь пропускается целиком, вместе со сном: модель занята, а
                // пропуск сна восстановим — тот же материал сплетётся в
                // следующую ночь.
                Toast.makeText(this@MainActivity, "Идёт цикл — модель занята", Toast.LENGTH_SHORT).show()
                return@setOnLongClickListener true
            }
            if (AgentService.state.value is AgentService.RunState.Running) {
                Toast.makeText(this@MainActivity, JUDGE_BUSY, Toast.LENGTH_SHORT).show()
                return@setOnLongClickListener true
            }
            // Условия судьи здесь НЕ спрашиваются, хотя раньше спрашивались:
            // ночь начинается со сна, которому ни модель, ни сторож не нужны, и
            // отказ на экране отменил бы заодно и сон. Служба сама решит судьбу
            // судьи и вернёт отказ вместе с тем, что приснилось.
            //
            // Прогон идёт в службе, а не на экране: переживает погасший экран
            // и уход из приложения. Ход и итог приходят через AgentService.state
            // и пишутся в ленту — шторка сворачивается, чтобы их было видно.
            setDetailsExpanded(false)
            AgentService.startJudge(applicationContext, modelIdentity(), JUDGE_BUDGET_MS)
            true
        }
    }

    private suspend fun showJudgeReportPairs(report: String) {
        val before = binding.textResults.text
        val manual = judgeUi.manualSection {
            lifecycleScope.launch {
                if (binding.textResults.text.startsWith(report)) showJudgeReportPairs(report)
            }
        }
        if (binding.textResults.text === before) {
            binding.textResults.text = SpannableStringBuilder(report).append(manual)
        }
    }

    /**
     * Запись контрольной точки при уходе приложения в фон.
     *
     * ПОЧЕМУ ИМЕННО ЗДЕСЬ. Обсчитанное движком начало разговора умирает вместе
     * с процессом, а процесс Android убивает первым делом — модель занимает
     * два с лишним гигабайта. Уход в фон и есть последний момент, когда
     * спасать ещё есть что.
     *
     * ПОЧЕМУ НЕ ЧАЩЕ. Точка растёт вместе с лентой: одиннадцать мегабайт на
     * шестистах токенах, около полутора сотен на полной. Писать её каждый ход
     * значит платить эту цену в каждом ходе ради потери, которая случается раз
     * за сессию. Отставшая точка при этом не врёт: движок сверяет запрос с
     * поднятым состоянием потокенно и досчитывает несовпавший хвост — цена
     * отставания измеряется в пересчитанных ходах, а не в неверных ответах.
     *
     * ЧЕМ ПЛАТИМ, названо прямо. Приложение могут убить раньше, чем запись
     * кончится. Тогда на диске остаётся ПРЕЖНЯЯ точка целой (запись идёт во
     * временный файл, см. [LlmEngine.saveStateCheckpoint]), а строка об удаче
     * не появится. То есть промах уводит в «точка отстала», а не в «точка
     * испорчена».
     *
     * ЭТО ПОКА ЗАМЕР, а не окончательное устройство. Выбрать момент раньше
     * можно будет, только зная, сколько запись занимает, — а узнать это
     * неоткуда, кроме как записав. Число в строке и есть ответ: если оно
     * окажется в секундах, момент придётся двигать.
     *
     * Пустая лента не сохраняется: в ней нет ничего, кроме системной стены, а
     * её движок и так поднимает своим кэшем.
     */
    override fun onStart() {
        super.onStart()
        presenceLock.onScreenShown()
        boardVisible = true
        deferredSearchJob = observeDeferredSearch()
        refreshForgeBoard()
        // При открытом экране модель по сигналу памяти не выгружается, а
        // выгруженная, пока экрана не было, поднимается здесь (safety.MemoryWatch).
        MemoryWatch.screenShown = true
        if (MemoryWatch.unloadedBySignal && ::llmEngine.isInitialized && !llmEngine.isLoaded) {
            MemoryWatch.unloadedBySignal = false
            tryAutoLoadOnStartup()
        }
        // Поднять тело при каждом показе экрана: у живой службы это ничего не
        // меняет, а после комы, из которой она не встала сама, это последний
        // подъём, который у неё есть. Экран на виду, и Android такой запуск
        // разрешает.
        bodyFailure = AgentService.live(applicationContext)
        renderMetricsPanel()
        // Снимки нативных сбоев и зависания Android отдаёт файлами.
        // Читаем в фоне и обновляем «Комы» после разбора.
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                AgentLife.readNativeCrashes(applicationContext)
                AgentLife.readJavaCrash(applicationContext)
                AgentLife.readHang(applicationContext)
            }
            renderMetricsPanel()
        }
    }

    override fun onStop() {
        deferredSearchJob?.cancel()
        deferredSearchJob = null
        waitingTool?.cancel()
        inquiryJob?.cancel()
        waitingInquiry?.cancel()
        waitingProbe?.cancel()
        super.onStop()
        if (::processObjects.isInitialized) processObjects.forge.dialogue.clear()
        MemoryWatch.screenShown = false
        // Первой строкой, до выхода по пустой ленте: замок встаёт при любом
        // уходе с экрана, а не только когда есть что сохранять.
        closeLocalProject()
        boardVisible = false
        clearDeskOffer()
        offeredCheck = null
        refreshForgeBoard()
        presenceLock.onScreenLeft()
        if (!::llmEngine.isInitialized || journal.isEmpty) return

        // lifecycleScope, а не свой: при уходе в фон активность не
        // уничтожается, и корутина спокойно доживает. При настоящем закрытии
        // она оборвётся — это и есть тот самый промах, названный выше.
        lifecycleScope.launch {
            val startedAt = System.currentTimeMillis()
            llmEngine.saveStateCheckpoint()
            val tookMs = System.currentTimeMillis() - startedAt
            // Секундомер наш, а не движка: движок не знает, сколько заняли
            // переименование файла и ожидание чужой блокировки. Ради этого
            // числа запись сюда и поставлена.
            checkpointActionLine =
                llmEngine.getStateCheckpointReport() + " · ${fmtSec(tookMs.toDouble())} с"
            checkpointDiskLine = llmEngine.getStateCheckpointDiskReport()
            renderMetricsPanel()
        }
    }

    override fun onDestroy() {
        presenceLock.release()
        super.onDestroy()
    }

    companion object {
        /** Таблица глаголов для разворота (nav.RetellTable) в app/src/main/assets. */

        /** Словарь начальных форм (nav.LemmaDictionary) в app/src/main/assets. */

        /** Подписи двух частей в «Показать реплику целиком», когда записи были. */
        private const val COMPOSED_RECALL_HEAD = "[Агент вспоминает — отдельным сообщением]"
        private const val COMPOSED_USER_HEAD = "[Реплика пользователя]"

        /** Слово-ссылка в строке «О себе от сборки», см. showBuildSelfDialog. */
        private const val BUILD_SELF_LINK_WORD = "показать"

        /** Слова-ссылки выключателя склейки записей (см. RecordChunkStore.on). */
        private const val SPLICE_ON_WORD = "включить"
        private const val SPLICE_OFF_WORD = "выключить"

        // Слова-ссылки строки голоса — по образцу склейки; действие выбирает
        // строка сама, слово всегда последнее в ней (voiceLinkWord).
        private const val VOICE_ON_WORD = "включить"
        private const val VOICE_OFF_WORD = "выключить"
        private const val TG_VOICE_ON_WORD = "включить"
        private const val TG_VOICE_OFF_WORD = "выключить"
        private const val VOICE_DOWNLOAD_WORD = "скачать модель"
        private const val GEN_THREADS_WORD = "сменить"
        private const val BUILD_SELF_LINK = " — $BUILD_SELF_LINK_WORD"

        private const val KEY_MODEL_FOLDER_URI = ModelFolder.KEY_MODEL_FOLDER_URI
        private const val KEY_LAST_MODEL_URI = ModelPrefs.KEY_LAST_MODEL_URI

        // Семь часов: столько человек отдаёт судье за ночь. Это его число, а не
        // подбор. Прогон кончается либо на нём, либо раньше, если пары
        // кончились или часовой остановил по нагреву; остаток пар достаётся
        // следующему запуску.
        private const val JUDGE_BUDGET_MS = SelfJudgeDecision.RUN_BUDGET_MS

        /**
         * Сколько ответ ждёт, пока разбор уступит разговору. Пара судьи
         * обрывается не мгновенно; потолок одного обращения к модели — пять
         * минут (сторож), дольше ждать нечего.
         */
        private const val JUDGE_YIELD_WAIT_MS = 5L * 60 * 1000
        private const val JUDGE_BUSY = "Идёт разбор памяти — модель занята"
        private const val KEY_LAYER_REPAIR_DONE = "layer_repair_done_2026_08_22"
        private const val KEY_PROVENANCE_REPAIR_DONE = "provenance_repair_done_2026_08_24"
        private const val KEY_DETAILS_EXPANDED = "details_expanded"

        /**
         * С какого числа ходов показывать кнопки хода. Наименьшее, при
         * котором кнопка делает что-то, чего не делает взмах: на двух
         * ходах прыгать некуда, а высоту у разговора они отнимут.
         */
        private const val TURN_NAV_MIN_TURNS = 3

        /**
         * Сколько знаков ответа показывать в вопросе об отрезании. Хватает,
         * чтобы узнать ход, и мало, чтобы диалог не превратился в чтение.
         */
        private const val DROP_PREVIEW_CHARS = 120

        /**
         * Сколько записей очереди показывается за раз.
         *
         * Граница объявлена заранее, в неё пока ничто не упиралось: в очереди
         * за всё время побывала одна запись. Двадцать — столько же, сколько у
         * показа памяти рядом; разойтись этим двум числам незачем, а лишний
         * повод их сверять ни к чему.
         */
        private const val PENDING_REVIEW_LIMIT = 20

        /**
         * Запас в пикселях, внутри которого прокрутка считается стоящей
         * внизу. Нужен потому, что «внизу» на глаз и «внизу» до пикселя
         * — разные вещи: строка дорисовалась, и человек формально уже не
         * внизу, хотя пальцем не двигал. Без запаса автопрокрутка
         * замирала бы посреди ответа.
         */
        private const val AUTOSCROLL_BOTTOM_SLACK = 48
    }
}
