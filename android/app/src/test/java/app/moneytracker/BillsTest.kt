package app.moneytracker

import app.moneytracker.core.Bills
import app.moneytracker.core.TextLine
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/** The laptop's made-up bills, so both apps read them the same way. */
class BillsTest {
    private val today = LocalDate.parse("2026-12-05")
    private fun names(items: List<app.moneytracker.core.BillItem>) = items.map { "${it.name} ${it.quantity} ${it.pence}" }

    /** A made-up order page from a shop's app: names above "Qty", the date in words, and other dates to ignore. */
    @Test fun orderScreenshot() {
        val b = Bills.parse(Bills.level(listOf(
            TextLine(279, 51, "Order number: 1000000001"),
            TextLine(359, 51, "Purchased: 14 Mar 2026"),
            TextLine(553, 50, "Delivered on Mon 16 Mar"),
            TextLine(690, 296, "Garden Chair Deluxe"),
            TextLine(763, 300, "Folding Green"),
            TextLine(817, 298, "1234567"),
            TextLine(888, 873, "£40.00"),
            TextLine(892, 298, "Oty:1"),
            TextLine(1000, 296, "Seat Cushion"),
            TextLine(1060, 298, "7654321"),
            TextLine(1130, 873, "£12.50"),
            TextLine(1134, 298, "Qty: 2"),
            TextLine(1245, 52, "Return window closed on Tue 14 Apr"),
            TextLine(1343, 51, "Read return policy"),
            TextLine(1701, 50, "Order summary"),
            TextLine(1845, 434, "VISA Visa Card ending 0000"),
            TextLine(1847, 51, "Card:"),
            TextLine(1928, 51, "Subtotal:"),
            TextLine(1928, 876, "£52.50"),
            TextLine(1993, 49, "Delivery"),
            TextLine(1999, 939, "Free"),
            TextLine(2068, 50, "Total:"),
            TextLine(2068, 873, "£52.50"),
            TextLine(2224, 490, "Trolley"),
            TextLine(2228, 686, "Wishlist"),
        )), today)
        assertEquals("2026-03-14", b.date)
        assertEquals("Argos", b.shop)
        assertEquals(5250L, b.total)
        assertEquals("card", b.tender)
        assertEquals(listOf("Garden Chair Deluxe Folding Green 1 4000", "Seat Cushion 2 1250"), names(b.items))
    }

    @Test fun dayItWasBought() {
        for ((rows, day) in listOf(
            "Order placed 4 February 2026" to "2026-02-04",
            "Ordered on Feb 4, 2026" to "2026-02-04",
            "Order placed|3rd March 2026" to "2026-03-03",
            "Purchased: O4 Feb 2026" to "2026-02-04",
            "Date 2026-02-04" to "2026-02-04",
            "Delivered 6 Feb 2026|Order date: 04/02/2026" to "2026-02-04",
            "Ordered 24 Dec" to "2025-12-24",
            "Order date Wed 2 Dec" to "2026-12-02",
            "Order date Tue 2 Dec" to "2025-12-02",
            "Ordered Thursday, 29 Feb" to "2024-02-29",
            "Delivered on Fri 6 Feb" to "",
            "Return by 7 Mar 2026" to "",
            "12 Market Street|5 Mayfair Road" to "",
            "Delivered 6 Feb 2026" to "2026-02-06",
            "Refunds within 28 days of purchase only|07/06/25 10:12" to "2025-06-07",
            "Purchased: 31 Feb 2026" to "",
        )) assertEquals(rows, day, app.moneytracker.core.BillDate.find(rows.split("|"), today))
    }

    @Test fun quantityLine() {
        val b = Bills.parse(listOf(TextLine(10, 5, "Yoghurt"), TextLine(12, 300, "£3.OO"),
            TextLine(50, 5, "2 x 1.50"), TextLine(50, 300, "3.00"), TextLine(90, 5, "Subtotal"), TextLine(90, 300, "3.00")), today)
        assertEquals(1, b.items.size)
        assertEquals(2, b.items[0].quantity)
    }

    @Test fun tillWithBrokenPrices() {
        val pieces = listOf(listOf("415", "42", "Plums 0080111"), listOf("415", "597", "0.99 A"), listOf("448", "118", "Fruit Reward"),
            listOf("445", "614", "-0.99"), listOf("475", "41", "Frozen Prawns2"), listOf("477", "380", "x"), listOf("475", "411", "Q. 89"),
            listOf("475", "597", "5."), listOf("475", "628", "78 A"), listOf("505", "42", "Berry Mix"), listOf("505", "597", "2."),
            listOf("505", "628", "99 A"), listOf("535", "40", "Milk 4PT"), listOf("535", "598", "1."), listOf("535", "628", "55 A"),
            listOf("744", "41", "Garlic 0082999"), listOf("745", "350", "2"), listOf("747", "380", "x"), listOf("752", "446", ". 37"),
            listOf("745", "597", "0."), listOf("745", "628", "74 A"), listOf("775", "40", "Melon 0080222"), listOf("775", "597", "5."),
            listOf("775", "628", "72 A"), listOf("805", "72", "5.252 kg @ El .09/kg"), listOf("865", "40", "TOTAL"),
            listOf("865", "581", "16.78"), listOf("1046", "40", "TRNS NO: 05/02/78"), listOf("985", "41", "Date: 07/06/25"))
        val b = Bills.parse(pieces.map { TextLine(it[0].toInt(), it[1].toInt(), it[2]) }, today)
        assertEquals("2025-06-07", b.date)
        assertEquals(1678L, b.total)
        assertEquals(listOf("Plums 1 0", "Frozen Prawns 2 578", "Berry Mix 1 299", "Milk 4PT 1 155", "Garlic 2 74", "Melon 1 572"), names(b.items))
    }

