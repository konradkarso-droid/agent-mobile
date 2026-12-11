package com.uroboros.memory

import android.content.Context
import android.util.Log

/**
 * Вход для вызывающих из Android (L4): берёт таблицу следа у базы и пишет сбой в
 * журнал системы. Почему класс [GatedAction] сам этого не делает — в его шапке.
 * Вызывающему нужен `import com.uroboros.memory.evaluate`.
 */
suspend fun GatedAction.evaluate(
    context: Context,
    request: ActionRequest,
    consent: StandingConsent? = null,
): ActionVerdict = evaluate(MemoryDatabase.getInstance(context).actionEvidenceDao(), request, consent) { failed, cause ->
    Log.e("GatedAction", "не удалось записать ActionEvidence для ${failed.type}", cause)
}
