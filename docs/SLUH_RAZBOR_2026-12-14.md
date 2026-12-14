# Слух агента: разбор тракта распознавания и план правок

**Дата разбора:** 2026-12-14
**Репозиторий:** `konradkarso-droid/agent-mobile`, ветка `main`, головной коммит `577322d`
**Пин whisper.cpp:** `v1.9.6`, подмодуль `96ec4d9823e9d0211944172da35f9f29134af990`
**Кто разбирал:** внешний просмотр кода. Живой замер на устройстве НЕ проводился.

---

## 0. Коротко

Шумоподавление сейчас не нужно. В тракте три дефекта, и все чинятся без
новых зависимостей:

1. **Даунсэмпл 48->16 «боксом-3»** — не фильтр: верхняя полоса заворачивается
   в полосу согласных. Главный подозреваемый по качеству текста.
2. **VAD уже собран в твоём `libwhisper_lib.so`, но выключен.** В пине
   `v1.9.6` у `whisper_full_params` есть `vad`, `vad_model_path`, `vad_params`.
   Записи в KDoc «VAD у движка нет» устарели.
3. **Параметры декодирования оставлены по умолчанию**, а дефолт включает
   температурный fallback — на шуме модель додумывает.

Плюс пять помельче: гейт `AudioKind` противоречит собственному KDoc,
микрофон без эффектов и с гонкой старта, выбор модели в папке слов,
`drain()` без дедлайна, модель `base` как потолок русского.

---

## 1. Что прочитано

| Файл | Зачем смотрел |
|---|---|
| `docs/audio.md`, `AUDIO_LIB_README.md` | план слоя, что сделано, где сверено |
| `app/.../audio/Dsp.kt` | сетка кадров: FRAME 2048, HOP 1024 |
| `app/.../audio/AudioKind.kt` | правила и черты: MUSIC_TOP 0.33, PAUSE_MIN 0.02 |
| `app/.../audio/VoicedParts.kt` | энергетический VAD, PAD 0.25 — есть, но не подан ASR |
| `app/.../audio/Heard.kt`, `MicLine.kt` | гейт «слова только при SPEECH», вызов ASR целиком |
| `app/.../audio/WhisperAsr.kt`, `Engines.kt` | контракт AsrEngine, причины молчания |
| `app/.../audio/android/OpusMediaCodec.kt` | декод и перевод 48->16 |
| `app/.../audio/android/MicRecorder.kt` | AudioRecord: источник, эффекты, потоки |
| `app/.../audio/android/WhisperOnPhone.kt` | выбор `ggml-*.bin`, открытие по fd |
| `whisper_lib/src/main/cpp/whisper_lib.cpp` | какие параметры реально выставлены |
| `whisper_lib/src/main/cpp/CMakeLists.txt` | что собирается (CPU, без OpenMP) |
| `whisper_lib/.../WhisperEngine.kt` | язык, потоки, no_context |
| `docs/checklist/SLOVA_WHISPER_2026-12-13.md` | живая проверка слов: 26/26, ошибки, скорость |
| `whisper.h`, `src/whisper.cpp`, `src/CMakeLists.txt`, `models/download-vad-model.sh` | VAD API, fallback, модель Silero (пин v1.9.6) |

---

## 2. Как устроен тракт сейчас

```
Telegram:  байты Ogg -> Ogg.packets -> OpusMediaCodec (MediaCodec, 48 кГц)
           -> моно -> «бокс-3» до 16 кГц -> AudioKind.meter
           -> если SPEECH -> whisper целиком (без VAD)

Экран:     AudioRecord(MIC, 16 кГц моно PCM16) -> MicRecorder.end
           -> AudioKind.meter -> если SPEECH -> whisper целиком (без VAD)

Движок:    WhisperAsr -> WhisperEngine -> JNI -> whisper_full
           модель base Q5_1 (~57 МБ), язык «ru», жадный поиск, 4 потока
```

Слух стоит **вентилем перед** словами: не назвал «речь» — слов не будет.

---

## 3. Замечания

### A. Даунсэмпл 48->16 «боксом-3» — дырявое решето

**ГДЕ.** `app/src/main/java/com/uroboros/audio/android/OpusMediaCodec.kt`, `to16k`:

```kotlin
out[i] = ((a + b + c) / 3.0) / 32768.0
```

