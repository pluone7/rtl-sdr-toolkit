package com.pluone7.rtlsdrtoolkit.dsp

/** Offline lookup of mobile country/network codes (Indian networks from the public MCC-MNC list) and GSM channel info. */
object Networks {
    data class Op(val name: String, val region: String, val active: Boolean)

    private val countries = mapOf(
        202 to "Greece", 204 to "Netherlands", 206 to "Belgium", 208 to "France", 214 to "Spain", 222 to "Italy", 226 to "Romania",
        228 to "Switzerland", 230 to "Czechia", 232 to "Austria", 234 to "United Kingdom", 235 to "United Kingdom", 238 to "Denmark",
        240 to "Sweden", 242 to "Norway", 244 to "Finland", 260 to "Poland", 262 to "Germany", 268 to "Portugal", 272 to "Ireland",
        284 to "Bulgaria", 286 to "Turkey", 310 to "United States", 311 to "United States", 312 to "United States", 313 to "United States",
        316 to "United States", 302 to "Canada", 334 to "Mexico", 404 to "India", 405 to "India", 410 to "Pakistan", 412 to "Afghanistan",
        413 to "Sri Lanka", 414 to "Myanmar", 415 to "Lebanon", 416 to "Jordan", 417 to "Syria", 418 to "Iraq", 419 to "Kuwait",
        420 to "Saudi Arabia", 424 to "United Arab Emirates", 425 to "Israel", 427 to "Qatar", 429 to "Nepal", 432 to "Iran",
        440 to "Japan", 441 to "Japan", 450 to "South Korea", 452 to "Vietnam", 454 to "Hong Kong", 455 to "Macau", 456 to "Cambodia",
        460 to "China", 466 to "Taiwan", 470 to "Bangladesh", 502 to "Malaysia", 505 to "Australia", 510 to "Indonesia", 515 to "Philippines",
        520 to "Thailand", 525 to "Singapore", 530 to "New Zealand", 602 to "Egypt", 605 to "Tunisia", 621 to "Nigeria", 639 to "Kenya",
        655 to "South Africa", 724 to "Brazil", 722 to "Argentina", 730 to "Chile", 732 to "Colombia",
    )

    // key = mcc*1000 + mnc ; value = "Operator|Region|1 (active) or 0"
    private val india: Map<Int, Op> by lazy {
        val m = HashMap<Int, Op>()
        fun add(mcc: Int, mnc: Int, name: String, region: String, active: Boolean) { m[mcc * 1000 + mnc] = Op(name, region, active) }
        for (l in RAW.lines()) {
            val p = l.split("|"); if (p.size < 4) continue
            val k = p[0].split("-")
            add(k[0].toInt(), k[1].toInt(), p[1], p[2], p[3] == "1")
        }
        m
    }

    fun country(mcc: Int) = countries[mcc] ?: "MCC $mcc"

    /** Human-readable operator and region. MNC is compared as a number (so 01 and 1 are the same). */
    fun operator(mcc: Int, mnc: Int): Op? = india[mcc * 1000 + mnc]

    fun describe(mcc: Int, mnc: Int): String {
        val op = operator(mcc, mnc)
        val c = country(mcc)
        return if (op != null) "${op.name}${if (op.region.isNotEmpty()) " (${op.region})" else ""}, $c${if (!op.active) " [network code no longer in use]" else ""}"
        else "Network $mcc-%02d, $c".format(mnc)
    }

    /** ARFCN -> (band, downlink MHz, uplink MHz) */
    fun arfcn(n: Int): Triple<String, Double, Double>? = when (n) {
        in 1..124 -> Triple("GSM900", 935.0 + 0.2 * n, 890.0 + 0.2 * n)
        0 -> Triple("GSM900", 935.0, 890.0)
        in 975..1023 -> Triple("E-GSM900", 935.0 + 0.2 * (n - 1024), 890.0 + 0.2 * (n - 1024))
        in 512..885 -> Triple("DCS1800", 1805.2 + 0.2 * (n - 512), 1710.2 + 0.2 * (n - 512))
        else -> null
    }

    /** Short signal quality word from level relative to the noise floor. */
    fun quality(dbOverFloor: Float) = when {
        dbOverFloor > 35 -> "excellent"; dbOverFloor > 25 -> "very good"; dbOverFloor > 15 -> "good"; dbOverFloor > 8 -> "fair"; else -> "weak"
    }

