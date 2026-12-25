package com.jokebear.pet

enum class PetState(
    val id: String,
    val label: String,
    val frameFiles: List<String>,
    val frameDurationsMs: List<Long>,
    val autoCycleEligible: Boolean = false,
    val showInMenu: Boolean = true,
    val badgeText: String? = null
) {
    IDLE(
        id = "idle",
        label = "待机",
        frameFiles = listOf("sprites/idle_0.png", "sprites/idle_1.png"),
        frameDurationsMs = listOf(2200L, 160L),
        autoCycleEligible = true
    ),
    TYPE(
        id = "type",
        label = "打字",
        frameFiles = listOf("sprites/type_0.png", "sprites/type_1.png"),
        frameDurationsMs = listOf(150L, 150L),
        autoCycleEligible = true
    ),
    SIP(
        id = "sip",
        label = "喝水",
        frameFiles = listOf("sprites/sip_0.png", "sprites/sip_1.png"),
        frameDurationsMs = listOf(700L, 550L),
        autoCycleEligible = true
    ),
    SNACK(
        id = "snack",
        label = "汉堡",
        frameFiles = listOf("sprites/snack_0.png", "sprites/snack_1.png"),
        frameDurationsMs = listOf(300L, 260L),
        autoCycleEligible = true
    ),
    REST(
        id = "rest",
        label = "休息",
        frameFiles = listOf("sprites/rest_0.png", "sprites/rest_1.png"),
        frameDurationsMs = listOf(1200L, 1200L),
        autoCycleEligible = true,
        badgeText = "zZ"
    ),
    SWEAT(
        id = "sweat",
        label = "冒汗",
        frameFiles = listOf("sprites/sweat_0.png", "sprites/sweat_1.png"),
        frameDurationsMs = listOf(115L, 115L),
        autoCycleEligible = false
    ),
    DRAG(
        id = "drag",
        label = "拎起",
        frameFiles = listOf("sprites/drag_0.png", "sprites/drag_1.png"),
        frameDurationsMs = listOf(260L, 260L),
        autoCycleEligible = false,
        showInMenu = false
    ),
    POKE(
        id = "poke",
        label = "害羞",
        frameFiles = listOf("sprites/poke_0.png", "sprites/poke_1.png"),
        frameDurationsMs = listOf(520L, 1680L),
        autoCycleEligible = false,
        showInMenu = false
    );

    fun durationForFrame(index: Int): Long =
        frameDurationsMs.getOrElse(index) { frameDurationsMs.firstOrNull() ?: 300L }

    companion object {
        fun fromId(id: String?): PetState? = entries.firstOrNull { it.id == id }
        val autoCycleStates: List<PetState> = entries.filter { it.autoCycleEligible }
        val menuStates: List<PetState> = entries.filter { it.showInMenu }
    }
}
