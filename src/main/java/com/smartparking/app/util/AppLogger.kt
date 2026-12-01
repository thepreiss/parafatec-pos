package com.smartparking.app.util

import android.os.Bundle
import android.util.Log
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.analytics.ktx.analytics
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.google.firebase.ktx.Firebase

/**
 * Utilitário centralizado para logs do sistema e telemetria.
 * Integra Logcat (debug), Firebase Crashlytics (logs e exceções) e Firebase Analytics.
 */
object AppLogger {
    private const val TAG = "ParaFatecPOS"
    private val crashlytics = FirebaseCrashlytics.getInstance()
    private val analytics = Firebase.analytics

    /**
     * Registra uma mensagem informativa.
     */
    fun info(message: String, context: String? = null) {
        val fullMsg = if (context != null) "[$context] $message" else message
        Log.i(TAG, fullMsg)
        crashlytics.log("INFO: $fullMsg")
    }

    /**
     * Registra um aviso no sistema.
     */
    fun warn(message: String, context: String? = null) {
        val fullMsg = if (context != null) "[$context] $message" else message
        Log.w(TAG, fullMsg)
        crashlytics.log("WARN: $fullMsg")
        
        // Também enviamos um evento para o Analytics para monitorar frequência de avisos
        val bundle = Bundle().apply {
            putString("message", message)
            putString("context", context ?: "unknown")
        }
        analytics.logEvent("system_warning", bundle)
    }

    /**
     * Registra um erro fatal ou não fatal, reportando ao Crashlytics.
     */
    fun error(message: String, throwable: Throwable? = null, context: String? = null) {
        val fullMsg = if (context != null) "[$context] $message" else message
        Log.e(TAG, fullMsg, throwable)
        
        crashlytics.setCustomKey("error_context", context ?: "general")
        crashlytics.log("ERROR: $fullMsg")
        
        if (throwable != null) {
            crashlytics.recordException(throwable)
        } else {
            // Se não houver throwable, criamos uma exceção genérica para ter o stacktrace no painel
            crashlytics.recordException(Exception(fullMsg))
        }

        // Analytics para erro
        val bundle = Bundle().apply {
            putString("error_msg", message)
            putString("context", context ?: "general")
        }
        analytics.logEvent("system_error", bundle)
    }

    /**
     * Registra um evento de negócio no Analytics.
     */
    fun event(eventName: String, params: Bundle? = null) {
        Log.d(TAG, "Event: $eventName | Params: $params")
        analytics.logEvent(eventName, params)
    }

    /**
     * Rastreia o volume de impressão e sucesso/falha.
     */
    fun trackPrint(type: String, printer: String, success: Boolean, details: String? = null) {
        val bundle = Bundle().apply {
            putString("print_type", type)
            putString("printer_type", printer)
            putBoolean("success", success)
            if (details != null) putString("details", details)
        }
        event("print_operation", bundle)
        if (!success) {
            warn("Falha na impressão: $type via $printer", "Printer")
        }
    }

    /**
     * Rastreia o uso de funcionalidades (menus e telas).
     */
    fun trackNavigation(screenName: String) {
        val bundle = Bundle().apply {
            putString("screen_name", screenName)
        }
        event("navigation_tap", bundle)
    }
}
