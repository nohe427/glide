package com.bumptech.glide.samples.kmpflickr.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PhotoJsonStringParserTest {
    private val parser = PhotoJsonStringParser()

    @Test
    fun parseJsonFlickrApiWrapperParsesPhotosWithNumericAndStringFarm() {
        val response =
            """
            jsonFlickrApi({
              "photos": {
                "page": 1,
                "pages": 1,
                "perpage": 300,
                "total": 2,
                "photo": [
                  {
                    "id": "5001001",
                    "owner": "glide-aviation",
                    "secret": "a1b2c3",
                    "server": "65535",
                    "farm": 66,
                    "title": "Airplane Over Pacific Coast"
                  },
                  {
                    "id": 5001002,
                    "owner": "glide-aviation",
                    "secret": "d4e5f6",
                    "server": 65534,
                    "farm": "0",
                    "title": "Vintage Biplane"
                  }
                ]
              },
              "stat": "ok"
            })
            """
                .trimIndent()

        val photos = parser.parse(response)
        assertEquals(2, photos.size)
        assertEquals(
            FlickrPhoto(
                id = "5001001",
                owner = "glide-aviation",
                title = "Airplane Over Pacific Coast",
                server = "65535",
                farm = "66",
                secret = "a1b2c3",
            ),
            photos[0],
        )
        assertEquals(
            FlickrPhoto(
                id = "5001002",
                owner = "glide-aviation",
                title = "Vintage Biplane",
                server = "65534",
                farm = "0",
                secret = "d4e5f6",
            ),
            photos[1],
        )
    }

    @Test
    fun parseJsonFlickrApiWrapperWithTrailingSemicolonParsesCleanly() {
        val response =
            """
            jsonFlickrApi({"photos":{"photo":[{"id":"1","owner":"o","secret":"s","server":"2","farm":5,"title":"T"}]},"stat":"ok"});
            """
                .trimIndent()

        val photos = parser.parse(response)
        assertEquals(1, photos.size)
        assertEquals("1", photos.single().id)
        assertEquals("5", photos.single().farm)
    }

    @Test
    fun parseRawJsonWithoutWrapperParsesCleanly() {
        val response =
            """
            {
              "photos": {
                "page": 1,
                "photo": [
                  {
                    "id": "9001",
                    "owner": "raw-owner",
                    "secret": "sec9",
                    "server": "42",
                    "farm": 7,
                    "title": "Raw JSON Photo"
                  }
                ]
              },
              "stat": "ok"
            }
            """
                .trimIndent()

        val photos = parser.parse(response)
        assertEquals(
            listOf(
                FlickrPhoto(
                    id = "9001",
                    owner = "raw-owner",
                    title = "Raw JSON Photo",
                    server = "42",
                    farm = "7",
                    secret = "sec9",
                )
            ),
            photos,
        )
    }

    @Test
    fun parseHandlesEscapedAndOptionalOrNullTitles() {
        val response =
            """
            {
              "photos": {
                "photo": [
                  {
                    "id": "101",
                    "owner": "u1",
                    "secret": "s1",
                    "server": "10",
                    "farm": 1,
                    "title": "Line1\n\"Quoted\" \\ Slash\tCaf\u00e9"
                  },
                  {
                    "id": "102",
                    "owner": "u2",
                    "secret": "s2",
                    "server": "11",
                    "farm": "2"
                  },
                  {
                    "id": "103",
                    "owner": "u3",
                    "secret": "s3",
                    "server": "12",
                    "farm": "3",
                    "title": null
                  }
                ]
              },
              "stat": "ok"
            }
            """
                .trimIndent()

        val photos = parser.parse(response)
        assertEquals(EXPECTED_THREE_PHOTOS, photos.size)
        assertEquals("""Line1${'\n'}"Quoted" \ Slash${'\t'}Café""", photos[0].title)
        assertEquals("", photos[1].title)
        assertEquals("", photos[2].title)
    }

    @Test
    fun parseStatFailThrowsFlickrApiExceptionWithCodeAndMessage() {
        val response =
            """jsonFlickrApi({"stat":"fail","code":100,"message":"Invalid API Key (Key has expired)"})"""

        val error = assertFailsWith<FlickrApiException> { parser.parse(response) }
        assertEquals(EXPECTED_API_ERROR_CODE, error.apiErrorCode)
        assertEquals("Invalid API Key (Key has expired)", error.message)
    }

    @Test
    fun parseStatFailWithoutMessageUsesDefaultErrorMessage() {
        val response = """{"stat":"fail","code":105}"""

        val error = assertFailsWith<FlickrApiException> { parser.parse(response) }
        assertEquals(EXPECTED_SERVICE_UNAVAILABLE_CODE, error.apiErrorCode)
        assertTrue(error.message.orEmpty().contains("stat=fail"))
    }

    @Test
    fun parseMalformedOrMissingRequiredFieldsThrowsFlickrApiException() {
        assertFailsWith<FlickrApiException> { parser.parse("") }
        assertFailsWith<FlickrApiException> { parser.parse("jsonFlickrApi({}") }
        assertFailsWith<FlickrApiException> { parser.parse("""{"stat":"ok"}""") }
        assertFailsWith<FlickrApiException> { parser.parse("""{"photos":{},"stat":"ok"}""") }
        assertFailsWith<FlickrApiException> {
            parser.parse("""{"photos":{"photo":[123]},"stat":"ok"}""")
        }
        assertFailsWith<FlickrApiException> {
            parser.parse("""{"photos":{"photo":[{"id":"1","owner":"o","server":"2","farm":3}]}}""")
        }
        assertFailsWith<FlickrApiException> {
            parser.parse("""{"photos":{"photo":[]},"stat":"ok"} trailing""")
        }
    }

    @Test
    fun parseDeduplicatesPhotosByIdPreservingFirstOccurrenceAndOrder() {
        val response =
            """
            jsonFlickrApi({
              "photos": {
                "photo": [
                  {"id":"10","owner":"o1","secret":"s1","server":"1","farm":1,"title":"First 10"},
                  {"id":"20","owner":"o2","secret":"s2","server":"2","farm":2,"title":"First 20"},
                  {"id":"10","owner":"o1b","secret":"s1b","server":"1b","farm":3,"title":"Dup 10"},
                  {"id":"30","owner":"o3","secret":"s3","server":"3","farm":4,"title":"First 30"},
                  {"id":"20","owner":"o2b","secret":"s2b","server":"2b","farm":5,"title":"Dup 20"},
                  {"id":10,"owner":"o1c","secret":"s1c","server":"1c","farm":6,"title":"Num 10"}
                ]
              },
              "stat": "ok"
            })
            """
                .trimIndent()

        val photos = parser.parse(response)
        assertEquals(EXPECTED_THREE_PHOTOS, photos.size)
        assertEquals(listOf("10", "20", "30"), photos.map { it.id })
        assertEquals(listOf("First 10", "First 20", "First 30"), photos.map { it.title })
    }

    private companion object {
        private const val EXPECTED_THREE_PHOTOS = 3
        private const val EXPECTED_API_ERROR_CODE = 100
        private const val EXPECTED_SERVICE_UNAVAILABLE_CODE = 105
    }
}
