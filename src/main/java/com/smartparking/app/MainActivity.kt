package com.smartparking.app

import android.os.Bundle
import android.content.Context
import android.content.res.Configuration
import android.content.pm.ApplicationInfo
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.rememberLauncherForActivityResult
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
// import com.smartparking.app.BuildConfig // Removido, usaremos o prefixo no código
import com.smartparking.app.util.AppLogger
import com.smartparking.app.util.SunmiPrinterHelper
import com.smartparking.app.util.BluetoothPrinterHelper
import com.smartparking.app.util.ThermalPrinterUtil
import com.smartparking.app.util.CityMapper
import com.smartparking.app.util.UpdateManager
import com.smartparking.app.util.UpdateInfo
import com.smartparking.app.repository.POSRepository
import com.smartparking.app.model.PrecoConfig
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.smartparking.app.model.RegistroDiaria
import com.smartparking.app.model.Mensalista
import com.smartparking.app.model.VeiculoMensalista
import com.smartparking.app.model.QrScanResult
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import kotlinx.coroutines.tasks.await
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.clickable
import android.bluetooth.BluetoothAdapter

class MainActivity : ComponentActivity() {
    private lateinit var auth: FirebaseAuth
    private lateinit var sunmiPrinterHelper: SunmiPrinterHelper
    private lateinit var bluetoothPrinterHelper: BluetoothPrinterHelper
    private lateinit var repository: POSRepository
    private lateinit var updateManager: UpdateManager
    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        val bluetoothManager = getSystemService(android.content.Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager
        bluetoothManager.adapter
    }

    override fun attachBaseContext(newBase: Context) {
        val locale = Locale("pt", "BR")
        Locale.setDefault(locale)
        val config = Configuration(newBase.resources.configuration)
        config.setLocale(locale)
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }



    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        AppLogger.info("Iniciando MainActivity...", "Lifecycle")
        auth = FirebaseAuth.getInstance()
        sunmiPrinterHelper = SunmiPrinterHelper(this)
        bluetoothPrinterHelper = BluetoothPrinterHelper(this)
        repository = POSRepository()
        updateManager = UpdateManager(this)

        // Inicializar Firebase App Check
        FirebaseApp.initializeApp(this)
        val firebaseAppCheck = FirebaseAppCheck.getInstance()
        val isDebug = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (isDebug) {
            firebaseAppCheck.installAppCheckProviderFactory(
                DebugAppCheckProviderFactory.getInstance()
            )
            AppLogger.info("App Check: Debug Provider instalado", "Security")
        } else {
            AppLogger.info("App Check: Ignorado em Produção (compatibilidade POS AOSP)", "Security")
        }

