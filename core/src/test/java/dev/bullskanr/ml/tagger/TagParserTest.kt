package dev.bullskanr.ml.tagger

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TagParserTest {
    private val valid =
        """{"sentiment":0.7,"materiality":0.8,"event_type":"results","credibility":0.95,"summary":"Q2 profit up 30%"}"""

    @Test fun `parses clean json`() {
        val r = assertIs<TagParse.Ok>(TagParser.parse(valid))
        assertEquals(0.7, r.tag.sentiment)
        assertEquals(EventType.RESULTS, r.tag.eventType)
        assertEquals("Q2 profit up 30%", r.tag.summary)
    }

    @Test fun `strips code fences and chatter`() {
        val raw = "Sure! Here is the analysis:\n```json\n$valid\n```\nHope this helps."
        assertIs<TagParse.Ok>(TagParser.parse(raw))
    }

    @Test fun `clamps out of range numbers`() {
        val raw = """{"sentiment":3,"materiality":-1,"event_type":"other","credibility":1.5,"summary":"x"}"""
        val tag = assertIs<TagParse.Ok>(TagParser.parse(raw)).tag
        assertEquals(1.0, tag.sentiment)
        assertEquals(0.0, tag.materiality)
        assertEquals(1.0, tag.credibility)
    }

    @Test fun `event type is case and space tolerant`() {
        val raw = valid.replace("\"results\"", "\" Promoter_Buy \"")
        assertEquals(EventType.PROMOTER_BUY, assertIs<TagParse.Ok>(TagParser.parse(raw)).tag.eventType)
    }

    @Test fun `rejects unknown event type`() {
        val r = assertIs<TagParse.Failed>(TagParser.parse(valid.replace("results", "moon_landing")))
        assertTrue(r.reason.contains("moon_landing"))
    }

    @Test fun `rejects missing fields`() {
        assertIs<TagParse.Failed>(TagParser.parse("""{"sentiment":0.1,"event_type":"other"}"""))
    }

    @Test fun `rejects non json`() {
        assertIs<TagParse.Failed>(TagParser.parse("I cannot determine the sentiment."))
    }

    @Test fun `braces inside strings do not break extraction`() {
        val raw = """{"sentiment":0,"materiality":0.1,"event_type":"other","credibility":0.5,"summary":"uses {braces} and \"quotes\""}"""
        val tag = assertIs<TagParse.Ok>(TagParser.parse("prefix $raw suffix")).tag
        assertEquals("uses {braces} and \"quotes\"", tag.summary)
    }

    @Test fun `truncated output fails cleanly`() {
        assertIs<TagParse.Failed>(TagParser.parse("""{"sentiment":0.4,"materiality":0.6,"event_ty"""))
    }

    @Test fun `unwraps double braces emitted by gemma`() {
        val tag = assertIs<TagParse.Ok>(TagParser.parse("{{" + valid.removePrefix("{").removeSuffix("}") + "}}")).tag
        assertEquals(EventType.RESULTS, tag.eventType)
        assertIs<TagParse.Ok>(TagParser.parse("{ \n {" + valid.removePrefix("{") + " }"))
    }

    @Test fun `recovers object after stray quote-brace prefix seen on device`() {
        val raw = "{\"{\"sentiment\": 0, \"materiality\": 0.1, \"event_type\": \"management_change\", \"credibility\": 0.95}}"
        val tag = assertIs<TagParse.Ok>(TagParser.parse(raw)).tag
        assertEquals(EventType.MANAGEMENT_CHANGE, tag.eventType)
        assertEquals(0.1, tag.materiality)
        assertEquals("", tag.summary)
    }

    @Test fun `schema lists every event type`() {
        EventType.entries.forEach { assertTrue(TagSchema.json.contains("\"${it.wire}\""), it.wire) }
    }
}
