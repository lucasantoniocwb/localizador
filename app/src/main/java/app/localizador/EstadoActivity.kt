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
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Tela de um estado.
 *
 * Diz se ele esta baixado, quando e quanto ocupa, e oferece o que faz sentido: baixar
 * ou atualizar, e remover apenas quando ha algo para remover.
 *
 * Enquanto a montagem roda, esta tela e onde o andamento aparece, num campo que e
 * regiao dinamica assertiva, exatamente como o campo de resultado da tela principal.
 * A escolha e deliberada: um anuncio que corta outro e o preco de saber que a coisa
 * esta viva, e silencio e indistinguivel de travamento.
 */
class EstadoActivity : Activity() {

    companion object {
        const val EXTRA_SIGLA = "sigla"
    }

    private lateinit var banco: Banco
    private lateinit var estado: Estado
    private lateinit var campoSituacao: TextView
    private lateinit var campoAndamento: TextView
    private lateinit var botaoBaixar: Button
    private lateinit var botaoRemover: Button
    private lateinit var botaoCancelar: Button

    private val principal = Handler(Looper.getMainLooper())
    private val trabalhador = Executors.newSingleThreadExecutor()
    private val dataCurta = SimpleDateFormat("d 'de' MMMM 'de' yyyy", Locale("pt", "BR"))

    private var instalado: EstadoInstalado? = null
    private var pedindoNotificacao = false

    private val aoProgredir: (String, Int) -> Unit = { texto, _ ->
        principal.post {
            campoAndamento.text = texto
            if (Progresso.estado == Progresso.CONCLUIDO && Progresso.sigla == estado.sigla) {
                voltarParaPrincipal()
            } else if (!Progresso.ocupado) {
                ajustarBotoes()
                recarregar()
            }
        }
    }

    override fun onCreate(salvo: Bundle?) {
        super.onCreate(salvo)
        setContentView(R.layout.activity_estado)

        banco = Banco.de(this)
        val sigla = intent.getStringExtra(EXTRA_SIGLA)
        val achado = sigla?.let { Estados.porSigla(it) }
        if (achado == null) {
            finish()
            return
        }
        estado = achado
        title = estado.nome

        campoSituacao = findViewById(R.id.campoSituacao)
        campoAndamento = findViewById(R.id.campoAndamento)
        botaoBaixar = findViewById(R.id.botaoBaixar)
        botaoRemover = findViewById(R.id.botaoRemover)
        botaoCancelar = findViewById(R.id.botaoCancelar)

        botaoBaixar.setOnClickListener { confirmarMontagem() }
        botaoRemover.setOnClickListener { confirmarRemocao() }
        botaoCancelar.setOnClickListener { MontagemService.cancelar(this) }

        campoSituacao.text = "${estado.nome}. Verificando."
        campoAndamento.text = ""
        ajustarBotoes()
        recarregar()
    }

    override fun onResume() {
        super.onResume()
        Progresso.inscrever(aoProgredir)
        if (Progresso.descricao.isNotEmpty() && Progresso.sigla == estado.sigla) {
            campoAndamento.text = Progresso.descricao
        }
        ajustarBotoes()
        recarregar()
    }

    override fun onPause() {
        super.onPause()
        Progresso.descrever(aoProgredir)
    }

    override fun onDestroy() {
        Progresso.descrever(aoProgredir)
        trabalhador.shutdown()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ estado

    private fun recarregar() {
        trabalhador.execute {
            val achado = try {
                banco.instalados().firstOrNull { it.sigla == estado.sigla }
            } catch (e: Exception) {
                null
            }
            principal.post {
                instalado = achado
                campoSituacao.text = descrever()
                ajustarBotoes()
            }
        }
    }

    private fun descrever(): String {
        val i = instalado
            ?: return "${estado.nome}. Não baixado. Use o botão Baixar mapa."
        val mb = (i.bytes / (1024 * 1024)).toInt()
        return "${estado.nome}. Baixado em ${dataCurta.format(Date(i.data))}, $mb megabytes."
    }

    private fun ajustarBotoes() {
        val montando = Progresso.ocupado
        val temMapa = instalado != null

        botaoBaixar.visibility = if (montando) View.GONE else View.VISIBLE
        botaoBaixar.text = if (temMapa) "Atualizar mapa" else "Baixar mapa"
        botaoBaixar.isEnabled = !montando

        botaoRemover.visibility = if (!montando && temMapa) View.VISIBLE else View.GONE
        botaoCancelar.visibility = if (montando) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------------ acoes

    private fun confirmarMontagem() {
        if (Progresso.ocupado) {
            campoAndamento.text = "Já existe uma montagem em andamento: ${Progresso.descricao}"
            return
        }
        val atualizando = instalado != null
        val texto = StringBuilder()
        texto.append("Vou baixar e montar o mapa de ${estado.nome}, com todas as ruas e ")
        texto.append("esquinas do estado. O download tem dezenas ou centenas de megabytes ")
        texto.append("e o processamento leva vários minutos. O recomendado é fazer no Wi-Fi, ")
        texto.append("com o aparelho na tomada. Você pode usar o telefone para outras coisas ")
        texto.append("enquanto isso.")
        if (atualizando) {
            texto.append(" O mapa atual continua funcionando até o novo ficar pronto.")
        }
        AlertDialog.Builder(this)
            .setTitle(if (atualizando) "Atualizar ${estado.nome}" else "Baixar ${estado.nome}")
            .setMessage(texto.toString())
            .setPositiveButton(if (atualizando) "Atualizar" else "Baixar") { _, _ -> comecar() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun comecar() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED && !pedindoNotificacao
        ) {
            pedindoNotificacao = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
            return
        }
        campoAndamento.text = "${estado.nome}: iniciando."
        MontagemService.iniciar(this, estado.sigla)
        ajustarBotoes()
    }

    override fun onRequestPermissionsResult(
        codigo: Int, permissoes: Array<out String>, resultados: IntArray
    ) {
        super.onRequestPermissionsResult(codigo, permissoes, resultados)
        if (codigo != 3) return
        // A montagem comeca de qualquer jeito. Sem a permissao ela apenas roda sem
        // aviso na barra de notificacoes, o que nao a impede de terminar.
        comecar()
    }

    private fun confirmarRemocao() {
        AlertDialog.Builder(this)
            .setTitle("Remover ${estado.nome}")
            .setMessage("O mapa de ${estado.nome} será apagado do aparelho.")
            .setPositiveButton("Remover") { _, _ ->
                trabalhador.execute {
                    banco.soltar(estado.sigla)
                    banco.arquivoDe(estado.sigla).delete()
                    principal.post {
                        campoAndamento.text = "${estado.nome} removido."
                        recarregar()
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun voltarParaPrincipal() {
        Progresso.liberar()
        val i = Intent(this, MainActivity::class.java)
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        i.putExtra(MainActivity.EXTRA_RECADO, "${estado.nome} pronto. O mapa já está disponível.")
        startActivity(i)
        finish()
    }
}
