package com.uroboros.memory

import android.content.Context
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.uroboros.memory.dream.AgentRecallDao
import com.uroboros.memory.dream.ConclusionDao
import com.uroboros.memory.dream.ConclusionRow
import com.uroboros.memory.dream.DreamDao
import com.uroboros.memory.dream.DreamNightRow
import com.uroboros.memory.dream.DreamRow
import com.uroboros.memory.dream.DreamServedDao
import com.uroboros.memory.dream.FactMarkDao
import com.uroboros.memory.dream.FactMarkRow
import com.uroboros.memory.dream.FactPairDao
import com.uroboros.memory.dream.FactPairRow
import com.uroboros.memory.dream.MirrorDao
import com.uroboros.memory.dream.MirrorVariantRow
import com.uroboros.memory.judge.JudgeSieveDao
import com.uroboros.memory.judge.JudgeSieveRow
import com.uroboros.memory.judge.JudgeTimeoutRow
import com.uroboros.memory.judge.JudgeTimeoutDao
import com.uroboros.memory.judge.JudgeVerdictDao
import com.uroboros.memory.judge.JudgeVerdictRow
import com.uroboros.util.TextFold

@Database(
    entities = [
        ProjectForecast::class, ProjectCheck::class, SourceSnapshot::class, CodeRepair::class,
        StickerRow::class, ActionEvidence::class, LastStableSnapshot::class, JudgeVerdictRow::class,
        DreamRow::class, DreamNightRow::class, MirrorVariantRow::class, ConclusionRow::class, JudgeSieveRow::class,
        FactMarkRow::class, FactPairRow::class, JudgeTimeoutRow::class, TrackLibraryRow::class,
    ],
    version = 38,
    exportSchema = false
)
abstract class MemoryDatabase : RoomDatabase(), MemoryDaos {
    abstract override fun stickerDao(): StickerDao
    abstract fun actionEvidenceDao(): ActionEvidenceDao
    abstract fun lastStableSnapshotDao(): LastStableSnapshotDao
    abstract fun judgeVerdictDao(): JudgeVerdictDao
    abstract fun judgeSieveDao(): JudgeSieveDao
    abstract fun judgeTimeoutDao(): JudgeTimeoutDao
    abstract override fun dreamDao(): DreamDao
    abstract fun dreamServedDao(): DreamServedDao
    abstract fun agentRecallDao(): AgentRecallDao
    abstract fun mirrorDao(): MirrorDao
    abstract override fun conclusionDao(): ConclusionDao
    abstract override fun factMarkDao(): FactMarkDao
    abstract override fun factPairDao(): FactPairDao
    abstract fun projectMemory(): ProjectMemory
    abstract fun trackLibraryDao(): TrackLibraryDao

