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

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager

/**
 * Servico em primeiro plano que executa a montagem.
 *
 * A montagem de um estado leva de muitos minutos a algumas dezenas de minutos entre
 * baixar e processar. Presa a uma tela, ela morria assim que o aparelho fosse usado
 * para outra coisa, e todo o trabalho se perdia. Aqui ela roda fora da tela, com
 * notificacao de progresso e uma trava que impede o processador de dormir. A tela
 * pode ir e vir; o trabalho continua.
 */
class MontagemService : Service() {

    companion object {
        const val CANAL = "montagem"
        const val AVISO = 1
        const val EXTRA_SIGLA = "sigla"
        const val ACAO_CANCELAR = "app.localizador.CANCELAR"

        fun iniciar(contexto: Context, sigla: String) {
            val i = Intent(contexto, MontagemService::class.java)
            i.putExtra(EXTRA_SIGLA, sigla)
            contexto.startForegroundService(i)
        }

        fun cancelar(contexto: Context) {
            Progresso.cancelado = true
            val i = Intent(contexto, MontagemService::class.java)
            i.action = ACAO_CANCELAR
            try { contexto.startService(i) } catch (e: Exception) { }
        }
    }

    private var trabalho: Thread? = null
    private var meuOuvinte: ((String, Int) -> Unit)? = null
    private var trava: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        criarCanal()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        if (intent?.action == ACAO_CANCELAR) {
            Progresso.cancelado = true
            return START_NOT_STICKY
        }
        val sigla = intent?.getStringExtra(EXTRA_SIGLA)
        val estado = sigla?.let { Estados.porSigla(it) }
        if (estado == null) {
            pararTudo()
            return START_NOT_STICKY
        }
        if (trabalho != null) return START_NOT_STICKY

        Progresso.comecar(estado)
        startForeground(AVISO, aviso(Progresso.descricao, Progresso.percentual))

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val t = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "localizador:montagem")
        t.setReferenceCounted(false)
        t.acquire(3 * 60 * 60 * 1000L)
        trava = t

        val meu: (String, Int) -> Unit = { texto, pct -> atualizarAviso(texto, pct) }
        meuOuvinte = meu
        Progresso.inscrever(meu)

        val fio = Thread {
            val banco = Banco.de(applicationContext)
            try {
                Montador(applicationContext, banco).montar(estado)
                Progresso.terminar(
                    true,
                    "${estado.nome} pronto. O mapa já está disponível."
                )
            } catch (e: InterruptedException) {
                Progresso.terminar(false, "Montagem de ${estado.nome} cancelada.")
            } catch (e: ErroRede) {
                Progresso.terminar(false, e.message ?: "Falha de rede.")
            } catch (e: ErroMontagem) {
                Progresso.terminar(false, e.message ?: "Falha na montagem.")
            } catch (e: PbfCorrompido) {
                Progresso.terminar(
                    false,
                    "O arquivo do mapa veio com defeito. Tente montar de novo."
                )
            } catch (e: OutOfMemoryError) {
                Progresso.terminar(
                    false,
                    "Faltou memória para montar ${estado.nome} neste aparelho."
                )
            } catch (e: Exception) {
                Progresso.terminar(
                    false,
                    "A montagem de ${estado.nome} foi interrompida. Você pode tentar de novo."
                )
            } finally {
                pararTudo()
            }
        }
        trabalho = fio
        fio.start()
        return START_NOT_STICKY
    }

    private fun pararTudo() {
        try { trava?.release() } catch (e: Exception) { }
        trava = null
        trabalho = null
        meuOuvinte?.let { Progresso.descrever(it) }
        meuOuvinte = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        Progresso.cancelado = true
        try { trava?.release() } catch (e: Exception) { }
        trava = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ aviso

    private fun criarCanal() {
        val gerente = getSystemService(NotificationManager::class.java)
        if (gerente.getNotificationChannel(CANAL) != null) return
        val canal = NotificationChannel(
            CANAL, "Montagem de mapas", NotificationManager.IMPORTANCE_LOW
        )
        canal.description = "Progresso do download e do processamento dos mapas."
        canal.setShowBadge(false)
        gerente.createNotificationChannel(canal)
    }

    private fun aviso(texto: String, pct: Int): Notification {
        val abrir = PendingIntent.getActivity(
            this, 0,
            Intent(this, MapasActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val cancelar = PendingIntent.getService(
            this, 1,
            Intent(this, MontagemService::class.java).setAction(ACAO_CANCELAR),
            PendingIntent.FLAG_IMMUTABLE
        )
        val construtor = Notification.Builder(this, CANAL)
            .setContentTitle("Montando o mapa")
            .setContentText(texto)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(abrir)
            .addAction(
                Notification.Action.Builder(null, "Cancelar", cancelar).build()
            )
        if (pct in 0..100) construtor.setProgress(100, pct, false)
        else construtor.setProgress(0, 0, true)
        return construtor.build()
    }

    private fun atualizarAviso(texto: String, pct: Int) {
        try {
            val gerente = getSystemService(NotificationManager::class.java)
            gerente.notify(AVISO, aviso(texto, pct))
        } catch (e: Exception) {
            // Sem permissao de notificacao o trabalho continua; so nao aparece aviso.
        }
    }
}