        // CORREÇÃO CRÍTICA: setContent DEVE estar em onCreate(), não em onResume().
        // Em onResume(), a árvore Composable é completamente recriada a cada resume,
        // resetando o estado (updateInfo, isCheckingUpdate, etc.)
        setupContent()
    }

    private fun setupContent() {
        setContent {


            var userAuthenticated by remember { mutableStateOf(auth.currentUser != null) }
            var currentScreen by remember { mutableStateOf("home") }
            val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("app_prefs", android.content.Context.MODE_PRIVATE)
            var selectedPrinter by remember { mutableStateOf(prefs.getString("last_printer", "sunmi") ?: "sunmi") }
            var precos by remember { mutableStateOf<com.smartparking.app.model.PrecoConfig?>(null) }
            var config by remember { mutableStateOf<com.smartparking.app.model.EstacionamentoConfig?>(null) }
            var isStartupLoading by remember { mutableStateOf(false) }
            var startupError by remember { mutableStateOf<String?>(null) }
            val scope = rememberCoroutineScope()
            var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
            var isCheckingUpdate by remember { mutableStateOf(false) }
            
            // Novos estados para QR e Fluxos
            var isProcessingQr by remember { mutableStateOf(false) }
            var mensalistaParaEntrada by remember { mutableStateOf<Mensalista?>(null) }
            var registroParaCheckout by remember { mutableStateOf<RegistroDiaria?>(null) }
            var lastTicket by remember { mutableStateOf<ByteArray?>(null) }
            var qrError by remember { mutableStateOf<QrScanResult.ErroDeComunicacao?>(null) }

            // Estado global do pátio para auto-print e sincronização em tempo real
            var registrosDiaristas by remember { mutableStateOf(emptyList<RegistroDiaria>()) }
            var registrosMensalistas by remember { mutableStateOf(emptyList<RegistroDiaria>()) }
            var isPatioLoading by remember { mutableStateOf(true) }

            suspend fun processarQr(rawToken: String) {
                if (isProcessingQr) return // Proteção contra duplo-scan
                isProcessingQr = true
                mensalistaParaEntrada = null
                registroParaCheckout = null
                qrError = null

                AppLogger.info("QR scan iniciado: '$rawToken'", "QrScan")

                val resultado = repository.processarQrCode(rawToken)

                when (resultado) {
                    is QrScanResult.MensalistaEntrada -> {
                        mensalistaParaEntrada = resultado.mensalista
                    }
                    is QrScanResult.MensalistaCheckout -> {
                        registroParaCheckout = resultado.registro
                    }
                    is QrScanResult.DiaristaCheckout -> {
                        registroParaCheckout = resultado.registro
                    }
                    is QrScanResult.ErroDeComunicacao -> {
                        qrError = resultado
                        AppLogger.warn("Erro de comunicação no QR scan: ${resultado.mensagem}", "QrScan")
                    }
                    is QrScanResult.NaoEncontrado -> {
                        Toast.makeText(
                            this@MainActivity,
                            "QR Code não reconhecido. Verifique o cartão do cliente.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }

                isProcessingQr = false
            }

            val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result: com.journeyapps.barcodescanner.ScanIntentResult ->
                if (result.contents != null && !isProcessingQr) {
                    val rawToken = result.contents
                    scope.launch { processarQr(rawToken) }
                }
            }

            suspend fun carregarDadosIniciais() {
                if (isStartupLoading) return
                isStartupLoading = true
                startupError = null
                
                AppLogger.info("Iniciando carga de dados (Preços/Config)...", "Startup")
                try {
                    precos = repository.getPrecos()
                    config = repository.getEstacionamentoConfig()
                    AppLogger.info("Carga inicial concluída com sucesso.", "Startup")
                } catch (e: Exception) {
                    startupError = "Falha ao carregar configurações do servidor. Verifique sua conexão."
                    AppLogger.error("Falha na carga inicial", e, "Startup")
                }
                
                isStartupLoading = false
            }

            LaunchedEffect(userAuthenticated) {
                if (userAuthenticated) {
                    carregarDadosIniciais()
                    
                    if (selectedPrinter.startsWith("bluetooth:")) {
                        val mac = selectedPrinter.substringAfter("bluetooth:")
                        val device = bluetoothAdapter?.getRemoteDevice(mac)
                        if (device != null) {
                            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                bluetoothPrinterHelper.connect(device)
                            }
                        }
                    }

                    scope.launch {
                        isCheckingUpdate = true
                        val updateUrl = "https://api.empresa-cliente.com/update.json?t=${System.currentTimeMillis()}"
                        val info = updateManager.checkForUpdates(updateUrl)
                        if (info != null && info.versionCode > updateManager.getInstallVersionCode()) {
                            updateInfo = info
                        }
                        isCheckingUpdate = false
                    }
                }
            }

            // Listener Global para Sincronização do Pátio e Auto-Print do Terminal
            LaunchedEffect(userAuthenticated, config) {
                val currentConfig = config
                if (userAuthenticated && currentConfig != null) {
                    isPatioLoading = true
                    val suffix = com.smartparking.app.util.DemoManager.getSuffix()
                    val listener = repository.db.collection("patio_diarias" + suffix)
                        .whereEqualTo("status", 0)
                        .addSnapshotListener { snapshot, e ->
                            if (e != null) {
                                AppLogger.error("Erro no listener global do pátio", e, "POS_Sync")
                                isPatioLoading = false
                                return@addSnapshotListener
                            }
                            
                            if (snapshot != null) {
                                try {
                                    val allActive = snapshot.documents.mapNotNull { repository.convertDocToRegistro(it) }
                                    registrosDiaristas = allActive.filter { it.mensalIstaIdRef.isNullOrBlank() }
                                        .sortedByDescending { it.entradaTimestamp }
                                    registrosMensalistas = allActive.filter { !it.mensalIstaIdRef.isNullOrBlank() }
                                        .sortedByDescending { it.entradaTimestamp }
                                    
                                    // Lógica de Auto-Print (Sempre ativa em background)
                                    val now = System.currentTimeMillis()
                                    val unprinted = allActive.filter { 
                                        it.origem == "terminal" && 
                                        !it.impresso && 
                                        (now - it.entradaTimestamp) < (5 * 60 * 1000) 
                                    }
                                    
                                    unprinted.forEach { reg ->
                                        // Marca como impresso localmente e no server
                                        repository.db.collection("patio_diarias" + suffix).document(reg.id)
                                            .update("impresso", true)
                                            .addOnSuccessListener {
                                                val dataFormatada = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(reg.entradaTimestamp))
                                                val ticketBytes = ThermalPrinterUtil.getDiaristaEntryTicket(
                                                    reg.placa, 
                                                    dataFormatada,
                                                    reg.valorDiariaEntrada ?: 0.0,
                                                    reg.id,
                                                    currentConfig,
                                                    capacetes = reg.capacetes.ifEmpty { reg.capacete?.let { listOf(it) } ?: emptyList() }
                                                )
                                                lastTicket = ticketBytes
                                                scope.launch {
                                                    var pSuccess = false
                                                    for (i in 1..2) {
                                                        pSuccess = if (selectedPrinter == "sunmi") {
                                                            sunmiPrinterHelper.printRaw(ticketBytes)
                                                            true
                                                        } else {
                                                            bluetoothPrinterHelper.sendData(ticketBytes)
                                                        }
                                                        if (pSuccess) break
                                                        kotlinx.coroutines.delay(500)
                                                    }
                                                    if (pSuccess) {
                                                        Toast.makeText(this@MainActivity, "Impressão automática: ${reg.placa} (Terminal)", Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            }
                                    }
                                } catch (ex: Exception) {
                                    AppLogger.error("Erro ao processar snapshot global do pátio", ex, "POS_Sync")
                                }
                                isPatioLoading = false
                            }
                        }
                }
            }

            MaterialTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    if (!userAuthenticated) {
                        LoginScreen(onLoginSuccess = { userAuthenticated = true })
                    } else {
                        when (currentScreen) {
                            "home" -> HomeScreen(
                                onNavigate = { screenName -> 
                                    AppLogger.trackNavigation(screenName)
                                    currentScreen = screenName 
                                },
                                onLogout = {
                                    auth.signOut()
                                    userAuthenticated = false
                                },
                                selectedPrinter = selectedPrinter,
                                onPrinterSelected = { printerName -> 
                                    selectedPrinter = printerName
                                    prefs.edit().putString("last_printer", printerName).apply()
                                    if (printerName.startsWith("bluetooth:")) {
                                        val mac = printerName.substringAfter("bluetooth:")
                                        val device = bluetoothAdapter?.getRemoteDevice(mac)
                                        if (device != null) {
                                            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                                bluetoothPrinterHelper.connect(device)
                                            }
                                        }
                                    }
                                },
                                bluetoothPrinterHelper = bluetoothPrinterHelper,
                                scanLauncher = scanLauncher,
                                lastTicket = lastTicket,
                                onReprint = { ticket ->
                                    scope.launch {
                                        var success = false
                                        for (i in 1..2) {
                                            success = if (selectedPrinter == "sunmi") {
                                                sunmiPrinterHelper.printRaw(ticket)
                                                true
                                            } else {
                                                bluetoothPrinterHelper.sendData(ticket)
                                            }
                                            if (success) break
                                            kotlinx.coroutines.delay(500)
                                        }
                                        if (!success) Toast.makeText(this@MainActivity, "Falha na impressão", Toast.LENGTH_LONG).show()
                                    }
                                },
                                updateInfo = updateInfo,
                                isCheckingUpdate = isCheckingUpdate,
                                onCheckUpdate = {
                                    scope.launch {
                                        isCheckingUpdate = true
                                        val updateUrl = "https://api.empresa-cliente.com/update.json?t=${System.currentTimeMillis()}"
                                        val info = updateManager.checkForUpdates(updateUrl)
                                        if (info != null) {
                                            if (info.versionCode > updateManager.getInstallVersionCode()) {
                                                updateInfo = info
                                            } else {
                                                Toast.makeText(this@MainActivity, "Voce ja esta na versao mais recente!", Toast.LENGTH_SHORT).show()
                                            }
                                        } else {
                                            Toast.makeText(this@MainActivity, "Falha ao verificar atualizacoes. Verifique a internet.", Toast.LENGTH_LONG).show()
                                        }
                                        isCheckingUpdate = false
                                    }
                                }
                            )
                            "diarista" -> {
                                BackHandler { currentScreen = "home" }
                                 DiaristaEntryScreen(
                                    repository = repository,
                                    printerHelper = sunmiPrinterHelper,
                                    bluetoothPrinterHelper = bluetoothPrinterHelper,
                                    selectedPrinter = selectedPrinter,
                                    precos = precos!!,
                                    config = config!!,
                                    onBack = { currentScreen = "home" },
                                    onTicketGenerated = { lastTicket = it }
                                )
                            }
                            "mensalistas" -> {
                                BackHandler { currentScreen = "home" }
                                MensalistasScreen(
                                    repository = repository,
                                    printerHelper = sunmiPrinterHelper,
                                    bluetoothPrinterHelper = bluetoothPrinterHelper,
                                    selectedPrinter = selectedPrinter,
                                    config = config!!,
                                    onBack = { currentScreen = "home" }
                                )
                            }
                            "relatorios" -> {
                                BackHandler { currentScreen = "home" }
                                RelatoriosScreen(
                                    repository = repository,
                                    printerHelper = sunmiPrinterHelper,
                                    bluetoothPrinterHelper = bluetoothPrinterHelper,
                                    selectedPrinter = selectedPrinter,
                                    onBack = { currentScreen = "home" }
                                )
                            }
                            "patio" -> {
                                BackHandler { currentScreen = "home" }
                                PatioScreen(
                                    repository = repository,
                                    printerHelper = sunmiPrinterHelper,
                                    bluetoothPrinterHelper = bluetoothPrinterHelper,
                                    selectedPrinter = selectedPrinter,
                                    precos = precos!!,
                                    config = config!!,
                                    registrosDiaristas = registrosDiaristas,
                                    registrosMensalistas = registrosMensalistas,
                                    loading = isPatioLoading,
                                    onBack = { currentScreen = "home" },
                                    onTicketGenerated = { lastTicket = it }
                                )
                            }
                            "precos" -> {
                                BackHandler { currentScreen = "home" }
                                PrecosScreen(
                                    repository = repository,
                                    onBack = { currentScreen = "home" }
                                )
                            }
                            "auto_atendimento" -> {
                                BackHandler { currentScreen = "home" }
                                AutoAtendimentoScreen(
                                    repository = repository,
                                    printerHelper = sunmiPrinterHelper,
                                    bluetoothPrinterHelper = bluetoothPrinterHelper,
                                    selectedPrinter = selectedPrinter,
                                    config = config!!,
                                    onBack = { currentScreen = "home" },
                                    onTicketGenerated = { lastTicket = it }
                                )
                            }
                            "capacetes" -> {
                                BackHandler { currentScreen = "home" }
                                HelmetsScreen(
                                    repository = repository,
                                    printerHelper = sunmiPrinterHelper,
                                    bluetoothPrinterHelper = bluetoothPrinterHelper,
                                    selectedPrinter = selectedPrinter,
                                    precos = precos!!,
                                    config = config!!,
                                    onBack = { currentScreen = "home" },
                                    onTicketGenerated = { lastTicket = it }
                                )
                            }
                        }

                        if (mensalistaParaEntrada != null) {
                            VeiculoSelectionDialogPos(
                                mensalista = mensalistaParaEntrada!!,
                                repository = repository,
                                precos = precos!!,
                                onDismiss = { mensalistaParaEntrada = null },
                                onConfirm = { veiculo, shouldPrint, capacetesList ->
                                    val currentMensalista = mensalistaParaEntrada
                                    if (currentMensalista != null) {
                                        scope.launch {
                                        val agora = Calendar.getInstance()
                                        val h = agora.get(Calendar.HOUR_OF_DAY)
                                        val p = when(h) { in 0..11 -> 1; in 12..17 -> 2; else -> 3 }
                                        val reg = repository.registrarEntradaDiarista(veiculo.placa, veiculo.tipo, p, currentMensalista.id, capacetes = capacetesList)
                                        
                                        val statusLabel = if(currentMensalista.statusPagamento == 0) "EM DIA" else "PENDENTE"
                                        val tipoLabel = when(reg.veiculoTipo) { 1 -> "MOTO"; 3 -> "BIKE"; else -> "CARRO" }
                                        val ticket = ThermalPrinterUtil.getEntradaTicket(reg.placa, tipoLabel, 0.0, "MENSALISTA: ${currentMensalista.nome} ($statusLabel)", config = config, capacetes = reg.capacetes)
                                        lastTicket = ticket
                                        
                                        if (shouldPrint) {
                                            var pSuccess = false
                                            for (i in 1..2) {
                                                pSuccess = if (selectedPrinter == "sunmi") {
                                                    sunmiPrinterHelper.printRaw(ticket)
                                                    true
                                                } else {
                                                    bluetoothPrinterHelper.sendData(ticket)
                                                }
                                                if (pSuccess) break
                                                kotlinx.coroutines.delay(500)
                                            }
                                            if (!pSuccess) Toast.makeText(this@MainActivity, "Falha na impressão", Toast.LENGTH_LONG).show()
                                        }
                                        
                                        mensalistaParaEntrada = null
                                        Toast.makeText(this@MainActivity, "Entrada Registrada!", Toast.LENGTH_SHORT).show()
                                    }
                                  }
                                }
                            )
                        }

                        if (registroParaCheckout != null) {
                            CheckoutDialogPos(
                                registro = registroParaCheckout!!,
                                precos = precos!!,
                                repository = repository,
                                onDismiss = { registroParaCheckout = null },
                                onConfirm = { finalReg, shouldPrint ->
                                    scope.launch {
                                        val success = repository.realizarCheckout(finalReg)
                                        if (success) {
                                            if (shouldPrint) {
                                                // ... (lógica de impressão mantida)
                                                val nomeCliente = if(!finalReg.mensalIstaIdRef.isNullOrBlank()) {
                                                    repository.getMensalistaById(finalReg.mensalIstaIdRef!!)?.nome ?: "Mensalista"
                                                } else "DIARISTA"
                                                
                                                val ticket = ThermalPrinterUtil.getSaidaTicket(
                                                    finalReg.placa,
                                                    when(finalReg.veiculoTipo) { 1 -> "MOTO"; 3 -> "BIKE"; else -> "CARRO" },
                                                    finalReg.entradaTimestamp,
                                                    finalReg.saidaTimestamp ?: System.currentTimeMillis(),
                                                    finalReg.valorCobrado ?: 0.0,
                                                    nomeCliente,
                                                    config = config
                                                )
                                                lastTicket = ticket
                                                
                                                var pSuccess = false
                                                for (i in 1..2) {
                                                    pSuccess = if (selectedPrinter == "sunmi") {
                                                        sunmiPrinterHelper.printRaw(ticket)
                                                        true
                                                    } else {
                                                        bluetoothPrinterHelper.sendData(ticket)
                                                    }
                                                    if (pSuccess) break
                                                    kotlinx.coroutines.delay(500)
                                                }
                                                if (!pSuccess) Toast.makeText(this@MainActivity, "Falha na impressão", Toast.LENGTH_LONG).show()
                                            }
                                            Toast.makeText(this@MainActivity, "Saída Registrada!", Toast.LENGTH_SHORT).show()
                                            registroParaCheckout = null
                                        } else {
                                            Toast.makeText(this@MainActivity, "ERRO AO SALVAR SAÍDA! Verifique a conexão.", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            )
                        }

                        // DIÁLOGO DE ERRO DE REDE NO SCAN (com opção de retry)
                        if (qrError != null) {
                            AlertDialog(
                                onDismissRequest = { qrError = null },
                                title = { Text("Falha na Leitura") },
                                text = {
                                    Column {
                                        Text(qrError!!.mensagem)
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(
                                            "Token lido: ${qrError!!.rawToken}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.outline
                                        )
                                    }
                                },
                                confirmButton = {
                                    Button(onClick = {
                                        val tokenParaRetry = qrError!!.rawToken
                                        qrError = null
                                        scope.launch { processarQr(tokenParaRetry) }
                                    }) { Text("TENTAR NOVAMENTE") }
                                },
                                dismissButton = {
                                    TextButton(onClick = { qrError = null }) { Text("CANCELAR") }
                                }
                            )
                        }

                        // LOADING OVERLAY enquanto processa QR
                        if (isProcessingQr) {
                            AlertDialog(
                                onDismissRequest = {},
                                title = { Text("Consultando...") },
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                                    ) {
                                        CircularProgressIndicator(modifier = Modifier.size(32.dp))
                                        Text("Verificando QR Code no sistema.\nAguarde...")
                                    }
                                },
                                confirmButton = {}
                            )
                        }

                        // STARTUP GUARD - Bloqueio por falha de carga inicial
                        if (startupError != null) {
                            AlertDialog(
                                onDismissRequest = { },
                                title = { Text("Erro de Inicialização") },
                                text = { Text(startupError!!) },
                                confirmButton = {
                                    Button(onClick = { 
                                        scope.launch { carregarDadosIniciais() } 
                                    }) { Text("TENTAR NOVAMENTE") }
                                },
                                dismissButton = {
                                    TextButton(onClick = { 
                                        auth.signOut()
                                        userAuthenticated = false
                                        startupError = null
                                    }) { Text("SAIR") }
                                }
                            )
                        }

                        // LOADING INICIAL
                        if (isStartupLoading) {
                            AlertDialog(
                                onDismissRequest = {},
                                title = { Text("Carregando Configurações") },
                                text = { 
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        CircularProgressIndicator()
                                        Spacer(Modifier.width(16.dp))
                                        Text("Sincronizando com o servidor...")
                                    }
                                },
                                confirmButton = {}
                            )
                        }

                        var downloadProgress by remember { mutableStateOf(-1) }
                        var isDownloading by remember { mutableStateOf(false) }

                        if (updateInfo != null) {
                            AlertDialog(
                                onDismissRequest = { if (!isDownloading) updateInfo = null },
                                title = { Text(if (isDownloading) "Baixando Atualização..." else "Nova Versão: ${updateInfo!!.versionName}") },
                                text = {
                                    Column {
                                        if (isDownloading) {
                                            Text("Por favor, aguarde. Não feche o aplicativo.")
                                            Spacer(modifier = Modifier.height(12.dp))
                                            if (downloadProgress >= 0) {
                                                LinearProgressIndicator(
                                                    progress = { downloadProgress / 100f },
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                                Spacer(modifier = Modifier.height(4.dp))
                                                Text("$downloadProgress%", style = MaterialTheme.typography.labelSmall)
                                            } else {
                                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                                Text("Preparando download...", style = MaterialTheme.typography.labelSmall)
                                            }
                                        } else {
                                            Text("Uma nova atualização está pronta para baixar.")
                                            if (updateInfo!!.releaseNotes.isNotBlank()) {
                                                Spacer(modifier = Modifier.height(8.dp))
                                                Text("Novidades:", fontWeight = FontWeight.Bold)
                                                Text(updateInfo!!.releaseNotes)
                                            }
                                        }
                                    }
                                },
                                confirmButton = {
                                    if (!isDownloading) {
                                        Button(onClick = {
                                            isDownloading = true
                                            downloadProgress = 0
                                            updateManager.downloadAndInstall(
                                                updateInfo = updateInfo!!,
                                                onProgress = { p -> downloadProgress = p },
                                                onError = { msg ->
                                                    isDownloading = false
                                                    downloadProgress = -1
                                                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                                                }
                                            )
                                        }) { Text("BAIXAR E INSTALAR") }
                                    }
                                },
                                dismissButton = {
                                    if (!isDownloading) {
                                        TextButton(onClick = { updateInfo = null }) { Text("MAIS TARDE") }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        sunmiPrinterHelper.bindService()
    }

    override fun onStop() {
        super.onStop()
        sunmiPrinterHelper.unbindService()
    }

    override fun onResume() {
        super.onResume()
        // A UI é gerenciada por setupContent() em onCreate(). Sem setContent aqui.
    }
}

@Composable
fun MensalistasScreen(
    repository: POSRepository,
    printerHelper: SunmiPrinterHelper,
    bluetoothPrinterHelper: BluetoothPrinterHelper,
    selectedPrinter: String,
    config: com.smartparking.app.model.EstacionamentoConfig,
    onBack: () -> Unit
) {
    var filterStatus by remember { mutableStateOf<Int?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var mensalistas by remember { mutableStateOf(emptyList<com.smartparking.app.model.Mensalista>()) }
    var loading by remember { mutableStateOf(true) }
    var selectedMensalista by remember { mutableStateOf<com.smartparking.app.model.Mensalista?>(null) }
    val scope = rememberCoroutineScope()

    DisposableEffect(filterStatus) {
        loading = true
        val suffix = com.smartparking.app.util.DemoManager.getSuffix()
        val collection = repository.db.collection("mensalistas" + suffix)

        val query = if (filterStatus != null) {
            collection.whereEqualTo("statusPagamento", filterStatus)
        } else {
            collection
        }

        val listener = query.addSnapshotListener { snapshot, e ->
            if (e != null) {
                com.smartparking.app.util.AppLogger.error("Erro listener mensalistas", e, "POSRepository")
                loading = false
                return@addSnapshotListener
            }
            if (snapshot != null) {
                mensalistas = snapshot.documents.mapNotNull { doc ->
                    doc.toObject(com.smartparking.app.model.Mensalista::class.java)?.apply { this.id = doc.id }
                }
                loading = false
            }
        }
        
        onDispose {
            listener.remove()
        }
    }

    val filteredMensalistas = remember(mensalistas, searchQuery) {
        mensalistas.filter { 
            it.nome.contains(searchQuery, ignoreCase = true) || 
            it.qrToken.contains(searchQuery, ignoreCase = true)
        }
    }

    if (selectedMensalista != null) {
        MensalistaDetailDialog(
            mensalista = selectedMensalista!!,
            repository = repository,
            printerHelper = printerHelper,
            bluetoothPrinterHelper = bluetoothPrinterHelper,
            selectedPrinter = selectedPrinter,
            config = config,
            onBack = { selectedMensalista = null }
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("< VOLTAR") }
            Spacer(modifier = Modifier.width(8.dp))
            Text("Mensalistas", style = MaterialTheme.typography.headlineMedium)
        }
        
        Spacer(modifier = Modifier.height(8.dp))
        
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = { Text("Buscar por nome ou token") },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(8.dp),
            leadingIcon = { Icon(imageVector = Icons.Default.Search, contentDescription = null) },
            singleLine = true
        )

        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(null to "Todos", 0 to "Em dia", 1 to "Atraso", 2 to "Não Pago").forEach { (status, label) ->
                FilterChip(
                    selected = filterStatus == status,
                    onClick = { filterStatus = status },
                    label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                )
            }
        }

        if (loading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            androidx.compose.foundation.lazy.LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filteredMensalistas.size) { index ->
                    val m = filteredMensalistas[index]
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable { selectedMensalista = m },
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(m.nome, style = MaterialTheme.typography.titleMedium)
                                Text("Token: ${m.qrToken}", style = MaterialTheme.typography.bodySmall)
                            }
                            val statusColor = when(m.statusPagamento) {
                                0 -> androidx.compose.ui.graphics.Color(0xFF4CAF50)
                                1 -> androidx.compose.ui.graphics.Color(0xFFFF9800)
                                else -> androidx.compose.ui.graphics.Color(0xFFF44336)
                            }
                            val label = when(m.statusPagamento) { 0 -> "OK"; 1 -> "!"; else -> "X" }
                            Surface(color = statusColor, shape = CircleShape, modifier = Modifier.size(32.dp)) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(label, color = androidx.compose.ui.graphics.Color.White, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MensalistaDetailDialog(
    mensalista: com.smartparking.app.model.Mensalista,
    repository: POSRepository,
    printerHelper: SunmiPrinterHelper,
    bluetoothPrinterHelper: BluetoothPrinterHelper,
    selectedPrinter: String,
    config: com.smartparking.app.model.EstacionamentoConfig,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var isPrinting by remember { mutableStateOf(false) }
    var tabIndex by remember { mutableStateOf(0) }
    var historico by remember { mutableStateOf(emptyList<com.smartparking.app.model.PagamentoMensalidade>()) }
    var loadingHistory by remember { mutableStateOf(false) }

    LaunchedEffect(tabIndex) {
        if (tabIndex == 2 && historico.isEmpty()) {
            loadingHistory = true
            historico = repository.getHistoricoPagamentos(mensalista.id)
            loadingHistory = false
        }
    }

    AlertDialog(
        onDismissRequest = onBack,
        title = { 
            Column {
                Text(mensalista.nome, style = MaterialTheme.typography.titleLarge)
                Text("QR: ${mensalista.qrToken}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                TabRow(selectedTabIndex = tabIndex, containerColor = androidx.compose.ui.graphics.Color.Transparent) {
                    Tab(selected = tabIndex == 0, onClick = { tabIndex = 0 }, text = { Text("DADOS", style = MaterialTheme.typography.labelSmall) })
                    Tab(selected = tabIndex == 1, onClick = { tabIndex = 1 }, text = { Text("VEÍCULOS", style = MaterialTheme.typography.labelSmall) })
                    Tab(selected = tabIndex == 2, onClick = { tabIndex = 2 }, text = { Text("FINANCEIRO", style = MaterialTheme.typography.labelSmall) })
                }
                
                Spacer(modifier = Modifier.height(16.dp))
                
                Box(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    when (tabIndex) {
                        0 -> {
                            Column {
                                DetailRow("Endereço", "${mensalista.endereco}, ${mensalista.numero}")
                                DetailRow("Bairro", mensalista.bairro)
                                DetailRow("Cidade", CityMapper.getCityName(mensalista.cidadeIbge))
                                DetailRow("Celular", mensalista.celular)
                                DetailRow("Curso", getCursoNome(mensalista.curso))
                                DetailRow("Semestre", "${mensalista.semestre}º")
                                DetailRow("Início", mensalista.dataInicio)
                                DetailRow("Situação", if(mensalista.statusPagamento == 0) "EM DIA" else "PENDENTE")
                            }
                        }
                        1 -> {
                            Column {
                                if (mensalista.veiculos.isEmpty()) {
                                    Text("Nenhum veículo cadastrado.")
                                } else {
                                    mensalista.veiculos.forEach { v ->
                                        Card(
                                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                                        ) {
                                            Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(v.placa, fontWeight = FontWeight.Bold)
                                                    Text(when(v.tipo) {
                                                        1 -> "MOTO"
                                                        3 -> "BIKE"
                                                        else -> "CARRO"
                                                    }, style = MaterialTheme.typography.labelSmall)
                                                }
                                                Icon(
                                                    imageVector = when(v.tipo) {
                                                        1 -> Icons.Default.Star // Moto
                                                        3 -> Icons.Default.Refresh // Bike (ou outro ícone apropriado)
                                                        else -> Icons.Default.Home // Carro
                                                    },
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        2 -> {
                            if (loadingHistory) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                                }
                            } else if (historico.isEmpty()) {
                                Text("Nenhum pagamento registrado.")
                            } else {
                                Column {
                                    historico.forEach { p ->
                                        Card(
                                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                                        ) {
                                            Column(modifier = Modifier.padding(12.dp)) {
                                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                    Text("Ref: ${p.mesReferencia}/${p.anoReferencia}", fontWeight = FontWeight.Bold)
                                                    Text("R$ ${String.format("%.2f", p.valorPago)}", color = MaterialTheme.colorScheme.primary)
                                                }
                                                Text("Vencimento: ${p.dataVencimento}", style = MaterialTheme.typography.labelSmall)
                                                Text("Pago em: ${p.dataPagamento}", style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        isPrinting = true
                        scope.launch {
                            val qrBitmap = ThermalPrinterUtil.generateQRCode(mensalista.qrToken)
                            val ticket = ThermalPrinterUtil.getQRCodeOnlyTicket(mensalista.nome, config = config)
                            val success = if (selectedPrinter == "sunmi") {
                                printerHelper.printRaw(ticket)
                                if (qrBitmap != null) printerHelper.printRaw(ThermalPrinterUtil.decodeBitmapToESC(qrBitmap))
                                printerHelper.printRaw(byteArrayOf(0x0a, 0x0a, 0x0a))
                                true
                            } else {
                                val ok1 = bluetoothPrinterHelper.sendData(ticket)
                                val ok2 = if (qrBitmap != null) bluetoothPrinterHelper.sendData(ThermalPrinterUtil.decodeBitmapToESC(qrBitmap)) else true
                                val ok3 = bluetoothPrinterHelper.sendData(byteArrayOf(0x0a, 0x0a, 0x0a))
                                ok1 && ok2 && ok3
                            }
                            isPrinting = false
                            if (!success) Toast.makeText(context, "Falha na impressão!", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isPrinting
                ) {
                    Text("IMPRIMIR QR CODE")
                }
                Button(
                    onClick = {
                        isPrinting = true
                        scope.launch {
                            val hist = if(historico.isNotEmpty()) historico else repository.getHistoricoPagamentos(mensalista.id)
                            val ticket = ThermalPrinterUtil.getMensalistaDetailTicket(mensalista, hist)
                        var success = false
                        for (i in 1..2) {
                            success = if (selectedPrinter == "sunmi") {
                                printerHelper.printRaw(ticket)
                                true
                            } else {
                                bluetoothPrinterHelper.sendData(ticket)
                            }
                            if (success) break
                            kotlinx.coroutines.delay(500)
                        }
                        isPrinting = false
                        if (!success) Toast.makeText(context, "Falha na impressão", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isPrinting
                ) {
                    Text("IMPRIMIR RELATÓRIO")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onBack) { Text("FECHAR") }
        }
    )
}

@Composable
fun DetailRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text("$label: ", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

fun getCursoNome(id: Int): String {
    return when(id) {
        1 -> "ADS"
        2 -> "GESTAO EMPRESARIAL"
        3 -> "JOGOS DIGITAIS"
        4 -> "LOGISTICA"
        5 -> "PRODUCAO TEXTIL"
        6 -> "SEGURANCA DA INFO."
        7 -> "TEXTIL E MODA"
        8 -> "OUTROS"
        else -> "N/A"
    }
}

@Composable
fun RelatoriosScreen(
    repository: POSRepository,
    printerHelper: SunmiPrinterHelper,
    bluetoothPrinterHelper: BluetoothPrinterHelper,
    selectedPrinter: String,
    onBack: () -> Unit
) {
    var statsDay by remember { mutableStateOf<Map<String, Any>?>(null) }
    var statsMonth by remember { mutableStateOf<Map<String, Any>?>(null) }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current

    LaunchedEffect(Unit) {
        statsDay = repository.getMovementStats(false)
        statsMonth = repository.getMovementStats(true)
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("< VOLTAR") }
            Spacer(modifier = Modifier.width(8.dp))
            Text("Relatórios", style = MaterialTheme.typography.headlineMedium)
        }
        
        Spacer(modifier = Modifier.height(24.dp))
        
        if (statsDay != null) {
            ReportCard(title = "Movimento do Dia", stats = statsDay!!, onPrint = {
                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val text = com.smartparking.app.util.ReportGenerator.formatDailyMovement(statsDay!!)
                    var success = false
                    for (i in 1..2) {
                        if (selectedPrinter == "sunmi") {
                            printerHelper.printRaw(text.toByteArray())
                            printerHelper.printRaw(byteArrayOf(0x0a, 0x0a, 0x0a))
                            success = true
                        } else {
                            val ok1 = bluetoothPrinterHelper.sendData(text.toByteArray())
                            val ok2 = bluetoothPrinterHelper.sendData(byteArrayOf(0x0a, 0x0a, 0x0a))
                            success = ok1 && ok2
                        }
                        if (success) break
                        kotlinx.coroutines.delay(500)
                    }
                    
                    AppLogger.trackPrint("report_daily", selectedPrinter, success)
                    launch(kotlinx.coroutines.Dispatchers.Main) {
                        if (!success) {
                            Toast.makeText(context, "Falha na impressão", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            })
        }
        
        Spacer(modifier = Modifier.height(16.dp))
        
        if (statsMonth != null) {
            ReportCard(title = "Movimento do Mês", stats = statsMonth!!, onPrint = {
                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val text = com.smartparking.app.util.ReportGenerator.formatDailyMovement(statsMonth!!)
                    var success = false
                    for (i in 1..2) {
                        if (selectedPrinter == "sunmi") {
                            printerHelper.printRaw(text.toByteArray())
                            printerHelper.printRaw(byteArrayOf(0x0a, 0x0a, 0x0a))
                            success = true
                        } else {
                            val ok1 = bluetoothPrinterHelper.sendData(text.toByteArray())
                            val ok2 = bluetoothPrinterHelper.sendData(byteArrayOf(0x0a, 0x0a, 0x0a))
                            success = ok1 && ok2
                        }
                        if (success) break
                        kotlinx.coroutines.delay(500)
                    }
                    AppLogger.trackPrint("report_monthly", selectedPrinter, success)
                    launch(kotlinx.coroutines.Dispatchers.Main) {
                        if (!success) {
                            Toast.makeText(context, "Falha na impressão", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            })
        }
        
        Spacer(modifier = Modifier.height(16.dp))
        
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Situação de Mensalistas", style = MaterialTheme.typography.titleLarge)
                Text("Resumo agrupado por status", style = MaterialTheme.typography.bodySmall)
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = {
                        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            val list = repository.getMensalistasByStatus(null)
                            val text = com.smartparking.app.util.ReportGenerator.formatGroupedMensalistas(list)
                            var success = false
                            for (i in 1..2) {
                                if (selectedPrinter == "sunmi") {
                                    printerHelper.printRaw(text.toByteArray())
                                    printerHelper.printRaw(byteArrayOf(0x0a, 0x0a, 0x0a))
                                    success = true
                                } else {
                                    val ok1 = bluetoothPrinterHelper.sendData(text.toByteArray())
                                    val ok2 = bluetoothPrinterHelper.sendData(byteArrayOf(0x0a, 0x0a, 0x0a))
                                    success = ok1 && ok2
                                }
                                if (success) break
                                kotlinx.coroutines.delay(500)
                            }
                            launch(kotlinx.coroutines.Dispatchers.Main) {
                                if (!success) {
                                    Toast.makeText(context, "Falha na impressão", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    },
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text("IMPRIMIR RESUMO")
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Faturamento Anual", style = MaterialTheme.typography.titleLarge)
                Text("Fechamento mensal e acumulado do ano", style = MaterialTheme.typography.bodySmall)
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = {
                        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            val data = repository.getAnnualMovementStats()
                            val text = com.smartparking.app.util.ReportGenerator.formatAnnualMovement(data)
                            var success = false
                            for (i in 1..2) {
                                if (selectedPrinter == "sunmi") {
                                    printerHelper.printRaw(text.toByteArray())
                                    printerHelper.printRaw(byteArrayOf(0x0a, 0x0a, 0x0a))
                                    success = true
                                } else {
                                    val ok1 = bluetoothPrinterHelper.sendData(text.toByteArray())
                                    val ok2 = bluetoothPrinterHelper.sendData(byteArrayOf(0x0a, 0x0a, 0x0a))
                                    success = ok1 && ok2
                                }
                                if (success) break
                                kotlinx.coroutines.delay(500)
                            }
                            launch(kotlinx.coroutines.Dispatchers.Main) {
                                if (!success) {
                                    Toast.makeText(context, "Falha na impressão", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }, 
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text("GERAR RELATÓRIO ANUAL")
                }
            }
        }

    }
}

@Composable
fun ReportCard(title: String, stats: Map<String, Any>, onPrint: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Spacer(modifier = Modifier.height(8.dp))
            
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Diaristas (Ent.):", style = MaterialTheme.typography.bodyMedium)
                Text("${stats["total_diaristas"] ?: 0}", fontWeight = FontWeight.Bold)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Mensalistas (Ent.):", style = MaterialTheme.typography.bodyMedium)
                Text("${stats["total_mensalistas"] ?: 0}", fontWeight = FontWeight.Bold)
            }
            
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            
            Text("Faturamento (Pagos)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Turno Diurno:", style = MaterialTheme.typography.bodySmall)
                Text("R$ ${String.format("%.2f", stats["valor_diurno"] ?: 0.0)}")
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Turno Noturno:", style = MaterialTheme.typography.bodySmall)
                Text("R$ ${String.format("%.2f", stats["valor_noturno"] ?: 0.0)}")
            }
            
            Spacer(modifier = Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("TOTAL:", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Text("R$ ${String.format("%.2f", stats["total_valor"] ?: 0.0)}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = onPrint, modifier = Modifier.align(Alignment.End)) {
                Text("IMPRIMIR")
            }
        }
    }
}

@Composable
fun HomeScreen(
    onNavigate: (String) -> Unit,
    onLogout: () -> Unit,
    selectedPrinter: String,
    onPrinterSelected: (String) -> Unit,
    bluetoothPrinterHelper: BluetoothPrinterHelper,
    scanLauncher: androidx.activity.result.ActivityResultLauncher<ScanOptions>,
    lastTicket: ByteArray? = null,
    onReprint: (ByteArray) -> Unit = {},
    updateInfo: UpdateInfo? = null,
    isCheckingUpdate: Boolean = false,
    onCheckUpdate: () -> Unit = {}
) {
    var showPrinterDialog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    if (showPrinterDialog) {
        AlertDialog(
            onDismissRequest = { showPrinterDialog = false },
            title = { Text("Configurar Impressora") },
            text = {
                Column {
                    Text("DISPOSITIVO INTERNO", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { 
                            onPrinterSelected("sunmi")
                            showPrinterDialog = false
                        }.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = selectedPrinter == "sunmi", onClick = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Interna Sunmi (AIDL)")
                    }
                    
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    Text("IMPRESSORAS BLUETOOTH", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                    Spacer(modifier = Modifier.height(8.dp))

                    val devices = bluetoothPrinterHelper.getPairedPrinters()
                    devices.forEach { device ->
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { 
                                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                    if (bluetoothPrinterHelper.connect(device)) {
                                        onPrinterSelected("bluetooth:${device.address}")
                                    }
                                }
                                showPrinterDialog = false
                            }.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = selectedPrinter == "bluetooth:${device.address}", onClick = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(device.name ?: device.address)
                        }
                    }
                    
                    if (devices.isEmpty()) {
                        Text("Nenhuma impressora BT pareada encontrada.", modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPrinterDialog = false }) { Text("FECHAR") }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("ParaFatec POS", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary)
        Text(
            if (selectedPrinter == "sunmi") "Impressora: Interna" else "Impressora: Bluetooth",
            style = MaterialTheme.typography.labelSmall
        )
        Spacer(modifier = Modifier.height(32.dp))
        if (lastTicket != null) {
            Button(
                onClick = { onReprint(lastTicket) },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.outline),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
            ) {
                Icon(imageVector = Icons.Default.Print, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("REIMPRIMIR ÚLTIMO TICKET")
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        Button(
            onClick = {
                val options = ScanOptions().apply {
                    setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    setPrompt("") // Usando prompt customizado no layout
                    setBeepEnabled(true)
                    setOrientationLocked(true)
                    setCaptureActivity(CustomScannerActivity::class.java)
                }
                scanLauncher.launch(options)
            },
            modifier = Modifier.fillMaxWidth().height(60.dp),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
        ) {
            Icon(imageVector = Icons.Default.QrCodeScanner, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("LER QRCODE", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(modifier = Modifier.height(16.dp))
        Button(
            onClick = { onNavigate("diarista") },
            modifier = Modifier.fillMaxWidth().height(60.dp),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
        ) {
            Text("ENTRADA DIARISTA", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(modifier = Modifier.height(16.dp))
        Button(
            onClick = { onNavigate("patio") },
            modifier = Modifier.fillMaxWidth().height(60.dp),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.tertiary)
        ) {
            Text("VISÃO DE PÁTIO", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(modifier = Modifier.height(16.dp))
        Button(
            onClick = { onNavigate("capacetes") },
            modifier = Modifier.fillMaxWidth().height(60.dp),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
        ) {
            Icon(imageVector = Icons.Default.TwoWheeler, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("GESTÃO DE CAPACETES", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(modifier = Modifier.height(16.dp))
        Button(
            onClick = { onNavigate("mensalistas") },
            modifier = Modifier.fillMaxWidth().height(60.dp),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
        ) {
            Text("LISTA MENSALISTAS", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(modifier = Modifier.height(16.dp))
        Button(
            onClick = { onNavigate("relatorios") },
            modifier = Modifier.fillMaxWidth().height(60.dp),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
        ) {
            Text("RELATÓRIOS", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(modifier = Modifier.height(16.dp))
        Button(
            onClick = { onNavigate("precos") },
            modifier = Modifier.fillMaxWidth().height(60.dp),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
        ) {
            Text("TABELA DE PREÇOS", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(modifier = Modifier.height(16.dp))
        Button(
            onClick = { onNavigate("auto_atendimento") },
            modifier = Modifier.fillMaxWidth().height(60.dp),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer)
        ) {
            Icon(imageVector = Icons.Default.AddCircle, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("AUTO ATENDIMENTO", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(modifier = Modifier.height(24.dp))
        
        val updateButtonColor = if (updateInfo != null) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant
        val updateTextColor = if (updateInfo != null) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant
        
        Button(
            onClick = onCheckUpdate,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = updateButtonColor, contentColor = updateTextColor),
            enabled = !isCheckingUpdate
        ) {
            if (isCheckingUpdate) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            } else {
                Icon(imageVector = if (updateInfo != null) Icons.Default.SystemUpdate else Icons.Default.CloudDownload, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (updateInfo != null) "BAIXAR NOVA VERSÃO (${updateInfo.versionName})" else "BUSCAR ATUALIZAÇÃO")
            }
        }
        
        Spacer(modifier = Modifier.height(16.dp))
        OutlinedButton(
            onClick = { showPrinterDialog = true },
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
        ) {
            Text("CONFIGURAR IMPRESSORA")
        }
        Spacer(modifier = Modifier.height(32.dp))
        TextButton(onClick = onLogout) {
            Text("SAIR (LOGOUT)", color = MaterialTheme.colorScheme.error)
        }

    }
}

@Composable
fun LoginScreen(onLoginSuccess: () -> Unit) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val auth = FirebaseAuth.getInstance()
    val context = androidx.compose.ui.platform.LocalContext.current

    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(onTap = {
                    focusManager.clearFocus()
                })
            }
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 40.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("ParaFatec POS", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
        Text("Acesso de Operador", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary)
        Spacer(modifier = Modifier.height(48.dp))

        val performLogin = {
            if (!loading) {
                val emailTrimmed = email.trim()
                if (emailTrimmed.isBlank() || !android.util.Patterns.EMAIL_ADDRESS.matcher(emailTrimmed).matches()) {
                    Toast.makeText(context, "E-mail inválido!", Toast.LENGTH_SHORT).show()
                    focusManager.clearFocus()
                } else if (password.length < 6) {
                    Toast.makeText(context, "Senha deve ter pelo menos 6 caracteres!", Toast.LENGTH_SHORT).show()
                    focusManager.clearFocus()
                } else {
                    focusManager.clearFocus()
                    loading = true
                    auth.signInWithEmailAndPassword(emailTrimmed, password)
                        .addOnCompleteListener { task ->
                            loading = false
                            if (task.isSuccessful) {
                                AppLogger.info("Login realizado com sucesso: $emailTrimmed", "Auth")
                                scope.launch {
                                    com.smartparking.app.repository.MockDataGenerator(com.google.firebase.firestore.FirebaseFirestore.getInstance()).seedIfEmpty()
                                }
                                onLoginSuccess()
                            } else {
                                val e = task.exception
                                AppLogger.error("Falha no login: $emailTrimmed", e, "Auth")
                                
                                // Security Tracking: Registrar tentativa falha com metadados do dispositivo
                                val securityBundle = android.os.Bundle().apply {
                                    putString("email_tentativa", emailTrimmed)
                                    putString("device_model", android.os.Build.MODEL)
                                    putString("device_brand", android.os.Build.MANUFACTURER)
                                    putString("android_version", android.os.Build.VERSION.RELEASE)
                                    putString("error_type", e?.javaClass?.simpleName ?: "Unknown")
                                }
                                AppLogger.event("security_login_failure", securityBundle)

                                val errorMsg = when (e) {
                                    is FirebaseAuthInvalidUserException -> "Usuário não cadastrado."
                                    is FirebaseAuthInvalidCredentialsException -> "E-mail ou senha incorretos."
                                    is FirebaseNetworkException -> "Sem conexão com a internet. Verifique o Wi-Fi ou 3G."
                                    else -> "Erro de autenticação: ${task.exception?.localizedMessage}"
                                }
                                Toast.makeText(context, errorMsg, Toast.LENGTH_LONG).show()
                            }
                        }
                }
            }
        }

        OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            label = { Text("E-mail") },
            modifier = Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Email,
                imeAction = androidx.compose.ui.text.input.ImeAction.Next
            ),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                onNext = { focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Down) }
            )
        )
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Senha") },
            modifier = Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
                imeAction = androidx.compose.ui.text.input.ImeAction.Done
            ),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                onDone = { performLogin() }
            )
        )
        Spacer(modifier = Modifier.height(32.dp))
        
        if (loading) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        } else {
            Button(
                onClick = performLogin,
                modifier = Modifier.fillMaxWidth().height(60.dp),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
            ) {
                Text("ENTRAR NO SISTEMA", style = MaterialTheme.typography.titleMedium)
            }
        }
        
        TextButton(
            onClick = {
                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://privacy.example.com/"))
                context.startActivity(intent)
            }
        ) {
            Text("Política de Privacidade", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }

        Spacer(modifier = Modifier.height(24.dp))
        
        val pInfo = try {
            context.packageManager.getPackageInfo(context.packageName, 0)
        } catch(e: Exception) { null }
        val versionName = pInfo?.versionName ?: "1.0.0"
        
        Text(
            "Versão 1.8-POS",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline
        )
    }
}

@Composable
fun DiaristaEntryScreen(
    repository: POSRepository, 
    printerHelper: SunmiPrinterHelper, 
    bluetoothPrinterHelper: BluetoothPrinterHelper,
    selectedPrinter: String,
    precos: PrecoConfig, 
    config: com.smartparking.app.model.EstacionamentoConfig,
    onBack: () -> Unit,
    onTicketGenerated: (ByteArray) -> Unit
) {
    var placa by remember { mutableStateOf("") }
    var veiculoTipo by remember { mutableStateOf(2) } // 1=Moto, 2=Carro, 3=Bike
    var periodo by remember { mutableStateOf(1) } // 1=Manhã, 2=Tarde, 3=Noite
    var loading by remember { mutableStateOf(false) }
    var showSuccess by remember { mutableStateOf(false) }
    var shouldPrint by remember { mutableStateOf(true) }
    var currentPrecos by remember { mutableStateOf(precos) }
    var isPriceError by remember { mutableStateOf(false) }
    var manualPriceStr by remember { mutableStateOf("") }
    var capaceteQty by remember { mutableStateOf(0) }
    var selectedCapacetes by remember { mutableStateOf(emptyList<Int>()) }
    var occupiedGanchos by remember { mutableStateOf(emptySet<Int>()) }
    var loadingGanchos by remember { mutableStateOf(false) }
    var pagoAntecipado by remember { mutableStateOf(false) }
    var formaPagamentoEntrada by remember { mutableStateOf(1) } // 1=Dinheiro
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current

    val currentExpectedPrice = remember(veiculoTipo, periodo, currentPrecos) {
        when(veiculoTipo) {
            1 -> if(periodo == 3) currentPrecos.motoNoturno else currentPrecos.motoDiurno
            3 -> if(periodo == 3) currentPrecos.bicicletaNoturno else currentPrecos.bicicletaDiurno
            else -> if(periodo == 3) currentPrecos.carroNoturno else currentPrecos.carroDiurno
        }
    }
    
    LaunchedEffect(currentExpectedPrice) {
        if (isPriceError) {
            manualPriceStr = String.format(Locale.US, "%.2f", currentExpectedPrice)
        }
    }

    // Refresh prices on entry
    LaunchedEffect(Unit) {
        try {
            currentPrecos = repository.getPrecos()
            isPriceError = false
        } catch (e: Exception) {
            isPriceError = true
            manualPriceStr = String.format(Locale.US, "%.2f", currentExpectedPrice)
            Toast.makeText(context, e.message ?: "Erro ao buscar preços na nuvem.", Toast.LENGTH_LONG).show()
        }
    }

    // Carregar ganchos ocupados de forma centralizada
    LaunchedEffect(Unit) {
        loadingGanchos = true
        val mapa = repository.getMapaOcupacaoGanchos()
        occupiedGanchos = mapa.keys
        loadingGanchos = false
    }

    // Sugestão de ganchos em tempo real
    fun refreshGanchos(quantidade: Int) {
        if (quantidade == 0) {
            selectedCapacetes = emptyList()
            return
        }
        scope.launch {
            loadingGanchos = true
            selectedCapacetes = repository.getSugestaoGanchosLivres(quantidade)
            loadingGanchos = false
        }
    }

    if (showSuccess) {
        AlertDialog(
            onDismissRequest = { onBack() },
            title = { Text("Sucesso!") },
            text = { Text("Entrada registrada e ticket enviado para impressão.") },
            confirmButton = {
                Button(onClick = { onBack() }) { Text("OK") }
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState())) {
        Text("Entrada Diarista", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
        Spacer(modifier = Modifier.height(24.dp))
        
        OutlinedTextField(
            value = placa,
            onValueChange = { placa = it.uppercase().take(7) },
            label = { Text("Placa do Veículo") },
            modifier = Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            singleLine = true
        )
        Spacer(modifier = Modifier.height(16.dp))
        
        Text("Tipo de Veículo:", style = MaterialTheme.typography.labelLarge)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1 to "Moto", 2 to "Carro", 3 to "Bike").forEach { (id, label) ->
                FilterChip(
                    selected = veiculoTipo == id,
                    onClick = { veiculoTipo = id },
                    label = { Text(label) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        
        Spacer(modifier = Modifier.height(16.dp))
        Text("Período:", style = MaterialTheme.typography.labelLarge)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1 to "Manhã", 3 to "Noite").forEach { (id, label) ->
                FilterChip(
                    selected = periodo == id,
                    onClick = { periodo = id },
                    label = { Text(label) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        
        // Determinar período automaticamente se não selecionado manualmente
        LaunchedEffect(currentPrecos) {
            val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            
            // Extrair hora do início noturno (ex: "18:00:00")
            val nightStartHour = try {
                currentPrecos.inicioNoturnoIsoFormat.split(":")[0].toInt()
            } catch (e: Exception) { 18 }
            
            periodo = when {
                h < 12 -> 1 // Manhã
                h < nightStartHour -> 2 // Tarde
                else -> 3 // Noite
            }
        }

        if (veiculoTipo == 1 && currentPrecos.vagasCapacete > 0) {
            Spacer(modifier = Modifier.height(16.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Guarda de Capacetes:", style = MaterialTheme.typography.labelLarge)
                IconButton(onClick = {
                    scope.launch {
                        loadingGanchos = true
                        occupiedGanchos = repository.getMapaOcupacaoGanchos().keys
                        loadingGanchos = false
                        Toast.makeText(context, "Ganchos atualizados", Toast.LENGTH_SHORT).show()
                    }
                }, modifier = Modifier.size(24.dp)) {
                    Icon(Icons.Default.Refresh, contentDescription = "Atualizar ganchos", modifier = Modifier.size(16.dp))
                }
            }
            
            if (loadingGanchos) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            } else {
                Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "Nenhum", 1 to "1 Capacete", 2 to "2 Capacetes").forEach { (qtd, label) ->
                        FilterChip(
                            selected = capaceteQty == qtd,
                            onClick = { 
                                capaceteQty = qtd
                                refreshGanchos(qtd)
                            },
                            label = { Text(label) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                
                if (capaceteQty > 0) {
                    selectedCapacetes.forEachIndexed { index, selectedNum ->
                        Text("Gancho ${index + 1}:", style = MaterialTheme.typography.labelMedium)
                        androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                            items(currentPrecos.vagasCapacete) { i ->
                                val num = i + 1
                                val isOccupiedByOther = occupiedGanchos.contains(num)
                                val isSelectedByOtherHelmet = selectedCapacetes.contains(num) && selectedNum != num
                                val isOccupied = isOccupiedByOther || isSelectedByOtherHelmet
                                FilterChip(
                                    selected = selectedNum == num,
                                    onClick = { 
                                        val newList = selectedCapacetes.toMutableList()
                                        newList[index] = num
                                        selectedCapacetes = newList
                                    },
                                    enabled = !isOccupied,
                                    label = { Text("#${num.toString().padStart(2, '0')}") },
                                    colors = if (isOccupied) FilterChipDefaults.filterChipColors(
                                        disabledContainerColor = Color.LightGray.copy(alpha = 0.3f),
                                        disabledLabelColor = Color.Gray
                                    ) else FilterChipDefaults.filterChipColors()
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(32.dp))
        
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { shouldPrint = !shouldPrint }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(checked = shouldPrint, onCheckedChange = { shouldPrint = it })
            Spacer(modifier = Modifier.width(8.dp))
            Text("Imprimir ticket de entrada?", style = MaterialTheme.typography.bodyMedium)
        }
        
        if (isPriceError) {
            Spacer(modifier = Modifier.height(16.dp))
            Text("⚠️ Falha na nuvem. Usando último valor salvo. Confirme/Altere o valor:", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
            OutlinedTextField(
                value = manualPriceStr,
                onValueChange = { manualPriceStr = it.replace(',', '.') },
                label = { Text("Valor da Cobrança (R$)") },
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                singleLine = true
            )
        }

        Spacer(modifier = Modifier.height(16.dp))
        
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = pagoAntecipado, onCheckedChange = { pagoAntecipado = it })
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Pagamento Antecipado?", fontWeight = FontWeight.Bold)
                }
                
                if (pagoAntecipado) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Forma de Pagamento:", style = MaterialTheme.typography.labelSmall)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(1 to "Dinheiro", 2 to "Pix", 3 to "Cartão").forEach { (v, l) ->
                            FilterChip(
                                selected = formaPagamentoEntrada == v,
                                onClick = { formaPagamentoEntrada = v },
                                label = { Text(l, fontSize = 11.sp) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
        
        Button(
            onClick = {
                if (veiculoTipo != 3 && placa.length < 7) {
                    Toast.makeText(context, "Placa inválida!", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                loading = true
                scope.launch {
                    try {
                        try {
                            // Refresh prices immediately before registration to ensure latest values
                            currentPrecos = repository.getPrecos()
                            isPriceError = false
                        } catch (e: Exception) {
                            if (!isPriceError) {
                                isPriceError = true
                                manualPriceStr = String.format(Locale.US, "%.2f", currentExpectedPrice)
                                Toast.makeText(context, "Falha de rede ao confirmar preço. Verifique o alerta antes de imprimir.", Toast.LENGTH_LONG).show()
                                loading = false
                                return@launch
                            }
                        }
                        
                        // Check for duplicate entry (Concurrency Safety)
                        val existing = repository.getRegistroAtivoByPlaca(placa)
                        if (existing != null) {
                            Toast.makeText(context, "VEÍCULO JÁ ESTÁ NO PÁTIO!", Toast.LENGTH_LONG).show()
                            loading = false
                            return@launch
                        }

                        val metodoStr = if (pagoAntecipado) when(formaPagamentoEntrada) {
                            1 -> "DINHEIRO"
                            2 -> "PIX"
                            3 -> "CARTÃO"
                            else -> "OUTRO"
                        } else null

                        val reg = repository.registrarEntradaDiarista(
                            placa, 
                            veiculoTipo, 
                            periodo, 
                            capacetes = selectedCapacetes,
                            isPago = pagoAntecipado,
                            formaPagamento = if (pagoAntecipado) formaPagamentoEntrada else null,
                            metodoPagamento = metodoStr
                        )
                        
                        // Valor da diária decidido
                        val valorDiaria = if (isPriceError) {
                            manualPriceStr.toDoubleOrNull() ?: currentExpectedPrice
                        } else {
                            currentExpectedPrice
                        }

                        val dataFormatada = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(reg.entradaTimestamp))
                        val finalBytes = ThermalPrinterUtil.getDiaristaEntryTicket(
                            reg.placa, 
                            dataFormatada, 
                            valorDiaria, 
                            reg.id, 
                            config, 
                            capacetes = reg.capacetes,
                            isPago = reg.isPago,
                            metodoPagamento = reg.metodoPagamento
                        )
                        
                        onTicketGenerated(finalBytes)

                        var pSuccess = true
                        if (shouldPrint) {
                            pSuccess = false
                            for (i in 1..2) {
                                pSuccess = if (selectedPrinter == "sunmi") {
                                    printerHelper.printRaw(finalBytes)
                                    true
                                } else {
                                    bluetoothPrinterHelper.sendData(finalBytes)
                                }
                                if (pSuccess) break
                                kotlinx.coroutines.delay(500)
                            }
                        }
                        
                        launch(kotlinx.coroutines.Dispatchers.Main) {
                            if (!pSuccess) Toast.makeText(context, "Falha na impressão", Toast.LENGTH_LONG).show()
                            else showSuccess = true
                        }
                    } catch (e: Exception) {
                        Toast.makeText(context, "Erro ao salvar!", Toast.LENGTH_SHORT).show()
                    } finally {
                        loading = false
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().height(60.dp),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            enabled = !loading
        ) {
            if (loading) CircularProgressIndicator(color = Color.White)
            else Text("REGISTRAR E IMPRIMIR", style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
fun VeiculoSelectionDialogPos(
    mensalista: Mensalista,
    repository: POSRepository,
    precos: PrecoConfig,
    onDismiss: () -> Unit,
    onConfirm: (VeiculoMensalista, Boolean, List<Int>) -> Unit
) {
    var capaceteQty by remember { mutableStateOf(0) }
    var selectedCapacetes by remember { mutableStateOf(emptyList<Int>()) }
    var occupiedGanchos by remember { mutableStateOf(emptySet<Int>()) }
    var loadingGanchos by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        loadingGanchos = true
        val mapa = repository.getMapaOcupacaoGanchos()
        occupiedGanchos = mapa.keys
        loadingGanchos = false
    }

    // Sugestão de ganchos em tempo real
    fun refreshGanchos(quantidade: Int) {
        if (quantidade == 0) {
            selectedCapacetes = emptyList()
            return
        }
        scope.launch {
            loadingGanchos = true
            selectedCapacetes = repository.getSugestaoGanchosLivres(quantidade)
            loadingGanchos = false
        }
    }
    val statusColor = when(mensalista.statusPagamento) {
        0 -> androidx.compose.ui.graphics.Color(0xFF4CAF50)
        1 -> androidx.compose.ui.graphics.Color(0xFFFF9800)
        else -> androidx.compose.ui.graphics.Color(0xFFF44336)
    }
    var shouldPrint by remember { mutableStateOf(false) }
    val statusText = when(mensalista.statusPagamento) {
        0 -> "EM DIA"
        1 -> "ATRASADO"
        else -> "NÃO PAGO"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Selecionar Veículo") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(mensalista.nome, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Surface(color = statusColor, shape = androidx.compose.foundation.shape.RoundedCornerShape(4.dp)) {
                        Text(statusText, color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                mensalista.veiculos.forEach { v ->
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable { onConfirm(v, shouldPrint, if(v.tipo == 1) selectedCapacetes else emptyList()) }.padding(vertical = 4.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(v.placa.ifBlank { "Sem Identificador" }, fontWeight = FontWeight.Bold)
                                Text(when(v.tipo) { 1 -> "MOTO"; 3 -> "BIKE"; else -> "CARRO" }, style = MaterialTheme.typography.labelSmall)
                            }
                            Icon(imageVector = Icons.Default.Add, contentDescription = null)
                        }
                    }
                }
                if (mensalista.veiculos.isEmpty()) {
                    Text("Nenhum veículo cadastrado.", color = MaterialTheme.colorScheme.error)
                }

                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { shouldPrint = !shouldPrint }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = shouldPrint, onCheckedChange = { shouldPrint = it })
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Imprimir ticket de entrada?", style = MaterialTheme.typography.bodyMedium)
                }

                if (precos.vagasCapacete > 0) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Guarda de Capacetes (Opcional):", style = MaterialTheme.typography.labelSmall)
                        IconButton(onClick = {
                            scope.launch {
                                loadingGanchos = true
                                occupiedGanchos = repository.getMapaOcupacaoGanchos().keys
                                loadingGanchos = false
                            }
                        }, modifier = Modifier.size(24.dp)) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                    }
                    
                    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0 to "Nenhum", 1 to "1 Capacete", 2 to "2 Capacetes").forEach { (qtd, label) ->
                            FilterChip(
                                selected = capaceteQty == qtd,
                                onClick = { 
                                    capaceteQty = qtd
                                    refreshGanchos(qtd)
                                },
                                label = { Text(label) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    
                    if (capaceteQty > 0) {
                        selectedCapacetes.forEachIndexed { index, selectedNum ->
                            Text("Gancho ${index + 1}:", style = MaterialTheme.typography.labelSmall)
                            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                                items(precos.vagasCapacete) { i ->
                                    val num = i + 1
                                    val isOccupiedByOther = occupiedGanchos.contains(num)
                                    val isSelectedByOtherHelmet = selectedCapacetes.contains(num) && selectedNum != num
                                    val isOccupied = isOccupiedByOther || isSelectedByOtherHelmet
                                    FilterChip(
                                        selected = selectedNum == num,
                                        onClick = { 
                                            val newList = selectedCapacetes.toMutableList()
                                            newList[index] = num
                                            selectedCapacetes = newList
                                        },
                                        enabled = !isOccupied,
                                        label = { Text("#${num.toString().padStart(2, '0')}") },
                                        colors = if (isOccupied) FilterChipDefaults.filterChipColors(
                                            disabledContainerColor = Color.LightGray.copy(alpha = 0.3f),
                                            disabledLabelColor = Color.Gray
                                        ) else FilterChipDefaults.filterChipColors()
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("CANCELAR") } }
    )
}

@Composable
fun CheckoutDialogPos(
    registro: RegistroDiaria,
    precos: PrecoConfig,
    repository: POSRepository,
    onDismiss: () -> Unit,
    onConfirm: (RegistroDiaria, Boolean) -> Unit
) {
    val isMensalista = !registro.mensalIstaIdRef.isNullOrBlank()
    val isIsento = isMensalista && !registro.isUsoExtraMensalista
    var loadingNome by remember { mutableStateOf(isMensalista) }
    var nomeMensalista by remember { mutableStateOf("Carregando...") }
    var formaPagamento by remember { mutableStateOf(1) } // 1=Dinheiro (Default)
    var shouldPrint by remember { mutableStateOf(false) }

    val entrada = registro.entradaTimestamp
    val agora = System.currentTimeMillis()
    
    val diffMillis = agora - entrada
    val totalMinutos = diffMillis / 60000
    val duracaoHoras = totalMinutos / 60
    val duracaoMinutos = totalMinutos % 60
    
    // Lógica Dinâmica baseada no PrecoConfig
    val calEntrada = Calendar.getInstance().apply { timeInMillis = entrada }
    val horaEntrada = calEntrada.get(Calendar.HOUR_OF_DAY)
    
    var currentPrecos by remember { mutableStateOf(precos) }
    var isPriceError by remember { mutableStateOf(false) }
    var manualPriceStr by remember { mutableStateOf("") }
    
    LaunchedEffect(Unit) {
        try {
            currentPrecos = repository.getPrecos()
            isPriceError = false
        } catch (e: Exception) {
            isPriceError = true
        }
    }

    val nightStartHour = try {
        currentPrecos.inicioNoturnoIsoFormat.split(":")[0].toInt()
    } catch (e: Exception) { 18 }
    
    val isNoturno = horaEntrada >= nightStartHour

    val expectedFinalValue = if (isIsento) 0.0 else {
        if (registro.isUsoExtraMensalista && (registro.valorCobrado ?: 0.0) > 0.0) {
            registro.valorCobrado!!
        } else if (registro.isUsoExtraMensalista && (registro.valorDiariaEntrada ?: 0.0) > 0.0) {
            registro.valorDiariaEntrada!!
        } else {
            when(registro.veiculoTipo) {
                1 -> if(isNoturno) currentPrecos.motoNoturno else currentPrecos.motoDiurno
                3 -> if(isNoturno) currentPrecos.bicicletaNoturno else currentPrecos.bicicletaDiurno
                else -> if(isNoturno) currentPrecos.carroNoturno else currentPrecos.carroDiurno
            }
        }
    }

    LaunchedEffect(expectedFinalValue, isPriceError) {
        if (isPriceError) {
            manualPriceStr = String.format(Locale.US, "%.2f", expectedFinalValue)
        }
    }

    val valorFinal = if (formaPagamento == 5) 0.0 else {
        if (isPriceError && !isIsento && !registro.isUsoExtraMensalista) {
            manualPriceStr.toDoubleOrNull() ?: expectedFinalValue
        } else {
            expectedFinalValue
        }
    }

    LaunchedEffect(registro.mensalIstaIdRef) {
        if (isMensalista) {
            nomeMensalista = repository.getMensalistaById(registro.mensalIstaIdRef!!)?.nome ?: "Mensalista"
            loadingNome = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Confirmar Saída") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text("Placa: ${registro.placa}", style = MaterialTheme.typography.titleLarge)
                if (isMensalista) {
                    Text("Mensalista: $nomeMensalista", color = MaterialTheme.colorScheme.primary)
                }
                val caps = registro.capacetes.ifEmpty { registro.capacete?.let { listOf(it) } ?: emptyList() }
                if (caps.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(imageVector = Icons.Default.Info, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                val isPlural = caps.size > 1
                                Text(if (isPlural) "ENTREGAR CAPACETES!" else "ENTREGAR CAPACETE!", fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.error)
                                val hooksText = caps.joinToString(", ") { "#${it.toString().padStart(2, '0')}" }
                                Text(if (isPlural) "Os capacetes estao nos GANCHOS $hooksText" else "O capacete esta no GANCHO $hooksText", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
                Text("Entrada: ${sdf.format(Date(entrada))}")
                Text("Permanência: ${if (duracaoHoras > 0) "$duracaoHoras horas e " else ""}${duracaoMinutos} minutos")
                
                HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                
                if (!isIsento) {
                    if (registro.isUsoExtraMensalista) {
                        Text("DIÁRIA EXTRA (PLANO NÃO COBRE O DIA ATUAL)", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    if (registro.isPago) {
                        Text("PAGO ANTECIPADAMENTE", fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.height(16.dp))
                    } else {
                        Text("Forma de Pagamento:", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                        Spacer(modifier = Modifier.height(8.dp))
                        Column(modifier = Modifier.fillMaxWidth()) {
                            listOf(
                                1 to "Dinheiro",
                                2 to "Pix", 
                                3 to "Cartão de Crédito", 
                                4 to "Cartão de Débito",
                                5 to "Isento"
                            ).forEach { (v, l) ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { formaPagamento = v }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = formaPagamento == v, 
                                        onClick = { formaPagamento = v }
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(l, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                    }
                }

                if (!isIsento && isPriceError && !registro.isPago && !registro.isUsoExtraMensalista) {
                    Text("⚠️ Falha na nuvem. Usando último valor salvo.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                    OutlinedTextField(
                        value = manualPriceStr,
                        onValueChange = { manualPriceStr = it.replace(',', '.') },
                        label = { Text("Valor Manual a Cobrar (R$)") },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                        singleLine = true
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (registro.isPago) "VALOR PAGO:" else "VALOR A PAGAR:", fontWeight = FontWeight.Bold)
                    val displayValue = if (registro.isPago && !isIsento) (registro.valorCobrado ?: registro.valorDiariaEntrada ?: expectedFinalValue) else valorFinal
                    Text("R$ ${String.format("%.2f", displayValue)}", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
                }

                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { shouldPrint = !shouldPrint }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = shouldPrint, onCheckedChange = { shouldPrint = it })
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Imprimir comprovante de saída?", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val finalValor = if (registro.isPago && !isIsento) (registro.valorCobrado ?: registro.valorDiariaEntrada ?: valorFinal) else valorFinal
                onConfirm(registro.copy(
                    saidaTimestamp = agora,
                    isPago = true,
                    valorCobrado = finalValor,
                    formaPagamento = if (isIsento) 5 else if (registro.isPago) registro.formaPagamento else formaPagamento,
                    metodoPagamento = if (isIsento || (!registro.isPago && formaPagamento == 5)) "ISENTO" else if (registro.isPago) registro.metodoPagamento else when(formaPagamento) {
                        1 -> "DINHEIRO"
                        2 -> "PIX"
                        3 -> "CARTÃO CRÉDITO"
                        4 -> "CARTÃO DÉBITO"
                        else -> "OUTRO"
                    },
                    status = 1
                ), shouldPrint)
            }) { Text("CONFIRMAR SAÍDA") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("CANCELAR") }
        }
    )
}

@Composable
fun PatioScreen(
    repository: POSRepository,
    printerHelper: SunmiPrinterHelper,
    bluetoothPrinterHelper: BluetoothPrinterHelper,
    selectedPrinter: String,
    precos: com.smartparking.app.model.PrecoConfig,
    config: com.smartparking.app.model.EstacionamentoConfig,
    registrosDiaristas: List<RegistroDiaria>,
    registrosMensalistas: List<RegistroDiaria>,
    loading: Boolean,
    onBack: () -> Unit,
    onTicketGenerated: (ByteArray) -> Unit
) {
    var tabIndex by remember { mutableStateOf(0) }
    var selectedRegistro by remember { mutableStateOf<RegistroDiaria?>(null) }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var currentPrecos by remember { mutableStateOf(precos) }

    var showActionMenu by remember { mutableStateOf<RegistroDiaria?>(null) }

    if (showActionMenu != null) {
        val menuReg = showActionMenu!!
        AlertDialog(
            onDismissRequest = { showActionMenu = null },
            title = { Text("Opções do Veículo") },
            text = { Text("Selecione a ação para a placa ${menuReg.placa}:", style = MaterialTheme.typography.bodyLarge) },
            confirmButton = {
                Button(onClick = {
                    selectedRegistro = menuReg
                    showActionMenu = null
                }) { Text("FAZER CHECKOUT") }
            },
            dismissButton = {
                OutlinedButton(onClick = {
                    val dataFormatada = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(menuReg.entradaTimestamp))
                    val finalBytes = ThermalPrinterUtil.getDiaristaEntryTicket(
                        menuReg.placa, 
                        dataFormatada,
                        menuReg.valorDiariaEntrada ?: 0.0,
                        menuReg.id,
                        config,
                        capacetes = menuReg.capacetes.ifEmpty { menuReg.capacete?.let { listOf(it) } ?: emptyList() }
                    )
                    
                    onTicketGenerated(finalBytes)
                    
                    scope.launch {
                        var pSuccess = false
                        for (i in 1..2) {
                            pSuccess = if (selectedPrinter == "sunmi") {
                                printerHelper.printRaw(finalBytes)
                                true
                            } else {
                                bluetoothPrinterHelper.sendData(finalBytes)
                            }
                            if (pSuccess) break
                            kotlinx.coroutines.delay(500)
                        }
                        if (!pSuccess) Toast.makeText(context, "Falha na impressão", Toast.LENGTH_LONG).show()
                        else Toast.makeText(context, "Ticket reimpresso com sucesso", Toast.LENGTH_SHORT).show()
                    }
                    showActionMenu = null
                }) { Text("REIMPRIMIR ENTRADA") }
            }
        )
    }

    if (selectedRegistro != null) {
        CheckoutDialogPos(
            registro = selectedRegistro!!,
            precos = currentPrecos,
            repository = repository,
            onDismiss = { selectedRegistro = null },
            onConfirm = { finalReg, shouldPrint ->
                scope.launch {
                        val success = repository.realizarCheckout(finalReg)
                        if (success) {
                            val nomeCliente = if(!finalReg.mensalIstaIdRef.isNullOrBlank()) {
                                repository.getMensalistaById(finalReg.mensalIstaIdRef!!)?.nome ?: "Mensalista"
                            } else "DIARISTA"
                            
                            val ticket = ThermalPrinterUtil.getSaidaTicket(
                                finalReg.placa,
                                if(finalReg.veiculoTipo == 1) "MOTO" else "CARRO",
                                finalReg.entradaTimestamp,
                                finalReg.saidaTimestamp ?: System.currentTimeMillis(),
                                finalReg.valorCobrado ?: 0.0,
                                nomeCliente
                            )
                            
                            if (shouldPrint) {
                                onTicketGenerated(ticket)
                                
                                var pSuccess = false
                                for (i in 1..2) {
                                    pSuccess = if (selectedPrinter == "sunmi") {
                                        printerHelper.printRaw(ticket)
                                        true
                                    } else {
                                        bluetoothPrinterHelper.sendData(ticket)
                                    }
                                    if (pSuccess) break
                                    kotlinx.coroutines.delay(500)
                                }
                                if (!pSuccess) Toast.makeText(context, "Falha na impressão", Toast.LENGTH_LONG).show()
                            }
                            
                            Toast.makeText(context, "Saída Registrada!", Toast.LENGTH_SHORT).show()
                            selectedRegistro = null
                        } else {
                            Toast.makeText(context, "ERRO AO SALVAR SAÍDA! Verifique se há internet.", Toast.LENGTH_LONG).show()
                        }
                    }
                }
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("< VOLTAR") }
            Spacer(modifier = Modifier.width(8.dp))
            Text("Visão de Pátio", style = MaterialTheme.typography.headlineMedium)
        }
        
        TabRow(selectedTabIndex = tabIndex) {
            Tab(selected = tabIndex == 0, onClick = { tabIndex = 0 }, text = { Text("Diaristas (${registrosDiaristas.size})") })
            Tab(selected = tabIndex == 1, onClick = { tabIndex = 1 }, text = { Text("Mensalistas (${registrosMensalistas.size})") })
        }

        if (loading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            val list = if (tabIndex == 0) registrosDiaristas else registrosMensalistas
            androidx.compose.foundation.lazy.LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(top = 16.dp)) {
                items(list.size) { index ->
                    val reg = list[index]
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable { showActionMenu = reg },
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
                    ) {
                        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(reg.placa, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(if(reg.veiculoTipo == 1) "MOTO" else "CARRO", style = MaterialTheme.typography.labelMedium)
                                    val caps = reg.capacetes.ifEmpty { reg.capacete?.let { listOf(it) } ?: emptyList() }
                                    if (caps.isNotEmpty()) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = androidx.compose.foundation.shape.RoundedCornerShape(4.dp)) {
                                            Text(caps.joinToString(", ") { "#${it.toString().padStart(2, '0')}" }, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp), fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                                val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
                                Text("Entrada: ${sdf.format(Date(reg.entradaTimestamp))}", style = MaterialTheme.typography.bodySmall)
                            }
                            Icon(imageVector = Icons.AutoMirrored.Filled.ExitToApp, contentDescription = "Checkout")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PrecosScreen(
    repository: POSRepository,
    onBack: () -> Unit
) {
    var loading by remember { mutableStateOf(true) }
    var precos by remember { mutableStateOf<PrecoConfig?>(null) }

    LaunchedEffect(Unit) {
        try {
            precos = repository.getPrecos()
        } catch (e: Exception) {
            AppLogger.error("Erro ao carregar preços na AutoAtendimentoScreen", e, "Auto")
        }
        loading = false
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("< VOLTAR") }
            Spacer(modifier = Modifier.width(8.dp))
            Text("Tabela de Preços", style = MaterialTheme.typography.headlineMedium)
        }
        
        Spacer(modifier = Modifier.height(24.dp))
        
        if (loading || precos == null) {
            Box(modifier = Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) { 
                CircularProgressIndicator() 
            }
        } else {
            val p = precos!!
            Text(
                "Valores consultados em tempo real do banco de dados", 
                style = MaterialTheme.typography.labelSmall, 
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(16.dp))

            // DIARISTAS
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Diaristas (Avulso)", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.secondary)
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    
                    Text("Carro", fontWeight = FontWeight.Bold)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Diurno:")
                        Text("R$ ${String.format("%.2f", p.carroDiurno)}")
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Noturno (após ${p.inicioNoturnoIsoFormat}):")
                        Text("R$ ${String.format("%.2f", p.carroNoturno)}")
                    }
                    
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Moto", fontWeight = FontWeight.Bold)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Diurno:")
                        Text("R$ ${String.format("%.2f", p.motoDiurno)}")
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Noturno (após ${p.inicioNoturnoIsoFormat}):")
                        Text("R$ ${String.format("%.2f", p.motoNoturno)}")
                    }
                }
            }
            
            Spacer(modifier = Modifier.height(16.dp))

            // MENSALISTAS
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Mensalistas", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.secondary)
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    
                    Text("Carro", fontWeight = FontWeight.Bold)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Diurno:")
                        Text("R$ ${String.format("%.2f", p.mensalidadeCarroDiurno)}")
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Noturno:")
                        Text("R$ ${String.format("%.2f", p.mensalidadeCarroNoturno)}")
                    }
                    
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Moto", fontWeight = FontWeight.Bold)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Diurno:")
                        Text("R$ ${String.format("%.2f", p.mensalidadeMotoDiurno)}")
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Noturno:")
                        Text("R$ ${String.format("%.2f", p.mensalidadeMotoNoturno)}")
                    }
                }
            }
        }
    }
}

@Composable
fun AutoAtendimentoScreen(
    repository: POSRepository,
    printerHelper: SunmiPrinterHelper,
    bluetoothPrinterHelper: BluetoothPrinterHelper,
    selectedPrinter: String,
    config: com.smartparking.app.model.EstacionamentoConfig,
    onBack: () -> Unit,
    onTicketGenerated: (ByteArray) -> Unit
) {
    var tokens by remember { mutableStateOf(emptyList<com.smartparking.app.model.RegistroAutoAtendimento>()) }
    var loading by remember { mutableStateOf(true) }
    var isGenerating by remember { mutableStateOf(false) }
    
    // Novos campos para pré-cadastro
    var placaInput by remember { mutableStateOf("") }
    var veiculoTipo by remember { mutableStateOf(2) } // 2=Carro Default
    
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current

    fun refresh() {
        loading = true
        scope.launch {
            tokens = repository.getRegistrosAutoAtendimentoPendentes()
            loading = false
        }
    }

    LaunchedEffect(Unit) {
        refresh()
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("< VOLTAR") }
            Spacer(modifier = Modifier.weight(1f))
            if (loading) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
            } else {
                IconButton(onClick = { refresh() }) {
                    Icon(imageVector = Icons.Default.Refresh, contentDescription = "Atualizar", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
        
        Text("Auto Atendimento", style = MaterialTheme.typography.headlineMedium)
        Spacer(modifier = Modifier.height(16.dp))
        
        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Gerar Novo Token", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.height(12.dp))
                
                OutlinedTextField(
                    value = placaInput,
                    onValueChange = { placaInput = it.uppercase().take(7) },
                    label = { Text("Placa do Veículo") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(8.dp)
                )
                
                Spacer(modifier = Modifier.height(12.dp))
                
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1 to "Moto", 2 to "Carro").forEach { (id, label) ->
                        FilterChip(
                            selected = veiculoTipo == id,
                            onClick = { veiculoTipo = id },
                            label = { Text(label) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                
                Spacer(modifier = Modifier.height(16.dp))
                
                Button(
                    onClick = {
                        if (placaInput.isBlank()) {
                            Toast.makeText(context, "Insira uma placa!", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        isGenerating = true
                        scope.launch {
                            val allowedChars = ('A'..'Z') + ('0'..'9') - listOf('0', 'O', '1', 'L', 'I')
                            val token = (1..6).map { allowedChars.random() }.joinToString("")
                            
                            val config = repository.getEstacionamentoConfig()
                            val success = repository.gerarRegistroAutoAtendimento(token, placaInput, veiculoTipo)
                            if (success) {
                                val ticket = ThermalPrinterUtil.getAutoAtendimentoTokenTicket(token, placaInput, config)
                                val qrBitmap = ThermalPrinterUtil.generateQRCode("https://api.empresa-cliente.com/?t=$token", 300)
                                
                                val fullTicket = mutableListOf<Byte>()
                                fullTicket.addAll(ticket.toList())
                                if (qrBitmap != null) {
                                    fullTicket.addAll(ThermalPrinterUtil.decodeBitmapToESC(qrBitmap).toList())
                                }
                                fullTicket.addAll(byteArrayOf(0x0a, 0x0a, 0x0a).toList())
                                
                                val finalBytes = fullTicket.toByteArray()
                                onTicketGenerated(finalBytes)
                                
                                var pSuccess = false
                                for (i in 1..2) {
                                    pSuccess = if (selectedPrinter == "sunmi") {
                                        printerHelper.printRaw(finalBytes)
                                        true
                                    } else {
                                        bluetoothPrinterHelper.sendData(finalBytes)
                                    }
                                    if (pSuccess) break
                                    kotlinx.coroutines.delay(500)
                                }
                                
                                if (!pSuccess) Toast.makeText(context, "Falha na impressão", Toast.LENGTH_LONG).show()
                                placaInput = "" // Clear input
                                refresh()
                            } else {
                                Toast.makeText(context, "Erro ao gerar token", Toast.LENGTH_SHORT).show()
                            }
                            isGenerating = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    enabled = !isGenerating && placaInput.length >= 7,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    if (isGenerating) CircularProgressIndicator(color = Color.White, modifier = Modifier.size(24.dp))
                    else Text("GERAR TOKEN E IMPRIMIR")
                }
            }
        }
        
        Spacer(modifier = Modifier.height(24.dp))
        Text("Tokens Pendentes (${tokens.size})", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        Spacer(modifier = Modifier.height(8.dp))
        
        if (loading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (tokens.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Nenhum token pendente.", color = MaterialTheme.colorScheme.outline)
            }
        } else {
            androidx.compose.foundation.lazy.LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(tokens.size) { index ->
                    val t = tokens[index]
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("TOKEN: ${t.id}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                Text("PLACA: ${t.placa} (${if(t.veiculoTipo == 1) "Moto" else "Carro"})", style = MaterialTheme.typography.bodySmall)
                                val sdf = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())
                                Text("Criado em: ${sdf.format(Date(t.criadoEm))}", style = MaterialTheme.typography.labelSmall)
                            }
                            
                            IconButton(onClick = {
                                scope.launch {
                                    val config = repository.getEstacionamentoConfig()
                                    val ticket = ThermalPrinterUtil.getAutoAtendimentoTokenTicket(t.id, t.placa, config)
                                    val qrBitmap = ThermalPrinterUtil.generateQRCode("https://api.empresa-cliente.com/?t=${t.id}", 300)
                                    val fullTicket = mutableListOf<Byte>().apply {
                                        addAll(ticket.toList())
                                        if (qrBitmap != null) addAll(ThermalPrinterUtil.decodeBitmapToESC(qrBitmap).toList())
                                        addAll(byteArrayOf(0x0a, 0x0a, 0x0a).toList())
                                    }.toByteArray()
                                    
                                    var pSuccess = false
                                    for (i in 1..2) {
                                        pSuccess = if (selectedPrinter == "sunmi") {
                                            printerHelper.printRaw(fullTicket)
                                            true
                                        } else {
                                            bluetoothPrinterHelper.sendData(fullTicket)
                                        }
                                        if (pSuccess) break
                                        kotlinx.coroutines.delay(500)
                                    }
                                    if (!pSuccess) Toast.makeText(context, "Falha na impressão", Toast.LENGTH_SHORT).show()
                                }
                            }) {
                                Icon(imageVector = Icons.Default.Print, contentDescription = "Reimprimir", tint = MaterialTheme.colorScheme.primary)
                            }
                            
                            IconButton(onClick = {
                                scope.launch {
                                    if (repository.deletarRegistroAutoAtendimento(t.id)) {
                                        refresh()
                                    }
                                }
                            }) {
                                Icon(imageVector = Icons.Default.Delete, contentDescription = "Excluir", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SelectMotorcycleDialog(
    motorcycles: List<RegistroDiaria>,
    onDismiss: () -> Unit,
    onSelect: (RegistroDiaria) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Selecionar Veículo") },
        text = {
            if (motorcycles.isEmpty()) {
                Text("Nenhuma moto no pátio disponível para associação.")
            } else {
                LazyColumn {
                    items(motorcycles) { moto ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clickable { onSelect(moto) },
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(moto.placa, fontWeight = FontWeight.Bold)
                                    val tipo = if (!moto.mensalIstaIdRef.isNullOrBlank()) "Mensalista" else "Diarista"
                                    Text(tipo, style = MaterialTheme.typography.labelSmall)
                                }
                                Icon(imageVector = Icons.Default.Add, contentDescription = null)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("CANCELAR") }
        }
    )
}

@Composable
fun SelectNewHookDialog(
    currentHook: Int,
    availableHooks: List<Int>,
    onDismiss: () -> Unit,
    onSelect: (Int) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mover do Gancho #$currentHook") },
        text = {
            if (availableHooks.isEmpty()) {
                Text("Nenhum outro gancho disponível.")
            } else {
                Column {
                    Text("Selecione o novo gancho destino:", style = MaterialTheme.typography.bodySmall)
                    Spacer(modifier = Modifier.height(12.dp))
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(4),
                        modifier = Modifier.heightIn(max = 300.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(availableHooks) { num ->
                            Card(
                                modifier = Modifier
                                    .aspectRatio(1f)
                                    .clickable { onSelect(num) },
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                            ) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text("#${num.toString().padStart(2, '0')}", fontWeight = FontWeight.Black)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("CANCELAR") }
        }
    )
}

@Composable
fun HelmetsScreen(
    repository: POSRepository,
    printerHelper: SunmiPrinterHelper,
    bluetoothPrinterHelper: BluetoothPrinterHelper,
    selectedPrinter: String,
    precos: com.smartparking.app.model.PrecoConfig,
    config: com.smartparking.app.model.EstacionamentoConfig,
    onBack: () -> Unit,
    onTicketGenerated: (ByteArray) -> Unit
) {
    var loading by remember { mutableStateOf(true) }
    var occupiedHooks by remember { mutableStateOf(emptyMap<Int, RegistroDiaria>()) }
    var activeMotorcycles by remember { mutableStateOf(emptyList<RegistroDiaria>()) }
    var selectedHook by remember { mutableStateOf<Pair<Int, RegistroDiaria?>?>(null) }
    var showMotosDialog by remember { mutableStateOf(false) }
    var showMoveDialog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current

    fun refresh() {
        loading = true
        scope.launch {
            try {
                occupiedHooks = repository.getMapaOcupacaoGanchos()
                
                // Get all active motorcycles list for dialogs
                val diaristas = repository.getRegistrosAtivosDiaristas()
                val mensalistas = repository.getRegistrosAtivosMensalistas()
                activeMotorcycles = (diaristas + mensalistas).filter { it.veiculoTipo == 1 }
                
            } catch (e: Exception) {
                AppLogger.error("Erro ao carregar ganchos na gestão", e, "Helmets")
            }
            loading = false
        }
    }

    LaunchedEffect(Unit) {
        refresh()
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("< VOLTAR") }
            Spacer(modifier = Modifier.width(8.dp))
            Text("Gestão de Capacetes", style = MaterialTheme.typography.headlineMedium)
            Spacer(modifier = Modifier.weight(1f))
            IconButton(onClick = { refresh() }) {
                Icon(Icons.Default.Refresh, contentDescription = "Recarregar")
            }
        }
        
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            "Visualização em tempo real dos ganchos ocupados.", 
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.secondary
        )
        Spacer(modifier = Modifier.height(16.dp))

        if (loading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            val totalGanchos = precos.vagasCapacete
            if (totalGanchos <= 0) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Nenhum gancho configurado no sistema.", textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(totalGanchos) { index ->
                        val num = index + 1
                        val reg = occupiedHooks[num]
                        val isOccupied = reg != null
                        
                        Card(
                            modifier = Modifier
                                .aspectRatio(1f)
                                .clickable { selectedHook = num to reg },
                            colors = CardDefaults.cardColors(
                                containerColor = if (isOccupied) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        "#${num.toString().padStart(2, '0')}", 
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.titleLarge,
                                        color = if (isOccupied) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (isOccupied) {
                                        Text(
                                            reg!!.placa, 
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Black,
                                            maxLines = 1,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    } else {
                                        Text(
                                            "LIVRE", 
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (selectedHook != null) {
        val (num, reg) = selectedHook!!
        AlertDialog(
            onDismissRequest = { selectedHook = null },
            title = { Text("Gancho #$num") },
            text = {
                if (reg == null) {
                    Text("Este gancho está disponível para uso.\n\nDeseja associá-lo a uma moto que já está no pátio?")
                } else {
                    Column {
                        DetailRow("Placa", reg.placa)
                        val tipoCli = if (!reg.mensalIstaIdRef.isNullOrBlank()) "Mensalista" else "Diarista"
                        DetailRow("Tipo", tipoCli)
                        val sdf = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())
                        DetailRow("Entrada", sdf.format(Date(reg.entradaTimestamp)))
                        
                        Spacer(modifier = Modifier.height(16.dp))
                        Text("Ações disponíveis:", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (reg != null) {
                        Button(
                            onClick = { showMoveDialog = true },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(imageVector = Icons.Default.Edit, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("MOVER PARA OUTRO")
                        }
                        
                        Button(onClick = {
                            scope.launch {
                                val nomeCli = if(!reg.mensalIstaIdRef.isNullOrBlank()) {
                                    repository.getMensalistaById(reg.mensalIstaIdRef!!)?.nome ?: "Mensalista"
                                } else "DIARISTA"
                                
                                val ticket = ThermalPrinterUtil.getRetiradaCapaceteTicket(num, reg.placa, nomeCli, config)
                                onTicketGenerated(ticket)
                                
                                var pSuccess = false
                                for (i in 1..2) {
                                    pSuccess = if (selectedPrinter == "sunmi") {
                                        printerHelper.printRaw(ticket)
                                        true
                                    } else {
                                        bluetoothPrinterHelper.sendData(ticket)
                                    }
                                    if (pSuccess) break
                                    kotlinx.coroutines.delay(500)
                                }
                                if (!pSuccess) Toast.makeText(context, "Falha na impressão", Toast.LENGTH_SHORT).show()
                                selectedHook = null
                            }
                        }, modifier = Modifier.fillMaxWidth()) {
                            Icon(imageVector = Icons.Default.Print, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("TICKET RETIRADA")
                        }
                    } else {
                        Button(onClick = { showMotosDialog = true }, modifier = Modifier.fillMaxWidth()) {
                            Icon(imageVector = Icons.Default.Add, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("ASSOCIAR A MOTO")
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { selectedHook = null }) { Text("FECHAR") }
            }
        )
    }

    if (showMotosDialog && selectedHook != null) {
        SelectMotorcycleDialog(
            motorcycles = activeMotorcycles,
            onDismiss = { showMotosDialog = false },
            onSelect = { moto ->
                scope.launch {
                    val currentCaps = moto.capacetes.toMutableList()
                    if (currentCaps.size >= 2) {
                        Toast.makeText(context, "Esta moto já possui o limite de 2 capacetes.", Toast.LENGTH_LONG).show()
                    } else {
                        val hookNum = selectedHook!!.first
                        currentCaps.add(hookNum)
                        
                        val updatedMoto = moto.copy(
                            capacetes = currentCaps,
                            capacete = currentCaps.firstOrNull()
                        )
                        
                        if (repository.atualizarRegistro(updatedMoto)) {
                            Toast.makeText(context, "Gancho #$hookNum associado a ${moto.placa}", Toast.LENGTH_SHORT).show()
                            refresh()
                        } else {
                            Toast.makeText(context, "Erro ao associar gancho", Toast.LENGTH_SHORT).show()
                        }
                    }
                    showMotosDialog = false
                    selectedHook = null
                }
            }
        )
    }

    if (showMoveDialog && selectedHook != null && selectedHook!!.second != null) {
        val oldHook = selectedHook!!.first
        val moto = selectedHook!!.second!!
        val totalGanchos = precos.vagasCapacete
        val available = (1..totalGanchos).filter { !occupiedHooks.containsKey(it) }
        
        SelectNewHookDialog(
            currentHook = oldHook,
            availableHooks = available,
            onDismiss = { showMoveDialog = false },
            onSelect = { newHook ->
                scope.launch {
                    val currentCaps = moto.capacetes.toMutableList()
                    val idx = currentCaps.indexOf(oldHook)
                    if (idx != -1) {
                        currentCaps[idx] = newHook
                        val updatedMoto = moto.copy(
                            capacetes = currentCaps,
                            capacete = currentCaps.firstOrNull()
                        )
                        if (repository.atualizarRegistro(updatedMoto)) {
                            Toast.makeText(context, "Movido para Gancho #$newHook", Toast.LENGTH_SHORT).show()
                            refresh()
                        } else {
                            Toast.makeText(context, "Erro ao mover gancho", Toast.LENGTH_SHORT).show()
                        }
                    }
                    showMoveDialog = false
                    selectedHook = null
                }
            }
        )
    }
}
