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
 * Leitor do formato de arame do protocol buffers.
 *
 * Escrito a mao, em vez de gerado por biblioteca, por dois motivos. O primeiro e que
 * o formato de arame tem quatro tipos e nada mais: numero de tamanho variavel, bloco
 * de 64 bits, bloco de 32 bits e sequencia de bytes com tamanho na frente. O que o
 * arquivo do OpenStreetMap usa cabe nas duzentas linhas abaixo. O segundo e que a
 * alternativa exigiria a biblioteca em tempo de execucao mais o gerador de codigo em
 * tempo de compilacao, com o compilador nativo baixado durante a construcao. Isso e
 * mais coisa para dar errado do que o que se economiza, e o bloco de dependencias
 * continua vazio.
 *
 * O leitor trabalha sobre um vetor de bytes ja na memoria, sem alocar objeto por
 * campo. Os campos repetidos e empacotados sao percorridos por indice, devolvendo
 * numeros primitivos, porque um bloco denso do OpenStreetMap tem milhoes de valores
 * e empacota-los em objetos estouraria a memoria do aparelho.
 */
class Proto(private val buf: ByteArray, var pos: Int, private val fim: Int) {

    constructor(buf: ByteArray) : this(buf, 0, buf.size)

    companion object {
        const val VARINT = 0
        const val BITS64 = 1
        const val BLOCO = 2
        const val BITS32 = 5
    }

    var campo: Int = 0
        private set
    var tipo: Int = 0
        private set

    fun temMais(): Boolean = pos < fim

    /** Le a etiqueta do proximo campo. Devolve false no fim da regiao. */
    fun proximo(): Boolean {
        if (pos >= fim) return false
        val etiqueta = varint32()
        campo = etiqueta ushr 3
        tipo = etiqueta and 7
        return true
    }

    fun varint64(): Long {
        var resultado = 0L
        var deslocamento = 0
        while (true) {
            if (pos >= fim) throw PbfCorrompido("numero variavel truncado")
            val b = buf[pos++].toInt()
            resultado = resultado or ((b and 0x7F).toLong() shl deslocamento)
            if (b and 0x80 == 0) return resultado
            deslocamento += 7
            if (deslocamento > 63) throw PbfCorrompido("numero variavel longo demais")
        }
    }

    fun varint32(): Int = varint64().toInt()

    /** Inteiro com sinal em codificacao ziguezague. */
    fun sint64(): Long {
        val v = varint64()
        return (v ushr 1) xor -(v and 1L)
    }

    fun fixo32(): Int {
        if (pos + 4 > fim) throw PbfCorrompido("bloco de 32 bits truncado")
        val v = (buf[pos].toInt() and 0xFF) or
                ((buf[pos + 1].toInt() and 0xFF) shl 8) or
                ((buf[pos + 2].toInt() and 0xFF) shl 16) or
                ((buf[pos + 3].toInt() and 0xFF) shl 24)
        pos += 4
        return v
    }

    fun fixo64(): Long {
        val baixo = fixo32().toLong() and 0xFFFFFFFFL
        val alto = fixo32().toLong() and 0xFFFFFFFFL
        return (alto shl 32) or baixo
    }

    /** Tamanho da proxima sequencia de bytes, deixando a posicao no inicio dela. */
    fun tamanhoBloco(): Int {
        val n = varint32()
        if (n < 0 || pos + n > fim) throw PbfCorrompido("bloco truncado")
        return n
    }

    fun bytes(): ByteArray {
        val n = tamanhoBloco()
        val saida = ByteArray(n)
        System.arraycopy(buf, pos, saida, 0, n)
        pos += n
        return saida
    }

    fun texto(): String {
        val n = tamanhoBloco()
        val s = String(buf, pos, n, Charsets.UTF_8)
        pos += n
        return s
    }

    /**
     * Sub-leitor sobre uma regiao qualquer do mesmo vetor. Serve para percorrer em
     * paralelo tres listas empacotadas que estao em campos separados da mensagem.
     */
    fun emRegiao(inicio: Int, termino: Int): Proto = Proto(buf, inicio, termino)

    /** Sub-leitor sobre a proxima sequencia de bytes, sem copiar nada. */
    fun sub(): Proto {
        val n = tamanhoBloco()
        val s = Proto(buf, pos, pos + n)
        pos += n
        return s
    }

    /** Descarta o campo corrente, qualquer que seja o tipo. */
    fun pular() {
        when (tipo) {
            VARINT -> varint64()
            BITS64 -> pos += 8
            BLOCO -> { val n = tamanhoBloco(); pos += n }
            BITS32 -> pos += 4
            else -> throw PbfCorrompido("tipo de campo desconhecido: $tipo")
        }
        if (pos > fim) throw PbfCorrompido("campo truncado")
    }

    // ------------------------------------------------------------ empacotados

    /**
     * Percorre um campo repetido e empacotado de numeros variaveis, entregando cada
     * valor a funcao recebida. Nao aloca nada.
     */
    inline fun cadaVarint(acao: (Long) -> Unit) {
        val n = tamanhoBloco()
        val alvo = pos + n
        while (pos < alvo) acao(varint64())
    }

    /** O mesmo, para valores em codificacao ziguezague. */
    inline fun cadaSint(acao: (Long) -> Unit) {
        val n = tamanhoBloco()
        val alvo = pos + n
        while (pos < alvo) acao(sint64())
    }

    /** Conta quantos valores ha num campo empacotado, sem consumi-lo. */
    fun contarVarints(): Int {
        val marca = pos
        val n = tamanhoBloco()
        val inicio = pos
        var total = 0
        while (pos < inicio + n) {
            if (buf[pos++].toInt() and 0x80 == 0) total++
        }
        pos = marca
        return total
    }
}

class PbfCorrompido(msg: String) : Exception(msg)
