/*
 * Localizador - diz onde você está, para quem não enxerga.
 *
 * Copyright (C) 2026 Lucas Antonio Ferreira de Oliveira
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.localizador

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Estado da montagem em andamento.
 *
 * A montagem roda num servico em primeiro plano e sobrevive a tela que a iniciou.
 * Este objeto e o ponto de encontro entre os dois.
 *
 * A lista de ouvintes e uma lista, e nao um lugar so. Na primeira versao era um lugar
 * so, e o servico, ao iniciar, registrava o dele para atualizar a notificacao e
 * sobrescrevia o da tela. A partir dali a notificacao recebia tudo e a tela nao
 * recebia mais nada, o que fazia o progresso simplesmente nao aparecer.
 */
object Progresso {

    const val OCIOSO = 0
    const val BAIXANDO = 1
    const val PROCESSANDO = 2
    const val CONCLUIDO = 3
    const val FALHOU = 4

    @Volatile var estado: Int = OCIOSO
        private set

    @Volatile var sigla: String = ""
        private set

    @Volatile var nomeEstado: String = ""
        private set

    /** Frase pronta para ser mostrada e anunciada. */
    @Volatile var descricao: String = ""
        private set

    /** De 0 a 100, ou -1 quando a etapa nao tem medida. */
    @Volatile var percentual: Int = -1
        private set

    @Volatile var cancelado: Boolean = false

    private val ouvintes = CopyOnWriteArrayList<(String, Int) -> Unit>()

    fun inscrever(o: (String, Int) -> Unit) {
        ouvintes.add(o)
    }

    fun descrever(o: (String, Int) -> Unit) {
        ouvintes.remove(o)
    }

    @Synchronized
    fun comecar(estadoAlvo: Estado) {
        sigla = estadoAlvo.sigla
        nomeEstado = estadoAlvo.nome
        cancelado = false
        estado = BAIXANDO
        percentual = -1
        descricao = "${estadoAlvo.nome}: iniciando."
        avisar()
    }

    @Synchronized
    fun etapa(novoEstado: Int, texto: String, pct: Int) {
        estado = novoEstado
        descricao = texto
        percentual = pct
        avisar()
    }

    @Synchronized
    fun terminar(sucesso: Boolean, texto: String) {
        estado = if (sucesso) CONCLUIDO else FALHOU
        descricao = texto
        percentual = if (sucesso) 100 else -1
        avisar()
    }

    @Synchronized
    fun liberar() {
        if (estado == CONCLUIDO || estado == FALHOU) {
            estado = OCIOSO
            descricao = ""
            percentual = -1
        }
    }

    val ocupado: Boolean get() = estado == BAIXANDO || estado == PROCESSANDO

    private fun avisar() {
        val texto = descricao
        val pct = percentual
        for (o in ouvintes) {
            try {
                o(texto, pct)
            } catch (e: Exception) {
                // Uma tela que morreu entre a leitura e a chamada nao derruba as outras.
            }
        }
    }
}
