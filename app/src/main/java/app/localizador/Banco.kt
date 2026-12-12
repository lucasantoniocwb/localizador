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
import java.io.File

/** Um estado presente no aparelho. */
class EstadoInstalado(
    val sigla: String,
    val nome: String,
    val data: Long,
    val bytes: Long,
    val minLatE7: Int, val minLonE7: Int,
    val maxLatE7: Int, val maxLonE7: Int
) {
    fun contem(lat: Double, lon: Double): Boolean {
        val la = Geo.paraE7(lat)
        val lo = Geo.paraE7(lon)
        return la in minLatE7..maxLatE7 && lo in minLonE7..maxLonE7
    }
}

/** Uma coisa nomeada encontrada perto, com a distancia ate ela. */
class Achado(val nome: String, val distancia: Double, val rua: Boolean)

/**
 * Tudo o que o mapa sabe ao redor de um ponto.
 *
 * atual  a rua sob os pes, se houver uma a menos de 60 metros
 * proxima a rua mais proxima quando nao ha nenhuma sob os pes
 * tudo   todos os nomes ate 150 metros, ruas e referencias, por distancia
 */
class Redor(val atual: Achado?, val proxima: Achado?, val tudo: List<Achado>)

/** Um cruzamento encontrado. */
class Cruzamento(val nomes: List<String>, val distancia: Double)

/**
 * Acesso aos bancos de estado.
 *
 * Cada estado e um arquivo SQLite proprio. Isso resolve tres coisas de graca. A troca
 * apos uma atualizacao vira uma renomeacao de arquivo, que e atomica: o banco antigo
 * so morre quando o novo esta inteiro. A remocao vira apagar um arquivo. E uma via
 * que atravessa a divisa entre dois estados fica gravada uma vez em cada um, sem que
 * remover um abra buraco no outro.
 *
 * Existe uma instancia so, para o processo inteiro. Duas instancias seriam duas
 * conexoes ao mesmo arquivo, e o travamento interno do SQLite no Android nao vale
 * entre conexoes distintas.
 */
class Banco private constructor(contexto: Context) {

    private val app = contexto.applicationContext

    companion object {
        const val ESQUEMA = 3

        /** Raio maximo, em metros, para anunciar um cruzamento. */
        const val TETO_CRUZAMENTO = 150.0

        /** Raio maximo, em metros, para considerar que voce esta em uma rua. */
        const val TETO_RUA = 60.0

        /** Raio da lista do que ha ao redor. */
        const val TETO_REDOR = 150.0

        /** Raio maximo para citar a rua mais proxima quando voce nao esta em nenhuma. */
        const val TETO_REFERENCIA = 400.0

        @Volatile
        private var instancia: Banco? = null

        fun de(contexto: Context): Banco {
            val pronta = instancia
            if (pronta != null) return pronta
            synchronized(this) {
                val outra = instancia
                if (outra != null) return outra
                val nova = Banco(contexto)
                instancia = nova
                return nova
            }
        }

        fun criarEsquema(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE meta(chave TEXT PRIMARY KEY, valor TEXT NOT NULL)")
            db.execSQL(
                """CREATE TABLE nomes(
                    id INTEGER PRIMARY KEY,
                    nome TEXT NOT NULL,
                    ressalva TEXT)"""
            )
            db.execSQL(
                """CREATE TABLE segmentos(
                    id INTEGER PRIMARY KEY,
                    nome_id INTEGER NOT NULL,
                    rua INTEGER NOT NULL,
                    lat1 INTEGER NOT NULL, lon1 INTEGER NOT NULL,
                    lat2 INTEGER NOT NULL, lon2 INTEGER NOT NULL)"""
            )
            db.execSQL("CREATE TABLE seg_celulas(celula INTEGER NOT NULL, seg_id INTEGER NOT NULL)")
            db.execSQL(
                """CREATE TABLE cruzamentos(
                    id INTEGER PRIMARY KEY,
                    lat INTEGER NOT NULL, lon INTEGER NOT NULL,
                    celula INTEGER NOT NULL)"""
            )
            db.execSQL("CREATE TABLE cruz_ruas(cruzamento_id INTEGER NOT NULL, nome_id INTEGER NOT NULL)")
        }

        /** Indices criados so depois da carga, porque manter indice durante ela e caro. */
        fun criarIndices(db: SQLiteDatabase) {
            db.execSQL("CREATE INDEX idx_seg_cel ON seg_celulas(celula)")
            db.execSQL("CREATE INDEX idx_cru_cel ON cruzamentos(celula)")
            db.execSQL("CREATE INDEX idx_cru_rua ON cruz_ruas(cruzamento_id)")
        }
    }