    companion object {
        // Item 6b/8 (2026-08-17): новая таблица для снимка последнего стабильного
        // состояния TOTE-цикла. Написана как настоящая миграция (не destructive),
        // чтобы не стирать уже накопленные Sticker'ы на обновлении — тестовые данные
        // на устройстве сейчас не бесценны, но сама привычка мигрировать схему
        // (а не всегда пересоздавать с нуля) пригодится и для будущих изменений.
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `last_stable_snapshot` (
                        `id` INTEGER NOT NULL,
                        `code` TEXT NOT NULL,
                        `savedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        // Item 3 / Track A (2026-08-20): два новых tag-only поля на Sticker —
        // source (откуда пришёл факт) и confidence (насколько он подтверждён).
        // Существующие строки (созданные до этого поля) считаются проверенными:
        // USER_STATED / OBSERVED — устаревание это отдельная ось (item 5/6),
        // не имеет отношения к source/confidence.
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `stickers` ADD COLUMN `source` TEXT NOT NULL DEFAULT 'USER_STATED'"
                )
                db.execSQL(
                    "ALTER TABLE `stickers` ADD COLUMN `confidence` TEXT NOT NULL DEFAULT 'OBSERVED'"
                )
            }
        }

        // Item 3 (обратная эмерджентность вместо ручной важности): счётчик того,
        // сколько раз запись оказалась уместной по запросу ПОЛЬЗОВАТЕЛЯ. Смысл поля
        // и границы его толкования — рядом с самим полем в Sticker.kt.
        //
        // Существующие строки получают 0, и это верное для них значение: их полезность
        // никогда не измерялась. Ноль здесь читается как "не проверено", а не как
        // "бесполезна", поэтому доливать историческим строкам что-то отличное от нуля
        // было бы выдумыванием измерения, которого не было.
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `stickers` ADD COLUMN `userMatchCount` INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        // Хранилище разобранных судьёй пар (см. JudgeVerdict). Только новая
        // таблица: существующих строк миграция не касается вовсе, поэтому
        // испортить ею память нельзя — в отличие от двух миграций выше, которые
        // правили сами записи.
        //
        // Пустая таблица — верное начальное состояние: до этой версии пары никто
        // не разбирал, и дописывать историческим парам какой-либо вердикт значило
        // бы выдумывать оценку, которой не было. Первый прогон разберёт их сам.
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `judge_verdicts` (
                        `firstId` INTEGER NOT NULL,
                        `secondId` INTEGER NOT NULL,
                        `loadFingerprint` TEXT NOT NULL,
                        `forward` TEXT NOT NULL,
                        `backward` TEXT NOT NULL,
                        `verdict` TEXT NOT NULL,
                        `judgedAt` INTEGER NOT NULL,
                        `spentMs` INTEGER NOT NULL,
                        PRIMARY KEY(`firstId`, `secondId`, `loadFingerprint`)
                    )
                    """.trimIndent()
                )
            }
        }

        // Отметка человека на разобранной паре (см. JudgeVerdict.humanVerdict).
        // Две колонки к существующей таблице; строки, разобранные до этой
        // версии, получают "не смотрел" — единственное верное для них значение.
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `judge_verdicts` ADD COLUMN `humanVerdict` TEXT NOT NULL " +
                        "DEFAULT 'UNREVIEWED'"
                )
                db.execSQL("ALTER TABLE `judge_verdicts` ADD COLUMN `reviewedAt` INTEGER")
            }
        }

        // Сны ночного прохода (см. dream.Dream). Только новая таблица, записей
        // миграция не касается. Пустая таблица верна: до этой версии снов не было.
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `dreams` (
                        `nightAt` INTEGER NOT NULL,
                        `recordIds` TEXT NOT NULL,
                        `kind` TEXT NOT NULL,
                        PRIMARY KEY(`nightAt`, `recordIds`)
                    )
                    """.trimIndent()
                )
            }
        }

        // Отметка отвержения (см. Sticker.rejectedAt). Только новая пустая
        // колонка: у всех существующих записей null, то есть «не отвергалась», и
        // это верно — до этой версии отвергать было нечем.
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE stickers ADD COLUMN rejectedAt INTEGER")
            }
        }

        // Итоги ночей сна (см. dream.DreamNight). Только новая таблица, записей
        // миграция не касается. Сны, приснившиеся до этой версии, остаются без
        // итога: какой он был, уже не восстановить, и выдумывать его нельзя.
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `nights` (
                        `nightAt` INTEGER NOT NULL,
                        `dreams` INTEGER NOT NULL,
                        `dreamers` INTEGER NOT NULL,
                        `dreamersCold` INTEGER NOT NULL,
                        `dreamersArchive` INTEGER NOT NULL,
                        `coldDreams` INTEGER NOT NULL,
                        `archiveDreams` INTEGER NOT NULL,
                        `skippedHidden` INTEGER NOT NULL,
                        `skippedQuestions` INTEGER NOT NULL,
                        `skippedAgentReports` INTEGER NOT NULL,
                        `ceilingHit` INTEGER NOT NULL,
                        PRIMARY KEY(`nightAt`)
                    )
                    """.trimIndent()
                )
            }
        }

        // Путь отвержения (см. Sticker.rejectedVia). Только новая пустая колонка.
        // У уже отвергнутых записей остаётся null — «путь не записан»: какой он
        // был, из базы не восстановить, а выдумывать его нельзя.
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE stickers ADD COLUMN rejectedVia TEXT")
            }
        }

        // Отметка «подан» у сна (см. Dream.servedCount). Старые сны получают 0 и
        // null — «не подавался»: до этой версии подачи не было, так что это
        // правда, а не подстановка.
        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE dreams ADD COLUMN servedCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE dreams ADD COLUMN lastServedAt INTEGER")
            }
        }

        // Кто начал ночь (см. dream.DreamNight.startedBy). Только новая пустая
        // колонка. У прежних ночей остаётся null — «не записано»: кто их начал,
        // из базы не восстановить, а выдумывать нельзя.
        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE nights ADD COLUMN startedBy TEXT")
            }
        }

        // Вспоминание агентом (см. Sticker.agentRecallCount) и река ночи (см.
        // dream.DreamNight.riverTributaries). У записей счётчик 0 и время null —
        // вспоминать до этой версии было нечем, так что это правда. У ночей
        // оба числа null — «реки ещё не было», а не «притоков ноль».
        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE stickers ADD COLUMN agentRecallCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE stickers ADD COLUMN lastAgentRecallAt INTEGER")
                db.execSQL("ALTER TABLE nights ADD COLUMN riverTributaries INTEGER")
                db.execSQL("ALTER TABLE nights ADD COLUMN riverDreams INTEGER")
            }
        }

        // Вспомненный сон (см. dream.Dream.recalledCount) — приток реки. У
        // прежних снов ноль и null — правда: вспоминать снов было нечем.
        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE dreams ADD COLUMN recalledCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE dreams ADD COLUMN lastRecalledAt INTEGER")
            }
        }

        // Просьбы, не снившиеся ночью (см. dream.DreamNight.skippedRequests). У
        // прежних ночей null — «просьбы тогда не узнавались и снились», а не
        // «просьб ноль».
        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE nights ADD COLUMN skippedRequests INTEGER")
            }
        }

        // Подхваченный владельцем сон (см. dream.Dream.pickedUpCount). У
        // прежних снов ноль и null — правда: подхват до этой версии не
        // считался.
        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE dreams ADD COLUMN pickedUpCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE dreams ADD COLUMN lastPickedUpAt INTEGER")
            }
        }

        // Спрошенный сон и ответы о нём (см. dream.Dream.askedAt). У прежних
        // снов null и ноль — правда: спрашивать до этой версии было нечем.
        val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE dreams ADD COLUMN askedAt INTEGER")
                db.execSQL("ALTER TABLE dreams ADD COLUMN answeredCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE dreams ADD COLUMN lastAnsweredAt INTEGER")
            }
        }

        // Касания без подсказки агента (см. Sticker.userMatchUnpromptedCount).
        // Ноль у прежних записей — правда: до этой версии подсказанное касание
        // от неподсказанного не отличали, и засчитать задним числом нечего.
        val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE stickers ADD COLUMN userMatchUnpromptedCount INTEGER NOT NULL DEFAULT 0")
            }
        }

        // Лидер ночи по касаниям без подсказки (см. dream.DreamNight.unpromptedLeaderId)
        // и основание строки о себе (см. Sticker.basedOnId). Обе колонки пустые.
        // У прежних ночей лидер null — правда: лидера тогда не записывали, а
        // вычислить его задним числом из растущих счётчиков нельзя. У прежних
        // записей основание null — правда: ни одна не предложена агентом как
        // строка о себе.
        val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE nights ADD COLUMN unpromptedLeaderId INTEGER")
                db.execSQL("ALTER TABLE stickers ADD COLUMN basedOnId INTEGER")
            }
        }

        // Итог шага «строка о себе» в строку ночи (DreamNight.selfLineOutcome).
        // Прежним ночам — NULL, и это правда: шага тогда не было. Ночи без
        // кнопки тоже остаются с NULL — самостоятельный сон строку не предлагает.
        val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE nights ADD COLUMN selfLineOutcome TEXT")
            }
        }

        // Зеркало (см. dream.MirrorVariantRow) — новая таблица, и итог зеркала в
        // строку ночи (DreamNight.mirrorOutcome). Таблица пустая, и это правда:
        // прежним ночам вариантов не выдумывается — на что смотрело бы зеркало
        // тогда, уже не восстановить. У прежних ночей итог NULL — зеркала не было.
        val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `mirror` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `nightAt` INTEGER NOT NULL,
                        `kind` TEXT NOT NULL,
                        `text` TEXT NOT NULL,
                        `fromTurn` INTEGER NOT NULL,
                        `toTurn` INTEGER NOT NULL,
                        `excludedStems` TEXT NOT NULL,
                        `repliesSeen` INTEGER NOT NULL,
                        `fulfilledAt` INTEGER,
                        `fulfilledWords` TEXT,
                        `fulfilledReply` TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL("ALTER TABLE nights ADD COLUMN mirrorOutcome TEXT")
            }
        }

        // Выводы из снов (см. dream.ConclusionRow) — новая таблица, и итог шага
        // выводов в строку ночи (DreamNight.conclusionsOutcome). Таблица пустая,
        // и это правда: прежним снам выводов не выдумывается. У прежних ночей
        // итог NULL — шага выводов не было.
        val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `conclusions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `nightAt` INTEGER NOT NULL,
                        `dreamNightAt` INTEGER NOT NULL,
                        `dreamRecordIds` TEXT NOT NULL,
                        `text` TEXT NOT NULL,
                        `accepted` INTEGER NOT NULL,
                        `reason` TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL("ALTER TABLE nights ADD COLUMN conclusionsOutcome TEXT")
            }
        }

