package com.eloise.app.core.serialization

import java.security.MessageDigest
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json

object EloiseJson {
    /**
     * Unified Json instance across storage, backup, and provider payloads.
     * Uses "_type" as polymorphic discriminator so domain/API fields named "type"
     * never collide with Kotlinx Serialization class discriminators.
     */
    @OptIn(ExperimentalSerializationApi::class)
    val instance: Json = Json {
        classDiscriminator = "_type"
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = false
    }

    @OptIn(ExperimentalSerializationApi::class)
    val pretty: Json = Json(from = instance) {
        prettyPrint = true
    }
}

object Hashing {
    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(digest.size * 2) {
            for (b in digest) {
                append(((b.toInt() ushr 4) and 0xF).toString(16))
                append((b.toInt() and 0xF).toString(16))
            }
        }
    }

    fun sha256Hex(text: String): String = sha256Hex(text.encodeToByteArray())
}