**ЧТО.** Усреднение трёх отсчётов — фильтр с АЧХ `sin(3w)/(3 sin w)`.
На новой частоте Найквиста (8 кГц) он давит всего **3.5 дБ**. Всё, что
выше, при прореживании втрое **заворачивается обратно** в 0–8 кГц.

**ЧИСЛА** (синтетика, посчитано при разборе; не живой замер):

| частота | бокс-3 | FIR-63, срез 7.2 кГц |
|---|---|---|
| 4 кГц | −0.8 дБ | 0.0 дБ |
| 6 кГц | −1.9 дБ | −0.4 дБ |
| **8 кГц** | **−3.5 дБ** | −17.5 дБ |
| 10 кГц | −5.9 дБ | −84.5 дБ |
| 12 кГц | −9.5 дБ | −84.7 дБ |
| 20 кГц | −12.3 дБ | −124 дБ |

Ошибка относительно честного FIR после прореживания:

| сигнал | 0–8 кГц | **3–8 кГц (согласные)** |
|---|---|---|
| речь (LTASS-подобный спектр) | −20.7 дБ | **−4.9 дБ** |
| шипящий (полоса 4–12 кГц) | +0.5 дБ | **+0.6 дБ** |
| ровный шум | −2.9 дБ | **−0.6 дБ** |

Контрольный опыт: тон 10 кГц амплитудой 0.610 после бокса-3 даёт
**RMS 0.218** — это ложный тон 6 кГц, которого в записи не было.
После FIR — **0.00003**.

**ПОЧЕМУ ЭТО ВАЖНО.** Полоса 3–8 кГц — это с/ш/ф/х/ц/т, то есть ровно то,
чем различаются русские слова. Косвенное подтверждение в твоём же
чеклисте: «Сосъемок», «по-крузке».

**ПРАВКА.** Новый прибор L1 `audio/Decimate3.kt` (полифазный FIR, 63 отвода,
окно Блэкмана, срез 7200 Гц, `kotlin.math`, ноль зависимостей) + тест
`Decimate3Test.kt`. В `to16k` последние строки заменяются на
`return Decimate3.of(pcm, from, len)`; обрезка по `preskip` и гранулам
остаётся как есть.

**ЦЕНА.** ~1 млн умножений на секунду звука (63 на выходной отсчёт) —
единицы миллисекунд. Промежуточного массива на 23 МБ нет: считаем прямо
из `ShortArray`.

**ОГОВОРКА ПО КАНОНУ.** Черты слуха (33 % / 2 %) замерены **на бокс-сетке**;
в KDoc шва прямо сказано «чужой ресемпл рвал бы щель замера». Поэтому PR
обязан включать перемер `desktop/Measure.kt` на тех же 32 файлах и новый
CHECKLIST. Если матрица просядет — оставить бокс для прибора, FIR только
для ветки ASR, и назвать это в KDoc шва честно (два выхода у декодера).

---

### B. VAD уже собран — просто выключен

**ГДЕ.** `whisper_lib/src/main/cpp/whisper_lib.cpp` — выставляются только
`language`, `n_threads`, `no_context`, `no_timestamps` и печати.
В `docs/audio.md` п. 4 и в KDoc `WhisperEngine`: «VAD нет».

**ЧТО.** В пине `v1.9.6` в `include/whisper.h`:

```c
bool         vad;
const char * vad_model_path;
whisper_vad_params vad_params;
// threshold, min_speech_duration_ms, min_silence_duration_ms,
// max_speech_duration_s, speech_pad_ms, samples_overlap
```

а в `whisper_full`:

```c
if (params.vad) {
    if (!whisper_vad(ctx, ctx->state, params, samples, n_samples, vad_samples)) return -1;
    if (vad_samples.empty()) { ctx->state->result_all.clear(); return 0; }
    samples = vad_samples.data();   // дальше идёт только речь
}
```

VAD живёт внутри `whisper.cpp` (в `src/CMakeLists.txt` цель `whisper` —
это `whisper.cpp` + aneforge, отдельного файла нет), значит он **уже
в твоём `.so`**. Пересобирать с новыми флагами не нужно.

