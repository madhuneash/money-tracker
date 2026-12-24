package app.moneytracker

import app.moneytracker.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

/** The same made-up statements as the laptop's tests, so both apps read them identically. */
class CoreTest {
    private fun rejected(block: () -> Unit): String = try { block(); "" } catch (e: Unreadable) { e.message ?: "" }

    @Test fun csv() {
        val monzo = "Transaction ID,Date,Time,Type,Name,Emoji,Category,Amount\n" +
            "tx_1,01/11/2026,10:00,Card payment,Tesco,,groceries,-12.50\n" +
            "tx_2,02/11/2026,10:00,Card payment,\"Pret, Leeds\",,eating_out,-4.20\n"
        val rows = Csv.parse(monzo)
        assertEquals(2, rows.size)
        assertEquals(-1250L, rows[0].pence)
        assertEquals("Pret, Leeds", rows[1].description)
        assertEquals("tx_2", rows[1].externalId)
        assertEquals(-500L, Csv.parse("01/11/2026,SHOP,5.00\n", true)[0].pence)
        assertEquals(-725L, Csv.parse("Date,Description,Paid out,Paid in\n2026-11-01,X,7.25,\n")[0].pence)
        assertTrue(rejected { Csv.parse("01/11/2026,X,1e999999999\n") }.contains("unrecognised amount"))
        assertEquals(0, Csv.parse("01/11/2026,CARD CHECK,0.00\n").size)
    }

    /** The same rule as the laptop's Store.repeats: a payment read from two statement layouts is kept once. */
    @Test fun statementRepeats() {
        val k = paymentKey("HDFC savings", "2026-12-03", -2000)
        assertEquals(setOf("y1", "y2"), repeats(mapOf(k to setOf("m1", "m2")), listOf(k, k), listOf("y1", "y2")))
        assertEquals(emptySet<String>(), repeats(emptyMap(), listOf(k, k), listOf("a", "b")))
        assertEquals(emptySet<String>(), repeats(mapOf(k to setOf("a", "b")), listOf(k, k, k, k), listOf("a", "b", "x", "c")))
        assertEquals(setOf("d"), repeats(mapOf(k to setOf("a", "b")), listOf(k, k, k), listOf("a", "c", "d")))
        assertEquals(emptySet<String>(), repeats(mapOf(k to setOf("m1")), listOf(paymentKey("CUB savings", "2026-12-03", -2000)), listOf("c1")))
    }

    @Test fun hsbcCard() {
        val statement = """
            Previous Balance 100.00
            New Balance £110.50
            03 Sep 26 01 Sep 26 ))) MADEUP SHOP              TOWN 12.50
            04 Sep 26 03 Sep 26 PAYMENT - THANK YOU 100.00CR
            05 Sep 26 04 Sep 26 OVERSEAS SHOP
            EUR 110.00 @ 1.1000
            1,100.00
            06 Sep 26 05 Sep 26 REFUND SHOP 1,002.00CR
        """.trimIndent()
        val card = HsbcCard.parse(statement)
        assertEquals("what was owed before the first row", -10000L, HsbcCard.opening(statement))
        assertEquals(4, card.size)
        assertEquals(-1250L, card[0].pence)
        assertEquals("MADEUP SHOP TOWN", card[0].description)
        assertEquals("2026-09-01", card[0].date.toString())
        assertEquals(10000L, card[1].pence)
        assertEquals(-110000L, card[2].pence)
        assertEquals("Statement not imported: the rows do not add up to the new balance (out by £1.00).",
            rejected { HsbcCard.parse(statement.replace("12.50", "13.50")) })
    }

    @Test fun hsbcCurrent() {
        val current = """
            Opening Balance £100.0 0
            Date Payment type and details £ Paid out £ Paid in £ Balance
            .
            02 Feb 26 DD MADEUP ENERGY
            REF 10.00
            ))) MADEUP SHOP
            TOWN 5.00 85.00
            03 Feb 26 CR MADEUP PAYER 20.00 105.00
            BALANCE CARRIED FORWARD 105.00
            Page footer 1.00
            Date Payment type and details £ Paid out £ Paid in £ Balance
            BALANCE BROUGHT FORWARD 105.00
            04 Feb 26 ATM CASH MADEUP
            BANK@10:00 200.00 95.00 D
            05 Feb 26 BALANCE CARRIED FORWARD 95.00 D
        """.trimIndent()
        assertTrue(HsbcCurrent.matches(current))
        val debit = HsbcCurrent.parse(current)
        assertEquals(4, debit.size)
        assertEquals(-500L, debit[1].pence)
        assertEquals("2026-02-02", debit[1].date.toString())
        assertEquals(2000L, debit[2].pence)
        assertEquals("ATM CASH MADEUP BANK@10:00", debit[3].description)
        assertEquals(10000L, HsbcCurrent.opening(current))
        assertEquals("Statement not imported: the rows do not match the printed balance around 2026-02-03 (out by £40.00).",
            rejected { HsbcCurrent.parse(current.replace("CR MADEUP PAYER", "BP MADEUP PAYER")) })
        // With the paid-in column marked, the column decides instead of the code.
        val marked = current.replace("CR MADEUP PAYER 20.00", "BP MADEUP PAYER 20.00${Statements.PAID_IN}")
        assertEquals(2000L, HsbcCurrent.parse(marked)[2].pence)
    }

