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

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile

class ErroMontagem(msg: String) : Exception(msg)

/**
 * Sinal interno: o arquivo nao esta ordenado por tipo, ao contrario do que o
 * percurso rapido supoe. Nao e erro do usuario; provoca uma segunda tentativa pelo
 * caminho lento, que le tudo do inicio ao fim.
 */
private class ForaDeOrdem : Exception()

/** Caixa envolvente calculada a partir das coordenadas efetivamente usadas. */
private class Caixa {
    var minLat = Int.MAX_VALUE
    var minLon = Int.MAX_VALUE
    var maxLat = Int.MIN_VALUE
    var maxLon = Int.MIN_VALUE
    val vazia: Boolean get() = minLat > maxLat

    fun incluir(lat: Int, lon: Int) {
        if (lat < minLat) minLat = lat
        if (lat > maxLat) maxLat = lat
        if (lon < minLon) minLon = lon
        if (lon > maxLon) maxLon = lon
    }
}

/**
 * Monta o banco local de um estado a partir do extrato do OpenStreetMap.
 *
 * O problema central e que as vias citam pontos por identificador e os pontos vem
 * antes delas no arquivo. Guardar todos os pontos de um estado na memoria e
 * impossivel, e guardar todos em disco desperdicaria centenas de megabytes com
 * pontos que nenhuma rua usa. A saida e inverter a ordem: primeiro descobrir de
 * quais pontos as ruas precisam, depois voltar e pegar so esses.
 *
 * Sao tres passagens:
 *
 * 1. As vias. Percorre os blocos de tras para frente, porque no extrato as vias
 *    ficam depois dos pontos: assim que aparece um bloco de pontos, sabemos que
 *    todas as vias ja foram vistas e que tudo o que veio antes e ponto. Cada via
 *    com nome vai para um arquivo de trabalho, e os identificadores dos pontos
 *    citados sao acumulados.
 * 2. Os pontos. Com a lista de identificados necessarios ordenada, percorre apenas
 *    os blocos de pontos e guarda a coordenada dos que interessam. Como as duas
 *    sequencias estao em ordem crescente, a busca e um ponteiro que so avanca.
 * 3. A gravacao. Rele o arquivo de trabalho, resolve cada ponto e grava os trechos
 *    de rua. De quebra, anota o par ponto e nome, que na etapa seguinte revela os
 *    cruzamentos: um ponto usado por dois nomes diferentes e uma esquina.
 *
 * O consumo de memoria depende do numero de pontos usados por ruas, nao do tamanho
 * do estado, e fica na casa de algumas dezenas de megabytes.
 */
class Montador(private val contexto: Context, private val banco: Banco) {

    private companion object {
        const val SEM_COORD = Int.MIN_VALUE
        const val LOTE = 100_000
        const val ESPACO_MINIMO = 1_500L * 1024 * 1024
    }

    private fun cancelado(): Boolean = Progresso.cancelado

    private fun conferir() {
        if (Progresso.cancelado) throw InterruptedException()
    }

    // ------------------------------------------------------------------ entrada

    fun montar(estado: Estado) {
        val trabalho = banco.diretorioTrabalho()
        val pbf = File(trabalho, "${estado.sigla}.osm.pbf")
        val arquivoVias = File(trabalho, "vias.bin")
        val arquivoPares = File(trabalho, "pares.bin")
        val temporario = banco.arquivoTemporario(estado.sigla)

        if (trabalho.usableSpace < ESPACO_MINIMO) {
            throw ErroMontagem(
                "Não há espaço livre suficiente. A montagem de um estado precisa de " +
                        "cerca de um gigabyte e meio durante o processo."
            )
        }

        try {
            arquivoVias.delete()
            arquivoPares.delete()
            temporario.delete()

            baixar(estado, pbf)
            processar(estado, pbf, arquivoVias, arquivoPares, temporario)

            // A troca so acontece com o banco novo inteiro e fechado. Ate aqui, o
            // banco antigo do estado continua no lugar e funcionando.
            banco.soltar(estado.sigla)
            val definitivo = banco.arquivoDe(estado.sigla)
            if (!temporario.renameTo(definitivo)) {
                throw ErroMontagem("Não consegui instalar o mapa montado.")
            }
        } catch (e: Exception) {
            temporario.delete()
            throw e
        } finally {
            arquivoVias.delete()
            arquivoPares.delete()
            pbf.delete()
        }
    }