**НУЖНА ТОЛЬКО МОДЕЛЬ:** `ggml-silero-v5.1.2.bin` (или `v6.2.0`) с
`huggingface.co/ggml-org/whisper-vad`, скрипт `models/download-vad-model.sh`.
Пара мегабайт, кладёт владелец — канон «бинарники не в репо» соблюдён.

**ЧТО ЗАКРЫВАЕТ.** Галлюцинации на тишине и музыке («[музыка]», «Редактор
субтитров А. Семкин»), лишние 30-секундные окна, «нижний пол ~2 с на
вызов» из твоего чеклиста, долгие паузы внутри голосового.

**ПРАВКА.** Расширить JNI-сигнатуру путём VAD-модели, выставить
`vad_params`, добавить причину «VAD-модель не открылась».

**НЮАНС ANDROID.** Модель слов грузится один раз, а VAD-контекст создаётся
**внутри каждого** `whisper_full`. Трюк `/proc/self/fd/N` тут требует,
чтобы дескриптор жил всё распознавание. Проще и надёжнее: один раз
скопировать эти 2 МБ в `filesDir/vad/` и передавать обычный путь.

**БОНУС.** `whisper_full_n_vad_segments()` и `whisper_full_get_vad_segment_t0/t1()`
отдают границы речи на исходной шкале времени — их можно показать в
строке «Участки речи» рядом с энергетическим `VoicedParts` (он остаётся
запасным прибором, как и задумано).

---

### C. Дефолтные параметры умеют сочинять

**ГДЕ.** тот же `whisper_lib.cpp`; текст собирается из **всех** сегментов
подряд, без разбора.

**ЧТО.** В `whisper.cpp` fallback устроен так:

```c
if (decoder.failed ||
    (decoder.sequence.avg_logprobs < params.logprob_thold &&
     state->no_speech_prob < params.no_speech_thold)) { success = false; ... }
```

При `temperature_inc > 0` (дефолт) неуверенный участок перегоняется с
поднятой температурой — модель начинает **додумывать**. Для агента это
хуже честного «не разобрал»: выдуманная фраза уйдёт в память как факт.

**ПРАВКА.**

```cpp
wparams.greedy.best_of  = 1;
wparams.temperature_inc = 0.0f;
wparams.suppress_nst    = true;   // [музыка], титры, аплодисменты
wparams.suppress_blank  = true;
```

и фильтр участков при сборке текста:

```cpp
if (whisper_full_get_segment_no_speech_prob(g_ctx, i) > 0.6f) { dropped++; continue; }
```

Счётчик снятых участков — в отдельную нативную ручку и в строку причины
`WhisperAsr`: «речь не найдена (снято участков: N)». Причина молчания
названа, как требует BIBLE.

---

### D. Гейт `AudioKind` противоречит собственному KDoc

**ГДЕ.** `AudioKind.kt`, правило 5:

> для ASR НЕЯСНО — «пустить, но не ручаться»

а в `Heard.voiceLine` и `MicLine.line`:

```kotlin
val words = if (metered.kind == AudioKind.Kind.SPEECH) { ... } else null
```

**ЧТО.** `UNCLEAR` не пускается вовсе. При этом `UNCLEAR` — это «сплошной
звук без пауз»: речь поверх музыки, гул города, ровный фон. Ровно те
случаи, где распознавание и не устраивает. Щель тональности узкая
(31.7–35.0 %), пение и шумная речь в замер не входили — границы названы
в самом приборе.

**ПРАВКА (минимальная, в духе контракта).**

```kotlin
val sure = metered.kind == AudioKind.Kind.SPEECH
val words = if (sure || metered.kind == AudioKind.Kind.UNCLEAR) {
    asr?.let { " · " + words(it, pcm) + if (sure) "" else " (без ручательства)" }
} else null
```

С включённым VAD и фильтром `no_speech_prob` риск «whisper сочиняет»
закрыт внутри движка — жёсткий вентиль снаружи стал избыточным.
Одинаково в обеих лентах, иначе строки разойдутся.

---

### E. Модель `base` — потолок русского

**ГДЕ.** `docs/audio.md` п. 5, `WhisperOnPhone`: `ggml-base-q5_1.bin` (~57 МБ).

**ЧТО.** `base` (74 М параметров) путает имена, жаргон, падежи — видно в
чеклисте. `small` (244 М, `q5_1` ≈ 181 МБ) даёт заметный шаг по WER на
русском.

