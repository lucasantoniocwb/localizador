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

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.util.zip.Inflater

/**
 * Leitura do extrato do OpenStreetMap no formato .osm.pbf.
 *
 * O arquivo e uma sequencia de blocos independentes. Cada bloco vem precedido de um
 * cabecalho curto que diz o tipo e o tamanho, e o conteudo esta comprimido com o
 * mesmo algoritmo do zip, que a plataforma ja traz. Dentro do bloco descomprimido ha
 * um lote de alguns milhares de pontos ou de vias.
 *
 * Duas caracteristicas do arquivo governam toda a estrategia. A primeira e que os
 * pontos vem antes das vias, e as vias so citam os pontos por identificador, sem
 * repetir a coordenada. A segunda e que o extrato de um estado tem dezenas de milhoes
 * de pontos, e guardar todos na memoria e impossivel num telefone. Por isso a
 * montagem le o arquivo em duas etapas: primeiro descobre de quais pontos as ruas
 * precisam, depois volta e pega so esses.
 *
 * O indice montado aqui torna a segunda etapa barata: como ele guarda a posicao de
 * cada bloco, a etapa dos pontos descomprime apenas os blocos de ponto, e a etapa das
 * vias apenas os de via.
 */
object Pbf {

    const val RECURSO_ORDENADO = "Sort.Type_then_ID"

    /** Posicao e tamanho da parte comprimida de um bloco. */
    class Bloco(val posicao: Long, val tamanho: Int)

    /**
     * O cabecalho de um extrato real muitas vezes nao traz caixa envolvente nem
     * declara a ordenacao por tipo. Os extratos por estado publicados pela
     * OpenStreetMap France, por exemplo, nao trazem nem uma coisa nem outra. Por
     * isso nada aqui e obrigatorio: a caixa e calculada a partir das coordenadas
     * lidas, e a ordenacao e verificada em vez de acreditada.
     */
    class Cabecalho(
        val temCaixa: Boolean,
        val minLatE7: Int, val minLonE7: Int,
        val maxLatE7: Int, val maxLonE7: Int,
        val ordenado: Boolean
    )

    class Indice(val blocos: List<Bloco>, val cabecalho: Cabecalho)

    /**
     * Recebe cada via nomeada, com o valor da etiqueta highway. O vetor de pontos e
     * reaproveitado entre chamadas.
     */
    interface AoLerVia {
        fun via(id: Long, nome: String, tipo: String, pontos: LongArray, quantos: Int)
    }

    /** Recebe cada ponto. Coordenadas em unidades de 1e-7 grau. */
    interface AoLerNo {
        fun no(id: Long, latE7: Int, lonE7: Int)
    }

    // ------------------------------------------------------------------ indice

    /**
     * Percorre o arquivo lendo somente os cabecalhos, pulando o conteudo comprimido.
     * E rapido porque nao descomprime nada, e deixa pronto o mapa de posicoes.
     */
    fun indexar(arquivo: File, cancelado: () -> Boolean): Indice {
        val blocos = ArrayList<Bloco>(4096)
        var cabecalho: Cabecalho? = null
        DataInputStream(BufferedInputStream(FileInputStream(arquivo), 1 shl 16)).use { entrada ->
            var posicao = 0L
            while (true) {
                if (cancelado()) throw InterruptedException()
                val tamCabecalho = try {
                    entrada.readInt()
                } catch (e: java.io.EOFException) {
                    break
                }
                if (tamCabecalho <= 0 || tamCabecalho > 64 * 1024) {
                    throw PbfCorrompido("cabecalho de bloco com tamanho invalido")
                }
                posicao += 4
                val cab = ByteArray(tamCabecalho)
                entrada.readFully(cab)
                posicao += tamCabecalho

                var tipo = ""
                var tamanhoDados = 0
                val p = Proto(cab)
                while (p.proximo()) {
                    when (p.campo) {
                        1 -> tipo = p.texto()
                        3 -> tamanhoDados = p.varint32()
                        else -> p.pular()
                    }
                }
                if (tamanhoDados <= 0) throw PbfCorrompido("bloco sem dados")

                if (tipo == "OSMHeader") {
                    val cru = ByteArray(tamanhoDados)
                    entrada.readFully(cru)
                    cabecalho = lerCabecalho(descomprimir(cru))
                } else if (tipo == "OSMData") {
                    blocos.add(Bloco(posicao, tamanhoDados))
                    pularExato(entrada, tamanhoDados.toLong())
                } else {
                    pularExato(entrada, tamanhoDados.toLong())
                }
                posicao += tamanhoDados
            }
        }
        val c = cabecalho ?: throw PbfCorrompido("arquivo sem cabecalho")
        if (blocos.isEmpty()) throw PbfCorrompido("arquivo sem dados")
        return Indice(blocos, c)
    }