    private fun baixar(estado: Estado, pbf: File) {
        if (pbf.exists() && pbf.length() > 0) return
        Baixador.baixar(estado, pbf, ::cancelado) { feito, total ->
            val mb = feito / (1024 * 1024)
            if (total > 0) {
                val pct = ((feito * 100) / total).toInt()
                Progresso.etapa(
                    Progresso.BAIXANDO,
                    "Baixando o mapa de ${estado.nome}, $pct por cento.",
                    pct
                )
            } else {
                Progresso.etapa(
                    Progresso.BAIXANDO,
                    "Baixando o mapa de ${estado.nome}, $mb megabytes.",
                    -1
                )
            }
        }
    }

    // ------------------------------------------------------------------ passagens

    private fun processar(
        estado: Estado, pbf: File,
        arquivoVias: File, arquivoPares: File, temporario: File
    ) {
        conferir()
        anunciar("Lendo o mapa de ${estado.nome}.", -1)
        val indice = Pbf.indexar(pbf, ::cancelado)

        try {
            processarCom(estado, pbf, arquivoVias, arquivoPares, temporario, indice, false)
        } catch (e: ForaDeOrdem) {
            // O percurso rapido supoe que os pontos vem antes das vias. O arquivo
            // desmentiu isso; refazemos lendo do inicio ao fim, o que custa uma
            // descompressao a mais e nao deixa nada para tras.
            temporario.delete()
            processarCom(estado, pbf, arquivoVias, arquivoPares, temporario, indice, true)
        }
    }

    private fun processarCom(
        estado: Estado, pbf: File,
        arquivoVias: File, arquivoPares: File, temporario: File,
        indice: Pbf.Indice, linear: Boolean
    ) {
        arquivoVias.delete()
        arquivoPares.delete()
        val raf = Pbf.abrir(pbf)
        try {
            // ---- passagem 1: as vias
            val coletor = ColetorVias(arquivoVias)
            val blocosDeNos: List<Int>
            try {
                blocosDeNos = lerVias(raf, indice, coletor, estado, linear)
            } finally {
                coletor.fechar()
            }
            if (coletor.totalVias == 0) {
                throw ErroMontagem("O extrato de ${estado.nome} não trouxe nenhuma rua com nome.")
            }
            if (coletor.totalPontos > Int.MAX_VALUE) {
                throw ErroMontagem("O extrato de ${estado.nome} é grande demais para este aparelho.")
            }

            // ---- ordenacao dos identificadores necessarios
            anunciar("Organizando ${coletor.totalVias} ruas de ${estado.nome}.", -1)
            var identificadores = carregarIdentificadores(arquivoVias, coletor.totalPontos.toInt())
            var quantosNos = ordenarEDeduplicar(identificadores)

            // ---- passagem 2: os pontos
            val latitudes = IntArray(quantosNos) { SEM_COORD }
            val longitudes = IntArray(quantosNos)
            val caixa = Caixa()
            lerPontos(
                raf, indice, blocosDeNos, identificadores, quantosNos,
                latitudes, longitudes, caixa, estado, linear
            )
            if (caixa.vazia) {
                throw ErroMontagem(
                    "O extrato de ${estado.nome} não trouxe as coordenadas das ruas."
                )
            }

            // ---- passagem 3: gravacao
            val db = abrirNovo(temporario)
            try {
                gravarSegmentos(
                    db, arquivoVias, arquivoPares,
                    identificadores, quantosNos, latitudes, longitudes, estado
                )

                // A lista de identificadores nao serve mais; o que resta e indexado
                // por posicao. Liberar aqui reduz o pico de memoria da etapa seguinte.
                @Suppress("UNUSED_VALUE")
                identificadores = LongArray(0)
                quantosNos = 0

                gravarCruzamentos(db, arquivoPares, coletor.nomes, latitudes, longitudes, estado)
                gravarNomes(db, coletor.nomes, coletor.ressalvas)

                anunciar("Indexando o mapa de ${estado.nome}.", -1)
                Banco.criarIndices(db)
                gravarMeta(db, estado, caixa)
            } finally {
                db.close()
            }
        } finally {
            try { raf.close() } catch (e: Exception) { }
        }
    }

