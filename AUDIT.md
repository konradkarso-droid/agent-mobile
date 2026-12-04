## 📊 Аудит слоёв (без LLM, 0 ₽)

> **Границы прибора (CHECKLIST п.8):** слой из ЯВНОЙ карты `MAP`; канал A (android-импорт в мозге) и канал C (мозг конструирует строку из чужого файла) — РАЗНЫЕ блокировщики, не сведены в один балл (п.7). Список строк построен СНИЗУ из `@Entity` (п.4). Прибор НЕ видит reflection; вырезание комментариев может пропустить ссылку в строковом литерале; строки, объявленные L0, физически в L3-папках — при переносе вынести в отдельный L0-модуль. Карта предварительна (п.6).

📡 **Прибор:** объявлено M=301, найдено N=301, строк в Room (🧱 @Entity): K=22. ✅ N=M | ✅ K>0

| Путь к файлу | Слой | Нарушения (импорты) | Вердикт |
|---|---|---|---|
| AgentLife.kt | L4 | android.app.ActivityManager, android.app.ApplicationExitInfo, android.content.Context, android.os.Build, android.os.PowerManager, androidx.annotation.RequiresApi | ОК для Android-слоя |
| AgentService.kt | L4 | android.app.Notification, android.app.NotificationChannel, android.app.NotificationManager, android.app.PendingIntent, android.app.Service, android.content.BroadcastReceiver, android.content.Context, android.content.Intent, android.content.IntentFilter, android.net.Uri, android.os.Build, android.os.IBinder, android.os.PowerManager, androidx.core.content.ContextCompat | ОК для Android-слоя |
| BootReceiver.kt | L4 | android.content.BroadcastReceiver, android.content.Context, android.content.Intent, android.util.Log | ОК для Android-слоя |
| ComaCause.kt | L4 | — | чисто |
| CourtScreenActivity.kt | L5 | android.graphics.Color, android.os.Bundle, android.view.Gravity, android.view.ViewGroup, android.view.WindowManager, android.widget.FrameLayout, android.widget.TextView, androidx.activity.ComponentActivity, androidx.core.view.WindowCompat, androidx.core.view.WindowInsetsCompat, androidx.core.view.WindowInsetsControllerCompat, androidx.lifecycle.lifecycleScope | ОК для Android-слоя |
| HangPlace.kt | L4 | — | чисто |
| MainActivity.kt | L5 | android.content.Context, android.content.Intent, android.content.res.ColorStateList, android.graphics.Canvas, android.graphics.Color, android.graphics.Paint, android.graphics.Typeface, android.net.Uri, android.os.Bundle, android.text.Editable, android.text.SpannableStringBuilder, android.text.Spanned, android.text.TextPaint, android.text.TextWatcher, android.text.method.LinkMovementMethod, android.text.style.BackgroundColorSpan, android.text.style.ClickableSpan, android.text.style.LeadingMarginSpan, android.text.style.LineBackgroundSpan, android.text.style.StyleSpan, android.text.style.URLSpan, android.util.Log, android.view.View, android.widget.Toast, androidx.activity.OnBackPressedCallback, androidx.activity.result.contract.ActivityResultContracts, androidx.appcompat.app.AlertDialog, androidx.appcompat.app.AppCompatActivity, androidx.core.widget.doAfterTextChanged, androidx.documentfile.provider.DocumentFile, androidx.lifecycle.lifecycleScope | ОК для Android-слоя |
| ModelPrefs.kt | L4 | android.content.Context | ОК для Android-слоя |
| ProcessObjects.kt | L4 | android.content.Context, java.io.File | ОК для Android-слоя |
| SelfState.kt | L4 | android.content.Context | ОК для Android-слоя |
| UroborosApp.kt | L4 | android.app.Application | ОК для Android-слоя |
| access/PresenceLock.kt | L2 | android.view.Gravity, android.view.KeyEvent, android.view.View, android.view.ViewGroup, android.view.WindowManager, android.widget.Button, android.widget.LinearLayout, android.widget.TextView | нарушение: UI только в L5 |
| documents/ChatDocuments.kt | L2 | android.content.Context | ОК для Android-слоя |
| documents/DocumentText.java | L2 | — | чисто |
| gate/ChatFeed.kt | L2 | — | чисто |
| gate/ChatOwnSpeech.kt | L2 | — | чисто |
| gate/ChatPortrait.kt | L2 | — | чисто |
| gate/ChatPromises.kt | L2 | — | чисто |
| gate/ChatQuiet.kt | L2 | — | чисто |
| gate/ChatRecall.kt | L2 | — | чисто |
| gate/ChatReply.kt | L2 | — | чисто |
| gate/ChatRevive.kt | L2 | — | чисто |
| gate/ChatThread.kt | L2 | — | чисто |
| gate/ChatTurnMeter.kt | L2 | — | чисто |
| gate/CrossChannel.kt | L2 | — | чисто |
| gate/GateAck.kt | L2 | — | чисто |
| gate/GateBotApi.kt | L2 | — | чисто |
| gate/GateBox.kt | L2 | — | чисто |
| gate/GateCard.kt | L2 | — | чисто |
| gate/GateClock.kt | L2 | — | чисто |
| gate/GateIntake.kt | L2 | — | чисто |
| gate/GateJson.kt | L2 | — | чисто |
| gate/GateKeys.kt | L2 | — | чисто |
| gate/GateOutbox.kt | L2 | — | чисто |
| gate/GatePacket.kt | L2 | — | чисто |
| gate/GatePost.kt | L2 | — | чисто |
| gate/GateSign.kt | L2 | — | чисто |
| gate/GateTelegram.kt | L2 | — | чисто |
| gate/GateTurns.kt | L2 | — | чисто |
| gate/GateUnfold.kt | L2 | — | чисто |
| gate/GateVouch.kt | L2 | — | чисто |
| gate/GateWho.kt | L2 | — | чисто |
| gate/GateWire.kt | L2 | — | чисто |
| gate/NameCases.kt | L2 | — | чисто |
| gate/TgJson.kt | L2 | — | чисто |
| gate/TgWords.kt | L2 | — | чисто |
| gate/link/ChatLink.kt | L2 | android.content.Context, android.net.Uri, android.os.PowerManager | ОК для Android-слоя |
| gate/link/ChatPrefs.kt | L2 | android.content.Context | ОК для Android-слоя |
| gate/link/GateActivity.kt | L5 | android.app.AlertDialog, android.graphics.Color, android.graphics.Typeface, android.os.Bundle, android.text.InputType, android.util.TypedValue, android.view.Gravity, android.widget.Button, android.widget.EditText, android.widget.LinearLayout, android.widget.ScrollView, android.widget.TextView, androidx.appcompat.app.AppCompatActivity, androidx.lifecycle.lifecycleScope | ОК для Android-слоя |
| gate/link/GateLink.kt | L2 | android.content.Context | ОК для Android-слоя |
| gate/link/LinkFollow.kt | L2 | — | чисто |
| gate/link/TgHttp.kt | L2 | — | чисто |
| gate/store/GateDao.kt | L0 | androidx.room.Dao, androidx.room.Insert, androidx.room.OnConflictStrategy, androidx.room.Query | ОК для Android-слоя |
| gate/store/GateDatabase.kt | L0 | androidx.sqlite.db.SupportSQLiteDatabase | нарушение: в L0 только Room/Context |
| gate/store/GateKeystoreOpener.kt | L2 | java.io.File | долг шва: File/Thread/Handler в адаптер |
| gate/store/GateKeystoreSigner.kt | L2 | android.security.keystore.KeyGenParameterSpec, android.security.keystore.KeyProperties | ОК для Android-слоя |
| gate/store/GateRows.kt | L0 | androidx.room.Entity, androidx.room.Index, androidx.room.PrimaryKey | ОК для Android-слоя |
| gate/store/GateStore.kt | L0 | — | чисто |
| gate/store/GateTokenStore.kt | L0 | android.security.keystore.KeyGenParameterSpec, android.security.keystore.KeyProperties, java.io.File | нарушение: в L0 только Room/Context |
| initiative/CuriositySource.kt | L3 | android.content.Context | нарушение мозга (android-импорт): требуется адаптер |
| initiative/FirstOfSources.kt | L3 | — | чисто |
| initiative/GapCuriosity.kt | L3 | — | чисто |
| initiative/GapSource.kt | L3 | — | чисто |
| initiative/HomeSource.kt | L3 | android.content.Context | нарушение мозга (android-импорт): требуется адаптер |
| initiative/InitiativeDecision.kt | L3 | — | чисто |
| initiative/InitiativeHolder.kt | L3 | — | чисто |
| initiative/InitiativeSource.kt | L3 | — | чисто |
| initiative/InitiativeTally.kt | L3 | — | чисто |
| initiative/InitiativeTallyStore.kt | L0 | android.content.Context | ОК для Android-слоя |
| initiative/NightSource.kt | L3 | android.content.Context | нарушение мозга (android-импорт): требуется адаптер |
| initiative/SelfGapSource.kt | L3 | — | чисто |
| initiative/TellSource.kt | L3 | android.content.Context | нарушение мозга (android-импорт): требуется адаптер |
| llm/AdapterFile.kt | L2 | — | чисто |
| llm/AnswerLadder.kt | L2 | — | чисто |
| llm/BibleSoftWall.kt | L2 | — | чисто |
| llm/BuildSelfDescription.kt | L2 | — | чисто |
| llm/CeilingLine.kt | L2 | — | чисто |
| llm/ChatDatabase.kt | L0 | androidx.sqlite.db.SupportSQLiteDatabase | нарушение: в L0 только Room/Context |
| llm/ChatLine.kt | L2 | androidx.room.Dao, androidx.room.Entity, androidx.room.Index, androidx.room.Insert, androidx.room.PrimaryKey, androidx.room.Query | ОК для Android-слоя |
| llm/ChatPoint.kt | L2 | — | чисто |
| llm/ChatTemplates.kt | L2 | — | чисто |
| llm/ConversationJournal.kt | L2 | — | чисто |
| llm/ConversationTimes.kt | L2 | android.content.Context, android.content.SharedPreferences | ОК для Android-слоя |
| llm/ConversationTurns.kt | L2 | android.util.Log | ОК для Android-слоя |
| llm/EchoCheck.kt | L2 | — | чисто |
| llm/EchoIntercept.kt | L2 | — | чисто |
| llm/EngineActivity.kt | L5 | — | чисто |
| llm/EngineLines.kt | L2 | — | чисто |
| llm/EvalCores.kt | L2 | — | чисто |
| llm/ForeignSelf.kt | L2 | — | чисто |
| llm/GenerationEnd.kt | L2 | — | чисто |
| llm/GenerationThreads.kt | L4 | android.content.Context | ОК для Android-слоя |
| llm/Glance.kt | L2 | — | чисто |
| llm/GlanceDesk.kt | L2 | — | чисто |
| llm/JournalArchiveTurn.kt | L2 | androidx.room.Dao, androidx.room.Entity, androidx.room.Insert, androidx.room.Query | ОК для Android-слоя |
| llm/JournalDatabase.kt | L0 | androidx.sqlite.db.SupportSQLiteDatabase | нарушение: в L0 только Room/Context |
| llm/JournalOverwrite.kt | L2 | — | чисто |
| llm/JournalStore.kt | L0 | android.content.Context | ОК для Android-слоя |
| llm/JournalTurn.kt | L2 | androidx.room.Dao, androidx.room.Entity, androidx.room.Insert, androidx.room.OnConflictStrategy, androidx.room.PrimaryKey, androidx.room.Query | ОК для Android-слоя |
| llm/LlmEngine.kt | L2 | java.io.File | долг шва: File/Thread/Handler в адаптер |
| llm/ModelFolder.kt | L2 | android.content.Context, android.net.Uri, androidx.documentfile.provider.DocumentFile | ОК для Android-слоя |
| llm/RecordChunkStore.kt | L0 | java.io.File | нарушение: в L0 только Room/Context |
| llm/RecordSplit.kt | L2 | — | чисто |
| llm/ResidentMemory.kt | L2 | java.io.File | долг шва: File/Thread/Handler в адаптер |
| llm/Silence.kt | L2 | — | чисто |
| llm/TemplateCheck.kt | L2 | — | чисто |
| llm/WordDamage.kt | L2 | — | чисто |
| memory/ActionEvidence.kt | L0 | androidx.room.Entity, androidx.room.PrimaryKey | ОК для Android-слоя |
| memory/ActionEvidenceDao.kt | L0 | androidx.room.Dao, androidx.room.Insert, androidx.room.Query | ОК для Android-слоя |
| memory/ActionGate.kt | L1 | — | чисто |
| memory/DatabaseExporter.kt | L2 | java.io.File | долг шва: File/Thread/Handler в адаптер |
| memory/DisputeClusters.kt | L1 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/DisputeNotice.kt | L1 | — | чисто |
| memory/DolmenCircle.kt | L1 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/EmergencyStop.kt | L1 | — | чисто |
| memory/GatedAction.kt | L1 | android.content.Context, android.util.Log | нарушение мозга (android-импорт): требуется адаптер |
| memory/HourglassMemory.kt | L2 | android.util.Log | ОК для Android-слоя |
| memory/LastStableSnapshot.kt | L0 | androidx.room.Entity, androidx.room.PrimaryKey | ОК для Android-слоя |
| memory/LastStableSnapshotDao.kt | L0 | androidx.room.Dao, androidx.room.Insert, androidx.room.OnConflictStrategy, androidx.room.Query | ОК для Android-слоя |
| memory/MemoryCanary.kt | L1 | — | чисто |
| memory/MemoryDatabase.kt | L0 | android.util.Log, androidx.sqlite.db.SupportSQLiteDatabase | нарушение: в L0 только Room/Context |
| memory/PrefsReviewWitnessStore.kt | L0 | android.content.Context | ОК для Android-слоя |
| memory/Prism.kt | L1 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/ProvenanceLabels.kt | L1 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/RecallLines.kt | L1 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/RecordChunks.kt | L0 | — | чисто |
| memory/RecordNumber.kt | L0 | — | чисто |
| memory/RequestCensus.kt | L1 | android.content.Context | нарушение мозга (android-импорт): требуется адаптер + 🔗 coupling мозга к строке: Sticker |
| memory/ReviewWitness.kt | L1 | — | чисто |
| memory/RiskTrigger.kt | L1 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/SentenceKind.kt | L1 | — | чисто |
| memory/Sentences.kt | L1 | — | чисто |
| memory/StandingConsent.kt | L1 | — | чисто |
| memory/Sticker.kt | L0 | androidx.room.Entity, androidx.room.PrimaryKey | ОК для Android-слоя |
| memory/StickerDao.kt | L0 | androidx.room.Dao, androidx.room.Insert, androidx.room.Query, androidx.room.Update | ОК для Android-слоя |
| memory/TaskAuthorization.kt | L1 | — | чисто |
| memory/TrustedMediator.kt | L4 | android.content.Context | ОК для Android-слоя |
| memory/desk/Desk.kt | L3 | — | чисто |
| memory/desk/DeskView.kt | L5 | android.content.Context | ОК для Android-слоя |
| memory/desk/Promises.kt | L3 | — | чисто |
| memory/dream/AgentRecall.kt | L3 | android.content.Context | нарушение мозга (android-импорт): требуется адаптер + 🔗 coupling мозга к строке: Sticker |
| memory/dream/AgentRecallDao.kt | L0 | androidx.room.Dao, androidx.room.Query | ОК для Android-слоя |
| memory/dream/Conclusion.kt | L3 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: ConclusionRow |
| memory/dream/ConclusionDao.kt | L0 | androidx.room.Dao, androidx.room.Insert, androidx.room.OnConflictStrategy, androidx.room.Query | ОК для Android-слоя |
| memory/dream/ConclusionRow.kt | L0 | androidx.room.ColumnInfo, androidx.room.Entity, androidx.room.PrimaryKey | ОК для Android-слоя |
| memory/dream/ConclusionStep.kt | L3 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: ConclusionRow |
| memory/dream/ConclusionView.kt | L5 | android.content.Context | ОК для Android-слоя |
| memory/dream/CuriosityAsk.kt | L3 | — | чисто |
| memory/dream/CuriosityAskMarker.kt | L3 | android.content.Context | нарушение мозга (android-импорт): требуется адаптер |
| memory/dream/CuriosityFollowUp.kt | L3 | — | чисто |
| memory/dream/CuriosityFollowUpStore.kt | L0 | android.content.Context | ОК для Android-слоя |
| memory/dream/CuriosityGauge.kt | L3 | android.content.Context | нарушение мозга (android-импорт): требуется адаптер |
| memory/dream/CuriosityPressure.kt | L3 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/dream/Dream.kt | L3 | androidx.room.Entity | нарушение мозга (android-импорт): требуется адаптер + 🔗 coupling мозга к строке: Sticker |
| memory/dream/DreamDao.kt | L0 | androidx.room.Dao, androidx.room.Insert, androidx.room.OnConflictStrategy, androidx.room.Query | ОК для Android-слоя |
| memory/dream/DreamDoor.kt | L3 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/dream/DreamNight.kt | L3 | androidx.room.Entity, androidx.room.PrimaryKey | нарушение мозга (android-импорт): требуется адаптер |
| memory/dream/DreamPickup.kt | L3 | android.content.Context | нарушение мозга (android-импорт): требуется адаптер + 🔗 coupling мозга к строке: Sticker |
| memory/dream/DreamPlot.kt | L3 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/dream/DreamRecall.kt | L3 | android.content.Context | нарушение мозга (android-импорт): требуется адаптер + 🔗 coupling мозга к строке: Sticker |
| memory/dream/DreamRiver.kt | L3 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/dream/DreamRunner.kt | L3 | androidx.room.withTransaction | нарушение мозга (android-импорт): требуется адаптер + 🔗 coupling мозга к строке: DreamNight |
| memory/dream/DreamServedDao.kt | L0 | androidx.room.Dao, androidx.room.Query | ОК для Android-слоя |
| memory/dream/DreamTopic.kt | L3 | — | чисто |
| memory/dream/DreamTopicStep.kt | L3 | — | чисто |
| memory/dream/DreamView.kt | L5 | android.content.Context | ОК для Android-слоя |
| memory/dream/DreamWeaver.kt | L3 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/dream/FactAgingStep.kt | L3 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: FactPairRow |
| memory/dream/FactMarkRow.kt | L0 | androidx.room.Dao, androidx.room.Entity, androidx.room.Insert, androidx.room.OnConflictStrategy, androidx.room.Query | ОК для Android-слоя |
| memory/dream/FactMarkStep.kt | L3 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: FactMarkRow |
| memory/dream/FactPairRow.kt | L0 | androidx.room.Dao, androidx.room.Entity, androidx.room.Insert, androidx.room.OnConflictStrategy, androidx.room.Query | ОК для Android-слоя |
| memory/dream/FactsReader.kt | L3 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/dream/Gaps.kt | L3 | — | чисто |
| memory/dream/Mirror.kt | L3 | — | чисто |
| memory/dream/MirrorChecker.kt | L3 | android.content.Context | нарушение мозга (android-импорт): требуется адаптер |
| memory/dream/MirrorDao.kt | L0 | androidx.room.Dao, androidx.room.Insert, androidx.room.OnConflictStrategy, androidx.room.Query | ОК для Android-слоя |
| memory/dream/MirrorStep.kt | L3 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: MirrorVariant |
| memory/dream/MirrorVariant.kt | L3 | androidx.room.Entity, androidx.room.PrimaryKey | нарушение мозга (android-импорт): требуется адаптер |
| memory/dream/MirrorView.kt | L5 | android.content.Context | ОК для Android-слоя |
| memory/dream/NightSteps.kt | L3 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: DreamNight |
| memory/dream/Passport.kt | L3 | — | чисто |
| memory/dream/PassportReader.kt | L3 | android.content.Context | нарушение мозга (android-импорт): требуется адаптер + 🔗 coupling мозга к строке: Sticker |
| memory/dream/RecordChunkStep.kt | L3 | — | чисто |
| memory/dream/SelfClaim.kt | L3 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/dream/SelfClaimReader.kt | L3 | android.content.Context | нарушение мозга (android-импорт): требуется адаптер |
| memory/dream/SelfGap.kt | L3 | — | чисто |
| memory/dream/SelfGapReader.kt | L3 | android.content.Context | нарушение мозга (android-импорт): требуется адаптер |
| memory/dream/SelfLine.kt | L3 | — | чисто |
| memory/dream/SelfLineStep.kt | L3 | — | чисто |
| memory/dream/SleepDecision.kt | L3 | — | чисто |
| memory/dream/SleepPressure.kt | L3 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: DreamNight, Sticker |
| memory/dream/UnpromptedLeader.kt | L3 | — | чисто |
| memory/dream/UnpromptedLeaderGauge.kt | L3 | android.content.Context | нарушение мозга (android-импорт): требуется адаптер + 🔗 coupling мозга к строке: Sticker |
| memory/judge/CourtScreen.kt | L5 | — | чисто |
| memory/judge/DirectJudge.kt | L3 | — | чисто |
| memory/judge/DirectSieve.kt | L3 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/judge/EngineJudgeLlm.kt | L3 | — | чисто |
| memory/judge/JudgeLauncher.kt | L4 | android.content.Context, android.net.Uri, android.provider.OpenableColumns | ОК для Android-слоя |
| memory/judge/JudgePrint.kt | L5 | — | чисто |
| memory/judge/JudgeRun.kt | L3 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: JudgeTimeout, Sticker |
| memory/judge/JudgeRunStatus.kt | L0 | android.content.Context | ОК для Android-слоя |
| memory/judge/JudgeSieve.kt | L3 | — | чисто |
| memory/judge/JudgeSieveRow.kt | L0 | androidx.room.Dao, androidx.room.Entity, androidx.room.Insert, androidx.room.OnConflictStrategy, androidx.room.Query | ОК для Android-слоя |
| memory/judge/JudgeTimeout.kt | L4 | androidx.room.Dao, androidx.room.Entity, androidx.room.Insert, androidx.room.OnConflictStrategy, androidx.room.Query, androidx.room.Transaction | ОК для Android-слоя |
| memory/judge/JudgeUi.kt | L5 | android.app.Activity, android.app.AlertDialog, android.text.SpannableStringBuilder, android.text.Spanned, android.text.TextPaint, android.text.style.ClickableSpan, android.view.View, android.widget.Toast | ОК для Android-слоя |
| memory/judge/JudgeVerdict.kt | L3 | androidx.room.Entity | нарушение мозга (android-импорт): требуется адаптер |
| memory/judge/JudgeVerdictDao.kt | L0 | androidx.room.Dao, androidx.room.Insert, androidx.room.OnConflictStrategy, androidx.room.Query | ОК для Android-слоя |
| memory/judge/MemoryJudge.kt | L3 | — | чисто |
| memory/judge/SelfJudgeDecision.kt | L3 | — | чисто |
| memory/nav/AddressSorter.kt | L1 | — | чисто |
| memory/nav/Anchors.kt | L1 | — | чисто |
| memory/nav/Clouds.kt | L1 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/nav/ConversationEdges.kt | L1 | — | чисто |
| memory/nav/Coordinates.kt | L1 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/nav/Docking.kt | L1 | — | чисто |
| memory/nav/Drift.kt | L1 | — | чисто |
| memory/nav/Episodes.kt | L1 | — | чисто |
| memory/nav/FactAging.kt | L1 | — | чисто |
| memory/nav/ForeignSpeech.kt | L1 | — | чисто |
| memory/nav/LemmaDictionary.kt | L1 | — | чисто |
| memory/nav/Meaning.kt | L1 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/nav/MeaningVectors.kt | L1 | — | чисто |
| memory/nav/MirrorFilter.kt | L1 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/nav/NameClaim.kt | L1 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/nav/OwnCorrection.kt | L1 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/nav/OwnSpeech.kt | L1 | — | чисто |
| memory/nav/PersonFacts.kt | L1 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/nav/PersonForm.kt | L1 | — | чисто |
| memory/nav/Portrait.kt | L1 | — | ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker |
| memory/nav/Prochnost.kt | L1 | — | чисто |
| memory/nav/Razvilka.kt | L1 | — | чисто |
| memory/nav/RecallRequest.kt | L1 | — | чисто |
| memory/nav/RetellTable.kt | L1 | — | чисто |
| memory/nav/Retelling.kt | L1 | — | чисто |
| memory/nav/SemanticFeatures.kt | L1 | — | чисто |
| memory/nav/SubjectWords.kt | L1 | — | чисто |
| memory/nav/TalkRemark.kt | L1 | — | чисто |
| memory/nav/WindowMap.kt | L1 | — | чисто |
| move/Move.kt | L3 | — | чисто |
| move/MoveAndroid.kt | L2 | java.io.File | долг шва: File/Thread/Handler в адаптер |
| move/MoveApply.kt | L3 | java.io.File | нарушение мозга (android-импорт): требуется адаптер |
| move/MoveCheck.kt | L3 | — | чисто |
| move/MoveCode.kt | L3 | — | чисто |
| move/MoveKeys.kt | L3 | — | чисто |
| move/MoveManifest.kt | L3 | — | чисто |
| move/MovePrefs.kt | L0 | — | чисто |
| move/MoveRunner.kt | L4 | android.content.Context, android.content.Intent, android.net.wifi.WifiManager, android.os.PowerManager | ОК для Android-слоя |
| move/MoveSession.kt | L4 | — | чисто |
| move/MoveState.kt | L4 | android.content.Context | ОК для Android-слоя |
| safety/BodyLine.kt | L2 | — | чисто |
| safety/DeviceSafetyWatchdog.kt | L1 | android.content.BroadcastReceiver, android.content.Context, android.content.Intent, android.content.IntentFilter, android.os.BatteryManager, android.os.Build, android.os.PowerManager | нарушение мозга (android-импорт): требуется адаптер |
| safety/HomeEventStore.kt | L0 | android.content.Context | ОК для Android-слоя |
| safety/HomeEvents.kt | L2 | — | чисто |
| safety/MemoryPressure.kt | L2 | — | чисто |
| safety/MemoryWatch.kt | L2 | android.app.ActivityManager, android.content.Context | ОК для Android-слоя |
| safety/SafetyZoneSource.kt | L2 | — | чисто |
| safety/StallMeter.kt | L2 | — | чисто |
| safety/StallWatch.kt | L2 | java.io.File, Thread() | долг шва: File/Thread/Handler в адаптер |
| safety/ThermalStatus.kt | L2 | — | чисто |
| safety/ZoneWitness.kt | L2 | — | чисто |
| search/CrawlTransport.kt | L2 | android.net.Network | ОК для Android-слоя |
| search/DeferredSearch.kt | L2 | android.app.job.JobInfo, android.app.job.JobParameters, android.app.job.JobScheduler, android.app.job.JobService, android.content.ComponentName, android.content.Context, android.os.PersistableBundle, android.util.Log | ОК для Android-слоя |
| search/GitHubRepository.kt | L2 | — | чисто |
| search/LinkOpener.kt | L2 | — | чисто |
| search/LocalWebIndex.kt | L2 | android.content.ContentValues, android.content.Context, android.database.Cursor, android.database.sqlite.SQLiteDatabase, android.database.sqlite.SQLiteOpenHelper | ОК для Android-слоя |
| search/NewsSearch.kt | L2 | — | чисто |
| search/PageReader.kt | L2 | — | чисто |
| search/PublicationWindow.kt | L2 | — | чисто |
| search/RepositoryIndex.kt | L2 | — | чисто |
| search/SearchCommand.kt | L2 | — | чисто |
| search/SearchHistory.kt | L2 | — | чисто |
| search/SearchIntent.kt | L2 | — | чисто |
| search/SearchPlatform.kt | L2 | android.content.Context, android.database.sqlite.SQLiteException, android.net.ConnectivityManager, android.net.Network, android.net.NetworkCapabilities | ОК для Android-слоя |
| search/SearchWords.kt | L2 | — | чисто |
| search/WebCrawler.kt | L2 | — | чисто |
| search/WebFeeds.kt | L2 | — | чисто |
| search/WebRefreshJobService.kt | L4 | android.app.job.JobParameters, android.app.job.JobService, android.util.Log | ОК для Android-слоя |
| search/WebRefreshSchedule.kt | L2 | android.app.job.JobInfo, android.app.job.JobScheduler, android.content.ComponentName, android.content.Context | ОК для Android-слоя |
| search/WebSearch.kt | L2 | — | чисто |
| search/WebSemantics.kt | L2 | — | чисто |
| search/WebSitemap.kt | L2 | — | чисто |
| stand/PhoneStand.kt | L2 | — | чисто |
| util/DataSieve.kt | L1 | — | чисто |
| util/EnvironmentNoise.kt | L1 | — | чисто |
| util/ErrorSignature.kt | L1 | — | чисто |
| util/ImperativeForm.kt | L1 | — | чисто |
| util/PromptBudget.kt | L1 | — | чисто |
| util/StructuralBoundary.kt | L1 | — | чисто |
| util/TextFold.kt | L1 | — | чисто |
| util/WordSpots.kt | L1 | — | чисто |
| will/BytecodeShrinkEscalator.kt | L3 | — | чисто |
| will/EnergyBudget.kt | L3 | — | чисто |
| will/PendingQuerySource.kt | L3 | — | чисто |
| will/QueryUrgencyClassifier.kt | L3 | — | чисто |
| will/TermuxKotlinCompiler.kt | L2 | android.content.Context, android.content.Intent, android.content.pm.PackageManager, android.util.Base64 | ОК для Android-слоя |
| will/TermuxResultService.kt | L4 | android.app.Service, android.content.Intent, android.os.Bundle, android.os.IBinder | ОК для Android-слоя |
| will/ToteEngine.kt | L3 | — | чисто |
| will/tasks/ChatTaskPlan.kt | L3 | — | чисто |
| will/tasks/ChatTasks.kt | L3 | android.content.Context | нарушение мозга (android-импорт): требуется адаптер |
| will/tasks/KotlinCodingTask.kt | L3 | — | чисто |
| will/tasks/TaskReview.kt | L3 | — | чисто |