    private fun pularExato(entrada: DataInputStream, quantos: Long) {
        var restam = quantos
        while (restam > 0) {
            val pulou = entrada.skip(restam)
            if (pulou <= 0) {
                // skip pode devolver zero legitimamente; garante progresso lendo.
                if (entrada.read() < 0) throw PbfCorrompido("arquivo truncado")
                restam--
            } else {
                restam -= pulou
            }
        }
    }

    private fun lerCabecalho(bloco: ByteArray): Cabecalho {
        var minLat = -900_000_000L; var maxLat = 900_000_000L
        var minLon = -1_800_000_000L; var maxLon = 1_800_000_000L
        var temCaixa = false
        var ordenado = false
        val p = Proto(bloco)
        while (p.proximo()) {
            when (p.campo) {
                1 -> {
                    val b = p.sub()
                    var esq = 0L; var dir = 0L; var topo = 0L; var base = 0L
                    while (b.proximo()) {
                        when (b.campo) {
                            1 -> esq = b.sint64()
                            2 -> dir = b.sint64()
                            3 -> topo = b.sint64()
                            4 -> base = b.sint64()
                            else -> b.pular()
                        }
                    }
                    // Vem em nanogaus; a escala interna e de 1e-7 grau.
                    minLon = esq / 100; maxLon = dir / 100
                    maxLat = topo / 100; minLat = base / 100
                    temCaixa = true
                }
                4, 5 -> { if (p.texto() == RECURSO_ORDENADO) ordenado = true }
                else -> p.pular()
            }
        }
        return Cabecalho(
            temCaixa, minLat.toInt(), minLon.toInt(), maxLat.toInt(), maxLon.toInt(), ordenado
        )
    }

    // ------------------------------------------------------------------ blocos

    fun abrir(arquivo: File): RandomAccessFile = RandomAccessFile(arquivo, "r")

    fun lerBloco(raf: RandomAccessFile, bloco: Bloco): ByteArray {
        raf.seek(bloco.posicao)
        val cru = ByteArray(bloco.tamanho)
        raf.readFully(cru)
        return descomprimir(cru)
    }

    private fun descomprimir(cru: ByteArray): ByteArray {
        var tamanhoFinal = 0
        var dados: ByteArray? = null
        var comprimido: ByteArray? = null
        val p = Proto(cru)
        while (p.proximo()) {
            when (p.campo) {
                1 -> dados = p.bytes()
                2 -> tamanhoFinal = p.varint32()
                3 -> comprimido = p.bytes()
                4, 5, 6, 7 -> throw PbfCorrompido(
                    "o arquivo usa uma compressao que este aplicativo nao le"
                )
                else -> p.pular()
            }
        }
        if (dados != null) return dados
        val z = comprimido ?: throw PbfCorrompido("bloco vazio")
        if (tamanhoFinal <= 0 || tamanhoFinal > 128 * 1024 * 1024) {
            throw PbfCorrompido("bloco com tamanho declarado invalido")
        }
        val saida = ByteArray(tamanhoFinal)
        val inf = Inflater()
        try {
            inf.setInput(z)
            var escrito = 0
            while (escrito < tamanhoFinal) {
                val n = inf.inflate(saida, escrito, tamanhoFinal - escrito)
                if (n == 0) {
                    if (inf.finished() || inf.needsInput() || inf.needsDictionary()) break
                }
                escrito += n
            }
            if (escrito != tamanhoFinal) throw PbfCorrompido("bloco descomprimido incompleto")
        } finally {
            inf.end()
        }
        return saida
    }

    // ------------------------------------------------------------ classificacao

    class Conteudo(val temNos: Boolean, val temVias: Boolean)