    @Test fun monzo() {
        val pdf = """
            Total outgoings
            -£30.00
            Total deposits +£50.00
            Date Description (GBP) Amount (GBP) Balance
            MADEUP PERSON (Faster Payments) Reference:
            05/03/2026 50.00 70.00
            Dinner
            MADEUP CAFE TOWN GBR
            04/03/2026 Amount: GBP -10.00. Conversion rate: -10.00 20.00
            1.000000.
            MADEUP BANK PAYMENT (Faster
            03/03/2026 -15.00 30.00
            Payments)
            02/03/2026 MADEUP SHOP GBR -5.00 45.00
            Monzo Bank Limited (https://monzo.com) is a company
            Registered office
        """.trimIndent()
        assertTrue(Monzo.matches(pdf))
        val mz = Monzo.parse(pdf)
        assertEquals(4, mz.size)
        assertEquals("MADEUP PERSON (Faster Payments) Reference: Dinner", mz[0].description)
        assertEquals("MADEUP CAFE TOWN GBR", mz[1].description)
        assertEquals(-1000L, mz[1].pence)
        assertEquals("MADEUP BANK PAYMENT (Faster Payments)", mz[2].description)
        assertEquals("MADEUP SHOP GBR", mz[3].description)
        assertEquals(5000L, Monzo.read(pdf).opening)
        for (broken in listOf(pdf.replace("-5.00 45.00", "-6.00 45.00"), pdf.replace("02/03/2026 MADEUP SHOP GBR -5.00 45.00", "")))
            assertTrue(rejected { Monzo.parse(broken) }.startsWith("Statement not imported"))
    }

    @Test fun categories() {
        assertEquals("Eating out", Categories.categorise("UBER EATS", -1, emptyMap()))
        assertEquals("Transport", Categories.categorise("UBER TRIP", -1, emptyMap()))
        assertEquals("Subscriptions", Categories.categorise("Amazon Prime", -1, emptyMap()))
        assertEquals("Shopping", Categories.categorise("AMZN Mktp", -1, emptyMap()))
        assertEquals("Sent to India", Categories.categorise("REMITLY", -1, emptyMap()))
        assertEquals("Income", Categories.categorise("MADEUP EMPLOYER", 100, emptyMap()))
        assertEquals("Fitness", Categories.categorise("MADEUP GYM 123", -1, mapOf("madeup" to "Other", "madeup gym" to "Fitness")))
        assertEquals("madeup gym", Categories.keyOf("MADEUP GYM 123 LEEDS"))
        assertEquals("tesco", Categories.keyOf("TESCO GBR"))
        assertEquals("tesco", Categories.keyOf("Card 1234 TESCO STORES 2041"))
    }

    @Test fun maskingAndMoney() {
        assertEquals("CARD [number] SHOP", mask("CARD 4111 1111 1111 1111  SHOP"))
        assertEquals("SHOP 12345", mask("SHOP 12345"))
        assertEquals(123450L, Money.pence("£1,234.50"))
        assertEquals("-£1,234.50", Money.format(-123450))
        assertEquals("+£5.00", Money.format(500, sign = true))
    }

    @Test fun transfers() {
        val all = listOf(
            Txn("a", "2026-04-01", "HSBC debit", "MADEUP BANK CARD PYMT HSBC", -30000, Categories.OTHER, false),
            Txn("b", "2026-04-03", "HSBC Rewards credit card", "PAYMENT RECEIVED", 30000, Categories.TRANSFER, false),
            Txn("c", "2026-04-05", "HSBC debit", "MONZO MADEUP", -4000, Categories.OTHER, false),
            Txn("d", "2026-04-06", "Monzo", "MADEUP NAME (Faster Payments)", 4000, Categories.INCOME, false),
            Txn("e", "2026-04-02", "Monzo", "Friend (P2P Payment)", 2500, Categories.INCOME, false),
            Txn("f", "2026-04-02", "HSBC debit", "TESCO STORES", -2500, "Groceries", false),
        )
        Transfers.match(all)
        assertEquals(listOf("a", "b", "c", "d"), all.filter { it.pairedWith != null }.map { it.id })
        assertEquals(Categories.INCOME, all[4].category)
        assertEquals("Groceries", all[5].category)
    }

