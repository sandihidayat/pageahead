/*
 * Changelog
 * 0.4.0  New file. Verified copy and library move.
 */
package app.pageahead;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

final class FileOps {
    private FileOps() { }

    static void copy(InputStream in, File to) throws IOException {
        try (OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            in.close();
        }
    }

    static void copyFile(File from, File to) throws IOException {
        copy(new FileInputStream(from), to);
        if (to.length() != from.length()) throw new IOException("Incomplete copy of " + from.getName());
    }

    static void copyTree(File from, File to) throws IOException {
        if (from.isDirectory()) {
            if (!to.isDirectory() && !to.mkdirs()) throw new IOException("Cannot create " + to);
            File[] kids = from.listFiles();
            if (kids == null) throw new IOException("Cannot read " + from);
            for (File k : kids) copyTree(k, new File(to, k.getName()));
        } else {
            copyFile(from, to);
        }
    }

    static void delete(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) delete(k);
        f.delete();
    }

    /**
     * Moves title folders into dest. Everything is copied and checked before any
     * original is removed, so a failure leaves the old library as it was.
     */
    static void moveFolders(List<File> folders, File dest, Runnable copied) throws IOException {
        if (!dest.isDirectory() && !dest.mkdirs()) throw new IOException("Cannot create " + dest);
        List<File> made = new ArrayList<File>();
        try {
            for (File from : folders) {
                File to = new File(dest, from.getName());
                for (int i = 2; to.exists(); i++) to = new File(dest, from.getName() + " (" + i + ")");
                made.add(to);
                copyTree(from, to);
            }
        } catch (IOException e) {
            for (File f : made) delete(f);
            throw e;
        }
        copied.run();
        for (File from : folders) delete(from);
    }
}
