package com.smartparking.app.model

import com.google.firebase.firestore.DocumentId

/**
 * Representa os veículos associados a um mensalista.
 */
data class VeiculoMensalista(
    val placa: String = "",
    val tipo: Int = 2 // 1=Moto, 2=Carro, 3=Bicicleta
)

/**
 * Modelo otimizado para economia de dados do Firebase.
 * Variáveis curtas ou "enum-likeparameters" para consumir menos Storage e Read Bytes.
 */
data class Mensalista(
    var id: String = "",
    val nome: String = "",
    val cpf: String? = null,
    val dataNascimento: String? = null,
    val endereco: String = "",
    val numero: String = "",
    val bairro: String = "",
    val cidadeIbge: Int = 3550308, // Padrão S.Paulo caso nulo. Economiza caracteres em texto.
    val telefone: String? = null,
    val celular: String = "",
    val curso: Int = 1, // 1=ADS, 2=Gestão, 3=Jogos, 4=Logística, 5=Têxtil, 6=Segurança, 7=Moda, 8=Outros
    val periodo: Int = 1, // 1=Manhã, 2=Tarde, 3=Noite
    val semestre: Int = 1, // 1 até 8
    val veiculos: List<VeiculoMensalista> = emptyList(), // O Mensalista pode ter um Carro e uma Moto simultâneos na conta
    val dataInicio: String = "",
    val qrToken: String = "", // Hash MD5 ou UUID gerado no momento do cadastro (para checar qrcode off)
    val statusPagamento: Int = 2, // 0=Em dia, 1=Em atraso, 2=Não pago
    val ultimaDataPagamento: String = "", // "dd/MM/yyyy"
    val status: String = "ativo"
)

fun calcularStatusPagamento(ultimaData: String): Int {
    if (ultimaData.isBlank()) return 2 // Não pago
    return try {
        val sdf = java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.getDefault())
        val dataPagamento = sdf.parse(ultimaData) ?: return 2
        
        val calPagamento = java.util.Calendar.getInstance()
        calPagamento.time = dataPagamento
        
        val calHoje = java.util.Calendar.getInstance()
        
        val anos = calHoje.get(java.util.Calendar.YEAR) - calPagamento.get(java.util.Calendar.YEAR)
        val meses = (anos * 12) + calHoje.get(java.util.Calendar.MONTH) - calPagamento.get(java.util.Calendar.MONTH)
        
        when {
            meses >= 2 -> 2 // Não pago
            meses == 1 -> 1 // Em atraso
            else -> 0 // Em dia
        }
    } catch(e: Exception) {
        2 // Fallback em caso de formatação inválida
    }
}