**НО.** Скорость whisper **на телефоне не мерилась вообще** (в чеклисте
только настольные ×0.09–0.16 на двух потоках), а рядом живёт 7B LLM.
Порядок: замер `base` на устройстве -> замер `small q5_1` -> решение по
числам (время, память, качество), а не по вкусу. Сначала починить G.

---

### F. Микрофон: источник, эффекты, гонка, join без срока

**ГДЕ.** `audio/android/MicRecorder.kt`.

1. **Гонка старта.** `recording = true` присваивается **после**
   `worker.start()`. Рабочий поток может увидеть `false`, выйти, остановить
   и освободить `AudioRecord` — запись пустая. Переставить присваивание
   до `start()`.
2. **Единицы буфера.** `getMinBufferSize` возвращает **байты**, а
   `ShortArray(minBuf)` — столько же **отсчётов**. Работает (буфер ×4),
   но случайно; честнее `ShortArray(minBuf / 2)`.
3. **Источник и эффекты.** `AudioSource.MIC`, ни `NoiseSuppressor`, ни
   `AutomaticGainControl`, ни попытки `VOICE_RECOGNITION`. Вот единственное
   место, где вопрос про шумоподавление уместен — и то как эксперимент:
   на части устройств лучше `MIC + NoiseSuppressor`, на части
   `VOICE_RECOGNITION` без эффектов. Мерить, а не верить.
4. **`end()` делает `thread?.join()` без срока.** Если `AudioRecord`
   умрёт (`ERROR_DEAD_OBJECT`), главный поток встанет. В истории проекта
   11 из 16 последних «Ком» — зависания. Добавить `join(2000)` и
   `record.stop()` снаружи, отказ — строкой.
5. **Запись не сохраняется.** Для корпуса шумных записей с экрана нужен
   WAV (`audio/Wav.kt` уже умеет) — отдельное решение владельца, но без
   него замер с экрана не собрать.

---

### G. `WhisperOnPhone` возьмёт VAD-модель вместо модели слов

**ГДЕ.**

```kotlin
.filter { name.startsWith("ggml-") && name.endsWith(".bin") }
.sortedBy { it.name }.firstOrNull()
```

**ЧТО.** `ggml-silero-v5.1.2.bin` подходит под маску. С `base` пронесёт
(`b` < `s`), но стоит положить `small` — по алфавиту `"silero" < "small"`,
и движок попробует открыть VAD как whisper. Отказ будет назван, но слова
пропадут.

**ПРАВКА.** В том же PR, что и включение VAD:

```kotlin
.filter {
    val n = it.name?.lowercase() ?: return@filter false
    it.isFile && n.startsWith("ggml-") && n.endsWith(".bin") &&
        !n.contains("silero") && !n.contains("vad")
}
```

---

### H. `drain()` без дедлайна

**ГДЕ.** `OpusMediaCodec.drain`: `while (!eosSeen)` с `TIMEOUT_US = 11_000`.

**ЧТО.** Если декодер не отдаст EOS (битый хвост, вендорный кодек), цикл
крутится вечно — ещё один источник Комы на пути голосового.

**ПРАВКА.** Стенный предел (например, 10× длительности по гранулам,
минимум 5 с) и выход `Heard.Decode.Refused("декод opus: не дождался конца")`.
Отказ строкой, не пустота — как уже сделано у остальных шагов.

---

## 4. Про шумоподавление — мнение

- **Telegram-голосовые.** Шум уже запечён в Opus на ~24–32 кбит/с. Шумодав
  не вернёт то, что кодек выбросил, зато добавит артефактов поверх
  алиасинга. Сначала FIR + VAD + модель.
- **Микрофон.** Сначала сравнить `MIC` / `VOICE_RECOGNITION` и встроенный
  `NoiseSuppressor` — бесплатно и часто достаточно.
- **Если после этого шум мешает:** `xiph/rnnoise` (48 кГц, кадры 10 мс —
  применять **до** даунсэмпла, что ложится в тракт идеально) или
  `Rikorose/DeepFilterNet` (сильнее, но тяжелее). Оба — только с замером
  WER «до/после»: иначе получится красивее на слух и хуже на тексте.
- **Отдельный Silero VAD (`snakers4/silero-vad`) не нужен** — он уже внутри
  твоего whisper.cpp. Не тащить ONNX Runtime.

