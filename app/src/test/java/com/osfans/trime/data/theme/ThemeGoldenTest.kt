/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.theme

import com.osfans.trime.data.theme.model.KeyActionToken
import com.osfans.trime.data.theme.model.TextKeyboard
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.maps.shouldContainKey
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

/**
 * Golden tests for the shipped themes: parse + decode, key fields compared against the
 * source files value by value.
 *
 * - tongwenfeng.trime.yaml: no librime DSL; decodes as-is, covering anchors/aliases
 *   (style values via `*hgap`/`*jpgd4`/...) and flow mappings (`preset_keys`/`keys`).
 * - trime.yaml: two `__include` entries (librime DSL), expanded by [ThemeDslExpander] before
 *   decoding: `letter` inherits /preset_keyboards/default, `scj6` is a copy of cangjie5.
 */
class ThemeGoldenTest :
    BehaviorSpec({
        Given("the built-in tongwenfeng.trime.yaml") {
            val theme = ThemeTestSupport.decodeBuiltinTheme("tongwenfeng.trime.yaml")

            When("the whole file is decoded") {
                Then("theme header and style scalars are preserved") {
                    theme.name shouldBe "标准"
                    val style = theme.style
                    style.autoCaps shouldBe false
                    style.candidateTextSize shouldBe 18f
                    style.keyTextSize shouldBe 24f
                    style.keyWidth shouldBe 10f
                    style.keyboardHeight shouldBe 250
                    style.keyboardHeightLand shouldBe 200
                }

                Then("style values referenced through anchors/aliases resolve to the anchored values") {
                    // File defines height: {4: &jpgd4 48}, 6: &hgap 4, 7: &sgap 12, 1: &round1 6;
                    // style references them via *jpgd4 / *hgap / *sgap / *round1.
                    val style = theme.style
                    style.keyHeight shouldBe 48
                    style.horizontalGap shouldBe 4
                    style.verticalGap shouldBe 12
                    style.roundCorner shouldBe 6f
                }

                Then("enter labels are decoded") {
                    val enterLabel = theme.style.enterLabels
                    enterLabel.go shouldBe "前往"
                    enterLabel.done shouldBe "完成"
                    enterLabel.default shouldBe "Enter"
                }

                Then("all 50 preset keyboards are decoded") {
                    theme.presetKeyboards.size shouldBe 50
                    theme.presetKeyboards shouldContainKey "default"
                    theme.presetKeyboards shouldContainKey "letter"
                    theme.presetKeyboards shouldContainKey "number"
                    theme.presetKeyboards shouldContainKey "bqrw1"
                }

                Then("every preset keyboard decodes at least one key") {
                    theme.presetKeyboards.filterValues { it.keys.isEmpty() }.keys shouldBe emptySet()
                }

                Then("the default keyboard decodes keys incl. inline flow mappings and per-key colors") {
                    val keyboard = theme.presetKeyboards.getValue("default")
                    keyboard.name shouldBe "26键默认布局"
                    keyboard.author shouldBe "暖暖"
                    keyboard.width shouldBe 10f
                    keyboard.asciiMode shouldBe 0
                    keyboard.keys.size shouldBe 37
                    val firstKey = keyboard.keys.first()
                    firstKey.click shouldBe KeyActionToken.Plain("q")
                    firstKey.longClick shouldBe KeyActionToken.Plain("1")
                    firstKey.keyBackColor shouldBe "bh1"
                    firstKey.keyTextColor shouldBe "th1"
                }

                Then("all 46 color schemes are decoded, with the default scheme intact") {
                    theme.presetColorSchemes.size shouldBe 46
                    val defaultScheme = theme.presetColorSchemes.entries.first { it.key == "default" }
                    defaultScheme.value["name"] shouldBe "标准配色！"
                    defaultScheme.value["dark_scheme"] shouldBe "steam"
                }

                Then("fallback colors override table is decoded") {
                    theme.fallbackColors shouldBe mapOf("candidate_text_color" to "text_color")
                }

                Then("preset keys with inline maps are decoded") {
                    theme.presetKeys shouldContainKey "BRIGHTNESS_DOWN"
                    val brightnessDown = theme.presetKeys.getValue("BRIGHTNESS_DOWN")
                    brightnessDown.label shouldBe "亮度-"
                    brightnessDown.send shouldBe "BRIGHTNESS_DOWN"
                }
            }
        }

        Given("the built-in trime.yaml (with its two __include entries expanded)") {
            val theme = ThemeTestSupport.decodeBuiltinTheme("trime.yaml")

            When("the whole file is decoded") {
                Then("theme header and style scalars are preserved") {
                    theme.name shouldBe "預設"
                    val style = theme.style
                    style.candidateTextSize shouldBe 22f
                    style.keyHeight shouldBe 44
                    // 2026-11-04 爸爸反馈「键位区隔不明显 → 1dp 加大到 4dp + 1dp 描边」
                    style.horizontalGap shouldBe 4
                    style.verticalGap shouldBe 4
                    style.keyBorder shouldBe 1
                }

                Then("color schemes and preset keys are decoded") {
                    theme.presetColorSchemes.size shouldBe 37
                    // 124 = 109 + 15 个九宫格主键/标点 preset
                    // （T9_2..T9_9 + T9_SLASH + T9_EXCLAM/QUOTE/PAREN + T9_COMMA/PERIOD/QUESTION；
                    //   2026-11-09 爸爸令：原 T9_1 改斜杠键，T9_0 拆成引号/括号两键）
                    theme.presetKeys.size shouldBe 124
                    val brightnessDown = theme.presetKeys.getValue("BRIGHTNESS_DOWN")
                    brightnessDown.label shouldBe "亮度-"
                    brightnessDown.send shouldBe "BRIGHTNESS_DOWN"
                }

                Then("all 21 plain keyboards are decoded with their keys") {
                    theme.presetKeyboards.size shouldBe 21
                    theme.presetKeyboards shouldContainKey "default"
                    theme.presetKeyboards shouldContainKey "qwerty0"
                    theme.presetKeyboards shouldContainKey "en"
                    theme.presetKeyboards shouldContainKey "rimi_en"
                    theme.presetKeyboards shouldContainKey "cangjie5"
                    theme.presetKeyboards shouldContainKey "array30"

                    val default = theme.presetKeyboards.getValue("default")
                    default.name shouldBe "預設40鍵"
                    default.width shouldBe 10f
                    default.height shouldBe 44f
                    default.lock shouldBe true
                    default.asciiMode shouldBe 0
                    default.keys.size shouldBe 47
                    default.keys.first().click shouldBe
                        KeyActionToken.Plain("1")
                    default.keys.first().longClick shouldBe
                        KeyActionToken.Plain("!")

                    val qwerty0 = theme.presetKeyboards.getValue("qwerty0")
                    qwerty0.labelTransform shouldBe TextKeyboard.LabelTransform.UPPERCASE
                }

                Then("the __include 'letter' keyboard inherits the default keyboard and overrides its own keys") {
                    val letter = theme.presetKeyboards.getValue("letter")
                    val default = theme.presetKeyboards.getValue("default")
                    letter.asciiMode shouldBe 1
                    letter.resetAsciiMode shouldBe true
                    letter.lock shouldBe false
                    letter.name shouldBe default.name
                    letter.width shouldBe default.width
                    letter.height shouldBe default.height
                    letter.keys.size shouldBe default.keys.size
                    letter.keys.first().click shouldBe default.keys.first().click
                }

                Then("the pure __include 'scj6' keyboard equals cangjie5") {
                    theme.presetKeyboards.getValue("scj6") shouldBe
                        theme.presetKeyboards.getValue("cangjie5")
                }

                Then("九宫格声明 ascii_keyboard: en，且 en 是 26 键 qwerty 的西文版") {
                    // 2026-12-13 爸爸实测：只翻 ascii_mode 时九宫格西文态只剩数字键，
                    // 必须整台换成英文键盘。en 必须与 qwerty 同键位（肌肉记忆一致）且强制西文。
                    val t9 = theme.presetKeyboards.getValue("t9")
                    t9.asciiKeyboard shouldBe "en"
                    val en = theme.presetKeyboards.getValue("en")
                    val qwerty = theme.presetKeyboards.getValue("qwerty")
                    en.asciiMode shouldBe 1
                    en.resetAsciiMode shouldBe true
                    en.keys.size shouldBe qwerty.keys.size
                    en.keys.first().click shouldBe qwerty.keys.first().click
                    en.asciiKeyboard shouldBe ""
                }
            }
        }
    })
