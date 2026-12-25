/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.ocr

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File

/**
 * 拍照识字接线回归锁（P2-6，2026-12-26）。
 *
 * 纯 JVM 静态断言：入口位置/菜单枚举、InputView 消费待处理图片并在键盘重弹时落到识字窗、
 * 透明中转页（相册/相机 + FileProvider）、Manifest 声明、识别引擎复用现有 PP-OCRv5 资产
 * （不新增模型/权限）、以及结果上屏交互。
 */
class PhotoOcrWiringTest :
    BehaviorSpec({
        val moduleRoot = File(".").absoluteFile
        fun source(rel: String): File = listOf(File(moduleRoot, rel), File(moduleRoot, "app/$rel")).first { it.isFile }

        Given("三点菜单入口") {
            val entrySrc = source("src/main/java/com/osfans/trime/ime/switches/SwitchOptionEntry.kt").readText()
            val windowSrc = source("src/main/java/com/osfans/trime/ime/switches/SwitchOptionWindow.kt").readText()

            Then("枚举包含 PhotoOcr") {
                entrySrc shouldContain "PhotoOcr,"
            }
            Then("拍照识字条目紧跟手写之后（26键/9键/手写 右侧）") {
                val hw = windowSrc.indexOf("SwitchOptionEntry.Static.Type.Handwriting,")
                val ocr = windowSrc.indexOf("SwitchOptionEntry.Static.Type.PhotoOcr,")
                val theme = windowSrc.indexOf("SwitchOptionEntry.Static.Type.ThemeList,")
                (hw >= 0 && ocr > hw && (theme < 0 || ocr < theme)) shouldBe true
            }
            Then("点击打开 PhotoOcrWindow") {
                windowSrc shouldContain "SwitchOptionEntry.Static.Type.PhotoOcr ->"
                windowSrc shouldContain "windowManager.attachWindow(PhotoOcrWindow(di))"
            }
        }

        Given("选图/拍照结果回到 IME") {
            val inputView = source("src/main/java/com/osfans/trime/ime/core/InputView.kt").readText()
            val picker = source("src/main/java/com/osfans/trime/ui/photo/PhotoOcrPickerActivity.kt").readText()
            val manifest = source("src/main/AndroidManifest.xml").readText()

            Then("InputView.startInput 消费待处理 Uri 并附着识字窗") {
                inputView shouldContain "val pendingPhoto = PhotoOcrBridge.consume()"
                inputView shouldContain "windowManager.attachWindow(PhotoOcrWindow(di, pendingPhoto))"
            }
            Then("中转页起系统相册 + 相机（FileProvider 授权）") {
                picker shouldContain "Intent.ACTION_GET_CONTENT"
                picker shouldContain "MediaStore.ACTION_IMAGE_CAPTURE"
                picker shouldContain "MediaStore.EXTRA_OUTPUT"
                picker shouldContain "\"\$packageName.fileprovider\""
            }
            Then("相册 Uri 先拷进 cacheDir 再交给 IME（Photo Picker 授权随中转页结束失效）") {
                picker shouldContain "private fun cachePicked(uri: Uri): Uri?"
                picker shouldContain "input.copyTo(out, 64 * 1024)"
                picker shouldContain "data?.data?.let(::cachePicked)"
                picker shouldContain "PhotoOcrBridge.setPending(pending)"
            }
            Then("中转页声明 Translucent 且不导出") {
                manifest shouldContain "PhotoOcrPickerActivity"
                manifest shouldContain "Theme.Translucent.NoTitleBar"
                manifest shouldContain "android.intent.action.GET_CONTENT"
                manifest shouldContain "android.media.action.IMAGE_CAPTURE"
            }
            Then("不新增相机/存储权限（SAF + 系统相机代拍）") {
                manifest.contains("android.permission.CAMERA") shouldBe false
                manifest.contains("READ_EXTERNAL_STORAGE") shouldBe false
                manifest.contains("WRITE_EXTERNAL_STORAGE") shouldBe false
            }
        }

        Given("离线识别引擎") {
            val recognizer = source("src/main/java/com/osfans/trime/data/ocr/PhotoOcrRecognizer.kt").readText()
            val preprocessor = source("src/main/java/com/osfans/trime/data/ocr/PhotoOcrPreprocessor.kt").readText()

            Then("复用现有 PP-OCRv5 手写资产（rec.nb + ocrv5.txt，不新增模型）") {
                (source("src/main/assets/hw/rec.nb").length() > 10_000_000) shouldBe true
                (source("src/main/assets/hw/ocrv5.txt").readLines().size > 1000) shouldBe true
                recognizer shouldContain "Predictor.materializeModel(ctx)"
            }
            Then("OCR 角色单独一个 Predictor 且不约束汉字（保留拉丁/数字/标点）") {
                recognizer shouldContain "p.chineseOnly = false"
                recognizer shouldNotContain "chineseOnly = true"
            }
            Then("渲染复用 RecInput 三通道归一化") {
                preprocessor shouldContain "RecInput(data, canvasW, canvasH)"
                preprocessor shouldContain "1f - 2f * inkness"
            }
            Then("引擎不可用/解码失败有显式错误码（x86 模拟器降级不崩）") {
                recognizer shouldContain "ERROR_ENGINE"
                recognizer shouldContain "ERROR_DECODE"
            }
        }

        Given("识字窗交互") {
            val window = source("src/main/java/com/osfans/trime/ime/photo/PhotoOcrWindow.kt").readText()

            Then("点行上屏 / 全部上屏（换行拼接）") {
                window shouldContain "setOnClickListener { service.commitText(line) }"
                window shouldContain "resultLines.joinToString(\"\\n\")"
            }
            Then("离屏/切窗守卫（不回写已销毁窗口 UI）") {
                window shouldContain "if (!windowManager.isAttached(this@PhotoOcrWindow)) return@launch"
            }
            Then("标题不随候选倍数放大（UI chrome，与手写窗同约定）") {
                window shouldContain "override val scaleTitle: Boolean = false"
            }
        }
    })
