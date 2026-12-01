package com.smartparking.app.repository

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.smartparking.app.util.DemoManager
import java.util.*

/**
 * Repositório para gerenciar a Trilha de Auditoria no POS.
 * Registra ações críticas (Criação, Edição, Exclusão) de forma centralizada.
 */
class AuditRepository(private val db: FirebaseFirestore = FirebaseFirestore.getInstance()) {

    /**
     * Registra uma ação na trilha de auditoria.
     */
    fun logAction(
        acao: String,
        entidade: String,
        entidadeId: String,
        resumo: String,
        detalhes: Any? = null
    ) {
        val user = FirebaseAuth.getInstance().currentUser
        val email = user?.email ?: "pos-terminal@example.com"
        
        val log = hashMapOf(
            "timestamp" to System.currentTimeMillis(),
            "app" to "pos",
            "usuarioEmail" to email,
            "acao" to acao,
            "entidade" to entidade,
            "entidadeId" to entidadeId,
            "resumo" to resumo
        )

        // Adiciona detalhes se existirem (serializa se não for String)
        if (detalhes != null) {
            log["detalhes"] = detalhes.toString()
        }

        val collectionName = "auditoria" + DemoManager.getSuffix()
        
        db.collection(collectionName)
            .add(log)
            .addOnFailureListener { e ->
                // Log de erro interno apenas, não deve travar a aplicação
                android.util.Log.e("AuditRepository", "Erro ao registrar auditoria", e)
            }
    }
}