    private const val RAW = """404-01|Vi India|Haryana|1
404-02|Airtel|Punjab|1
404-03|Airtel|Himachal Pradesh|1
404-04|Vi India|Delhi & NCR|0
404-05|Vi India|Gujarat|1
404-07|Vi India|Andhra Pradesh and Telangana|1
404-09|Reliance|Assam|1
404-10|Airtel|Delhi & NCR|1
404-11|Vi India|Delhi & NCR|1
404-12|Vi India|Haryana|0
404-13|Vi India|Andhra Pradesh and Telangana|0
404-14|Vi India|Punjab|1
404-15|Vi India|Uttar Pradesh (East)|1
404-16|Airtel|North East|1
404-17|Aircel|West Bengal|0
404-18|Reliance|Himachal Pradesh|1
404-19|Vi India|Kerala|0
404-20|Vi India|Mumbai|1
404-21|Loop Mobile|Mumbai|0
404-22|Vi India|Maharashtra & Goa|1
404-23|Reliance|West Bengal|0
404-24|Vi India|Gujarat|0
404-25|Aircel|Bihar|0
404-27|Vi India|Maharashtra & Goa|0
404-28|Aircel|Odisha|0
404-29|Aircel|Assam|0
404-30|Vi India|Kolkata|1
404-31|Airtel|Kolkata|1
404-33|Aircel|North East|0
404-34|BSNL|Haryana|1
404-35|Aircel|Himachal Pradesh|0
404-36|Reliance|Bihar & Jharkhand|1
404-37|Aircel|Jammu & Kashmir|0
404-38|BSNL|Assam|1
404-40|Airtel|Chennai|1
404-41|Aircel|Chennai|0
404-42|Aircel|Tamil Nadu|0
404-43|Vi India|Tamil Nadu|1
404-44|Vi India|Karnataka|0
404-45|Airtel|Karnataka|1
404-46|Vi India|Kerala|1
404-48|Dishnet Wireless||0
404-49|Airtel|Andhra Pradesh and Telangana|1
404-50|Reliance|North East|1
404-51|BSNL|Himachal Pradesh|1
404-52|Reliance|Odisha|1
404-53|BSNL|Punjab|1
404-54|BSNL|Uttar Pradesh (West)|1
404-55|BSNL|Uttar Pradesh (East)|1
404-56|Vi India|Uttar Pradesh (West)|1
404-57|BSNL|Gujarat|1
404-58|BSNL|Madhya Pradesh & Chhattisgarh|1
404-59|BSNL|Rajasthan|1
404-60|Vi India|Rajasthan|1
404-62|BSNL|Jammu & Kashmir|1
404-64|BSNL|Chennai|1
404-66|BSNL|Maharashtra & Goa|1
404-67|Reliance|Madhya Pradesh & Chhattisgarh|0
404-68|MTNL|Delhi & NCR|1
404-69|MTNL|Mumbai|1
404-70|Airtel|Rajasthan|1
404-71|BSNL|Karnataka (Bangalore)|1
404-72|BSNL|Kerala|1
404-73|BSNL|Andhra Pradesh and Telangana|1
404-74|BSNL|West Bengal|1
404-75|BSNL|Bihar|1
404-76|BSNL|Odisha|1
404-77|BSNL|North East|1
404-78|Vi India|Madhya Pradesh & Chhattisgarh|1
404-79|BSNL|Andaman Nicobar|1
404-80|BSNL|Tamil Nadu|1
404-81|BSNL|Kolkata|1
404-82|Idea||1
404-83|Reliance|Kolkata|1
404-84|Vi India|Chennai|0
404-85|Reliance|West Bengal|1
404-86|Vi India|Karnataka|1
404-87|Idea||0
404-88|Vi India|Punjab|0
404-89|Idea||0
404-90|Airtel|Maharashtra|1
404-91|Aircel|Kolkata|0
404-92|Airtel|Mumbai|1
404-93|Airtel|Madhya Pradesh|1
404-94|Airtel|Tamil Nadu|1
404-95|Airtel|Kerala|1
404-96|Airtel|Haryana|1
404-97|Airtel|Uttar Pradesh (West)|1
404-98|Airtel|Gujarat|1
405-01|Reliance|Andhra Pradesh|0
405-03|Reliance|Bihar|1
405-04|Reliance|Chennai|1
405-05|Reliance|Delhi & NCR|1
405-06|Reliance|Gujarat|1
405-07|Reliance|Haryana|1
405-08|Reliance|Himachal Pradesh|1
405-09|Reliance|Jammu & Kashmir|1
405-10|Reliance|Karnataka|1
405-11|Reliance|Kerala|1
405-12|Reliance|Kolkata|1
405-13|Reliance|Maharashtra & Goa|1
405-14|Reliance|Madhya Pradesh|1
405-15|Reliance|Mumbai|1
405-17|Reliance|Odisha|1
405-18|Reliance|Punjab|1
405-19|Reliance|Rajasthan|1
405-20|Reliance|Tamil Nadu|1
405-21|Reliance|Uttar Pradesh (East)|1
405-22|Reliance|Uttar Pradesh (West)|1
405-23|Reliance|West Bengal|1
405-48|Indian Railways GSM-R|All circles|1
405-51|Airtel|West Bengal|1
405-52|Airtel|Bihar|1
405-53|Airtel|Odisha|1
405-54|Airtel|Uttar Pradesh (East)|1
405-55|Airtel|Jammu & Kashmir|1
405-56|Airtel|Assam|1
405-66|Vi India|Uttar Pradesh (West)|0
405-67|Vi India|West Bengal|1
405-70|Idea||1
405-750|Vi India|Jammu & Kashmir|1
405-751|Vi India|Assam|1
405-753|Vi India|Odisha|1
405-755|Vi India|North East|1
405-840|Jio|West Bengal|1
405-854|Jio|Andhra Pradesh|1
405-855|Jio|Assam|1
405-856|Jio|Bihar|1
405-857|Jio|Gujarat|1
405-858|Jio|Haryana|1
405-859|Jio|(Himachal Pradesh)|1
405-860|Jio|Mumbai|1
405-861|Jio|Karnataka|1
405-862|Jio|Kerala|1
405-863|Jio|Madhya Pradesh|1
405-864|Jio|Maharashtra|1
405-865|Jio|North East|1
405-866|Jio|Odisha|1
405-867|Jio|Punjab|1
405-868|Jio|Rajasthan|1
405-869|Jio|Tamil Nadu|1
405-870|Jio|Uttar Pradesh (West)|1
405-871|Jio|Uttar Pradesh (East)|1
405-872|Jio|Delhi|1
405-873|Jio|Kolkata|1
405-874|Jio|Mumbai|1"""
}
