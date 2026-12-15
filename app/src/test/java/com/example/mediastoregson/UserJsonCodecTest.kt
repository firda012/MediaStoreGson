package com.example.mediastoregson

import com.example.mediastoregson.data.User
import com.example.mediastoregson.data.UserJsonCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UserJsonCodecTest {

    @Test
    fun roundTrip_preservesUsers() {
        val users = listOf(
            User(id = "018f1a2b-9c4d-7e11-8abc-1234567890ab", name = "Andi", email = "andi@example.com"),
            User(id = "018f1a2b-9c4d-7e11-8abc-1234567890ac", name = "Budi", email = "budi@example.com")
        )

        val json = UserJsonCodec.toJson(users)
        val parsed = UserJsonCodec.fromJson(json)

        assertTrue(parsed.isSuccess)
        assertEquals(users, parsed.getOrThrow())
    }

    @Test
    fun fromJson_assignsUuidWhenIdMissingOrBlank() {
        val rawJson = """
            [
              {"name": "Andi", "email": "andi@example.com"},
              {"id": "", "name": "Budi", "email": "budi@example.com"},
              {"id": null, "name": "Cici", "email": "cici@example.com"}
            ]
        """.trimIndent()

        val result = UserJsonCodec.fromJson(rawJson)

        assertTrue(result.isSuccess)
        val list = result.getOrThrow()
        assertEquals(3, list.size)
        list.forEach { user ->
            assertTrue(user.id.isNotBlank())
        }
        assertEquals(3, list.map { it.id }.toSet().size)
    }

    @Test
    fun fromJson_stripsBomAndSupportsNamaFallback() {
        val rawJson = "\uFEFF" + """[{"id":"id-1","nama":"Dewi","email":"dewi@example.com"}]"""

        val result = UserJsonCodec.fromJson(rawJson)

        assertTrue(result.isSuccess)
        val list = result.getOrThrow()
        assertEquals(1, list.size)
        assertEquals("id-1", list[0].id)
        assertEquals("Dewi", list[0].name)
        assertEquals("dewi@example.com", list[0].email)
    }

    @Test
    fun fromJson_supportsSingleObjectAndWrapperObject() {
        val singleObj = """{"id":"id-1","name":"Eko","email":"eko@example.com"}"""
        val wrapperObj = """{"users":[{"id":"id-2","name":"Fajar","email":"fajar@example.com"}]}"""

        val singleResult = UserJsonCodec.fromJson(singleObj)
        val wrapperResult = UserJsonCodec.fromJson(wrapperObj)

        assertTrue(singleResult.isSuccess)
        assertEquals("Eko", singleResult.getOrThrow()[0].name)

        assertTrue(wrapperResult.isSuccess)
        assertEquals("Fajar", wrapperResult.getOrThrow()[0].name)
    }

    @Test
    fun fromJson_deduplicatesSameIdKeepingLatest() {
        val rawJson = """
            [
              {"id":"same-id","name":"Old","email":"old@example.com"},
              {"id":"same-id","name":"New","email":"new@example.com"}
            ]
        """.trimIndent()

        val result = UserJsonCodec.fromJson(rawJson)

        assertTrue(result.isSuccess)
        val list = result.getOrThrow()
        assertEquals(1, list.size)
        assertEquals("New", list[0].name)
        assertNotEquals("Old", list[0].name)
    }

    @Test
    fun fromJson_rejectsEmptyInvalidOrUnrelatedJson() {
        assertFalse(UserJsonCodec.fromJson(null).isSuccess)
        assertFalse(UserJsonCodec.fromJson("   ").isSuccess)
        assertFalse(UserJsonCodec.fromJson("null").isSuccess)
        assertFalse(UserJsonCodec.fromJson("{broken json").isSuccess)
        assertFalse(UserJsonCodec.fromJson("123").isSuccess)
        assertFalse(UserJsonCodec.fromJson("""[{"foo":"bar"}]""").isSuccess)
        assertFalse(UserJsonCodec.fromJson("""["not-an-object"]""").isSuccess)
    }

    @Test
    fun fromJson_emptyArrayReturnsEmptyList() {
        val result = UserJsonCodec.fromJson("[]")

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().isEmpty())
    }
}
