package com.par9uet.jm.core.common

/**
 * 禁漫图片扰乱还原算法。图片被按行切块并上下翻转排列，需按相同分块数还原。
 * 分块数只取决于 aid、scrambleId 与文件名。算错即整页错版，且错误结果会写进缓存长期沿用。
 */

/** 该值之前的本子固定切成 10 块 */
const val SCRAMBLE_268850 = 268850

/** 2023-02-08 起启用新的取模基数 */
const val SCRAMBLE_421926 = 421926

/** 页面结构变动导致 scramble_id 解析失败时的兜底值 */
const val DEFAULT_SCRAMBLE_ID = 220980

/**
 * 计算图片的纵向分块数。
 *
 * @param aid photo 页面里的 `var aid`，即章节自身的 id；多章本子与本子 id 不同
 * @param scrambleId 服务端下发的 scramble_id，早于它的本子未做扰乱
 * @param pageStr 图片文件名，不含扩展名（如 "00001"）
 * @return 分块数；返回 0 表示该图无需还原
 */
fun calculateScrambleSeed(aid: Int, scrambleId: Int, pageStr: String): Int {
    if (aid < scrambleId) return 0
    if (aid < SCRAMBLE_268850) return 10

    val modulus = if (aid < SCRAMBLE_421926) 10 else 8
    // 公式用的是小写十六进制字符的码值，只需摘要最后四位。
    val lastNibble = md5Digest("$aid$pageStr").last().toInt() and 0x0f
    val lastHexChar = "0123456789abcdef"[lastNibble]
    return (lastHexChar.code % modulus) * 2 + 2
}
