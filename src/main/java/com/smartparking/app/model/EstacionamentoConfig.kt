package com.smartparking.app.model

/**
 * Representa as configurações globais do estacionamento.
 */
data class EstacionamentoConfig(
    val nome: String = "",
    val endereco: String = "",
    val telefone: String = "",
    val horario: String = "",
    val cnpj: String = ""
)