        // Приведённое содержимое записи для поиска (Sticker.contentFolded) и темы
        // снов ночи (DreamNight.dreamTopics). Обе колонки NULL у прежних строк:
        // SQL приводить кириллицу не умеет, поэтому записи заполняет Kotlin —
        // проход fillFolded при открытии базы. content не меняется.
        val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE stickers ADD COLUMN contentFolded TEXT")
                db.execSQL("ALTER TABLE nights ADD COLUMN dreamTopics TEXT")
            }
        }

        // Отпечаток ответа и пометка перепроверки в таблице выводов
        // (dream.ConclusionRow.askPrint, rechecked). У прежних строк отпечаток
        // NULL — при какой загрузке они получены, не известно, и выдумывать
        // его нельзя; пометка 0 — все они от модели.
        val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conclusions ADD COLUMN askPrint TEXT")
                db.execSQL("ALTER TABLE conclusions ADD COLUMN rechecked INTEGER NOT NULL DEFAULT 0")
            }
        }

        // Записи из одного обычая, не снившиеся ночью (см.
        // dream.DreamNight.skippedSocial). У прежних ночей null — «обычай тогда
        // не узнавался и снился», а не «обычаев ноль».
        val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE nights ADD COLUMN skippedSocial INTEGER")
            }
        }

        // Пары, прочитанные прямым судьёй (см. judge.JudgeSieveRow). Только новая
        // таблица; пустая — верное начальное состояние: до этой версии сита не было.
        val MIGRATION_29_30 = object : Migration(29, 30) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `judge_sieve` (
                        `firstId` INTEGER NOT NULL,
                        `secondId` INTEGER NOT NULL,
                        `sieveFingerprint` TEXT NOT NULL,
                        `pForward` REAL NOT NULL,
                        `pBackward` REAL NOT NULL,
                        `kept` INTEGER NOT NULL,
                        `readAt` INTEGER NOT NULL,
                        `spentMs` INTEGER NOT NULL,
                        PRIMARY KEY(`firstId`, `secondId`, `sieveFingerprint`)
                    )
                    """.trimIndent()
                )
            }
        }

        // Где и от кого прозвучала запись из чата (см. поля в Sticker). Четыре
        // столбца, все NULL у старых записей — правда: до этой версии все записи
        // были с экрана. Форма — как у прочих добавленных столбцов
        // `String? = null`: TEXT без значения по умолчанию.
        val MIGRATION_30_31 = object : Migration(30, 31) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE stickers ADD COLUMN speaker TEXT")
                db.execSQL("ALTER TABLE stickers ADD COLUMN place TEXT")
                db.execSQL("ALTER TABLE stickers ADD COLUMN chat TEXT")
                db.execSQL("ALTER TABLE stickers ADD COLUMN addressRing TEXT")
            }
        }

        // Ночные отметки «факт / момент» у предложений записей (см.
        // dream.FactMarkRow). Только новая таблица, пустая — и это правда:
        // прежние строки портретов ещё никто не размечал, их разметят ночи.
        val MIGRATION_31_32 = object : Migration(31, 32) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `fact_marks` (
                        `recordId` INTEGER NOT NULL,
                        `sentence` TEXT NOT NULL,
                        `verdict` TEXT NOT NULL,
                        `markedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`recordId`, `sentence`)
                    )
                    """.trimIndent()
                )
            }
        }

        // Спрошенные пары фактов: отменяет ли новый старый (см. dream.FactPairRow).
        // Только новая таблица, пустая — пары ещё никто не спрашивал.
        val MIGRATION_32_33 = object : Migration(32, 33) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `fact_pairs` (
                        `oldRecordId` INTEGER NOT NULL,
                        `oldSentence` TEXT NOT NULL,
                        `newRecordId` INTEGER NOT NULL,
                        `newSentence` TEXT NOT NULL,
                        `verdict` TEXT NOT NULL,
                        `askedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`oldRecordId`, `oldSentence`, `newRecordId`, `newSentence`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_33_34 = object : Migration(33, 34) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `judge_timeouts` (
                        `firstId` INTEGER NOT NULL,
                        `secondId` INTEGER NOT NULL,
                        `stage` TEXT NOT NULL,
                        `lastAt` INTEGER NOT NULL,
                        `repeated` INTEGER NOT NULL,
                        `humanDispute` INTEGER,
                        PRIMARY KEY(`firstId`, `secondId`)
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * Один проход при открытии базы: записям с `contentFolded IS NULL`
         * пишется приведённое содержимое. Тихо, итог — в лог. Сюда попадают
         * записи, сохранённые до колонки, и записи, вставленные мимо двери
         * записи. Упавший проход базу не роняет: поиск у незаполненных записей
         * идёт по прежнему условию.
         */
        internal fun fillFolded(db: SupportSQLiteDatabase): Int {
            val pending = mutableListOf<Pair<Long, String>>()
            db.query("SELECT id, content FROM stickers WHERE contentFolded IS NULL").use { c ->
                while (c.moveToNext()) pending += c.getLong(0) to c.getString(1)
            }
            for ((id, content) in pending) {
                db.execSQL(
                    "UPDATE stickers SET contentFolded = ? WHERE id = ?",
                    arrayOf<Any>(TextFold.fold(content), id)
                )
            }
            return pending.size
        }

        private val FILL_FOLDED = object : RoomDatabase.Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                runCatching { fillFolded(db) }
                    .onSuccess { if (it > 0) Log.i("MemoryDatabase", "приведено записей для поиска: $it") }
                    .onFailure { Log.w("MemoryDatabase", "приведение записей для поиска не удалось", it) }
            }
        }

        // Здесь НЕТ fallbackToDestructiveMigration, и это осознанно.
        //
        // Он выглядит подстраховкой для древних версий, но срабатывает не на них:
        // Room уходит на этот путь при ЛЮБОМ переходе версии, для которого не нашлось
        // миграции, — в том числе когда новую миграцию написали, но забыли добавить
        // в addMigrations ниже. Расплата за такую забывчивость — стёртая база.
        //
        // Направление ошибки выбрано в другую сторону. Без него незарегистрированная
        // миграция роняет приложение при открытии базы. Падение видно сразу и чинится
        // одной строкой; стирание не видно совсем — пустая память на экране выглядит
        // как чистая установка, и отличить одно от другого уже нечем.
        //
        // Чего это решение НЕ умеет: пока миграция не дописана, приложение не
        // открывается вообще. Это цена, а не побочный эффект.
        //
        // Добавляя новую версию схемы: пишется миграция, регистрируется в
        // addMigrations, и только потом меняется поле в сущности.

        // П. 6 плана аудио-слоя (2026-12-13): коллекция отпечатков треков —
        // то, что агент уже видел и владелец сохранил. Только новая
        // таблица, существующие строки не трогаются вовсе. Пустая таблица —
        // верное начальное состояние: до этой версии владелец ничего не
        // сохранял, дописывать строки значило бы выдумывать память.
        val MIGRATION_34_35 = object : Migration(34, 35) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `track_library` (
                        `id` INTEGER NOT NULL,
                        `name` TEXT NOT NULL,
                        `fingerprint` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_35_36 = object : Migration(35, 36) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE project_snapshots (project TEXT NOT NULL, revision TEXT NOT NULL, hashes TEXT NOT NULL, PRIMARY KEY(project, revision))")
                db.execSQL("CREATE TABLE project_forecasts (project TEXT NOT NULL, revision TEXT NOT NULL, symbol TEXT NOT NULL, path TEXT NOT NULL, digest TEXT NOT NULL, expected TEXT NOT NULL, limited INTEGER NOT NULL, PRIMARY KEY(project, revision, symbol))")
                db.execSQL("CREATE TABLE project_checks (project TEXT NOT NULL, revision TEXT NOT NULL, symbol TEXT NOT NULL, observed TEXT NOT NULL, hit TEXT NOT NULL, unchanged TEXT NOT NULL, outside TEXT NOT NULL, PRIMARY KEY(project, revision, symbol))")
                db.execSQL("CREATE TABLE code_repairs (runId TEXT NOT NULL PRIMARY KEY, context TEXT NOT NULL, beforeShape TEXT NOT NULL, afterShape TEXT NOT NULL, compiled INTEGER NOT NULL, behavior INTEGER)")
            }
        }

        // Прошлые связи нельзя восстановить по совпадению имени или текста.
        val MIGRATION_36_37 = object : Migration(36, 37) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE stickers ADD COLUMN replyTo TEXT")
                db.execSQL("ALTER TABLE stickers ADD COLUMN messageId INTEGER")
                db.execSQL("ALTER TABLE stickers ADD COLUMN confirmationMessageId INTEGER")
            }
        }

        val MIGRATION_37_38 = object : Migration(37, 38) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Старый источник неизвестен. Сомнительную запись не делаем фактом
                // при обходе через портрет, архив, следствия или пары Суда.
                db.execSQL("ALTER TABLE stickers ADD COLUMN speakerIsBot INTEGER")
                MemoryLinks.isolateDoubtful(db)
            }
        }

        @Volatile
        private var INSTANCE: MemoryDatabase? = null
        fun getInstance(context: Context): MemoryDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    MemoryDatabase::class.java,
                    "uroboros_memory.db"
                ).addMigrations(MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26, MIGRATION_26_27, MIGRATION_27_28, MIGRATION_28_29, MIGRATION_29_30, MIGRATION_30_31, MIGRATION_31_32, MIGRATION_32_33, MIGRATION_33_34, MIGRATION_34_35, MIGRATION_35_36, MIGRATION_36_37, MIGRATION_37_38)
                 .addCallback(FILL_FOLDED)
                 .build().also { INSTANCE = it }
            }
        }
    }
}