Всего файлов: 301. Чисто: 168. ОК для Android-слоя: 66.

Каналы проблем (п.7, не сведены в один балл):
- 🧠 Канал A — android-импорт в мозге L1/L3: **24**
- 🔗 Канал C — мозг конструирует строку из чужого файла (NEW, раньше молчал): **38**
- 🚫 Всего блокировщиков переноса мозга (A ∪ C): **54**
- 🗄 Нарушений слоёв данных/UI (L0/L5): **7**
- 🔧 Долгов шва (File/Thread/Log в L2, перенос не блокируют): **6**
- ⚠️ Необъявленных слоёв: **0**

### Блокировщики переноса мозга (A ∪ C) — приоритет шага 2

- initiative/CuriositySource.kt (L3): нарушение мозга (android-импорт): требуется адаптер
- initiative/HomeSource.kt (L3): нарушение мозга (android-импорт): требуется адаптер
- initiative/NightSource.kt (L3): нарушение мозга (android-импорт): требуется адаптер
- initiative/TellSource.kt (L3): нарушение мозга (android-импорт): требуется адаптер
- memory/DisputeClusters.kt (L1): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/DolmenCircle.kt (L1): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/GatedAction.kt (L1): нарушение мозга (android-импорт): требуется адаптер
- memory/Prism.kt (L1): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/ProvenanceLabels.kt (L1): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/RecallLines.kt (L1): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/RequestCensus.kt (L1): нарушение мозга (android-импорт): требуется адаптер + 🔗 coupling мозга к строке: Sticker
- memory/RiskTrigger.kt (L1): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/dream/AgentRecall.kt (L3): нарушение мозга (android-импорт): требуется адаптер + 🔗 coupling мозга к строке: Sticker
- memory/dream/Conclusion.kt (L3): ОК для Android-слоя + 🔗 coupling мозга к строке: ConclusionRow
- memory/dream/ConclusionStep.kt (L3): ОК для Android-слоя + 🔗 coupling мозга к строке: ConclusionRow
- memory/dream/CuriosityAskMarker.kt (L3): нарушение мозга (android-импорт): требуется адаптер
- memory/dream/CuriosityGauge.kt (L3): нарушение мозга (android-импорт): требуется адаптер
- memory/dream/CuriosityPressure.kt (L3): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/dream/Dream.kt (L3): нарушение мозга (android-импорт): требуется адаптер + 🔗 coupling мозга к строке: Sticker
- memory/dream/DreamDoor.kt (L3): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/dream/DreamNight.kt (L3): нарушение мозга (android-импорт): требуется адаптер
- memory/dream/DreamPickup.kt (L3): нарушение мозга (android-импорт): требуется адаптер + 🔗 coupling мозга к строке: Sticker
- memory/dream/DreamPlot.kt (L3): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/dream/DreamRecall.kt (L3): нарушение мозга (android-импорт): требуется адаптер + 🔗 coupling мозга к строке: Sticker
- memory/dream/DreamRiver.kt (L3): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/dream/DreamRunner.kt (L3): нарушение мозга (android-импорт): требуется адаптер + 🔗 coupling мозга к строке: DreamNight
- memory/dream/DreamWeaver.kt (L3): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/dream/FactAgingStep.kt (L3): ОК для Android-слоя + 🔗 coupling мозга к строке: FactPairRow
- memory/dream/FactMarkStep.kt (L3): ОК для Android-слоя + 🔗 coupling мозга к строке: FactMarkRow
- memory/dream/FactsReader.kt (L3): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/dream/MirrorChecker.kt (L3): нарушение мозга (android-импорт): требуется адаптер
- memory/dream/MirrorStep.kt (L3): ОК для Android-слоя + 🔗 coupling мозга к строке: MirrorVariant
- memory/dream/MirrorVariant.kt (L3): нарушение мозга (android-импорт): требуется адаптер
- memory/dream/NightSteps.kt (L3): ОК для Android-слоя + 🔗 coupling мозга к строке: DreamNight
- memory/dream/PassportReader.kt (L3): нарушение мозга (android-импорт): требуется адаптер + 🔗 coupling мозга к строке: Sticker
- memory/dream/SelfClaim.kt (L3): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/dream/SelfClaimReader.kt (L3): нарушение мозга (android-импорт): требуется адаптер
- memory/dream/SelfGapReader.kt (L3): нарушение мозга (android-импорт): требуется адаптер
- memory/dream/SleepPressure.kt (L3): ОК для Android-слоя + 🔗 coupling мозга к строке: DreamNight, Sticker
- memory/dream/UnpromptedLeaderGauge.kt (L3): нарушение мозга (android-импорт): требуется адаптер + 🔗 coupling мозга к строке: Sticker
- memory/judge/DirectSieve.kt (L3): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/judge/JudgeRun.kt (L3): ОК для Android-слоя + 🔗 coupling мозга к строке: JudgeTimeout, Sticker
- memory/judge/JudgeVerdict.kt (L3): нарушение мозга (android-импорт): требуется адаптер
- memory/nav/Clouds.kt (L1): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/nav/Coordinates.kt (L1): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/nav/Meaning.kt (L1): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/nav/MirrorFilter.kt (L1): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/nav/NameClaim.kt (L1): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/nav/OwnCorrection.kt (L1): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/nav/PersonFacts.kt (L1): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- memory/nav/Portrait.kt (L1): ОК для Android-слоя + 🔗 coupling мозга к строке: Sticker
- move/MoveApply.kt (L3): нарушение мозга (android-импорт): требуется адаптер
- safety/DeviceSafetyWatchdog.kt (L1): нарушение мозга (android-импорт): требуется адаптер
- will/tasks/ChatTasks.kt (L3): нарушение мозга (android-импорт): требуется адаптер

