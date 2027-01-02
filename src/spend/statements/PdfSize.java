package spend.statements;

import java.io.IOException;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;

/**
 * Opens an uploaded PDF, unless it is one made to keep the computer busy: a small file can unpack to gigabytes.
 * What its compressed parts unpack to is counted first, which is quick and keeps nothing. (A locked PDF's parts cannot
 * be looked into without its password, so those are only held to the limits on pages and letters.)
 */
public final class PdfSize {
    /** One part: a page scanned in colour is about 30 MB. All parts together: a long scanned statement. */
    static final long MOST_PART = 300L << 20, MOST = 1024L << 20;

    private PdfSize() {}

    public static PDDocument open(byte[] pdf, String password) throws IOException {
        check(pdf, MOST_PART, MOST);
        return Loader.loadPDF(pdf, password == null ? "" : password);
    }

    static void check(byte[] pdf, long mostPart, long most) {
        byte[] out = new byte[64 * 1024];
        long all = 0;
        Inflater inflater = new Inflater();
        try {
            for (int at = next(pdf, 0); at >= 0; at = next(pdf, at)) {
                inflater.reset();
                inflater.setInput(pdf, at, pdf.length - at);
                long part = 0;
                try {
                    for (int n; (n = inflater.inflate(out)) > 0; ) {
                        part += n;
                        all += n;
                        if (part > mostPart || all > most)
                            throw new IllegalArgumentException("This PDF unpacks to far more than a statement or a bill holds, so it was not read.");
                    }
                    at += (int) inflater.getBytesRead();
                } catch (DataFormatException e) {
                    // Not compressed this way, or damaged: the reader decides.
                }
            }
        } finally {
            inflater.end();
        }
    }

    /** Where the contents of the next "stream" start, or -1. */
    private static int next(byte[] b, int from) {
        for (int i = from; i + 8 < b.length; i++) {
            if (b[i] != 's' || b[i + 1] != 't' || b[i + 2] != 'r' || b[i + 3] != 'e' || b[i + 4] != 'a' || b[i + 5] != 'm') continue;
            if (b[i + 6] == '\n') return i + 7;
            if (b[i + 6] == '\r') return b[i + 7] == '\n' ? i + 8 : i + 7;
        }
        return -1;
    }
}
