package com.parlalab.core.chat

import kotlin.random.Random

/** Lo que el usuario elige practicar: un tiempo gramatical ([tense]), todos o ninguno en concreto. [id] es lo que se guarda. */
@ConsistentCopyVisibility
data class TenseChoice private constructor(val id: String, val label: String, val tense: Tense?) {
    constructor(tense: Tense) : this(tense.name, tense.label, tense)

    /**
     * Tiempo de la pregunta número [question], desde 0; null si la conversación es libre. Con todos, salen los 12 en desorden antes de repetir alguno.
     * [seed] distingue una conversación de otra: con la misma, el orden no cambia y no hace falta guardarlo.
     */
    fun at(question: Int, seed: Long): Tense? = if (this != ALL) tense else order(question / Tense.entries.size, seed)[question % Tense.entries.size]

    private fun order(lap: Int, seed: Long): List<Tense> {
        val order = Tense.entries.shuffled(Random(seed * 1_000 + lap))
        // Que el primero de una vuelta no repita el último de la anterior
        return if (lap > 0 && order.first() == order(lap - 1, seed).last()) order.drop(1) + order.first() else order
    }

    companion object {
        val NONE = TenseChoice("NONE", "Ninguna", null)
        val ALL = TenseChoice("ALL", "Todos", null)
        val options: List<TenseChoice> = listOf(NONE, ALL) + Tense.entries.map { TenseChoice(it) }
        fun of(id: String?): TenseChoice? = options.firstOrNull { it.id == id }
    }
}
