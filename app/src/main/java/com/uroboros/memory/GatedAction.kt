package com.uroboros.memory

/**
 * Единственная точка прохода для действий, требующих разрешения (item 1 + дыра №3).
 * Оборачивает ActionGate.evaluate() и ОБЯЗАТЕЛЬНО записывает ActionEvidence —
 * и на ALLOW, и на DENY. До этого таблица action_evidence существовала, но никогда
 * не заполнялась: аудит-след был пуст, а значит периодическому пересмотру (item 6)
 * нечего было бы пересматривать — контрмера против "нарезки салями" не работала.
 *
 * Сам ActionGate остаётся чистым Kotlin без Android-зависимостей (юнит-тестируемым);
 * след пишется через [ActionEvidenceDao], а Context и журнал Android подставляет
 * GatedActionWiring.kt (L4).
 *
 * Fail-closed при сбое записи следа: если действие невозможно зафиксировать,
 * оно не выполняется. Состояние "действие произошло, но записи о нём нет" —
 * ровно то, ради исключения которого этот след и заводится.
 *
 * Это заготовка будущего ToolRegistry.invoke() (см. ARCHITECTURE.md, §3.2):
 * когда появятся настоящие Tool'ы, проверка EmergencyStop встанет первой строкой
 * здесь же, а не в каждом инструменте отдельно.
 */
object GatedAction {

    /**
     * [consent] — согласие владельца на срок, если действие идёт под ним (см. [StandingConsent]).
     *
     * [onWriteFailed] сообщает о сбое записи следа для диагностики; без значения по
     * умолчанию намеренно: путь, не подавший его, молча терял бы причину. Отказ
     * действию это не заменяет: он следует из самого вердикта ниже.
     */
    suspend fun evaluate(
        evidence: ActionEvidenceDao,
        request: ActionRequest,
        consent: StandingConsent? = null,
        onWriteFailed: (ActionRequest, Exception) -> Unit,
    ): ActionVerdict {
        val verdict = ActionGate.evaluate(request, consent = consent)

        return try {
            evidence.insert(verdict.toEvidence(request))
            verdict
        } catch (e: Exception) {
            onWriteFailed(request, e)
            ActionVerdict(
                result = GateResult.DENY,
                riskWeight = verdict.riskWeight,
                signalBreakdown = verdict.signalBreakdown,
                reason = "действие отклонено: не удалось записать evidence-след " +
                    "(${e.javaClass.simpleName}). Исходный вердикт был ${verdict.result}"
            )
        }
    }
}
