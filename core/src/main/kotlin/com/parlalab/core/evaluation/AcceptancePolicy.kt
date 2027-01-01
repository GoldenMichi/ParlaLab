package com.parlalab.core.evaluation

import com.parlalab.core.model.*

/**
 * Única puerta de aceptación. Pronunciación y contenido se juzgan por separado y
 * el resultado dice cuál de los dos falló.
 */
object AcceptancePolicy {

    /** [pronunciation] es null si la respuesta se escribió. */
    fun roleplay(text: TextComparison, pronunciation: PronunciationResult?, limits: Thresholds): Decision = decide {
        if (text.score < limits.textMatch) add(RejectReason.TEXT_DIFFERENT)
        if (pronunciation != null && pronunciation.overall < limits.pronunciation) add(RejectReason.PRONUNCIATION_LOW)
    }

    /** Un dato contradictorio rechaza la respuesta aunque la similitud sea alta. */
    fun questionAnswer(semantic: SemanticResult, pronunciation: PronunciationResult, limits: Thresholds): Decision = decide {
        if (semantic.failedChecks.isNotEmpty()) add(RejectReason.MEANING_DIFFERENT)
        else if (semantic.score < limits.semantic) add(RejectReason.MEANING_TOO_FAR)
        if (limits.pronunciationRequiredInQa && pronunciation.overall < limits.pronunciation) add(RejectReason.PRONUNCIATION_LOW)
    }

    private fun decide(block: MutableList<RejectReason>.() -> Unit): Decision =
        mutableListOf<RejectReason>().apply(block).let { Decision(it.isEmpty(), it) }
}