    private fun anunciar(texto: String, pct: Int) {
        Progresso.etapa(Progresso.PROCESSANDO, texto, pct)
    }

    // ------------------------------------------------------------------ passagem 1

    private class ColetorVias(arquivo: File) : Pbf.AoLerVia {
        private val saida = DataOutputStream(
            BufferedOutputStream(FileOutputStream(arquivo), 1 shl 16)
        )
        private val dicionario = HashMap<String, Int>(1 shl 16)
        val nomes = ArrayList<String>(1 shl 16)
        val ressalvas = ArrayList<String?>(1 shl 16)
        var totalVias = 0
            private set
        var totalPontos = 0L
            private set

        override fun via(id: Long, nome: String, tipo: String, pontos: LongArray, quantos: Int) {
            val ehRua = Vias.ehRua(tipo)
            val ressalva = if (ehRua) null else Vias.ressalva(tipo)
            // A chave inclui o tipo para que "Rua Fulano" pronta e "Rua Fulano" em
            // obras nao virem o mesmo registro e uma apague a ressalva da outra.
            val chave = if (ressalva == null) nome else "$nome\u0000$ressalva"
            var indice = dicionario[chave]
            if (indice == null) {
                indice = nomes.size
                nomes.add(nome)
                ressalvas.add(ressalva)
                dicionario[chave] = indice
            }
            saida.writeInt(indice)
            saida.writeInt(if (ehRua) 1 else 0)
            saida.writeInt(quantos)
            for (i in 0 until quantos) saida.writeLong(pontos[i])
            totalVias++
            totalPontos += quantos
        }

        fun fechar() {
            try { saida.flush() } finally { saida.close() }
        }
    }

    /**
     * Percorre os blocos de tras para frente enquanto forem de via, e para no
     * primeiro que trouxer pontos. Devolve os indices dos blocos de ponto.
     *
     * Isso vale porque nos extratos os pontos vem antes das vias. Os arquivos reais
     * nao declaram essa ordem no cabecalho, entao ela nao e acreditada: e verificada
     * na passagem seguinte, que confere se algum bloco da regiao dos pontos traz via.
     * Se trouxer, a montagem inteira e refeita pelo caminho lento, do inicio ao fim.
     */
    private fun lerVias(
        raf: RandomAccessFile, indice: Pbf.Indice, coletor: ColetorVias,
        estado: Estado, linear: Boolean
    ): List<Int> {
        val blocos = indice.blocos
        if (!linear) {
            var i = blocos.size - 1
            while (i >= 0) {
                conferir()
                val bruto = Pbf.lerBloco(raf, blocos[i])
                val conteudo = Pbf.classificar(bruto)
                if (conteudo.temVias) {
                    Pbf.lerVias(bruto, coletor)
                    if (coletor.totalVias % 20_000 < 2_000) {
                        anunciar("Lendo as ruas de ${estado.nome}: ${coletor.totalVias}.", -1)
                    }
                }
                // Um bloco de fronteira pode trazer os ultimos pontos e as primeiras
                // vias juntos. As vias dele acabaram de ser lidas; a partir daqui,
                // para tras, so ha ponto.
                if (conteudo.temNos) break
                i--
            }
            return if (i < 0) emptyList() else (0..i).toList()
        }

        val deNos = ArrayList<Int>(blocos.size)
        for (i in blocos.indices) {
            conferir()
            val bruto = Pbf.lerBloco(raf, blocos[i])
            val conteudo = Pbf.classificar(bruto)
            if (conteudo.temNos) deNos.add(i)
            if (conteudo.temVias) Pbf.lerVias(bruto, coletor)
        }
        return deNos
    }

