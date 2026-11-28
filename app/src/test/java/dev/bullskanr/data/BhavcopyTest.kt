package dev.bullskanr.data

import dev.bullskanr.data.sources.nse.NseClient
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BhavcopyTest {
    private val sampleDate = LocalDate.of(2026, 11, 25)

    private val csv =
        """
        TradDt,BizDt,Sgmt,Src,FinInstrmTp,FinInstrmId,ISIN,TckrSymb,SctySrs,XpryDt,FininstrmActlXpryDt,StrkPric,OptnTp,FinInstrmNm,OpnPric,HghPric,LwPric,ClsPric,LastPric,PrvsClsgPric,UndrlygPric,SttlmPric,OpnIntrst,ChngInOpnIntrst,TtlTradgVol,TtlTrfVal,TtlNbOfTxsExctd,SsnId,NewBrdLotQty,Rmks,Rsvd1,Rsvd2,Rsvd3,Rsvd4
        2026-11-25,2026-11-25,CM,NSE,STK,19078,IN0020200104,SGBJUN28,GB,,,,,2.5%GOLDBONDS2028SR-III,12487.69,12487.69,12152.00,12167.24,12160.00,12531.28,,12166.90,,,1030,12598775.99,101,F1,1,,,,,
        2026-11-25,2026-11-25,CM,NSE,STK,1594,INE009A01021,INFY,EQ,,,,,INFOSYS LIMITED,1141.80,1151.90,1122.40,1130.00,1130.00,1103.40,,1130.00,,,14498633,16465810786.10,223538,F1,1,,,,,
        """.trimIndent()

    private val htmlChallenge =
        """
        <!DOCTYPE html>
        <html>
        <head><title>Access Denied</title></head>
        <body><h1>Access Denied</h1><p>Bot challenge page</p></body>
        </html>
        """.trimIndent()

    private fun zipBytes(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test fun `parses equity close and previous close, skips non-equity series`() {
        val m = NseClient.parseBhavcopy(csv)
        assertEquals(1130.0, m["INFY"]!!.close)
        assertEquals(1103.4, m["INFY"]!!.prevClose)
        assertEquals("2026-11-25", m["INFY"]!!.date)
        assertNull(m["SGBJUN28"])
    }

    @Test fun `csv split honours quotes`() {
        assertEquals(listOf("A", "B, Ltd", "3"), NseClient.splitCsv("A,\"B, Ltd\",3"))
    }

    @Test fun `bhavcopyFromBytes decodes valid zip archive`() {
        val bytes = zipBytes("BhavCopy.csv" to csv.toByteArray(Charsets.UTF_8))
        val parsed = NseClient.bhavcopyFromBytes(bytes, sampleDate)
        assertEquals(1130.0, parsed["INFY"]?.close)
    }

    @Test fun `bhavcopyFromBytes throws IOException on HTML challenge page`() {
        val ex =
            assertFailsWith<IOException> {
                NseClient.bhavcopyFromBytes(htmlChallenge.toByteArray(Charsets.UTF_8), sampleDate)
            }
        assertTrue(ex.message.orEmpty().contains("Invalid or empty bhavcopy archive"))
    }

    @Test fun `bhavcopyFromBytes throws IOException on zip with no entries or empty entry`() {
        assertFailsWith<IOException> {
            NseClient.bhavcopyFromBytes(zipBytes(), sampleDate)
        }
        assertFailsWith<IOException> {
            NseClient.bhavcopyFromBytes(zipBytes("empty.csv" to ByteArray(0)), sampleDate)
        }
    }

    @Test fun `bhavcopyFromBytes throws IOException on corrupt zip bytes`() {
        val truncatedZipHeader = byteArrayOf(0x50, 0x4b, 0x03, 0x04, 0x14, 0x00)
        assertFailsWith<IOException> {
            NseClient.bhavcopyFromBytes(truncatedZipHeader, sampleDate)
        }
    }

    @Test fun `bhavcopyFromBytes throws IOException when SctySrs is renamed or ClsPric is missing`() {
        val renamedSeriesCsv = csv.replace("SctySrs", "SeriesCode")
        assertFailsWith<IOException> {
            NseClient.bhavcopyFromBytes(zipBytes("bhav.csv" to renamedSeriesCsv.toByteArray()), sampleDate)
        }

        val missingCloseCsv = csv.replace("ClsPric", "ClosePrice")
        assertFailsWith<IOException> {
            NseClient.bhavcopyFromBytes(zipBytes("bhav.csv" to missingCloseCsv.toByteArray()), sampleDate)
        }
    }

    @Test fun `indexClosesFromCsv parses valid csv and throws IOException on HTML challenge`() {
        val indexCsv =
            """
            Index Name,Index Date,Open Index Value,High Index Value,Low Index Value,Closing Index Value,Points Change,Change(%),Volume,Turnover (Rs. Cr.),P/E,P/B,Div Yield
            Nifty 50,25-11-2026,24200.0,24310.0,24150.0,24280.5,80.5,0.33,250000000,21000.0,22.4,3.6,1.2
            India VIX,25-11-2026,14.5,15.1,13.9,14.2,-0.3,-2.07,-,-,-,-,-
            """.trimIndent()
        val rows = NseClient.indexClosesFromCsv(indexCsv, sampleDate)
        assertEquals(2, rows.size)
        assertEquals("NIFTY 50", rows[0].name)
        assertEquals(24280.5, rows[0].close)
        assertEquals(22.4, rows[0].pe)
        assertEquals("INDIA VIX", rows[1].name)
        assertNull(rows[1].pe)

        val ex =
            assertFailsWith<IOException> {
                NseClient.indexClosesFromCsv(htmlChallenge, sampleDate)
            }
        assertTrue(ex.message.orEmpty().contains("Invalid or empty index closes"))
    }
}
