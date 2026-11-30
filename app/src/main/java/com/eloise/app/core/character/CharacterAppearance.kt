package com.eloise.app.core.character

import kotlinx.serialization.Serializable

/** Legacy settings payload, retained so upgrades preserve unrelated voice/provider settings. */
@Serializable
data class CharacterAppearance(
    val name: String = "薄荷日常",
    val shirtColor: Long = 0xFF729C8E,
    val hairColor: Long = 0xFF583D34,
    val animated: Boolean = true,
)
