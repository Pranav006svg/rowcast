package rowcast.browser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import rowcast.sql.Span;
import rowcast.trace.TraceEvent;

class JsonTest {
    static Class<?>[] kinds() {
        return TraceEvent.class.getPermittedSubclasses();
    }

    /** The names and values are written by hand, so one could be forgotten or in a wrong place. */
    @ParameterizedTest
    @MethodSource("kinds")
    void everyEventIsToldCompletely(Class<?> kind) throws ReflectiveOperationException {
        RecordComponent[] parts = kind.getRecordComponents();
        var values = new ArrayList<Object>();
        for (int i = 0; i < parts.length; i++) values.add(example(parts[i].getGenericType(), i));
        Class<?>[] types =
                Arrays.stream(parts).map(RecordComponent::getType).toArray(Class<?>[]::new);
        var event = (TraceEvent) kind.getDeclaredConstructor(types).newInstance(values.toArray());
        EventParts told = EventParts.of(event);
        assertEquals(kind.getSimpleName(), told.kind());
        assertEquals(Arrays.stream(parts).map(RecordComponent::getName).toList(), told.names());
        assertEquals(values, told.values());
    }

    /** A value for a part, another one for each place. */
    private static Object example(Type type, int place) {
        if (type == int.class) return place;
        if (type == long.class) return (long) place;
        if (type == boolean.class) return place % 2 == 0;
        if (type == String.class) return "text " + place;
        if (type instanceof Class<?> c && c.isEnum()) return c.getEnumConstants()[1];
        return List.of(type.toString(), place);
    }

    @Test
    void textsAreEscaped() {
        assertEquals(
                "{\"a\\\"b\":[\"\\u000a\\\\</script>\",null,1,true,{\"start\":2,\"end\":3}]}",
                Json.write(
                        Map.of(
                                "a\"b",
                                Arrays.asList("\n\\</script>", null, 1, true, new Span(2, 3)))));
        assertEquals("\"\\ud83d\\ude80 \\ud83d\"", Json.write("🚀 \ud83d"));
    }

    @Test
    void theDiceAreThoseOfJava() {
        for (long seed : new long[] {0, 1, -5, 20270101}) {
            var java = new Random(seed);
            var dice = new Dice(seed);
            for (int i = 0; i < 10_000; i++) {
                int end = 1 + i % 3_000;
                assertEquals(java.nextInt(end), dice.below(end), "up to " + end);
            }
            for (int i = 0; i < 100; i++) {
                int end = Integer.MAX_VALUE - i; // Here many numbers are skipped.
                assertEquals(java.nextInt(end), dice.below(end));
                assertEquals(java.nextInt((1 << 30) + 1), dice.below((1 << 30) + 1));
            }
        }
        assertTrue(new Dice(1).below(1) == 0);
    }
}