    private fun carregarIdentificadores(arquivo: File, total: Int): LongArray {
        val ids = LongArray(total)
        var k = 0
        DataInputStream(BufferedInputStream(FileInputStream(arquivo), 1 shl 16)).use { entrada ->
            while (true) {
                conferir()
                val quantos = try {
                    entrada.readInt()  // indice do nome
                    entrada.readInt()  // e rua?
                    entrada.readInt()  // quantidade de pontos
                } catch (e: java.io.EOFException) {
                    break
                }
                for (i in 0 until quantos) {
                    if (k >= total) throw ErroMontagem("Arquivo de trabalho inconsistente.")
                    ids[k++] = entrada.readLong()
                }
            }
        }
        return ids
    }

    /** Ordena e remove repetidos no proprio vetor. Devolve quantos sobraram. */
    private fun ordenarEDeduplicar(ids: LongArray): Int {
        if (ids.isEmpty()) return 0
        java.util.Arrays.sort(ids)
        var escrita = 1
        for (i in 1 until ids.size) {
            if (ids[i] != ids[escrita - 1]) ids[escrita++] = ids[i]
        }
        return escrita
    }

    // ------------------------------------------------------------------ passagem 2

    private fun lerPontos(
        raf: RandomAccessFile, indice: Pbf.Indice, blocosDeNos: List<Int>,
        ids: LongArray, quantos: Int,
        latitudes: IntArray, longitudes: IntArray, caixa: Caixa,
        estado: Estado, linear: Boolean
    ) {
        var cursor = 0
        var ultimo = Long.MIN_VALUE
        var achados = 0
        var feitos = 0
        val total = blocosDeNos.size

        val leitor = object : Pbf.AoLerNo {
            override fun no(id: Long, latE7: Int, lonE7: Int) {
                var posicao: Int
                if (id >= ultimo) {
                    while (cursor < quantos && ids[cursor] < id) cursor++
                    posicao = if (cursor < quantos && ids[cursor] == id) cursor else -1
                    ultimo = id
                } else {
                    posicao = buscar(ids, quantos, id)
                }
                if (posicao >= 0 && latitudes[posicao] == SEM_COORD) {
                    latitudes[posicao] = latE7
                    longitudes[posicao] = lonE7
                    caixa.incluir(latE7, lonE7)
                    achados++
                }
            }
        }

        for (i in blocosDeNos) {
            conferir()
            val bruto = Pbf.lerBloco(raf, indice.blocos[i])
            if (!linear && Pbf.classificar(bruto).temVias) {
                // O percurso rapido deu por encerradas as vias cedo demais.
                throw ForaDeOrdem()
            }
            Pbf.lerNos(bruto, leitor)
            feitos++
            if (feitos % 40 == 0 && total > 0) {
                val pct = (feitos * 100) / total
                anunciar("Lendo os pontos de ${estado.nome}, $pct por cento.", pct)
            }
            if (achados >= quantos) break
        }
    }

    private fun buscar(ids: LongArray, quantos: Int, alvo: Long): Int {
        var baixo = 0
        var alto = quantos - 1
        while (baixo <= alto) {
            val meio = (baixo + alto) ushr 1
            val v = ids[meio]
            if (v < alvo) baixo = meio + 1
            else if (v > alvo) alto = meio - 1
            else return meio
        }
        return -1
    }

    // ------------------------------------------------------------------ passagem 3

    private fun abrirNovo(arquivo: File): SQLiteDatabase {
        val db = SQLiteDatabase.openOrCreateDatabase(arquivo, null)
        // O banco e descartado inteiro se algo falhar, entao nao ha o que proteger
        // com diario nem com gravacao sincrona, e desligar os dois acelera muito a
        // carga de milhoes de linhas.
        db.rawQuery("PRAGMA journal_mode = OFF", null).use { it.moveToFirst() }
        db.execSQL("PRAGMA synchronous = OFF")
        Banco.criarEsquema(db)
        return db
    }

