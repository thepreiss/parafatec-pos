package com.smartparking.app.model

import com.google.firebase.firestore.DocumentId

/**
 * Model que representa um recibo/lançamento de renovação de um Plano Mensalista.
 * Será armazenado como uma sub-collection do Aluno para manter a integridade dos dados e otimizar as buscas.
 */
data class PagamentoMensalidade(
    @DocumentId val id: String = "",
    val mensalistaId: String = "",
    val mesReferencia: Int = 1,
    val anoReferencia: Int = 2026,
    val dataVencimento: String = "",
    val dataPagamento: String = "",
    val formaPagamento: Int = 1, // 1=Dinheiro, 2=Pix, 3=Credito, 4=Debito, 5=Isento
    val valorPago: Double = 0.0,
    val observacoes: String = "",
    val registradoPor: String = "" // Guardando o operador que lançou via sessão ativa
)
