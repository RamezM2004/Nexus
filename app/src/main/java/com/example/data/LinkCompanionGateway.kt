package com.example.data

import com.example.model.ClipboardDirection
import com.example.model.ClipboardEntry
import com.example.model.FileTransferItem
import com.example.model.FolderFileItem
import com.example.model.LaptopConnectionInfo
import com.example.model.MediaSessionState
import com.example.model.SharedFolder
import com.example.model.TransferDirection
import com.example.model.TransferStatus

/**
 * Modular gateway contract separating the Android UI from the underlying
 * Windows 11 companion transport (LAN WebSocket / TLS 1.3 daemon to be integrated later).
 */
interface LinkCompanionGateway {
    fun getDefaultLaptopInfo(): LaptopConnectionInfo
    fun getDefaultSharedFolders(): List<SharedFolder>
    fun getDefaultTransfers(): List<FileTransferItem>
    fun getErrorStateTransfers(): List<FileTransferItem>
    fun getDefaultMediaSession(): MediaSessionState
    fun getDefaultClipboardHistory(): List<ClipboardEntry>
}

class PrototypeLinkGateway : LinkCompanionGateway {

    override fun getDefaultLaptopInfo(): LaptopConnectionInfo {
        return LaptopConnectionInfo(
            deviceName = "No PC Paired",
            modelName = "Manual Pairing Required (Windows 11)",
            osVersion = "Windows 11",
            ipAddress = "Not connected",
            wifiNetwork = "Local Wi-Fi LAN",
            linkSpeedMbps = 0,
            latencyMs = 0,
            laptopBatteryPercent = 0,
            isCharging = false,
            tlsFingerprint = "Not pinned yet — scan Nexus QR code",
            pairedPhoneName = "This Android Device",
            lastVerifiedLabel = "Manual pairing only"
        )
    }

    override fun getDefaultSharedFolders(): List<SharedFolder> = emptyList()

    override fun getDefaultTransfers(): List<FileTransferItem> = emptyList()

    override fun getErrorStateTransfers(): List<FileTransferItem> = emptyList()

    override fun getDefaultMediaSession(): MediaSessionState = MediaSessionState()

    override fun getDefaultClipboardHistory(): List<ClipboardEntry> = emptyList()
}