---

## 5. Порядок работ (одна задача — одна ветка — один PR)

| # | Ветка / PR | Эффект | Риск и что приложить |
|---|---|---|---|
| 1 | `audio: честный даунсэмпл 48->16 (FIR-63)` | разборчивость согласных | сдвиг черт слуха -> перемер 32 файлов + CHECKLIST |
| 2 | `whisper: VAD движка + no_speech + без fallback` | конец галлюцинациям, быстрее | +2 МБ модель, fd-нюанс, новые причины молчания |
| 3 | `audio: НЕЯСНО пускается в слова без ручательства` | шумная речь начинает читаться | больше слов на стуках -> живой замер |
| 4 | `mic: источник/эффекты + гонка старта + срок join` | качество с экрана, минус риск Комы | сравнить источники на устройстве |
| 5 | `whisper: выбор модели слова + small q5_1 на замер` | имена, жаргон | память и скорость рядом с LLM |

Пункты 1 и 2 независимы, но **мерить их надо по отдельности**, иначе
не понять, что дало прирост.

---

## 6. План замера

Стенд уже есть: `desktop/.../Measure.kt`, `AudioBench.kt`, `Wav.kt`,
26 живых речевых + 2 тишины + 2 трека.

1. Положить рядом с файлами **эталонные тексты** (то, что сказано на самом
   деле) — без них WER не посчитать.
2. Добавить в `Measure` столбцы CER/WER (по словам и по символам).
3. Прогнать матрицу: **бокс-3 / FIR × VAD выкл / вкл × base / small**.
4. Добавить **5–10 новых шумных записей** (улица, вентилятор, речь поверх
   телевизора) — их в замере не было, а жалоба именно про них.
5. Замерить **на телефоне**: время распознавания, память, нагрев — по
   каждому варианту. Настольные ×0.09–0.16 телефон не заменяют.
6. Отдельно: матрица слуха 32/32 на новой сетке (перемер по п. A).

### Шаблон CHECKLIST (заполнить живыми числами)

```
ЖИВОЙ ЗАМЕР: даунсэмпл и VAD, дата ____
Устройство: ____, модель слов: ____, потоки: ____
Корпус: 26 речевых + ___ шумных + 2 тишины + 2 трека

СЕТКА 16 кГц
  вариант          CER речи  CER шума  ложных слов на тишине/музыке  время, с/с звука
  бокс-3, VAD off    ____      ____      ____                          ____
  бокс-3, VAD on     ____      ____      ____                          ____
  FIR-63, VAD off    ____      ____      ____                          ____
  FIR-63, VAD on     ____      ____      ____                          ____

СЛУХ НА НОВОЙ СЕТКЕ (если FIR принят для прибора)
  матрица метка x вердикт: ___/32   тональность речи max ___%   музыки min ___%
  черта MUSIC_TOP: было 0.33 -> ____   PAUSE_MIN: было 0.02 -> ____
  решение владельца: ____

ТЕЛЕФОН
  base q5_1:  ___ с на ___ с звука, память ___ МБ
  small q5_1: ___ с на ___ с звука, память ___ МБ
  решение владельца: ____

ГРАНИЦЫ ЗАМЕРА (чего не мерили): ____
```

---

## 7. Что в комплекте

Код лежит в приложении (раздел 10) — предложением, не правкой сборки:

| Что | Куда пойдёт, если владелец примет |
|---|---|
| `Decimate3.kt` | `app/src/main/java/com/uroboros/audio/Decimate3.kt` (L1, объявить в MAP аудита) |
| `Decimate3Test.kt` | `app/src/test/java/com/uroboros/audio/Decimate3Test.kt` |
| фрагмент `whisper_lib.cpp` | `whisper_lib/src/main/cpp/whisper_lib.cpp` |

В этом PR ни один исходник не тронут: MAP аудита, пороги приборов и сборка
остаются как были. Перенос кода в дерево — отдельными PR по порядку работ
из раздела 5, каждый со своим замером.

---

## 8. Ссылки

- whisper.cpp (твой пин): https://github.com/ggml-org/whisper.cpp/tree/v1.9.6
- модель VAD: https://huggingface.co/ggml-org/whisper-vad
- модели whisper GGML: https://huggingface.co/ggerganov/whisper.cpp/tree/main
- RNNoise: https://github.com/xiph/rnnoise
- DeepFilterNet: https://github.com/Rikorose/DeepFilterNet
- Silero VAD (отдельный, тебе не нужен): https://github.com/snakers4/silero-vad

