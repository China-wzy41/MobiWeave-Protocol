package com.mobiweave.phone.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * 把导出的文件交给系统「分享」面板。
 *
 * 为什么要这个：导出目录是 `Android/data/<包名>/files`，Android 11 起对文件管理器和
 * Windows 的 MTP 基本不可见，用户「找不到文件」。走分享面板可以直接发到微信/QQ/邮件/网盘。
 */
object ExportSharer {

    fun share(context: Context, file: File, mime: String, title: String) {
        val uri: Uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, title).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }
}