    // ------------------------------------------------------------------ arquivos

    fun diretorio(): File {
        val d = File(app.filesDir, "estados")
        if (!d.exists()) d.mkdirs()
        return d
    }

    fun arquivoDe(sigla: String): File = File(diretorio(), "$sigla.db")

    fun arquivoTemporario(sigla: String): File = File(diretorio(), "$sigla.novo")

    fun diretorioTrabalho(): File {
        val d = File(app.cacheDir, "montagem")
        if (!d.exists()) d.mkdirs()
        return d
    }

    // ------------------------------------------------------------------ conexoes

    private val abertos = HashMap<String, SQLiteDatabase>()

    @Synchronized
    private fun conexoes(): List<Pair<String, SQLiteDatabase>> {
        val presentes = HashSet<String>()
        for (f in diretorio().listFiles() ?: emptyArray()) {
            val n = f.name
            if (!n.endsWith(".db")) continue
            val sigla = n.substring(0, n.length - 3)
            presentes.add(sigla)
            if (!abertos.containsKey(sigla)) {
                try {
                    val db = SQLiteDatabase.openDatabase(
                        f.path, null, SQLiteDatabase.OPEN_READONLY
                    )
                    if (versaoEsquema(db) == ESQUEMA) abertos[sigla] = db else db.close()
                } catch (e: Exception) {
                    // Arquivo ilegivel: ignorado, o estado aparece como nao instalado.
                }
            }
        }
        val fora = abertos.keys.filter { it !in presentes }
        for (s in fora) {
            try { abertos.remove(s)?.close() } catch (e: Exception) { }
        }
        return abertos.entries.map { Pair(it.key, it.value) }
    }

    /** Fecha a conexao de um estado, para que o arquivo possa ser trocado ou apagado. */
    @Synchronized
    fun soltar(sigla: String) {
        try { abertos.remove(sigla)?.close() } catch (e: Exception) { }
    }

    private fun versaoEsquema(db: SQLiteDatabase): Int = try {
        meta(db, "esquema")?.toIntOrNull() ?: -1
    } catch (e: Exception) {
        -1
    }

    private fun meta(db: SQLiteDatabase, chave: String): String? {
        db.rawQuery("SELECT valor FROM meta WHERE chave = ?", arrayOf(chave)).use { c ->
            if (c.moveToNext()) return c.getString(0)
        }
        return null
    }

    // ------------------------------------------------------------------ inventario

    fun instalados(): List<EstadoInstalado> {
        val saida = ArrayList<EstadoInstalado>()
        for ((sigla, db) in conexoes()) {
            try {
                val nome = meta(db, "nome") ?: sigla
                val data = meta(db, "data")?.toLongOrNull() ?: 0L
                val caixa = meta(db, "caixa")?.split(",")?.mapNotNull { it.toIntOrNull() }
                if (caixa == null || caixa.size != 4) continue
                saida.add(
                    EstadoInstalado(
                        sigla, nome, data, arquivoDe(sigla).length(),
                        caixa[0], caixa[1], caixa[2], caixa[3]
                    )
                )
            } catch (e: Exception) {
                // Banco corrompido: nao entra no inventario.
            }
        }
        saida.sortBy { it.nome }
        return saida
    }

    fun cobre(lat: Double, lon: Double): Boolean = instalados().any { it.contem(lat, lon) }

    // ------------------------------------------------------------------ consulta

    /**
     * Tudo o que o mapa sabe ao redor da posicao, numa consulta so.
     *
     * A lista completa e o que a frase anuncia depois da esquina, e ela nao filtra
     * nada: rua, calcada, canaleta, plataforma de tubo e rua em obras entram lado a
     * lado, por distancia. O que a separacao entre rua e referencia decide e outra
     * coisa: qual delas pode ser dita como o chao sob os seus pes.
     *
     * Procura primeiro nas 9 celulas ao redor, que cobrem uns 200 metros. Se nao
     * achar rua nenhuma, alarga para 25 celulas, uns 500 metros, so para conseguir
     * dizer qual e a rua mais proxima.
     */
    fun redor(lat: Double, lon: Double): Redor {
        val perto = consultar(lat, lon, 1)
        var ruas = perto.filter { it.rua }
        if (ruas.isEmpty()) {
            ruas = consultar(lat, lon, 2).filter { it.rua }
        }
        val maisProxima = ruas.minByOrNull { it.distancia }
        val atual = if (maisProxima != null && maisProxima.distancia <= TETO_RUA) maisProxima else null
        val tudo = perto.filter { it.distancia <= TETO_REDOR }.sortedBy { it.distancia }
        return Redor(atual, maisProxima, tudo)
    }

