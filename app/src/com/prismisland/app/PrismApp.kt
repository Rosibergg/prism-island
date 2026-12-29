package com.prismisland.app

import android.app.Application

/**
 * v1.7.3: Application propria so pra instalar a captura de crash
 * nao tratado o mais cedo possivel (cobre MainActivity, servico,
 * listener e boot). Registra o stack no diagnostico e DEPOIS
 * entrega pro handler anterior: o crash continua acontecendo e
 * aparecendo pro usuario, so deixa evidencia no Copiar diagnostico.
 */
class PrismApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            Diag.logCrash(this, thread, e)
            previous?.uncaughtException(thread, e)
        }
    }
}
