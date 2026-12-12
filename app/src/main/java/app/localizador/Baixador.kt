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

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

class ErroRede(msg: String) : Exception(msg)

/**
 * Download do extrato, com retomada.
 *
 * Um extrato estadual tem entre algumas dezenas e algumas centenas de megabytes.
 * Perder isso a noventa por cento porque o sinal caiu seria inaceitavel, entao o
 * arquivo vai crescendo num arquivo parcial e, quando a conexao volta, o pedido
 * recomeca do byte em que parou.
 *
 * A fonte nao publica soma de conferencia ao lado dos arquivos, entao a integridade e
 * verificada de duas outras formas. Aqui, comparando o tamanho recebido com o tamanho
 * anunciado pelo servidor. E, logo depois, na indexacao do arquivo, que percorre os
 * cabecalhos de todos os blocos antes de qualquer trabalho pesado: um arquivo
 * truncado ou embaralhado nao passa desse ponto, e o usuario descobre em segundos em
 * vez de descobrir depois de vinte minutos de processamento.
 */
object Baixador {

    private const val AGENTE = "Localizador/2.0 (aplicativo pessoal)"

    /**
     * Baixa o extrato para o arquivo indicado. Se ja existir um arquivo parcial,
     * continua de onde parou. Devolve o arquivo final.
     */
    fun baixar(
        estado: Estado,
        destino: File,
        cancelado: () -> Boolean,
        aoProgredir: (Long, Long) -> Unit
    ): File {
        val parcial = File(destino.parentFile, destino.name + ".parcial")
        var jaTem = if (parcial.exists()) parcial.length() else 0L

        var tentativa = 0
        while (true) {
            if (cancelado()) throw InterruptedException()
            try {
                jaTem = if (parcial.exists()) parcial.length() else 0L
                val completo = umaTentativa(estado.url, parcial, jaTem, cancelado, aoProgredir)
                if (completo) break
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Exception) {
                tentativa++
                if (tentativa >= 6) throw ErroRede(
                    "Não consegui baixar o mapa. Verifique a conexão e tente de novo."
                )
                dormir(minOf(30_000L, 3_000L * tentativa))
            }
        }

        if (destino.exists()) destino.delete()
        if (!parcial.renameTo(destino)) throw ErroRede("Não consegui gravar o arquivo baixado.")
        return destino
    }

    /** Devolve true quando o arquivo chegou inteiro. */
    private fun umaTentativa(
        url: String, parcial: File, jaTem: Long,
        cancelado: () -> Boolean, aoProgredir: (Long, Long) -> Unit
    ): Boolean {
        val con = URL(url).openConnection() as HttpURLConnection
        try {
            con.connectTimeout = 30_000
            con.readTimeout = 60_000
            con.setRequestProperty("User-Agent", AGENTE)
            con.setRequestProperty("Accept-Encoding", "identity")
            if (jaTem > 0) con.setRequestProperty("Range", "bytes=$jaTem-")

            val codigo = con.responseCode
            val continuando = codigo == 206
            if (codigo != 200 && codigo != 206) {
                if (codigo == 416) {
                    // O servidor diz que ja temos tudo.
                    return true
                }
                throw ErroRede("Resposta $codigo do servidor de mapas")
            }
            // Se pedimos continuacao e o servidor mandou o arquivo do zero, recomecamos.
            val posicao = if (continuando) jaTem else 0L
            val tamanhoCorpo = con.contentLengthLong
            val total = if (tamanhoCorpo > 0) posicao + tamanhoCorpo else -1L

            FileOutputStream(parcial, continuando).use { saida ->
                con.inputStream.use { entrada ->
                    copiar(entrada, saida, posicao, total, cancelado, aoProgredir)
                }
            }
            val agora = parcial.length()
            return total <= 0 || agora >= total
        } finally {
            con.disconnect()
        }
    }

    private fun copiar(
        entrada: InputStream, saida: FileOutputStream,
        inicio: Long, total: Long,
        cancelado: () -> Boolean, aoProgredir: (Long, Long) -> Unit
    ) {
        val buf = ByteArray(64 * 1024)
        var feito = inicio
        var ultimoAviso = 0L
        while (true) {
            if (cancelado()) throw InterruptedException()
            val n = entrada.read(buf)
            if (n < 0) break
            saida.write(buf, 0, n)
            feito += n
            if (feito - ultimoAviso > 2 * 1024 * 1024) {
                ultimoAviso = feito
                aoProgredir(feito, total)
            }
        }
        aoProgredir(feito, total)
    }

    private fun dormir(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        }
    }
}