| Пакет | Файлов | 🧠 A | 🔗 C | 🚫 A∪C | 🗄 Данные/UI | 🔧 Долг | ⚠️ Необъявл. |
|---|---|---|---|---|---|---|---|
| (root) | 11 | 0 | 0 | 0 | 0 | 0 | 0 |
| access | 1 | 0 | 0 | 0 | 1 | 0 | 0 |
| documents | 2 | 0 | 0 | 0 | 0 | 0 | 0 |
| gate | 45 | 0 | 0 | 0 | 2 | 1 | 0 |
| initiative | 13 | 4 | 0 | 4 | 0 | 0 | 0 |
| llm | 35 | 0 | 0 | 0 | 3 | 2 | 0 |
| memory | 131 | 17 | 38 | 47 | 1 | 1 | 0 |
| move | 11 | 1 | 0 | 1 | 0 | 1 | 0 |
| safety | 11 | 1 | 0 | 1 | 0 | 1 | 0 |
| search | 21 | 0 | 0 | 0 | 0 | 0 | 0 |
| stand | 1 | 0 | 0 | 0 | 0 | 0 | 0 |
| util | 8 | 0 | 0 | 0 | 0 | 0 | 0 |
| will | 11 | 1 | 0 | 1 | 0 | 0 | 0 |