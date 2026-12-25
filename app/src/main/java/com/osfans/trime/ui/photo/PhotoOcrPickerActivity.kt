/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ui.photo

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.core.content.FileProvider
import com.osfans.trime.R
import com.osfans.trime.data.ocr.PhotoOcrBridge
import java.io.File

/**
 * 拍照识字：透明中转页。
 *
 * IME 是 Service，不能 startActivityForResult；这里起系统相册（ACTION_GET_CONTENT）
 * 或相机（ACTION_IMAGE_CAPTURE + FileProvider），拿到图片 Uri 后放进 [PhotoOcrBridge]
 * 并立即 finish，回到原来的应用；键盘重新弹出时由 InputView 消费并打开识字窗。
 * 不需要存储/相机权限（SAF + 系统相机代拍）。
 */
class PhotoOcrPickerActivity : Activity() {
    companion object {
        const val MODE_GALLERY = 0
        const val MODE_CAMERA = 1
        private const val EXTRA_MODE = "photo_ocr_mode"
        private const val REQ_PICK = 4101
        private const val REQ_CAMERA = 4102
        private const val KEY_CAPTURE_URI = "photo_ocr_capture_uri"

        fun start(
            context: Context,
            mode: Int,
        ) {
            context.startActivity(
                Intent(context, PhotoOcrPickerActivity::class.java).apply {
                    putExtra(EXTRA_MODE, mode)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                },
            )
        }
    }

    private var captureUri: Uri? = null
    private var captureFile: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        captureUri = savedInstanceState?.getString(KEY_CAPTURE_URI)?.let { Uri.parse(it) }
        // 进程被回收后重建：系统会把结果送回 onActivityResult，不再重新起相机/相册。
        if (savedInstanceState != null) return
        when (intent.getIntExtra(EXTRA_MODE, MODE_GALLERY)) {
            MODE_CAMERA -> launchCamera()
            else -> launchGallery()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        captureUri?.let { outState.putString(KEY_CAPTURE_URI, it.toString()) }
    }

    private fun launchGallery() {
        val pick =
            Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(pick, REQ_PICK)
        } catch (t: Throwable) {
            toast(R.string.photo_ocr_pick_failed)
            finish()
        }
    }

    private fun launchCamera() {
        try {
            val dir = File(cacheDir, "photo_ocr").apply { mkdirs() }
            // 只留最近几张，防缓存无限增长
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(3)?.forEach { it.delete() }
            val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            captureFile = file
            captureUri = uri
            val shot =
                Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                    putExtra(MediaStore.EXTRA_OUTPUT, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
            @Suppress("DEPRECATION")
            startActivityForResult(shot, REQ_CAMERA)
        } catch (t: Throwable) {
            // 没有相机 App / 相机被禁用：退回选图，不卡死
            toast(R.string.photo_ocr_no_camera)
            launchGallery()
        }
    }

    private fun cachePicked(uri: Uri): Uri? =
        try {
            val dir = File(cacheDir, "photo_ocr").apply { mkdirs() }
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(3)?.forEach { it.delete() }
            val dst = File(dir, "picked_${System.currentTimeMillis()}.jpg")
            val copied =
                contentResolver.openInputStream(uri)?.use { input ->
                    dst.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
                    true
                } ?: false
            if (!copied || dst.length() <= 0L) {
                dst.delete()
                null
            } else {
                FileProvider.getUriForFile(this, "$packageName.fileprovider", dst)
            }
        } catch (t: Throwable) {
            null
        }

    @Deprecated("Activity 结果回调（minSdk 21，保持零额外依赖）")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) {
            captureFile?.delete()
            finish()
            return
        }
        // 相册（系统 Photo Picker）返回的 Uri 只授权给本 Activity：必须趁 Activity
        // 还活着把图片字节拷进 cacheDir（FileProvider Uri 给 IME 读），
        // 否则 Activity finish 后 IME 进程再 openInputStream 会 SecurityException
        //（2026-12-26 模拟器实测：picker_get_content 授权随中转页结束失效）。
        val pending =
            when (requestCode) {
                REQ_PICK -> data?.data?.let(::cachePicked)
                REQ_CAMERA -> captureUri
                else -> null
            }
        if (pending != null) {
            PhotoOcrBridge.setPending(pending)
        } else {
            captureFile?.delete()
            if (requestCode == REQ_PICK) toast(R.string.photo_ocr_read_failed)
        }
        finish()
    }

    private fun toast(res: Int) {
        Toast.makeText(this, res, Toast.LENGTH_SHORT).show()
    }
}
