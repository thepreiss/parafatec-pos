package com.smartparking.app.model

import com.google.firebase.firestore.DocumentId

/**
 * Representa um token de acesso temporário para auto-atendimento de mensalistas.
 */
data class RegistroAutoAtendimento(
    @DocumentId val id: String = "", // Este será o TOKEN (ex: K9X2P4)
    val placa: String = "",         // Usado como senha no PWA
    val veiculoTipo: Int = 2,       // 1=Moto, 2=Carro
    val criadoEm: Long = System.currentTimeMillis(),
    val concluido: Boolean = false,
    val concluidoEm: Long? = null,
    val mensalistaId: String? = null
)
