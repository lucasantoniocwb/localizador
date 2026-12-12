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

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Espera uma medicao nova de posicao.
 *
 * A regra e absoluta e nao tem excecao: so vale uma medicao cujo carimbo de tempo do
 * relogio monotonico seja posterior ao instante em que a busca comecou. Medicao
 * anterior ao toque no botao nao serve, nem que seja de dois segundos atras, nem que
 * o aparelho comprovadamente nao tenha se movido. O rastreamento continuo existe para
 * que a proxima medicao chegue quase imediatamente, e nao para reaproveitar a
 * anterior.
 *
 * Tres portas de saida, em ordem de rapidez:
 *
 * 1. Medicao de fonte confiavel com dez metros ou menos: encerra na hora. Fonte
 *    confiavel e o satelite ou o provedor fundido do sistema, que mistura satelite,
 *    Wi-Fi e sensores de movimento e costuma acertar mais que o satelite sozinho em
 *    rua estreita com predio alto. So a antena de celular pura fica de fora, porque
 *    declara precisao otimista de vinte metros com erro real de cem.
 * 2. Passados quatro segundos, aceita a melhor medicao confiavel de ate vinte e cinco
 *    metros. Com o receptor ja quente, quatro segundos sao bastante.
 * 3. Passados doze segundos, aceita a melhor que tiver chegado, seja qual for.
 *
 * O limite absoluto da busca sao vinte e cinco segundos.
 */
class Localizador(private val contexto: Context) {

    private val principal = Handler(Looper.getMainLooper())
    private var terminou = false
    private var melhor: Location? = null
    private var inicioNanos = 0L
    private var ouvinte: ((Location) -> Unit)? = null

    private val precisaoBoa = 10.0f
    private val precisaoAceitavel = 25.0f
    private val esperaCurtaMs = 4_000L
    private val esperaConfortavelMs = 12_000L
    private val esperaMaximaMs = 25_000L

    enum class Falha { SEM_PERMISSAO, PERMISSAO_APROXIMADA, GPS_DESLIGADO, TEMPO_ESGOTADO }

    fun temPermissao(): Boolean =
        contexto.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

    fun temPermissaoPrecisa(): Boolean =
        contexto.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

    fun gpsLigado(): Boolean {
        val lm = contexto.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    /**
     * Compara duas leituras. Fonte confiavel ganha de antena de celular sempre, mesmo
     * com precisao declarada pior, porque a precisao declarada pela antena nao e
     * comparavel com a das outras.
     */
    private fun melhorQue(nova: Location, atual: Location?): Boolean {
        if (atual == null) return true
        val a = Rastreio.confiavel(nova)
        val b = Rastreio.confiavel(atual)
        if (a != b) return a
        return nova.accuracy < atual.accuracy
    }

    /** Devolve a posicao pelo primeiro parametro, ou a falha pelo segundo. */
    fun buscar(aoTerminar: (Location?, Falha?) -> Unit) {
        if (!temPermissao()) {
            aoTerminar(null, Falha.SEM_PERMISSAO); return
        }
        if (!temPermissaoPrecisa()) {
            aoTerminar(null, Falha.PERMISSAO_APROXIMADA); return
        }
        if (!gpsLigado()) {
            aoTerminar(null, Falha.GPS_DESLIGADO); return
        }

        terminou = false
        melhor = null
        inicioNanos = SystemClock.elapsedRealtimeNanos()

        // Se o rastreamento estiver desligado, liga agora. A resposta demora o que
        // demorava antes, mas na proxima vez o receptor ja estara quente.
        if (!Rastreio.ativo) RastreioService.ligar(contexto)

        val o: (Location) -> Unit = { loc -> receber(loc, aoTerminar) }
        ouvinte = o
        Rastreio.inscrever(o)

        principal.postDelayed({
            val m = melhor
            if (!terminou && m != null && Rastreio.confiavel(m) &&
                m.hasAccuracy() && m.accuracy <= precisaoAceitavel
            ) concluir(aoTerminar)
        }, esperaCurtaMs)

        principal.postDelayed({
            if (!terminou && melhor != null) concluir(aoTerminar)
        }, esperaConfortavelMs)

        principal.postDelayed({
            if (terminou) return@postDelayed
            if (melhor != null) {
                concluir(aoTerminar)
            } else {
                parar()
                terminou = true
                aoTerminar(null, Falha.TEMPO_ESGOTADO)
            }
        }, esperaMaximaMs)
    }

    private fun receber(loc: Location, aoTerminar: (Location?, Falha?) -> Unit) {
        if (terminou) return
        // Descarta qualquer medicao anterior ao toque no botao.
        if (loc.elapsedRealtimeNanos <= inicioNanos) return
        if (!loc.hasAccuracy()) return
        if (melhorQue(loc, melhor)) melhor = loc
        val m = melhor ?: return
        if (Rastreio.confiavel(m) && m.accuracy <= precisaoBoa) concluir(aoTerminar)
    }

    private fun concluir(aoTerminar: (Location?, Falha?) -> Unit) {
        if (terminou) return
        terminou = true
        val m = melhor
        parar()
        aoTerminar(m, null)
    }

    /**
     * Encerra a espera em andamento. Nao desliga o rastreamento: ele continua vivo
     * ate voce mandar encerrar, que e o que torna a proxima resposta rapida.
     */
    fun parar() {
        principal.removeCallbacksAndMessages(null)
        val o = ouvinte
        if (o != null) Rastreio.descrever(o)
        ouvinte = null
    }
}
