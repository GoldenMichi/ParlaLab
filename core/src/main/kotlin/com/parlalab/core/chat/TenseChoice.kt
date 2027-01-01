package com.parlalab.core.chat

import kotlin.random.Random

/** Lo que el usuario elige practicar: un tiempo gramatical, o todos si [tense] es null. */
data class TenseChoice(val tense: Tense?) {
    /** Para guardarlo. */
    val id: String get() = tense?.name ?: "ALL"
    val label: String get() = tense?.label ?: "Todos"

    /**
     * Tiempo de la pregunta número [question], desde 0. Con todos, salen los 12 en desorden antes de repetir alguno.
     * [seed] distingue una conversación de otra: con la misma, el orden no cambia y no hace falta guardarlo.
     */
    fun at(question: Int, seed: Long): Tense = tense ?: order(question / Tense.entries.size, seed)[question % Tense.entries.size]

    private fun order(lap: Int, seed: Long): List<Tense> {
        val order = Tense.entries.shuffled(Random(seed * 1_000 + lap))
        // Que el primero de una vuelta no repita el último de la anterior
        return if (lap > 0 && order.first() == order(lap - 1, seed).last()) order.drop(1) + order.first() else order
    }

    companion object {
        val ALL = TenseChoice(null)
        val options: List<TenseChoice> = listOf(ALL) + Tense.entries.map { TenseChoice(it) }
        fun of(id: String?): TenseChoice? = options.firstOrNull { it.id == id }
    }
}