    /** What was bought with the card is counted there, so paying it off is never spending, whichever statement comes first. */
    @Test fun aRepaymentToYourOwnCardIsATransferStraightAway() {
        val all = listOf(
            Txn("a", "2026-05-28", "HSBC debit", "HSBC REWARDS ******1111", -15000, Categories.OTHER, false),
            Txn("b", "2026-05-28", "HSBC debit", "HSBC REWARDS ******1111", -2000, "Health", true), // filed by hand
            Txn("c", "2026-05-28", "HSBC debit", "MADEUP REWARDS SHOP", -600, Categories.OTHER, false),
            Txn("d", "2026-05-02", "HSBC Rewards credit card", "TESCO STORES", -2500, "Groceries", false))
        Transfers.match(all)
        assertEquals(listOf(Categories.TRANSFER, "Health", Categories.OTHER, "Groceries"), all.map { it.category })
        assertEquals("nothing to pair it with yet", listOf(null, null, null, null), all.map { it.pairedWith })
        // Without the card's own payments, the repayment is the only sign of that spending: it stays.
        val alone = listOf(Txn("a", "2026-05-28", "HSBC debit", "HSBC REWARDS ******1111", -15000, Categories.OTHER, false))
        Transfers.match(alone)
        assertEquals(Categories.OTHER, alone[0].category)
    }

    @Test fun ledger() {
        fun e(day: String, pence: Long, category: String, account: String = "Monzo") =
            Entry(day + pence, LocalDate.parse(day), account, "X", pence, category)
        val list = listOf(
            e("2026-11-01", 320000, Categories.INCOME, "HSBC debit"),
            e("2026-11-02", -4430, "Groceries"),
            e("2026-11-05", 500, "Groceries"), // a refund lowers spending
            e("2026-11-12", -2450, "Eating out", "HSBC Rewards credit card"),
            e("2026-11-20", -40000, Categories.TRANSFER),
            e("2026-11-27", -20000, Categories.INDIA),
            e("2026-10-03", -1000, "Groceries"),
        )
        val nov = Ledger.within(list, LocalDate.parse("2026-11-01"), LocalDate.parse("2026-11-30"))
        val t = Ledger.totals(nov)
        assertEquals(320000L, t.income)
        assertEquals(6380L, t.outcome)
        assertEquals(20000L, t.india)
        assertEquals(293620L, t.total)
        val shares = Ledger.byCategory(nov)
        assertEquals(listOf("Groceries", "Eating out"), shares.map { it.name })
        assertEquals(3930L, shares[0].pence)
        assertEquals(1.0, shares.sumOf { it.share }, 1e-9)

        val months = Ledger.months(list, 2026, LocalDate.parse("2026-12-05"))
        assertEquals(listOf(YearMonth.of(2026, 11), YearMonth.of(2026, 10)), months.map { it.month })
        assertEquals(listOf(1, 2, 3), months[0].stretches.map { it.number })
        assertEquals(3, months[0].stretches[0].count)

        val week = Period(Mode.WEEK, LocalDate.parse("2026-12-03"))
        assertEquals("2026-11-30", week.from.toString())
        assertEquals("2026-12-06", week.to.toString())
        assertEquals("2026-12-10", week.step(1).anchor.toString())
        assertEquals("2025-12-03", Period(Mode.YEAR, LocalDate.parse("2026-12-03")).step(-1).anchor.toString())
        // Month is one month only; Year is the whole year.
        val month = Period(Mode.MONTH, LocalDate.parse("2026-02-14"))
        assertEquals("2026-02-01" to "2026-02-28", month.from.toString() to month.to.toString())
        assertEquals("2026-03-14", month.step(1).anchor.toString())
        assertEquals("2026-12-31", Period(Mode.YEAR, LocalDate.parse("2026-02-14")).to.toString())
        assertEquals(listOf("Day", "Week", "Month", "Year", "Calendar"), Mode.entries.map { it.label })

        val nov26 = YearMonth.of(2026, 11)
        val use = Ledger.budgetUse(list, nov26, listOf(Budget("Groceries", 3000L), Budget("Eating out", 10000L),
            Budget("Shopping", 5000L, first = nov26.plusMonths(1), last = nov26.plusMonths(12)), Budget("Bills", 0L)))
        assertEquals("Groceries", use[0].category)
        assertEquals(3930L, use[0].spent)
        assertEquals(2, use.size) // Shopping starts next month; a removed budget (0) is not shown
        assertEquals(listOf("Groceries is over budget by £9.30"), BudgetCheck.warnings(use))
        // A repeating budget covers its twelve months and no more.
        val year = Budget("Groceries", 30000L, first = nov26, last = nov26.plusMonths(11))
        assertEquals(listOf(true, true, false, false), listOf(nov26, nov26.plusMonths(11), nov26.plusMonths(12), nov26.minusMonths(1)).map(year::covers))
    }
}
