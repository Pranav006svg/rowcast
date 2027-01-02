package rowcast.browser;

import java.util.Collection;
import java.util.Map;
import rowcast.sql.Span;
import rowcast.trace.TraceEvent;

/** Writes lists, maps, events, numbers, booleans and texts as JSON, for the page to read. */
final class Json {
    private final StringBuilder out = new StringBuilder();

    private Json() {}

    static String write(Object value) {
        var json = new Json();
        json.add(value);
        return json.out.toString();
    }

    private void add(Object value) {
        switch (value) {
            case null -> out.append("null");
            case Number number -> out.append(number);
            case Boolean bool -> out.append(bool);
            case Collection<?> list -> {
                out.append('[');
                String comma = "";
                for (Object item : list) {
                    out.append(comma);
                    add(item);
                    comma = ",";
                }
                out.append(']');
            }
            case Map<?, ?> map -> {
                out.append('{');
                String comma = "";
                for (var entry : map.entrySet()) {
                    out.append(comma);
                    text(entry.getKey().toString());
                    out.append(':');
                    add(entry.getValue());
                    comma = ",";
                }
                out.append('}');
            }
            case TraceEvent event -> add(EventParts.of(event).named());
            case Span span -> {
                out.append("{\"start\":").append(span.start());
                out.append(",\"end\":").append(span.end()).append('}');
            }
            default -> text(value.toString());
        }
    }

    private void text(String text) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                out.append('\\').append(c);
            } else if (c < 0x20 || Character.isSurrogate(c)) {
                // Half an emoji is not valid text, but its number is valid JSON.
                out.append("\\u");
                for (int shift = 12; shift >= 0; shift -= 4) {
                    out.append(Character.forDigit(c >> shift & 15, 16));
                }
            } else {
                out.append(c);
            }
        }
        out.append('"');
    }
}