    /** Um registro por nome, com a menor distancia encontrada para aquele nome. */
    private fun consultar(lat: Double, lon: Double, raio: Int): List<Achado> {
        val celulas = Geo.celulasVizinhas(Geo.paraE7(lat), Geo.paraE7(lon), raio)
        val marcas = celulas.joinToString(",") { "?" }
        val argumentos = Array(celulas.size) { celulas[it].toString() }
        val sql = """SELECT n.nome, n.ressalva, s.rua, s.lat1, s.lon1, s.lat2, s.lon2
                     FROM seg_celulas c
                     JOIN segmentos s ON s.id = c.seg_id
                     JOIN nomes n ON n.id = s.nome_id
                     WHERE c.celula IN ($marcas)"""

        val melhores = HashMap<String, Achado>()
        for ((_, db) in conexoes()) {
            try {
                db.rawQuery(sql, argumentos).use { c ->
                    while (c.moveToNext()) {
                        val d = Geo.distanciaSegmentoE7(
                            lat, lon, c.getInt(3), c.getInt(4), c.getInt(5), c.getInt(6)
                        )
                        val ressalva = c.getString(1)
                        val nome = if (ressalva == null) c.getString(0)
                        else c.getString(0) + " " + ressalva
                        val anterior = melhores[nome]
                        if (anterior == null || d < anterior.distancia) {
                            melhores[nome] = Achado(nome, d, c.getInt(2) == 1)
                        }
                    }
                }
            } catch (e: Exception) {
                // Estado ilegivel: os demais continuam valendo.
            }
        }
        return melhores.values.toList()
    }

    /**
     * O cruzamento mais proximo que envolva a rua informada, dentro do teto.
     *
     * Cruzamentos que nao contem a sua rua sao ignorados de proposito: melhor calar
     * do que anunciar uma esquina que nao e a sua. E so ha cruzamento entre ruas: o
     * ponto em que a canaleta do BRT corta a Emiliano Perneta e geometricamente um
     * cruzamento, mas nao e uma esquina para atravessar, e anuncia-la escondia a
     * esquina de verdade. Isso e decidido na montagem, que so gera cruzamento a
     * partir de vias que sao rua.
     */
    fun cruzamentoMaisProximo(lat: Double, lon: Double, rua: String): Cruzamento? {
        val celulas = Geo.celulasVizinhas(Geo.paraE7(lat), Geo.paraE7(lon), 1)
        val marcas = celulas.joinToString(",") { "?" }
        val argumentos = Array(celulas.size) { celulas[it].toString() }
        val sql = "SELECT id, lat, lon FROM cruzamentos WHERE celula IN ($marcas)"

        var melhor: Cruzamento? = null
        for ((_, db) in conexoes()) {
            try {
                val candidatos = ArrayList<Triple<Long, Double, Int>>()
                db.rawQuery(sql, argumentos).use { c ->
                    while (c.moveToNext()) {
                        val d = Geo.distanciaE7(lat, lon, c.getInt(1), c.getInt(2))
                        if (d <= TETO_CRUZAMENTO) candidatos.add(Triple(c.getLong(0), d, 0))
                    }
                }
                candidatos.sortBy { it.second }
                for ((id, d, _) in candidatos) {
                    if (melhor != null && d >= melhor!!.distancia) break
                    val nomes = nomesDoCruzamento(db, id)
                    if (nomes.any { Nomes.mesmaRua(it, rua) }) {
                        melhor = Cruzamento(nomes, d)
                        break
                    }
                }
            } catch (e: Exception) {
                // Estado ilegivel: os demais continuam valendo.
            }
        }
        return melhor
    }

    private fun nomesDoCruzamento(db: SQLiteDatabase, id: Long): List<String> {
        val saida = ArrayList<String>(4)
        db.rawQuery(
            """SELECT n.nome FROM cruz_ruas r JOIN nomes n ON n.id = r.nome_id
               WHERE r.cruzamento_id = ?""",
            arrayOf(id.toString())
        ).use { c -> while (c.moveToNext()) saida.add(c.getString(0)) }
        return saida
    }
}
