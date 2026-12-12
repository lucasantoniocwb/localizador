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
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : Activity() {

    companion object {
        const val EXTRA_RECADO = "recado"
        private const val PREFS = "localizador"
        private const val CHAVE_BATERIA = "pediu_isencao_bateria"
    }

    private lateinit var banco: Banco
    private lateinit var localizador: Localizador
    private lateinit var campoResultado: TextView
    private lateinit var campoAviso: TextView
    private lateinit var botaoLocalizacao: Button

    private val principal = Handler(Looper.getMainLooper())
    private val trabalhador = Executors.newSingleThreadExecutor()
    private val relogio = SimpleDateFormat("HH:mm", Locale("pt", "BR"))

    private var buscando = false
    private var aguardandoPermissao = false

    /** Cada busca recebe um numero; respostas de buscas velhas sao descartadas. */
    private var geracao = 0

    /** Precisao acima da qual o aplicativo avisa que a medicao esta ruim. */
    private val limiarAvisoPrecisao = 20.0

    /** Tempo maximo de espera pelo endereco, que vem do geocodificador do sistema. */
    private val esperaGeocoderMs = 3_000L

    private class Coleta(val geracao: Int) {
        var local: Location? = null
        var redor: Redor? = null
        var cruzamento: Cruzamento? = null
        var coberto: Boolean = false
        var bancoPronto = false

        var numero: String? = null
        var ruaGeocoder: String? = null
        var semInternet = false
        var geocoderPronto = false
    }

    override fun onCreate(estado: Bundle?) {
        super.onCreate(estado)
        setContentView(R.layout.activity_main)

        banco = Banco.de(this)
        localizador = Localizador(this)

        campoResultado = findViewById(R.id.campoResultado)
        campoAviso = findViewById(R.id.campoAviso)
        botaoLocalizacao = findViewById(R.id.botaoLocalizacao)

        botaoLocalizacao.setOnClickListener { pedirLocalizacao() }

        findViewById<Button>(R.id.botaoMapas).setOnClickListener {
            startActivity(Intent(this, MapasActivity::class.java))
        }

        findViewById<Button>(R.id.botaoEncerrar).setOnClickListener { encerrar() }

        tratarRecado(intent)
        prepararRastreio()
    }

    override fun onNewIntent(nova: Intent?) {
        super.onNewIntent(nova)
        if (nova != null) {
            intent = nova
            tratarRecado(nova)
        }
    }

    private fun tratarRecado(i: Intent) {
        val recado = i.getStringExtra(EXTRA_RECADO) ?: return
        i.removeExtra(EXTRA_RECADO)
        campoResultado.text = recado
    }

    override fun onResume() {
        super.onResume()
        if (!buscando) campoAviso.text = Rastreio.descricao()
    }

    override fun onDestroy() {
        localizador.parar()
        // O executor e encerrado sem interromper o que estiver rodando, e o banco fica
        // aberto pelo tempo de vida do processo. Interromper uma consulta em andamento
        // e fechar o banco embaixo dela derrubava o aplicativo.
        trabalhador.shutdown()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ rastreio

    /**
     * Liga o rastreamento continuo e pede isencao das otimizacoes de bateria.
     *
     * O receptor ficar ligado e o que faz a resposta chegar em um ou dois segundos em
     * vez de doze a trinta. O preco e a bateria e uma notificacao permanente, que o
     * Android exige de qualquer aplicativo que use localizacao continuamente.
     */
    private fun prepararRastreio() {
        if (!localizador.temPermissaoPrecisa()) return
        RastreioService.ligar(this)
        pedirIsencaoBateria()
    }

    private fun pedirIsencaoBateria() {
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(CHAVE_BATERIA, false)) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            prefs.edit().putBoolean(CHAVE_BATERIA, true).apply()
            return
        }
        prefs.edit().putBoolean(CHAVE_BATERIA, true).apply()
        try {
            val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            i.data = Uri.parse("package:$packageName")
            startActivity(i)
        } catch (e: Exception) {
            // O sistema pode recusar o pedido. O aplicativo funciona sem a isencao,
            // apenas sujeito a ter o receptor apertado com a tela apagada.
        }
    }

    private fun encerrar() {
        localizador.parar()
        RastreioService.desligar(this)
        finishAndRemoveTask()
    }

    // ------------------------------------------------------------------ busca

    private fun pedirLocalizacao() {
        if (buscando) {
            campoResultado.text = "Já estou procurando a localização."
            return
        }
        if (!localizador.temPermissaoPrecisa()) {
            aguardandoPermissao = true
            requestPermissions(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ), 1
            )
            return
        }
        iniciarBusca()
    }

    override fun onRequestPermissionsResult(
        codigo: Int, permissoes: Array<out String>, resultados: IntArray
    ) {
        super.onRequestPermissionsResult(codigo, permissoes, resultados)
        if (codigo != 1) return
        if (!aguardandoPermissao) return
        aguardandoPermissao = false
        // Continua a acao que voce pediu, em vez de exigir um segundo toque.
        if (localizador.temPermissaoPrecisa()) {
            prepararRastreio()
            iniciarBusca()
        } else if (localizador.temPermissao()) {
            campoResultado.text = "Permissão de localização aproximada não serve. " +
                    "Conceda localização precisa nas configurações do aplicativo."
        } else {
            campoResultado.text = "Permissão de localização negada."
        }
    }

    private fun iniciarBusca() {
        if (!localizador.gpsLigado()) {
            campoResultado.text = "GPS desligado. Ligue a localização nas configurações do sistema."
            return
        }
        buscando = true
        geracao++
        val minha = geracao
        campoResultado.text = "Procurando localização."

        localizador.buscar { local, falha ->
            if (minha != geracao) return@buscar
            buscando = false
            if (local == null) {
                campoResultado.text = when (falha) {
                    Localizador.Falha.GPS_DESLIGADO ->
                        "GPS desligado. Ligue a localização nas configurações do sistema."
                    Localizador.Falha.SEM_PERMISSAO ->
                        "Permissão de localização negada."
                    Localizador.Falha.PERMISSAO_APROXIMADA ->
                        "Permissão de localização aproximada não serve. " +
                                "Conceda localização precisa nas configurações do aplicativo."
                    else ->
                        "Não consegui uma leitura de GPS. Tente em local mais aberto."
                }
                return@buscar
            }
            resolver(local, minha)
        }
    }

    /**
     * Duas consultas em paralelo: o banco local, que da a rua e o cruzamento, e o
     * geocodificador do sistema, que da o numero e, quando nao ha mapa baixado,
     * tambem a rua, o bairro e a cidade. A frase so e montada quando as duas
     * responderem, ou quando o geocodificador estourar o tempo.
     */
    private fun resolver(local: Location, minha: Int) {
        val coleta = Coleta(minha)
        coleta.local = local

        trabalhador.execute {
            val redor = try {
                banco.redor(local.latitude, local.longitude)
            } catch (e: Exception) { Redor(null, null, emptyList()) }
            val cruz = redor.atual?.let {
                try { banco.cruzamentoMaisProximo(local.latitude, local.longitude, it.nome) }
                catch (e: Exception) { null }
            }
            val coberto = try { banco.cobre(local.latitude, local.longitude) } catch (e: Exception) { false }
            principal.post {
                if (coleta.geracao != geracao) return@post
                coleta.redor = redor
                coleta.cruzamento = cruz
                coleta.coberto = coberto
                coleta.bancoPronto = true
                talvezMontar(coleta)
            }
        }

        if (!temRede() || !Geocoder.isPresent()) {
            coleta.semInternet = true
            coleta.geocoderPronto = true
            talvezMontar(coleta)
            return
        }

        val geocoder = Geocoder(this, Locale("pt", "BR"))
        val prazo = Runnable {
            if (!coleta.geocoderPronto) {
                coleta.geocoderPronto = true
                talvezMontar(coleta)
            }
        }
        principal.postDelayed(prazo, esperaGeocoderMs)

        try {
            geocoder.getFromLocation(local.latitude, local.longitude, 1,
                object : Geocoder.GeocodeListener {
                    override fun onGeocode(enderecos: MutableList<Address>) {
                        principal.post {
                            if (coleta.geocoderPronto) return@post
                            principal.removeCallbacks(prazo)
                            val e = enderecos.firstOrNull()
                            coleta.numero = e?.subThoroughfare
                            coleta.ruaGeocoder = e?.thoroughfare
                            coleta.geocoderPronto = true
                            talvezMontar(coleta)
                        }
                    }

                    override fun onError(mensagem: String?) {
                        principal.post {
                            if (coleta.geocoderPronto) return@post
                            principal.removeCallbacks(prazo)
                            coleta.semInternet = true
                            coleta.geocoderPronto = true
                            talvezMontar(coleta)
                        }
                    }
                })
        } catch (e: Exception) {
            principal.removeCallbacks(prazo)
            coleta.semInternet = true
            coleta.geocoderPronto = true
            talvezMontar(coleta)
        }
    }

    private fun talvezMontar(c: Coleta) {
        if (c.geracao != geracao) return
        if (!c.bancoPronto || !c.geocoderPronto) return
        campoResultado.text = montarFrase(c)
        campoAviso.text = Rastreio.descricao()
    }

    /**
     * A frase.
     *
     * Formato fixo, tudo numa sequencia so, sem rotulos dizendo de onde veio cada
     * pedaco: rua, numero, esquina, tudo o que ha ao redor por distancia, avisos,
     * horario. O numero so o geocodificador da; a distancia so o mapa da; entao a
     * origem se deduz sozinha e um rotulo em cada leitura seria so tempo gasto.
     *
     * Nada e omitido. Sai a lista inteira do que o mapa conhece ate 150 metros, ruas
     * e referencias juntas, ordenadas pela distancia e nao pela categoria, porque
     * quem anda se importa com o que esta perto e nao com a taxonomia do dado. A
     * unica coisa que nao se repete e um nome ja dito na mesma frase.
     *
     * O horario e o da medicao, nao o da montagem da frase.
     */
    private fun montarFrase(c: Coleta): String {
        val local = c.local ?: return "Sem posição."
        val partes = ArrayList<String>()
        val ditos = HashSet<String>()
        val redor = c.redor ?: Redor(null, null, emptyList())
        val atual = redor.atual

        if (atual != null) {
            // O numero so entra se o geocodificador estiver falando da mesma rua que
            // o mapa. Numero da rua vizinha e pior que numero nenhum.
            val numero = c.numero
            if (numero != null && Nomes.mesmaRua(c.ruaGeocoder, atual.nome)) {
                partes.add("${atual.nome}, $numero")
            } else {
                partes.add(atual.nome)
            }
            ditos.add(atual.nome)

            val cruz = c.cruzamento
            if (cruz != null) {
                val outras = cruz.nomes.filter { !Nomes.mesmaRua(it, atual.nome) }
                if (outras.isNotEmpty()) {
                    partes.add("${outras.joinToString(" e ")} a ${cruz.distancia.roundToInt()} metros")
                    ditos.addAll(outras)
                }
            }
        } else {
            // Sem rua sob os pes, vale o endereco do geocodificador, e o mapa entra
            // dizendo qual e a rua mais proxima e a que distancia.
            val ruaGeo = c.ruaGeocoder
            if (ruaGeo != null) {
                val numero = c.numero
                partes.add(if (numero != null) "$ruaGeo, $numero" else ruaGeo)
            }
            val proxima = redor.proxima
            if (proxima != null && proxima.distancia <= Banco.TETO_REFERENCIA) {
                partes.add("rua mais próxima ${proxima.nome} a ${proxima.distancia.roundToInt()} metros")
                ditos.add(proxima.nome)
            } else if (ruaGeo == null) {
                partes.add(
                    when {
                        c.semInternet && !c.coberto -> "não há mapa baixado nem conexão"
                        c.semInternet -> "sem conexão e nenhuma rua conhecida por perto"
                        !c.coberto -> "estado não baixado e endereço não encontrado"
                        else -> "nenhuma rua conhecida por perto"
                    }
                )
            }
        }

        for (a in redor.tudo) {
            if (a.nome in ditos) continue
            if (ditos.any { Nomes.mesmaRua(it, a.nome) }) continue
            ditos.add(a.nome)
            partes.add("${a.nome} a ${a.distancia.roundToInt()} metros")
        }

        if (c.semInternet && atual != null) partes.add("sem internet, número indisponível")
        if (!c.coberto && redor.tudo.isEmpty()) partes.add("estado não baixado")

        if (local.hasAccuracy() && local.accuracy > limiarAvisoPrecisao) {
            partes.add("precisão de ${local.accuracy.roundToInt()} metros")
        }

        val quando = if (local.time > 0) Date(local.time) else Date()
        partes.add("às ${relogio.format(quando)}")
        return partes.joinToString(", ") + "."
    }

    private fun temRede(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val rede = cm.activeNetwork ?: return false
        val cap = cm.getNetworkCapabilities(rede) ?: return false
        return cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
