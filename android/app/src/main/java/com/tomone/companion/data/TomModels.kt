package com.tomone.companion.data

import androidx.compose.ui.graphics.Color
import org.json.JSONObject

data class TomStatus(
    val online: Boolean = false,
    val fw: String = "",
    val ip: String = "",
    val mac: String = "",
    val deviceState: Int = 0,
    val sonixLink: Boolean = false,
    val wakeRunning: Boolean = false,
    val wakeWords: String = "",
    val wakeSens: Int = 60,
    val wakeThr: Double = 0.57,
    val micFlush: Long = 0,
    val lcdLive: Boolean = false,
    val castActive: Boolean = false,
    val repeater: Boolean = false,
    val idleFace: Boolean = false,
    val singFx: Boolean = false,
    val singArmed: Boolean = false,
    val weather: String = "",
    val uploadBusy: Boolean = false,
    val spkUnderrun: Long = 0,
    val ttsUnderrun: Long = 0,
    val batPct: Int = -1,
    val batV: Double = 0.0,
    val charging: Boolean = false,
    val autoOffMin: Int = 30,
    val lipSync: Boolean = true,
    val sexyEyes: Boolean = true,
    val freePsramKb: Long = 0,
    val dramFreeKb: Long = 0,
    val dramMinKb: Long = 0,
    val dramBlkKb: Long = 0,
    val summary: String = "",
    // Parsed from summary: bri=100% vol=80% fx=0 mode=1 | pet=H80/M85/Lv1 muyu=0 timer=0s(none)
    val bri: Int = 100,
    val vol: Int = 80,
    val fx: Int = 0,
    val eyeMode: Int = 1,
    val petHunger: Int = 80,
    val petMood: Int = 85,
    val petLevel: Int = 1,
    val muyuCount: Int = 0,
    val timerSec: Int = 0,
    val timerMode: String = "none",
) {
    val deviceStateName: String
        get() = when (deviceState) {
            0 -> "未知"
            1 -> "启动中"
            2 -> "配网中"
            3 -> "待机就绪"
            4 -> "连接中"
            5 -> "聆听中"
            6 -> "说话中"
            7 -> "通知中"
            8 -> "升级中"
            9 -> "激活中"
            10 -> "音频测试中"
            11 -> "设备故障"
            else -> "状态 $deviceState"
        }

    val eyeModeName: String
        get() = when (eyeMode) {
            0 -> "手动动作"
            1 -> if (sexyEyes) "魅惑默认眼" else "原厂自然眼"
            2 -> "卖萌待机"
            3 -> "搞怪待机"
            4 -> "困倦待机"
            5 -> "戏精待机"
            7 -> "EST666"
            8 -> "自定义皮肤"
            9 -> "DJ 蹦迪"
            10 -> "专属 MV"
            else -> "模式 $eyeMode"
        }

    companion object {
        fun fromJson(raw: String, fallbackIp: String = ""): TomStatus {
            val j = JSONObject(raw)
            val sum = j.optString("summary", "")
            val bri = Regex("bri=(\\d+)%").find(sum)?.groupValues?.get(1)?.toIntOrNull() ?: 100
            val vol = Regex("vol=(\\d+)%").find(sum)?.groupValues?.get(1)?.toIntOrNull() ?: 80
            val fx = Regex("fx=(\\d+)").find(sum)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val mode = Regex("mode=(\\d+)").find(sum)?.groupValues?.get(1)?.toIntOrNull() ?: 1
            val petM = Regex("pet=H(\\d+)/M(\\d+)/Lv(\\d+)").find(sum)
            val muyu = Regex("muyu=(\\d+)").find(sum)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val timM = Regex("timer=(\\d+)s\\(([^)]*)\\)").find(sum)
            return TomStatus(
                online = true,
                fw = j.optString("fw", "TomOne"),
                ip = j.optString("ip", fallbackIp).ifBlank { fallbackIp },
                mac = j.optString("mac", "").trim().uppercase(),
                deviceState = j.optInt("device_state", 3),
                sonixLink = j.optInt("sonix_link", 0) != 0,
                wakeRunning = j.optBoolean("wake_running", false),
                wakeWords = j.optString("wake_words", ""),
                wakeSens = j.optInt("wake_sens", 60),
                wakeThr = j.optDouble("wake_thr", 0.57),
                micFlush = j.optLong("mic_flush", 0L),
                lcdLive = j.optBoolean("lcd_live", false),
                castActive = j.optBoolean("cast_active", false),
                repeater = j.optInt("repeater", 0) != 0,
                idleFace = j.optInt("idle_face", 0) != 0,
                singFx = j.optInt("sing_fx", 0) != 0,
                singArmed = j.optInt("sing_armed", 0) != 0,
                weather = j.optString("wx", ""),
                uploadBusy = j.optInt("upload_busy", 0) != 0,
                spkUnderrun = j.optLong("spk_underrun", 0L),
                ttsUnderrun = j.optLong("tts_ur", 0L),
                batPct = j.optInt("bat_pct", -1),
                batV = j.optDouble("bat_v", 0.0),
                charging = j.optInt("charging", 0) != 0,
                autoOffMin = j.optInt("auto_off_m", 30),
                lipSync = j.optBoolean("lip_sync", true),
                sexyEyes = j.optBoolean("sexy_eyes", true),
                freePsramKb = j.optLong("free_psram", 0L) / 1024L,
                dramFreeKb = j.optLong("dram_free", 0L) / 1024L,
                dramMinKb = j.optLong("dram_min", 0L) / 1024L,
                dramBlkKb = j.optLong("dram_blk", 0L) / 1024L,
                summary = sum,
                bri = bri,
                vol = vol,
                fx = fx,
                eyeMode = mode,
                petHunger = petM?.groupValues?.get(1)?.toIntOrNull() ?: 80,
                petMood = petM?.groupValues?.get(2)?.toIntOrNull() ?: 85,
                petLevel = petM?.groupValues?.get(3)?.toIntOrNull() ?: 1,
                muyuCount = muyu,
                timerSec = timM?.groupValues?.get(1)?.toIntOrNull() ?: 0,
                timerMode = timM?.groupValues?.get(2) ?: "none",
            )
        }
    }
}

