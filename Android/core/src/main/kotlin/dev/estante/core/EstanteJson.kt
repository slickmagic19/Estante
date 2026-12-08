package dev.estante.core

import kotlinx.serialization.json.Json

/** One JSON configuration for every file Estante Android reads or writes. */
object EstanteJson {
    val instance: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
}