    private fun gravarSegmentos(
        db: SQLiteDatabase, arquivoVias: File, arquivoPares: File,
        ids: LongArray, quantos: Int,
        latitudes: IntArray, longitudes: IntArray, estado: Estado
    ) {
        val insSegmento = db.compileStatement(
            "INSERT INTO segmentos(id,nome_id,rua,lat1,lon1,lat2,lon2) VALUES(?,?,?,?,?,?,?)"
        )
        val insCelula = db.compileStatement(
            "INSERT INTO seg_celulas(celula,seg_id) VALUES(?,?)"
        )
        var proximoId = 1L
        var noLote = 0
        var vias = 0

        val pares = DataOutputStream(
            BufferedOutputStream(FileOutputStream(arquivoPares), 1 shl 16)
        )
        db.beginTransaction()
        try {
            DataInputStream(BufferedInputStream(FileInputStream(arquivoVias), 1 shl 16))
                .use { entrada ->
                    while (true) {
                        conferir()
                        val nomeId = try {
                            entrada.readInt()
                        } catch (e: java.io.EOFException) {
                            break
                        }
                        val ehRua = entrada.readInt() == 1
                        val quantosPontos = entrada.readInt()

                        var anterior = -1
                        for (i in 0 until quantosPontos) {
                            val ref = entrada.readLong()
                            val posicao = buscar(ids, quantos, ref)
                            if (posicao < 0 || latitudes[posicao] == SEM_COORD) {
                                // Ponto fora do extrato: quebra a corrente e segue.
                                anterior = -1
                                continue
                            }
                            // Referencia nao gera par, e por isso nao forma esquina.
                            if (ehRua) {
                                pares.writeLong(
                                    (posicao.toLong() shl 32) or (nomeId.toLong() and 0xFFFFFFFFL)
                                )
                            }
                            if (anterior >= 0) {
                                val id = proximoId++
                                insSegmento.clearBindings()
                                insSegmento.bindLong(1, id)
                                insSegmento.bindLong(2, nomeId.toLong())
                                insSegmento.bindLong(3, if (ehRua) 1L else 0L)
                                insSegmento.bindLong(4, latitudes[anterior].toLong())
                                insSegmento.bindLong(5, longitudes[anterior].toLong())
                                insSegmento.bindLong(6, latitudes[posicao].toLong())
                                insSegmento.bindLong(7, longitudes[posicao].toLong())
                                insSegmento.execute()

                                val celulas = Geo.celulasDoSegmento(
                                    latitudes[anterior], longitudes[anterior],
                                    latitudes[posicao], longitudes[posicao]
                                )
                                for (c in celulas) {
                                    insCelula.clearBindings()
                                    insCelula.bindLong(1, c)
                                    insCelula.bindLong(2, id)
                                    insCelula.execute()
                                }
                                noLote++
                            }
                            anterior = posicao
                        }

                        vias++
                        if (noLote >= LOTE) {
                            db.setTransactionSuccessful()
                            db.endTransaction()
                            anunciar("Gravando as ruas de ${estado.nome}: $vias.", -1)
                            db.beginTransaction()
                            noLote = 0
                        }
                    }
                }
            db.setTransactionSuccessful()
        } finally {
            try { db.endTransaction() } catch (e: Exception) { }
            try { pares.flush() } finally { pares.close() }
            insSegmento.close()
            insCelula.close()
        }
    }

    // ------------------------------------------------------------------ cruzamentos