data class DiscoveredDevice(
    val ip: String,
    val fw: String,
    val batPct: Int,
)

data class ControlItem(
    val label: String,
    val subtitle: String,
    val cmd: String,
    val accent: Color,
    val emoji: String = "",
)

enum class CastMode(val label: String, val desc: String) {
    MIRROR("双眼同步", "左右眼同画面居中裁切，适合竖屏/人像"),
    WIDE("横跨双眼", "2:1 宽屏横跨鼻梁铺满双眼，适合大片/动画"),
}

enum class AppTab(val label: String) {
    EYES("眼神"),
    CINEMA("影院"),
    PLAY("整活"),
    DESK("桌搭"),
    SETTINGS("设置"),
}

object TomCatalog {
    val realisticEyes = listOf(
        ControlItem("翡翠绿猫眼", "3D 球面写实", "SKIN:REAL_CAT_GREEN", Color(0xFF2CE68B), "💚"),
        ControlItem("琥珀金猫眼", "3D 野性金瞳", "SKIN:REAL_CAT_AMBER", Color(0xFFFFB830), "🧡"),
        ControlItem("蓝金异瞳", "冰蓝 + 琥珀", "SKIN:REAL_CAT_ODD", Color(0xFF38D9FF), "💎"),
        ControlItem("皮克斯萌猫", "水润大眼萌", "SKIN:PIXAR_CAT", Color(0xFF5CF2C2), "✨"),
        ControlItem("熔岩火龙", "炙热竖瞳", "SKIN:DRAGON_FIRE", Color(0xFFFF5E3A), "🐉"),
        ControlItem("毒蛇翡翠", "冷峻碧绿", "SKIN:SNAKE_JADE", Color(0xFF8CFF3D), "🐍"),
        ControlItem("写实榛眼", "温润榛色", "SKIN:HUMAN_HAZEL", Color(0xFFD99B52), "🤎"),
        ControlItem("写实碧蓝", "深海蓝眸", "SKIN:HUMAN_BLUE", Color(0xFF4AA8FF), "💙"),
        ControlItem("赛博光圈", "8叶机械义眼", "SKIN:CYBER_IRIS", Color(0xFFFF3860), "🤖"),
    )

    val fxAndSigns = listOf(
        ControlItem("写轮眼", "三勾玉旋转", "SKIN:SHARINGAN", Color(0xFFFF2E4C), "🔴"),
        ControlItem("代码雨", "黑客帝国", "SKIN:MATRIX", Color(0xFF00E676), "💻"),
        ControlItem("星云银河", "深空旋涡", "SKIN:GALAXY", Color(0xFF9C6BFF), "🌌"),
        ControlItem("暴富金币", "财源滚滚", "SKIN:GOLD_COIN", Color(0xFFFFD54F), "🪙"),
        ControlItem("烈焰眼", "炽热火焰", "SKIN:FIRE_EYE", Color(0xFFFF6D00), "🔥"),
        ControlItem("霓虹蹦迪眼", "律动闪耀", "SKIN:DISCO_EYE", Color(0xFFFF40C8), "🪩"),
        ControlItem("赛博爱心", "心跳粉紫", "SKIN:CYBER_LOVE", Color(0xFFFF5C9E), "💖"),
        ControlItem("霓虹猫", "赛博线条", "SKIN:NEON_CAT", Color(0xFF00E5FF), "🐱"),
        ControlItem("EST666", "炫彩灯牌", "SKIN:EST666", Color(0xFF7C4DFF), "⚡"),
        ControlItem("专注勿扰", "工作灯牌", "SKIN:STATUS_FOCUS", Color(0xFF40C4FF), "🎯"),
        ControlItem("摸鱼中", "职场灯牌", "SKIN:STATUS_FISH", Color(0xFF69F0AE), "🐟"),
        ControlItem("恭喜发财", "喜庆灯牌", "SKIN:STATUS_RICH", Color(0xFFFF5252), "🧧"),
    )

