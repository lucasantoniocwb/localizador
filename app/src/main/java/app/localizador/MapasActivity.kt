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

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * Lista dos estados. Cada um leva a sua propria tela, onde ficam a situacao, os
 * botoes e o andamento da montagem.
 *
 * A lista so e redesenhada quando o texto de algum item muda de verdade. Redesenhar
 * significa destruir os botoes e criar outros, e isso joga o foco do leitor de tela
 * de volta ao topo, o que para quem navega por toque e indistinguivel de a tela ter
 * voltado ao comeco sozinha.
 */
class MapasActivity : Activity() {

    private lateinit var banco: Banco
    private lateinit var campoEstado: TextView
    private lateinit var lista: LinearLayout

    private val principal = Handler(Looper.getMainLooper())
    private val trabalhador = Executors.newSingleThreadExecutor()

    private var instalados: Map<String, EstadoInstalado> = emptyMap()
    private var desenhado: List<String> = emptyList()

    override fun onCreate(salvo: Bundle?) {
        super.onCreate(salvo)
        setContentView(R.layout.activity_mapas)

        banco = Banco.de(this)
        campoEstado = findViewById(R.id.campoEstado)
        lista = findViewById(R.id.listaEstados)
        desenharLista()
    }

    override fun onResume() {
        super.onResume()
        recarregar()
    }

    override fun onDestroy() {
        trabalhador.shutdown()
        super.onDestroy()
    }

    private fun recarregar() {
        trabalhador.execute {
            val mapa = try {
                banco.instalados().associateBy { it.sigla }
            } catch (e: Exception) {
                emptyMap()
            }
            principal.post {
                instalados = mapa
                desenharLista()
                campoEstado.text = when {
                    Progresso.ocupado -> Progresso.descricao
                    mapa.isEmpty() -> "Nenhum estado baixado. Escolha um da lista."
                    mapa.size == 1 -> "Um estado baixado."
                    else -> "${mapa.size} estados baixados."
                }
            }
        }
    }

    private fun desenharLista() {
        val textos = Estados.TODOS.map { descrever(it) }
        if (textos == desenhado && lista.childCount == textos.size) return
        desenhado = textos
        lista.removeAllViews()
        for ((i, e) in Estados.TODOS.withIndex()) {
            val b = Button(this)
            b.text = textos[i]
            b.textSize = 18f
            b.minHeight = (64 * resources.displayMetrics.density).toInt()
            b.setOnClickListener {
                val intencao = Intent(this, EstadoActivity::class.java)
                intencao.putExtra(EstadoActivity.EXTRA_SIGLA, e.sigla)
                startActivity(intencao)
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = (8 * resources.displayMetrics.density).toInt()
            lista.addView(b, lp)
        }
    }

    private fun descrever(e: Estado): String {
        val i = instalados[e.sigla] ?: return "${e.nome}. Não baixado."
        val mb = (i.bytes / (1024 * 1024)).toInt()
        return "${e.nome}. Baixado, $mb megabytes."
    }
}
