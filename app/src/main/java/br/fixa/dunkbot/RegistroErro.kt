package br.fixa.dunkbot

import android.content.Context
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * v7: registro do ultimo erro, persistido em SharedPreferences, pra tela de
 * diagnostico mostrar a excecao em vez de o app so crashar em silencio
 * ("apresenta falhas continuas" + acessibilidade "nao esta funcionando"
 * era o processo morrendo em loop sem deixar rastro visivel pro Fixa).
 */
object RegistroErro {
    private const val PREFS = "dunkbot_erros"
    private const val CHAVE = "ultimo_erro"
    @Volatile private var handlerInstalado = false

    fun registrar(context: Context?, onde: String, e: Throwable) {
        try {
            Log.e("DunkBot", "Erro em $onde", e)
            val hora = SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(Date())
            val texto = "$hora [$onde] ${e.javaClass.simpleName}: ${e.message ?: "sem mensagem"}"
            context?.applicationContext
                ?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                ?.edit()?.putString(CHAVE, texto)?.apply()
        } catch (_: Throwable) {
            // Registrar erro nunca pode virar outro crash.
        }
    }

    fun ler(context: Context): String? = try {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(CHAVE, null)
    } catch (_: Throwable) {
        null
    }

    fun limpar(context: Context) {
        try {
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(CHAVE).apply()
        } catch (_: Throwable) {
        }
    }

    /**
     * Ultima rede de protecao: se algo nao tratado derrubar o processo,
     * grava o que foi antes de o Android encerrar o app, e delega pro
     * handler padrao (nao esconde o crash, so deixa o rastro).
     */
    fun instalarHandlerGlobal(context: Context) {
        if (handlerInstalado) return
        handlerInstalado = true
        try {
            val app = context.applicationContext
            val padrao = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, e ->
                registrar(app, "crash nao tratado (${thread.name})", e)
                if (padrao != null) padrao.uncaughtException(thread, e)
                else {
                    android.os.Process.killProcess(android.os.Process.myPid())
                    kotlin.system.exitProcess(10)
                }
            }
        } catch (_: Throwable) {
        }
    }
}
