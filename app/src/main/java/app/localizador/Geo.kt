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

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Funcoes geograficas.
 *
 * Coordenadas sao guardadas como inteiros em unidades de 1e-7 grau, que e a mesma
 * escala usada pelo OpenStreetMap. Latitude cabe em 9e8 e longitude em 1,8e9, ambas
 * dentro do alcance de um inteiro de 32 bits, o que reduz o banco a metade do que
 * ocuparia com numeros de ponto flutuante.
 *
 * A grade de celulas serve de indice espacial. Cada celula tem 0,002 grau de lado,
 * cerca de 222 metros em latitude e cerca de 201 metros em longitude na latitude de
 * Curitiba. Consultando as 9 celulas ao redor cobrimos pelo menos 200 metros em
 * qualquer direcao, com folga sobre o teto de 150 metros usado para cruzamentos.
 */
object Geo {

    /** Unidades de 1e-7 grau por grau. */
    const val ESCALA = 1.0e7

    /** Lado da celula, em unidades de 1e-7 grau. Equivale a 0,002 grau. */
    const val CELULA_E7 = 20_000

    private const val METROS_POR_GRAU_LAT = 111_132.0

    fun paraGraus(e7: Int): Double = e7 / ESCALA

    fun paraE7(graus: Double): Int = Math.round(graus * ESCALA).toInt()

    fun metrosPorGrauLon(lat: Double): Double = 111_320.0 * cos(Math.toRadians(lat))

    // ------------------------------------------------------------------ celulas

    /**
     * Identificador da celula, com as duas coordenadas empacotadas num inteiro longo.
     * Guardar isso como numero, e nao como texto, encolhe a tabela de indice e o
     * indice sobre ela, que sao as maiores estruturas do banco.
     */
    fun celula(latE7: Int, lonE7: Int): Long {
        val a = Math.floorDiv(latE7, CELULA_E7).toLong()
        val b = Math.floorDiv(lonE7, CELULA_E7).toLong()
        return (a shl 32) or (b and 0xFFFFFFFFL)
    }

    private fun empacotar(a: Int, b: Int): Long = (a.toLong() shl 32) or (b.toLong() and 0xFFFFFFFFL)

    /** As celulas de um anel quadrado ao redor do ponto. raio 1 devolve 9 celulas. */
    fun celulasVizinhas(latE7: Int, lonE7: Int, raio: Int): LongArray {
        val a = Math.floorDiv(latE7, CELULA_E7)
        val b = Math.floorDiv(lonE7, CELULA_E7)
        val lado = 2 * raio + 1
        val saida = LongArray(lado * lado)
        var k = 0
        for (i in -raio..raio) for (j in -raio..raio) {
            saida[k++] = empacotar(a + i, b + j)
        }
        return saida
    }

    /**
     * As celulas efetivamente atravessadas pelo segmento de reta.
     *
     * Indexar pela caixa envolvente seria muito mais simples, mas um trecho reto e
     * diagonal de 5 quilometros, coisa comum em rodovia e estrada rural, tem uma
     * caixa de 25 quilometros quadrados e ocuparia centenas de celulas quando a reta
     * atravessa poucas dezenas. A travessia abaixo percorre so as celulas certas.
     */
    fun celulasDoSegmento(lat1: Int, lon1: Int, lat2: Int, lon2: Int): LongArray {
        val ax = lon1.toDouble() / CELULA_E7
        val ay = lat1.toDouble() / CELULA_E7
        val bx = lon2.toDouble() / CELULA_E7
        val by = lat2.toDouble() / CELULA_E7

        var cx = floor(ax).toInt()
        var cy = floor(ay).toInt()
        val fx = floor(bx).toInt()
        val fy = floor(by).toInt()

        if (cx == fx && cy == fy) return longArrayOf(empacotar(cy, cx))

        val dx = bx - ax
        val dy = by - ay
        val passoX = if (dx > 0) 1 else if (dx < 0) -1 else 0
        val passoY = if (dy > 0) 1 else if (dy < 0) -1 else 0

        var tMaxX = if (passoX == 0) Double.MAX_VALUE
        else if (passoX > 0) ((cx + 1) - ax) / dx else (cx - ax) / dx
        var tMaxY = if (passoY == 0) Double.MAX_VALUE
        else if (passoY > 0) ((cy + 1) - ay) / dy else (cy - ay) / dy

        val tDeltaX = if (passoX == 0) Double.MAX_VALUE else abs(1.0 / dx)
        val tDeltaY = if (passoY == 0) Double.MAX_VALUE else abs(1.0 / dy)

        // Teto defensivo: um segmento absurdo, vindo de dado corrompido, nao pode
        // prender a montagem num laco.
        val teto = 4096
        val saida = ArrayList<Long>(8)
        saida.add(empacotar(cy, cx))
        var voltas = 0
        while ((cx != fx || cy != fy) && voltas < teto) {
            if (tMaxX < tMaxY) {
                cx += passoX
                tMaxX += tDeltaX
            } else {
                cy += passoY
                tMaxY += tDeltaY
            }
            saida.add(empacotar(cy, cx))
            voltas++
        }
        val vetor = LongArray(saida.size)
        for (i in saida.indices) vetor[i] = saida[i]
        return vetor
    }

    // ------------------------------------------------------------------ distancias

    /** Distancia em metros entre dois pontos. Aproximacao plana, suficiente na escala urbana. */
    fun distancia(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val mLon = metrosPorGrauLon((lat1 + lat2) / 2.0)
        val dx = (lon2 - lon1) * mLon
        val dy = (lat2 - lat1) * METROS_POR_GRAU_LAT
        return sqrt(dx * dx + dy * dy)
    }

    fun distanciaE7(lat: Double, lon: Double, latE7: Int, lonE7: Int): Double =
        distancia(lat, lon, paraGraus(latE7), paraGraus(lonE7))

    /**
     * Distancia em metros de um ponto ao segmento de reta definido por dois pontos.
     * Projeta o ponto sobre o segmento; se a projecao cai fora, usa a ponta mais proxima.
     */
    fun distanciaSegmento(
        lat: Double, lon: Double,
        lat1: Double, lon1: Double,
        lat2: Double, lon2: Double
    ): Double {
        val mLon = metrosPorGrauLon(lat)
        val ax = (lon1 - lon) * mLon
        val ay = (lat1 - lat) * METROS_POR_GRAU_LAT
        val bx = (lon2 - lon) * mLon
        val by = (lat2 - lat) * METROS_POR_GRAU_LAT

        val vx = bx - ax
        val vy = by - ay
        val comp2 = vx * vx + vy * vy
        if (comp2 < 1e-9) return sqrt(ax * ax + ay * ay)

        var t = ((0.0 - ax) * vx + (0.0 - ay) * vy) / comp2
        t = max(0.0, min(1.0, t))
        val cx = ax + t * vx
        val cy = ay + t * vy
        return sqrt(cx * cx + cy * cy)
    }

    fun distanciaSegmentoE7(
        lat: Double, lon: Double,
        lat1: Int, lon1: Int, lat2: Int, lon2: Int
    ): Double = distanciaSegmento(
        lat, lon,
        paraGraus(lat1), paraGraus(lon1),
        paraGraus(lat2), paraGraus(lon2)
    )
}
