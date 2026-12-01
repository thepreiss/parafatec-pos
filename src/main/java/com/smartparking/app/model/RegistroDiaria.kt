package com.smartparking.app.model

import com.google.firebase.firestore.DocumentId
// import java.time.Instant (removed for API 22 compatibility)

import com.google.firebase.firestore.PropertyName

/**
 * Representa um veículo visitando e tarifando estacionado pontualmente (Diarista).
 */
data class RegistroDiaria(
    @DocumentId
    var id: String = "",
    var placa: String = "",
    var veiculoTipo: Int = 2, // 1=Moto, 2=Carro
    var entryPeriod: Int = 1, // 1=Manhã, 2=Tarde, 3=Noite (Campo período do dia na entrada)
    var entradaTimestamp: Long = System.currentTimeMillis(),
    
    // Preenchidos apenas no final (Checkout)
    var saidaTimestamp: Long? = null,
    
    @get:PropertyName("isPago")
    @set:PropertyName("isPago")
    var isPago: Boolean = false,
    
    var valorCobrado: Double? = null,
    var valorDiariaEntrada: Double? = null, // Gravado no momento da entrada para garantir mesma tarifação na reimpressão

    var formaPagamento: Int? = null, // 1=Dinheiro, 2=Pix, 3=CC, 4=CD
    var metodoPagamento: String? = null,
    
    @get:PropertyName("mensalIstaIdRef")
    @set:PropertyName("mensalIstaIdRef")
    var mensalIstaIdRef: String? = null,
    
    var capacete: Int? = null,
    
    @get:PropertyName("capacetes")
    @set:PropertyName("capacetes")
    var capacetes: List<Int> = emptyList(),
    
    var status: Int = 0, // 0 = No Pátio, 1 = Finalizado, 2 = Evasão
    
    var origem: String? = null,
    
    @get:PropertyName("impresso")
    @set:PropertyName("impresso")
    var impresso: Boolean = false,
    
    @get:PropertyName("isUsoExtraMensalista")
    @set:PropertyName("isUsoExtraMensalista")
    var isUsoExtraMensalista: Boolean = false
)
