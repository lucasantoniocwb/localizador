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
 * Catalogo das unidades federativas e dos extratos correspondentes.
 *
 * Os extratos por estado sao publicados diariamente pelo servidor de extratos da
 * OpenStreetMap France, a partir dos dados do OpenStreetMap. Nao ha soma de
 * conferencia publicada ao lado dos arquivos, entao a integridade e checada de duas
 * outras formas: o tamanho recebido tem de bater com o tamanho anunciado, e o indice
 * de blocos e percorrido antes de qualquer trabalho pesado, o que derruba na hora um
 * arquivo truncado ou corrompido.
 *
 * A escolha desta fonte, e nao da Geofabrik, tem um motivo pratico: a Geofabrik nao
 * subdivide o Brasil por estado, so por regiao. Baixar o Parana pela Geofabrik
 * significaria baixar a regiao Sul inteira, com Santa Catarina e Rio Grande do Sul
 * junto, mais de quatrocentos megabytes em vez de cento e sessenta.
 */
class Estado(
    val sigla: String,
    val nome: String,
    private val regiao: String,
    private val atalho: String
) {

    val url: String get() = "$BASE/$regiao/$atalho-latest.osm.pbf"

    companion object {
        private const val BASE = "https://download.openstreetmap.fr/extracts/south-america/brazil"
    }
}

object Estados {

    private const val CO = "central-west"
    private const val N = "north"
    private const val NE = "northeast"
    private const val S = "south"
    private const val SE = "southeast"

    val TODOS: List<Estado> = listOf(
        Estado("AC", "Acre", N, "acre"),
        Estado("AL", "Alagoas", NE, "alagoas"),
        Estado("AP", "Amapá", N, "amapa"),
        Estado("AM", "Amazonas", N, "amazonas"),
        Estado("BA", "Bahia", NE, "bahia"),
        Estado("CE", "Ceará", NE, "ceara"),
        Estado("DF", "Distrito Federal", CO, "distrito-federal"),
        Estado("ES", "Espírito Santo", SE, "espirito-santo"),
        Estado("GO", "Goiás", CO, "goias"),
        Estado("MA", "Maranhão", NE, "maranhao"),
        Estado("MT", "Mato Grosso", CO, "mato-grosso"),
        Estado("MS", "Mato Grosso do Sul", CO, "mato-grosso-do-sul"),
        Estado("MG", "Minas Gerais", SE, "minas-gerais"),
        Estado("PA", "Pará", N, "para"),
        Estado("PB", "Paraíba", NE, "paraiba"),
        Estado("PR", "Paraná", S, "parana"),
        Estado("PE", "Pernambuco", NE, "pernambuco"),
        Estado("PI", "Piauí", NE, "piaui"),
        Estado("RJ", "Rio de Janeiro", SE, "rio-de-janeiro"),
        Estado("RN", "Rio Grande do Norte", NE, "rio-grande-do-norte"),
        Estado("RS", "Rio Grande do Sul", S, "rio-grande-do-sul"),
        Estado("RO", "Rondônia", N, "rondonia"),
        Estado("RR", "Roraima", N, "roraima"),
        Estado("SC", "Santa Catarina", S, "santa-catarina"),
        Estado("SP", "São Paulo", SE, "sao-paulo"),
        Estado("SE", "Sergipe", NE, "sergipe"),
        Estado("TO", "Tocantins", N, "tocantins")
    )

    fun porSigla(sigla: String): Estado? = TODOS.firstOrNull { it.sigla == sigla }
}
