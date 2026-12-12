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

/**
 * Separa o que e rua do que e referencia.
 *
 * Nada e descartado. A distincao existe porque afirmar que voce esta sobre uma
 * plataforma de onibus ou sobre uma rua ainda nao construida seria mentira, e porque
 * uma coisa que nao e rua nao pode formar esquina: parado na Emiliano Perneta, a
 * esquina mais proxima pela geometria crua e com a canaleta do BRT, a 3 metros, que
 * nao e uma esquina para atravessar e escondia a Visconde de Nacar, que e a de
 * verdade.
 *
 * Referencia nunca e anunciada como "voce esta em", so como "a tantos metros de", e
 * aparece na frase junto com todo o resto. Uma estacao-tubo e uma estrutura grande e
 * inconfundivel, e saber que ela esta a 19 metros vale mais que muito nome de rua.
 *
 * A regra e uma lista de exclusao, e nao de inclusao, para que um tipo novo que
 * apareca amanha no OpenStreetMap entre como rua por padrao em vez de sumir calado.
 */
object Vias {

    /**
     * Tipos que nao sao rua. Tres familias:
     *
     * - Transporte coletivo: plataforma, ponto de onibus e a canaleta exclusiva, que
     *   e pista de onibus e nao lugar de pedestre.
     * - Coisas que ainda nao existem ou deixaram de existir: em construcao, proposta,
     *   demolida, abandonada, desativada.
     * - Instalacoes que tem nome mas nao sao logradouro: area de servico de rodovia,
     *   area de descanso, autodromo, area de escape, corredor interno de galeria,
     *   elevador, via de escalada, e o marcador de teste que aparece em alguns dados.
     */
    private val NAO_SAO_RUA: Set<String> = setOf(
        "platform", "bus_stop", "busway", "bus_guideway", "raceway",
        "construction", "proposed", "planned", "razed", "abandoned", "disused",
        "services", "rest_area", "escape", "emergency_bay",
        "corridor", "elevator", "via_ferrata", "ladder", "bridleway",
        "dummy", "no", "traffic_island"
    )

    fun ehRua(tipo: String): Boolean = tipo.lowercase() !in NAO_SAO_RUA

    /**
     * Complemento falado para referencias cujo nome sozinho enganaria. Uma rua em
     * obras se chama "Rua Fulano", e anuncia-la sem ressalva faria voce procurar uma
     * rua que ainda nao esta la.
     */
    fun ressalva(tipo: String): String? = when (tipo.lowercase()) {
        "construction" -> "em obras"
        "proposed", "planned" -> "projetada"
        "razed", "abandoned", "disused" -> "desativada"
        else -> null
    }
}
