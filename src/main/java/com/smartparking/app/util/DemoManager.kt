package com.smartparking.app.util

import com.google.firebase.auth.FirebaseAuth

/**
 * Utilitário para gerenciar o "Modo Demo" (Isolamento de dados) no POS.
 */
object DemoManager {
    private val DEMO_EMAILS = listOf("demo-google@example.com", "a@a.com")

    /**
     * Verifica se o usuário atual é um usuário de demonstração ou teste.
     */
    fun isDemoUser(): Boolean {
        val user = FirebaseAuth.getInstance().currentUser
        return user?.email?.lowercase() in DEMO_EMAILS
    }

    /**
     * Retorna o sufixo das coleções baseado no tipo de usuário.
     * Retorna "_demo" para revisores/devs e "" para usuários reais.
     */
    fun getSuffix(): String {
        return if (isDemoUser()) "_demo" else ""
    }
}
