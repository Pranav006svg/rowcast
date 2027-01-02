package rowcast.browser;

import org.teavm.jso.JSExport;
import org.teavm.jso.typedarrays.Int8Array;
import rowcast.query.JoinMethod;

/** What the web page can call once the engine is compiled to WebAssembly. */
public final class Main {
    private static Session session;

    private Main() {}

    public static void main(String[] args) {}

    /** Opens these pages, or a fresh library if they are null. */
    @JSExport
    public static void open(Int8Array pages) {
        byte[] copy = pages == null ? null : pages.copyToJavaArray();
        session = new Session(copy, Limits.VISITOR, System::nanoTime);
    }

    /**
     * Runs one statement. The method is a name of {@link JoinMethod}, or null for the usual one.
     */
    @JSExport
    public static String run(String sql, String method) {
        return session.run(sql, method == null ? null : JoinMethod.valueOf(method));
    }

    @JSExport
    public static Int8Array pages() {
        return Int8Array.copyFromJavaArray(session.pages());
    }
}
