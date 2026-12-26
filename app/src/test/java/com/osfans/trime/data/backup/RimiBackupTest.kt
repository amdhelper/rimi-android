/*
 * SPDX-FileCopyrightText: 2026 Rimi community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.backup

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File

class RimiBackupTest :
    BehaviorSpec({
        Given("备份 JSON 往返") {
            val backup =
                RimiBackup(
                    platform = "android",
                    appVersion = "0.1.30",
                    exportedAt = 1766700000000L,
                    settings =
                        RimiBackupSettings(
                            booleans = mapOf("sound_on_keypress" to true),
                            ints = mapOf("vibration_duration" to 40),
                            longs = mapOf("key_swipe_travel" to 60L),
                            floats = mapOf("custom_float" to 1.5f),
                            strings = mapOf("ui_mode" to "dark"),
                        ),
                    blockedCandidates = listOf("词一", "词二"),
                )

            When("编码后再解码") {
                Then("所有字段原样回来") {
                    val text = backup.encode()
                    val decoded = RimiBackup.decode(text)
                    decoded.format shouldBe RimiBackup.FORMAT
                    decoded.version shouldBe RimiBackup.VERSION
                    decoded.platform shouldBe "android"
                    decoded.appVersion shouldBe "0.1.30"
                    decoded.settings.booleans shouldBe mapOf("sound_on_keypress" to true)
                    decoded.settings.ints shouldBe mapOf("vibration_duration" to 40)
                    decoded.settings.longs shouldBe mapOf("key_swipe_travel" to 60L)
                    decoded.settings.strings shouldBe mapOf("ui_mode" to "dark")
                    decoded.blockedCandidates shouldBe listOf("词一", "词二")
                }
            }

            When("文件带未来新增字段") {
                Then("忽略未知键照常解析") {
                    val text = backup.encode().trimEnd().removeSuffix("}") + ",\n  \"future_field\": {\"x\": 1}\n}"
                    RimiBackup.decode(text).appVersion shouldBe "0.1.30"
                }
            }

            When("format 不对") {
                Then("拒绝并抛异常") {
                    val bad = backup.encode().replace("\"rimi-backup\"", "\"other-format\"")
                    shouldThrow<IllegalArgumentException> { RimiBackup.decode(bad) }
                }
            }

            When("version 高于当前支持") {
                Then("拒绝并抛异常") {
                    val bad = backup.encode().replace("\"version\": 1", "\"version\": 99")
                    shouldThrow<IllegalArgumentException> { RimiBackup.decode(bad) }
                }
            }
        }

        Given("凭证过滤") {
            Then("令牌/密钥/种子等 key 不进备份") {
                RimiBackup.isSensitiveKey("wumi_auth_token") shouldBe true
                RimiBackup.isSensitiveKey("api_key") shouldBe true
                RimiBackup.isSensitiveKey("ed25519_seed") shouldBe true
                RimiBackup.isSensitiveKey("user_password") shouldBe true
                RimiBackup.isSensitiveKey("profile_external_rime_tree_uri") shouldBe true
                RimiBackup.isSensitiveKey("vibration_duration") shouldBe false
                RimiBackup.isSensitiveKey("key_long_press_timeout") shouldBe false
            }

            Then("sanitized 丢弃凭证项、保留普通项") {
                val raw =
                    RimiBackupSettings(
                        booleans = mapOf("sound_on_keypress" to true),
                        strings = mapOf("auth_token" to "secret-value", "ui_mode" to "dark"),
                    ).sanitized()
                raw.strings shouldBe mapOf("ui_mode" to "dark")
                raw.booleans shouldBe mapOf("sound_on_keypress" to true)
            }
        }

        Given("冲突比对") {
            val local =
                RimiBackupSettings(
                    booleans = mapOf("a" to true, "same" to false),
                    ints = mapOf("n" to 1),
                )
            val incoming =
                RimiBackupSettings(
                    booleans = mapOf("a" to false, "same" to false, "new" to true),
                    longs = mapOf("n" to 1L), // 类型不同（本机 Int vs 备份 Long）也算冲突
                )
            val backup = RimiBackup(settings = incoming)

            When("与本机比对") {
                Then("分出冲突、新增、相同") {
                    val diff = backup.diffAgainst(local)
                    diff.conflicts.map { it.key }.toSet() shouldBe setOf("a", "n")
                    diff.additions shouldBe 1 // new
                    diff.unchanged shouldBe 1 // same
                    diff.hasChanges shouldBe true
                }
            }

            When("覆盖恢复") {
                Then("冲突项取备份值、本机独有项保留") {
                    val merged = backup.mergedWith(local, overwrite = true)
                    merged.booleans["a"] shouldBe false
                    merged.booleans["new"] shouldBe true
                    merged.booleans["same"] shouldBe false
                }
            }

            When("只补缺") {
                Then("冲突项保持本机值，只补本机没有的项") {
                    val merged = backup.mergedWith(local, overwrite = false)
                    merged.booleans["a"] shouldBe true
                    merged.booleans["new"] shouldBe true
                    merged.booleans.containsKey("same") shouldBe true
                }
            }
        }

        Given("接线与离线包静态锁") {
            val moduleRoot = File(".").absoluteFile
            fun source(rel: String): File = listOf(File(moduleRoot, rel), File(moduleRoot, "app/$rel")).first { it.isFile }
            val fragmentSrc =
                source("src/main/java/com/osfans/trime/ui/main/settings/AdvancedSettingsFragment.kt").readText()
            val manifestSrc = source("src/offline/AndroidManifest.xml").readText()
            val gradleSrc = source("build.gradle.kts").readText()

            Then("设置页有备份/恢复入口，冲突由用户确认后才写回") {
                fragmentSrc shouldContain "R.string.backup_export_title"
                fragmentSrc shouldContain "R.string.backup_import_title"
                fragmentSrc shouldContain "RimiBackup.decode(text)"
                fragmentSrc shouldContain "backup.diffAgainst(RimiBackupStore.currentSettings(ctx))"
                fragmentSrc shouldContain "R.string.backup_import_overwrite"
                fragmentSrc shouldContain "R.string.backup_import_add_only"
                fragmentSrc shouldContain "RimiBackupStore.apply("
            }

            Then("离线包变体移除联网权限") {
                manifestSrc shouldContain "android.permission.INTERNET\" tools:node=\"remove\""
                manifestSrc shouldContain "android.permission.ACCESS_NETWORK_STATE\" tools:node=\"remove\""
                gradleSrc shouldContain "create(\"offline\")"
                gradleSrc shouldContain "@string/app_name_offline"
            }

            Then("备份导出不携带 RimiCloud 的 token/seed 偏好") {
                val storeSrc = source("src/main/java/com/osfans/trime/data/backup/RimiBackupStore.kt").readText()
                storeSrc shouldNotContain "PREFS_NAME"
                storeSrc shouldContain "PreferenceManager.getDefaultSharedPreferences"
            }
        }
    })
