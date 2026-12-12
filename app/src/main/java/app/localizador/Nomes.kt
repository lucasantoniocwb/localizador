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

import java.text.Normalizer
import java.util.Locale

/**
 * Nome de rua decomposto em tipo de logradouro e nucleo.
 *
 * O tipo fica guardado a parte em vez de ser jogado fora. Descartar o tipo faz
 * "Rua Brasil" e "Avenida Brasil" virarem o mesmo nome, e as duas existem na mesma
 * cidade com tracados diferentes. Guardado, ele serve de desempate.
 */
class NomeRua(val tipo: String, val tokens: List<String>) {
    val vazio: Boolean get() = tokens.isEmpty()
}

/**
 * Normalizacao e comparacao de nomes de rua.
 *
 * A comparacao existe por um motivo so: decidir se o nome de rua que o geocodificador
 * do sistema devolveu, junto com o numero de porta, e a mesma rua que o banco do
 * OpenStreetMap indicou. Um falso positivo aqui anuncia o numero da rua vizinha, que
 * e pior do que nao anunciar numero nenhum. Por isso a regra e conservadora.
 */
object Nomes {

    private val ACENTOS = Regex("\\p{Mn}+")
    private val NAO_ALFANUM = Regex("[^a-z0-9 ]")
    private val ESPACOS = Regex("\\s+")

    /**
     * Tipos de logradouro, cada forma abreviada mapeada para a forma canonica.
     * A remocao e de uma passagem so: em "Rua Vila Nova" tira "rua" e para.
     */
    private val TIPOS: Map<String, String> = mapOf(
        "rua" to "rua", "r" to "rua",
        "avenida" to "avenida", "av" to "avenida", "avn" to "avenida",
        "alameda" to "alameda", "al" to "alameda",
        "travessa" to "travessa", "tv" to "travessa", "trav" to "travessa",
        "praca" to "praca", "pca" to "praca", "pc" to "praca",
        "rodovia" to "rodovia", "rod" to "rodovia",
        "estrada" to "estrada", "estr" to "estrada", "est" to "estrada",
        "largo" to "largo", "lgo" to "largo",
        "servidao" to "servidao",
        "marginal" to "marginal",
        "passagem" to "passagem",
        "ladeira" to "ladeira",
        "viaduto" to "viaduto",
        "elevado" to "elevado",
        "trincheira" to "trincheira",
        "contorno" to "contorno",
        "linha" to "linha",
        "beco" to "beco",
        "trevo" to "trevo",
        "acesso" to "acesso",
        "via" to "via",
        "parque" to "parque",
        "jardim" to "jardim", "jd" to "jardim",
        "conjunto" to "conjunto", "cj" to "conjunto",
        "vila" to "vila",
        "caminho" to "caminho",
        "escadaria" to "escadaria",
        "galeria" to "galeria",
        "quadra" to "quadra"
    )

    /**
     * Abreviacoes comuns em placa e em geocodificador, expandidas antes da comparacao.
     * Sem isso, "Av. Mal. Floriano" nunca casaria com "Avenida Marechal Floriano".
     */
    private val ABREVIACOES: Map<String, String> = mapOf(
        "pres" to "presidente", "prof" to "professor", "profa" to "professora",
        "dr" to "doutor", "dra" to "doutora",
        "sta" to "santa", "sto" to "santo",
        "gen" to "general", "cel" to "coronel", "cap" to "capitao",
        "mal" to "marechal", "brig" to "brigadeiro", "alm" to "almirante",
        "ten" to "tenente", "sgt" to "sargento", "maj" to "major",
        "eng" to "engenheiro", "arq" to "arquiteto",
        "dep" to "deputado", "sen" to "senador", "min" to "ministro",
        "gov" to "governador", "pref" to "prefeito", "ver" to "vereador",
        "des" to "desembargador", "com" to "comendador", "comte" to "comandante",
        "pe" to "padre", "frei" to "frei", "dom" to "dom",
        "vis" to "visconde", "bar" to "barao", "mar" to "marques",
        "cons" to "conselheiro", "exp" to "expedicionario",
        "irm" to "irmao", "sr" to "senhor", "sra" to "senhora",
        "jr" to "junior", "fo" to "filho", "neto" to "neto"
    )

    /** Palavras de ligacao, ignoradas na comparacao. */
    private val LIGACOES = setOf("de", "da", "do", "das", "dos", "e", "d", "a", "o", "as", "os")

