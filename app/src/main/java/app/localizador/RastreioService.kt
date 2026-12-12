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
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

/**
 * Mantem o receptor de posicao ligado.
 *
 * Roda em primeiro plano e so encerra quando voce mandar encerrar: nao para ao trocar
 * de aplicativo nem ao apagar a tela. O objetivo unico e que a posicao esteja pronta
 * quando o botao for tocado, em vez de comecar a ser procurada nesse instante.
 *
 * A notificacao permanente nao e escolha deste aplicativo. O Android exige um servico
 * em primeiro plano, com notificacao visivel, para qualquer uso continuado de
 * localizacao, e nao ha como esconde-la. Ela traz uma acao de encerrar, que faz o
 * mesmo que o botao Encerrar da tela principal.
 */
class RastreioService : Service() {

    companion object {
        const val CANAL = "rastreio"
        const val AVISO = 2
        const val ACAO_ENCERRAR = "app.localizador.ENCERRAR_RASTREIO"

        fun ligar(contexto: Context) {
            if (contexto.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) !=
                PackageManager.PERMISSION_GRANTED
            ) return
            try {
                contexto.startForegroundService(Intent(contexto, RastreioService::class.java))
            } catch (e: Exception) {
                // Sem permissao ou fora de foco: o Localizador segue pelo caminho lento.
            }
        }

        fun desligar(contexto: Context) {
            try {
                contexto.startService(
                    Intent(contexto, RastreioService::class.java).setAction(ACAO_ENCERRAR)
                )
            } catch (e: Exception) {
                contexto.stopService(Intent(contexto, RastreioService::class.java))
            }
        }
    }

    private var trava: PowerManager.WakeLock? = null
    private var ouvinte: LocationListener? = null
    private var pedido = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        if (intent?.action == ACAO_ENCERRAR) {
            encerrar()
            return START_NOT_STICKY
        }
        criarCanal()
        startForeground(AVISO, aviso())
        ligarReceptor()
        // START_STICKY: se o sistema matar o servico por pressao de memoria, ele volta.
        return START_STICKY
    }

    private fun ligarReceptor() {
        if (pedido) return
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            encerrar()
            return
        }
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager

        val ouv = object : LocationListener {
            override fun onLocationChanged(loc: Location) {
                Rastreio.receber(loc)
            }

            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        ouvinte = ouv

        try {
            var algum = false
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER, 1000L, 0f, ouv, Looper.getMainLooper()
                )
                algum = true
            }
            if (lm.allProviders.contains(LocationManager.FUSED_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.FUSED_PROVIDER, 1000L, 0f, ouv, Looper.getMainLooper()
                )
                algum = true
            } else if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER, 1000L, 0f, ouv, Looper.getMainLooper()
                )
                algum = true
            }
            if (!algum) {
                encerrar()
                return
            }
        } catch (e: SecurityException) {
            encerrar()
            return
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val t = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "localizador:rastreio")
        t.setReferenceCounted(false)
        t.acquire()
        trava = t

        pedido = true
        Rastreio.ativo = true
    }

    private fun encerrar() {
        soltarReceptor()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun soltarReceptor() {
        val ouv = ouvinte
        if (ouv != null) {
            try {
                val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
                lm.removeUpdates(ouv)
            } catch (e: Exception) {
                // nada a remover
            }
        }
        ouvinte = null
        pedido = false
        try { trava?.release() } catch (e: Exception) { }
        trava = null
        Rastreio.ativo = false
    }

    override fun onDestroy() {
        soltarReceptor()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ aviso

    private fun criarCanal() {
        val gerente = getSystemService(NotificationManager::class.java)
        if (gerente.getNotificationChannel(CANAL) != null) return
        val canal = NotificationChannel(
            CANAL, "Rastreamento de posição", NotificationManager.IMPORTANCE_LOW
        )
        canal.description = "Mantém o receptor de satélite ligado para respostas rápidas."
        canal.setShowBadge(false)
        gerente.createNotificationChannel(canal)
    }

    private fun aviso(): Notification {
        val abrir = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val encerrar = PendingIntent.getService(
            this, 1,
            Intent(this, RastreioService::class.java).setAction(ACAO_ENCERRAR),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CANAL)
            .setContentTitle("Localizador pronto")
            .setContentText("O receptor está ligado para responder na hora.")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(abrir)
            .addAction(Notification.Action.Builder(null, "Encerrar", encerrar).build())
            .build()
    }
}