    @Test fun tender() {
        assertEquals("card", Bills.parse(listOf(TextLine(10, 5, "TOTAL"), TextLine(10, 300, "5.00"), TextLine(50, 5, "Visa Debit")), today).tender)
        assertEquals("gift", Bills.parse(listOf(TextLine(10, 5, "TOTAL"), TextLine(10, 300, "5.00"),
            TextLine(50, 5, "Gift Card"), TextLine(50, 300, "5.00")), today).tender)
    }

    @Test fun pastedFromWebsite() {
        val b = Bills.fromText("""
            Lidl
            Plums 0080111	0.99 A
            Fruit Reward          -0.99
            Frozen Prawns 2 x £2.89   5.78 A
            Whole Milk
            1.55 A

            Melon 0080222 5.72 A
              5.252 kg @ £1.09/kg
            TOTAL   13.05
            CARD   13.05
            Date: 07/06/25   Time: 08:57:16
            Visa Debit
        """.trimIndent())
        assertEquals("Lidl", b.shop)
        assertEquals("2025-06-07", b.date)
        assertEquals(1305L, b.total)
        assertEquals("card", b.tender)
        assertEquals(listOf("Plums 1 0", "Frozen Prawns 2 578", "Whole Milk 1 155", "Melon 1 572"), names(b.items))
    }

    @Test fun statusBarCouponsAndQuantities() {
        val phone = Bills.fromText("22:59 Vo 4G vo R4G 1.38\nK/S 70 1.38\nSalmon Fillet E3.49 6.98 A\n15% off coupon -1.04\nTOTAL 5.94\n")
        assertEquals(1, phone.items.size)
        assertEquals("Salmon Fillet", phone.items[0].name)
        assertEquals(2, phone.items[0].quantity)
        assertEquals(594L, phone.items[0].pence)
        val merged = Bills.fromText("Oranges 008013 x El .39 4.17 A\nEasy Peelers3 x 2.97 A\nGyozas 2 X El .99 3.98 A\nTOTAL 11.12\n")
        assertEquals(listOf("Oranges 3", "Easy Peelers 3", "Gyozas 2"), merged.items.map { "${it.name} ${it.quantity}" })
    }

    private val iceland = """
        Iceland
        QTY DESCRIPTION AMOUNT SAVING
        1 LARGE EGGS 6 PACK £1.80 £0.00
        2 SHORTBRD FINGER 300G £2.00 £0.00
        1 CHILLI CRUNCH 450G £4.00 -£0.67
        1 CHICKEN TENDERS 450G £4.00 -£0.67
        1 SHREDDED CHICKEN £4.00 -£0.66
        Sold Items: 6
        Total £15.80
        SAVINGS:
        Mix & Match 3 For £10.00 - Core -£2.00
        BALANCE DUE £13.80
        TENDERS:
        Gift Card £13.80
        Your Total Savings Today is -£2.00
        03/12/2026 18:57
    """.trimIndent()
    private val icelandItems = listOf("LARGE EGGS 6 PACK 1 180 0", "SHORTBRD FINGER 300G 2 200 0", "CHILLI CRUNCH 450G 1 333 67",
        "CHICKEN TENDERS 450G 1 333 67", "SHREDDED CHICKEN 1 334 66")

    /** Iceland: an AMOUNT and a SAVING column, a QTY column, then a multi-buy saving and the balance due. */
    @Test fun amountAndSavingColumns() {
        val b = Bills.fromText(iceland)
        assertEquals(1380L, b.total)
        assertEquals("gift", b.tender)
        assertEquals(icelandItems, b.items.map { "${it.name} ${it.quantity} ${it.pence} ${it.saved}" })
        assertEquals(b.total, b.sum)
    }

    /** The same bill photographed: each column a separate piece, a little lower than its name. */
    @Test fun twoPriceColumnsInAPhoto() {
        val two = Regex("^(.*?) (-?£\\d+\\.\\d\\d) (-?£\\d+\\.\\d\\d)$")
        val photo = iceland.lines().flatMapIndexed { r, row ->
            two.matchEntire(row)?.let { listOf(TextLine(r * 40, 20, it.groupValues[1]), TextLine(r * 40 + 14, 520, it.groupValues[2]),
                TextLine(r * 40 + 15, 640, it.groupValues[3])) } ?: listOf(TextLine(r * 40, 20, row))
        }
        val b = Bills.parse(Bills.level(photo), today)
        assertEquals(icelandItems, b.items.map { "${it.name} ${it.quantity} ${it.pence} ${it.saved}" })
        assertEquals(1380L, b.total)
    }