    val idleMoods = listOf(
        ControlItem("自然活物", "恢复当前默认眼", "SKIN:STOP", Color(0xFF00E5FF), "🌟"),
        ControlItem("卖萌待机", "水汪汪撒娇", "MODE:2", Color(0xFFFF79B0), "🥺"),
        ControlItem("搞怪待机", "斗鸡眼鬼脸", "MODE:3", Color(0xFFFFD740), "😜"),
        ControlItem("困倦待机", "半眯低亮", "MODE:4", Color(0xFF9FA8DA), "😴"),
        ControlItem("戏精待机", "表情加摇耳", "MODE:5", Color(0xFFEA80FC), "🎭"),
    )

    val snacks = listOf(
        ControlItem("魔鬼辣椒", "喷火脑洞彩蛋", "FEED:peppers", Color(0xFFFF3D00), "🌶️"),
        ControlItem("芝士披萨", "开心嚼嚼", "FEED:pizza", Color(0xFFFFAB40), "🍕"),
        ControlItem("甜甜圈", "眨眼满足", "FEED:donuts", Color(0xFFFF80AB), "🍩"),
        ControlItem("大牛排", "大口干饭", "FEED:steak", Color(0xFFE57373), "🥩"),
        ControlItem("墨西哥卷", "香脆塔可", "FEED:tacos", Color(0xFFFFCA28), "🌮"),
        ControlItem("薯片", "咔嚓爆笑", "FEED:chips", Color(0xFFFFD54F), "🍟"),
        ControlItem("冰汽水", "冒泡惊喜", "FEED:soda", Color(0xFF40C4FF), "🥤"),
        ControlItem("意大利面", "水汪汪眼", "FEED:spaghetti", Color(0xFFFFB74D), "🍝"),
        ControlItem("拉丝芝士", "摇晃享受", "FEED:cheese", Color(0xFFFFEE58), "🧀"),
        ControlItem("酸奶", "乖巧撒娇", "FEED:yogurt", Color(0xFFCE93D8), "🥛"),
        ControlItem("小黄瓜", "嫌弃眯眼", "FEED:cucumbers", Color(0xFF69F0AE), "🥒"),
        ControlItem("随机投喂", "盲盒零食", "FEED:random", Color(0xFF00E5FF), "🎁"),
    )

    val dramas = listOf(
        ControlItem("装死", "倒地不动直至唤醒", "ACT:play_dead", Color(0xFF90A4AE), "💀"),
        ControlItem("害羞", "低头躲闪", "ACT:shy", Color(0xFFFF80AB), "😳"),
        ControlItem("生气炸毛", "凶巴巴眯眼", "ACT:rage", Color(0xFFFF5252), "💢"),
        ControlItem("侦探审讯", "左右狐疑扫视", "ACT:detective", Color(0xFFFFD740), "🕵️"),
        ControlItem("狂欢庆祝", "欢呼摇耳", "ACT:celebrate", Color(0xFF69F0AE), "🎉"),
        ControlItem("求抱抱", "奶猫撒娇", "ACT:hug", Color(0xFFF48FB1), "🤗"),
        ControlItem("吓一跳", "惊恐大眼", "ACT:scared", Color(0xFF80D8FF), "😱"),
        ControlItem("傲娇白眼", "经典翻白眼", "COMBO:sassy", Color(0xFFEA80FC), "🙄"),
        ControlItem("脑洞爆炸", "震撼冲击", "COMBO:mindblown", Color(0xFFFF6E40), "🤯"),
        ControlItem("爆笑", "哈哈大笑", "COMBO:laugh", Color(0xFFFFD54F), "😂"),
        ControlItem("眩晕转圈", "眼冒金星", "COMBO:dizzy", Color(0xFFB388FF), "😵"),
        ControlItem("全套展示", "招牌动作秀", "COMBO:show", Color(0xFF00E5FF), "🌟"),
    )
}
