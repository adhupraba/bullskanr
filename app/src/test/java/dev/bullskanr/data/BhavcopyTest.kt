package dev.bullskanr.data

import dev.bullskanr.data.sources.nse.NseClient
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BhavcopyTest {
    private val csv =
        """
        TradDt,BizDt,Sgmt,Src,FinInstrmTp,FinInstrmId,ISIN,TckrSymb,SctySrs,XpryDt,FininstrmActlXpryDt,StrkPric,OptnTp,FinInstrmNm,OpnPric,HghPric,LwPric,ClsPric,LastPric,PrvsClsgPric,UndrlygPric,SttlmPric,OpnIntrst,ChngInOpnIntrst,TtlTradgVol,TtlTrfVal,TtlNbOfTxsExctd,SsnId,NewBrdLotQty,Rmks,Rsvd1,Rsvd2,Rsvd3,Rsvd4
        2026-11-25,2026-11-25,CM,NSE,STK,19078,IN0020200104,SGBJUN28,GB,,,,,2.5%GOLDBONDS2028SR-III,12487.69,12487.69,12152.00,12167.24,12160.00,12531.28,,12166.90,,,1030,12598775.99,101,F1,1,,,,,
        2026-11-25,2026-11-25,CM,NSE,STK,1594,INE009A01021,INFY,EQ,,,,,INFOSYS LIMITED,1141.80,1151.90,1122.40,1130.00,1130.00,1103.40,,1130.00,,,14498633,16465810786.10,223538,F1,1,,,,,
        """.trimIndent()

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
}
