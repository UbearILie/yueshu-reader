package com.latiao.reader.data.tts

/**
 * 精选音色库 —— Edge 神经网络语音（中文优先）
 *
 * 中文音色实测不支持 mstts:express-as 情感标签，氛围一律通过
 * prosody 声学参数（语速 / 音调 / 音量）+ 分句节奏实现。
 */
object TtsVoices {

    /**
     * 氛围配方：prosody 相对参数
     * gapMs  = 段间额外留白（毫秒），用于制造停顿/呼吸感
     * maxLen = 该氛围下每句最大字数，越小停顿越密
     */
    data class Mood(
        val key: String, val label: String, val rate: String,
        val pitch: String, val volume: String, val desc: String,
        val gapMs: Long = 0L, val maxLen: Int = 180
    )

    val MOODS = linkedMapOf(
        "natural" to Mood("natural", "自然", "+0%", "+0Hz", "+0%",
            "原声呈现，最忠实于原文", 0L, 180),
        "intimate" to Mood("intimate", "耳边低语", "-12%", "-6Hz", "-8%",
            "放慢节奏、压低声调，像在近处轻声说话", 220L, 120),
        "asmr" to Mood("asmr", "贴耳低语", "-28%", "-12Hz", "-20%",
            "极慢极轻、贴近耳边，句间留白更长，适合放松与助眠", 900L, 60),
        "magnetic" to Mood("magnetic", "低沉磁性", "-10%", "-14Hz", "+0%",
            "沉稳浑厚、字句分明", 0L, 180),
        "tender" to Mood("tender", "温柔舒缓", "-8%", "-2Hz", "-3%",
            "温润舒缓，情绪饱满而不张扬", 0L, 180),
        "playful" to Mood("playful", "灵动轻快", "+6%", "+8Hz", "+2%",
            "轻快上扬，节奏明快", 0L, 180),
        "storytelling" to Mood("storytelling", "说书氛围", "-6%", "-4Hz", "+0%",
            "略慢的叙事节奏，适合小说与故事", 120L, 180)
    )

    data class Voice(val id: String, val name: String, val short: String,
                     val persona: String, val hook: String, val mood: String,
                     val audience: String, val tag: List<String>)

    /** 男声（按声线风格区分） */
    val MALE = listOf(
        Voice("yunjian", "云健", "zh-CN-YunjianNeural", "成熟磁性 · 浑厚男声",
            "低沉有力，声线厚实有质感", "magnetic", "all", listOf("成熟", "磁性")),
        Voice("yunxi", "云希", "zh-CN-YunxiNeural", "清朗少年 · 明亮男声",
            "清朗干净，少年感十足", "tender", "all", listOf("清朗", "少年")),
        Voice("yunyang", "云扬", "zh-CN-YunyangNeural", "沉稳播音 · 专业男声",
            "字正腔圆，播音级清晰度", "magnetic", "all", listOf("专业", "沉稳")),
        Voice("yunxia", "云夏", "zh-CN-YunxiaNeural", "清亮少年 · 轻快男声",
            "干净清透，明亮轻盈", "tender", "all", listOf("清亮", "轻快"))
    )

    /** 女声（按声线风格区分） */
    val FEMALE = listOf(
        Voice("xiaoxiao", "晓晓", "zh-CN-XiaoxiaoNeural", "温柔知性 · 暖声",
            "温暖柔和，听感自然亲切", "intimate", "all", listOf("温柔", "知性")),
        Voice("xiaoyi", "晓伊", "zh-CN-XiaoyiNeural", "灵动轻巧 · 少女感",
            "轻巧有灵气，节奏活泼", "playful", "all", listOf("灵动", "轻巧")),
        Voice("xiaobei", "晓北", "zh-CN-liaoning-XiaobeiNeural", "东北口音 · 爽朗",
            "东北口音的爽朗明亮，别样亲切", "storytelling", "all", listOf("东北", "爽朗")),
        Voice("xiaoni", "晓妮", "zh-CN-shaanxi-XiaoniNeural", "西北口音 · 清脆",
            "陕西官话的明亮清脆，独具风味", "natural", "all", listOf("西北", "清脆"))
    )

    val ALL = MALE + FEMALE

    fun byId(id: String): Voice = ALL.find { it.id == id } ?: ALL[0]
    fun mood(key: String?): Mood = MOODS[key] ?: MOODS.getValue("natural")
}