    /**
     * Um ponto compartilhado por vias de nomes diferentes e uma esquina. Pontos
     * compartilhados por vias de mesmo nome sao apenas emendas de tracado e nao
     * viram cruzamento.
     *
     * Os pares ponto e nome foram anotados na etapa anterior. Ordenados, os pares de
     * um mesmo ponto ficam vizinhos, e basta uma passagem para agrupar. Nao ha
     * fusao de esquinas proximas: numa avenida com canteiro central a mesma esquina
     * aparece nos dois lados, e a consulta devolve so a mais proxima, que e a que
     * interessa a quem esta na calcada.
     */
    private fun gravarCruzamentos(
        db: SQLiteDatabase, arquivoPares: File, nomes: List<String>,
        latitudes: IntArray, longitudes: IntArray, estado: Estado
    ) {
        anunciar("Procurando as esquinas de ${estado.nome}.", -1)
        val tamanho = arquivoPares.length()
        val total = (tamanho / 8L).toInt()
        if (total <= 0) return

        val pares = LongArray(total)
        DataInputStream(BufferedInputStream(FileInputStream(arquivoPares), 1 shl 16))
            .use { entrada ->
                for (i in 0 until total) {
                    if (i % 500_000 == 0) conferir()
                    pares[i] = entrada.readLong()
                }
            }
        java.util.Arrays.sort(pares)

        val insCruzamento = db.compileStatement(
            "INSERT INTO cruzamentos(id,lat,lon,celula) VALUES(?,?,?,?)"
        )
        val insRua = db.compileStatement(
            "INSERT INTO cruz_ruas(cruzamento_id,nome_id) VALUES(?,?)"
        )
        var proximoId = 1L
        var achados = 0

        db.beginTransaction()
        try {
            var i = 0
            while (i < total) {
                conferir()
                val ponto = (pares[i] ushr 32).toInt()
                var j = i
                val identificadores = ArrayList<Int>(4)
                while (j < total && (pares[j] ushr 32).toInt() == ponto) {
                    val nomeId = (pares[j] and 0xFFFFFFFFL).toInt()
                    if (identificadores.isEmpty() || identificadores.last() != nomeId) {
                        if (!identificadores.contains(nomeId)) identificadores.add(nomeId)
                    }
                    j++
                }
                i = j

                if (identificadores.size < 2) continue
                if (ponto < 0 || ponto >= latitudes.size) continue
                if (latitudes[ponto] == SEM_COORD) continue

                // Nomes diferentes de verdade, e nao a mesma rua escrita de dois jeitos.
                val distintos = ArrayList<Int>(identificadores.size)
                for (n in identificadores) {
                    val nome = nomes[n]
                    if (distintos.none { Nomes.mesmaRua(nomes[it], nome) }) distintos.add(n)
                }
                if (distintos.size < 2) continue

                val id = proximoId++
                insCruzamento.clearBindings()
                insCruzamento.bindLong(1, id)
                insCruzamento.bindLong(2, latitudes[ponto].toLong())
                insCruzamento.bindLong(3, longitudes[ponto].toLong())
                insCruzamento.bindLong(4, Geo.celula(latitudes[ponto], longitudes[ponto]))
                insCruzamento.execute()
                for (n in distintos) {
                    insRua.clearBindings()
                    insRua.bindLong(1, id)
                    insRua.bindLong(2, n.toLong())
                    insRua.execute()
                }
                achados++
                if (achados % LOTE == 0) {
                    db.setTransactionSuccessful()
                    db.endTransaction()
                    anunciar("Esquinas de ${estado.nome}: $achados.", -1)
                    db.beginTransaction()
                }
            }
            db.setTransactionSuccessful()
        } finally {
            try { db.endTransaction() } catch (e: Exception) { }
            insCruzamento.close()
            insRua.close()
        }
    }

    private fun gravarNomes(
        db: SQLiteDatabase, nomes: List<String>, ressalvas: List<String?>
    ) {
        val inserir = db.compileStatement("INSERT INTO nomes(id,nome,ressalva) VALUES(?,?,?)")
        db.beginTransaction()
        try {
            for (i in nomes.indices) {
                inserir.clearBindings()
                inserir.bindLong(1, i.toLong())
                inserir.bindString(2, nomes[i])
                val r = ressalvas.getOrNull(i)
                if (r != null) inserir.bindString(3, r) else inserir.bindNull(3)
                inserir.execute()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
            inserir.close()
        }
    }

    private fun gravarMeta(db: SQLiteDatabase, estado: Estado, caixa: Caixa) {
        val inserir = db.compileStatement("INSERT INTO meta(chave,valor) VALUES(?,?)")
        db.beginTransaction()
        try {
            val valores = listOf(
                "esquema" to Banco.ESQUEMA.toString(),
                "sigla" to estado.sigla,
                "nome" to estado.nome,
                "data" to System.currentTimeMillis().toString(),
                "caixa" to listOf(
                    caixa.minLat, caixa.minLon, caixa.maxLat, caixa.maxLon
                ).joinToString(",")
            )
            for ((chave, valor) in valores) {
                inserir.clearBindings()
                inserir.bindString(1, chave)
                inserir.bindString(2, valor)
                inserir.execute()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
            inserir.close()
        }
    }
}