    /** Diz, sem decodificar o conteudo inteiro, se o bloco traz pontos ou vias. */
    fun classificar(bloco: ByteArray): Conteudo {
        var nos = false
        var vias = false
        val p = Proto(bloco)
        while (p.proximo()) {
            if (p.campo == 2) {
                val g = p.sub()
                while (g.proximo()) {
                    when (g.campo) {
                        1, 2 -> { nos = true; g.pular() }
                        3 -> { vias = true; g.pular() }
                        else -> g.pular()
                    }
                }
            } else {
                p.pular()
            }
        }
        return Conteudo(nos, vias)
    }

    // ------------------------------------------------------------------ vias

    private class Tabela(val buf: ByteArray) {
        var quantas = 0
        var deslocamento = IntArray(4096)
        var tamanho = IntArray(4096)

        fun adicionar(off: Int, len: Int) {
            if (quantas == deslocamento.size) {
                deslocamento = deslocamento.copyOf(quantas * 2)
                tamanho = tamanho.copyOf(quantas * 2)
            }
            deslocamento[quantas] = off
            tamanho[quantas] = len
            quantas++
        }

        fun igual(indice: Int, alvo: ByteArray): Boolean {
            if (indice < 0 || indice >= quantas) return false
            if (tamanho[indice] != alvo.size) return false
            val off = deslocamento[indice]
            for (i in alvo.indices) if (buf[off + i] != alvo[i]) return false
            return true
        }

        fun procurar(alvo: ByteArray): Int {
            for (i in 0 until quantas) if (igual(i, alvo)) return i
            return -1
        }

        fun texto(indice: Int): String =
            String(buf, deslocamento[indice], tamanho[indice], Charsets.UTF_8)
    }

    private val CHAVE_NOME = "name".toByteArray(Charsets.UTF_8)
    private val CHAVE_VIA = "highway".toByteArray(Charsets.UTF_8)

    /**
     * Le as vias com nome e com etiqueta de via de circulacao.
     *
     * Nada e descartado por tipo: tudo o que tem nome e etiqueta de via entra. O
     * valor da etiqueta vai junto para que a montagem possa separar o que e rua do
     * que e referencia. Uma plataforma de tubo nao e uma rua, mas tambem nao pode
     * sumir: ela e um dos melhores pontos de orientacao que existem na cidade.
     *
     * A tabela de textos do bloco nao e decodificada inteira. Sao procurados apenas
     * os indices de "name" e de "highway", comparando bytes, e so o nome das vias
     * aproveitadas vira texto. Num bloco com trinta mil textos isso e a diferenca
     * entre alocar trinta mil objetos e alocar algumas centenas.
     */
    fun lerVias(bloco: ByteArray, aoLer: AoLerVia) {
        val tabela = Tabela(bloco)
        val p = Proto(bloco)
        while (p.proximo()) {
            if (p.campo == 1) {
                val t = p.sub()
                while (t.proximo()) {
                    if (t.campo == 1) {
                        val n = t.tamanhoBloco()
                        tabela.adicionar(t.pos, n)
                        t.pos += n
                    } else {
                        t.pular()
                    }
                }
                break
            } else {
                p.pular()
            }
        }
        val iNome = tabela.procurar(CHAVE_NOME)
        val iVia = tabela.procurar(CHAVE_VIA)
        if (iNome < 0 || iVia < 0) return

        var chaves = IntArray(64)
        var valores = IntArray(64)
        var pontos = LongArray(512)

        val q = Proto(bloco)
        while (q.proximo()) {
            if (q.campo != 2) { q.pular(); continue }
            val grupo = q.sub()
            while (grupo.proximo()) {
                if (grupo.campo != 3) { grupo.pular(); continue }
                val via = grupo.sub()

                var id = 0L
                var nChaves = 0
                var nValores = 0
                var nPontos = 0
                var anterior = 0L

                while (via.proximo()) {
                    when (via.campo) {
                        1 -> id = via.varint64()
                        2 -> {
                            nChaves = 0
                            val total = via.contarVarints()
                            if (chaves.size < total) chaves = IntArray(total)
                            via.cadaVarint { v -> chaves[nChaves++] = v.toInt() }
                        }
                        3 -> {
                            nValores = 0
                            val total = via.contarVarints()
                            if (valores.size < total) valores = IntArray(total)
                            via.cadaVarint { v -> valores[nValores++] = v.toInt() }
                        }
                        8 -> {
                            nPontos = 0
                            anterior = 0L
                            val total = via.contarVarints()
                            if (pontos.size < total) pontos = LongArray(total)
                            via.cadaSint { d ->
                                anterior += d
                                pontos[nPontos++] = anterior
                            }
                        }
                        else -> via.pular()
                    }
                }

                if (nPontos < 2) continue
                val quantos = if (nChaves < nValores) nChaves else nValores
                var indiceTipo = -1
                var indiceNome = -1
                for (i in 0 until quantos) {
                    val c = chaves[i]
                    if (c == iVia) indiceTipo = valores[i]
                    else if (c == iNome) indiceNome = valores[i]
                }
                if (indiceTipo < 0 || indiceNome < 0) continue
                val nome = tabela.texto(indiceNome).trim()
                if (nome.isEmpty()) continue
                aoLer.via(id, nome, tabela.texto(indiceTipo), pontos, nPontos)
            }
        }
    }

