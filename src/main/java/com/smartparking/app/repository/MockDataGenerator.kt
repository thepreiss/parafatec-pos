package com.smartparking.app.repository

import com.google.firebase.firestore.FirebaseFirestore
import com.smartparking.app.model.*
import com.smartparking.app.util.DemoManager
import kotlinx.coroutines.tasks.await
import java.util.*

/**
 * Gerador de dados fictícios para demonstração e revisão (POS).
 */
class MockDataGenerator(private val db: FirebaseFirestore) {

    suspend fun seedIfEmpty() {
        if (!DemoManager.isDemoUser()) return
        
        val suffix = DemoManager.getSuffix()
        
        try {
            // 1. Seed Configurações (Preços)
            val precoRef = db.collection("configuracoes" + suffix).document("tabela_atual")
            val precoSnap = precoRef.get().await()
            if (!precoSnap.exists()) {
                precoRef.set(PrecoConfig()).await()
            }

            // 2. Seed Mensalistas Demo
            val mensalistasSnap = db.collection("mensalistas" + suffix).limit(1).get().await()
            if (mensalistasSnap.isEmpty) {
                generateMensalistas(suffix)
            }

            // 3. Seed Movimentações (Pátio e Histórico)
            val patioSnap = db.collection("patio_diarias" + suffix).limit(1).get().await()
            if (patioSnap.isEmpty) {
                generateMovements(suffix)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private suspend fun generateMensalistas(suffix: String) {
        val nomes = listOf(
            "Carlos Eduardo Silva", "Ana Beatriz Santos", "Ricardo Lopes", 
            "Juliana Ferreira", "Marcos Paulo Souza"
        )
        
        nomes.forEachIndexed { index, nome ->
            val mensalista = Mensalista(
                nome = nome,
                celular = "(11) 9${8000 + index}-${1000 + index}",
                statusPagamento = when (index) {
                    2 -> 2 // Não pago
                    1 -> 1 // Em atraso
                    else -> 0 // Em dia
                },
                qrToken = "demo_token_$index",
                dataInicio = "2026-01-01"
            )
            val ref = db.collection("mensalistas" + suffix).add(mensalista).await()
            
            // Adicionar pagamentos para os que estão em dia
            if (index != 2) {
                val pagRef = db.collection("mensalistas" + suffix).document(ref.id).collection("pagamentos")
                pagRef.add(PagamentoMensalidade(
                    mesReferencia = 1,
                    anoReferencia = 2026,
                    valorPago = 120.0,
                    dataPagamento = "05/01/2026",
                    formaPagamento = 2, // Pix
                    registradoPor = "Sistema Demo"
                )).await()
                pagRef.add(PagamentoMensalidade(
                    mesReferencia = 2,
                    anoReferencia = 2026,
                    valorPago = 120.0,
                    dataPagamento = "05/02/2026",
                    formaPagamento = 1, // Dinheiro
                    registradoPor = "Sistema Demo"
                )).await()
            }
        }
    }

    private suspend fun generateMovements(suffix: String) {
        val calendar = Calendar.getInstance()
        val now = calendar.timeInMillis
        
        // Veículos no pátio (Status 0)
        val placas = listOf("ABC1234", "XYZ9999", "KMT4455", "POS2026")
        placas.forEachIndexed { i, placa ->
            db.collection("patio_diarias" + suffix).add(RegistroDiaria(
                placa = placa,
                veiculoTipo = if (i % 2 == 0) 2 else 1,
                entradaTimestamp = now - (3600000 * (i + 1)), // 1h, 2h, 3h... atrás
                status = 0
            )).await()
        }

        // Adicionar um Mensalista no Pátio (Status 0 com mensalIstaIdRef)
        val mensalistaRef = db.collection("mensalistas" + suffix).whereEqualTo("qrToken", "demo_token_0").get().await()
        if (!mensalistaRef.isEmpty) {
            val mid = mensalistaRef.documents[0].id
            db.collection("patio_diarias" + suffix).add(RegistroDiaria(
                placa = "MENS-001",
                veiculoTipo = 2,
                entradaTimestamp = now - 1800000, // 30 min atrás
                mensalIstaIdRef = mid,
                isPago = false,
                status = 0
            )).await()
        }

        // Histórico de saídas pagas (Para gerar gráficos no relatório)
        // Gerar 20 saídas em dias diferentes
        for (i in 1..20) {
            val entryTime = now - (86400000L * i) // i dias atrás
            db.collection("patio_diarias" + suffix).add(RegistroDiaria(
                placa = "OLD${1000 + i}",
                veiculoTipo = 2,
                entradaTimestamp = entryTime,
                saidaTimestamp = entryTime + 7200000, // 2h depois
                valorCobrado = 15.0,
                formaPagamento = if (i % 3 == 0) 2 else 1, // Diversificando entre Pix e Dinheiro
                metodoPagamento = if (i % 3 == 0) "PIX" else "DINHEIRO",
                isPago = true,
                status = 1
            )).await()
        }
    }
}
