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

import android.location.Location
import android.location.LocationManager
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Estado do rastreamento continuo de posicao.
 *
 * O receptor de satelite fica ligado enquanto o aplicativo estiver rastreando, e nao
 * apenas durante os segundos que se seguem a um toque no botao. O motivo e o tempo
 * de partida: um receptor frio precisa achar satelites e baixar dados de orbita antes
 * do primeiro calculo, e isso sozinho custa de dez a trinta segundos. Um receptor que
 * ja esta rastreando entrega a proxima medicao em cerca de um segundo.
 *
 * Isto aqui nao guarda posicao para ser reaproveitada. Guarda apenas o suficiente
 * para dizer se o rastreamento esta vivo e quao boa esta a recepcao. A regra de que
 * so vale medicao posterior ao toque no botao continua absoluta, e quem a aplica e o
 * Localizador.
 */
object Rastreio {

    /** Provedores cuja precisao declarada e confiavel. */
    fun confiavel(loc: Location): Boolean {
        val p = loc.provider ?: return false
        return p == LocationManager.GPS_PROVIDER || p == LocationManager.FUSED_PROVIDER
    }

    @Volatile
    var ativo: Boolean = false
        internal set

    /** Precisao da ultima medicao recebida, em metros, ou -1 se ainda nao houve. */
    @Volatile
    var ultimaPrecisao: Float = -1f
        private set

    /** Instante da ultima medicao, no relogio monotonico. */
    @Volatile
    var instanteUltima: Long = 0L
        private set

    @Volatile
    var ultimoConfiavel: Boolean = false
        private set

    private val ouvintes = CopyOnWriteArrayList<(Location) -> Unit>()

    fun inscrever(o: (Location) -> Unit) {
        ouvintes.add(o)
    }

    fun descrever(o: (Location) -> Unit) {
        ouvintes.remove(o)
    }

    /** Chamado pelo servico a cada medicao entregue pelo sistema. */
    internal fun receber(loc: Location) {
        if (loc.hasAccuracy()) ultimaPrecisao = loc.accuracy
        instanteUltima = loc.elapsedRealtimeNanos
        ultimoConfiavel = confiavel(loc)
        for (o in ouvintes) {
            try {
                o(loc)
            } catch (e: Exception) {
                // Um ouvinte que falha nao pode derrubar os outros.
            }
        }
    }

    /** Frase curta sobre o estado da recepcao, para a tela principal. */
    fun descricao(): String {
        if (!ativo) return "Rastreamento desligado."
        val p = ultimaPrecisao
        if (p < 0f) return "Rastreamento ligado, procurando satélites."
        val fonte = if (ultimoConfiavel) "satélite" else "rede"
        return "Rastreamento ligado, precisão de ${Math.round(p)} metros por $fonte."
    }
}
