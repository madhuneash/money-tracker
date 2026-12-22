package app.moneytracker.core

import java.time.LocalDate

/**
 * What a file sent to the app is. It is only called a bill or a statement when its own figures prove it:
 * a statement's payments agree with its balances, a bill's products add up to its total. Anything else is UNSURE and you are asked.
 */
enum class FileKind {
    BILL, STATEMENT, UNSURE;

    companion object {
        /** [text] and [withPaidIn] as for [Opened.open]; [words]: the page with its positions. */
        fun ofPdf(text: String, withPaidIn: () -> String, words: () -> List<PdfWords.Row>, today: LocalDate = LocalDate.now()): FileKind {
            val page by lazy(LazyThreadSafetyMode.NONE, words)
            val statement = try {
                Opened.open(text, withPaidIn, { page }, null, today).let { (it.known?.rows ?: it.found?.rows).orEmpty().isNotEmpty() }
            } catch (e: IllegalArgumentException) { false }
            val bill = try { Invoice.bills(page, today).all(::proved) } catch (e: IllegalArgumentException) { false }
            return of(statement, bill)
        }

        fun of(statement: Boolean, bill: Boolean): FileKind = if (statement == bill) UNSURE else if (bill) BILL else STATEMENT

        fun proved(b: BillDraft): Boolean = b.date.isNotEmpty() && b.total > 0 && b.items.isNotEmpty() && b.sum == b.total
    }
}