---

## 9. Чего этот разбор НЕ проверял (границы)

- **Устройство не запускалось.** Ни скорость, ни память, ни нагрев,
  ни работа MediaCodec на конкретном вендоре не мерились.
- **Числа АЧХ и ошибок — синтетика**, посчитанная при разборе. На живых
  32 файлах прирост не измерен; механизм от корпуса не зависит, величина —
  зависит.
- **Место вызова `MicLine.line` / `WhisperOnPhone.asr` в `MainActivity`
  не найдено** (файл большой, просмотр обрезан). Проверить самому:
  если строка собирается на главном потоке, первый вызов грузит ~57 МБ
  модели синхронно — это Кома. Уводить в `Dispatchers.IO`.
- **Значения дефолтов `whisper_full_default_params` не выписаны дословно**
  (исходник не дочитан до конца). Правка от этого не зависит: параметры
  выставляются явно, а не полагаются на дефолт.
- **Пороги VAD (0.5 / 250 / 300 / 200) объявлены, не замерены.** По канону
  проекта они подлежат живому замеру и решению владельца.

---

## 10. Приложение: код (предложение, в сборку не идёт)

### 10.1. `Decimate3.kt`

```kotlin
package com.uroboros.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Честный даунсэмпл 48 -> 16 кГц — прибор слоя L1: чистая логика, только
 * отсчёты и kotlin.math, платформ нет.
 *
 * ЗАЧЕМ. Opus внутри всегда 48 кГц, приборам и whisper нужна сетка 16 кГц
 * (AudioKind.SAMPLE_RATE). Прежний перевод «боксом-3» (усреднение трёх
 * соседних отсчётов) — это фильтр sin(3w)/(3 sin w): на новой частоте
 * Найквиста (8 кГц) он давит всего 3.5 дБ, на 12 кГц — 9.5 дБ, на 20 кГц —
 * 12.3 дБ. Всё, что выше 8 кГц, ЗАВОРАЧИВАЕТСЯ обратно в речевую полосу
 * и садится ровно на согласные (с, ш, ф, х, ц, т) — на то, чем русская
 * речь и различается. Полуполосный FIR ниже давит за Найквистой на 80+ дБ.
 *
 * КАК СЧИТАЕТСЯ. Ядро — sinc с частотой среза 7200 Гц, окно Блэкмана,
 * 63 отвода, нормировано на сумму 1 (постоянная составляющая проходит
 * без изменения). Свёртка полифазная: считаются только те отсчёты, что
 * остаются после прореживания втрое, — 63 умножения на выходной отсчёт,
 * то есть ~1 млн умножений на секунду звука. За границами отрезка
 * считается ноль: обрыв длиной (TAPS-1)/2 = 31 отсчёт 48 кГц = 0.65 мс,
 * на фоне PAD 0.25 с у VoicedParts ничтожен.
 *
 * ЧЕГО НЕ УМЕЕТ: других коэффициентов прореживания нет (только 3:1);
 * стерео не сводит — моно делает потребитель до вызова; частоту среза
 * не настраивает: 7200 Гц выбрано с запасом до 8 кГц, чтобы переходная
 * полоса уложилась в 63 отвода.
 *
 * ГДЕ СВЕРЕНО. Decimate3Test — постоянный уровень, синус 1 кГц (проходит),
 * синус 10 кГц (подавлен и НЕ заворачивается), сравнение с боксом-3 на
 * том же тоне, длины и обрезка по from/len. Числа синтетики: тон 10 кГц
 * амплитудой 0.610 после бокса-3 даёт RMS 0.218 (ложный тон 6 кГц),
 * после этого прибора — 0.00003. ЖИВОЙ ЗАМЕР НЕ ПРОВОДИЛСЯ: пороги
 * AudioKind калиброваны на бокс-сетке, смена сетки требует перемера
 * (desktop/Measure.kt, 32 файла владельца) и решения владельца.
 */
object Decimate3 {

    /** Отводов ядра. Объявлено: 63 — переходная полоса ~1.5 кГц. */
    const val TAPS = 63

    /** Срез, долями частоты входа: 7200 / 48000. */
    private const val FC = 7200.0 / 48000.0

    /** Ядро фильтра, нормировано на сумму 1. Считается один раз. */
    val KERNEL: DoubleArray = run {
        val k = DoubleArray(TAPS)
        var sum = 0.0
        for (i in 0 until TAPS) {
            val m = i - (TAPS - 1) / 2.0
            val sinc = if (m == 0.0) 2 * FC else sin(2 * PI * FC * m) / (PI * m)
            val w = 0.42 - 0.5 * cos(2 * PI * i / (TAPS - 1)) + 0.08 * cos(4 * PI * i / (TAPS - 1))
            k[i] = sinc * w
            sum += k[i]
        }
        DoubleArray(TAPS) { k[it] / sum }
    }

    /**
     * Отрезок [from, from+len) PCM 48 кГц моно -> PCM 16 кГц в -1..1.
     * Длина выхода — len/3 (хвост короче трёх отсчётов отбрасывается).
     * Пустой или короткий вход — пустой выход, не исключение.
     */
    fun of(pcm48: ShortArray, from: Int = 0, len: Int = pcm48.size - from): DoubleArray {
        if (from < 0 || len <= 0 || from + len > pcm48.size) return DoubleArray(0)
        val n = len / 3
        val out = DoubleArray(n)
        val half = (TAPS - 1) / 2
        val end = from + len
        for (i in 0 until n) {
            val c = from + 3 * i
            var acc = 0.0
            for (t in 0 until TAPS) {
                val j = c + t - half
                if (j in from until end) acc += pcm48[j] * KERNEL[t]
            }
            out[i] = acc / 32768.0
        }
        return out
    }
}
```

