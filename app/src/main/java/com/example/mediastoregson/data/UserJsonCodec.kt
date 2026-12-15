package com.example.mediastoregson.data

import com.github.f4b6a3.uuid.UuidCreator
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser

/**
 * Handles JSON serialization and validated deserialization for [User] lists.
 */
object UserJsonCodec {

    private val gson = GsonBuilder()
        .setPrettyPrinting()
        .create()

    fun toJson(users: List<User>): String = gson.toJson(users)

    /**
     * Parses [rawJson] into a deduplicated list of [User] objects.
     * Supports a JSON array of user objects, a wrapper object containing a "users" array,
     * or a single user JSON object. Missing/blank IDs are assigned new UUIDs when
     * [generateMissingIds] is true.
     */
    fun fromJson(
        rawJson: String?,
        generateMissingIds: Boolean = true
    ): Result<MutableList<User>> {
        if (rawJson.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("File JSON kosong"))
        }

        val cleaned = rawJson.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) {
            return Result.failure(IllegalArgumentException("File JSON kosong"))
        }

        val root: JsonElement = try {
            JsonParser.parseString(cleaned)
        } catch (e: JsonParseException) {
            return Result.failure(
                IllegalArgumentException("Format JSON tidak valid: ${e.message ?: "syntax error"}")
            )
        } catch (e: Exception) {
            return Result.failure(
                IllegalArgumentException("Gagal membaca JSON: ${e.message ?: "error"}")
            )
        }

        if (root.isJsonNull) {
            return Result.failure(IllegalArgumentException("Isi JSON bernilai null"))
        }

        val jsonArray: JsonArray = when {
            root.isJsonArray -> root.asJsonArray
            root.isJsonObject -> {
                val obj = root.asJsonObject
                val nestedUsers = obj.get("users")
                if (nestedUsers != null && nestedUsers.isJsonArray) {
                    nestedUsers.asJsonArray
                } else {
                    JsonArray().apply { add(obj) }
                }
            }
            else -> {
                return Result.failure(
                    IllegalArgumentException("Format JSON harus berupa array data user")
                )
            }
        }

        val usersById = linkedMapOf<String, User>()
        for ((index, element) in jsonArray.withIndex()) {
            if (!element.isJsonObject) {
                return Result.failure(
                    IllegalArgumentException("Item ke-${index + 1} bukan objek user yang valid")
                )
            }

            val obj = element.asJsonObject
            val rawName = obj.stringOrNull("name") ?: obj.stringOrNull("nama")
            val rawEmail = obj.stringOrNull("email")

            val name = rawName?.trim().orEmpty()
            val email = rawEmail?.trim().orEmpty()

            if (name.isEmpty() && email.isEmpty()) {
                return Result.failure(
                    IllegalArgumentException("Item ke-${index + 1} tidak memiliki field name atau email")
                )
            }

            val rawId = obj.stringOrNull("id")?.trim()
            val resolvedId = when {
                !rawId.isNullOrEmpty() -> rawId
                generateMissingIds -> UuidCreator.getTimeOrdered().toString()
                else -> return Result.failure(
                    IllegalArgumentException("Item ke-${index + 1} tidak memiliki field id")
                )
            }

            usersById[resolvedId] = User(
                id = resolvedId,
                name = name,
                email = email
            )
        }

        return Result.success(usersById.values.toMutableList())
    }

    private fun JsonObject.stringOrNull(key: String): String? {
        val value = get(key) ?: return null
        if (value.isJsonNull || !value.isJsonPrimitive) return null
        return value.asString
    }
}
