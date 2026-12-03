/*
 * Lyrics - one album's lyrics, as written by the PC tool (lyrics/NNNNN.txt):
 *
 *   wvlyrics 1
 *   #<file name> TAB t|p TAB <lines>      then that many lines:
 *   <ms> TAB <text>                       timed: in time order (a line sung twice appears twice)
 *   <text>                                plain: as written, "" for a verse break
 *
 * Fields after the text (from later versions, e.g. word timings) are ignored.
 *
 * Java 1.3-level code.
 */
package wvplayer;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.Hashtable;

class Lyrics {

    static final class Track {
        boolean timed;
        int[] ms;                                   // timed only: start of each line
        String[] text;

        /** Line being sung at sec (-1 before the first), timed lyrics only. */
        int lineAt(double sec) {
            long t = (long) (sec * 1000);
            int lo = 0, hi = ms.length - 1, r = -1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (ms[mid] <= t) {
                    r = mid;
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            return r;
        }

        /** Seconds until the next line starts, or -1. */
        double untilNext(double sec) {
            int i = lineAt(sec) + 1;
            return i < ms.length ? ms[i] / 1000.0 - sec : -1;
        }
    }

    private final Hashtable tracks = new Hashtable();     // file name -> Track

    Track get(String name) {
        return name == null ? null : (Track) tracks.get(name);
    }

    static Lyrics read(String path) throws Exception {
        Lyrics L = new Lyrics();
        BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(path), "UTF8"), 4096);
        try {
            String head = r.readLine();
            if (head == null || !head.startsWith("wvlyrics ")) return L;
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.startsWith("#")) continue;
                String[] f = Catalog.split(line.substring(1), '\t');
                if (f.length < 3) continue;
                Track t = new Track();
                t.timed = f[1].equals("t");
                int n = Integer.parseInt(f[2]);
                t.text = new String[n];
                if (t.timed) t.ms = new int[n];
                for (int i = 0; i < n; i++) {
                    String l = r.readLine();
                    if (l == null) l = "";
                    if (t.timed) {
                        String[] g = Catalog.split(l, '\t');
                        t.ms[i] = Integer.parseInt(g[0]);
                        t.text[i] = g.length > 1 ? g[1] : "";
                    } else {
                        int tab = l.indexOf('\t');
                        t.text[i] = tab >= 0 ? l.substring(0, tab) : l;
                    }
                }
                L.tracks.put(f[0], t);
            }
        } finally {
            r.close();
        }
        return L;
    }

    /**
     * Where each column starts, or null if the rows don't fit in cols columns of cap rows.
     * Columns are about equal, with each break moved to just after a nearby verse gap and never
     * between a line and its wrapped continuation; if those nicer breaks don't fit, full columns.
     */
    static int[] columnStarts(String[] rows, int cols, int cap) {
        int[] st = breaks(rows, cols, cap, true);
        return st != null ? st : breaks(rows, cols, cap, false);
    }

    private static int[] breaks(String[] rows, int cols, int cap, boolean nice) {
        int n = rows.length;
        int[] st = new int[cols];
        int at = 0;
        for (int c = 0; c < cols; c++) {
            while (at < n && rows[at].length() == 0) at++;        // no blank row at a column top
            st[c] = at;
            if (c == cols - 1) break;
            int left = n - at, end = Math.min(n, at + cap);
            int b = nice ? Math.min(end, at + (left + (cols - c) - 1) / (cols - c)) : end;
            if (nice) {
                for (int k = b; k > at + 1 && k > b - 4; k--) {
                    if (rows[k - 1].length() == 0) { b = k; break; }
                }
            }
            while (b > at + 1 && b < n && rows[b].startsWith("\t")) b--;
            at = b;
        }
        for (int c = 0; c < cols; c++) {
            int stop = c + 1 < cols ? st[c + 1] : n;
            int used = stop - st[c];
            while (used > 0 && rows[st[c] + used - 1].length() == 0) used--;   // blanks at a column end don't count
            if (used > cap) return null;
        }
        return st;
    }
}
