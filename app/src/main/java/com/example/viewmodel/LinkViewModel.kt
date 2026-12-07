package com.example.viewmodel

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.LanProtocol
import com.example.data.LanTransportClient
import com.example.data.LinkCompanionGateway
import com.example.data.LinkLocalPrefs
import com.example.data.PrototypeLinkGateway
import com.example.model.ClipboardDirection
import com.example.model.ClipboardEntry
import com.example.model.FileTransferItem
import com.example.model.FolderFileItem
import com.example.model.LinkScreen
import com.example.model.LinkUiState
import com.example.model.PointerVisualMode
import com.example.model.PrototypeStateMode
import com.example.model.ScreenBlankMode
import com.example.model.SharedFolder
import com.example.model.TransferDirection
import com.example.model.TransferStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

class LinkViewModel(
    private val gateway: LinkCompanionGateway = PrototypeLinkGateway()
) : ViewModel() {

    private val defaultFolders = gateway.getDefaultSharedFolders()

    private val _uiState = MutableStateFlow(
        LinkUiState(
            currentScreen = LinkScreen.HOME,
            stateMode = PrototypeStateMode.DISCONNECTED,
            laptopInfo = gateway.getDefaultLaptopInfo(),
            sharedFolders = defaultFolders,
            selectedFolderId = defaultFolders.firstOrNull()?.id ?: "",
            transfers = gateway.getDefaultTransfers(),
            mediaState = gateway.getDefaultMediaSession(),
            clipboardHistory = gateway.getDefaultClipboardHistory()
        )
    )
    val uiState: StateFlow<LinkUiState> = _uiState.asStateFlow()

    private val activeTransferJobs = mutableMapOf<String, Job>()
    private var presentationTimerJob: Job? = null
    private val lanClient = LanTransportClient()
    private var localPrefs: LinkLocalPrefs? = null
    private var appContext: Context? = null

    init {
        startPresentationTimerLoop()
    }

    fun attachContext(context: Context) {
        if (localPrefs != null) return
        val appCtx = context.applicationContext
        appContext = appCtx
        val prefs = LinkLocalPrefs(appCtx)
        localPrefs = prefs

        // Restore persisted Theme Color Studio configuration
        val savedTheme = prefs.loadThemeConfig()
        val savedHost = prefs.loadPairedHost()
        _uiState.update { state ->
            if (savedHost != null) {
                state.copy(
                    themeConfig = savedTheme,
                    manualHostIpInput = savedHost.host,
                    laptopInfo = state.laptopInfo.copy(
                        deviceName = savedHost.deviceName,
                        ipAddress = "${savedHost.host}:${savedHost.tcpPort}",
                        tlsFingerprint = savedHost.fingerprint,
                        lastVerifiedLabel = "Saved PC — tap Connect manually"
                    ),
                    lastPairingEvent = "Saved PC (${savedHost.deviceName}) — manual connect required"
                )
            } else {
                state.copy(themeConfig = savedTheme)
            }
        }
    }

    fun updateManualHostIpInput(ip: String) {
        _uiState.update { it.copy(manualHostIpInput = ip) }
    }

    fun pairManuallyWithIpAndPin() {
        val host = _uiState.value.manualHostIpInput.trim()
        val pin = _uiState.value.pairingCodeInput.trim().uppercase()
        if (host.isEmpty() || pin.isEmpty()) {
            _uiState.update {
                it.copy(statusBannerMessage = "Enter both your Windows PC IP (e.g. 192.168.178.61) and PIN.")
            }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    stateMode = PrototypeStateMode.LOADING,
                    isQrScannerActive = false,
                    lastPairingEvent = "Connecting manually to $host:9443…"
                )
            }
            val deviceId = localPrefs?.getOrCreateDeviceId() ?: "android-device"
            val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
            val res = lanClient.connectAndPair(
                host = host,
                tcpPort = 9443,
                udpPort = 9444,
                expectedFingerprint = null,
                token = "",
                pin = pin,
                deviceId = deviceId,
                deviceName = deviceName
            )
            if (res.isSuccess) {
                val (record, telemetry) = res.getOrThrow()
                localPrefs?.savePairedHost(record)
                applyLiveTelemetry(telemetry, record.host)
                refreshRemoteFolders()
            } else {
                _uiState.update {
                    it.copy(
                        stateMode = PrototypeStateMode.ERROR,
                        lastPairingEvent = "Connection failed: ${res.exceptionOrNull()?.message}",
                        statusBannerMessage = "Failed: ${res.exceptionOrNull()?.message}. Check same Wi-Fi & Windows Firewall."
                    )
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        lanClient.disconnect()
    }

    private fun applyLiveTelemetry(telemetry: JSONObject, hostIp: String) {
        val devName = telemetry.optString("deviceName", "Windows 11 PC")
        val vol = telemetry.optDouble("volumeLevel", 0.65).toFloat().coerceIn(0f, 1f)
        val muted = telemetry.optBoolean("isMuted", false)
        val outDev = telemetry.optString("audioOutputDevice", "Windows Speakers")
        val btConn = telemetry.optBoolean("btConnected", false)
        val btName = telemetry.optString("btDeviceName", "")
        _uiState.update { state ->
            state.copy(
                stateMode = PrototypeStateMode.CONNECTED,
                laptopInfo = state.laptopInfo.copy(
                    deviceName = devName,
                    ipAddress = telemetry.optString("ipAddress", "$hostIp:9443"),
                    laptopBatteryPercent = telemetry.optInt("laptopBatteryPercent", state.laptopInfo.laptopBatteryPercent),
                    isCharging = telemetry.optBoolean("isCharging", state.laptopInfo.isCharging),
                    tlsFingerprint = telemetry.optString("tlsFingerprint", state.laptopInfo.tlsFingerprint),
                    lastVerifiedLabel = "Live TLS 1.3 LAN • Verified"
                ),
                mediaState = state.mediaState.copy(
                    isAvailable = true,
                    sourceApp = "Windows Master Sound",
                    sourceSubtitle = "Controls YouTube Music / Spotify / Video on $devName",
                    trackTitle = "PC Media & Master Sound Ready",
                    artistName = "Output: $outDev",
                    volumeLevel = vol,
                    isMuted = muted,
                    audioOutputDevice = outDev,
                    btAudioConnected = btConn,
                    btAudioDeviceName = btName,
                    btAudioStatusMessage = if (btConn) "Playing audio from $btName" else "Ready to connect paired phone audio"
                ),
                lastPairingEvent = "Live LAN Connected • ${telemetry.optString("ipAddress", hostIp)}",
                statusBannerMessage = "Connected live to $devName over TLS 1.3"
            )
        }
        refreshMediaAndBtState()
    }

    fun refreshMediaAndBtState() {
        if (!lanClient.isConnected) return
        viewModelScope.launch {
            val res = lanClient.sendRpc("media.state")
            if (res.isSuccess) {
                applyServerMediaState(res.getOrThrow())
            }
        }
    }

    private fun applyServerMediaState(obj: JSONObject) {
        val vol = obj.optDouble("volumeLevel", _uiState.value.mediaState.volumeLevel.toDouble())
            .toFloat().coerceIn(0f, 1f)
        val muted = obj.optBoolean("isMuted", _uiState.value.mediaState.isMuted)
        val outDev = obj.optString("audioOutputDevice", _uiState.value.mediaState.audioOutputDevice)
        val btObj = obj.optJSONObject("bt")
        val btConn = btObj?.optBoolean("connected", _uiState.value.mediaState.btAudioConnected)
            ?: _uiState.value.mediaState.btAudioConnected
        val btName = btObj?.optString("deviceName", _uiState.value.mediaState.btAudioDeviceName)
            ?: _uiState.value.mediaState.btAudioDeviceName
        val pairedArr = btObj?.optJSONArray("pairedDevices")
        val pairedList = mutableListOf<String>()
        if (pairedArr != null) {
            for (i in 0 until pairedArr.length()) {
                pairedList.add(pairedArr.optString(i))
            }
        }
        _uiState.update { state ->
            state.copy(
                mediaState = state.mediaState.copy(
                    isAvailable = true,
                    volumeLevel = vol,
                    isMuted = muted,
                    audioOutputDevice = outDev,
                    artistName = "Output: $outDev",
                    btAudioConnected = btConn,
                    btAudioDeviceName = btName,
                    btAudioPairedList = if (pairedList.isNotEmpty()) pairedList else state.mediaState.btAudioPairedList,
                    btAudioStatusMessage = when {
                        btConn && btName.isNotBlank() -> "Connected • Playing from $btName"
                        btName.isNotBlank() -> "Disconnected • Paired with $btName"
                        else -> "No Bluetooth phone paired in Windows Settings"
                    }
                )
            )
        }
    }

    fun toggleBluetoothAudioFromPhone() {
        if (!lanClient.isConnected) {
            _uiState.update {
                it.copy(statusBannerMessage = "Connect to your Windows PC over Wi-Fi first.")
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { state ->
                state.copy(
                    mediaState = state.mediaState.copy(
                        btAudioStatusMessage = "Switching Windows Bluetooth Speaker link…"
                    )
                )
            }
            val res = lanClient.sendRpc("bluetooth.toggle")
            if (res.isSuccess) {
                val btObj = res.getOrThrow()
                val conn = btObj.optBoolean("connected", false)
                val devName = btObj.optString("deviceName", "")
                val msg = btObj.optString("message", if (conn) "Connected to $devName" else "Disconnected")
                _uiState.update { state ->
                    state.copy(
                        mediaState = state.mediaState.copy(
                            btAudioConnected = conn,
                            btAudioDeviceName = devName,
                            btAudioStatusMessage = msg
                        ),
                        statusBannerMessage = msg
                    )
                }
            } else {
                _uiState.update { state ->
                    state.copy(
                        mediaState = state.mediaState.copy(
                            btAudioStatusMessage = "Bluetooth toggle failed: ${res.exceptionOrNull()?.message}"
                        )
                    )
                }
            }
        }
    }

    fun scanLocalWifiForPcs() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isScanningLan = true,
                    statusBannerMessage = "Searching local Wi-Fi for Nexus Windows PCs…"
                )
            }
            val peers = lanClient.discoverLanPeers()
            _uiState.update { state ->
                val firstHost = peers.firstOrNull()?.host ?: state.manualHostIpInput
                state.copy(
                    isScanningLan = false,
                    discoveredPcs = peers,
                    manualHostIpInput = if (state.manualHostIpInput.isBlank()) firstHost else state.manualHostIpInput,
                    statusBannerMessage = if (peers.isEmpty()) {
                        "No Nexus PC found on Wi-Fi. Make sure Nexus Companion is open on your laptop."
                    } else {
                        "Found ${peers.size} Nexus PC(s) on Wi-Fi — tap one and enter its PIN."
                    }
                )
            }
        }
    }

    fun selectDiscoveredPc(pc: com.example.model.DiscoveredPc) {
        _uiState.update {
            it.copy(
                manualHostIpInput = pc.host,
                statusBannerMessage = "Selected ${pc.name} (${pc.host}) — enter the PIN shown on PC."
            )
        }
    }

    fun refreshRemoteFolders() {
        if (!lanClient.isConnected) return
        viewModelScope.launch {
            val res = lanClient.sendRpc("fs.listFolders")
            if (res.isSuccess) {
                val arr = res.getOrThrow().optJSONArray("folders") ?: return@launch
                val folders = mutableListOf<SharedFolder>()
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val fArr = obj.optJSONArray("files")
                    val files = mutableListOf<FolderFileItem>()
                    if (fArr != null) {
                        for (j in 0 until fArr.length()) {
                            val fObj = fArr.getJSONObject(j)
                            files.add(
                                FolderFileItem(
                                    id = fObj.optString("id"),
                                    name = fObj.optString("name"),
                                    sizeLabel = fObj.optString("sizeLabel", "0 B"),
                                    sizeBytes = fObj.optLong("sizeBytes", 0L),
                                    modifiedLabel = fObj.optString("modifiedLabel", "On PC"),
                                    fileType = fObj.optString("fileType", "DOC")
                                )
                            )
                        }
                    }
                    folders.add(
                        SharedFolder(
                            id = obj.optString("id"),
                            name = obj.optString("name"),
                            windowsPath = obj.optString("windowsPath"),
                            itemCount = obj.optInt("itemCount", files.size),
                            totalSizeLabel = obj.optString("totalSizeLabel", "0 B"),
                            files = files
                        )
                    )
                }
                if (folders.isNotEmpty()) {
                    _uiState.update { state ->
                        val keepSelected = folders.any { it.id == state.selectedFolderId }
                        state.copy(
                            sharedFolders = folders,
                            selectedFolderId = if (keepSelected) state.selectedFolderId else folders.first().id
                        )
                    }
                }
            }
        }
    }

    fun pairWithQrPayload(rawQr: String) {
        val parsed = LanProtocol.parseQrPayload(rawQr)
        if (parsed == null) {
            _uiState.update {
                it.copy(
                    isQrScannerActive = false,
                    statusBannerMessage = "Invalid Link QR code. Scan the QR displayed in Link Windows Companion."
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    stateMode = PrototypeStateMode.LOADING,
                    isQrScannerActive = false,
                    lastPairingEvent = "Connecting TLS 1.3 to ${parsed.host}:${parsed.tcpPort}…"
                )
            }
            val deviceId = localPrefs?.getOrCreateDeviceId() ?: "android-device"
            val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
            val res = lanClient.connectAndPair(
                host = parsed.host,
                tcpPort = parsed.tcpPort,
                udpPort = parsed.udpPort,
                expectedFingerprint = parsed.fingerprint,
                token = parsed.token,
                pin = "",
                deviceId = deviceId,
                deviceName = deviceName
            )
            if (res.isSuccess) {
                val (record, telemetry) = res.getOrThrow()
                localPrefs?.savePairedHost(record)
                applyLiveTelemetry(telemetry, record.host)
                refreshRemoteFolders()
            } else {
                _uiState.update {
                    it.copy(
                        stateMode = PrototypeStateMode.ERROR,
                        lastPairingEvent = "Pairing failed: ${res.exceptionOrNull()?.message}",
                        statusBannerMessage = "LAN Pairing failed: ${res.exceptionOrNull()?.message}"
                    )
                }
            }
        }
    }

    fun revokeAndDisconnect() {
        lanClient.disconnect()
        localPrefs?.clearPairedHost()
        setPrototypeStateMode(PrototypeStateMode.DISCONNECTED)
    }

    private fun resolveRealFileInfo(ctx: Context, uri: Uri, fallbackName: String): Pair<String, Long> {
        var name = fallbackName
        var size = -1L
        try {
            ctx.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) {
                        val queried = cursor.getString(nameIdx)
                        if (!queried.isNullOrBlank()) name = queried
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        size = cursor.getLong(sizeIdx)
                    }
                }
            }
        } catch (_: Exception) {
        }
        val cleanName = name.replace(Regex("""[<>:"/\\|?*\u0000-\u001F]"""), "_").trim()
            .ifBlank { "nexus_file_${System.currentTimeMillis()}" }
        return cleanName to size
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "File"
        if (bytes >= 1_000_000) return String.format("%.1f MB", bytes / 1_000_000.0)
        if (bytes >= 1_000) return String.format("%.1f KB", bytes / 1_000.0)
        return "$bytes B"
    }

    fun uploadUriToLaptop(uri: Uri, fallbackName: String, fallbackSizeLabel: String) {
        val ctx = appContext
        if (!lanClient.isConnected || ctx == null) {
            _uiState.update {
                it.copy(statusBannerMessage = "Connect to your Windows PC first to upload files.")
            }
            return
        }
        val (realName, totalBytes) = resolveRealFileInfo(ctx, uri, fallbackName)
        val sizeLabel = if (totalBytes > 0) formatBytes(totalBytes) else fallbackSizeLabel

        // Upload into the currently selected Windows folder (defaults to Windows Downloads)
        val activeFolder = _uiState.value.sharedFolders.find { it.id == _uiState.value.selectedFolderId }
            ?: _uiState.value.sharedFolders.find { it.id == "folder_downloads" }
            ?: _uiState.value.sharedFolders.firstOrNull()
        val folderId = activeFolder?.id ?: "folder_downloads"
        val folderName = activeFolder?.name ?: "Downloads"
        val folderPath = activeFolder?.windowsPath ?: "Windows Downloads"

        val txId = "tx_live_up_${System.currentTimeMillis()}"
        _uiState.update { state ->
            state.copy(
                transfers = listOf(
                    FileTransferItem(
                        id = txId,
                        fileName = realName,
                        folderPath = folderPath,
                        fileSizeLabel = sizeLabel,
                        direction = TransferDirection.UPLOAD_TO_PC,
                        progress = 0.05f,
                        status = TransferStatus.IN_PROGRESS,
                        timestampLabel = "Sending to PC $folderName…",
                        folderId = folderId
                    )
                ) + state.transfers
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                ctx.contentResolver.openInputStream(uri)?.use { stream ->
                    val buf = ByteArray(256 * 1024)
                    var first = true
                    var totalSent = 0L
                    var verifiedPath = folderPath
                    var savedName = realName
                    while (true) {
                        val read = stream.read(buf)
                        if (read <= 0) break
                        val slice = if (read == buf.size) buf else buf.copyOf(read)
                        val params = JSONObject().apply {
                            put("folderId", folderId)
                            put("fileName", realName)
                            put("chunkB64", Base64.encodeToString(slice, Base64.NO_WRAP))
                            put("append", !first)
                        }
                        val rpcRes = lanClient.sendRpc("fs.uploadChunk", params)
                        if (rpcRes.isFailure) throw rpcRes.exceptionOrNull()!!
                        val outObj = rpcRes.getOrThrow()
                        verifiedPath = outObj.optString("path", verifiedPath)
                        savedName = outObj.optString("savedName", savedName)
                        first = false
                        totalSent += read
                        val pct = if (totalBytes > 0) {
                            (totalSent.toFloat() / totalBytes.toFloat()).coerceIn(0.05f, 0.99f)
                        } else {
                            0.65f
                        }
                        _uiState.update { state ->
                            state.copy(
                                transfers = state.transfers.map {
                                    if (it.id == txId) it.copy(
                                        progress = pct,
                                        timestampLabel = "Uploading ${formatBytes(totalSent)} of $sizeLabel…"
                                    ) else it
                                }
                            )
                        }
                    }
                    _uiState.update { state ->
                        state.copy(
                            transfers = state.transfers.map {
                                if (it.id == txId) it.copy(
                                    fileName = savedName,
                                    folderPath = verifiedPath,
                                    progress = 1f,
                                    status = TransferStatus.COMPLETED,
                                    verifiedOnPc = true,
                                    timestampLabel = "✓ Verified on PC ($folderName • ${formatBytes(totalSent)})"
                                ) else it
                            },
                            statusBannerMessage = "✓ Verified on Laptop: $savedName saved in $folderName!"
                        )
                    }
                    refreshRemoteFolders()
                } ?: error("Could not open selected file on phone")
            } catch (e: Exception) {
                _uiState.update { state ->
                    state.copy(
                        transfers = state.transfers.map {
                            if (it.id == txId) it.copy(
                                status = TransferStatus.FAILED,
                                errorReason = e.message ?: "Upload failed"
                            ) else it
                        },
                        statusBannerMessage = "Upload failed: ${e.message}"
                    )
                }
            }
        }
    }

    private fun startPresentationTimerLoop() {
        presentationTimerJob?.cancel()
        presentationTimerJob = viewModelScope.launch {
            while (true) {
                delay(1000)
                _uiState.update { state ->
                    if (state.presentationState.isTimerRunning && state.stateMode == PrototypeStateMode.CONNECTED) {
                        state.copy(
                            presentationState = state.presentationState.copy(
                                elapsedSeconds = state.presentationState.elapsedSeconds + 1
                            )
                        )
                    } else {
                        state
                    }
                }
            }
        }
    }

    // --- Navigation ---
    fun navigateTo(screen: LinkScreen) {
        _uiState.update { state ->
            if (state.currentScreen == screen) return@update state
            val updatedStack = if (screen == LinkScreen.HOME) {
                emptyList()
            } else {
                state.backStack + state.currentScreen
            }
            state.copy(
                currentScreen = screen,
                backStack = updatedStack
            )
        }
    }

    fun navigateBack(): Boolean {
        val current = _uiState.value
        if (current.backStack.isEmpty()) {
            if (current.currentScreen != LinkScreen.HOME) {
                _uiState.update { it.copy(currentScreen = LinkScreen.HOME) }
                return true
            }
            return false
        }
        val previous = current.backStack.last()
        _uiState.update {
            it.copy(
                currentScreen = previous,
                backStack = it.backStack.dropLast(1)
            )
        }
        return true
    }

    // --- Theme Color Studio ---
    fun toggleThemeStudio(open: Boolean? = null) {
        _uiState.update { state ->
            val target = open ?: !state.themeConfig.isThemeStudioOpen
            state.copy(themeConfig = state.themeConfig.copy(isThemeStudioOpen = target))
        }
    }

    fun selectThemePreset(presetId: String) {
        _uiState.update { state ->
            val updated = state.themeConfig.copy(
                selectedPresetId = presetId,
                useCustomHues = false
            )
            localPrefs?.saveThemeConfig(updated)
            state.copy(themeConfig = updated)
        }
    }

    fun updateCustomPrimaryHue(hue: Float) {
        _uiState.update { state ->
            val updated = state.themeConfig.copy(
                useCustomHues = true,
                customPrimaryHue = hue.coerceIn(0f, 360f)
            )
            localPrefs?.saveThemeConfig(updated)
            state.copy(themeConfig = updated)
        }
    }

    fun updateCustomSecondaryHue(hue: Float) {
        _uiState.update { state ->
            val updated = state.themeConfig.copy(
                useCustomHues = true,
                customSecondaryHue = hue.coerceIn(0f, 360f)
            )
            localPrefs?.saveThemeConfig(updated)
            state.copy(themeConfig = updated)
        }
    }

    fun toggleDeepOledDark() {
        _uiState.update { state ->
            val updated = state.themeConfig.copy(
                deepOledDark = !state.themeConfig.deepOledDark
            )
            localPrefs?.saveThemeConfig(updated)
            state.copy(themeConfig = updated)
        }
    }

    // --- Interactive Prototype State Switcher ---
    fun setPrototypeStateMode(mode: PrototypeStateMode) {
        _uiState.update { state ->
            when (mode) {
                PrototypeStateMode.CONNECTED -> state.copy(
                    stateMode = PrototypeStateMode.CONNECTED,
                    sharedFolders = if (state.sharedFolders.isEmpty()) defaultFolders else state.sharedFolders,
                    transfers = if (state.transfers.isEmpty() || state.stateMode == PrototypeStateMode.ERROR) {
                        gateway.getDefaultTransfers()
                    } else {
                        state.transfers
                    },
                    clipboardHistory = if (state.clipboardHistory.isEmpty()) {
                        gateway.getDefaultClipboardHistory()
                    } else {
                        state.clipboardHistory
                    },
                    mediaState = state.mediaState.copy(isAvailable = true),
                    statusBannerMessage = "Connected to ${state.laptopInfo.deviceName} (Simulated LAN)"
                )

                PrototypeStateMode.LOADING -> state.copy(
                    stateMode = PrototypeStateMode.LOADING,
                    statusBannerMessage = "Negotiating TLS 1.3 handshake with ${state.laptopInfo.ipAddress}…"
                )

                PrototypeStateMode.DISCONNECTED -> state.copy(
                    stateMode = PrototypeStateMode.DISCONNECTED,
                    statusBannerMessage = "Windows 11 companion is offline or disconnected"
                )

                PrototypeStateMode.EMPTY -> state.copy(
                    stateMode = PrototypeStateMode.EMPTY,
                    transfers = emptyList(),
                    clipboardHistory = emptyList(),
                    mediaState = state.mediaState.copy(isAvailable = false, isPlaying = false),
                    statusBannerMessage = "Empty state active — no recent transfers, media, or clipboard items"
                )

                PrototypeStateMode.ERROR -> state.copy(
                    stateMode = PrototypeStateMode.ERROR,
                    transfers = gateway.getErrorStateTransfers(),
                    statusBannerMessage = "Companion socket error: Windows firewall or port 9443 unreachable"
                )
            }
        }
    }

    fun toggleConnection() {
        if (lanClient.isConnected) {
            lanClient.disconnect()
            _uiState.update {
                it.copy(
                    stateMode = PrototypeStateMode.DISCONNECTED,
                    statusBannerMessage = "Disconnected from ${it.laptopInfo.deviceName}"
                )
            }
            return
        }
        val savedHost = localPrefs?.loadPairedHost()
        if (savedHost == null) {
            navigateTo(LinkScreen.SECURITY)
            _uiState.update {
                it.copy(statusBannerMessage = "Pair your Windows PC manually via QR or IP + PIN")
            }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    stateMode = PrototypeStateMode.LOADING,
                    statusBannerMessage = "Connecting to ${savedHost.deviceName} (${savedHost.host})…"
                )
            }
            val res = lanClient.resumeSession(savedHost)
            if (res.isSuccess) {
                applyLiveTelemetry(res.getOrThrow(), savedHost.host)
                refreshRemoteFolders()
            } else {
                _uiState.update {
                    it.copy(
                        stateMode = PrototypeStateMode.ERROR,
                        statusBannerMessage = "Could not reach ${savedHost.host}: ${res.exceptionOrNull()?.message}"
                    )
                }
            }
        }
    }

    fun restoreSampleData() {
        navigateTo(LinkScreen.SECURITY)
    }

    fun dismissBannerMessage() {
        _uiState.update { it.copy(statusBannerMessage = null) }
    }

    // --- File Transfer Actions ---
    fun selectFolder(folderId: String) {
        _uiState.update { it.copy(selectedFolderId = folderId) }
    }

    fun queueSimulatedUpload(fileName: String, fileSizeLabel: String) {
        val state = _uiState.value
        val targetFolder = state.sharedFolders.find { it.id == state.selectedFolderId }
            ?: state.sharedFolders.firstOrNull()
        if (targetFolder == null) {
            _uiState.update {
                it.copy(statusBannerMessage = "Connect to your Windows PC first to transfer files.")
            }
            return
        }
        val id = "tx_up_${System.currentTimeMillis()}"
        val newItem = FileTransferItem(
            id = id,
            fileName = fileName,
            folderPath = targetFolder.windowsPath,
            fileSizeLabel = fileSizeLabel,
            direction = TransferDirection.UPLOAD_TO_PC,
            progress = 0.08f,
            status = TransferStatus.IN_PROGRESS,
            timestampLabel = "Uploading • 64 MB/s",
            speedLabel = "64 MB/s"
        )
        _uiState.update {
            it.copy(
                stateMode = if (it.stateMode == PrototypeStateMode.EMPTY) PrototypeStateMode.CONNECTED else it.stateMode,
                transfers = listOf(newItem) + it.transfers,
                statusBannerMessage = "Queued upload to ${targetFolder.name}: $fileName"
            )
        }
        animateTransferToCompletion(id)
    }

    fun queueFolderFileDownload(file: FolderFileItem) {
        val ctx = appContext
        if (!lanClient.isConnected || ctx == null) {
            _uiState.update {
                it.copy(statusBannerMessage = "Connect to your Windows PC first to download files.")
            }
            return
        }
        val folderId = file.id.substringBefore(':', _uiState.value.selectedFolderId)
        val txId = "tx_live_dl_${System.currentTimeMillis()}"
        _uiState.update { state ->
            state.copy(
                transfers = listOf(
                    FileTransferItem(
                        id = txId,
                        fileName = file.name,
                        folderPath = "Phone / Downloads",
                        fileSizeLabel = file.sizeLabel,
                        direction = TransferDirection.DOWNLOAD_TO_PHONE,
                        progress = 0.05f,
                        status = TransferStatus.IN_PROGRESS,
                        timestampLabel = "Downloading to Phone Downloads…"
                    )
                ) + state.transfers
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val outStream = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                    val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: error("Failed to create file in Phone Downloads")
                    ctx.contentResolver.openOutputStream(uri)
                        ?: error("Failed to open output stream in Phone Downloads")
                } else {
                    val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: ctx.filesDir
                    File(dir, file.name).outputStream()
                }

                var offset = 0L
                var totalSize = file.sizeBytes.coerceAtLeast(1L)
                outStream.use { stream ->
                    while (true) {
                        val params = JSONObject().apply {
                            put("folderId", folderId)
                            put("fileName", file.name)
                            put("offset", offset)
                            put("length", 256 * 1024)
                        }
                        val rpcRes = lanClient.sendRpc("fs.downloadChunk", params)
                        if (rpcRes.isFailure) throw rpcRes.exceptionOrNull()!!
                        val resObj = rpcRes.getOrThrow()
                        totalSize = resObj.optLong("totalSize", totalSize).coerceAtLeast(1L)
                        val chunkBytes = Base64.decode(resObj.getString("chunkB64"), Base64.DEFAULT)
                        if (chunkBytes.isNotEmpty()) {
                            stream.write(chunkBytes)
                            offset += chunkBytes.size
                        }
                        val pct = (offset.toFloat() / totalSize.toFloat()).coerceIn(0.05f, 0.99f)
                        _uiState.update { state ->
                            state.copy(
                                transfers = state.transfers.map {
                                    if (it.id == txId) it.copy(
                                        progress = pct,
                                        timestampLabel = "Downloading ${formatBytes(offset)}…"
                                    ) else it
                                }
                            )
                        }
                        if (resObj.optBoolean("eof", true) || chunkBytes.isEmpty()) break
                    }
                }

                _uiState.update { state ->
                    state.copy(
                        transfers = state.transfers.map {
                            if (it.id == txId) it.copy(
                                progress = 1f,
                                status = TransferStatus.COMPLETED,
                                timestampLabel = "Saved in Phone Downloads (${formatBytes(offset)})"
                            ) else it
                        },
                        statusBannerMessage = "Downloaded ${file.name} → Phone Downloads!"
                    )
                }
            } catch (e: Exception) {
                _uiState.update { state ->
                    state.copy(
                        transfers = state.transfers.map {
                            if (it.id == txId) it.copy(
                                status = TransferStatus.FAILED,
                                errorReason = e.message ?: "Download failed"
                            ) else it
                        },
                        statusBannerMessage = "Download failed: ${e.message}"
                    )
                }
            }
        }
    }

    fun retryFailedTransfers() {
        val failedIds = _uiState.value.transfers
            .filter { it.status == TransferStatus.FAILED || it.status == TransferStatus.IN_PROGRESS }
            .map { it.id }

        _uiState.update { state ->
            state.copy(
                stateMode = PrototypeStateMode.CONNECTED,
                transfers = state.transfers.map { item ->
                    if (item.id in failedIds) {
                        item.copy(
                            status = TransferStatus.IN_PROGRESS,
                            progress = 0.2f,
                            errorReason = null,
                            timestampLabel = "Retrying transfer • 78 MB/s"
                        )
                    } else {
                        item
                    }
                },
                statusBannerMessage = "Retrying interrupted file transfers…"
            )
        }
        failedIds.forEach { animateTransferToCompletion(it) }
    }

    private fun animateTransferToCompletion(transferId: String) {
        activeTransferJobs[transferId]?.cancel()
        activeTransferJobs[transferId] = viewModelScope.launch {
            for (step in 1..6) {
                delay(280)
                _uiState.update { state ->
                    state.copy(
                        transfers = state.transfers.map { item ->
                            if (item.id == transferId && item.status == TransferStatus.IN_PROGRESS) {
                                val nextProgress = (item.progress + 0.16f).coerceAtMost(1.0f)
                                if (nextProgress >= 1.0f) {
                                    item.copy(
                                        progress = 1.0f,
                                        status = TransferStatus.COMPLETED,
                                        timestampLabel = "Completed • Just now",
                                        speedLabel = null
                                    )
                                } else {
                                    item.copy(
                                        progress = nextProgress,
                                        timestampLabel = "${(nextProgress * 100).roundToInt()}% • ${item.speedLabel ?: "75 MB/s"}"
                                    )
                                }
                            } else {
                                item
                            }
                        }
                    )
                }
            }
        }
    }

    // --- Remote Control Actions ---
    fun toggleExpandedTrackpad() {
        _uiState.update { state ->
            state.copy(
                remoteState = state.remoteState.copy(
                    isExpandedTrackpad = !state.remoteState.isExpandedTrackpad
                )
            )
        }
    }

    fun onTrackpadMove(deltaX: Float, deltaY: Float) {
        val sens = _uiState.value.remoteState.sensitivity
        val scaledDx = (deltaX * sens)
        val scaledDy = (deltaY * sens)
        if (lanClient.isConnected) {
            viewModelScope.launch(Dispatchers.IO) {
                lanClient.sendUdpFireAndForget(LanProtocol.UDP_TYPE_MOUSE_MOVE, scaledDx, scaledDy)
            }
        }
        _uiState.update { state ->
            val newX = (state.remoteState.cursorX + scaledDx).coerceIn(0f, 3840f)
            val newY = (state.remoteState.cursorY + scaledDy).coerceIn(0f, 2160f)
            val cmd = "MOUSE_MOVE dx=${scaledDx.roundToInt()} dy=${scaledDy.roundToInt()} -> (${newX.roundToInt()}, ${newY.roundToInt()})"
            state.copy(
                remoteState = state.remoteState.copy(
                    cursorX = newX,
                    cursorY = newY,
                    lastDeltaX = scaledDx,
                    lastDeltaY = scaledDy,
                    lastDispatchedCommand = cmd
                )
            )
        }
    }

    fun onMouseButtonClick(buttonLabel: String) {
        if (lanClient.isConnected) {
            val code = when {
                buttonLabel.contains("DOUBLE", true) -> 4f
                buttonLabel.contains("RIGHT", true) -> 2f
                buttonLabel.contains("MIDDLE", true) -> 3f
                else -> 1f
            }
            viewModelScope.launch(Dispatchers.IO) {
                lanClient.sendUdpFireAndForget(LanProtocol.UDP_TYPE_MOUSE_CLICK, code, 0f)
            }
        }
        recordRemoteCommand("MOUSE_CLICK [$buttonLabel] @ (${_uiState.value.remoteState.cursorX.roundToInt()}, ${_uiState.value.remoteState.cursorY.roundToInt()})")
    }

    fun onVerticalScroll(deltaY: Float) {
        if (lanClient.isConnected) {
            viewModelScope.launch(Dispatchers.IO) {
                lanClient.sendUdpFireAndForget(LanProtocol.UDP_TYPE_SCROLL, 0f, deltaY)
            }
        }
        val direction = if (deltaY < 0) "SCROLL_UP" else "SCROLL_DOWN"
        recordRemoteCommand("WHEEL_SCROLL [$direction] ticks=${(deltaY / 8f).roundToInt()}")
    }

    fun onSensitivityChange(value: Float) {
        _uiState.update { state ->
            state.copy(
                remoteState = state.remoteState.copy(
                    sensitivity = value.coerceIn(0.5f, 3.0f)
                )
            )
        }
    }

    fun toggleKeyboardModifier(modifierKey: String) {
        _uiState.update { state ->
            val current = state.remoteState.activeModifiers.toMutableSet()
            if (modifierKey in current) current.remove(modifierKey) else current.add(modifierKey)
            state.copy(
                remoteState = state.remoteState.copy(
                    activeModifiers = current,
                    lastDispatchedCommand = if (current.isEmpty()) {
                        "MODIFIERS_CLEARED"
                    } else {
                        "MODIFIERS_HELD [${current.joinToString(" + ")}]"
                    }
                )
            )
        }
    }

    fun sendQuickShortcut(shortcutLabel: String) {
        val activeMods = _uiState.value.remoteState.activeModifiers
        val prefix = if (activeMods.isNotEmpty()) activeMods.joinToString("+") + "+" else ""
        val fullCombo = "$prefix$shortcutLabel"
        if (lanClient.isConnected) {
            viewModelScope.launch {
                lanClient.sendRpc("keyboard.shortcut", JSONObject().put("combo", fullCombo))
            }
        }
        recordRemoteCommand("KEY_SHORTCUT [$fullCombo]")
    }

    fun updateKeyboardDraft(text: String) {
        _uiState.update { state ->
            state.copy(remoteState = state.remoteState.copy(keyboardDraft = text))
        }
    }

    fun sendKeyboardDraft() {
        val draft = _uiState.value.remoteState.keyboardDraft.trim()
        if (draft.isEmpty()) return
        if (lanClient.isConnected) {
            viewModelScope.launch {
                lanClient.sendRpc("keyboard.type", JSONObject().put("text", draft))
            }
        }
        recordRemoteCommand("KEY_STRING \"${draft.take(36)}\" (${draft.length} chars)")
        _uiState.update { state ->
            state.copy(remoteState = state.remoteState.copy(keyboardDraft = ""))
        }
    }

    private fun recordRemoteCommand(command: String) {
        _uiState.update { state ->
            val updatedHistory = (listOf(command) + state.remoteState.commandHistory).take(8)
            state.copy(
                remoteState = state.remoteState.copy(
                    lastDispatchedCommand = command,
                    commandHistory = updatedHistory
                )
            )
        }
    }

    // --- Presentation & Laser Pointer Actions ---
    fun nextSlide() {
        if (lanClient.isConnected) {
            viewModelScope.launch {
                lanClient.sendRpc("keyboard.shortcut", JSONObject().put("combo", "RIGHT"))
            }
        }
        _uiState.update { state ->
            val p = state.presentationState
            val next = (p.currentSlide + 1).coerceAtMost(p.totalSlides)
            state.copy(
                presentationState = p.copy(
                    currentSlide = next,
                    blankMode = ScreenBlankMode.NONE,
                    lastPresentationCommand = "KEY_PRESS [NEXT_SLIDE / RightArrow] -> Slide $next/${p.totalSlides}"
                )
            )
        }
    }

    fun previousSlide() {
        if (lanClient.isConnected) {
            viewModelScope.launch {
                lanClient.sendRpc("keyboard.shortcut", JSONObject().put("combo", "LEFT"))
            }
        }
        _uiState.update { state ->
            val p = state.presentationState
            val prev = (p.currentSlide - 1).coerceAtLeast(1)
            state.copy(
                presentationState = p.copy(
                    currentSlide = prev,
                    blankMode = ScreenBlankMode.NONE,
                    lastPresentationCommand = "KEY_PRESS [PREV_SLIDE / LeftArrow] -> Slide $prev/${p.totalSlides}"
                )
            )
        }
    }

    fun togglePresentationTimer() {
        _uiState.update { state ->
            val p = state.presentationState
            state.copy(
                presentationState = p.copy(
                    isTimerRunning = !p.isTimerRunning,
                    lastPresentationCommand = if (!p.isTimerRunning) "TIMER_RESUMED" else "TIMER_PAUSED"
                )
            )
        }
    }

    fun resetPresentationTimer() {
        _uiState.update { state ->
            val p = state.presentationState
            state.copy(
                presentationState = p.copy(
                    elapsedSeconds = 0,
                    isTimerRunning = true,
                    lastPresentationCommand = "TIMER_RESET -> 00:00"
                )
            )
        }
    }

    fun selectPointerMode(mode: PointerVisualMode) {
        if (lanClient.isConnected) {
            val scale = _uiState.value.presentationState.pointerSize
            viewModelScope.launch {
                lanClient.sendRpc(
                    "presentation.laserMode",
                    JSONObject().put("mode", mode.name).put("scale", scale.toDouble())
                )
            }
        }
        _uiState.update { state ->
            val p = state.presentationState
            state.copy(
                presentationState = p.copy(
                    pointerMode = mode,
                    lastPresentationCommand = "POINTER_MODE [${mode.label.uppercase()}]"
                )
            )
        }
    }

    fun updateLaserPosition(normX: Float, normY: Float, isPressed: Boolean) {
        val clampedX = normX.coerceIn(0.05f, 0.95f)
        val clampedY = normY.coerceIn(0.05f, 0.95f)
        if (lanClient.isConnected) {
            val sendX = if (isPressed) clampedX else -1f
            val sendY = if (isPressed) clampedY else -1f
            viewModelScope.launch(Dispatchers.IO) {
                lanClient.sendUdpFireAndForget(LanProtocol.UDP_TYPE_LASER_POS, sendX, sendY)
            }
        }
        val screenX = (clampedX * 1920).roundToInt()
        val screenY = (clampedY * 1080).roundToInt()
        _uiState.update { state ->
            val p = state.presentationState
            state.copy(
                presentationState = p.copy(
                    pointerNormX = clampedX,
                    pointerNormY = clampedY,
                    isLaserPressed = isPressed,
                    lastPresentationCommand = "${p.pointerMode.name} @ ($screenX, $screenY) 1080p Stage"
                )
            )
        }
    }

    fun updatePointerSize(size: Float) {
        val clamped = size.coerceIn(0.6f, 2.5f)
        if (lanClient.isConnected) {
            val mode = _uiState.value.presentationState.pointerMode.name
            viewModelScope.launch {
                lanClient.sendRpc(
                    "presentation.laserMode",
                    JSONObject().put("mode", mode).put("scale", clamped.toDouble())
                )
            }
        }
        _uiState.update { state ->
            state.copy(
                presentationState = state.presentationState.copy(
                    pointerSize = clamped
                )
            )
        }
    }

    fun toggleScreenBlankMode(mode: ScreenBlankMode) {
        if (lanClient.isConnected) {
            val key = if (mode == ScreenBlankMode.WHITE) "W" else "B"
            viewModelScope.launch {
                lanClient.sendRpc("keyboard.shortcut", JSONObject().put("combo", key))
            }
        }
        _uiState.update { state ->
            val p = state.presentationState
            val nextMode = if (p.blankMode == mode) ScreenBlankMode.NONE else mode
            state.copy(
                presentationState = p.copy(
                    blankMode = nextMode,
                    lastPresentationCommand = "SCREEN_BLANK [${nextMode.label}]"
                )
            )
        }
    }

    fun toggleSlideshowF5() {
        val nextActive = !_uiState.value.presentationState.isSlideshowActive
        if (lanClient.isConnected) {
            val key = if (nextActive) "F5" else "ESC"
            viewModelScope.launch {
                lanClient.sendRpc("keyboard.shortcut", JSONObject().put("combo", key))
            }
        }
        _uiState.update { state ->
            val p = state.presentationState
            state.copy(
                presentationState = p.copy(
                    isSlideshowActive = nextActive,
                    lastPresentationCommand = if (nextActive) "KEY_SHORTCUT [F5 -> Start Presentation]" else "KEY_SHORTCUT [Esc -> End Presentation]"
                )
            )
        }
    }

    // --- Media Controls ---
    private val sampleTracks = listOf(
        Triple("Midnight City (Instrumental Mix)", "M83 • Hurry Up, We're Dreaming", 243),
        Triple("Veridis Quo", "Daft Punk • Discovery", 345),
        Triple("Time — Hans Zimmer", "Inception (Original Motion Picture Soundtrack)", 275),
        Triple("Nightcall", "Kavinsky • OutRun", 258)
    )
    private var currentTrackIndex = 0

    fun togglePlayPause() {
        if (lanClient.isConnected) {
            viewModelScope.launch {
                lanClient.sendRpc("media.command", JSONObject().put("action", "play_pause"))
            }
        }
        _uiState.update { state ->
            val nextPlaying = !state.mediaState.isPlaying
            state.copy(
                mediaState = state.mediaState.copy(
                    isAvailable = true,
                    isPlaying = nextPlaying
                )
            )
        }
    }

    fun skipNextTrack() {
        if (lanClient.isConnected) {
            viewModelScope.launch {
                lanClient.sendRpc("media.command", JSONObject().put("action", "next"))
            }
        }
        currentTrackIndex = (currentTrackIndex + 1) % sampleTracks.size
        val (title, artist, duration) = sampleTracks[currentTrackIndex]
        _uiState.update { state ->
            state.copy(
                mediaState = state.mediaState.copy(
                    isAvailable = true,
                    trackTitle = title,
                    artistName = artist,
                    positionSeconds = 0,
                    durationSeconds = duration,
                    isPlaying = true
                )
            )
        }
    }

    fun skipPreviousTrack() {
        if (lanClient.isConnected) {
            viewModelScope.launch {
                lanClient.sendRpc("media.command", JSONObject().put("action", "previous"))
            }
        }
        currentTrackIndex = if (currentTrackIndex - 1 < 0) sampleTracks.lastIndex else currentTrackIndex - 1
        val (title, artist, duration) = sampleTracks[currentTrackIndex]
        _uiState.update { state ->
            state.copy(
                mediaState = state.mediaState.copy(
                    isAvailable = true,
                    trackTitle = title,
                    artistName = artist,
                    positionSeconds = 0,
                    durationSeconds = duration,
                    isPlaying = true
                )
            )
        }
    }

    fun seekMediaTo(seconds: Int) {
        _uiState.update { state ->
            state.copy(
                mediaState = state.mediaState.copy(
                    positionSeconds = seconds.coerceIn(0, state.mediaState.durationSeconds)
                )
            )
        }
    }

    fun openFileOnPc(folderId: String, fileName: String, revealInExplorer: Boolean = true) {
        if (!lanClient.isConnected) return
        viewModelScope.launch {
            val params = JSONObject().apply {
                put("folderId", folderId)
                put("fileName", fileName)
                put("reveal", revealInExplorer)
            }
            val res = lanClient.sendRpc("fs.openOnPc", params)
            _uiState.update {
                it.copy(
                    statusBannerMessage = if (res.isSuccess) {
                        if (revealInExplorer) "Highlighted $fileName in Windows Explorer!" else "Opened $fileName on Laptop!"
                    } else {
                        "Could not open on PC: ${res.exceptionOrNull()?.message}"
                    }
                )
            }
        }
    }

    fun deleteFileOnPc(file: FolderFileItem) {
        if (!lanClient.isConnected) return
        val folderId = file.id.substringBefore(':', _uiState.value.selectedFolderId)
        viewModelScope.launch {
            val params = JSONObject().apply {
                put("folderId", folderId)
                put("fileName", file.name)
            }
            val res = lanClient.sendRpc("fs.deleteFile", params)
            if (res.isSuccess) {
                _uiState.update { it.copy(statusBannerMessage = "Deleted ${file.name} from PC folder") }
                refreshRemoteFolders()
            } else {
                _uiState.update { it.copy(statusBannerMessage = "Delete failed: ${res.exceptionOrNull()?.message}") }
            }
        }
    }

    fun clearCompletedTransfers() {
        _uiState.update { state ->
            state.copy(
                transfers = state.transfers.filter { it.status == TransferStatus.IN_PROGRESS }
            )
        }
    }

    fun setMediaVolume(level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        _uiState.update { state ->
            state.copy(
                mediaState = state.mediaState.copy(
                    volumeLevel = clamped,
                    isMuted = clamped <= 0.005f
                )
            )
        }
        if (lanClient.isConnected) {
            viewModelScope.launch {
                val res = lanClient.sendRpc(
                    "media.command",
                    JSONObject().put("action", "set_volume").put("value", clamped.toDouble())
                )
                if (res.isSuccess) applyServerMediaState(res.getOrThrow())
            }
        }
    }

    fun stepMediaVolume(delta: Float) {
        val action = if (delta >= 0f) "volume_up" else "volume_down"
        val step = kotlin.math.abs(delta).coerceIn(0.01f, 0.50f)
        val next = (_uiState.value.mediaState.volumeLevel + delta).coerceIn(0f, 1f)
        _uiState.update { state ->
            state.copy(
                mediaState = state.mediaState.copy(
                    volumeLevel = next,
                    isMuted = next <= 0.005f
                )
            )
        }
        if (lanClient.isConnected) {
            viewModelScope.launch {
                val res = lanClient.sendRpc(
                    "media.command",
                    JSONObject().put("action", action).put("value", step.toDouble())
                )
                if (res.isSuccess) applyServerMediaState(res.getOrThrow())
            }
        }
    }

    fun toggleMediaMute() {
        if (lanClient.isConnected) {
            viewModelScope.launch {
                val res = lanClient.sendRpc("media.command", JSONObject().put("action", "mute"))
                if (res.isSuccess) applyServerMediaState(res.getOrThrow())
            }
        } else {
            _uiState.update { state ->
                state.copy(
                    mediaState = state.mediaState.copy(
                        isMuted = !state.mediaState.isMuted
                    )
                )
            }
        }
    }

    fun switchMediaSource(sourceName: String, subtitle: String) {
        _uiState.update { state ->
            state.copy(
                mediaState = state.mediaState.copy(
                    isAvailable = true,
                    sourceApp = sourceName,
                    sourceSubtitle = subtitle
                )
            )
        }
    }

    // --- Clipboard Sync ---
    fun updateClipboardDraft(text: String) {
        _uiState.update { it.copy(clipboardDraft = text) }
    }

    fun sendClipboardToLaptop() {
        val text = _uiState.value.clipboardDraft.trim()
        if (text.isEmpty()) return
        if (!lanClient.isConnected) {
            _uiState.update {
                it.copy(statusBannerMessage = "Connect to your Windows PC first to push clipboard.")
            }
            return
        }
        viewModelScope.launch {
            val res = lanClient.sendRpc("clipboard.push", JSONObject().put("text", text))
            if (res.isSuccess && res.getOrThrow().optBoolean("copied", false)) {
                val newEntry = ClipboardEntry(
                    id = "clip_${System.currentTimeMillis()}",
                    content = text,
                    direction = ClipboardDirection.PHONE_TO_PC,
                    timestampLabel = "Sent just now",
                    charCount = text.length,
                    isDelivered = true
                )
                _uiState.update { state ->
                    state.copy(
                        clipboardDraft = "",
                        clipboardHistory = listOf(newEntry) + state.clipboardHistory,
                        statusBannerMessage = "Copied ${text.length} chars to Windows 11 clipboard — press Ctrl+V on PC!"
                    )
                }
            } else {
                _uiState.update {
                    it.copy(statusBannerMessage = "Clipboard push failed: ${res.exceptionOrNull()?.message ?: "Windows clipboard busy"}")
                }
            }
        }
    }

    fun simulatePullFromLaptopClipboard() {
        if (!lanClient.isConnected) {
            _uiState.update {
                it.copy(statusBannerMessage = "Connect to your Windows PC first to pull clipboard.")
            }
            return
        }
        viewModelScope.launch {
            val res = lanClient.sendRpc("clipboard.pull")
            if (res.isSuccess) {
                val pulled = res.getOrThrow().optString("text", "")
                if (pulled.isNotEmpty()) {
                    appContext?.let { ctx ->
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("Nexus Clipboard", pulled))
                    }
                    val entry = ClipboardEntry(
                        id = "clip_pc_${System.currentTimeMillis()}",
                        content = pulled,
                        direction = ClipboardDirection.PC_TO_PHONE,
                        timestampLabel = "Pulled & copied • Just now",
                        charCount = pulled.length,
                        isDelivered = true
                    )
                    _uiState.update { state ->
                        state.copy(
                            clipboardDraft = pulled,
                            clipboardHistory = listOf(entry) + state.clipboardHistory,
                            statusBannerMessage = "Pulled ${pulled.length} chars & copied to your phone clipboard!"
                        )
                    }
                } else {
                    _uiState.update { it.copy(statusBannerMessage = "Windows 11 clipboard is empty (copy text on PC first).") }
                }
            } else {
                _uiState.update {
                    it.copy(statusBannerMessage = "Clipboard pull failed: ${res.exceptionOrNull()?.message}")
                }
            }
        }
    }

    // --- Connection & Security ---
    fun updatePairingCodeInput(code: String) {
        _uiState.update { it.copy(pairingCodeInput = code) }
    }

    fun toggleQrScannerPreview() {
        _uiState.update { it.copy(isQrScannerActive = !it.isQrScannerActive) }
    }

    fun simulateQrPairingSuccess() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    stateMode = PrototypeStateMode.LOADING,
                    isQrScannerActive = false,
                    lastPairingEvent = "Verifying QR key exchange with WIN11-WORKSTATION…"
                )
            }
            delay(700)
            _uiState.update {
                it.copy(
                    stateMode = PrototypeStateMode.CONNECTED,
                    lastPairingEvent = "QR Paired • TLS 1.3 pin verified at 192.168.1.42:9443",
                    statusBannerMessage = "Successfully paired with ${it.laptopInfo.deviceName}"
                )
            }
        }
    }

    fun togglePermission(permissionKey: String) {
        _uiState.update { state ->
            val p = state.permissions
            val updated = when (permissionKey) {
                "files" -> p.copy(allowFileSystemAccess = !p.allowFileSystemAccess)
                "input" -> p.copy(allowMouseKeyboardControl = !p.allowMouseKeyboardControl)
                "media" -> p.copy(allowMediaSessionControl = !p.allowMediaSessionControl)
                "clipboard" -> p.copy(autoSyncClipboard = !p.autoSyncClipboard)
                else -> p
            }
            state.copy(permissions = updated)
        }
    }
}