### 10.2. `Decimate3Test.kt`

```kotlin
package com.uroboros.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Сверка честного даунсэмпла. Синтетика с заранее известным ответом:
 * постоянный уровень, тон в полосе, тон ЗА полосой. Последний — главный:
 * он отличает фильтр от бокса-3 (бокс оставляет ложный тон 6 кГц).
 */
class Decimate3Test {

    private val rate48 = 48000

    private fun tone(hz: Double, seconds: Double = 1.0, amp: Int = 20000): ShortArray {
        val n = (rate48 * seconds).toInt()
        return ShortArray(n) { (amp * sin(2 * PI * hz * it / rate48)).roundToInt().toShort() }
    }

    private fun rms(x: DoubleArray, skip: Int = 100): Double {
        val inner = x.copyOfRange(skip, x.size - skip)
        return sqrt(inner.sumOf { it * it } / inner.size)
    }

    /** Прежний перевод прибора — для сравнения, не для продажи. */
    private fun box3(pcm: ShortArray): DoubleArray {
        val n = pcm.size / 3
        return DoubleArray(n) { i ->
            ((pcm[3 * i] + pcm[3 * i + 1] + pcm[3 * i + 2]) / 3.0) / 32768.0
        }
    }

    @Test fun `ядро нормировано на единицу`() {
        assertEquals(1.0, Decimate3.KERNEL.sum(), 1e-9)
        assertEquals(63, Decimate3.KERNEL.size)
    }

    @Test fun `постоянный уровень проходит без изменения`() {
        val x = ShortArray(48000) { 1000 }
        val y = Decimate3.of(x).copyOfRange(100, 15000)
        assertTrue(y.all { abs(it * 32768.0 - 1000.0) < 1e-6 })
    }

    @Test fun `тон 1 кГц сохраняется`() {
        val y = Decimate3.of(tone(1000.0))
        assertEquals(0.6104, y.copyOfRange(100, y.size - 100).maxOf { abs(it) }, 0.002)
    }

    @Test fun `тон 10 кГц подавлен, а не завёрнут`() {
        val y = Decimate3.of(tone(10000.0))
        assertTrue("остаток ${rms(y)}", rms(y) < 1e-3)   // синтетика: ~3.1e-5
    }

    @Test fun `бокс-3 на том же тоне оставляет ложный тон`() {
        val x = tone(10000.0)
        val lie = rms(box3(x))
        val honest = rms(Decimate3.of(x))
        assertTrue("бокс $lie, FIR $honest", lie > 0.1 && honest < 1e-3)
        assertTrue(lie / honest > 1000)
    }

    @Test fun `длина выхода — треть входа`() {
        val x = ShortArray(48001) { 0 }
        assertEquals(16000, Decimate3.of(x).size)
    }

    @Test fun `обрезка по from и len соблюдается`() {
        val x = tone(1000.0)
        val y = Decimate3.of(x, from = 4800, len = 9600)   // 0.1..0.3 с
        assertEquals(3200, y.size)
        assertTrue(y.any { abs(it) > 0.5 })
    }

    @Test fun `короткий или битый вход — пустой выход, не падение`() {
        assertEquals(0, Decimate3.of(ShortArray(2)).size)
        assertEquals(0, Decimate3.of(ShortArray(100), from = 90, len = 50).size)
        assertEquals(0, Decimate3.of(ShortArray(100), from = -1).size)
    }
}
```

