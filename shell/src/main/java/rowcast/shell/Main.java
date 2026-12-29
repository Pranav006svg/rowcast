package rowcast.shell;

import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import rowcast.disk.FileStorage;
import rowcast.storage.MemoryStorage;

/** Starts the shell: rowcast students.db. Without a file, everything is gone at the end. */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws IOException {
        if (args.length > 1 || (args.length == 1 && args[0].startsWith("-"))) {
            System.err.println("Usage: rowcast [file]");
            System.exit(2);
        }
        Console console = System.console();
        boolean typed = console != null && console.isTerminal();
        // A file or another program gets UTF-8. A window says itself what it can show.
        var out = typed ? System.out : new PrintStream(System.out, true, StandardCharsets.UTF_8);

        Shell shell;
        try {
            var storage =
                    args.length == 0 ? new MemoryStorage() : new FileStorage(Path.of(args[0]));
            shell = new Shell(storage, out);
        } catch (RuntimeException e) {
            System.err.println("Cannot open the database: " + e.getMessage());
            System.exit(1);
            return;
        }
        try (shell) {
            if (typed) {
                String place = args.length == 0 ? "in memory only, nothing is kept" : args[0];
                out.println("Rowcast, " + place + ". End a statement with ; or type .help");
                while (!shell.finished()) {
                    String line =
                            console.readLine("%s", shell.waiting() ? "     ...> " : "rowcast> ");
                    if (line == null) break;
                    shell.line(line);
                }
            } else {
                var in =
                        new BufferedReader(
                                new InputStreamReader(System.in, StandardCharsets.UTF_8));
                for (String line = in.readLine(); line != null && !shell.finished(); ) {
                    shell.line(line);
                    line = in.readLine();
                }
            }
            shell.end();
        }
        if (!typed && shell.failed()) System.exit(1);
    }
}
