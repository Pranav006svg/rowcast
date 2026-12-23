package rowcast.trace;

import java.util.function.Consumer;

/**
 * Where the engine reports what it does. Callers ask {@link #on()} before they build an event, so
 * with tracing off each step costs one check and creates no objects:
 *
 * <pre>if (trace.on()) trace.emit(new TraceEvent.PageRead(page));</pre>
 */
public final class Trace {
    public static final Trace OFF = new Trace(null);

    private final Consumer<TraceEvent> listener;

    private Trace(Consumer<TraceEvent> listener) {
        this.listener = listener;
    }

    public static Trace to(Consumer<TraceEvent> listener) {
        if (listener == null) throw new IllegalArgumentException("no listener, use Trace.OFF");
        return new Trace(listener);
    }

    public boolean on() {
        return listener != null;
    }

    public void emit(TraceEvent event) {
        listener.accept(event);
    }
}