    // ------------------------------------------------------------------ pontos

    /**
     * Le os pontos do bloco. Trata a forma densa, que e a usada nos extratos, e a
     * forma avulsa, que aparece em arquivos gerados por outras ferramentas.
     */
    fun lerNos(bloco: ByteArray, aoLer: AoLerNo) {
        var granularidade = 100L
        var desvioLat = 0L
        var desvioLon = 0L

        var p = Proto(bloco)
        while (p.proximo()) {
            when (p.campo) {
                17 -> granularidade = p.varint64()
                19 -> desvioLat = p.varint64()
                20 -> desvioLon = p.varint64()
                else -> p.pular()
            }
        }
        if (granularidade <= 0L) granularidade = 100L

        p = Proto(bloco)
        while (p.proximo()) {
            if (p.campo != 2) { p.pular(); continue }
            val grupo = p.sub()
            while (grupo.proximo()) {
                when (grupo.campo) {
                    1 -> lerNoAvulso(grupo.sub(), granularidade, desvioLat, desvioLon, aoLer)
                    2 -> lerNosDensos(grupo.sub(), granularidade, desvioLat, desvioLon, aoLer)
                    else -> grupo.pular()
                }
            }
        }
    }

    private fun coordenada(bruto: Long, granularidade: Long, desvio: Long): Int =
        ((desvio + granularidade * bruto) / 100L).toInt()

    private fun lerNoAvulso(
        no: Proto, granularidade: Long, desvioLat: Long, desvioLon: Long, aoLer: AoLerNo
    ) {
        var id = 0L
        var lat = 0L
        var lon = 0L
        while (no.proximo()) {
            when (no.campo) {
                1 -> id = no.sint64()
                8 -> lat = no.sint64()
                9 -> lon = no.sint64()
                else -> no.pular()
            }
        }
        aoLer.no(
            id,
            coordenada(lat, granularidade, desvioLat),
            coordenada(lon, granularidade, desvioLon)
        )
    }

    /**
     * Na forma densa, identificadores, latitudes e longitudes vem em tres listas
     * separadas, cada uma guardando a diferenca para o valor anterior. As tres tem o
     * mesmo comprimento e sao percorridas em paralelo por tres leitores.
     */
    private fun lerNosDensos(
        densos: Proto, granularidade: Long, desvioLat: Long, desvioLon: Long, aoLer: AoLerNo
    ) {
        var posId = -1; var fimId = -1
        var posLat = -1; var fimLat = -1
        var posLon = -1; var fimLon = -1

        while (densos.proximo()) {
            when (densos.campo) {
                1 -> { val n = densos.tamanhoBloco(); posId = densos.pos; fimId = posId + n; densos.pos += n }
                8 -> { val n = densos.tamanhoBloco(); posLat = densos.pos; fimLat = posLat + n; densos.pos += n }
                9 -> { val n = densos.tamanhoBloco(); posLon = densos.pos; fimLon = posLon + n; densos.pos += n }
                else -> densos.pular()
            }
        }
        if (posId < 0 || posLat < 0 || posLon < 0) return

        val leitorId = densos.emRegiao(posId, fimId)
        val leitorLat = densos.emRegiao(posLat, fimLat)
        val leitorLon = densos.emRegiao(posLon, fimLon)

        var id = 0L
        var lat = 0L
        var lon = 0L
        while (leitorId.temMais() && leitorLat.temMais() && leitorLon.temMais()) {
            id += leitorId.sint64()
            lat += leitorLat.sint64()
            lon += leitorLon.sint64()
            aoLer.no(
                id,
                coordenada(lat, granularidade, desvioLat),
                coordenada(lon, granularidade, desvioLon)
            )
        }
    }
}
