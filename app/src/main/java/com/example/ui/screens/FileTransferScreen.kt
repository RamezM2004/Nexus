package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.FolderFileItem
import com.example.model.LinkScreen
import com.example.model.LinkUiState
import com.example.model.PrototypeStateMode
import com.example.model.SharedFolder
import com.example.model.TransferDirection
import com.example.model.TransferStatus
import com.example.ui.components.LinkSurfaceCard
import com.example.ui.components.SectionHeaderRow
import com.example.ui.components.StateFeedbackBanner
import com.example.ui.theme.LocalLinkPalette
import com.example.ui.theme.StatusConnected
import com.example.ui.theme.StatusError
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@Composable
fun FileTransferScreen(
    uiState: LinkUiState,
    onSelectFolder: (String) -> Unit,
    onUploadSimulated: (String, String) -> Unit,
    onUploadUri: (Uri, String, String) -> Unit = { _, n, s -> onUploadSimulated(n, s) },
    onDownloadFolderFile: (FolderFileItem) -> Unit,
    onRefreshFolders: () -> Unit = {},
    onOpenFileOnPc: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onDeleteFileOnPc: (FolderFileItem) -> Unit = {},
    onClearCompletedTransfers: () -> Unit = {},
    onRetryFailedTransfers: () -> Unit,
    onToggleConnection: () -> Unit,
    onRestoreSampleData: () -> Unit,
    onNavigateToScreen: (LinkScreen) -> Unit,
    onDismissBanner: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalLinkPalette.current
    var searchQuery by remember { mutableStateOf("") }
    val isConnected = uiState.stateMode == PrototypeStateMode.CONNECTED

    LaunchedEffect(isConnected) {
        if (isConnected) {
            onRefreshFolders()
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            val fallback = "Photo_${System.currentTimeMillis() % 10000}.jpg"
            onUploadUri(uri, fallback, "Photo")
        }
    }

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val fallback = "Document_${System.currentTimeMillis() % 10000}"
            onUploadUri(uri, fallback, "File")
        }
    }

    val selectedFolder = uiState.sharedFolders.find { it.id == uiState.selectedFolderId }
        ?: uiState.sharedFolders.firstOrNull()

    val uploadedNamesSet = remember(uiState.transfers) {
        uiState.transfers
            .filter { it.direction == TransferDirection.UPLOAD_TO_PC && it.status == TransferStatus.COMPLETED }
            .map { it.fileName }
            .toSet()
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("file_transfer_screen_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            StateFeedbackBanner(
                stateMode = uiState.stateMode,
                bannerMessage = uiState.statusBannerMessage,
                onReconnect = onToggleConnection,
                onRestoreSampleData = onRestoreSampleData,
                onOpenSecurity = { onNavigateToScreen(LinkScreen.SECURITY) },
                onDismissMessage = onDismissBanner
            )
        }

        // 1. Send Files from Phone -> Laptop Card (Real Android Photo & Document Pickers!)
        item {
            LinkSurfaceCard(
                useSubtleGradientGlow = true,
                borderColor = palette.primary.copy(alpha = 0.55f)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Send from Phone → Laptop",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = selectedFolder?.let { "Destination: ${it.name} (${it.windowsPath})" }
                                ?: "Default Destination: Windows Downloads",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Real Photo & Video Picker Button
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.primaryGradient)
                            .clickable(enabled = isConnected) {
                                photoPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                )
                            }
                            .testTag("files_upload_photo_button")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Image,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Send Photo / Video",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    // Real Any-File System Picker Button
                    OutlinedButton(
                        onClick = { documentPickerLauncher.launch(arrayOf("*/*")) },
                        enabled = isConnected,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, palette.primary.copy(alpha = 0.7f)),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("files_upload_file_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.UploadFile,
                            contentDescription = null,
                            tint = palette.secondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Send Any File",
                            style = MaterialTheme.typography.labelLarge,
                            color = TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // 2. Live Transfer Status & Verification Log (Placed right under Send buttons so you see results immediately!)
        item {
            val uploadCount = uiState.transfers.count { it.direction == TransferDirection.UPLOAD_TO_PC }
            val downloadCount = uiState.transfers.count { it.direction == TransferDirection.DOWNLOAD_TO_PHONE }
            val hasCompleted = uiState.transfers.any { it.status != TransferStatus.IN_PROGRESS }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "TRANSFER VERIFICATION LOG",
                        style = MaterialTheme.typography.titleSmall,
                        color = TextSecondary
                    )
                    Text(
                        text = "↑$uploadCount  ↓$downloadCount",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.secondary
                    )
                }
                if (hasCompleted) {
                    Text(
                        text = "Clear Log",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onClearCompletedTransfers)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        if (uiState.transfers.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = palette.surface,
                    border = BorderStroke(1.dp, palette.border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("files_empty_queue_card")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = TextMuted,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = "No transfers yet in this session — send a photo or file above to see live PC verification.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
            }
        } else {
            items(
                items = uiState.transfers,
                key = { it.id }
            ) { transfer ->
                TransferItemRowCard(
                    item = transfer,
                    onRetry = onRetryFailedTransfers,
                    onOpenOnPc = if (isConnected && transfer.direction == TransferDirection.UPLOAD_TO_PC) {
                        { onOpenFileOnPc(transfer.folderId, transfer.fileName, true) }
                    } else null
                )
            }
        }

        // 3. Shared Laptop Folders Selector (Downloads first by default)
        if (uiState.sharedFolders.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "LAPTOP FOLDERS (SELECT DESTINATION / BROWSE)",
                            style = MaterialTheme.typography.titleSmall,
                            color = TextSecondary
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = isConnected, onClick = onRefreshFolders)
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh Folders",
                                tint = palette.secondary,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Refresh",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.secondary
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        uiState.sharedFolders.forEach { folder ->
                            SharedFolderChipCard(
                                folder = folder,
                                isSelected = folder.id == selectedFolder?.id,
                                onClick = { onSelectFolder(folder.id) }
                            )
                        }
                    }
                }
            }
        }

        // 4. Selected Laptop Folder File Manager (Search, Download to Phone, Open on PC, Delete)
        if (selectedFolder != null && isConnected) {
            item {
                val filteredFiles = remember(selectedFolder.files, searchQuery) {
                    if (searchQuery.isBlank()) selectedFolder.files
                    else selectedFolder.files.filter { it.name.contains(searchQuery.trim(), ignoreCase = true) }
                }

                LinkSurfaceCard(
                    modifier = Modifier.testTag("selected_folder_files_card")
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "PC ${selectedFolder.name} (${selectedFolder.itemCount} total)",
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = selectedFolder.windowsPath,
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Search / Filter Files in Folder
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = {
                            Text(
                                text = "Search files in ${selectedFolder.name}…",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextMuted
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Clear search",
                                        tint = TextSecondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = palette.primary,
                            unfocusedBorderColor = palette.border,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            focusedContainerColor = palette.background,
                            unfocusedContainerColor = palette.background
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    if (filteredFiles.isEmpty()) {
                        Text(
                            text = if (searchQuery.isBlank()) "This folder is empty." else "No files match \"$searchQuery\".",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMuted,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            filteredFiles.forEach { fileItem ->
                                FolderFileRow(
                                    file = fileItem,
                                    isRecentlyUploaded = fileItem.name in uploadedNamesSet,
                                    onDownload = { onDownloadFolderFile(fileItem) },
                                    onOpenOnPc = {
                                        onOpenFileOnPc(selectedFolder.id, fileItem.name, false)
                                    },
                                    onDeleteOnPc = { onDeleteFileOnPc(fileItem) }
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SharedFolderChipCard(
    folder: SharedFolder,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val palette = LocalLinkPalette.current
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (isSelected) palette.primary.copy(alpha = 0.2f) else palette.surface,
        border = BorderStroke(
            width = 1.dp,
            color = if (isSelected) palette.primary else palette.border
        ),
        modifier = Modifier
            .width(168.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .testTag("shared_folder_${folder.id}")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (isSelected) Icons.Default.FolderOpen else Icons.Default.Folder,
                    contentDescription = folder.name,
                    tint = if (isSelected) palette.secondary else palette.primary,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = folder.totalSizeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
            }
            Text(
                text = folder.name,
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${folder.itemCount} files",
                style = MaterialTheme.typography.labelSmall,
                color = if (isSelected) palette.secondary else TextSecondary
            )
        }
    }
}

@Composable
private fun FolderFileRow(
    file: FolderFileItem,
    isRecentlyUploaded: Boolean,
    onDownload: () -> Unit,
    onOpenOnPc: () -> Unit,
    onDeleteOnPc: () -> Unit
) {
    val palette = LocalLinkPalette.current
    var confirmDelete by remember { mutableStateOf(false) }

    val icon = when (file.fileType) {
        "IMAGE" -> Icons.Default.Image
        "VIDEO" -> Icons.Default.VideoFile
        else -> Icons.Default.Description
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.surfaceElevated,
        border = BorderStroke(
            1.dp,
            if (isRecentlyUploaded) StatusConnected.copy(alpha = 0.65f) else palette.border
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("folder_file_${file.id}")
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (isRecentlyUploaded) StatusConnected.copy(alpha = 0.18f)
                                else palette.primary.copy(alpha = 0.16f)
                            )
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (isRecentlyUploaded) StatusConnected else palette.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = file.name,
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextPrimary,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (isRecentlyUploaded) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = StatusConnected.copy(alpha = 0.2f)
                                ) {
                                    Text(
                                        text = "SENT ✓",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = StatusConnected,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            text = "${file.sizeLabel} • ${file.modifiedLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    // Download to Phone Downloads
                    OutlinedButton(
                        onClick = onDownload,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, palette.secondary.copy(alpha = 0.6f)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .height(32.dp)
                            .testTag("download_btn_${file.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = "Save to Phone",
                            tint = palette.secondary,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text("Phone", style = MaterialTheme.typography.labelSmall, color = palette.secondary)
                    }

                    // Open directly on Laptop
                    IconButton(
                        onClick = onOpenOnPc,
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.background)
                    ) {
                        Icon(
                            imageVector = Icons.Default.OpenInNew,
                            contentDescription = "Open on PC",
                            tint = TextPrimary,
                            modifier = Modifier.size(15.dp)
                        )
                    }

                    // Delete from PC folder (2-tap safe confirm)
                    IconButton(
                        onClick = {
                            if (confirmDelete) {
                                confirmDelete = false
                                onDeleteOnPc()
                            } else {
                                confirmDelete = true
                            }
                        },
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (confirmDelete) StatusError else palette.background)
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Delete file",
                            tint = if (confirmDelete) Color.White else TextMuted,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }

            if (confirmDelete) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Tap trash icon again to delete from PC",
                        style = MaterialTheme.typography.labelSmall,
                        color = StatusError
                    )
                    Text(
                        text = "Cancel",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        modifier = Modifier.clickable { confirmDelete = false }
                    )
                }
            }
        }
    }
}
