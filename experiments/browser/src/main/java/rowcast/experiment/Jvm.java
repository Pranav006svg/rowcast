package rowcast.experiment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Times the workloads on the JVM. Also writes the report the browser build is checked against. */
public final class Jvm {
    public static void main(String[] args) throws IOException {
        if (args.length == 1) {
            Files.writeString(Path.of(args[0]), Report.text());
            return;
        }
        for (String name : Work.NAMES) {
            double[] ms = new double[15];
            long sum = 0;
            for (int i = 0; i < ms.length; i++) {
                long t = System.nanoTime();
                sum = Work.run(name);
                ms[i] = (System.nanoTime() - t) / 1e6;
            }
            double first = ms[0];
            double[] rest = Arrays.copyOfRange(ms, 5, 15);
            Arrays.sort(rest);
            System.out.printf(
                    "%-8s first %7.1f ms  median %7.1f ms  checksum %d%n",
                    name, first, (rest[4] + rest[5]) / 2, sum);
        }
    }
}