    /**
     * A faint, tilted Iceland bill, as the phone reads one: the headings are misspelt and at different heights,
     * and so are the shop and "BALANCE DUE". The saving beside each price must not be taken for the price.
     */
    @Test fun savingIsNeverThePriceWhenTheHeadingIsMisread() {
        val photo = listOf(TextLine(44, 424, "lceland"),
            TextLine(553, 591, "Store Hanager : Sam"),
            TextLine(589, 1122, "SAVING"),
            TextLine(594, 961, "AMOUNI"),
            TextLine(599, 403, "QIY DESCRIPION"),
            TextLine(680, 1119, "£0.00"),
            TextLine(684, 400, "1 BROWN BREAD 800G"),
            TextLine(684, 944, "£1.50"),
            TextLine(729, 1118, "£0.00"),
            TextLine(730, 403, "I ORANGE JUICE 1L"),
            TextLine(731, 944, "£2.50"),
            TextLine(772, 403, "2 FISH FINGERS 10PK"),
            TextLine(778, 945, "£6.00"),
            TextLine(779, 1117, "-£1.00"),
            TextLine(815, 403, "1 GARDEN PEAS 900G"),
            TextLine(827, 944, "£2.00"),
            TextLine(827, 1115, "£0.00"),
            TextLine(945, 466, "Sold IteMlS:"),
            TextLine(963, 1177, "5"),
            TextLine(1026, 463, "BALANCE DE"),
            TextLine(1045, 1092, "£11.00"),
            TextLine(1146, 431, "TENDEKS:"),
            TextLine(1435, 454, "Credit/Debit Car ds"),
            TextLine(1472, 1089, "£11.00"),
            TextLine(1526, 480, "MastorCard"),
            TextLine(1696, 474, "ANOUHT:"),
            TextLine(1702, 681, "11. 00"),
            TextLine(1732, 475, "TOTAL:"),
            TextLine(1739, 679, "£11.00"))
        val b = Bills.parse(Bills.level(photo), today)
        assertEquals("Iceland", b.shop)
        assertEquals(1100L, b.total)
        assertEquals(listOf("BROWN BREAD 800G 1 150 0", "ORANGE JUICE 1L 1 250 0", "FISH FINGERS 10PK 2 500 100", "GARDEN PEAS 900G 1 200 0"),
            b.items.map { "${it.name} ${it.quantity} ${it.pence} ${it.saved}" })
        assertEquals(b.total, b.sum)
        // One price not read at all: it is what is left of the total, not the 0.00 beside it.
        val faint = Bills.parse(Bills.level(photo.filterNot { it.text == "£2.50" }), today)
        assertEquals(250L, faint.items.single { it.name == "ORANGE JUICE 1L" }.pence)
    }

    /** Part gift card, part bank card: split only when the two amounts make up the total. */
    @Test fun partPaidByGiftCard() {
        val text = """
            Iceland
            QTY DESCRIPTION AMOUNT SAVING
            1 LARGE EGGS 6 PACK £4.00 £0.00
            1 GARDEN PEAS 900G £6.00 £0.00
            BALANCE DUE £10.00
            TENDERS:
            Gift Card £4.00
            Credit/Debit Cards £6.00
            MasterCard
            TOTAL: £6.00
            03/12/2026 18:57
        """.trimIndent()
        val b = Bills.fromText(text)
        assertEquals(1000L, b.total)
        assertEquals(400L, b.gift)
        assertEquals(600L, b.due)
        assertEquals("card", b.tender)
        assertEquals("cash", Bills.fromText(text.replace("Credit/Debit Cards", "Cash").replace("MasterCard\n", "")).tender)
        // The amounts don't make up the total: one was misread, so it stays a gift card bill as before.
        val unsure = Bills.fromText(text.replace("£6.00\nMasterCard", "£5.00\nMasterCard").replace("TOTAL: £6.00", "TOTAL: £5.00"))
        assertEquals(0L, unsure.gift)
        assertEquals("gift", unsure.tender)
        // What is left on the card is not what it paid.
        assertEquals(0L, Bills.fromText("Tesco\nMilk 5.00\nTOTAL 5.00\nGift card balance 2.00\nVisa 3.00\n").gift)
    }

    @Test fun discounts() {
        val d = Bills.fromText("Lidl\nPizza 1.29 A\nFree Bakery Prize -1.29\nLoaf 1.09 A\nTOTAL 1.09\nDate: 24/02/26\nTOTAL DISCOUNT 1.29\n")
        assertEquals(109L, d.total)
        assertEquals(129L, d.items[0].saved)
        val ell = Bills.fromText("Lidl\nOranges 00804 x El .89 7.56 A\nGrapes 0080485 l. 89 A\nPrice Cut -0.50\nTOTAL 8.95\n23/02/26\n")
        assertEquals("Oranges", ell.items[0].name)
        assertEquals(4, ell.items[0].quantity)
        assertEquals(139L, ell.items[1].pence)
        assertEquals(50L, ell.items[1].saved)
    }
}
