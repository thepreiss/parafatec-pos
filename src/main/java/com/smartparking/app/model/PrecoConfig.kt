package com.smartparking.app.model

import com.google.firebase.firestore.DocumentId

/**
 * Representa os preços vigentes configurados no sistema.
 */
data class PrecoConfig(
    val id: String = "tabela_atual", // Centralizamos todas as confs numa tabela principal para ler rápido
    
    // Tabela Diária Moto, Carro, Bicicleta (respectivamente 1, 2, 3)
    val motoDiurno: Double = 5.0,
    val motoNoturno: Double = 6.0,
    val motoAdicional: Double = 2.0, // Hora Adicional
    
    val carroDiurno: Double = 10.0,
    val carroNoturno: Double = 12.0,
    val carroAdicional: Double = 3.0,

    val bicicletaDiurno: Double = 3.0,
    val bicicletaNoturno: Double = 4.0,
    
    // Configurações de hora de corte para iniciar o tarifário "Noturno"
    val inicioNoturnoIsoFormat: String = "18:00:00",
    
    // Preços de Mensalidade (Novos campos v2.3.0)
    val mensalidadeMotoDiurno: Double = 0.0,
    val mensalidadeMotoNoturno: Double = 0.0,
    val mensalidadeCarroDiurno: Double = 0.0,
    val mensalidadeCarroNoturno: Double = 0.0,
    val mensalidadeBicicletaDiurno: Double = 0.0,
    val mensalidadeBicicletaNoturno: Double = 0.0,
    val vagasCapacete: Int = 0
)