### 10.3. Фрагмент `whisper_lib.cpp`

```cpp
// ФРАГМЕНТ для whisper_lib/src/main/cpp/whisper_lib.cpp.
// Не файл целиком: вставить в nativeTranscribe после установки языка и
// потоков, вместо нынешнего блока «каждая запись самостоятельна».
// Требуется: расширить JNI-сигнатуру четвёртым параметром (путь VAD-модели)
// в WhisperLib.kt и WhisperEngine.transcribe; пустая строка = VAD выключен.

    whisper_full_params wparams = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wparams.language       = c_lang;
    wparams.n_threads      = threads > 0 ? threads : 4;
    wparams.no_context     = true;
    wparams.no_timestamps  = true;
    wparams.print_progress = false;
    wparams.print_realtime = false;
    wparams.print_special  = false;
    wparams.print_timestamps = false;

    // --- НОВОЕ 1: один кандидат, без температурного додумывания ---------
    // Дефолтный temperature_inc > 0 включает fallback: на шумном участке
    // модель поднимает температуру и СОЧИНЯЕТ. Для агента честное «не
    // разобрал» лучше выдуманной фразы.
    wparams.greedy.best_of  = 1;
    wparams.temperature_inc = 0.0f;

    // --- НОВОЕ 2: не-речевые токены ([музыка], титры, аплодисменты) -----
    wparams.suppress_nst    = true;
    wparams.suppress_blank  = true;

    // --- НОВОЕ 3: VAD самого whisper.cpp (уже собран в этом пине) -------
    // Модель: ggml-silero-v5.1.2.bin (huggingface.co/ggml-org/whisper-vad),
    // кладёт владелец, в репо не лежит. Путь обычный, НЕ /proc/self/fd:
    // VAD-контекст создаётся внутри каждого whisper_full, дескриптор SAF
    // к тому моменту может быть уже закрыт — копируйте 2 МБ в filesDir.
    if (c_vad && c_vad[0] != '\0') {
        wparams.vad            = true;
        wparams.vad_model_path = c_vad;
        wparams.vad_params     = whisper_vad_default_params();
        wparams.vad_params.threshold               = 0.5f;   // черта речи
        wparams.vad_params.min_speech_duration_ms  = 250;    // короче — не речь
        wparams.vad_params.min_silence_duration_ms = 300;    // вдох не рвёт фразу
        wparams.vad_params.max_speech_duration_s   = 28.0f;  // окно whisper 30 с
        wparams.vad_params.speech_pad_ms           = 200;    // запас согласным
        wparams.vad_params.samples_overlap         = 0.10f;
    }

    // ... whisper_full(...) как прежде ...

    // --- НОВОЕ 4: снимать участки, где модель сама сказала «это не речь»
    const int n_segments = whisper_full_n_segments(g_ctx);
    std::string text;
    int kept = 0, dropped = 0;
    for (int i = 0; i < n_segments; i++) {
        if (whisper_full_get_segment_no_speech_prob(g_ctx, i) > 0.6f) { dropped++; continue; }
        text += whisper_full_get_segment_text(g_ctx, i);
        kept++;
    }
    g_last_segments = kept;
    g_last_dropped  = dropped;   // + nativeLastDropped() -> строка причины у WhisperAsr

    // ПОЛЕЗНОЕ: whisper_full_n_vad_segments / _get_vad_segment_t0/t1 дают
    // настоящие границы речи на ИСХОДНОЙ шкале времени — их можно показать
    // в строке «Участки речи» рядом с энергетическим VoicedParts.
```
