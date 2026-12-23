package com.uroboros.llm

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.Query

/**
 * Строка таблицы `journal_archive_turns`: тот же ход, что
 * [JournalArchiveTurn], в виде, который знает Room. Смысл каждого поля — в
 * [JournalArchiveTurn]; здесь он не повторяется.
 *
 * ЗАЧЕМ ДВА КЛАССА. Читатели архива живут в мозге, а мозг не должен
 * требовать Room: прибор (tools/audit, канал C) считает преградой файл
 * мозга, который ссылается на класс с `@Entity`. Поэтому `@Entity` стоит
 * только здесь, пишет её [JournalStore], а [JournalArchiveDao] отдаёт читателям
 * [JournalArchiveTurn].
 *
 * СХЕМА. Столбцы, их типы и составной ключ определяют таблицу, которую Room
 * сверяет с диском при открытии базы. Менять их можно только вместе с
 * миграцией в [JournalDatabase] и вместе с [JournalArchiveTurn]: поле,
 * добавленное лишь в одну сторону, роняет JournalArchiveShapeTest.
 *
 * БЕЗ ЗНАЧЕНИЙ ПО УМОЛЧАНИЮ. Строка строится из активной ленты в
 * [JournalStore], и закрытие разговора стирает активную ленту сразу после
 * переноса. Поле, про которое при переносе забыли, пропало бы безвозвратно,
 * а значение по умолчанию позволило бы забыть молча. Без него компилятор
 * требует назвать каждое поле.
 */
@Entity(
    tableName = "journal_archive_turns",
    primaryKeys = ["archiveIndex", "turnIndex"],
)
data class JournalArchiveTurnRow(
    val archiveIndex: Int,
    val turnIndex: Int,
    val userContent: String,
    val agentContent: String,
    val question: String,
    val recordsJson: String,
    val promptTokens: Int,
    val fingerprint: String,
    val archivedAt: Long,
    val selfNote: String?,
    val at: Long?,
    val dreamNote: String?,
    val recall: String?,
    val rejected: String?,
)

/**
 * Доступ к архиву закрытых разговоров.
 *
 * ТИПОВАЯ ГРАНИЦА. Здесь нет ни одной функции, возвращающей [JournalTurn], и
 * появиться такой не должно. В этом весь смысл отдельного DAO: сборщик
 * промпта принимает активный ход, а получить его отсюда попросту нечем.
 *
 * ФУНКЦИИ НЕ `suspend` — по той же причине, что в [JournalTurnDao]: `suspend`
 * в Room требует зависимости `room-ktx`, которую эта база намеренно не тянет.
 * Плата та же: вызовы блокируют поток, база собрана без разрешения работать в
 * главном, значит вызывающий обязан уйти в поток ввода-вывода сам. Не сделает
 * — упадёт при первом обращении, то есть промах громкий.
 *
 * Сверка одной архивации проходит внутри той же транзакции, что вставка.
 * Для неё нужны все поля, включая реквизиты записи на диске.
 *
 * ОТДЕЛЬНОГО ИНДЕКСА НЕТ. Составной ключ `(archiveIndex, turnIndex)` уже даёт
 * указатель по первому столбцу, поэтому выборка одной архивации, когда она
 * понадобится, обойдётся без него.
 */
@Dao
interface JournalArchiveDao {

    /**
     * Кладёт ходы одной архивации.
     *
     * СТОЛКНОВЕНИЕ КЛЮЧА РОНЯЕТ ВЫЗОВ, а не переписывает строку. Это отличие
     * от [JournalTurnDao.insert], и оно намеренное: там повторная запись того
     * же хода — обычное дело и ронять сохранение из-за неё нельзя, здесь же
     * совпадение пары `(архивация, ход)` означает, что номер архивации выдан
     * дважды. Тихая замена в этом случае затёрла бы чужой закрытый разговор —
     * ровно ту потерю, ради устранения которой таблица и заведена. Отказ
     * откатывает перенос целиком, и активная лента остаётся на месте.
     */
    @Insert
    fun insertAll(rows: List<JournalArchiveTurnRow>)

    @Query("SELECT * FROM journal_archive_turns WHERE archiveIndex = :index ORDER BY turnIndex")
    fun forVerification(index: Int): List<JournalArchiveTurnRow>

    /**
     * Сколько ходов лежит в архиве всего, по всем архивациям.
     *
     * Для показа человеку рядом с числом активных ходов. Раздельно, а не
     * суммой: сумма скрыла бы, что активная лента пуста.
     */
    @Query("SELECT COUNT(*) FROM journal_archive_turns")
    fun count(): Int

    /**
     * Номер, которым следует пометить следующую архивацию.
     *
     * На пустой таблице даёт ноль. Считается запросом, а не хранится
     * указателем: указатель — второе место, где живёт одна и та же величина,
     * и разойтись они могут молча. Вызывать это обязательно ВНУТРИ той же
     * транзакции, что и вставка, иначе между вычислением и записью может
     * влезть другая архивация и обе получат один номер.
     */
    @Query("SELECT COALESCE(MAX(archiveIndex), -1) + 1 FROM journal_archive_turns")
    fun nextArchiveIndex(): Int

    /**
     * Весь архив по порядку: архивация, потом ход. Читают его место поиска
     * «своя речь» (memory.nav.OwnSpeech) и счёт рассказанных снов; до них
     * архив только писался.
     */
    @Query("SELECT * FROM journal_archive_turns ORDER BY archiveIndex, turnIndex")
    fun all(): List<JournalArchiveTurn>

    /**
     * Ходы разговоров, закрытых не раньше [since], по порядку. Ход сказан не
     * позже закрытия своего разговора, поэтому ходы младше [since] здесь все;
     * старше — тоже бывают, их отсеивает вызывающий по времени хода. Для доски
     * обещаний (memory.desk.Promises): ей нужен срок, а не весь архив.
     */
    @Query("SELECT * FROM journal_archive_turns WHERE archivedAt >= :since ORDER BY archiveIndex, turnIndex")
    fun since(since: Long): List<JournalArchiveTurn>
}
