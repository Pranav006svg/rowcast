package rowcast.experiment;

import org.teavm.jso.JSExport;

/** The functions the page can call. Longs travel as text because JavaScript numbers lose digits. */
public final class Browser {
    private Browser() {}

    public static void main(String[] args) {}

    @JSExport
    public static String run(String name) {
        return Long.toString(Work.run(name));
    }

    @JSExport
    public static String report() {
        return Report.text();
    }
}