    private val cache = object : LinkedHashMap<String, NomeRua>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, NomeRua>?): Boolean =
            size > 4096
    }

    fun analisar(nome: String?): NomeRua? {
        if (nome.isNullOrBlank()) return null
        synchronized(cache) { cache[nome] }?.let { return it }
        val calculado = calcular(nome)
        synchronized(cache) { cache[nome] = calculado }
        return calculado
    }

    private fun calcular(nome: String): NomeRua {
        var s = Normalizer.normalize(nome, Normalizer.Form.NFD)
            .replace(ACENTOS, "")
            .lowercase(Locale.ROOT)
        s = s.replace(NAO_ALFANUM, " ")
        s = s.replace(ESPACOS, " ").trim()
        if (s.isEmpty()) return NomeRua("", emptyList())

        val brutos = s.split(" ")
        var tipo = ""
        var inicio = 0

        // Uma passagem so. Descascar em cadeia deixaria "Rua Vila Nova" como "nova",
        // que confundiria ruas diferentes.
        val primeiro = brutos[0]
        val t = TIPOS[primeiro]
        if (t != null && brutos.size > 1) {
            tipo = t
            inicio = 1
        }

        val tokens = ArrayList<String>(brutos.size - inicio)
        for (i in inicio until brutos.size) {
            val bruto = brutos[i]
            if (bruto.isEmpty()) continue
            val expandido = ABREVIACOES[bruto] ?: bruto
            if (expandido in LIGACOES) continue
            tokens.add(expandido)
        }

        // Se so restaram ligacoes, volta ao nome inteiro para nao ficar sem nada.
        if (tokens.isEmpty()) {
            for (i in inicio until brutos.size) if (brutos[i].isNotEmpty()) tokens.add(brutos[i])
        }
        return NomeRua(tipo, tokens)
    }

    /**
     * Diz se dois nomes designam a mesma rua.
     *
     * Tres regras, nesta ordem:
     *
     * 1. Se os dois trazem tipo de logradouro e os tipos diferem, sao ruas diferentes.
     *    E o que separa "Rua Brasil" de "Avenida Brasil".
     * 2. Se as palavras significativas coincidem, e a mesma rua. E o caso normal,
     *    depois de expandir abreviacoes.
     * 3. Um nome pode estar contido no outro, mas so em palavras inteiras. Se o mais
     *    curto for o comeco do mais longo, bastam duas palavras: e o caso comum de
     *    "Marechal Deodoro" contra "Marechal Deodoro da Fonseca", em que o
     *    geocodificador devolve a forma curta do nome oficial. Se o encaixe for no
     *    meio do nome, exigem-se tres, que e mais raro e mais arriscado.
     *
     *    Uma palavra so nunca basta. A regra antiga aceitava qualquer subcadeia com
     *    cinco letras, e por isso dizia que "Rua Santos" e "Avenida Santos Dumont"
     *    eram a mesma rua, apagando um cruzamento legitimo.
     */
    fun mesmaRua(a: String?, b: String?): Boolean {
        val na = analisar(a) ?: return false
        val nb = analisar(b) ?: return false
        return mesmaRua(na, nb)
    }

    fun mesmaRua(na: NomeRua, nb: NomeRua): Boolean {
        if (na.vazio || nb.vazio) return false
        if (na.tipo.isNotEmpty() && nb.tipo.isNotEmpty() && na.tipo != nb.tipo) return false
        if (na.tokens == nb.tokens) return true

        val curto = if (na.tokens.size <= nb.tokens.size) na.tokens else nb.tokens
        val longo = if (na.tokens.size <= nb.tokens.size) nb.tokens else na.tokens
        if (curto.size < 2) return false
        if (comecaCom(longo, curto)) return true
        if (curto.size < 3) return false
        return contemSequencia(longo, curto)
    }

    private fun comecaCom(longo: List<String>, curto: List<String>): Boolean {
        if (curto.size > longo.size) return false
        for (i in curto.indices) if (longo[i] != curto[i]) return false
        return true
    }

    private fun contemSequencia(longo: List<String>, curto: List<String>): Boolean {
        if (curto.size > longo.size) return false
        val limite = longo.size - curto.size
        for (i in 0..limite) {
            var casa = true
            for (j in curto.indices) {
                if (longo[i + j] != curto[j]) { casa = false; break }
            }
            if (casa) return true
        }
        return false
    }

    /** Chave estavel de um nome, usada para juntar cruzamentos repetidos. */
    fun chave(n: NomeRua): String =
        if (n.tipo.isEmpty()) n.tokens.joinToString(" ")
        else n.tipo + " " + n.tokens.joinToString(" ")
}
