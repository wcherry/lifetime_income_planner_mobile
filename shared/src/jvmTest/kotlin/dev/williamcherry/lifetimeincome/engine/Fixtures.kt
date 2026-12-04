package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/** The golden fixtures the Swift tests use (Tests/PlannerEngineTests/Fixtures), read in place. */
object Fixtures {
    val root = File(System.getProperty("fixtures.dir") ?: error("fixtures.dir not set"))

    fun text(relativePath: String): String = File(root, relativePath).readText()

    fun names(dir: String): List<String> =
        File(root, dir).listFiles { f -> f.name.endsWith(".json") }!!.map { it.name.removeSuffix(".json") }.sorted()

    /** The Rust app's JSON: snake_case keys, nulls as missing. */
    @OptIn(ExperimentalSerializationApi::class)
    val snake = Json {
        namingStrategy = JsonNamingStrategy.SnakeCase
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    fun tree(text: String): JsonElement = Json.parseToJsonElement(text)

    fun <T> tree(serializer: KSerializer<T>, value: T): JsonElement = snake.encodeToJsonElement(serializer, value)
}

/** Records every difference between two JSON trees. A missing key equals null. */
class JsonDiff(private val tolerance: Double = 0.0) {
    val mismatches = mutableListOf<String>()

    fun compare(expected: JsonElement?, actual: JsonElement?, path: String = "$") {
        val e = expected ?: JsonNull
        val a = actual ?: JsonNull
        when {
            e is JsonObject && a is JsonObject ->
                for (key in (e.keys + a.keys).sorted()) compare(e[key], a[key], "$path.$key")
            e is JsonArray && a is JsonArray -> {
                if (e.size != a.size) mismatches += "$path: expected ${e.size} elements, got ${a.size}"
                for (i in 0 until minOf(e.size, a.size)) compare(e[i], a[i], "$path[$i]")
            }
            e is JsonPrimitive && a is JsonPrimitive && !e.isString && !a.isString &&
                e.doubleOrNull != null && a.doubleOrNull != null && e !is JsonNull && a !is JsonNull &&
                e.content != "true" && e.content != "false" -> {
                val x = e.doubleOrNull!!
                val y = a.doubleOrNull!!
                val equal = if (tolerance > 0) abs(x - y) <= tolerance * max(abs(x), 1.0) else x == y
                if (!equal) mismatches += "$path: expected $x, got $y"
            }
            e is JsonPrimitive && a is JsonPrimitive -> {
                if (e.isString != a.isString || e.content != a.content) mismatches += "$path: expected $e, got $a"
            }
            else -> mismatches += "$path: expected $e, got $a"
        }
    }

    val summary: String
        get() = mismatches.take(15).joinToString("\n") + if (mismatches.size > 15) "\n… ${mismatches.size - 15} more" else ""

    fun assertNone(label: String) {
        check(mismatches.isEmpty()) { "$label: ${mismatches.size} mismatches\n$summary" }
    }
}
