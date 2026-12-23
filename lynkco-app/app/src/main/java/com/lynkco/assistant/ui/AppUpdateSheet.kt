package com.lynkco.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lynkco.assistant.BuildConfig
import com.lynkco.assistant.data.AppReleaseInfo
import com.lynkco.assistant.ui.components.GalleryBottomSheet
import com.lynkco.assistant.ui.components.GalleryInlineAlert
import com.lynkco.assistant.ui.components.GalleryPill
import com.lynkco.assistant.ui.components.GallerySurface
import com.lynkco.assistant.ui.components.PillTone
import com.lynkco.assistant.ui.theme.GalleryColors
import com.lynkco.assistant.ui.theme.tnum
import java.io.File

@Composable
fun AppUpdateSheet(
    release: AppReleaseInfo,
    isDownloading: Boolean,
    downloadedBytes: Long,
    totalBytes: Long,
    downloadedApkPath: String?,
    awaitingInstallPermission: Boolean,
    statusBanner: String?,
    errorMessage: String?,
    onDownloadAndInstall: () -> Unit,
    onCancelDownload: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onIgnoreVersion: () -> Unit,
    onDismiss: () -> Unit,
) {
    val alreadyDownloaded = !downloadedApkPath.isNullOrBlank() && File(downloadedApkPath).isFile
    val confirmText = when {
        isDownloading -> "取消下载"
        awaitingInstallPermission -> "前往授权并安装"
        alreadyDownloaded -> "立即安装"
        else -> "下载并安装"
    }

    GalleryBottomSheet(
        title = "发现新版本 ${release.tagName}",
        onDismiss = onDismiss,
        confirmText = confirmText,
        confirmDanger = isDownloading,
        onConfirm = {
            if (isDownloading) onCancelDownload() else onDownloadAndInstall()
        },
        cancelText = "稍后再说",
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GalleryPill(text = "v${BuildConfig.VERSION_NAME} → ${release.tagName}", tone = PillTone.ACCENT)
            if (release.apkSizeBytes > 0L) {
                GalleryPill(text = formatBytes(release.apkSizeBytes), tone = PillTone.NEUTRAL)
            }
            if (release.expectedSha256.isNotBlank()) {
                GalleryPill(text = "SHA-256 校验", tone = PillTone.OK)
            }
        }

        val displayNotes = remember(release.notes) { formatReleaseNotesForDisplay(release.notes) }
        if (displayNotes.isNotBlank()) {
            GallerySurface(shape = RoundedCornerShape(14.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(14.dp),
                ) {
                    Text(
                        text = displayNotes,
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 20.sp),
                        color = GalleryColors.Ink,
                    )
                }
            }
        }

        if (isDownloading) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val effectiveTotal = if (totalBytes > 0L) totalBytes else release.apkSizeBytes
                if (effectiveTotal > 0L) {
                    val progress = (downloadedBytes.toFloat() / effectiveTotal.toFloat()).coerceIn(0f, 1f)
                    val pct = (progress * 100).toInt()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "正在下载 ${release.apkName}",
                            style = MaterialTheme.typography.labelMedium,
                            color = GalleryColors.InkSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "$pct% · ${formatBytes(downloadedBytes)} / ${formatBytes(effectiveTotal)}",
                            style = MaterialTheme.typography.labelMedium.tnum(),
                            color = GalleryColors.Ink,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape),
                        color = GalleryColors.Accent,
                        trackColor = GalleryColors.SurfacePressed,
                    )
                } else {
                    Text(
                        text = "正在下载 ${formatBytes(downloadedBytes)}...",
                        style = MaterialTheme.typography.labelMedium.tnum(),
                        color = GalleryColors.InkSecondary,
                    )
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape),
                        color = GalleryColors.Accent,
                        trackColor = GalleryColors.SurfacePressed,
                    )
                }
            }
        }

        if (!errorMessage.isNullOrBlank()) {
            GalleryInlineAlert(message = errorMessage)
        } else if (!statusBanner.isNullOrBlank() && !isDownloading) {
            Text(
                text = statusBanner,
                style = MaterialTheme.typography.bodySmall,
                color = GalleryColors.InkSecondary,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "浏览器打开 Release 页",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = GalleryColors.InkSecondary,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onOpenInBrowser,
                    )
                    .padding(vertical = 4.dp),
            )
            if (!isDownloading) {
                Text(
                    text = "忽略此版本",
                    style = MaterialTheme.typography.labelMedium,
                    color = GalleryColors.InkTertiary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onIgnoreVersion,
                        )
                        .padding(vertical = 4.dp),
                )
            }
        }
    }
}

internal fun formatReleaseNotesForDisplay(rawNotes: String): String {
    if (rawNotes.isBlank()) return ""
    val out = mutableListOf<String>()
    var skipRest = false
    for (rawLine in rawNotes.lines()) {
        val trimmed = rawLine.trim()
        if (trimmed.startsWith("### 安装与校验") || trimmed.startsWith("## 安装与校验")) {
            skipRest = true
            break
        }
        if (skipRest) continue
        if (trimmed.startsWith("## 领克签到助手") || trimmed.startsWith("## 领克助手") || trimmed.startsWith("完整变更对比：")) continue
        if (trimmed == "---") continue

        val cleaned = trimmed
            .replace(Regex("^#{1,4}\\s+"), "")
            .replace("**", "")
            .replace("`", "")
            .replace(Regex("^[-*]\\s+"), "• ")
        if (cleaned.isBlank()) {
            if (out.isNotEmpty() && out.last().isNotEmpty()) out.add("")
        } else {
            out.add(cleaned)
        }
    }
    while (out.isNotEmpty() && out.last().isEmpty()) {
        out.removeAt(out.lastIndex)
    }
    return out.joinToString("\n")
}

internal fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    return when {
        bytes >= mb -> "%.1f MB".format(bytes / mb)
        bytes >= kb -> "%.0f KB".format(bytes / kb)
        else -> "$bytes B"
    }
}
