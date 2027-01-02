package rowcast.browser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Runs the example queries and writes each answer to a file. The site plays these where WebAssembly
 * cannot run, and a check compares them with what the WebAssembly build answers. Not part of that
 * build, so it may use files.
 */
public final class RecordRuns {
    private RecordRuns() {}

    public static void main(String[] args) throws IOException {
        Path folder = Files.createDirectories(Path.of(args[0]));
        var index = new ArrayList<Object>();
        for (Library.Example example : Library.EXAMPLES) {
            var session = new Session(null, unhurried(), System::nanoTime);
            Map<String, Object> answer = session.answer(example.sql(), example.method());
            Path target = folder.resolve(example.id() + ".json");
            Files.writeString(target, Json.write(answer) + "\n");
            System.out.printf(
                    "%s: %,d events, %,d bytes%n",
                    example.id(), answer.get("total"), Files.size(target));
            var summary = new LinkedHashMap<String, Object>();
            summary.put("id", example.id());
            summary.put("name", example.name());
            summary.put("question", example.question());
            summary.put("method", example.method());
            summary.put("sql", example.sql());
            index.add(summary);
        }
        Files.writeString(folder.resolve("index.json"), Json.write(index) + "\n");
    }

    /** The limits of a visitor, except that a slow computer must not change the files. */
    private static Limits unhurried() {
        Limits v = Limits.VISITOR;
        return new Limits(
                v.letters(),
                v.events(),
                v.keptLetters(),
                v.rows(),
                v.rowLetters(),
                v.pages(),
                3_600);
    }
}
